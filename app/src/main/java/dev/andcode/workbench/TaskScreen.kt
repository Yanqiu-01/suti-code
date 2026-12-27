package dev.andcode.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import kotlinx.coroutines.flow.collect
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

internal data class ThreadActions(
  val newConversation: () -> Unit,
  val openTask: (dev.andcode.workbench.data.Rows.Task) -> Unit,
  val setDraft: (String) -> Unit,
  val toggleReference: (String) -> Unit,
  val selectProfile: (String) -> Unit,
  val submitTask: () -> Unit,
  val cancelTask: () -> Unit,
  val reviewPatch: (String) -> Unit,
  val compactContext: (String) -> Unit,
  val deleteConversation: (dev.andcode.workbench.data.Rows.Task) -> Unit,
  val setReferences: (List<String>) -> Unit,
  val library: LibraryActions? = null,
  val selectModel: (String, String) -> Unit = { _, _ -> },
  val selectEffort: (String) -> Unit = {},
  val setTargetGoal: (String) -> Unit = {},
  val setPersistentMode: (Boolean) -> Unit = {},
  val setPlanMode: (Boolean) -> Unit = {},
  val forkConversation: () -> Unit = {},
  val rewindConversation: (String, Boolean) -> Unit = { _, _ -> },
  val notify: (String) -> Unit = {},
  val forkFrom: (String) -> Unit = {},
  val copyMessage: (String) -> Unit = {},
  val cancelSubagent: (String) -> Unit = {},
  val referenceLoader: ReferenceLoader? = null,
  val phoneSettings: () -> Unit = {},
  val pickPhotos: () -> Unit = {},
  val updateEditScope: (dev.andcode.core.EditScope) -> Unit = {},
  val quotePhotos: (DraftKey,String) -> Boolean = { _, _ -> true },
  val setQuote: ((String) -> Unit)? = null,
  val clearQuote: () -> Unit = {},
  val setQuoteFeedback: ((DraftKey, String) -> Unit)? = null,
  val setQuoteEntryFeedback: ((DraftKey, String, String) -> Unit)? = null,
  val removeQuoteEntry: ((DraftKey, String) -> Unit)? = null,
  val submitQuoted: ((dev.andcode.core.ContextBudget?) -> Unit)? = null,
  val cancelWorkers: () -> Unit = {},
  val estimate: @Composable (String) -> Pair<Int,String>? = { null },
  val submitEstimated: ((dev.andcode.core.ContextBudget?) -> Unit)? = null,
  val dropChatImage: ((ChatMedia, java.io.File) -> Unit)? = null,
  val loadEventDetail: (suspend (dev.andcode.workbench.data.Rows.Event) -> String)? = null,
  val saveFiles: FileSaveActions? = null,
)

