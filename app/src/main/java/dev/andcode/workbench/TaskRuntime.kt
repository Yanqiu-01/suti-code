package dev.andcode.workbench

import android.app.Application
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.andcode.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID

internal data class CommandApproval(
  val id: String,
  val command: String,
  val directory: String,
  val files: Int,
  val bytes: Long,
  val patches: Int,
  val endpoint: String = "",
  val snapshot: String = "",
  val taskId: String = "",
  val taskLabel: String = "",
  val saveOutputs: List<String> = emptyList(),
)

internal data class TaskRunStatus(
  val leaseId: String,
  val taskId: String = "",
  val phase: String = "正在启动任务服务",
  val retryAt: Long = 0L,
  val approval: CommandApproval? = null,
  val startedElapsedMs: Long,
  val isEnvironment: Boolean = false,
  val pendingImport: PendingFileImport? = null,
) {
  fun workMillis(elapsedNow: Long): Long = (elapsedNow - startedElapsedMs).coerceAtLeast(0L)
}

internal data class RuntimeStatus(
  val active: Boolean = false,
  val phase: String = "就绪",
  val retryAt: Long = 0,
  val approval: CommandApproval? = null,
  val overlayError: String = "",
  val networkWarning: String = "",
  // elapsedRealtime includes device sleep and is unaffected by changes to the wall clock.
  val startedElapsedMs: Long? = null,
  val runs: Map<String, TaskRunStatus> = emptyMap(),
  val activeRunCount: Int = 0,
  val pendingApprovals: Int = 0,
  val retryingCount: Int = 0,
) {
  fun workMillis(elapsedNow: Long): Long =
    if (!active) 0L else startedElapsedMs?.let { (elapsedNow - it).coerceAtLeast(0L) } ?: 0L

  fun forTask(taskId: String?): RuntimeStatus {
    if (taskId.isNullOrBlank()) {
      return RuntimeStatus(overlayError = overlayError, networkWarning = networkWarning)
    }
    val run = runs[taskId] ?: return RuntimeStatus(overlayError = overlayError, networkWarning = networkWarning)
    return RuntimeStatus(
      active = true,
      phase = run.phase,
      retryAt = run.retryAt,
      approval = run.approval,
      overlayError = overlayError,
      networkWarning = networkWarning,
      startedElapsedMs = run.startedElapsedMs,
      runs = mapOf(taskId to run),
      activeRunCount = 1,
      pendingApprovals = if (run.approval != null) 1 else 0,
      retryingCount = if (run.retryAt > 0L) 1 else 0,
    )
  }
}

/** Application-owned task scope: neither an Activity nor its ViewModelStore owns running work. */
internal class TaskRuntime(private val app: Application) {
  private class LeaseState(
    val leaseId: String,
    var taskId: String,
    var phase: String,
    var retryAt: Long = 0L,
    var startedElapsedMs: Long,
    val isEnvironment: Boolean = false,
    var pendingImport: PendingFileImport? = null,
  )

  private class PendingApproval(
    val leaseId: String,
    val value: CommandApproval,
    val gate: CompletableDeferred<Boolean>,
  )

  val scope =
    CoroutineScope(
      SupervisorJob() +
        Dispatchers.Main.immediate +
        CoroutineExceptionHandler { _, error ->
          (app as? WorkbenchApplication)?.diagnostics?.recordFailure("task-coroutine", error)
          val shouldStopService =
            synchronized(stateLock) {
              if (leases.isEmpty()) {
                defaultPhase = "任务异常，记录已保留"
                defaultRetryAt = 0L
                approvalQueue.forEach { it.gate.complete(false) }
                approvalQueue.clear()
                publishLocked()
                true
              } else false
            }
          if (shouldStopService) {
            runCatching { app.stopService(Intent(app, TaskService::class.java)) }
          }
        }
    )

  private val stateLock = Any()
  private val leases = LinkedHashMap<String, LeaseState>()
  private val approvalQueue = ArrayDeque<PendingApproval>()
  private var defaultLeaseId: String = ""
  private var defaultPhase: String = "就绪"
  private var defaultRetryAt: Long = 0L
  private var overlayErrorText: String = ""
  private var networkWarningText: String = ""

