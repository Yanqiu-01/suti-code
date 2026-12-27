package dev.andcode.workbench

import androidx.core.content.edit
import dev.andcode.core.*
import dev.andcode.workbench.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal fun contextUsageKey(taskId: String) = "context.usage.$taskId"
internal fun temporaryUsageKey(taskId: String) = "context.transient.$taskId"

internal fun goalPlanKey(projectId: String, taskId: String?) =
  "targetplan.$projectId.${taskId?:"draft"}"

/** Persists a turn's audit trail and updates the visible conversation only while it owns the UI. */
internal class TurnEvents(
  private val repo: Repository,
  private val _ui: MutableStateFlow<WorkbenchUi>,
  private val prefs: android.content.SharedPreferences,
  private val runtime: TaskRuntime,
  private val runnerSettings: RunnerSettings,
  private val replyStreams: ReplyStreams,
  private val turnDurations: TurnDurationStore,
) {

  fun sink(
    taskId: String,
    projectId: String,
    config: ApiConfig,
    leaseId: String = "",
    onTerminalState: (TaskState) -> Unit = {},
    onSteer: (String) -> Unit,
  ): TurnSink = TurnSink(taskId, projectId, config, leaseId, onTerminalState, onSteer)
  fun recordDuration(taskId: String, key: String, elapsed: Long) {
    if (elapsed < MIN_VISIBLE_DURATION_MS) return
    // A timing write is auxiliary; it must never turn a successful provider call into a failure.
    runCatching { turnDurations.record(taskId, key, elapsed) }
    _ui.update { ui ->
      if (ui.task?.id != taskId) ui
      else ui.copy(turnDurations = ui.turnDurations + (key to elapsed))
    }
  }

  suspend fun publishHistory(
    taskId: String,
    raw: String,
    messages: List<Message>,
    clearUsage: Boolean = false,
  ) {
    if (clearUsage) prefs.edit {
      remove(contextUsageKey(taskId))
      remove(temporaryUsageKey(taskId))
    }
    if (_ui.value.task?.id != taskId) {
      if (clearUsage) _ui.update { it.copy(liveContextBudgets = it.liveContextBudgets - taskId) }
      return
    }
    val cost = withContext(Dispatchers.Default) { HistoryCost.read(messages) }
    _ui.update { u ->
      if (u.task?.id != taskId) {
        if (clearUsage) u.copy(liveContextBudgets = u.liveContextBudgets - taskId) else u
      } else {
        val next = u.copy(task = u.task.withHistory(raw)).restoreCost(cost, null)
        if (clearUsage) next.copy(liveContextBudgets = next.liveContextBudgets - taskId, lastContextBudget = null) else next
      }
    }
  }

  internal inner class TurnSink(
    private val taskId: String,
    private val projectId: String,
    private val config: ApiConfig,
    private val leaseId: String,
    private val onTerminalState: (TaskState) -> Unit,
    private val onSteer: (String) -> Unit,
  ) : AgentSink {
    override suspend fun confirmImport(request: FileImportRequest): Boolean =
      runtime.confirmImport(leaseId, taskId, request)

    private val eventRefresh = Mutex()
    private val eventRefreshDirty = java.util.concurrent.atomic.AtomicBoolean(false)
    private val subagentStarts = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val assistantEvents = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    // Seed from visible state so the first event of a resumed long thread skips re-reading old blobs.
    private var eventSnapshot: List<Rows.Event> =
      _ui.value.events.filter { it.taskId == taskId }
    private var patchSnapshot: List<Rows.Patch> =
      _ui.value.patches.filter { it.projectId == projectId }

    override suspend fun goalPlan(steps: List<GoalStep>) {
      prefs.edit { putString(goalPlanKey(projectId, taskId), GoalPlan.json(steps).toString()) }
      _ui.update { u ->
        if (u.task?.id != taskId) u
        else {
          u.copy(goalPlan = steps).recountContext()
        }
      }
    }

    override suspend fun state(state: TaskState, detail: String) {
      val actual =
        if (
          state == TaskState.WAITING_APPROVAL &&
            !repo.hasPendingPatch(taskId)
        )
          TaskState.COMPLETED
        else state
      if (actual != TaskState.RUNNING) onTerminalState(actual)
      if (actual == TaskState.CANCELLED && subagentStarts.isNotEmpty()) {
        repo.stopMainEvents(taskId)
        refreshEvents()
        return
      }
      repo.state(taskId, actual, config.redact(detail))
      val task = repo.task(taskId)
      _ui.update { if (it.task?.id == taskId) it.copy(task = task) else it }
    }

    override suspend fun subagentDetail(id: String): String? = repo.subagentDetail(taskId, id)

    override suspend fun subagentHistory(): List<SubagentRecord> =
      repo.subagentHeads(taskId).map {
          SubagentRecord(
            id = it.id,
            title =
              it.title
                .removePrefix("子智能体 · ")
                .removePrefix("子智能体·")
                .trim()
                .ifBlank { it.title },
            status = it.status,
            detail = it.preview,
            deferred = it.preview.length > 240,
          )
        }

    override suspend fun event(
      kind: String,
      title: String,
      detail: String,
      status: String,
      patchId: String,
    ): String {
      val id =
        repo.createEvent(taskId, kind, config.redact(title), config.redact(detail), status, patchId)
      if (kind == "user") onSteer(id)
      if (kind == "assistant") assistantEvents += id
      if (kind == "subagent") subagentStarts[id] = android.os.SystemClock.elapsedRealtime()
      if (kind in setOf("assistant", "subagent", "context") && status in setOf("RUNNING", "QUEUED"))
        replyStreams.open(taskId, id)
      refreshEvents()
      return id
    }

    override suspend fun updateEvent(id: String, detail: String, status: String) {
      val usage = if (id in assistantEvents) replyStreams.latestUsage(taskId, id) else null
      repo.updateEvent(id, config.redact(detail), status, usage)
      if (status !in setOf("RUNNING", "QUEUED")) {
        assistantEvents.remove(id)
        val started = subagentStarts.remove(id)
        if (started != null) {
          recordDuration(taskId, subagentDurationKey(id), android.os.SystemClock.elapsedRealtime() - started)
        }
      }
      refreshEvents()
      if (status !in setOf("RUNNING", "QUEUED")) replyStreams.end(id)
    }

    override suspend fun finishToolPreface(id: String, detail: String) {
      assistantEvents.remove(id)
      repo.finishToolPreface(id, config.redact(detail), replyStreams.latestUsage(taskId, id))
      refreshEvents()
      replyStreams.end(id)
    }

    override suspend fun applyBatch(drafts: List<PatchDraft>, checkActive: () -> Unit) {
      checkDraftSecrets(drafts)
      val report: (String) -> Unit = { runtime.phase(leaseId.ifBlank { null }, it) }
      try {
        report("写入 0/${drafts.size}")
        withContext(dev.andcode.core.fileProgress.asContextElement(report)) {
          repo.applyBatch(taskId, projectId, drafts, checkActive)
        }
      } finally {
        report("运行中")
        withContext(NonCancellable) { refreshPatches() }
      }
    }

    override suspend fun applyPatch(id: String) {
      repo.applyPatch(id)
      refreshPatches()
      refreshEvents()
    }

    override suspend fun patch(draft: PatchDraft) {
      checkDraftSecrets(listOf(draft))
      require(
        config.key.isEmpty() ||
          listOf(draft.path, draft.before.orEmpty(), draft.after).none { it.contains(config.key) }
      ) {
        "补丁涉及 API 密钥，已拒绝"
      }
      repo.saveDraft(taskId, projectId, draft)
      refreshPatches()
    }

    override suspend fun patches(drafts: List<PatchDraft>) {
      checkDraftSecrets(drafts)
      repo.saveDrafts(taskId, projectId, drafts)
      refreshPatches()
    }

    override suspend fun revisePatch(id: String, draft: PatchDraft) {
      checkDraftSecrets(listOf(draft))
      repo.revisePending(taskId, projectId, id, draft)
      refreshPatches()
    }

    private fun checkDraftSecrets(drafts: List<PatchDraft>) {
      val secrets =
        listOf(config.key) +
          if (runnerSettings.configured) listOf(runnerSettings.config().token) else emptyList()
      require(
        drafts.none { d ->
          secrets
            .filter { it.length >= 8 }
            .any { key -> listOf(d.path, d.before.orEmpty(), d.after).any { it.contains(key) } }
        }
      ) {
        "补丁涉及密钥，已拒绝"
      }
    }

    private suspend fun refreshPatches() {
      val loaded = repo.uiPatches(projectId, patchSnapshot)
      val next =
        if (patchSnapshot.size == loaded.size && patchSnapshot.indices.all { patchSnapshot[it] === loaded[it] })
          patchSnapshot
        else loaded
      patchSnapshot = next
      _ui.update { ui ->
        if (ui.project?.id != projectId) ui
        else if (ui.patches.size == next.size && ui.patches.indices.all { ui.patches[it] === next[it] }) ui
        else ui.copy(patches = next)
      }
    }

    override suspend fun retry(notice: RetryNotice?) {
      if (notice != null && notice.delayMillis <= 0L) {
        runtime.retry(leaseId.ifBlank { null }, null)
        repo.createEvent(
          taskId,
          "retry",
          "路由自动切换",
          config.redact(notice.reason),
          "COMPLETED",
          "",
        )
        refreshEvents()
        return
      }
      runtime.retry(leaseId.ifBlank { null }, notice)
      if (notice != null) {
        val title =
          if (notice.maxAttempts <= 0) "请求重试 · 第 ${notice.failedAttempt} 次"
          else "请求重试 ${notice.failedAttempt+1}/${notice.maxAttempts}"
        val remaining =
          if (notice.maxWaitMillis > 0L) {
            val leftSec = ((notice.maxWaitMillis - notice.waitedMillis).coerceAtLeast(0L) / 1000L)
            if (leftSec >= 60L) "（时间窗剩余约 ${leftSec / 60} 分 ${leftSec % 60} 秒）"
            else "（时间窗剩余约 ${leftSec} 秒）"
          } else ""
        repo.createEvent(
          taskId,
          "retry",
          title,
          "${maxOf(1L, notice.delayMillis / 1000)} 秒后恢复$remaining：${config.redact(notice.reason)}",
          "COMPLETED",
          "",
        )
        refreshEvents()
      }
    }

    override suspend fun compacted(
      before: List<Message>,
      result: CompactionResult,
      automatic: Boolean,
    ) {
      val clean =
        result.copy(
          messages = redactedMessages(result.messages, config),
          summary = config.redact(result.summary),
        )
      val raw = repo.saveCompaction(taskId, redactedMessages(before, config), clean, automatic)
      publishHistory(taskId, raw, clean.messages, clearUsage = true)
    }

    override suspend fun history(messages: List<Message>) {
      val clean = redactedMessages(messages, config)
      val raw = repo.history(taskId, clean)
      publishHistory(taskId, raw, clean, clearUsage = false)
    }

    override suspend fun contextBudget(budget: ContextBudget) {
      _ui.update {
        if (!it.isTaskRunning(taskId)) it
        else {
          val budgets = it.liveContextBudgets + (taskId to budget)
          if (it.task?.id == taskId) it.copy(liveContextBudgets = budgets, lastContextBudget = budget)
          else it.copy(liveContextBudgets = budgets)
        }
      }
    }

    override suspend fun contextUsage(inputTokens: Int?) = recordUsage(inputTokens, false)
    override suspend fun temporaryUsage(inputTokens: Int?) = recordUsage(inputTokens, true)

    private fun recordUsage(inputTokens: Int?, temporary: Boolean) {
      prefs.edit {
        if (inputTokens != null && inputTokens > 0) putInt(contextUsageKey(taskId), inputTokens)
        else remove(contextUsageKey(taskId))
        if (temporary) putBoolean(temporaryUsageKey(taskId), true) else remove(temporaryUsageKey(taskId))
      }
      _ui.update { u ->
        val next = u.copy(liveContextBudgets = u.liveContextBudgets - taskId)
        if (u.task?.id != taskId) next
        else {
          val settled = next.copy(lastContextBudget = null)
          // history() precedes this callback: its calibrated total already contains the reply.
          when {
            settled.savedBudget != null -> settled
            temporary -> settled.copy(usageTokens = settled.historyTokens?.let {
              (it.toLong() + settled.contextOverhead).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }, contextTokensExact = false)
            settled.measuredHistory?.first == taskId || inputTokens == null || inputTokens <= 0 -> settled
            else -> settled.copy(usageTokens = inputTokens, contextTokensExact = true)
          }
        }
      }
    }

    override fun stepUsage(eventId: String, value: StepUsage) {
      replyStreams.offerUsage(taskId, eventId, value)
    }

    override fun delta(eventId: String, text: String) {
      val clean = config.redact(text)
      if (replyStreams.offer(taskId, eventId, clean, full = eventId in assistantEvents))
        runtime.scope.launch {
          _ui.update { ui ->
            if (ui.task?.id != taskId) ui else ui.copy(events = withLivePreviews(ui.events))
          }
        }
    }

    internal suspend fun refreshEvents() {
      eventRefreshDirty.set(true)
      eventRefresh.withLock {
        while (eventRefreshDirty.getAndSet(false)) {
          try {
            eventSnapshot = repo.uiEvents(taskId, eventSnapshot)
            _ui.update { if (it.task?.id == taskId) it.copy(events = withLivePreviews(eventSnapshot)) else it }
          } catch (error: Exception) {
            // A waiting publisher can retry the refresh if this owner was cancelled.
            eventRefreshDirty.set(true)
            throw error
          }
        }
      }
    }
  }

  fun withLivePreviews(events: List<Rows.Event>) =
    events.map { e ->
      val text =
        if (e.kind == "assistant" && e.status == "RUNNING") replyStreams.latest(e.id) else null
      if (text == null || text == e.detail) e
      else
        Rows.Event().apply {
          id = e.id
          taskId = e.taskId
          kind = e.kind
          title = e.title
          detail = text
          status = e.status
          patchId = e.patchId
          created = e.created
          outputTokens = e.outputTokens
          outputEstimated = e.outputEstimated
        }
    }
}