@Composable
internal fun TaskScreen(
  s: WorkbenchUi,
  model: WorkbenchModel,
  onManageConnections: () -> Unit,
  library: LibraryActions,
  onExport: () -> Unit = {},
  pickPhotos: () -> Unit = {},
) {
  val clipboard = LocalClipboardManager.current
  var phoneDialog by rememberSaveable { mutableStateOf(false) }
  if (phoneDialog)
    androidx.compose.ui.window.Dialog(onDismissRequest = { phoneDialog = false }) {
      HighRefreshDialogWindow()
      Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.background,
      ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 650.dp)) {
          Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text("手机工具", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(
              onClick = { phoneDialog = false },
              modifier = Modifier.testTag("phone-done"),
            ) {
              Text("完成")
            }
          }
          PhoneToolsPanel(s, model::selectPhoneAccess, model::cancelTask)
        }
      }
    }
  // Keep chat composed behind the exact revision. The project Changes page still
  // owns the cumulative, cross-turn file history.
  if (s.tab == 0 && s.reviewPatchId.isNotEmpty()) {
    val patch = s.patches.firstOrNull { it.id == s.reviewPatchId }
    if (patch != null) {
      LaunchedEffect(s.project?.id, s.patches) {
        s.project?.let { model.reviews.prune(it.id, s.patches) }
      }
      ReviewDetail(
        PatchFileGroup(patch.path, listOf(patch)), s, model.reviews, model::closeReview,
        model::prepareReview, model::applyPatch, model::rejectPatch, model::undoPatch,
        loadPatch = model::loadPatchBody,
      )
    }
  }
  val actions =
    ThreadActions(
      newConversation = model::newConversation,
      openTask = model::openTask,
      setDraft = model::setDraft,
      quotePhotos = model::quotePhotos,
      setQuote = model::setChatQuote,
      clearQuote = model::clearChatQuote,
      setQuoteFeedback = model::setQuoteFeedback,
      setQuoteEntryFeedback = model::setQuoteEntryFeedback,
      removeQuoteEntry = model::removeQuoteEntry,
      submitQuoted = model::submitQuoted,
      cancelWorkers = model::cancelAllSubagents,
      toggleReference = model::toggleReference,
      selectProfile = { model.selectProfile(it) },
      submitTask = model::submitTask,
      submitEstimated = model::submitEstimated,
      cancelTask = { model.cancelTask() },
      cancelSubagent = model::cancelSubagent,
      reviewPatch = model::reviewPatch,
      compactContext = model::compactContext,
      deleteConversation = model::deleteConversation,
      setReferences = model::applyPickedReferences,
      referenceLoader = model::referenceFiles,
      estimate = { prompt -> pendingEstimate(s, model, prompt) },
      library = library,
      selectModel = model::selectProfile,
      selectEffort = model::selectEffort,
      setTargetGoal = model::setTargetGoal,
      setPlanMode = model::setPlanMode,
      setPersistentMode = model::setPersistentMode,
      forkConversation = model::forkConversation,
      rewindConversation = model::rewindConversation,
      notify = model::notify,
      forkFrom = model::forkConversationFrom,
      copyMessage = { text ->
        runCatching { clipboard.setText(AnnotatedString(text)) }
          .onSuccess { model.notify("已复制") }.onFailure { model.notify("复制失败，请分段选择文字") }
      },
      phoneSettings = { phoneDialog = true },
      pickPhotos = pickPhotos,
      updateEditScope = model::updateEditScope,
      dropChatImage = { item, file ->
        s.composerKey?.let { key -> model.applyChatImage(key, item, file, false) }
      },
      loadEventDetail = model::loadEventDetail,
      saveFiles = rememberFileSaveActions(model),
    )
  val workspace: (() -> dev.andcode.core.Workspace)? =
    remember(s.project?.id, s.task?.id, s.effectiveWorkDirectory, s.editScope) {
      val current = s.project
      if (current != null && s.effectiveWorkDirectory) ({ model.repo.workspace(current, s.task?.id, s.editScope) }) else null
    }
  key(s.project?.id, s.task?.id) {
    ReplyDestinations(workspace, { model.openFile(it) }, model::notify, model.phone.library) {
      val runtime by model.runtime.status.collectAsStateWithLifecycle()
      val taskRuntime = remember(runtime, s.task?.id) { runtime.forTask(s.task?.id) }
      ThreadView(s, actions, onManageConnections, model.replyStreams, onExport = onExport, runtime = taskRuntime)
    }
  }
}

@Composable
internal fun ReplyDestinations(
  workspace: (() -> dev.andcode.core.Workspace)?,
  openFile: (String) -> Unit,
  notify: (String) -> Unit,
  device: dev.andcode.core.DeviceLibrary? = null,
  content: @Composable () -> Unit,
) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val linkScope = rememberCoroutineScope()
  var htmlPreview by remember(workspace) { mutableStateOf<Pair<String, java.io.File>?>(null) }
  var mediaPreview by remember(workspace) { mutableStateOf<Pair<ChatMedia, java.io.File>?>(null) }
  htmlPreview?.let { (path, file) ->
    HtmlPreviewDialog(
      path = path,
      file = file,
      workspaceRoot = runCatching { workspace?.invoke()?.root }.getOrNull(),
      onOpenSource = { openFile(path) },
      onNotify = notify,
      onDismiss = { htmlPreview = null },
    )
  }
  mediaPreview?.let { (media, file) ->
    StandaloneMediaPreviewDialog(item = media, file = file, onDismiss = { mediaPreview = null })
  }
  val onReplyLink: (ReplyLink) -> Unit = remember(workspace, openFile, notify, context) {
    { link ->
      if (link.web) {
        runCatching {
          context.startActivity(
            android.content.Intent(
              android.content.Intent.ACTION_VIEW,
              android.net.Uri.parse(link.value),
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
          )
        }.onFailure { notify("无法打开链接：${link.value}") }
      } else {
        val openWorkspace = workspace
        if (openWorkspace == null) {
          notify("当前为只读会话，无法打开工作区文件：${link.value}")
        } else {
          linkScope.launch {
            val resolved =
              kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { openWorkspace().resolve(link.value) }.getOrNull()
              }
            if (resolved == null || !resolved.isFile) {
              notify("工作区中未找到文件：${link.value}")
            } else if (link.html) {
              htmlPreview = link.value to resolved
            } else {
              val media = link.media()
              if (media != null) mediaPreview = media to resolved
              else openFile(link.value)
            }
          }
        }
      }
    }
  }
  CompositionLocalProvider(
    LocalMediaWorkspace provides workspace,
    LocalDraftDevice provides device,
    LocalReplyLinkHandler provides onReplyLink,
  ) {
    content()
  }
}