  private val _status = MutableStateFlow(RuntimeStatus())
  val status = _status.asStateFlow()

  // Android may deliver an old service's onDestroy after the next begin().
  private var serviceOwner: Any? = null
  private var serviceReadyDone: Boolean = false
  private var serviceReadyDeferred: CompletableDeferred<Unit>? = null
  @Volatile
  var runId: String = ""
    private set

  init {
    scope.launch {
      status.collect { value ->
        (app as? WorkbenchApplication)?.diagnostics?.task(value.active, value.phase)
      }
    }
  }

  private val visibleActivities =
    java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
  private val _visibility = MutableStateFlow(false)
  val visibility = _visibility.asStateFlow()
  val appVisible: Boolean get() = visibility.value

  @Synchronized
  fun activityVisibility(owner: Any, visible: Boolean) {
    if (visible) visibleActivities.add(owner) else visibleActivities.remove(owner)
    _visibility.value = visibleActivities.isNotEmpty()
  }

  private fun publishLocked() {
    val active = leases.isNotEmpty()
    val headApproval = approvalQueue.firstOrNull()?.value
    val runsMap = LinkedHashMap<String, TaskRunStatus>(leases.size)
    for (lease in leases.values) {
      val leaseApproval = approvalQueue.firstOrNull { it.leaseId == lease.leaseId }?.value
      val runStatus =
        TaskRunStatus(
          leaseId = lease.leaseId,
          taskId = lease.taskId,
          pendingImport = lease.pendingImport,
          phase = when {
            lease.pendingImport != null -> "等待确认导入"
            leaseApproval != null -> "等待命令审批"
            else -> lease.phase
          },
          retryAt = lease.retryAt,
          approval = leaseApproval,
          startedElapsedMs = lease.startedElapsedMs,
          isEnvironment = lease.isEnvironment,
        )
      if (lease.taskId.isNotBlank()) runsMap[lease.taskId] = runStatus
    }
    val retryingLeases = leases.values.filter { it.retryAt > 0L }
    val allRetrying = active && retryingLeases.size == leases.size
    val aggregateRetryAt =
      when {
        !active -> defaultRetryAt
        leases.size == 1 -> leases.values.first().retryAt
        allRetrying -> retryingLeases.minOf { it.retryAt }
        else -> 0L
      }
    val aggregatePhase =
      when {
        headApproval != null -> "等待命令审批"
        leases.size == 1 && leases.values.first().pendingImport != null -> "等待确认导入"
        !active -> defaultPhase
        leases.size == 1 -> leases.values.first().phase
        allRetrying -> retryingLeases.minBy { it.retryAt }.phase
        else -> leases.values.firstOrNull { it.isEnvironment }?.phase ?: "运行中"
      }
    val earliestStart = if (!active) null else leases.values.minOf { it.startedElapsedMs }
    _status.value =
      RuntimeStatus(
        active = active,
        phase = aggregatePhase,
        retryAt = aggregateRetryAt,
        approval = headApproval,
        overlayError = overlayErrorText,
        networkWarning = networkWarningText,
        startedElapsedMs = earliestStart,
        runs = runsMap,
        activeRunCount = leases.size,
        pendingApprovals = approvalQueue.size,
        retryingCount = retryingLeases.size,
      )
  }

  suspend fun begin(): Boolean {
    val lease = beginLease() ?: return false
    synchronized(stateLock) { defaultLeaseId = lease }
    return true
  }

