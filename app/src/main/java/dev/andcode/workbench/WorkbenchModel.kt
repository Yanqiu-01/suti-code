package dev.andcode.workbench

import android.app.Application
import android.net.Uri
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.andcode.core.*
import dev.andcode.workbench.data.*
import dev.andcode.workbench.platform.PhoneStorage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

class WorkbenchModel(
  application: Application,
  private val configLoader: (suspend (String, String) -> ApiConfig)? = null,
) : AndroidViewModel(application) {
  private val app = application as WorkbenchApplication
  internal val diagnostics = app.diagnostics
  internal val runtime = app.runtime
  internal val runnerSettings = app.runnerSettings
  internal val localEnvironment = app.localEnvironment
  private val prefs: android.content.SharedPreferences = SafeUiPreferences(application.getSharedPreferences("ui", 0))
  val repo = Repository(application, app.database)
  internal val replyStreams =
    ReplyStreams(
      runtime.scope,
      checkpoint = { task, id, text -> repo.checkpointEvent(task, id, text) },
      failed = { diagnostics.recordFailure("reply-checkpoint", it) },
    )
  internal val phone = PhoneStorage(application)
  private val photos = PhotoAttachments(application)
  private val commands = CommandSession(repo, runnerSettings, runtime, localEnvironment, photos)
  private val globalWindow =
    initialGlobalWindow(
        if (prefs.contains("context.window")) prefs.getInt("context.window", 0) else null,
        prefs.getBoolean("context.window.userSet", false),
      )
      .also { value ->
        prefs.edit {
          putInt("context.window", value)
          putBoolean("context.default272", true)
        }
      }
  private val _ui =
    MutableStateFlow(
      WorkbenchUi(
        manualApproval = prefs.getBoolean("manual.approval", false),
        defaultUa = repo.identities.resolve(null),
         customSystem = prefs.getString("custom.system", "").orEmpty(),
         skillsLoading = true,
        theme = prefs.getInt("theme", 0),
        fontScale = prefs.getFloat("font.scale", 1f).coerceIn(.85f, 1.6f),
        palette = prefs.getInt("palette", 0).coerceIn(0, MacaronPalette.presets.lastIndex),
        backgroundPath = prefs.getString("backgroundPath", "").orEmpty(),
        backgroundFrost = prefs.getInt("background.frost", DEFAULT_FROST).coerceIn(0, 100),
        fontPath = prefs.getString("font.path", "").orEmpty(),
        fontName = prefs.getString("font.name", "").orEmpty(),
        routeGroups = repo.routing.routeGroups(),
        compactionModel = repo.routing.compactionModel(),
        subagentModel = repo.routing.subagentModel(),
        routeEfforts = repo.routing.routeEfforts(),
        defaultPolicy =
          ContextPolicy(
            globalWindow,
            prefs.getBoolean("context.auto", true),
            prefs.getInt("context.percent", 80).coerceIn(20, 95),
            prefs.getInt("context.recent", 2).coerceIn(0, 20),
            (if (prefs.getBoolean("context.summaryTokens.v2", false))
              prefs.getInt("context.summaryTokens", ContextPolicy.DEFAULT_SUMMARY_TOKENS)
            else ContextPolicy.DEFAULT_SUMMARY_TOKENS)
              .coerceIn(ContextPolicy.MIN_SUMMARY_TOKENS, ContextPolicy.MAX_SUMMARY_TOKENS),
          ),
      )
    )
  val ui: StateFlow<WorkbenchUi> = _ui.asStateFlow()
  // Persist in UI order even if a slow Room write overlaps a close or project switch.
  private val navigationWrites = Mutex()
  private var navigation = 0L
  private var refreshGeneration = 0L
  private class ActiveRun(
    val leaseId: String,
    val projectId: String,
    val launchKey: DraftKey,
    val stop: TaskStopSignal,
    val isCompaction: Boolean = false,
    val usesPhoneScreen: Boolean = false,
    val usesPhoneAccess: Boolean = false,
  ) {
    @Volatile var taskId: String = ""
    @Volatile var job: Job? = null
    @Volatile var activeAgent: Agent? = null
    @Volatile var deliver: (suspend (ComposerDraft, String, ChatQuote?, ContextBudget?, RecallPreview?) -> Boolean)? = null
    @Volatile var turnStop: TaskStopSignal? = null
    val queueLock = Any()
    val queuedMessages = ArrayDeque<String>()
    var acceptingQueuedMessages = false
  }

 private val runsLock = Any()
 private val activeRuns = LinkedHashMap<String, ActiveRun>()
 private val retryPolicyOverrides = java.util.concurrent.ConcurrentHashMap<String, RetryPolicy>()
  private var profileTestJob: Job? = null
  private val maxQueuedMessages = 12
  private var listsGeneration = 0L

  private fun runByTask(taskId: String?): ActiveRun? =
    if (taskId.isNullOrBlank()) null
    else synchronized(runsLock) { activeRuns.values.firstOrNull { it.taskId == taskId } }

  private fun runByLaunchKey(key: DraftKey?): ActiveRun? =
    if (key == null) null
    else synchronized(runsLock) { activeRuns.values.firstOrNull { it.taskId.isBlank() && it.launchKey == key } }

  private fun hasAnyActiveRun(): Boolean = synchronized(runsLock) { activeRuns.isNotEmpty() }

  private fun hasActiveRunInProject(projectId: String): Boolean =
    synchronized(runsLock) { activeRuns.values.any { it.projectId == projectId } }

  private fun activeRunSnapshot(): Triple<Set<String>, Map<String, String>, Set<String>> =
    synchronized(runsLock) {
      val ids = LinkedHashSet<String>()
      val projects = LinkedHashMap<String, String>()
      val launching = LinkedHashSet<String>()
      for (run in activeRuns.values) {
        if (run.taskId.isNotBlank()) {
          ids += run.taskId
          projects[run.taskId] = run.projectId
        } else {
          launching += launchKeyToken(run.launchKey.project, run.launchKey.thread)
        }
      }
      Triple(ids, projects, launching)
    }

  private fun phoneScreenOwnerId(): String =
    synchronized(runsLock) {
      activeRuns.values.firstOrNull { it.usesPhoneScreen }?.let { it.taskId.ifBlank { it.leaseId } }.orEmpty()
    }
  private val editor =
    WorkspaceEditor(
      repo,
      _ui,
      viewModelScope,
      ::operation,
      ::refreshProject,
      ::saveNavigation,
      ::notify,
    )

  fun listWorkspaceDirectory(path: String) = editor.listWorkspaceDirectory(path)

  fun openFile(
    path: String,
    switchTab: Boolean = true,
    startLine: Int = 1,
    startColumn: Int = 1,
    previewHit: Boolean = false,
    fullFile: Boolean = false,
  ) = editor.openFile(path, switchTab, startLine, startColumn, previewHit, fullFile)

  fun createFile(path: String) = editor.createFile(path)

  fun closeFile() = editor.closeFile()

  fun saveEditor() = editor.saveEditor()

  fun search() = editor.search()

  fun clearSearch() = editor.clearSearch()

  private val turnDurations = repo.turnDurations
  private val turnEvents = TurnEvents(repo, _ui, prefs, runtime, runnerSettings, replyStreams, turnDurations)
  private val drafts =
    ComposerDrafts(viewModelScope, repo::writeDraft, repo::draft) { notify("草稿保存失败：${it.message}") }

  private val attachments =
    ConversationAttachments(
      repo,
      _ui,
      viewModelScope,
      drafts,
      phone,
      photos,
      diagnostics,
      ::stage,
      ::operation,
      ::notify,
    )

  internal suspend fun referenceFiles(folder: String, query: String) =
    attachments.referenceFiles(folder, query)

  internal fun attachPhotos(owner: DraftKey, uris: List<Uri>) =
    attachments.attachPhotos(owner, uris)

  internal fun applyPickedReferences(paths: List<String>) = attachments.applyPickedReferences(paths)

  fun setReferences(paths: List<String>) = attachments.setReferences(paths)

  fun toggleReference(path: String) = attachments.toggleReference(path)

  internal fun quotePhotos(key: DraftKey, owner: String): Boolean {
    val u = _ui.value
    if (u.composerKey != key || u.projectLoading || u.currentTaskLaunching || u.submitting || u.busy) return false
    val side = u.events.lastOrNull { it.taskId == key.thread && it.kind == EventMedia.KIND && it.title == owner } ?: return true
    val extra = EventMedia.decode(side.detail)?.keys?.filter(ImageReference::isStored)
      ?: run { notify("历史图片记录损坏"); return false }
    val refs = (u.references + extra).distinct()
    if (refs.count(ImageReference::media) > ReferenceBundle.MAX_PICTURES) {
      notify("附件过多"); return false
    }
    val next = u.copy(references = refs)
    if (!_ui.compareAndSet(u, next)) return false
    stage(next)
    return true
  }

  private fun stage(s: WorkbenchUi) {
    s.composerKey?.let { drafts.stage(it, ComposerDraft(s.draft, s.references)) }
  }

  internal fun appendChatSelection(key: DraftKey, selected: String): Boolean {
    val text = selected.trim().take(2_000)
    val current = _ui.value
    if (text.isBlank() || current.composerKey != key || current.projectLoading ||
      current.currentTaskLaunching || current.submitting || (current.busy && !current.currentTaskRunning)
    ) return false
    val token = "${key.project}\u0000${key.thread.orEmpty()}"
    val base = if (current.quotedOwnerToken == token) current.quotedEntries else current.activeQuoteEntries
    if (base.size >= MAX_QUOTE_ENTRIES) {
      notify("单条消息最多同时引用 $MAX_QUOTE_ENTRIES 条")
      return false
    }
    val updated = if (base.any { it.text == text }) base else base + QuoteEntry(text = text)
    val next = current.copy(
      quotedOwnerToken = token,
      quotedEntries = updated,
      quotedSelection = token to updated.first().text,
      quotedFeedback = updated.first().feedback,
    )
    return _ui.compareAndSet(current, next)
  }

  internal fun setChatQuote(selected: String) {
    val current = _ui.value
    val key = current.composerKey ?: return
    val text = selected.trim().take(2_000)
    val token = "${key.project}\u0000${key.thread.orEmpty()}"
    if (current.projectLoading || current.currentTaskLaunching || current.submitting) return
    if (text.isBlank()) {
      clearChatQuote()
      return
    }
    _ui.update { ui ->
      if (ui.composerKey != key) ui
      else {
        val base = if (ui.quotedOwnerToken == token) ui.quotedEntries else ui.activeQuoteEntries
        if (base.size >= MAX_QUOTE_ENTRIES) ui
        else {
          val updated = if (base.any { it.text == text }) base else base + QuoteEntry(text = text)
          ui.copy(
            quotedOwnerToken = token,
            quotedEntries = updated,
            quotedSelection = token to updated.first().text,
            quotedFeedback = updated.first().feedback,
          )
        }
      }
    }
  }

  internal fun setQuoteFeedback(key: DraftKey, value: String) {
    val entryId = _ui.value.activeQuoteEntries.firstOrNull()?.id ?: return
    setQuoteEntryFeedback(key, entryId, value)
  }

  internal fun setQuoteEntryFeedback(key: DraftKey, entryId: String, value: String) {
    val clean = value.take(QUOTE_FEEDBACK_LIMIT)
    val token = "${key.project}\u0000${key.thread.orEmpty()}"
    _ui.update { ui ->
      if (ui.composerKey != key || ui.submitting || ui.currentTaskLaunching) ui
      else {
        val currentList = ui.activeQuoteEntries
        if (currentList.none { it.id == entryId }) ui
        else {
          val updated = currentList.map { if (it.id == entryId) it.copy(feedback = clean) else it }
          ui.copy(
            quotedOwnerToken = token,
            quotedEntries = updated,
            quotedSelection = ui.quotedSelection ?: (token to updated.first().text),
            quotedFeedback = updated.first().feedback,
          )
        }
      }
    }
  }

  internal fun removeQuoteEntry(key: DraftKey, entryId: String) {
    val token = "${key.project}\u0000${key.thread.orEmpty()}"
    _ui.update { ui ->
      if (ui.composerKey != key || ui.submitting || ui.currentTaskLaunching) ui
      else {
        val remaining = ui.activeQuoteEntries.filterNot { it.id == entryId }
        if (remaining.isEmpty()) {
          ui.copy(quotedOwnerToken = "", quotedEntries = emptyList(), quotedSelection = null, quotedFeedback = "")
        } else {
          ui.copy(
            quotedOwnerToken = token,
            quotedEntries = remaining,
            quotedSelection = token to remaining.first().text,
            quotedFeedback = remaining.first().feedback,
          )
        }
      }
    }
  }

  internal fun clearChatQuote() {
    _ui.update { ui ->
      if (ui.activeChatQuote == null) ui
      else ui.copy(quotedSelection = null, quotedFeedback = "", quotedEntries = emptyList(), quotedOwnerToken = "")
    }
  }

  internal fun attachEditedImage(key: DraftKey, bytes: ByteArray, extension: String, replacePath: String? = null) {
    viewModelScope.launch {
      var savedKey = ""
      try {
        savedKey = withContext(Dispatchers.IO) { photos.saveBytes(extension, bytes) }
        val current = _ui.value
        if (current.composerKey != key || current.projectLoading || current.currentTaskLaunching ||
          current.submitting || (current.busy && !current.currentTaskRunning)
        ) {
          withContext(NonCancellable + Dispatchers.IO) { photos.discard(listOf(savedKey)) }
          notify("当前会话暂不可添加图片")
          return@launch
        }
        val refs = if (replacePath != null && replacePath in current.references) {
          current.references.map { if (it == replacePath) savedKey else it }.distinct()
        } else {
          (current.references + savedKey).distinct()
        }
        if (refs.count(ImageReference::media) > ReferenceBundle.MAX_PICTURES) {
          withContext(NonCancellable + Dispatchers.IO) { photos.discard(listOf(savedKey)) }
          notify("图片或视频过多")
          return@launch
        }
        val next = current.copy(references = refs)
        if (!_ui.compareAndSet(current, next)) {
          withContext(NonCancellable + Dispatchers.IO) { photos.discard(listOf(savedKey)) }
          notify("草稿已变化，请重试")
          return@launch
        }
        stage(next)
        if (replacePath != null && ImageReference.isStored(replacePath) && replacePath !in refs) {
          attachments.cleanMedia(listOf(replacePath))
        }
        notify(if (replacePath != null) "已更新编辑后的图片" else "已添加编辑后的图片")
      } catch (e: CancellationException) {
        if (savedKey.isNotBlank() && savedKey !in _ui.value.references)
          withContext(NonCancellable + Dispatchers.IO) { photos.discard(listOf(savedKey)) }
        throw e
      } catch (_: Exception) {
        if (savedKey.isNotBlank() && savedKey !in _ui.value.references)
          withContext(NonCancellable + Dispatchers.IO) { photos.discard(listOf(savedKey)) }
        notify("保存编辑图片失败")
      }
    }
  }

  internal fun attachEditedBatch(owner: DraftKey, editedImages: List<Pair<ByteArray, String>>, passthroughUris: List<Uri>) {
    val start = _ui.value
    if (start.composerKey != owner || start.projectLoading || start.busy || start.submitting || start.currentTaskLaunching) {
      notify("会话已切换，请重新选图")
      return
    }
    val existingMedia = start.references.count { ImageReference.media(it) }
    val remaining = (ReferenceBundle.MAX_PICTURES - existingMedia).coerceAtLeast(0)
    if (remaining <= 0) {
      notify("单轮最多附加 ${ReferenceBundle.MAX_PICTURES} 项图片或视频，请先移除部分或分批发送")
      return
    }
    operation commit@{
      val added = mutableListOf<String>()
      var committed = false
      try {
        withContext(Dispatchers.IO) {
          for ((bytes, ext) in editedImages) {
            if (added.size >= remaining) break
            added += photos.saveBytes(ext, bytes)
          }
          for (uri in passthroughUris) {
            if (added.size >= remaining) break
            added += photos.importPhoto(uri)
          }
        }
        val current = _ui.value
        if (current.composerKey != owner || current.submitting || current.currentTaskLaunching ||
          current.projectLoading || current.references != start.references
        ) {
          notify("会话已切换，请重新选图")
          return@commit
        }
        val next = _ui.updateAndGet { it.copy(references = (current.references + added).distinct()) }
        stage(next)
        committed = true
        notify("已添加编辑后的图片")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        notify(e.message?.takeIf { it.isNotBlank() && it.length <= 120 } ?: "无法导入编辑后的图片")
      } finally {
        if (!committed) withContext(NonCancellable + Dispatchers.IO) { photos.discard(added) }
      }
    }
  }

  internal fun applyChatImage(key: DraftKey, item: ChatMedia, file: java.io.File, copy: Boolean) {
    if (copy) {
      viewModelScope.launch {
        try {
          val clip = withContext(Dispatchers.IO) { photos.imageClip(file) }
          checkNotNull(app.getSystemService(android.content.ClipboardManager::class.java)).setPrimaryClip(clip)
          notify("已复制图片")
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { notify("图片复制失败") }
      }
      return
    }
    viewModelScope.launch {
      var imported = ""
      try {
        withContext(Dispatchers.IO) {
          require(file.isFile && !item.video)
          imported = if (item.stored) item.source else photos.importImage(file)
        }
        val current = _ui.value
        if (current.composerKey != key || current.projectLoading || current.currentTaskLaunching ||
          current.submitting || (current.busy && !current.currentTaskRunning)
        ) {
          if (!item.stored) withContext(NonCancellable + Dispatchers.IO) { photos.discard(listOf(imported)) }
          notify("当前会话暂不可添加图片")
          return@launch
        }
        val refs = (current.references + imported).distinct()
        if (refs.count(ImageReference::media) > ReferenceBundle.MAX_PICTURES) {
          if (!item.stored) withContext(NonCancellable + Dispatchers.IO) { photos.discard(listOf(imported)) }
          notify("图片或视频过多")
          return@launch
        }
        val next = current.copy(references = refs)
        if (!_ui.compareAndSet(current, next)) {
          if (!item.stored) withContext(NonCancellable + Dispatchers.IO) { photos.discard(listOf(imported)) }
          notify("草稿已变化，请重试")
          return@launch
        }
        stage(next)
        notify("已添加图片")
      } catch (e: CancellationException) {
        if (imported.isNotBlank() && !item.stored && imported !in _ui.value.references)
          withContext(NonCancellable + Dispatchers.IO) { photos.discard(listOf(imported)) }
        throw e
      } catch (_: Exception) {
        if (imported.isNotBlank() && !item.stored && imported !in _ui.value.references)
          withContext(NonCancellable + Dispatchers.IO) { photos.discard(listOf(imported)) }
        notify("无法添加图片")
      }
    }
  }

  private fun targetKey(projectId: String, taskId: String?) = "target.$projectId.${taskId?:"draft"}"

  private fun commandsAvailable() =
    if (runnerSettings.localMode) localEnvironment.available else runnerSettings.configured

  @Volatile private var reviewBookInitialized = false
  private val reviewBook by lazy {
    reviewBookInitialized = true
    ReviewNotes(java.io.File(getApplication<Application>().filesDir, "review_notes_v1.json"), viewModelScope) { error ->
      diagnostics.recordFailure("review-notes-write", error)
    }
  }

  private suspend fun historyCost(task: Rows.Task?): HistoryCost? =
    task?.let {
      withContext(Dispatchers.Default) {
        try { HistoryCost.read(parseMessages(it.history)) }
        catch (e: kotlinx.serialization.SerializationException) { null }
        catch (e: IllegalArgumentException) { null }
      }
    }

  private fun WorkbenchUi.restoreContext(cost: HistoryCost?): WorkbenchUi {
    val report = task?.let { t ->
      prefs.getInt(contextUsageKey(t.id), -1).takeIf { it > 0 && !prefs.getBoolean(temporaryUsageKey(t.id), false) }
    }
    return copy(contextCommands = commandsAvailable(), contextEnvironment = commands.environmentNote()).restoreCost(cost, report)
  }

  private fun WorkbenchUi.restoreContext(): WorkbenchUi =
    restoreContext(measuredHistory?.takeIf { it.first == task?.id }?.second)

  internal fun refreshCommandContext() {
    val available = commandsAvailable()
    _ui.update {
      val note = commands.environmentNote()
      if (it.contextCommands == available && it.contextEnvironment == note) it
      else it.copy(contextCommands = available, contextEnvironment = note).recountContext()
    }
  }

  private fun savedTarget(projectId: String, taskId: String?) =
    prefs.getString(targetKey(projectId, taskId), "").orEmpty()

  private fun planModeKey(projectId: String, taskId: String?) =
    "planmode.$projectId.${taskId?:"draft"}"

  private fun persistentKey(projectId: String, taskId: String?) =
    "persistent.$projectId.${taskId ?: "draft"}"

  private fun savedPersistent(projectId: String, taskId: String?) =
    prefs.getBoolean(persistentKey(projectId, taskId), false)

 fun setPersistentMode(enabled: Boolean) {
  val s = _ui.value
  val project = s.project ?: return
  if (s.projectLoading || (enabled && (s.currentTaskRunning || s.currentTaskLaunching || s.busy))) return
  if (s.persistentMode == enabled) return
  val run = s.task?.id?.let(::runByTask)
   ?: if (s.currentTaskLaunching) runByLaunchKey(s.composerKey) else null
  val retryPolicy = if (enabled) null else RetryPolicy.forMinutes(retryWindowMinutes)
  if(run!=null){
   if(enabled)retryPolicyOverrides.remove(run.leaseId) else retryPolicyOverrides[run.leaseId]=requireNotNull(retryPolicy)
   if(!enabled)run.activeAgent?.updateRetryPolicy(requireNotNull(retryPolicy))
  }
  val taskId=run?.taskId?.takeIf{it.isNotBlank()} ?: run?.launchKey?.thread?.takeIf{it.isNotBlank()} ?: s.task?.id
  prefs.edit { putBoolean(persistentKey(project.id, taskId), enabled) }
  _ui.update { it.copy(persistentMode = enabled) }
 }

  private fun savedPlanMode(projectId: String, taskId: String?) =
    prefs.getBoolean(planModeKey(projectId, taskId), false)

  private fun savedPlan(projectId: String, taskId: String?) =
    GoalPlan.decode(prefs.getString(goalPlanKey(projectId, taskId), "").orEmpty())

  private val draftMigration = Mutex()

  private suspend fun migrateDraft(projectId: String) =
    draftMigration.withLock {
      val legacy = prefs.getString("draft.$projectId", null) ?: return@withLock
      repo.importLegacyDraft(projectId, prefs.getBoolean("fresh.$projectId", false), legacy)
      // The old key must be retired durably before a conversation owning its text can be deleted.
      withContext(Dispatchers.IO) {
        check(prefs.edit().remove("draft.$projectId").commit()) { "旧版草稿迁移未完成，请重试" }
      }
    }

  private val appearance =
    AppearanceController(app, prefs, _ui, viewModelScope, ::operation, ::notify)

  init {
    viewModelScope.launch {
      runCatching {
          reviews.restore()
          appearance.restoreFonts()
          repo.interruptPrevious { _, e -> diagnostics.recordFailure("patch-recovery", e) }
          withContext(Dispatchers.IO) { cleanStaleCandidateZips(getApplication<Application>().cacheDir) }
          attachments.cleanMedia()
          val id = repo.homeProject()
          try { refreshSkillsNow() }
          catch (e: CancellationException) { throw e }
          catch (e: Exception) { notify(e.message ?: "无法读取 Skills") }
          finally { _ui.update { it.copy(skillsLoading = false) } }
          refreshAll()
          openProject(id)
        }
        .onFailure {
          if (it is CancellationException) throw it
          _ui.update { state -> state.copy(skillsLoading = false) }
          notify(it.message ?: "项目读取失败")
        }
    }
  }

  private data class CompactionTarget(
    val config: ApiConfig,
    val explicitEffort: Boolean,
    val windowTokens: Int?,
  )

  private suspend fun profileWindowTokens(targetId: String): Int? {
    if (targetId.isBlank()) return null
    if (RouteGroupIds.isRoute(targetId)) {
      val group =
        repo.routing.routeGroups().firstOrNull { RouteGroupIds.toProfileId(it.id) == targetId }
          ?: return null
      val windows =
        group.enabledTargets.mapNotNull { t -> repo.profile(t.profileId)?.windowTokens }
      return windows.minOrNull()
    }
    return repo.profile(targetId)?.windowTokens
  }

  private suspend fun protectedConfig(
    id: String,
    model: String = "",
    effortOverride: String = "",
    stickyKey: String = "",
  ): ApiConfig {
    val runnerSecrets =
      if (!runnerSettings.configured) emptyList()
      else withContext(Dispatchers.IO) {
        try { listOf(runnerSettings.config().token) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
          diagnostics.recordFailure("runner-credential", IllegalStateException("无法读取外部运行端配对令牌（"+e.javaClass.simpleName+"）"))
          emptyList()
        }
      }
    if (RouteGroupIds.isRoute(id)) {
      val groupId = RouteGroupIds.groupId(id)
      val group =
        repo.routing.routeGroups().firstOrNull { it.id == groupId }
          ?: error("所选路由组不存在，请重新选择模型或路由组")
      val savedRouteEffort = repo.routing.routeEfforts()[groupId].orEmpty()
      val resolvedTargets = mutableListOf<ApiConfig>()
      for (target in group.enabledTargets) {
        val raw =
          runCatching { configLoader?.invoke(target.profileId, target.model) ?: repo.config(target.profileId, target.model) }
            .getOrNull() ?: continue
        val effectiveEffort =
          target.reasoningEffort.ifBlank { effortOverride }.ifBlank { savedRouteEffort }.ifBlank { raw.reasoningEffort }
        resolvedTargets +=
          ApiConfig(
            raw.id,
            raw.name,
            raw.baseUrl,
            raw.model,
            raw.protocol,
            raw.key,
            runnerSecrets,
            effectiveEffort,
            raw.identity,
          )
      }
      require(resolvedTargets.isNotEmpty()) {
        "路由组「${group.name}」没有可用供应商节点，请先添加并启用有效节点"
      }
      val allSecrets = (runnerSecrets + resolvedTargets.map { it.key }).distinct()
      val hardenedTargets = resolvedTargets.map { it.withExtraSecrets(allSecrets) }
      val first = hardenedTargets.first()
      val plan =
        RoutePlan(
          groupId = group.id,
          groupName = group.name,
          strategy = group.strategy,
          stickySession = group.stickySession,
          cooldownSeconds = group.cooldownSeconds,
          targets = hardenedTargets,
          stickyKey = stickyKey,
        )
      return ApiConfig(
        RouteGroupIds.toProfileId(group.id),
        group.name,
        first.baseUrl,
        first.model,
        first.protocol,
        first.key,
        allSecrets,
        effortOverride.ifBlank { savedRouteEffort }.ifBlank { first.reasoningEffort },
        first.identity,
        route = plan,
      )
    }
    val c = configLoader?.invoke(id, model) ?: repo.config(id, model)
    val effectiveEffort = effortOverride.ifBlank { c.reasoningEffort }
    return ApiConfig(
      c.id,
      c.name,
      c.baseUrl,
      c.model,
      c.protocol,
      c.key,
      runnerSecrets,
      effectiveEffort,
      c.identity,
    )
  }

  private suspend fun resolveCompactionTarget(
    mainConfig: ApiConfig,
    strict: Boolean,
  ): CompactionTarget {
    val cm = repo.routing.compactionModel()
    if (cm.isFollowCurrent) {
      val effort = cm.reasoningEffort.trim()
  val effective =
        if (effort.isNotBlank()) {
          val updatedRoute = mainConfig.route?.let { plan ->
            plan.copy(
              targets = plan.targets.map { t ->
                ApiConfig(
                  t.id, t.name, t.baseUrl, t.model, t.protocol, t.key,
                  t.protectedSecrets, effort, t.identity, t.route,
                )
              }
            )
          }
          ApiConfig(
            mainConfig.id, mainConfig.name, mainConfig.baseUrl, mainConfig.model,
            mainConfig.protocol, mainConfig.key, mainConfig.protectedSecrets,
            effort, mainConfig.identity, updatedRoute,
          )
        } else mainConfig
      return CompactionTarget(
        config = effective,
        explicitEffort = effort.isNotBlank(),
        windowTokens = profileWindowTokens(mainConfig.id),
      )
    }
    val resolved =
      try {
        protectedConfig(cm.targetId, cm.modelId, effortOverride = cm.reasoningEffort)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (strict) throw IllegalStateException("专用压缩模型不可用：${e.message ?: "请重新选择"}", e)
        return CompactionTarget(mainConfig, explicitEffort = false, windowTokens = profileWindowTokens(mainConfig.id))
      }
    val merged = resolved.withExtraSecrets(listOf(mainConfig.key) + mainConfig.protectedSecrets)
    return CompactionTarget(
      config = merged,
      explicitEffort = cm.reasoningEffort.isNotBlank(),
      windowTokens = profileWindowTokens(cm.targetId),
    )
  }

  private suspend fun resolveSubagentConfig(mainConfig: ApiConfig): ApiConfig? {
    val sm = repo.routing.subagentModel()
    if (sm.isFollowCurrent) return null
    val resolved =
      runCatching { protectedConfig(sm.targetId, sm.modelId, effortOverride = sm.reasoningEffort) }
        .getOrNull() ?: return null
    return resolved.withExtraSecrets(listOf(mainConfig.key) + mainConfig.protectedSecrets)
  }

  fun notify(message: String) {
    _ui.update { it.copy(notice = message) }
  }

  fun consumeNotice() {
    _ui.update { it.copy(notice = "") }
  }

  fun setTheme(mode: Int) = appearance.setTheme(mode)

  fun setFontScale(value: Float) = appearance.setFontScale(value)

  fun setPalette(value: Int) = appearance.setPalette(value)

  fun installFont(uri: Uri) = appearance.installFont(uri)

  internal fun downloadFont(id: String) = appearance.downloadFont(id)

  fun selectFont(path: String) = appearance.selectFont(path)

  fun resetFont() = appearance.resetFont()

  fun removeFont(path: String) = appearance.removeFont(path)

  fun setBackgroundImage(uri: Uri) = appearance.setBackgroundImage(uri)

  fun setBackgroundFrost(percent: Int) = appearance.setBackgroundFrost(percent)

  fun clearBackgroundImage() = appearance.clearBackgroundImage()

  fun setManualApproval(enabled: Boolean) {
    prefs.edit {
      putBoolean("manual.approval", enabled)
      prefs.all.keys.filter { it.startsWith("context.usage.") }.forEach(::remove)
    }
    _ui.update { it.copy(manualApproval = enabled).recountContext() }
    notify(if (enabled) "下一轮起逐项审批命令和补丁" else "下一轮起免审批执行")
  }

  internal fun selectPhoneAccess(access: PhoneAccess) {
    val s = _ui.value
    if (s.currentTaskRunning || s.currentTaskLaunching || s.busy || s.projectLoading || s.planMode || s.project == null)
      return
    if (access.screen) {
      val owner = phoneScreenOwnerId()
      if (owner.isNotBlank() && owner != s.task?.id) {
        notify("另一个会话正在使用手机操作，请等待结束后再开启")
        return
      }
      if (PhoneUseService.current.value == null) {
        notify("请先开启 AndCode 无障碍服务")
        return
      }
    }
    if (access.screenshots && android.os.Build.VERSION.SDK_INT < 30) return
    s.task?.let { prefs.edit { remove(contextUsageKey(it.id)) } }
    _ui.update { it.copy(phoneAccess = access).recountContext() }
  }

  fun setPlanMode(enabled: Boolean) {
    val s = _ui.value
    val project = s.project ?: return
    if (s.currentTaskRunning || s.currentTaskLaunching || s.busy || s.projectLoading) {
      notify("当前任务结束后再切换模式")
      return
    }
    if (enabled == s.planMode) return
    prefs.edit {
      putBoolean(planModeKey(project.id, s.task?.id), enabled)
      s.task?.let { remove(contextUsageKey(it.id)) }
    }
    _ui.update {
      it
        .copy(
          planMode = enabled,
          phoneAccess = PhoneAccess(),
          contextCommands = commandsAvailable(),
        )
        .recountContext()
    }
  }

  fun setTargetGoal(value: String) {
    val goal =
      runCatching { TargetMode.validate(value) }
        .getOrElse {
          notify(it.message ?: "目标无效")
          return
        }
    val s = _ui.value
    val project = s.project ?: return
    if (s.currentTaskRunning || s.currentTaskLaunching || s.busy || s.projectLoading) {
      notify("当前任务结束后再调整目标")
      return
    }
    val plan = if (goal == s.targetGoal) s.goalPlan else emptyList()
    prefs.edit {
      if (goal.isBlank()) remove(targetKey(project.id, s.task?.id))
      else putString(targetKey(project.id, s.task?.id), goal)
      if (plan.isEmpty()) remove(goalPlanKey(project.id, s.task?.id))
    }
    if (goal == s.targetGoal) return
    s.task?.id?.let { taskId -> prefs.edit { remove(contextUsageKey(taskId)) } }
    _ui.update {
      it
        .copy(targetGoal = goal, goalPlan = plan, contextCommands = commandsAvailable())
        .recountContext()
    }
  }

  private fun runSkillOperation(state: WorkbenchUi, failure: String, work: suspend () -> Unit) {
    if (state.skillsLoading || !_ui.compareAndSet(state, state.copy(skillsLoading = true))) return
    viewModelScope.launch {
      try { work() }
      catch (e: CancellationException) { throw e }
      catch (e: Exception) { notify(e.message ?: failure) }
      finally { _ui.update { it.copy(skillsLoading = false) } }
    }
  }

  fun refreshSkills() = runSkillOperation(_ui.value, "无法读取 Skills") { refreshSkillsNow() }

   private suspend fun refreshSkillsNow() {
     val homeId = repo.homeProject()
     val home = repo.project(homeId) ?: error("主目录不可用")
     val enabledIds = prefs.getStringSet("skills.enabled", emptySet())?.toSet().orEmpty()
     val rawLoaded = withContext(Dispatchers.IO) { SkillCatalog.load(repo.workspace(home), enabledIds) }
     val (loaded, trimmed) = SkillCatalog.fitEnabledSkills(_ui.value.customSystem, rawLoaded)
     val retained = loaded.filter { it.enabled }.map { it.id }.toSet()
     if (retained != enabledIds) prefs.edit { putStringSet("skills.enabled", retained) }
     _ui.update { it.copy(skills = loaded).recountContext() }
     if (trimmed.isNotEmpty()) notify("部分 Skill 因超出 16,000 字符上限已自动停用：${trimmed.joinToString("、")}")
   }

   fun saveSkill(skill: SkillDefinition, done: () -> Unit = {}) {
     val current = _ui.value
     if (current.anyTaskRunning || hasAnyActiveRun() || current.busy || current.projectLoading) {
       notify("请在任务结束后修改 Skills")
       return
     }
     if (current.skillsLoading) return
     if (current.skills.size >= SkillCatalog.MAX_SKILLS && current.skills.none { it.id == skill.id }) {
       notify("Skills 数量已达上限"); return
     }
     val next = current.skills.filterNot { it.id == skill.id } + skill.copy(name = skill.name.trim(), description = skill.description.trim(), body = skill.body.trim())
     if (next.map { it.name.lowercase() }.distinct().size != next.size) { notify("Skill 名称不能重复"); return }
     runCatching { SkillCatalog.validate(skill); SkillCatalog.composeUserInstructions(current.customSystem, next) }
       .onFailure { notify(it.message ?: "Skill 无效"); return }
     runSkillOperation(current, "无法保存 Skill") {
         val homeId = repo.homeProject()
         val home = repo.project(homeId) ?: error("主目录不可用")
         withContext(Dispatchers.IO) { SkillCatalog.save(repo.workspace(home), skill) }
         val ids = (prefs.getStringSet("skills.enabled", emptySet())?.toMutableSet() ?: mutableSetOf()).also {
           if (skill.enabled) it += skill.id else it -= skill.id
         }
         prefs.edit { putStringSet("skills.enabled", ids) }
         clearSkillUsage()
         refreshSkillsNow()
         done()
         notify("Skill 已保存到主目录")
     }
   }

   fun setSkillEnabled(id: String, enabled: Boolean) {
     val s = _ui.value
     if (s.anyTaskRunning || hasAnyActiveRun() || s.busy || s.projectLoading) { notify("请在任务结束后修改 Skills"); return }
     if (s.skillsLoading) return
     val next = s.skills.map { if (it.id == id) it.copy(enabled = enabled) else it }
     if (next.none { it.id == id }) return
     runCatching { SkillCatalog.composeUserInstructions(s.customSystem, next) }
       .onFailure { notify(it.message ?: "启用 Skill 失败"); return }
     val ids = (prefs.getStringSet("skills.enabled", emptySet())?.toMutableSet() ?: mutableSetOf()).also {
       if (enabled) it += id else it -= id
     }
     prefs.edit { putStringSet("skills.enabled", ids) }
     clearSkillUsage()
     _ui.update { it.copy(skills = next).recountContext() }
   }

   fun deleteSkill(id: String, done: () -> Unit = {}) {
     val s = _ui.value
     if (s.anyTaskRunning || hasAnyActiveRun() || s.busy || s.projectLoading) { notify("请在任务结束后修改 Skills"); return }
     runSkillOperation(s, "无法删除 Skill") {
         val homeId = repo.homeProject()
         val home = repo.project(homeId) ?: error("主目录不可用")
         withContext(Dispatchers.IO) { SkillCatalog.delete(repo.workspace(home), id) }
         val ids = (prefs.getStringSet("skills.enabled", emptySet())?.toMutableSet() ?: mutableSetOf()).also { it.remove(id) }
         prefs.edit { putStringSet("skills.enabled", ids) }
         clearSkillUsage()
         refreshSkillsNow()
         done()
         notify("Skill 已删除")
     }
   }

   private fun clearSkillUsage() {
     val stale = prefs.all.keys.filter { it.startsWith("context.usage.") }
     prefs.edit { stale.forEach(::remove) }
   }

   fun saveCustomPrompt(text: String, done: () -> Unit) {
    val s = _ui.value
    if (s.anyTaskRunning || hasAnyActiveRun() || s.busy || s.projectLoading) {
      notify("请在本轮结束后修改系统提示词")
      return
    }
    val clean =
      runCatching { SystemInstructions.validate(text) }
        .getOrElse {
          notify(it.message ?: "提示词无效")
          return
        }
     runCatching { SkillCatalog.composeUserInstructions(clean, s.skills) }
       .onFailure { notify(it.message ?: "系统提示词与启用 Skills 超出字符限制"); return }
     if (clean != s.customSystem) {
      // This setting is global, so reports from closed conversations are stale too.
      val stale = prefs.all.keys.filter { it.startsWith("context.usage.") }
      prefs.edit {
        if (clean.isEmpty()) remove("custom.system") else putString("custom.system", clean)
        stale.forEach { remove(it) }
      }
      _ui.update {
        it.copy(customSystem = clean, contextCommands = commandsAvailable()).recountContext()
      }
    }
    done()
    notify(if (clean.isEmpty()) "已恢复内置提示词" else "系统提示词已保存")
  }

  fun saveContextPolicy(
    window: Int,
    automatic: Boolean,
    percent: Int,
    recent: Int,
    summaryTokens: Int = ContextPolicy.DEFAULT_SUMMARY_TOKENS,
  ) {
    val s = _ui.value
    if (runtime.status.value.active || s.anyTaskRunning || hasAnyActiveRun() || s.busy || s.projectLoading) {
      notify("请在当前操作结束后修改上下文设置")
      return
    }
    val policy =
      runCatching { ContextPolicy(window, automatic, percent, recent, summaryTokens) }
        .getOrElse {
          notify(it.message ?: "上下文设置无效")
          return
        }
    prefs.edit {
      putBoolean("context.default272", true)
      putBoolean("context.window.userSet", true)
      putInt("context.window", window)
      putBoolean("context.auto", automatic)
      putInt("context.percent", percent)
      putInt("context.recent", recent)
      putBoolean("context.summaryTokens.v2", true)
      putInt("context.summaryTokens", summaryTokens)
    }
    _ui.update { it.copy(defaultPolicy = policy) }
    notify("上下文压缩设置已保存")
  }

  private fun WorkbenchUi.transitionEditScope(nextScope: EditScope): WorkbenchUi {
    val rootChanged = editScope.workDir != nextScope.workDir
    val cleared =
      if (!rootChanged) this
      else
        (if (editorDirty) this else clearEditor()).copy(
          directoryPath = "",
          files = emptyList(),
          query = "",
          searchResult = null,
          workspaceEmpty = false,
          workspaceRetryable = false,
          workspacePartial = false,
        )
    return cleared.copy(editScope = nextScope)
  }

  private fun refreshWorkspaceDescription(project: Rows.Project, taskId: String?, scope: EditScope) {
    viewModelScope.launch {
      val bound = DirectoryScope.selected(project)
      val diagnosis = repo.describeWorkspace(project, bound, phone.granted(), scope)
      _ui.update { u ->
        if (u.project?.id != project.id || u.task?.takeUnless { u.freshConversation }?.id != taskId || u.editScope != scope) u
        else
          u.copy(
              baseSystem = diagnosis.system,
              workspaceSummary = diagnosis.summary,
              workspaceDiagnostics = diagnosis.json,
            )
            .recountContext(u.historyTokens, if (u.contextTokensExact) u.usageTokens else null)
      }
    }
  }

  fun updateEditScope(scope: EditScope) {
    val s = _ui.value
    val project = s.project ?: return
    if (s.currentTaskRunning || s.currentTaskLaunching || s.busy || s.projectLoading) {
      notify("请在本轮结束后调整工作目录与编辑权限")
      return
    }
    val normalized = scope.normalized()
    val rootChanged = s.editScope.workDir != normalized.workDir
    if (rootChanged && s.editorDirty) {
      notify("请先保存或关闭正在编辑的文件，再切换工作目录")
      return
    }
    val taskId = s.task?.takeUnless { s.freshConversation }?.id
    repo.editScopes.save(project.id, taskId, normalized)
    refreshGeneration++
    if (rootChanged) editor.detach()
    _ui.update { it.transitionEditScope(normalized) }
    refreshWorkspaceDescription(project, taskId, normalized)
  }

  fun newConversation() {
    if (_ui.value.busy || _ui.value.projectLoading) {
      notify("请先等待当前操作结束")
      return
    }
    if (!_ui.value.homeDirectory) {
      openProject(DirectoryScope.HOME_ID, freshHome = true)
      return
    }
    val p = _ui.value.project ?: return
    val ticket = ++navigation
    val draftGoal = savedTarget(p.id, null)
    val draftPlan = savedPlan(p.id, null)
    val draftScope = repo.editScopes.forDraft(p.id)
    val rootChanged = _ui.value.editScope.workDir != draftScope.workDir
    if (rootChanged) editor.detach()
    prefs.edit { putBoolean("fresh.${p.id}", true) }
    _ui.update {
      it
        .transitionEditScope(draftScope)
        .copy(
          phoneAccess = PhoneAccess(),
          task = null,
          events = emptyList(),
          turnDurations = emptyMap(),
          draft = "",
          freshConversation = true,
          targetGoal = draftGoal,
          goalPlan = draftPlan,
          planMode = savedPlanMode(p.id, null),
          persistentMode = savedPersistent(p.id, null),
          tab = 0,
          references = emptyList(),
          reviewPatchId = "",
          projectLoading = true,
        )
        .restoreContext(null)
        .projectVisibleRunState()
    }
    refreshWorkspaceDescription(p, null, draftScope)
    viewModelScope.launch {
      try {
        val d = drafts.load(DraftKey(p.id, ""))
        if (navigation == ticket)
          _ui.update { it.copy(draft = d.body, references = d.files, projectLoading = false) }
      } catch (e: Exception) {
        if (navigation == ticket) {
          _ui.update { it.copy(projectLoading = false) }
          notify(e.message ?: "草稿读取失败")
        }
      }
    }
  }

  fun compactContext(focus: String = "") {
    val s = _ui.value
    val task = s.task ?: return
    if (localEnvironment.state.value.busy) {
      notify("编程环境正在准备，请稍后再压缩")
      return
    }
    if (s.currentTaskRunning || s.currentTaskLaunching || runByTask(task.id) != null || s.busy || s.projectLoading)
      return
    if (focus.length > 1000) {
      notify("摘要重点最多 1000 字符")
      return
    }
    val leaseId = java.util.UUID.randomUUID().toString()
    val stop = TaskStopSignal()
    val run =
      ActiveRun(
        leaseId = leaseId,
        projectId = task.projectId,
        launchKey = DraftKey(task.projectId, task.id),
        stop = stop,
        isCompaction = true,
      ).apply { taskId = task.id }
    val registered =
      synchronized(runsLock) {
        if (activeRuns.values.any { it.taskId == task.id || it.launchKey == run.launchKey }) false
        else {
          activeRuns[leaseId] = run
          true
        }
      }
    if (!registered) return
    val (ids, projects, launching) = activeRunSnapshot()
    _ui.update {
      it.withRunState(
        runningIds = ids,
        runningProjects = projects,
        launchingKeys = launching,
        liveContextBudgets = it.liveContextBudgets - task.id,
      )
    }
    run.job =
      runtime.scope.launch {
        var eventId = ""
        var config: ApiConfig? = null
        var committed = false
        var runOutcome = TaskState.FAILED
        try {
          check(stop.operation { runtime.beginLease(leaseId, taskId = task.id) != null }) {
            "无法启动任务前台服务，请回到应用前台重试"
          }
          runtime.phase(leaseId, "正在压缩上下文")
          stop.check()
          val mainConfig = protectedConfig(s.profileId.ifBlank { task.profileId }, s.modelId, stickyKey = task.id)
          val compactTarget = resolveCompactionTarget(mainConfig, strict = true)
          val c = compactTarget.config.withStickyKey("compact:${task.id}")
          config = c
          val before = parseMessages((repo.task(task.id) ?: error("会话不存在")).history)
          eventId =
            repo.createEvent(
              task.id,
              "context",
              "手动压缩上下文",
              "正在使用 ${c.displayLabel()} 生成摘要…",
              "RUNNING",
              "",
            )
          replyStreams.open(task.id, eventId)
          val rows = repo.uiEvents(task.id)
          _ui.update { if (it.task?.id == task.id) it.copy(events = rows) else it }
          val compactApi =
            ApiClient(
              retryPolicy = if (s.persistentMode) RetryPolicy().persistent() else RetryPolicy.forMinutes(retryWindowMinutes),
            )
          val result =
            stop.operation {
              withContext(Dispatchers.IO) {
                  ContextCompactor(compactApi)
                    .compact(
                      c,
                      before,
                      s.contextPolicy,
                      c.redact(s.projectSystem),
                      workDirectory = s.effectiveWorkDirectory,
                      focus = focus,
                      requestOverhead = s.contextOverhead,
                      onRetry = { notice ->
                        if (notice.delayMillis > 0L) {
                          runtime.retry(leaseId, notice.copy(reason = c.redact(notice.reason)))
                        } else {
                          runtime.retry(leaseId, null)
                        }
                      },
                      allowLocalFallback = false,
                      deadlineMillis = dev.andcode.core.COMPACT_MS,
                      explicitEffort = compactTarget.explicitEffort,
                      compactionWindowTokens = compactTarget.windowTokens,
                      onUsage = { usage -> replyStreams.offerUsage(task.id, eventId, usage) },
                    )
              }
            }
          runtime.retry(leaseId, null)
          stop.check()
          val clean =
            result.copy(
              messages = redactedMessages(result.messages, c),
              summary = c.redact(result.summary),
            )
          currentCoroutineContext().ensureActive()
          stop.check()
          withContext(NonCancellable) {
            val raw = repo.saveCompaction(task.id, redactedMessages(before, c), clean, false)
            committed = true
            turnEvents.publishHistory(task.id, raw, clean.messages, clearUsage = true)
            val modelNote = if (result.modelLabel.isNotBlank()) "模型：${result.modelLabel} · " else ""
            repo.updateEvent(
              eventId,
              "${if (clean.usedLocalFallback) "已降级为本地摘录 · 模型失败原因：${clean.fallbackReason.ifBlank { "未返回摘要" }}\n" else ""}${modelNote}上下文估算 ${result.beforeTokens} → ${result.afterTokens} tokens；原始记录已归档。\n\n${clean.summary}",
              if (clean.usedLocalFallback) "FAILED" else "COMPLETED",
            )
          }
          runOutcome = if (clean.usedLocalFallback) TaskState.FAILED else TaskState.COMPLETED
          notify("上下文已压缩，继续在当前会话发送即可")
        } catch (_: ApiRequestStopped) {
          runOutcome = TaskState.CANCELLED
          if (eventId.isNotBlank() && !committed)
            repo.updateEvent(eventId, "压缩已停止，原上下文保留", "CANCELLED")
        } catch (e: CancellationException) {
          runOutcome = TaskState.CANCELLED
          withContext(NonCancellable) {
            if (eventId.isNotBlank() && !committed)
              repo.updateEvent(eventId, "压缩已停止，原上下文保留", "CANCELLED")
          }
          throw e
        } catch (e: Exception) {
          runOutcome = TaskState.FAILED
          val detail = config?.redact(e.message ?: "压缩失败") ?: e.message ?: "压缩失败"
          if (eventId.isNotBlank()) repo.updateEvent(eventId, detail, "FAILED")
          notify(detail)
        } finally {
          if (eventId.isNotBlank()) replyStreams.end(eventId)
          runtime.retry(leaseId, null)
          completeRun(run, runOutcome)
        }
      }
  }

  fun setDraft(text: String) {
    val s = _ui.value
    if (s.project == null || s.projectLoading || s.submitting || s.currentTaskLaunching || (s.busy && !s.currentTaskRunning)) return
    val next = _ui.updateAndGet { it.copy(draft = text) }
    stage(next)
  }

  fun setTab(tab: Int) {
    _ui.update { it.copy(tab = tab, reviewPatchId = "", searchResult = null) }
    if (tab == 1) editor.restoreWhenVisible()
    saveNavigation()
  }

  internal var retryWindowMinutes: Int
    get() = prefs.getInt("retry.window.minutes", RetryPolicy.DEFAULT_MAX_WAIT_MINUTES).coerceIn(0, 30)
    set(value) {
      prefs.edit { putInt("retry.window.minutes", value.coerceIn(0, 30)) }
    }

  internal val reviews get() = reviewBook

  internal fun prepareReview(batch: List<FileReview>) {
    val s = _ui.value
    val key = batch.firstOrNull()?.owner ?: return
    if (
      s.busy ||
        s.projectLoading ||
        s.isTaskRunning(key.thread) ||
        s.isTaskLaunching(key.project, key.thread) ||
        runByTask(key.thread) != null ||
        runByLaunchKey(key) != null ||
        key.project != s.project?.id
    )
      return
    val ticket = navigation
    _ui.update { it.copy(working = true) }
    viewModelScope.launch {
      try {
        val owner =
          repo.task(key.thread)?.takeIf { it.projectId == key.project } ?: error("原会话已不存在")
        val feedback =
          withContext(Dispatchers.IO) {
            reviewPrompt(key, batch, batch.mapNotNull { repo.dao.patch(it.id) })
          }
        if (ticket != navigation) return@launch
        val merged = drafts.appendReview(key, feedback)
        reviews.markResolved(batch)
        if (ticket != navigation || _ui.value.project?.id != key.project) return@launch
        ++refreshGeneration
        if (_ui.value.composerKey == key) {
          _ui.update {
            it.copy(tab = 0, reviewPatchId = "", draft = merged.body, references = merged.files)
          }
          saveNavigation()
        } else {
          _ui.update { it.copy(working = false, reviewPatchId = "") }
          openTask(owner)
        }
        notify("评语已加入原会话草稿并标记为已处理，确认后发送")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        closeReview()
        notify(e.message ?: "整理评语失败，请重试")
      } finally {
        _ui.update { it.copy(working = false) }
      }
    }
  }

  fun reviewPatch(id: String) {
    _ui.update {
      if (it.patches.any { p -> p.id == id }) it.copy(reviewPatchId = id) else it
    }
  }

  internal suspend fun loadPatchBody(id: String): Rows.Patch? = repo.patch(id)

  internal suspend fun loadEventDetail(event: Rows.Event): String =
    when {
      event.detailLoaded -> event.detail
      event.mergedIds.isNotEmpty() -> repo.eventDetails(event.mergedIds)
      else -> repo.eventDetail(event.id)
    }

  fun closeReview() {
    _ui.update { it.copy(reviewPatchId = "") }
  }

  fun setQuery(text: String) {
    _ui.update { it.copy(query = text) }
  }

  fun setEditorText(text:String) = editor.edit(text)
  internal suspend fun finishEdit(key: DraftKey, discard: Boolean) = editor.finishEdit(key, discard)

  fun deleteConversation(t: Rows.Task) {
    val s = _ui.value
    if (
      !s.canDelete(t) ||
        runByTask(t.id) != null ||
        runByLaunchKey(DraftKey(t.projectId, t.id)) != null
    ) {
      notify("请等待当前操作结束再删除")
      return
    }
    _ui.update { it.copy(deletingId = t.id) }
    viewModelScope.launch {
      var committed = false
      var focusTicket: Long? = null
      try {
        migrateDraft(t.projectId)
        val next =
          drafts.consume(DraftKey(t.projectId, t.id)) { repo.deleteConversation(t.projectId, t.id) }
        prefs.edit {
          remove(targetKey(t.projectId, t.id))
          remove(goalPlanKey(t.projectId, t.id))
          remove(planModeKey(t.projectId, t.id))
          remove(persistentKey(t.projectId, t.id))
          remove(contextUsageKey(t.id))
          remove(temporaryUsageKey(t.id))
        }
        turnDurations.clearTask(t.id)
        committed = true
        attachments.cleanAfterRemoval()
        reviews.forget(t.projectId, t.id)
        ++refreshGeneration
        val stamp = ++listsGeneration
        val active = _ui.value.project?.id == t.projectId && _ui.value.task?.id == t.id
        if (active) {
          focusTicket = ++navigation
          prefs.edit {
            if (next.isEmpty()) putBoolean("fresh.${t.projectId}", true)
            else remove("fresh.${t.projectId}")
          }
        }
        _ui.update { it.withoutConversation(t, next) }
        // No filesystem scan here: this commit changed history, not the workspace tree or patch
        // contents.
        if (active) {
          val target = next.takeIf(String::isNotEmpty)?.let { repo.task(it) }
          val d = drafts.load(DraftKey(t.projectId, next))
          val events = target?.let { repo.uiEvents(it.id) } ?: emptyList()
          val goal = savedTarget(t.projectId, target?.id)
          val goalPlan = savedPlan(t.projectId, target?.id)
          val planMode = savedPlanMode(t.projectId, target?.id)
          val scope = repo.editScopes.load(t.projectId, target?.id)
          val u = _ui.value
          val cost = historyCost(target)
          val targetPid = target?.profileId.orEmpty()
          val routeGroup = u.routeGroupFor(targetPid)
          val profile = u.profiles.find { it.id == targetPid }
          if (focusTicket == navigation && _ui.value.project?.id == t.projectId) {
            if (_ui.value.editScope.workDir != scope.workDir) editor.detach()
            _ui.update {
              it
                .transitionEditScope(scope)
                .copy(
                  task = target,
                  events = events,
                  turnDurations = turnDurations.load(target?.id),
                  targetGoal = goal,
                  goalPlan = goalPlan,
                  planMode = planMode,
                  persistentMode = savedPersistent(t.projectId, target?.id),
                  profileId = when {
                    routeGroup != null -> targetPid
                    profile != null -> profile.id
                    else -> it.profileId
                  },
                  modelId = when {
                    routeGroup != null -> routeGroup.enabledTargets.firstOrNull()?.model.orEmpty()
                    profile != null -> target?.model?.ifBlank { profile.model } ?: profile.model
                    else -> it.modelId
                  },
                  draft = d.body,
                  references = d.files,
                  projectLoading = false,
                )
                .restoreContext(cost)
                .projectVisibleRunState()
            }
            _ui.value.project?.takeIf { it.id == t.projectId }?.let { currentProject ->
              refreshWorkspaceDescription(currentProject, target?.id, scope)
            }
          }
        }
        val recent = repo.recentTasks()
        val tasks = repo.tasks(t.projectId)
        val project = repo.project(t.projectId)
        if (stamp == listsGeneration)
          _ui.update { u ->
            val all = u.projects.map { if (it.id == t.projectId) project ?: it else it }
            if (u.project?.id == t.projectId)
              u.copy(
                projects = all,
                project = project ?: u.project,
                tasks = tasks,
                recentTasks = recent,
              )
            else u.copy(projects = all, recentTasks = recent)
          }
        notify("会话已删除")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (focusTicket != null && focusTicket == navigation)
          _ui.update { it.copy(projectLoading = false) }
        notify((if (committed) "会话已删除，列表刷新失败：" else "删除失败：") + (e.message ?: "请重试"))
      } finally {
        _ui.update { it.copy(deletingId = "") }
      }
    }
  }

  fun home() {
    navigation++
    editor.detach()
    _ui.update { it.leaveWorkspace() }
    refresh()
  }

  private fun saveNavigation() {
    val s = _ui.value
    val p = s.project ?: return
    val savedFile =
      if (s.editScope.workDir.isBlank())
        s.editorPath.takeIf { s.editorRoot == s.fileRoot }.orEmpty().ifBlank { s.resumeFile }
      else p.lastFile
    viewModelScope.launch {
      try {
        navigationWrites.withLock {
          withContext(Dispatchers.IO) {
            repo.dao.navigation(p.id, s.tab, savedFile)
          }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        diagnostics.recordFailure("navigation-save", e)
        notify("导航状态保存失败")
      }
    }
  }

  fun refresh() {
    viewModelScope.launch {
      runCatching { refreshAll() }.onFailure { notify(it.message ?: "刷新失败") }
    }
  }

  private suspend fun refreshAll() {
    val stamp = ++listsGeneration
    val projects = repo.projects()
    val profiles = repo.profiles()
    val recent = repo.recentTasks()
    val routeGroups = repo.routing.routeGroups()
    val compactionModel = repo.routing.compactionModel()
    val subagentModel = repo.routing.subagentModel()
    val routeEfforts = repo.routing.routeEfforts()
    if (stamp != listsGeneration) return
    _ui.update {
      val validCurrent =
        profiles.any { p -> p.id == it.profileId } ||
          (RouteGroupIds.isRoute(it.profileId) &&
            routeGroups.any { g -> RouteGroupIds.toProfileId(g.id) == it.profileId })
      it.copy(
        projects = projects,
        profiles = profiles,
        recentTasks = recent,
        routeGroups = routeGroups,
        compactionModel = compactionModel,
        subagentModel = subagentModel,
        routeEfforts = routeEfforts,
        profileId =
          if (it.project != null && !validCurrent)
            profiles.firstOrNull()?.id.orEmpty()
          else it.profileId,
      )
    }
    _ui.value.project?.id?.let { refreshProject(it) }
  }

  private suspend fun refreshProject(id: String, preloadedTask: Rows.Task? = null) {
    val old = _ui.value
    if (old.project?.id != id) return
    val ticket = navigation
    val generation = ++refreshGeneration
    val project = repo.project(id) ?: return
    val tasks = repo.tasks(id)
    val bound = DirectoryScope.selected(project)
    val selected =
      if (old.freshConversation) null
      else
        tasks.find { it.id == old.task?.id }
          ?: tasks.find { it.id == project.lastTaskId }
          ?: tasks.firstOrNull()
    val reuseLive = !old.projectLoading && selected != null && old.task?.id == selected.id &&
      old.isTaskRunning(selected.id) && runtime.isTaskActive(selected.id)
    val task = if (reuseLive) old.task else selected?.let { row ->
      preloadedTask?.takeIf { it.id == row.id && it.projectId == id } ?: repo.task(row.id)
    }
    val patches = repo.uiPatches(id, old.patches)
    val editScope = repo.editScopes.load(id, task?.id)
    val diagnosis = repo.describeWorkspace(project, bound, phone.granted(), editScope)
    if (_ui.value.project?.id != id || navigation != ticket || generation != refreshGeneration)
      return
    // Refreshing the same conversation (e.g. after changing effort) must keep the
    // composer's choice. The task row records the *previous* request's model.
    val sameThread = !old.projectLoading && old.task?.id == task?.id
    val (profileId, selectedModel) = old.modelFor(project, task, sameThread)
    val needsDraft = old.projectLoading || old.task?.id != task?.id
    val draft = if (needsDraft) drafts.load(DraftKey(id, task?.id.orEmpty())) else null
    val events = if (reuseLive || task == null) emptyList()
      else turnEvents.withLivePreviews(repo.uiEvents(task.id, old.events))
    val targetGoal = savedTarget(id, task?.id)
    val goalPlan = savedPlan(id, task?.id)
    val planMode = savedPlanMode(id, task?.id)
    val cost = if (reuseLive) null else historyCost(task)
    val rootChanged = _ui.value.editScope.workDir != editScope.workDir
    if (rootChanged) editor.detach()
    _ui.update { u ->
      if (u.project?.id != id || navigation != ticket || generation != refreshGeneration) u
      else {
        val changed = sameThread && (u.profileId != old.profileId || u.modelId != old.modelId)
        // If we skipped loading the live thread, never replace its snapshot with placeholders,
        // even if the run finished while the workspace query was suspended.
        val liveRunning = reuseLive ||
          (task != null && !u.projectLoading && u.task?.id == task.id &&
            u.isTaskRunning(task.id) && runtime.isTaskActive(task.id))
        u.transitionEditScope(editScope)
          .copy(
            project = project,
            phoneAccess = if (sameThread && !planMode) u.phoneAccess else PhoneAccess(),
            profileId = if (changed) u.profileId else profileId,
            modelId = if (changed) u.modelId else selectedModel,
            tasks = tasks,
            patches = if (u.patches === old.patches) patches else u.patches,
            draft = draft?.body ?: u.draft,
            references = draft?.files ?: u.references,
            projectLoading = false,
            baseSystem = diagnosis.system,
            workspacePartial = false,
            workspaceSummary = diagnosis.summary,
            workspaceDiagnostics = diagnosis.json,
            workspaceRetryable = false,
            workspaceEmpty = false,
            task = if (liveRunning) u.task else task,
            events = if (liveRunning) u.events else events,
            targetGoal = targetGoal,
            goalPlan = goalPlan,
            planMode = planMode,
            persistentMode = savedPersistent(id, task?.id),
            turnDurations = if (liveRunning) u.turnDurations else turnDurations.load(task?.id),
          )
          .let { if (liveRunning) it else it.restoreContext(cost) }
          .projectVisibleRunState()
      }
    }
    val current = _ui.value
    if (
      current.project?.id == id &&
        navigation == ticket &&
        generation == refreshGeneration &&
        current.tab == 1 &&
        current.effectiveWorkDirectory
    ) {
      if (current.editScope.workDir.isBlank() && current.resumeFile.isNotBlank() && current.editorPath.isEmpty()) {
        editor.restoreWhenVisible()
      }
      listWorkspaceDirectory(_ui.value.directoryPath)
    }
  }

  fun openProject(
    id: String,
    taskId: String? = null,
    freshHome: Boolean = false,
    preloadedTask: Rows.Task? = null,
    onReady: (() -> Unit)? = null,
  ) {
    if (_ui.value.deletingId.isNotEmpty()) return
    val ticket = ++navigation
    viewModelScope.launch {
      runCatching {
          if (freshHome) repo.homeProject()
          val p = navigationWrites.withLock { repo.project(id) } ?: error("项目不存在")
          migrateDraft(id)
          val t =
            taskId?.let { threadId ->
              (preloadedTask?.takeIf { it.id == threadId && it.projectId == id } ?: repo.taskPreview(threadId))
                ?.takeIf { row -> row.projectId == id }
                ?: error("会话不存在")
            }
          if (ticket != navigation) return@launch
          if (t != null) {
            prefs.edit { remove("fresh.$id") }
            withContext(Dispatchers.IO) { repo.dao.selectThread(id, t.id) }
          }
          if (ticket != navigation) return@launch
          // A new-chat intent belongs to the navigation, not to the previous workspace. Carry it
          // across workspace selection so opening another project cannot silently restore its last
          // thread.
          if (taskId == null && (freshHome || _ui.value.freshConversation))
            prefs.edit { putBoolean("fresh.$id", true) }
          val fresh = taskId == null && prefs.getBoolean("fresh.$id", false)
          editor.detach()
          _ui.update { current ->
            current
              .leaveWorkspace()
              .copy(
                project = p,
                task = t,
                freshConversation = fresh,
                projectLoading = true,
                resumeFile =
                  if (!freshHome && taskId == null && DirectoryScope.selected(p)) p.lastFile else "",
                workspaceSummary = "正在打开工作目录…",
                profileId =
                  when {
                    current.hasTarget(p.profileId) -> p.profileId
                    else -> current.profiles.firstOrNull()?.id.orEmpty()
                  },
              )
          }
          refreshProject(id, preloadedTask)
          if (ticket == navigation && _ui.value.project?.id == id && onReady != null) {
            onReady()
            return@launch
          }
        }
        .onFailure {
          if (ticket == navigation) {
            _ui.update { it.copy(projectLoading = false) }
            notify(it.message ?: "无法打开项目")
          }
        }
    }
  }

  fun openTask(task: Rows.Task, preloadedTask: Rows.Task? = null) {
    if (_ui.value.deletingId.isNotEmpty() || _ui.value.busy) return
    if (_ui.value.project?.id != task.projectId) {
      openProject(task.projectId, task.id, preloadedTask = preloadedTask)
      return
    }
    val ticket = ++navigation
    _ui.update { it.copy(projectLoading = true) }
    viewModelScope.launch {
      try {
        val latest =
          preloadedTask?.takeIf { it.id == task.id && it.projectId == task.projectId }
            ?: repo.task(task.id)
            ?: error("会话已不存在")
        val events = turnEvents.withLivePreviews(repo.uiEvents(task.id, _ui.value.events))
        val draftKey = DraftKey(task.projectId, task.id)
        if (navigation != ticket || _ui.value.project?.id != task.projectId) return@launch
        withContext(Dispatchers.IO) { repo.dao.selectThread(task.projectId, task.id) }
        val targetGoal = savedTarget(task.projectId, task.id)
        val goalPlan = savedPlan(task.projectId, task.id)
        val planMode = savedPlanMode(task.projectId, task.id)
        val editScope = repo.editScopes.forTask(task.id)
        val project = repo.project(task.projectId)
        val diagnosis = project?.let {
          repo.describeWorkspace(it, DirectoryScope.selected(it), phone.granted(), editScope)
        }
        val liveRunning = _ui.value.isTaskRunning(latest.id) && runtime.isTaskActive(latest.id)
        val cost = if (liveRunning) null else historyCost(latest)
        // Serialize against consume() after the slow workspace lookups, not before them.
        val draft = drafts.load(draftKey)
        if (navigation != ticket || _ui.value.project?.id != task.projectId) return@launch
        ++refreshGeneration
        prefs.edit { remove("fresh.${task.projectId}") }
        val latestRoute = _ui.value.routeGroupFor(latest.profileId)
        val profile = _ui.value.profiles.find { it.id == latest.profileId }
        if (_ui.value.editScope.workDir != editScope.workDir) editor.detach()
        _ui.update {
          it
            .transitionEditScope(editScope)
            .copy(
              phoneAccess = PhoneAccess(),
              profileId = when {
                latestRoute != null -> latest.profileId
                profile != null -> profile.id
                else -> it.profileId
              },
              modelId = when {
                latestRoute != null -> latestRoute.enabledTargets.firstOrNull()?.model.orEmpty()
                profile != null ->
                  latest.model.takeIf { m -> m in ModelCatalog.decode(profile.modelsJson, profile.model) }
                    ?: profile.model
                else -> it.modelId
              },
              task = latest,
              events = events,
              targetGoal = targetGoal,
              goalPlan = goalPlan,
              planMode = planMode,
              persistentMode = savedPersistent(task.projectId, task.id),
              turnDurations = turnDurations.load(task.id),
              baseSystem = diagnosis?.system ?: it.baseSystem,
              workspaceSummary = diagnosis?.summary ?: it.workspaceSummary,
              workspaceDiagnostics = diagnosis?.json ?: it.workspaceDiagnostics,
              draft = draft.body,
              references = draft.files,
              tab = 0,
              projectLoading = false,
              freshConversation = false,
              reviewPatchId = "",
            )
            .restoreContext(cost)
            .projectVisibleRunState()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (ticket == navigation) {
          _ui.update { it.copy(projectLoading = false) }
          notify(e.message ?: "打开会话失败")
        }
      }
    }
  }

  fun forkConversation() {
    createConversationBranch(null)
  }

  fun forkConversationFrom(eventId: String) {
    createConversationBranch(eventId)
  }

  fun rewindConversation(eventId: String, revertFiles: Boolean = false) {
    val snapshot = _ui.value
    val source = snapshot.task ?: return
    if (
      snapshot.currentTaskRunning ||
        snapshot.currentTaskLaunching ||
        runByTask(source.id) != null ||
        snapshot.busy ||
        snapshot.projectLoading
    ) {
      notify("请等待当前会话结束后再回退")
      return
    }
    if (revertFiles && hasActiveRunInProject(source.projectId)) {
      notify("同一工作区有其他会话正在运行，请等待结束后再回退文件")
      return
    }
    val key = DraftKey(source.projectId, source.id)
    val ticket = navigation
    _ui.update { it.copy(working = true) }
    viewModelScope.launch {
      try {
        val result =
          drafts.consume(key) {
            repo.rewindConversation(source.projectId, source.id, eventId, revertFiles)
          }
        val task = result.task
        val prompt = result.prompt
        ++refreshGeneration
        prefs.edit {
          remove(contextUsageKey(source.id))
          remove(temporaryUsageKey(source.id))
          remove(goalPlanKey(source.projectId, source.id))
        }
        attachments.cleanAfterRemoval()
        val events = repo.uiEvents(source.id)
        val retainedDurations = turnDurations.retain(source.id, events)
        val patches = repo.uiPatches(source.projectId)
        reviews.prune(source.projectId, patches)
        val cost = historyCost(task)
        val tasks = repo.tasks(source.projectId)
        val recent = repo.recentTasks()
        _ui.update {
          if (it.task?.id == source.id && ticket == navigation)
            it
              .copy(
                task = task,
                tasks = tasks,
                recentTasks = recent,
                events = events,
                turnDurations = retainedDurations,
                patches = patches,
                draft = prompt,
                references = emptyList(),
                quotedSelection = null,
                quotedFeedback = "",
                quotedEntries = emptyList(),
                quotedOwnerToken = "",
                goalPlan = emptyList(),
                lastContextBudget = null,
                working = false,
                freshConversation = false,
                reviewPatchId = "",
                tab = 0,
              )
              .restoreContext(cost)
          else it.copy(working = false)
        }
        if (revertFiles) {
          val parts = mutableListOf<String>()
          if (result.undoneCount > 0) parts += "撤销 ${result.undoneCount} 项文件改动"
          if (result.discardedPendingCount > 0) parts += "取消 ${result.discardedPendingCount} 项待审查补丁"
          if (result.skippedConflicts.isNotEmpty())
            parts += "${result.skippedConflicts.size} 项因手动修改冲突未撤销"
          if (parts.isNotEmpty()) notify("已回退检查点：" + parts.joinToString("，"))
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        notify(e.message ?: "回退会话失败")
      } finally {
        _ui.update { it.copy(working = false) }
      }
    }
  }

  private fun createConversationBranch(forkEventId: String?) {
    val snapshot = _ui.value
    val source =
      snapshot.task
        ?: run {
          notify("先开始一段对话")
          return
        }
    if (
      snapshot.currentTaskRunning ||
        snapshot.currentTaskLaunching ||
        runByTask(source.id) != null ||
        snapshot.busy ||
        snapshot.projectLoading
    ) {
      notify("请等待当前会话结束后再分支")
      return
    }
    val ticket = navigation
    _ui.update { it.copy(working = true) }
    viewModelScope.launch {
      try {
        val latest = repo.task(source.id) ?: error("源会话已不存在")
        val events = repo.events(source.id)
        val (historyPrefix, eventPrefix, draft) =
          withContext(Dispatchers.Default) {
            branchContent(parseMessages(latest.history), events, forkEventId)
          }
        val branch = repo.createConversationBranch(source.id, historyPrefix, eventPrefix, draft)
        val goal = savedTarget(source.projectId, source.id)
        val planMode = savedPlanMode(source.projectId, source.id)
        val plan =
          if (eventPrefix.size == events.size) savedPlan(source.projectId, source.id)
          else emptyList()
        prefs.edit {
          if (goal.isBlank()) remove(targetKey(source.projectId, branch.id))
          else putString(targetKey(source.projectId, branch.id), goal)
          if (plan.isEmpty()) remove(goalPlanKey(source.projectId, branch.id))
          else putString(goalPlanKey(source.projectId, branch.id), GoalPlan.json(plan).toString())
          putBoolean(planModeKey(source.projectId, branch.id), planMode)
        }
        repo.editScopes.copyTask(source.id, branch.id)
        val tasks = repo.tasks(source.projectId)
        val recent = repo.recentTasks()
        _ui.update {
          it.copy(
            tasks = if (it.project?.id == source.projectId) tasks else it.tasks,
            recentTasks = recent,
            working = false,
          )
        }
        if (
          ticket == navigation &&
            _ui.value.project?.id == source.projectId &&
            _ui.value.task?.id == source.id
        )
          openTask(branch)
        notify(if (forkEventId == null) "已创建会话分支；项目文件仍与原会话共享" else "已从所选消息创建分支；原会话和项目文件保留")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        notify(e.message ?: "创建分支失败")
      } finally {
        _ui.update { it.copy(working = false) }
      }
    }
  }

  fun openHomeDirectory() {
    operation {
      val id = repo.homeProject()
      refreshAll()
      openProject(id)
    }
  }

  fun deleteProject(project: Rows.Project) {
    if (hasActiveRunInProject(project.id) || _ui.value.projectLoading) {
      notify("请先停止该工作区正在运行的任务")
      return
    }
    operation {
      if (_ui.value.project?.id == project.id) editor.awaitClosed()
      val projectTaskIds = repo.tasks(project.id).map { it.id }
      val clean = drafts.consumeProject(project.id) { editor.delete(project.id) }
      turnDurations.clearTasks(projectTaskIds)
      attachments.cleanAfterRemoval()
      reviews.forget(project.id)
      val targetPreferenceKeys =
        prefs.getAll().keys.filter {
          it.startsWith("target.${project.id}.") ||
            it.startsWith("targetplan.${project.id}.") ||
            it.startsWith("planmode.${project.id}.")
        }
      prefs.edit {
        remove("fresh.${project.id}")
        remove("draft.${project.id}")
        targetPreferenceKeys.forEach { remove(it) }
      }
      if (_ui.value.project?.id == project.id) {
        editor.detach()
        ++navigation
        _ui.update { it.leaveWorkspace() }
      }
      refreshAll()
      if (_ui.value.project == null) openProject(repo.homeProject())
      notify(if (clean) "工作区已删除" else "工作区已删除，私有文件清理失败")
    }
  }

  fun usePhoneReference(key: String) {
    if (!phone.granted() || runCatching { DeviceRef.parse(key) }.isFailure) {
      notify("请重新授权并选择手机文件")
      return
    }
    val s = _ui.value
    if (s.busy || s.projectLoading) return
    if (s.project != null) {
      setReferences((s.references + key).distinct())
      setTab(0)
      return
    }
    operation {
      val id = repo.browsingProject()
      refreshAll()
      openProject(id) {
        val u = _ui.value
        setReferences((u.references + key).distinct())
        setTab(0)
      }
    }
  }

  fun importPhoneFile(key: String) {
    val before = _ui.value
    if (before.projectLoading || before.currentTaskRunning || before.currentTaskLaunching) {
      notify("请等本轮结束再导入文件")
      return
    }
    val project = before.project?.takeIf { before.effectiveWorkDirectory }
    val scope = before.editScope
    operation {
      val ref = DeviceRef.parse(key)
      val file = if (project == null) repo.importHomeFile(phone.library, ref)
        else repo.importWorkspaceFile(phone.library, ref, project.id, scope)
      val state = _ui.value
      if (project != null && state.project?.id == project.id && state.task?.id == before.task?.id && state.editScope == scope) {
        if (state.tab == 1) listWorkspaceDirectory("")
        refreshWorkspaceDescription(project, state.task?.takeUnless { state.freshConversation }?.id, scope)
      }
      val target = if (project == null) "主目录" else scope.workDir.ifBlank { project.name }
      notify("已导入 $target · $file")
    }
  }

  fun newProject(name: String) {
    operation {
      val id = repo.createProject(name)
      refreshAll()
      openProject(id)
    }
  }

  fun renameProject(id: String, name: String) {
    operation {
      repo.renameProject(id, name)
      refreshAll()
    }
  }

  fun importDirectory(uri: Uri) {
    operation {
      val id = repo.importProject(uri)
      refreshAll()
      openProject(id)
      notify("工作区已打开")
    }
  }

  fun retryEmptyImport() {
    val project = _ui.value.project ?: return
    if (hasActiveRunInProject(project.id)) {
      notify("请先停止该工作区正在运行的请求")
      return
    }
    operation {
      try {
        repo.retryEmptyImport(project.id)
        notify("已重新导入源码；会话和项目保持不变")
      } finally {
        refreshAll()
      }
    }
  }

  fun importIntoEmptyProject(projectId: String, uri: Uri) {
    if (hasActiveRunInProject(projectId)) {
      notify("请先停止该工作区正在运行的请求")
      return
    }
    operation {
      try {
        repo.retryEmptyImport(projectId, uri)
        notify("源码已导入当前项目；原会话保留")
      } finally {
        refreshAll()
      }
    }
  }

  fun exportTo(uri: Uri) {
    val id = _ui.value.project?.id ?: return
    operation {
      repo.exportProject(id, uri)
      notify("项目工作副本已导出为 ZIP")
    }
  }

  private fun persistChoice(block: suspend () -> Unit) {
    viewModelScope.launch {
      try {
        block()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        diagnostics.recordFailure("model-selection", e)
        notify("模型设置保存失败，请重试")
      }
    }
  }

  fun selectProfile(id: String, model: String = "") {
    if (_ui.value.currentTaskRunning || _ui.value.currentTaskLaunching) {
      notify("请在本轮结束后切换模型")
      return
    }
    val routeGroup = _ui.value.routeGroupFor(id)
    if (routeGroup != null) {
      val selected = model.ifBlank { routeGroup.enabledTargets.firstOrNull()?.model.orEmpty() }
      _ui.update {
        it.copy(phoneAccess = PhoneAccess(), profileId = id, modelId = selected).restoreContext()
      }
      val project = _ui.value.project ?: return
      persistChoice { withContext(Dispatchers.IO) { repo.dao.selectModel(project.id, id, selected) } }
      return
    }
    val p = _ui.value.profiles.find { it.id == id } ?: return
    val selected = model.ifBlank { p.model }
    val historical = _ui.value.task?.takeIf { it.profileId == id }?.model
    if (selected !in ModelCatalog.decode(p.modelsJson, p.model) && selected != historical) return
    _ui.update {
      it.copy(phoneAccess = PhoneAccess(), profileId = id, modelId = selected).restoreContext()
    }
    val project = _ui.value.project ?: return
    persistChoice { withContext(Dispatchers.IO) { repo.dao.selectModel(project.id, id, selected) } }
  }

  fun selectEffort(value: String) {
    if (_ui.value.currentTaskRunning || _ui.value.currentTaskLaunching) return
    ReasoningEffort.validate(value)
    val id = _ui.value.profileId
    if (id.isBlank()) return
    if (RouteGroupIds.isRoute(id)) {
      val groupId = RouteGroupIds.groupId(id)
      val updated = repo.routing.saveRouteEffort(groupId, value)
      _ui.update { it.copy(routeEfforts = updated).recountContext() }
      return
    }
    persistChoice {
      withContext(Dispatchers.IO) { repo.dao.selectEffort(id, value) }
      refreshAll()
    }
  }

  internal fun importProfiles(choices: List<ProfileChoice>, onResult: (Int?) -> Unit) {
    if (_ui.value.busy) {
      onResult(null)
      return
    }
    operation {
      val added =
        try {
          repo.importProfiles(choices)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          onResult(null)
          return@operation
        }
      onResult(added)
      refreshAll()
      notify("已导入 $added 个模型连接")
    }
  }

  internal fun setDefaultUa(identity: ApiIdentity) {
    repo.identities.save(null, identity)
    _ui.update { it.copy(defaultUa = repo.identities.resolve(null)) }
  }

  fun saveProfile(
    id: String?,
    name: String,
    url: String,
    model: String,
    protocol: Protocol,
    key: String,
    window: Int?,
    models: List<String>,
    effort: String,
    identity: ApiIdentity? = id?.let(repo.identities::load),
    onSaved: () -> Unit,
  ) {
    operation {
      val saved =
        repo.saveProfile(id, name, url, model, protocol, key, window, models, effort, identity)
      refreshAll()
      selectProfile(saved, model)
      notify("API 配置已加密保存")
      onSaved()
    }
  }

  fun deleteProfile(id: String) {
    if (hasAnyActiveRun()) {
      notify("请等待当前请求结束")
      return
    }
    operation {
      repo.deleteProfile(id)
      repo.routing.removeProfile(id)
      if (_ui.value.profileId == id) _ui.update { it.copy(profileId = "") }
      refreshAll()
    }
  }

  fun saveRouteGroup(spec: RouteGroupSpec, onSaved: () -> Unit = {}) {
    val clean = spec.copy(name = spec.name.trim())
    val updated = repo.routing.upsertRouteGroup(clean)
    RouteHealthRegistry.default.resetGroup(clean.id)
    _ui.update { it.copy(routeGroups = updated) }
    notify("路由组「${clean.name}」已保存")
    onSaved()
  }

  fun deleteRouteGroup(groupId: String) {
    if (hasAnyActiveRun()) {
      notify("请等待当前请求结束")
      return
    }
    val routeProfileId = RouteGroupIds.toProfileId(groupId)
    val updated = repo.routing.deleteRouteGroup(groupId)
    RouteHealthRegistry.default.resetGroup(groupId)
    val nextCompaction = repo.routing.compactionModel()
    val nextSubagent = repo.routing.subagentModel()
    val nextEfforts = repo.routing.routeEfforts()
    _ui.update { ui ->
      val fallbackProfile =
        if (ui.profileId == routeProfileId) ui.profiles.firstOrNull()?.id.orEmpty() else ui.profileId
      val fallbackModel =
        if (ui.profileId == routeProfileId) ui.profiles.firstOrNull()?.model.orEmpty() else ui.modelId
      ui.copy(
        routeGroups = updated,
        compactionModel = nextCompaction,
        subagentModel = nextSubagent,
        routeEfforts = nextEfforts,
        profileId = fallbackProfile,
        modelId = fallbackModel,
      )
    }
    val project = _ui.value.project
    if (project != null && project.profileId == routeProfileId) {
      val fallback = _ui.value.profiles.firstOrNull()
      persistChoice {
        withContext(Dispatchers.IO) {
          repo.dao.selectModel(project.id, fallback?.id.orEmpty(), fallback?.model.orEmpty())
        }
      }
    }
    notify("路由组已删除")
  }

  fun resetRouteGroupHealth(groupId: String) {
    RouteHealthRegistry.default.resetGroup(groupId)
    notify("已重置路由组冷却状态")
  }

  fun testRouteGroup(
    spec: RouteGroupSpec,
    onProgress: (String) -> Unit,
    onDone: (String) -> Unit,
  ) {
    cancelProfileTest()
    val enabled = spec.enabledTargets
    if (enabled.isEmpty()) {
      onDone("请至少添加并启用 1 个节点后再测试")
      return
    }
    val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
      val owner = coroutineContext[Job]
      try {
        val client = ApiClient()
        val lines = mutableListOf<String>()
        var okCount = 0
        val totalStart = android.os.SystemClock.elapsedRealtime()
        for ((index, target) in enabled.withIndex()) {
          if (profileTestJob !== owner || !isActive) return@launch
          val profileName =
            _ui.value.profiles.firstOrNull { it.id == target.profileId }?.name ?: target.profileId
          onProgress("正在测试第 ${index + 1}/${enabled.size} 个节点：$profileName · ${target.model}…")
          val nodeStart = android.os.SystemClock.elapsedRealtime()
          val line =
            try {
              val raw = repo.config(target.profileId, target.model)
              val cfg =
                ApiConfig(
                  raw.id,
                  raw.name,
                  raw.baseUrl,
                  raw.model,
                  raw.protocol,
                  raw.key,
                  raw.protectedSecrets,
                  target.reasoningEffort.ifBlank { raw.reasoningEffort },
                  raw.identity,
                )
              client.test(cfg) { if (profileTestJob === owner && isActive) onProgress("$profileName · $it") }
              val elapsed = formatProbeMillis(android.os.SystemClock.elapsedRealtime() - nodeStart)
              okCount++
              "✓ #${index + 1} ${cfg.name} · ${cfg.model}（$elapsed）"
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              val elapsed = formatProbeMillis(android.os.SystemClock.elapsedRealtime() - nodeStart)
              val failure = generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is ApiFailure } as? ApiFailure
              val httpStatus = failure?.statusCode?.let { " HTTP $it" }.orEmpty()
              "✗ #${index + 1} $profileName · ${target.model}：${failureLabel(e)}$httpStatus（$elapsed）"
            }
          lines += line
        }
        if (profileTestJob === owner && isActive) {
          val totalElapsed = formatProbeMillis(android.os.SystemClock.elapsedRealtime() - totalStart)
          onDone("路由测试完成（$okCount/${enabled.size} 可用 · $totalElapsed）\n" + lines.joinToString("\n"))
        }
      } catch (e: CancellationException) {
        throw e
      } finally {
        if (profileTestJob === owner) profileTestJob = null
      }
    }
    profileTestJob = job
    job.start()
  }

  fun saveCompactionModel(config: RoleModelConfig) {
    repo.routing.saveCompactionModel(config)
    _ui.update { it.copy(compactionModel = config) }
    notify(if (config.isFollowCurrent) "压缩模型已设为跟随当前" else "专用压缩模型已保存")
  }

  fun saveSubagentModel(config: RoleModelConfig) {
    repo.routing.saveSubagentModel(config)
    _ui.update { it.copy(subagentModel = config) }
    notify(if (config.isFollowCurrent) "子组模型已设为跟随主对话" else "子组模型已更新，下一批派发即时生效")
  }

  fun testProfile(
    id: String?,
    name: String,
    url: String,
    model: String,
    protocol: Protocol,
    key: String,
    fetchModels: Boolean,
    effort: String = "",
    identity: ApiIdentity? = id?.let(repo.identities::load),
    onRetry: (String) -> Unit = {},
    onResult: (String, List<String>) -> Unit,
  ) {
    cancelProfileTest()
    if (url.isBlank()) {
      onResult("请输入 API Base URL", emptyList())
      return
    }
    val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
      val owner = coroutineContext[Job]
      try {
        val config = repo.testConfig(id, name, url.trim(), model, protocol, key, effort, identity)
        val client = ApiClient()
        val result = if (fetchModels) {
          val ids = client.models(config) { retry ->
            if (profileTestJob === owner && isActive) {
              onRetry("连接暂时失败，${(retry.delayMillis + 999) / 1000} 秒后重试（第 2/2 次）")
            }
          }
          val safe = withContext(Dispatchers.Default) { ids.map { config.redact(it) }.distinct() }
          "已读取 ${safe.size} 个模型" to safe
        } else client.test(config) { if (profileTestJob === owner && isActive) onRetry(it) } to emptyList<String>()
        if (profileTestJob === owner && isActive) onResult(result.first, result.second)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (profileTestJob === owner && isActive) {
          onResult("${failureLabel(e)}：${e.message ?: "请求失败"}", emptyList())
        }
      } finally {
        if (profileTestJob === owner) profileTestJob = null
      }
    }
    profileTestJob = job
    job.start()
  }

  fun cancelProfileTest() {
    val job = profileTestJob
    profileTestJob = null
    job?.cancel()
  }

  internal fun messagePrompt(d: ComposerDraft): String = d.body.ifBlank {
    when {
      d.files.any(ImageReference::video) -> "请查看视频。"
      d.files.any(ImageReference::matches) -> "请查看图片。"
      d.files.isNotEmpty() -> "请查看引用文件。"
      else -> ""
    }
  }

  fun submitTask() = submitEstimated(null)

  internal fun submitEstimated(preview: ContextBudget?) = submitMessage(preview, includeQuote = false)
  internal fun submitQuoted(preview: ContextBudget?) = submitMessage(preview, includeQuote = true)

  private val _recallDialog = MutableStateFlow<RecallChoice?>(null)
  internal val recallDialog = _recallDialog.asStateFlow()
  private var checkingRecall = false

  private fun submitMessage(preview: ContextBudget?, includeQuote: Boolean) {
    val s = _ui.value
    if (checkingRecall || s.submitting || s.mainStopped) return
    val ids = if ('-' in s.draft) recallIds(s.draft) else emptyList()
    if (ids.isEmpty() || s.profileId.isBlank()) {
      sendResolved(preview, includeQuote, null)
      return
    }
    if (s.currentTaskLaunching || s.projectLoading || s.busy) return
    val ticket = navigation
    fun unchanged(): Boolean {
      val now = _ui.value
      return navigation == ticket && s.composerKey == now.composerKey && s.draft == now.draft &&
        s.profileId == now.profileId && s.modelId == now.modelId && s.contextPolicy == now.contextPolicy &&
        s.references == now.references && s.activeChatQuote == now.activeChatQuote &&
        s.currentTaskRunning == now.currentTaskRunning && s.task?.id == now.task?.id
    }
    checkingRecall = true
    viewModelScope.launch {
      try {
        val cfg = protectedConfig(s.profileId, s.modelId)
        val limit = s.contextPolicy.requestLimit
        val remaining = limit - (preview?.decisionTokens ?: ContextTokens.text(s.draft))
        val source = repo.recallPreview(ids, s.draft, s.task?.id, cfg, minOf(limit / 4, remaining - 128))
        if (!unchanged()) return@launch
        val attach = if (source == null) null else {
          val choice = RecallChoice(source, "${cfg.name} · ${cfg.model}")
          _recallDialog.value = choice
          when (choice.answer.await()) {
            RecallAction.CANCEL -> return@launch
            RecallAction.PLAIN -> null
            RecallAction.ATTACH -> {
              if (source.excerpt.isBlank()) return@launch
              val exists = withContext(Dispatchers.IO) { repo.dao.taskPreview(source.id) != null }
              if (!exists) { notify("来源会话已删除，草稿已保留"); return@launch }
              source
            }
          }
        }
        if (!unchanged()) { notify("会话、模型或草稿已变化，请重新发送"); return@launch }
        sendResolved(if (attach == null) preview else preview?.withRecall(attach.tokens), includeQuote, attach)
      } catch (e: CancellationException) { throw e }
      catch (e: Exception) { notify("会话引用准备失败，草稿已保留：" + (e.message ?: "请重试").take(120)) }
      finally { _recallDialog.value = null; checkingRecall = false }
    }
  }

  private fun sendResolved(preview: ContextBudget?, includeQuote: Boolean, recall: RecallPreview?) {
    val s = _ui.value
    val project = s.project ?: return
    if (s.submitting || s.mainStopped) return
    val quote = if (includeQuote) s.activeChatQuote ?: return else null
    val body = if (quote != null) quotedMessageBody(quote.entries, s.draft) else s.draft
    if (s.currentTaskRunning) {
      val id = s.task?.id ?: return
      val deliver = runByTask(id)?.deliver
      if (!s.currentQueuedInputOpen || deliver == null || s.busy || s.projectLoading) {
        notify("当前任务暂不可追加，草稿已保留")
        return
      }
      val draft = ComposerDraft(s.draft,s.references.distinct())
      val prompt = messagePrompt(draft.copy(body = body))
      if (prompt.isBlank()) return
      _ui.update { it.copy(submittingIds = it.submittingIds + id) }
      viewModelScope.launch {
        try {
          if (!deliver(draft, prompt, quote, preview, recall)) notify("任务已结束，草稿已保留")
        } catch (e: CancellationException) { throw e }
        catch (_: ApiRequestStopped) { notify("未发送，草稿已保留") }
        catch (e: Exception) { notify(e.message ?: "追加失败，草稿已保留") }
        finally { _ui.update { it.copy(submittingIds = it.submittingIds - id) } }
      }
      return
    }
    if (localEnvironment.state.value.busy) {
      notify("编程环境正在准备，请稍后再发送")
      return
    }
    if (s.busy || s.deletingId.isNotEmpty() || s.projectLoading || s.currentTaskLaunching) {
      return
    }
    val previous =
      s.task?.takeIf { it.projectId == project.id && (!s.freshConversation || s.events.isNotEmpty()) }
    val launchKey = DraftKey(project.id, previous?.id.orEmpty())
    val prompt = messagePrompt(ComposerDraft(body,s.references)).ifBlank { return }
    if (s.profileId.isBlank()) {
      notify("请先添加并选择 API 配置")
      return
    }
    if (s.phoneAccess.screen && PhoneUseService.current.value == null) {
      notify("无障碍服务已断开，请在＋中关闭手机操作或重新连接")
      return
    }
    val usesPhoneScreen = !s.planMode && s.phoneAccess.screen
    val usesPhoneAccess = !s.planMode && s.phoneAccess.any
    val leaseId = java.util.UUID.randomUUID().toString()
    val stop = TaskStopSignal()
    val run =
      ActiveRun(
        leaseId = leaseId,
        projectId = project.id,
        launchKey = launchKey,
        stop = stop,
        usesPhoneScreen = usesPhoneScreen,
        usesPhoneAccess = usesPhoneAccess,
      )
    val startCheck =
      synchronized(runsLock) {
        when {
          previous != null && activeRuns.values.any { it.taskId == previous.id } -> "ALREADY_RUNNING"
          activeRuns.values.any { it.taskId.isBlank() && it.launchKey == launchKey } -> "LAUNCHING"
          usesPhoneScreen && activeRuns.values.any { it.usesPhoneScreen } -> "PHONE_BUSY"
          else -> {
            activeRuns[leaseId] = run
            "OK"
          }
        }
      }
    if (startCheck == "PHONE_BUSY") {
      notify("另一个会话正在使用手机操作，请等待结束后再开启")
      return
    }
    if (startCheck != "OK") return

    val refs = s.references.toList()
    val media = linkedMapOf<String, String>()
    val startTicket = navigation
    val (ids0, projects0, launching0) = activeRunSnapshot()
    _ui.update { ui ->
      ui.withRunState(
        runningIds = ids0,
        runningProjects = projects0,
        launchingKeys = launching0,
        phoneScreenOwnerId = phoneScreenOwnerId(),
      )
    }
    run.job =
      runtime.scope.launch {
        var taskId = ""
        var config: ApiConfig? = null
        var runOutcome = TaskState.FAILED
        var lastRoundOutcome: TaskState? = null
        try {
          stop.check()
          check(stop.operation { runtime.beginLease(leaseId, taskId = previous?.id.orEmpty()) != null }) {
            "无法启动任务前台服务，请回到应用前台重试"
          }
          stop.check()
          val c = stop.operation { protectedConfig(s.profileId, s.modelId) }
          config = c
          val effectiveScope = repo.editScopes.load(project.id, previous?.id)
          val effectiveWorkDir = !s.browseOnly || effectiveScope.workDir.isNotBlank()
          val phonePathResolver: (DeviceRef) -> String? = { ref -> phone.library.resolveFilePath(ref) }
          val inheritedPhoneKeys =
            if (previous != null && phone.granted())
              previous.references
                .lineSequence()
                .map { it.trim() }
                .filter { DeviceRef.isDevice(it) && !ImageReference.media(it) && it !in refs }
                .distinct()
                .toList()
            else emptyList()
          val (workspace, bundle) =
            stop.operation {
              withContext(Dispatchers.IO) {
                val w = repo.workspace(project, previous?.id, effectiveScope)
                suspend fun snapshot(path: String) =
                  photos.snapshot(path, w, phone.library).also { media[path] = it }
                w to
                  ReferenceBundle.read(
                    w,
                    refs,
                    phone.library,
                    workDirectory = effectiveWorkDir,
                    videoReader = { VideoFrames.sample(photos.file(snapshot(it))) },
                    imageReader = { photos.read(snapshot(it), w, phone.library) },
                    inheritedPhoneKeys = inheritedPhoneKeys,
                    editScope = effectiveScope,
                    phonePathResolver = phonePathResolver,
                  )
              }
            }
          stop.check()
          val pending =
            previous?.id?.let { repo.pendingPatches(it) }.orEmpty()
              .map { PatchDraft(it.id, it.path, it.before, it.after, it.baseHash) }
          stop.check()
          check(media.keys.toList() == refs.distinct().filter(ImageReference::media)) { "附件准备不完整" }
          val sent =
            drafts.consume(launchKey) {
              stop.check()
              repo.beginTurn(
                project,
                previous?.id,
                c,
                prompt,
                refs,
                media.values.toList(),
                body.isBlank(),
              )
            }
          _ui.update { it.withoutSubmittedQuote(quote) }
          val task = sent.task
          taskId = task.id
          val routedConfig = c.withStickyKey(taskId)
          val compactTarget = resolveCompactionTarget(routedConfig, strict = false)
          val initialSubConfig = resolveSubagentConfig(routedConfig)
          val extraSecrets = buildList {
            add(compactTarget.config.key)
            addAll(compactTarget.config.protectedSecrets)
            if (initialSubConfig != null) {
              add(initialSubConfig.key)
              addAll(initialSubConfig.protectedSecrets)
            }
          }
          val turnConfig = routedConfig.withExtraSecrets(extraSecrets)
          config = turnConfig
          synchronized(runsLock) { run.taskId = taskId }
          runtime.bindTask(leaseId, taskId)
          if (previous == null) {
            repo.editScopes.promoteDraftToTask(project.id, taskId)
          }
          val initial = sent.initial
          val sameContinuingTask = previous?.id == taskId
          val sameConfigAsPrevious =
            previous != null &&
              sameContinuingTask &&
              previous.profileId == c.id &&
              previous.protocol == c.protocol.name &&
              previous.model == c.model &&
              previous.baseUrl == Urls.base(c.baseUrl, c.protocol).toString() &&
              previous.reasoningEffort.ifBlank { "high" } == c.reasoningEffort.ifBlank { "high" }
          val priorServerUsage =
            if (sameConfigAsPrevious && !prefs.getBoolean(temporaryUsageKey(taskId), false))
              prefs.getInt(contextUsageKey(taskId), -1).takeIf { it > 0 }
            else null
          if (!sameConfigAsPrevious) prefs.edit {
            remove(contextUsageKey(taskId))
            remove(temporaryUsageKey(taskId))
          }
          prefs.edit {
            if (s.targetGoal.isBlank()) remove(targetKey(project.id, task.id))
            else putString(targetKey(project.id, task.id), s.targetGoal)
            if (s.goalPlan.isNotEmpty())
              putString(goalPlanKey(project.id, task.id), GoalPlan.json(s.goalPlan).toString())
            if (previous == null) {
              remove(targetKey(project.id, null))
              remove(goalPlanKey(project.id, null))
              putBoolean(planModeKey(project.id, task.id), s.planMode)
              remove(planModeKey(project.id, null))
              putBoolean(persistentKey(project.id, task.id), s.persistentMode)
              remove(persistentKey(project.id, null))
            }
          }
          val initialEvents = repo.uiEvents(taskId)
          val updatedTasks = repo.tasks(project.id)
          val updatedRecent = repo.recentTasks()
          val available = commandsAvailable()
          // The queue opens only after the agent has installed its bundle and receiver.
          val (ids1, projects1, launching1) = activeRunSnapshot()
          val screenOwner1 = phoneScreenOwnerId()
          val stillAtOrigin =
            navigation == startTicket &&
              _ui.value.project?.id == project.id &&
              _ui.value.composerKey == launchKey
          if (stillAtOrigin) ++refreshGeneration
          _ui.update { ui ->
            val nextOpenIds = ui.queuedInputOpenIds - taskId
            val nextCounts = ui.queuedMessageCounts + (taskId to 0)
            val nextBudgets = ui.liveContextBudgets - taskId
            val withLists =
              ui.copy(
                tasks = if (ui.project?.id == project.id) updatedTasks else ui.tasks,
                recentTasks = updatedRecent,
              )
            if (navigation == startTicket && ui.project?.id == project.id && ui.composerKey == launchKey) {
              val keepBaseline = sameConfigAsPrevious && ui.task?.id == taskId
              withLists
                .copy(
                  task = task,
                  contextCommands = available,
                  contextEnvironment = commands.environmentNote(),
                  measuredHistory = if (keepBaseline) ui.measuredHistory else null,
                  savedBudget = if (keepBaseline) ui.savedBudget else null,
                  usageTokens = if (keepBaseline) ui.usageTokens else null,
                  historyTokens = if (keepBaseline) ui.historyTokens else null,
                  contextTokensExact = if (keepBaseline) ui.contextTokensExact else false,
                  events = initialEvents,
                  turnDurations = if (ui.task?.id == taskId) ui.turnDurations else turnDurations.load(taskId),
                  freshConversation = false,
                  draft = "",
                  references = emptyList(),
                  tab = 0,
                )
                .withRunState(
                  runningIds = ids1,
                  runningProjects = projects1,
                  launchingKeys = launching1,
                  phoneScreenOwnerId = screenOwner1,
                  queuedMessageCounts = nextCounts,
                  queuedInputOpenIds = nextOpenIds,
                  liveContextBudgets = if (preview == null) nextBudgets else nextBudgets + (taskId to preview),
                )
            } else {
              withLists.withRunState(
                runningIds = ids1,
                runningProjects = projects1,
                launchingKeys = launching1,
                phoneScreenOwnerId = screenOwner1,
                queuedMessageCounts = nextCounts,
                queuedInputOpenIds = nextOpenIds,
                liveContextBudgets = nextBudgets,
              )
            }
          }
          prefs.edit { remove("fresh.${project.id}") }
          val taskLabel = task.prompt.lineSequence().firstOrNull { it.isNotBlank() }?.take(40).orEmpty()
          val coding =
            if (effectiveWorkDir && available)
              try {
                withContext(Dispatchers.IO) {
                  commands.forTurn(project.id, taskId, c, s.manualApproval, leaseId, taskLabel)
                }
              } catch (e: CancellationException) { throw e }
              catch (e: Exception) {
                if (runnerSettings.localMode) throw e
                notify("外部运行端配对不可用，本轮继续聊天；请在编程环境重新保存配对")
                null
              }
            else null
          val executionInfo = commands.environmentNote()
          val api =
            ApiClient(
              retryPolicy = if (s.persistentMode) RetryPolicy().persistent() else RetryPolicy.forMinutes(retryWindowMinutes),
              networkFailure = { stage, error ->
                diagnostics.network(
                  backgroundNetworkState(getApplication<Application>()).diagnostic()
                )
                diagnostics.recordFailure(stage, error)
              },
            )
          var turnPrompt = recall?.forModel(prompt) ?: prompt
          var turnRefs = refs
          var turnBundle = bundle.withConversationExcerpt(recall?.excerpt.orEmpty())
          var turnHistory = initial
          var turnId = sent.userEventId
          var turnTextLength: Int? = if (recall == null) sent.userTextLength else turnConfig.redact(turnPrompt).length
          var turnPending = pending.size
          var turnPatches = pending
          var turnPriorUsage = priorServerUsage
          while (true) {
            stop.check()
            val roundStop = TaskStopSignal()
            run.turnStop = roundStop
            val roundApi = api.child()
            val roundDevice =
              if (!s.planMode && s.phoneAccess.any)
                AndroidPhoneTools(s.phoneAccess, runtime, localEnvironment, roundStop, leaseId)
              else null
            val agent = Agent(roundApi, stop = roundStop)
            // Steer appends a user event, but does not start a second unit of work.
            var durationOwner = turnId
 run.activeAgent = agent
 retryPolicyOverrides[run.leaseId]?.let(agent::updateRetryPolicy)
            if (stop.requested) {
              roundStop.request()
              agent.requestStop()
            }
            try {
              withContext(Dispatchers.IO) {
                val turnPatchState =
                  formatRelevantPatchSummaryState(repo.patchSummaries(project.id), taskId, turnHistory)
                val roundCompactTarget = resolveCompactionTarget(turnConfig, strict = false)
                val roundCompactConfig =
                  if (repo.routing.compactionModel().isFollowCurrent) null
                  else roundCompactTarget.config.withStickyKey("compact:$taskId")
                val roundSinkConfig =
                  if (roundCompactConfig != null) {
                    turnConfig.withExtraSecrets(listOf(roundCompactConfig.key) + roundCompactConfig.protectedSecrets)
                  } else turnConfig
                val owner = DraftKey(project.id,taskId)
                val roundSink = turnEvents.sink(
                  taskId, project.id, roundSinkConfig, leaseId, onTerminalState = { lastRoundOutcome = it },
                ) { durationOwner = it }
                run.deliver = deliver@{ draft, body, sentQuote, additionPreview, additionRecall ->
                  if (stop.requested || run.activeAgent !== agent) return@deliver false
                  val copies = linkedMapOf<String,String>()
                  var committed = false
                  try {
                    val prepared = roundStop.operation {
                      withContext(Dispatchers.IO) {
                        suspend fun snapshot(path: String) = photos.snapshot(path,workspace,phone.library).also { copies[path] = it }
                        ReferenceBundle.read(workspace,draft.files,phone.library,workDirectory = effectiveWorkDir,
                          videoReader = { VideoFrames.sample(photos.file(snapshot(it))) },
                          imageReader = { photos.read(snapshot(it),workspace,phone.library) },
                          editScope = effectiveScope, phonePathResolver = phonePathResolver)
                      }
                    }
                    check(copies.keys.toList()==draft.files.filter(ImageReference::media)){"附件准备不完整"}
                    drafts.flush()
                    val input = additionRecall?.forModel(body) ?: body
                    agent.steerPrepared(input,prepared.withConversationExcerpt(additionRecall?.excerpt.orEmpty())) { id, messages ->
                      withContext(Dispatchers.Main.immediate + NonCancellable) {
                        roundStop.check()
                        check(drafts.load(owner)==draft){"草稿已更改，请重新发送"}
                        drafts.consume(owner) {
                          roundStop.check()
                          repo.commitAddition(owner,id,roundSinkConfig,body,draft,copies.values.toList(),messages) {
                             stop.check()
                             roundStop.check()
                           }
                        }
                        committed = true
                        durationOwner = id
                        _ui.update { current ->
                          val u = current.withoutSubmittedQuote(sentQuote)
                          if (u.composerKey == owner && u.draft==draft.body && u.references==draft.files)
                            u.copy(draft="",references=emptyList(),
                              liveContextBudgets = if (additionPreview == null) u.liveContextBudgets else u.liveContextBudgets + (owner.thread to additionPreview)) else u
                        }
                        // Publish before the agent creates its next reply. A display refresh cannot undo a commit.
                        try {
                          withContext(Dispatchers.IO) { roundSink.refreshEvents() }
                        } catch (error: Exception) {
                          diagnostics.recordFailure("追加消息刷新", error)
                        }
                      }
                    }
                  } finally {
                    if (!committed && copies.isNotEmpty()) withContext(NonCancellable + Dispatchers.IO) {
                      photos.discard(copies.values.filterNot { it in draft.files })
                    }
                  }
                }
                agent.run(
                  roundSinkConfig,
                  workspace,
                  TargetMode.turnPrompt(s.targetGoal, s.goalPlan, turnPrompt, s.planMode) +
                    turnPatchState,
                  turnRefs,
                  roundSink,
                  turnHistory,
                  s.contextPolicy,
                  turnPending,
                  WorkspaceContext(
                    project.name,
                    project.copyStatus,
                    project.originUri.isNotBlank(),
                    project.id,
                    phone.granted(),
                    effectiveScope,
                  ),
                  prepared = turnBundle,
                  onInputReady = {
                    synchronized(run.queueLock) {
                      if (!stop.requested && !roundStop.requested && run.activeAgent === agent) {
                        run.acceptingQueuedMessages = true
                        _ui.update { it.withRunState(queuedInputOpenIds = it.queuedInputOpenIds + taskId) }
                      }
                    }
                  },
                  workDirectory = effectiveWorkDir,
                   customSystem = SkillCatalog.composeUserInstructionsOrFallback(s.customSystem, s.skills),
                  coding = coding,
                  initialPatches = turnPatches,
                  targetMode = s.targetGoal.isNotBlank(),
                  targetContext = TargetMode.system(s.targetGoal, s.goalPlan, s.planMode),
                  turnId = turnId,
                  planMode = s.planMode,
                  userTextLength = turnTextLength,
                  phoneTools = roundDevice,
                  manualApproval = s.manualApproval,
                  priorUsageTokens = turnPriorUsage,
                  editScope = effectiveScope,
                  phonePathResolver = phonePathResolver,
                  environmentNote = executionInfo,
                  imageRuntime =
                    AndroidImageApiRuntime(
                      repo = repo,
                      photos = photos,
                      taskId = taskId,
                      workspace = workspace,
                      device = phone.library,
                      workDirectory = effectiveWorkDir,
                      editScope = effectiveScope,
                    ),
                  compactionConfig = roundCompactConfig,
                  compactionEffortExplicit = roundCompactTarget.explicitEffort,
                  compactionWindowTokens = roundCompactTarget.windowTokens,
                  subagentConfigProvider = { resolveSubagentConfig(roundSinkConfig) },
                )
              }
            } finally {
              synchronized(run.queueLock) {
                run.acceptingQueuedMessages = false
                _ui.update { it.withRunState(queuedInputOpenIds = it.queuedInputOpenIds - taskId) }
              }
              run.deliver = null
              if (run.activeAgent === agent) run.activeAgent = null
              if (run.turnStop === roundStop) run.turnStop = null
              val elapsed = runtime.workMillis(leaseId, android.os.SystemClock.elapsedRealtime())
              turnEvents.recordDuration(taskId, durationOwner, elapsed)
            }
            if (stop.requested) throw ApiRequestStopped()
            val queuedPrompt = takeQueuedMessage(run) ?: run {
              runOutcome = lastRoundOutcome ?: TaskState.COMPLETED
              break
            }
            val queuedTurn = stop.operation {
              repo.beginTurn(project, taskId, c, queuedPrompt, emptyList())
            }
            taskId = queuedTurn.task.id
            turnHistory = queuedTurn.initial
            turnPrompt = queuedPrompt
            turnRefs = emptyList()
            turnId = queuedTurn.userEventId
            runtime.nextQueuedTurn(leaseId)
            turnTextLength = queuedTurn.userTextLength
            val inherited = if(phone.granted()) queuedTurn.task.references.lineSequence()
              .map(String::trim).filter{DeviceRef.isDevice(it)&&!ImageReference.media(it)}.distinct().toList() else emptyList()
            turnBundle = stop.operation {
              withContext(Dispatchers.IO) {
                ReferenceBundle.read(workspace, emptyList(), phone.library, workDirectory = effectiveWorkDir,
                  inheritedPhoneKeys = inherited, editScope = effectiveScope, phonePathResolver = phonePathResolver)
              }
            }
            val currentPatches = repo.pendingPatches(taskId)
              .map { PatchDraft(it.id, it.path, it.before, it.after, it.baseHash) }
            turnPatches = currentPatches
            turnPending = currentPatches.size
            turnPriorUsage = prefs.getInt(contextUsageKey(taskId), -1).takeIf {
              it > 0 && !prefs.getBoolean(temporaryUsageKey(taskId), false)
            }
            val queuedEvents = repo.uiEvents(taskId)
            _ui.update { ui ->
              val updated =
                ui.withRunState(queuedInputOpenIds = ui.queuedInputOpenIds - taskId)
              if (updated.project?.id == project.id && updated.task?.id == taskId)
                updated.copy(task = queuedTurn.task, events = queuedEvents, draft = "")
                  .projectVisibleRunState()
              else updated
            }
          }
        } catch (_: ApiRequestStopped) {
          runOutcome = TaskState.CANCELLED
          withContext(NonCancellable) {
            if (taskId.isNotBlank()) repo.state(taskId, TaskState.CANCELLED, "用户停止")
            notify("任务已停止")
          }
        } catch (e: CancellationException) {
          runOutcome = TaskState.CANCELLED
          withContext(NonCancellable) {
            if (taskId.isNotBlank())
              repo.state(taskId, TaskState.CANCELLED, "用户停止")
            notify("任务已停止")
          }
          throw e
        } catch (e: Exception) {
          runOutcome = TaskState.FAILED
          val message = config?.redact(e.message ?: "任务失败") ?: e.message ?: "任务失败"
          if (taskId.isNotBlank()) repo.state(taskId, TaskState.FAILED, message)
          notify(message)
        } finally {
          if (taskId.isBlank() && media.isNotEmpty())
            withContext(NonCancellable + Dispatchers.IO) {
              // A Room commit may have completed before cancellation reached its caller.
              runCatching {
                val retained =
                  repo.dao
                    .messageMedia()
                    .flatMap { requireNotNull(EventMedia.decode(it)).keys }
                    .toSet()
                photos.discard(media.values.filter { it !in refs && it !in retained })
              }
            }
          completeRun(run, runOutcome)
        }
      }
  }

  private fun takeQueuedMessage(run: ActiveRun): String? = synchronized(run.queueLock) {
    val taskId = run.taskId
    val prompt = run.queuedMessages.removeFirstOrNull()
    val remaining = run.queuedMessages.size
    if (prompt == null) {
      run.acceptingQueuedMessages = false
      if (taskId.isNotBlank()) {
        _ui.update { ui ->
          ui.withRunState(
            queuedInputOpenIds = ui.queuedInputOpenIds - taskId,
            queuedMessageCounts = ui.queuedMessageCounts - taskId,
          )
        }
      }
    } else if (taskId.isNotBlank()) {
      _ui.update { ui ->
        ui.withRunState(queuedMessageCounts = ui.queuedMessageCounts + (taskId to remaining))
      }
    }
    prompt
  }

  private suspend fun completeRun(run: ActiveRun, outcome: TaskState? = null) =
    withContext(NonCancellable) {
      val taskId = run.taskId
      runCatching { runtime.finishLease(run.leaseId, outcome) }
        .onFailure { diagnostics.recordFailure("task-service-stop", it) }
      try {
 runCatching { refreshCompletedRun(run) }
          .onFailure {
            diagnostics.recordFailure("task-final-refresh", it)
            notify("任务已结束，界面刷新失败；记录保留，可重新打开会话")
          }
      } finally {
        val remainingPrompts = synchronized(run.queueLock) {
          run.acceptingQueuedMessages = false
          run.queuedMessages.toList().also { run.queuedMessages.clear() }
        }
        if (taskId.isNotBlank()) replyStreams.clearTask(taskId)
        run.activeAgent = null
        run.turnStop = null
        run.job = null
 synchronized(runsLock) { activeRuns.remove(run.leaseId) }
 retryPolicyOverrides.remove(run.leaseId)
        val (ids, projects, launching) = activeRunSnapshot()
        val screenOwner = phoneScreenOwnerId()
        var restoredVisibleDraft = false
        _ui.update { u ->
          val nextCounts = if (taskId.isNotBlank()) u.queuedMessageCounts - taskId else u.queuedMessageCounts
          val nextOpen = if (taskId.isNotBlank()) u.queuedInputOpenIds - taskId else u.queuedInputOpenIds
          val nextBudgets = if (taskId.isNotBlank()) u.liveContextBudgets - taskId else u.liveContextBudgets
          val viewingFinished = taskId.isNotBlank() && u.project?.id == run.projectId && u.task?.id == taskId
          val restoredDraft =
            if (viewingFinished && remainingPrompts.isNotEmpty()) {
              restoredVisibleDraft = true
              (remainingPrompts + listOfNotNull(u.draft.takeIf(String::isNotBlank))).joinToString("\n\n")
            } else u.draft
          val base =
            u.copy(draft = restoredDraft, stoppedMainIds = u.stoppedMainIds - taskId, submittingIds = u.submittingIds - taskId)
              .withRunState(
                runningIds = ids,
                runningProjects = projects,
                launchingKeys = launching,
                phoneScreenOwnerId = screenOwner,
                queuedMessageCounts = nextCounts,
                queuedInputOpenIds = nextOpen,
                liveContextBudgets = nextBudgets,
              )
          if (viewingFinished && base.phoneAccess.any) base.copy(phoneAccess = PhoneAccess()).recountContext()
          else base
        }
        if (remainingPrompts.isNotEmpty() && taskId.isNotBlank()) {
          if (restoredVisibleDraft) stage(_ui.value)
          else runCatching { drafts.prependQueued(DraftKey(run.projectId, taskId), remainingPrompts) }
        }
      }
    }

 private suspend fun refreshCompletedRun(run: ActiveRun) {
  val taskId = run.taskId
  if (taskId.isBlank()) return
  val before = _ui.value
  val visible = before.project?.id == run.projectId && before.task?.id == taskId
  val task = if (visible) repo.task(taskId) else null
  val events = if (visible) repo.uiEvents(taskId, before.events) else null
  val cost =
   if (task != null && _ui.value.project?.id == run.projectId && _ui.value.task?.id == taskId) historyCost(task)
   else null
  val recent = repo.recentTasks()
  val tasks = repo.tasks(run.projectId)
  val project = repo.project(run.projectId)
  _ui.update { ui ->
   val viewingProject = ui.project?.id == run.projectId
   val viewingTask = viewingProject && ui.task?.id == taskId
   val next = ui.copy(
    recentTasks = recent,
    tasks = if (viewingProject) tasks else ui.tasks,
    project = if (viewingProject) project ?: ui.project else ui.project,
    projects = if (project == null) ui.projects else ui.projects.map { if (it.id == project.id) project else it },
    task = if (viewingTask && task != null) task else ui.task,
    events = if (viewingTask) events?.let { turnEvents.withLivePreviews(it) } ?: ui.events else ui.events,
   )
   if (viewingTask && task != null) next.restoreContext(cost).projectVisibleRunState() else next
  }
 }

 fun cancelSubagent(eventId: String) {
    val current = runByTask(_ui.value.task?.id)
    if (current?.activeAgent?.cancelSubagent(eventId) == true) notify("已停止该子组")
  }

  fun cancelAllSubagents() {
    val count = runByTask(_ui.value.task?.id)?.activeAgent?.cancelAllSubagents() ?: 0
    if (count > 0) {
      notify("已停止 $count 个子组")
    }
  }

  private fun stopRun(run: ActiveRun, force: Boolean, notifyUser: Boolean = true): Boolean {
    val agent = run.activeAgent
    if (run.stop.requested) {
      if (force) agent?.requestStop()
      return false
    }
    val keepWorkers = !force && agent != null && !run.isCompaction
    synchronized(run.queueLock) { run.acceptingQueuedMessages = false }
    _ui.update { ui ->
      ui.copy(stoppedMainIds = ui.stoppedMainIds + run.taskId)
        .withRunState(queuedInputOpenIds = ui.queuedInputOpenIds - run.taskId)
    }
    if (keepWorkers) agent?.requestMainStop() else agent?.requestStop()
    run.stop.request()
    run.turnStop?.request()
    if (notifyUser && keepWorkers && agent?.hasActiveSubagents() == true) notify("主任务已停，子组继续")
    runtime.stopApproval(run.leaseId)
    return true
  }

  fun cancelTask(force: Boolean = false) {
    val current = _ui.value
    val target =
      runByTask(current.task?.id)
        ?: runByLaunchKey(current.composerKey)
        ?: if (current.currentTaskLaunching) synchronized(runsLock) {
          activeRuns.values.lastOrNull { it.launchKey == current.composerKey }
        } else null
        ?: if (current.project == null) {
          synchronized(runsLock) { activeRuns.values.lastOrNull() }
        } else null
    if (target == null) {
      if (localEnvironment.state.value.busy) {
        localEnvironment.cancelSetup()
      }
      return
    }
    stopRun(target, force)
  }

  fun cancelTask(taskId: String, force: Boolean = false) {
    val run =
      runByTask(taskId)
        ?: synchronized(runsLock) {
          activeRuns.values.firstOrNull { it.taskId.isBlank() && it.launchKey.thread == taskId }
        }
        ?: return
    stopRun(run, force)
  }

  fun cancelAllTasks(force: Boolean = false) {
    val runs = synchronized(runsLock) { activeRuns.values.toList() }
    if (runs.isEmpty()) {
      localEnvironment.cancelSetup()
      return
    }
    if (runs.size == 1 && !force) {
      stopRun(runs.first(), force = false)
      return
    }
    notify(if (runs.size > 1) "正在停止 ${runs.size} 个任务…" else "正在停止请求…")
    runs.forEach { stopRun(it, force = true, notifyUser = false) }
    runtime.stopApproval(null)
    if (force && localEnvironment.state.value.busy) localEnvironment.cancelSetup()
  }

  fun showRunning(targetTaskId: String? = null) {
    val current = _ui.value
    val id =
      targetTaskId?.takeIf { it.isNotBlank() }
        ?: runtime.status.value.approval?.taskId?.takeIf { it.isNotBlank() }
        ?: when {
          current.currentTaskRunning && current.tab != 0 -> current.task?.id.orEmpty()
          current.otherRunningIds.isNotEmpty() -> current.otherRunningIds.last()
          else -> current.activeRunningIds.lastOrNull().orEmpty()
        }
    if (id.isBlank()) return
    if (current.task?.id == id) {
      setTab(0)
      return
    }
    val preview =
      current.tasks.firstOrNull { it.id == id }
        ?: current.recentTasks.firstOrNull { it.id == id }
    viewModelScope.launch {
      try {
        val target = preview ?: repo.task(id) ?: return@launch
        openTask(target, preloadedTask = if (preview == null) target else null)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        diagnostics.recordFailure("running-task-open", e)
        notify("运行记录暂时无法打开")
      }
    }
  }

  fun applyPatch(id: String) {
    operation {
      try {
        repo.applyPatch(id)
        settleTask(id)
        notify("补丁已应用")
      } finally {
        refreshAll()
      }
    }
  }

  fun rejectPatch(id: String) {
    operation {
      repo.rejectPatch(id)
      settleTask(id)
      notify("补丁已拒绝")
      refreshAll()
    }
  }

  fun undoPatch(id: String) {
    operation {
      try {
        notify(repo.undoPatch(id))
      } finally {
        refreshAll()
      }
    }
  }

  fun retryPatchRecovery() {
    operation {
      try {
        val failed =
          repo.recoverPatches { _, e -> diagnostics.recordFailure("patch-recovery", e) }
        notify(if (failed == 0) "已恢复中断的补丁状态" else "仍有 $failed 项补丁恢复失败，请查看详情")
      } finally {
        refreshAll()
      }
    }
  }

  private suspend fun settleTask(patchId: String) {
    withContext(Dispatchers.IO) {
      repo.dao.patch(patchId)?.let { repo.dao.settleApprovals(it.taskId) }
    }
  }

  private fun operation(block: suspend () -> Unit) {
    if (_ui.value.busy || _ui.value.deletingId.isNotEmpty()) return
    _ui.update { it.copy(working = true) }
    viewModelScope.launch {
      try {
        block()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        notify(e.message ?: "操作失败")
      } finally {
        _ui.update { it.copy(working = false) }
      }
    }
  }

  override fun onCleared() {
    if (reviewBookInitialized) reviewBook.flushSync()
    editor.detach()
    val jobs =
      synchronized(runsLock) {
        activeRuns.values.mapNotNull { it.job }.also { activeRuns.clear() }
      }
    jobs.forEach { it.cancel() }
    replyStreams.clear()
  }
}

internal fun formatRelevantPatchSummaryState(
  approvals: List<dev.andcode.workbench.data.Store.PatchSummary>,
  currentTaskId: String?,
  history: List<Message>,
  maxItems: Int = 15,
): String {
  if (approvals.isEmpty()) return ""
  val priorUserContent =
    history.asSequence().filter { it.role == "user" }.joinToString("\n") { it.content }
  val selected = LinkedHashMap<String, dev.andcode.workbench.data.Store.PatchSummary>()
  for (patch in approvals) {
    if (patch.status == "PENDING") {
      selected[patch.id] = patch
    }
  }
  if (!currentTaskId.isNullOrBlank()) {
    for (patch in approvals) {
      if (patch.taskId != currentTaskId || patch.id in selected) continue
      val line = "${patch.id} · ${patch.path} · ${patch.status}"
      if (!priorUserContent.contains(line)) {
        selected[patch.id] = patch
      }
    }
  }
  if (selected.isEmpty()) return ""
  return "\n\n[当前工作副本的补丁状态；本轮以此为准，请按需重读文件]\n" +
    selected.values.take(maxItems).joinToString("\n") {
      "${it.id} · ${it.path} · ${it.status}" + if (it.taskId == currentTaskId) "" else "（其他会话，仅提示）"
    }
}

internal fun formatRelevantPatchState(
  approvals: List<Rows.Patch>,
  currentTaskId: String?,
  history: List<Message>,
  maxItems: Int = 15,
): String {
  if (approvals.isEmpty()) return ""
  val priorUserContent =
    history.asSequence().filter { it.role == "user" }.joinToString("\n") { it.content }
  val selected = LinkedHashMap<String, Rows.Patch>()
  for (patch in approvals) {
    if (patch.status == "PENDING") {
      selected[patch.id] = patch
    }
  }
  if (!currentTaskId.isNullOrBlank()) {
    for (patch in approvals) {
      if (patch.taskId != currentTaskId || patch.id in selected) continue
      val line = "${patch.id} · ${patch.path} · ${patch.status}"
      if (!priorUserContent.contains(line)) {
        selected[patch.id] = patch
      }
    }
  }
  if (selected.isEmpty()) return ""
  return "\n\n[当前工作副本的补丁状态；本轮以此为准，请按需重读文件]\n" +
    selected.values.take(maxItems).joinToString("\n") {
      "${it.id} · ${it.path} · ${it.status}" + if (it.taskId == currentTaskId) "" else "（其他会话，仅提示）"
    }
}