@Composable
internal fun CompactError(message: String, title: String, tag: String) {
  var truncated by remember(tag, message) { mutableStateOf(false) }
  var expanded by rememberSaveable(tag, message) { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  Surface(
    color = colors.errorContainer.copy(alpha = .78f),
    shape = InkLayout.row,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
  ) {
    Row(Modifier.padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.weight(1f).padding(vertical = 8.dp)) {
        ChatSelection {
          Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onErrorContainer,
            maxLines = 3,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            onTextLayout = { truncated = it.hasVisualOverflow },
          )
        }
      }
      if (truncated) TextButton(onClick = { expanded = true }) { Text("查看详情") }
    }
  }
  if (expanded) AlertDialog(
    onDismissRequest = { expanded = false },
    title = { Text(title) },
    text = {
      SelectionContainer {
        Text(
          message,
          Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).testTag("$tag-details"),
          style = MaterialTheme.typography.bodySmall,
        )
      }
    },
    confirmButton = { TextButton(onClick = { expanded = false }) { Text("关闭") } },
  )
}

private data class TranscriptEdge(
  val atLatest: Boolean,
  val scrolling: Boolean,
  val rowCount: Int,
  val viewport: androidx.compose.ui.unit.IntSize,
  val latestSize: Int?,
)

@Composable
internal fun ThreadView(
  s: WorkbenchUi,
  actions: ThreadActions,
  onManageConnections: () -> Unit,
  streams: ReplyStreams? = null,
  imeInsets: WindowInsets = WindowInsets.ime,
  onExport: () -> Unit = {},
  runtime: RuntimeStatus = RuntimeStatus(),
) {
  val task = s.task
  val here = s.currentTaskRunning
  val effectiveRuntime = remember(runtime, task?.id) {
    if (runtime.runs.isEmpty()) runtime else runtime.forTask(task?.id)
  }
  var picking by rememberSaveable(s.project?.id, task?.id, s.browseOnly) { mutableStateOf(false) }
  var editingScope by rememberSaveable(s.project?.id, task?.id) { mutableStateOf(false) }
  var targetDialog by rememberSaveable(s.project?.id, task?.id) { mutableStateOf(false) }
  var targetEntryMode by rememberSaveable(s.project?.id, task?.id) { mutableStateOf(false) }
  var contextDetails by rememberSaveable(s.project?.id, task?.id) { mutableStateOf(false) }
  var rewind by rememberSaveable(s.project?.id, task?.id) { mutableStateOf(false) }
  var rewindEvent by rememberSaveable(s.project?.id, task?.id) { mutableStateOf<String?>(null) }
  var quotedText by remember(s.composerKey) { mutableStateOf("") }
  var localQuoteFeedback by remember(s.composerKey, quotedText) { mutableStateOf("") }
  var indexDialog by rememberSaveable(s.project?.id, task?.id) { mutableStateOf(false) }
  val (highlights, toggleHighlight) = rememberThreadHighlights(task?.id)
  val list = key(s.project?.id, task?.id) { rememberLazyListState() }
  if (picking) {
    ReferencePicker(
      s,
      actions.setReferences,
      { picking = false },
      actions.library,
      actions.referenceLoader,
    )
    return
  }
  if (editingScope && actions.library != null) {
    EditScopePicker(
      initialScope = s.editScope,
      storage = actions.library.storage,
      onApply = actions.updateEditScope,
      onClose = { editingScope = false },
    )
    return
  }
  if (targetDialog) {
    TargetModePane(
      s.targetGoal,
      here || s.currentTaskLaunching || s.busy || s.projectLoading,
      actions.setTargetGoal,
      { actions.setTargetGoal("") },
      { targetDialog = false },
    )
    return
  }
  if (rewind) {
    RewindPane(
      s,
      { eventId, revertFiles ->
        rewind = false
        actions.rewindConversation(eventId, revertFiles)
      },
      { rewind = false },
    )
    return
  }
  rewindEvent?.let { id ->
    val impact = remember(s.events, s.patches, id) { rewindCheckpointImpact(s, id) }
    RewindConfirmation(
      !here && !s.currentTaskLaunching && !s.busy && !s.projectLoading,
      impact,
      { rewindEvent = null },
      { revertFiles ->
        rewindEvent = null
        targetEntryMode = false
        actions.rewindConversation(id, revertFiles)
      },
    )
  }
  val activityState = if (here) "RUNNING" else task?.state
  val target = s.targetGoal.isNotBlank()
  val work = remember(s.events, activityState, task?.id, target, s.patches, here) {
    threadWork(
      transcript(s.events, activityState, s.patches),
      task?.id,
      pinCurrent = !target,
      live = here,
    )
  }
  val items = work.items
  val showWork = here && effectiveRuntime.active
  val liveTurnId = if (showWork) work.turnId else null
  val durationTargets = remember(items, s.turnDurations, liveTurnId) {
    computeTurnDurations(items, s.turnDurations, liveTurnId)
  }
  val priorTokens = remember(s.events) { computeTurnPriorTokens(s.events) }
  val liveCompaction = remember(s.events, task?.id, showWork) {
    if (showWork && task != null) activeCompaction(s.events, task.id) else null
  }
  val isCompacting = showWork && (liveCompaction != null || effectiveRuntime.phase == "正在压缩上下文")
  val liveLabel = remember(items, effectiveRuntime, showWork, isCompacting) {
    when {
      !showWork -> ""
      effectiveRuntime.approval != null || effectiveRuntime.retryAt > 0L || effectiveRuntime.networkWarning.isNotBlank() -> "已用时"
      isCompacting -> "压缩中"
      (items.lastOrNull() as? TranscriptItem.Reply)?.e?.status == "RUNNING" -> "回复中"
      items.any { it is TranscriptItem.Activity && it.liveSubagents > 0 } -> "子组运行中"
      (items.lastOrNull() as? TranscriptItem.Activity)?.active != null -> "工作中"
      else -> "思考中"
    }
  }
  val replyWorkspace = LocalMediaWorkspace.current
  val replyLayouts = remember(s.project?.id, task?.id, replyWorkspace) { LongReplyLayouts() }
  val readyReplies = replyLayouts.ready
  val liveReplyId = remember(items) {
    (items.findLast { it is TranscriptItem.Reply && it.e.status == "RUNNING" }
      as? TranscriptItem.Reply)?.e?.id
  }
  val liveReplyStream = remember(streams, liveReplyId) { liveReplyId?.let { streams?.observe(it) } }
  val liveReplyText = liveReplyStream?.collectAsStateWithLifecycle()?.value
  val liveReplyTexts = remember(liveReplyId, liveReplyText) {
    if (liveReplyId != null && liveReplyText != null) mapOf(liveReplyId to liveReplyText) else emptyMap()
  }
  val chatLayout = remember(items, readyReplies, liveReplyTexts) { chatListLayout(items, readyReplies, liveReplyTexts) }
  val firstUserKey = remember(items) { items.firstOrNull { it is TranscriptItem.User }?.key }
  val replyAfterActivityKeys = remember(items) {
    buildSet {
      for (i in 1 until items.size) {
        if (items[i] is TranscriptItem.Reply && items[i - 1] is TranscriptItem.Activity) add(items[i].key)
      }
    }
  }
  val currentLayout by rememberUpdatedState(chatLayout)
  suspend fun prepareReply(reply: TranscriptItem.Reply) {
    replyLayouts.prepare(reply, replyWorkspace) { currentLayout.visibleKeys(list) }
  }
  val logicalTurns = remember(items, highlights) { buildThreadTurns(items, highlights) }
  val turns = remember(logicalTurns, chatLayout.itemOffsets) {
    logicalTurns.map { it.copy(reversedIndex = chatLayout.itemOffsets[it.reversedIndex]) }
  }
  val taskPatches =
    remember(s.patches, task?.id) {
      if (task == null) emptyList() else s.patches.filter { it.taskId == task.id }
    }
  val artifactsSummary =
    remember(taskPatches, turns, highlights) {
      SessionArtifactsSummary(
        patchCount = taskPatches.size,
        codeTurnCount = turns.count { it.hasCode },
        highlightCount = highlights.size,
        pendingPatchCount = taskPatches.count { it.status == "PENDING" },
      )
    }
  val jumpScope = rememberCoroutineScope()
  var jumpJob by remember(task?.id) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
  fun atLatest() = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
  var following by rememberSaveable(s.project?.id, task?.id) { mutableStateOf(atLatest()) }
  val readerScroll = remember(list) {
    object : NestedScrollConnection {
      override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && consumed.y != 0f) following = atLatest()
        return Offset.Zero
      }
    }
  }
  fun pinLatestEdge() {
    if (following && !list.isScrollInProgress) list.requestScrollToItem(0)
  }
  fun safeJumpTo(targetIndex: Int) {
    val targetKey = chatLayout.rows.getOrNull(targetIndex)?.key ?: return
    jumpJob?.cancel()
    if (targetIndex == 0) {
      following = true
      list.requestScrollToItem(0)
      return
    }
    following = false
    jumpJob =
      jumpScope.launch {
        val row = currentLayout.indexOf(targetKey)
        if (row < 0) return@launch
        val distance = kotlin.math.abs(list.firstVisibleItemIndex - row)
        if (distance <= 4) list.animateScrollToItem(row)
        else list.scrollToItem(row)
      }
  }
  if (indexDialog) {
    ThreadIndexDialog(
      turns = turns,
      patches = taskPatches,
      onJumpTurn = { turn -> safeJumpTo(turn.reversedIndex) },
      onReviewPatch = actions.reviewPatch,
      onDismiss = { indexDialog = false },
    )
  }
  val scheme = MaterialTheme.colorScheme
  val runCommand: (String) -> Unit = command@{ raw ->
    val parsed = WorkbenchCommands.parse(raw)
    if (parsed != null && (s.currentTaskRunning || s.currentTaskLaunching) && parsed.command.name !in setOf("/context","/help","/new")) {
      actions.notify("请在当前任务结束后使用此命令")
      return@command
    }
    if (parsed?.command?.name == "/goal" && parsed.argument.isNotBlank()) {
      val goal =
        runCatching { TargetMode.validate(parsed.argument) }
          .getOrElse {
            actions.notify(it.message ?: "目标无效")
            return@command
          }
      actions.setTargetGoal(goal)
      actions.setDraft(goal)
      actions.submitTask()
      return@command
    }
    if (parsed != null && !(parsed.command.name == "/goal" && parsed.argument.isBlank()))
      actions.setDraft("")
    if (parsed == null) actions.notify("未知命令：${raw.trim().substringBefore(' ')}")
    else
      when (parsed.command.name) {
        "/compact" ->
          if (task == null) actions.notify("当前会话还没有可压缩的内容")
          else actions.compactContext(parsed.argument)
        "/context" -> contextDetails = true
        "/goal" -> {
          targetEntryMode = true
          actions.setDraft("")
        }
        "/rewind" ->
          if (task == null || rewindableUserEvents(s).isEmpty()) actions.notify("当前会话没有可回退的历史节点")
          else rewind = true
        "/fork" -> if (task == null) actions.notify("先开始一段对话，再创建分支") else actions.forkConversation()
        "/new" -> actions.newConversation()
        "/export" -> if (s.browseOnly) actions.notify("只读会话不能导出项目") else onExport()
        "/help" -> actions.setDraft("/")
      }
  }
  val dragState = remember(s.project?.id, task?.id) { ChatImageDragState() }
  var threadRootOrigin by remember { mutableStateOf(Offset.Zero) }
  CompositionLocalProvider(
    LocalChatImageDrag provides dragState,
    LocalDropChatImage provides actions.dropChatImage,
  ) {
  Box(
    Modifier.fillMaxSize()
      .onGloballyPositioned { threadRootOrigin = it.positionInRoot() }
      .testTag("thread-view"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      Modifier.widthIn(max = InkLayout.readingWidth)
        .fillMaxWidth()
        .fillMaxHeight()
        .windowInsetsPadding(imeInsets)
    ) {
      if (s.browseOnly)
        Text(
          "只读会话",
          Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
          style = MaterialTheme.typography.labelMedium,
          color = scheme.onSurfaceVariant,
        )
      if (target || work.pinned.isNotEmpty()) {
        key(task?.id, work.turnId, target) {
          BoxWithConstraints(Modifier.fillMaxWidth()) {
            TargetGoalCard(
              s.targetGoal,
              { targetDialog = true },
              Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
              if (target) s.goalPlan else work.pinned,
              live = here && task?.state == "RUNNING" && !s.planMode,
              state = task?.state.orEmpty(),
              detailHeight = (maxHeight - 285.dp).coerceIn(52.dp, 200.dp),
              onExpandedChange = { pinLatestEdge() },
            )
          }
        }
      }
      if (
        task?.state == "FAILED" &&
          task.error.isNotBlank() &&
          s.events.none { it.kind == "assistant" && it.status == "FAILED" && it.detail.contains(task.error) }
      )
        CompactError(task.error, "运行错误", "task-error")
      Box(Modifier.weight(1f).fillMaxWidth()) {
        if (s.projectLoading && items.isEmpty())
          CircularProgressIndicator(
            Modifier.size(22.dp).align(Alignment.Center),
            strokeWidth = 2.dp,
          )
        else if (
          items.isEmpty() && !here && s.targetGoal.isBlank() && task?.error.isNullOrBlank()
        ) {
          BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (maxHeight >= 110.dp)
              Column(
                Modifier.testTag("home-art").padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
              ) {
                if (this@BoxWithConstraints.maxHeight >= 210.dp)
                  androidx.compose.foundation.Image(
                    androidx.compose.ui.res.painterResource(R.drawable.ink_paper),
                    contentDescription = null,
                    modifier =
                      Modifier.widthIn(max = 312.dp).fillMaxWidth().aspectRatio(312f / 112f),
                  )
                Row(
                  Modifier.padding(top = 12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Glyph("brand", Modifier.size(34.dp))
                  Text(
                    "AndCode",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                  )
                }
              }
          }
        } else
          key(task?.id) {
            val userKeys = remember(s.events) {
              s.events.filter { it.kind == "user" }.map { it.id to it.detail }
            }
            // Rewind is unavailable during a run. Do not parse the entire chat per tool update.
            val prompts by
              produceState<Map<String, String>>(emptyMap(), if (here) null else task?.history, userKeys, here) {
                if (here) return@produceState
                value =
                  kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    val history =
                      runCatching { dev.andcode.core.parseMessages(task?.history.orEmpty()) }
                        .getOrDefault(emptyList())
                    conversationBranchPoints(history, s.events).associate {
                      it.event.id to it.prompt
                    }
                  }
              }
            val patchesById = remember(s.patches) { s.patches.associateBy { it.id } }
            val owners =
              remember(s.events) {
                var userId = ""
                s.events.associate {
                  if (it.kind == "user") userId = it.id
                  it.id to userId
                }
              }
            fun messageActions(event: dev.andcode.workbench.data.Rows.Event): MessageActions {
              val owner = owners[event.id].orEmpty()
              val text =
                if (event.kind == "user") prompts[event.id] ?: event.detail else event.detail
              val idle = !s.busy && !s.projectLoading
              val branch = idle && !here && !s.currentTaskLaunching && task != null && owner in prompts
              fun currentText() = if (event.status == "RUNNING") streams?.latest(event.id) ?: text else text
              val latestText = currentText()
              return MessageActions(
                rewindEnabled = branch,
                editEnabled = idle && text.isNotEmpty(),
                rewind = { rewindEvent = owner },
                fork = { actions.forkFrom(event.id) },
                copy = { actions.copyMessage(currentText()) },
                edit = {
                  targetEntryMode = false
                  actions.setDraft(currentText())
                },
                highlighted = event.id in highlights,
                toggleHighlight = { toggleHighlight(event.id) },
                quoteAsk =
                  if (latestText.isNotBlank() || event.kind == "user") {
                    ask@{
                      val key = s.composerKey ?: return@ask
                      if(event.taskId != key.thread || !actions.quotePhotos(key,owner)) return@ask
                      targetEntryMode = false
                      val snippet = currentText().trim().take(2_000)
                      actions.setQuote?.invoke(snippet) ?: run { quotedText = snippet }
                    }
                  } else null,
              )
            }
            // Reversed layout pins the latest item at index zero and preserves the reader's anchor
            // when scrolling back.
            TranscriptGallery(items) {
            LazyColumn(
              Modifier.fillMaxSize().nestedScroll(readerScroll).testTag("chat-transcript"),
              reverseLayout = true,
              state = list,
              contentPadding =
                PaddingValues(
                  start = if (turns.size >= 4) InkLayout.gutter + 6.dp else InkLayout.gutter,
                  end = InkLayout.gutter,
                  top = 12.dp,
                  bottom = 12.dp,
                ),
              verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Bottom),
            ) {
              items(chatLayout.rows, key = { it.key }) { row ->
                val part = row.item
                when (part) {
                  is TranscriptItem.User -> {
                    val turnGap = if (firstUserKey != null && part.key != firstUserKey) Modifier.padding(top = 14.dp) else Modifier
                    Box(turnGap) {
                      MessageRow(part.e, true, streams, messageActions(part.e), part.media)
                    }
                  }
                  is TranscriptItem.Reply -> {
                    if (row.reply == ReplyMount.Pending)
                      LaunchedEffect(part.e.detail, part.shownMedia, replyLayouts) { prepareReply(part) }
                    MessageRow(
                      part.e,
                      false,
                      streams,
                      messageActions(part.e),
                      shownMedia = part.shownMedia,
                      workDurationMs = durationTargets.replyDurations[part.e.id] ?: 0L,
                      priorTokens = priorTokens[part.e.id] ?: TokenAccum(),
                      replyMount = row.reply,
                      afterActivity = part.key in replyAfterActivityKeys,
                    )
                  }
                  is TranscriptItem.Activity -> {
                    val latestActivity = part.key == items.lastOrNull()?.key
                    ActivityRow(
                      part,
                      streams,
                      durationMs = durationTargets.activityDurations[part.key] ?: 0L,
                      priorTokens = priorTokens,
                      onStopSubagent = actions.cancelSubagent,
                      liveRuntime = if (latestActivity && showWork) effectiveRuntime else null,
                      onDisclosureChange = { pinLatestEdge() },
                      onStepCollapse = { pinLatestEdge() },
                      loadEventDetail = actions.loadEventDetail,
                      saveFiles = actions.saveFiles,
                    )
                  }
                  is TranscriptItem.Note -> ChatSelection {
                    Text(part.e.title, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                  }
                  is TranscriptItem.Plan -> Unit
                  is TranscriptItem.Results -> TurnResults(part, patchesById, actions.reviewPatch)
                  is TranscriptItem.Review -> Unit
                }
              }
            }
            }
            PreserveTranscriptAnchor(list, chatLayout, ::prepareReply)
            // In a reversed list, an item's offset is measured from the bottom. When a reply
            // grows below the reader, preserve the distance from its top, not its bottom.
            LaunchedEffect(list) {
              var previous: Triple<Any,Int,Int>? = null
              snapshotFlow {
                val index = list.firstVisibleItemIndex
                val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                val offset = list.firstVisibleItemScrollOffset
                val content = currentLayout.rows.getOrNull(index)
                if (following || row == null || list.isScrollInProgress || (index == 0 && offset == 0) ||
                    content?.key != row.key || content.reply != null || content.item !is TranscriptItem.Reply) null
                else Triple(row.key, row.size, offset)
              }.collect { current ->
                val old = previous
                previous = current
                if (current != null && old != null && current.first == old.first && !list.isScrollInProgress) {
                  val growth = current.second - old.second
                  val delta = (old.third + growth).coerceAtLeast(0) - current.third
                  if (growth != 0 && delta != 0) list.scrollBy(delta.toFloat())
                }
              }
            }
            val away by remember(list) {
              derivedStateOf {
                list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0
              }
            }
            val activeTurn by remember(turns) {
              derivedStateOf {
                if (turns.isEmpty()) null
                else {
                  val visibleTop = list.layoutInfo.visibleItemsInfo.maxOfOrNull { it.index }
                    ?: list.firstVisibleItemIndex
                  turns.lastOrNull { it.reversedIndex >= visibleTop } ?: turns.first()
                }
              }
            }
            val showStickyPrompt by remember(turns) {
              derivedStateOf {
                val cur = activeTurn ?: return@derivedStateOf false
                val visibleIndices = list.layoutInfo.visibleItemsInfo.map { it.index }
                away &&
                  turns.size >= 2 &&
                  visibleIndices.isNotEmpty() &&
                  cur.reversedIndex !in visibleIndices
              }
            }
            // A committed user event can arrive together with the first tool or assistant row.
            val latestUserId = remember(s.events) { s.events.lastOrNull { it.kind == "user" }?.id }
            var followedUserId by remember(list) { mutableStateOf(latestUserId) }
            LaunchedEffect(list, latestUserId) {
              if (latestUserId == null || latestUserId == followedUserId) return@LaunchedEffect
              jumpJob?.cancel()
              following = true
              list.scrollToItem(0)
              followedUserId = latestUserId
            }
            // Observe measured geometry, not text or object hashes. A reverse list normally stays
            // pinned by itself, including when sections of a long reply are mounted asynchronously.
            LaunchedEffect(list) {
              var previous: TranscriptEdge? = null
              snapshotFlow {
                val info = list.layoutInfo
                TranscriptEdge(atLatest(), list.isScrollInProgress, info.totalItemsCount,
                  info.viewportSize, info.visibleItemsInfo.firstOrNull { it.index == 0 }?.size)
              }.collect { edge ->
                val old = previous
                previous = edge
                if (edge.scrolling || edge.rowCount == 0) return@collect
                if (edge.atLatest) {
                  following = true
                } else if (following && old != null) {
                  val remeasured = old.rowCount != edge.rowCount || old.viewport != edge.viewport ||
                    (edge.latestSize != null && edge.latestSize != old.latestSize)
                  // Accessibility scrolls can move the list without dispatching nested touch input.
                  if (remeasured && !list.isScrollInProgress) list.requestScrollToItem(0)
                  else following = false
                }
              }
            }
            StickyPromptAnchor(
              turns = turns,
              activeTurn = activeTurn,
              visible = showStickyPrompt,
              onJump = { turn -> safeJumpTo(turn.reversedIndex) },
              modifier = Modifier.align(Alignment.TopCenter),
            )
            ThreadMinimapRail(
              turns = turns,
              activeTurnNumber = activeTurn?.number ?: turns.lastOrNull()?.number ?: 0,
              onJump = { turn -> safeJumpTo(turn.reversedIndex) },
              modifier = Modifier.align(Alignment.CenterStart),
            )
            if (away) {
              FilledTonalIconButton(
                onClick = { safeJumpTo(0) },
                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp).size(36.dp).semantics { contentDescription = "回到最新" },
              ) {
                Glyph("down", Modifier.size(16.dp))
              }
            }
          }
      }
      val showArtifacts = artifactsSummary.any && (items.isNotEmpty() || taskPatches.isNotEmpty())
      val liveReply = remember(s.events, task?.id, showWork, liveCompaction) {
        if (showWork && task != null) liveCompaction ?: activeReply(s.events, task.id) else null
      }
      val liveTurnCompleted = remember(s.events, task?.id, showWork, isCompacting) {
        if (showWork && task != null && !isCompacting) computeTurnAccum(s.events, task.id) else TokenAccum()
      }
      if (showArtifacts || showWork) {
        Row(
          Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Box(Modifier.weight(1f)) {
            if (showArtifacts) SessionArtifactsPill(artifactsSummary, onClick = { indexDialog = true })
          }
          if (showWork) {
            key(task?.id, liveTurnId, effectiveRuntime.startedElapsedMs, isCompacting) {
              LiveWorkStatus(
                effectiveRuntime,
                liveLabel,
                liveReply,
                streams,
                Modifier.widthIn(max = if (isCompacting) 240.dp else 204.dp),
                turnCompletedTokens = liveTurnCompleted,
              )
            }
          }
        }
      }
      task?.id?.let { effectiveRuntime.runs[it]?.pendingImport }?.let { pending ->
        InlineImportCard(pending)
      }
      Composer(
        s,
        actions,
        here,
        targetEntryMode,
        { targetEntryMode = it },
        onManageConnections,
        { picking = true },
        {
          if (actions.library != null) editingScope = true
          else actions.notify("手机存储访问不可用")
        },
        contextDetails,
        { contextDetails = it },
        { targetDialog = true },
        runCommand,
        quotedText = s.activeQuote.ifBlank { quotedText },
        onClearQuote = { quotedText = ""; actions.clearQuote() },
        quoteFeedback = if (s.activeQuote.isNotBlank()) s.quotedFeedback else localQuoteFeedback,
        onQuoteFeedback = { text ->
          val owner = s.composerKey
          if (owner != null && actions.setQuoteFeedback != null) actions.setQuoteFeedback.invoke(owner, text)
          else localQuoteFeedback = text
        },
        quoteEntries = s.activeQuoteEntries.ifEmpty {
          if (quotedText.isNotBlank()) listOf(QuoteEntry(id = "local", text = quotedText, feedback = localQuoteFeedback))
          else emptyList()
        },
        onQuoteEntryFeedback = { id, text ->
          val owner = s.composerKey
          when {
            owner != null && actions.setQuoteEntryFeedback != null -> actions.setQuoteEntryFeedback.invoke(owner, id, text)
            owner != null && actions.setQuoteFeedback != null -> actions.setQuoteFeedback.invoke(owner, text)
            else -> localQuoteFeedback = text
          }
        },
        onRemoveQuoteEntry = { id ->
          val owner = s.composerKey
          if (owner != null && actions.removeQuoteEntry != null) actions.removeQuoteEntry.invoke(owner, id)
          else {
            quotedText = ""
            localQuoteFeedback = ""
            actions.clearQuote()
          }
        },
      )
    }
    ChatImageDragGhost(dragState, threadRootOrigin)
  }
  }
}