  suspend fun beginLease(
    leaseId: String = UUID.randomUUID().toString(),
    taskId: String = "",
    isEnvironment: Boolean = false,
  ): String? {
    val waitReady: CompletableDeferred<Unit>
    val needStart: Boolean
    val startRunId: String
    synchronized(stateLock) {
      check(leaseId !in leases) { "重复的任务租约" }
      val lease =
        LeaseState(
          leaseId = leaseId,
          taskId = taskId,
          phase = "正在启动任务服务",
          startedElapsedMs = SystemClock.elapsedRealtime(),
          isEnvironment = isEnvironment,
        )
      leases[leaseId] = lease
      val currentReady = serviceReadyDeferred
      if (serviceReadyDone && currentReady != null && currentReady.isCompleted && !currentReady.isCancelled) {
        lease.phase = "运行中"
        publishLocked()
        return leaseId
      } else if (currentReady != null && !currentReady.isCompleted) {
        waitReady = currentReady
        needStart = false
        startRunId = runId
        publishLocked()
      } else {
        startRunId = UUID.randomUUID().toString()
        runId = startRunId
        serviceOwner = null
        serviceReadyDone = false
        val fresh = CompletableDeferred<Unit>()
        serviceReadyDeferred = fresh
        waitReady = fresh
        needStart = true
        publishLocked()
      }
    }
    return try {
      if (needStart) {
        withContext(NonCancellable + Dispatchers.Main.immediate) {
          ContextCompat.startForegroundService(
            app,
            Intent(app, TaskService::class.java).putExtra(TaskService.RUN, startRunId),
          )
        }
      }
      check(
        withTimeoutOrNull(6_000) {
          waitReady.await()
          true
        } == true
      ) {
        "任务服务启动超时"
      }
      synchronized(stateLock) {
        val lease = leases[leaseId] ?: return null
        if (lease.phase == "正在启动任务服务") lease.phase = "运行中"
        publishLocked()
      }
      leaseId
    } catch (e: CancellationException) {
      finishLease(leaseId)
      throw e
    } catch (e: Exception) {
      val shouldStopService =
        synchronized(stateLock) {
          if (serviceReadyDeferred === waitReady && !waitReady.isCompleted) {
            waitReady.completeExceptionally(e)
          }
          removeLeaseLocked(leaseId, failurePhase = "任务服务启动失败")
        }
      if (shouldStopService) {
        runCatching { app.stopService(Intent(app, TaskService::class.java)) }
      }
      null
    }
  }

  fun bindTask(leaseId: String, taskId: String) {
    synchronized(stateLock) {
      val lease = leases[leaseId] ?: return
      lease.taskId = taskId
      publishLocked()
    }
  }

  fun isLeaseActive(leaseId: String): Boolean =
    synchronized(stateLock) { leaseId in leases }

  fun isTaskActive(taskId: String?): Boolean =
    synchronized(stateLock) {
      !taskId.isNullOrBlank() && leases.values.any { it.taskId == taskId }
    }

  fun workMillis(leaseId: String, elapsedNow: Long): Long =
    synchronized(stateLock) {
      leases[leaseId]?.let { (elapsedNow - it.startedElapsedMs).coerceAtLeast(0L) } ?: 0L
    }

  fun serviceReady(owner: Any? = null, id: String = runId) {
    synchronized(stateLock) {
      if (leases.isEmpty() || id != runId) return
      if (owner != null) serviceOwner = owner
      serviceReadyDone = true
      serviceReadyDeferred?.complete(Unit)
    }
  }

  fun ownsService(owner: Any, id: String): Boolean =
    synchronized(stateLock) {
      leases.isNotEmpty() && id == runId && serviceOwner === owner
    }

  fun serviceFailed(error: Throwable) {
    (app as? WorkbenchApplication)?.diagnostics?.recordFailure("foreground-service-start", error)
    synchronized(stateLock) {
      serviceReadyDeferred?.completeExceptionally(error)
      serviceReadyDeferred = null
      serviceReadyDone = false
      serviceOwner = null
      dismissImportsLocked()
      leases.clear()
      approvalQueue.forEach { it.gate.complete(false) }
      approvalQueue.clear()
      defaultLeaseId = ""
      defaultRetryAt = 0L
      defaultPhase = "任务服务启动失败"
      publishLocked()
    }
  }

  /** Only a separately queued request starts a new clock. Steer stays in the same run. */
  fun nextQueuedTurn(leaseId: String? = null) {
    val start = SystemClock.elapsedRealtime()
    synchronized(stateLock) {
      val target = resolveLeaseLocked(leaseId) ?: return
      target.startedElapsedMs = start
      publishLocked()
    }
  }

  fun phase(value: String) = phase(null, value)

  fun phase(leaseId: String?, value: String) {
    synchronized(stateLock) {
      val target = resolveLeaseLocked(leaseId)
      if (target != null) {
        target.phase = value
        target.retryAt = 0L
      } else if (leases.isEmpty()) {
        defaultPhase = value
        defaultRetryAt = 0L
      }
      publishLocked()
    }
  }

  fun retry(notice: RetryNotice?) = retry(null, notice)

  fun retry(leaseId: String?, notice: RetryNotice?) {
    synchronized(stateLock) {
      val target = resolveLeaseLocked(leaseId)
      val nextPhase =
        if (notice == null) "运行中"
        else if (notice.maxAttempts <= 0) "第 ${notice.failedAttempt} 次等待重试"
        else "等待重试 ${notice.failedAttempt + 1}/${notice.maxAttempts}"
      val nextRetryAt =
        if (notice == null) 0L
        else System.currentTimeMillis().let { now -> now + minOf(notice.delayMillis, Long.MAX_VALUE - now) }
      if (target != null) {
        target.phase = nextPhase
        target.retryAt = nextRetryAt
      } else if (leases.isEmpty()) {
        if (notice != null) defaultPhase = nextPhase
        defaultRetryAt = nextRetryAt
      }
      publishLocked()
    }
  }

  // Each run owns its own decision; no global command-dialog queue or saved grant.
  suspend fun confirmImport(leaseId: String, taskId: String, request: FileImportRequest): Boolean {
    val entry = PendingFileImport(request)
    val owner = synchronized(stateLock) {
      val lease = leases[leaseId] ?: return false
      if (lease.taskId != taskId || taskId.isBlank() || lease.isEnvironment) return false
      check(lease.pendingImport == null) { "当前任务已有导入请求" }
      lease.pendingImport = entry
      publishLocked()
      lease
    }
    return try {
      entry.await() && synchronized(stateLock) {
        leases[leaseId] === owner && owner.taskId == taskId && owner.pendingImport === entry
      }
    } finally {
      synchronized(stateLock) {
        if (owner.pendingImport === entry) owner.pendingImport = null
        entry.answer(false)
        publishLocked()
      }
    }
  }

  private fun dismissImportsLocked(leaseId: String? = null) {
    leases.values.toList().filter { leaseId == null || it.leaseId == leaseId }.forEach { lease ->
      val pending = lease.pendingImport ?: return@forEach
      lease.pendingImport = null
      pending.answer(false)
    }
  }

  suspend fun authorize(manual: Boolean, value: CommandApproval): Boolean =
    !manual || approve(value)

  suspend fun authorize(leaseId: String, manual: Boolean, value: CommandApproval): Boolean =
    !manual || approve(leaseId, value)

  suspend fun approve(value: CommandApproval): Boolean = approve("", value)

  suspend fun approve(leaseId: String, value: CommandApproval): Boolean {
    val entry = PendingApproval(leaseId, value, CompletableDeferred())
    synchronized(stateLock) {
      if (leaseId.isNotBlank()) {
        check(approvalQueue.none { it.leaseId == leaseId }) { "当前会话已有命令等待审批" }
      }
      approvalQueue.addLast(entry)
      leases[leaseId]?.phase = "等待命令审批"
      publishLocked()
    }
    return try {
      entry.gate.await()
    } finally {
      synchronized(stateLock) {
        approvalQueue.remove(entry)
        leases[leaseId]?.let { lease ->
          if (approvalQueue.none { it.leaseId == leaseId }) {
            lease.phase = if (lease.retryAt > 0L) lease.phase else "运行中"
          }
        }
        if (leases.isEmpty() && approvalQueue.isEmpty()) {
          defaultPhase = "任务已结束"
        }
        publishLocked()
      }
    }
  }

  fun stopApproval(leaseId: String? = null) {
    synchronized(stateLock) {
      dismissImportsLocked(leaseId)
      val removed =
        if (leaseId == null) {
          approvalQueue.toList().also { approvalQueue.clear() }
        } else {
          val matching = approvalQueue.filter { it.leaseId == leaseId }
          if (matching.isNotEmpty()) approvalQueue.removeAll(matching.toSet())
          matching
        }
      if (removed.isEmpty()) { publishLocked(); return }
      removed.forEach { entry ->
        entry.gate.complete(false)
        leases[entry.leaseId]?.let { lease ->
          if (approvalQueue.none { it.leaseId == entry.leaseId } && lease.retryAt == 0L) {
            lease.phase = "运行中"
          }
        }
      }
      publishLocked()
    }
  }

  fun answer(id: String, allowed: Boolean) {
    synchronized(stateLock) {
      val current = approvalQueue.firstOrNull() ?: return
      if (current.value.id == id) current.gate.complete(allowed)
    }
  }

  fun network(value: String, owner: Any? = null, id: String = runId) {
    synchronized(stateLock) {
      if (owner != null && !ownsService(owner, id)) return
      networkWarningText = value
      publishLocked()
    }
  }

  fun overlayError(value: String) {
    synchronized(stateLock) {
      overlayErrorText = value
      publishLocked()
    }
  }

  fun finishLease(leaseId: String, outcome: TaskState? = null) {
    val (id, owner, result) = synchronized(stateLock) {
      val lease = leases[leaseId] ?: return
      val id = runId
      val owner = serviceOwner as? TaskService
      val completion = if (!lease.isEnvironment && lease.taskId.isNotBlank() &&
        outcome != null && outcome != TaskState.RUNNING)
        TaskOverlayCompletion(id, lease.taskId, outcome, (SystemClock.elapsedRealtime() - lease.startedElapsedMs).coerceAtLeast(0))
      else null
      if (!removeLeaseLocked(leaseId, failurePhase = null)) return
      Triple(id, owner, completion)
    }
    scope.launch {
      if (runId != id || status.value.active) return@launch
      if (result != null && !appVisible) runCatching { owner?.showCompletion(result) }
        .onFailure { (app as? WorkbenchApplication)?.diagnostics?.recordFailure("completion-overlay", it) }
      runCatching { app.stopService(Intent(app, TaskService::class.java)) }
        .onFailure { (app as? WorkbenchApplication)?.diagnostics?.recordFailure("foreground-service-stop", it) }
    }
  }

  fun finish() {
    synchronized(stateLock) {
      dismissImportsLocked()
      leases.clear()
      defaultLeaseId = ""
      serviceOwner = null
      serviceReadyDone = false
      serviceReadyDeferred = null
      approvalQueue.forEach { it.gate.complete(false) }
      approvalQueue.clear()
      defaultRetryAt = 0L
      defaultPhase = "任务已结束"
      publishLocked()
    }
    runCatching { app.stopService(Intent(app, TaskService::class.java)) }
      .onFailure {
        (app as? WorkbenchApplication)?.diagnostics?.recordFailure("foreground-service-stop", it)
      }
  }

  fun serviceDestroyed(owner: Any, id: String) {
    val owned =
      synchronized(stateLock) {
        if (!ownsService(owner, id)) return
        serviceOwner = null
        serviceReadyDone = false
        serviceReadyDeferred = null
        true
      }
    if (!owned) return
    (app as WorkbenchApplication).engine.cancelAllTasks(force = true)
    stopApproval(null)
  }

  private fun resolveLeaseLocked(leaseId: String?): LeaseState? {
    if (!leaseId.isNullOrBlank()) return leases[leaseId]
    if (defaultLeaseId.isNotBlank()) leases[defaultLeaseId]?.let { return it }
    return if (leases.size == 1) leases.values.first() else null
  }

  private fun removeLeaseLocked(leaseId: String, failurePhase: String?): Boolean {
    dismissImportsLocked(leaseId)
    leases.remove(leaseId)
    if (defaultLeaseId == leaseId) defaultLeaseId = ""
    val matchingApprovals = approvalQueue.filter { it.leaseId == leaseId }
    if (matchingApprovals.isNotEmpty()) {
      approvalQueue.removeAll(matchingApprovals.toSet())
      matchingApprovals.forEach { it.gate.complete(false) }
    }
    val empty = leases.isEmpty()
    if (empty) {
      serviceOwner = null
      serviceReadyDone = false
      serviceReadyDeferred = null
      approvalQueue.forEach { it.gate.complete(false) }
      approvalQueue.clear()
      defaultRetryAt = 0L
      defaultPhase = failurePhase ?: "任务已结束"
      networkWarningText = ""
    }
    publishLocked()
    return empty
  }
}
