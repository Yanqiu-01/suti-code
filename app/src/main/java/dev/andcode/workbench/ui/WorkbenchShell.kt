package dev.andcode.workbench

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.andcode.workbench.data.Rows
import kotlinx.coroutines.launch

// Pane back handlers are subcomposed after the shell, so registration order is not enough.
internal val LocalPaneBackEnabled = compositionLocalOf { true }

@Composable
fun WorkbenchApp(model: WorkbenchModel) {
  val s by model.ui.collectAsStateWithLifecycle()
  val runtime by model.runtime.status.collectAsStateWithLifecycle()
  val dark =
    when (s.theme) {
      1 -> false
      2 -> true
      else -> isSystemInDarkTheme()
    }
  val scheme = remember(s.palette, dark) { MacaronPalette.scheme(s.palette, dark) }
  MaterialTheme(colorScheme = scheme, typography = workbenchTypography(s.fontPath, s.fontScale)) {
    CompositionLocalProvider(LocalContentColor provides scheme.onSurface) {
    val recallChoice by model.recallDialog.collectAsStateWithLifecycle()
    recallChoice?.let { choice -> key(choice) { ConversationRecallDialog(choice) } }
    var activeNotice by remember { mutableStateOf("") }
    var noticeEpoch by remember { mutableIntStateOf(0) }
    var library by rememberSaveable { mutableStateOf(false) }
    var history by rememberSaveable(s.project?.id) { mutableStateOf(false) }
    var settingsRoot by rememberSaveable { mutableStateOf<String?>(null) }
    var workspaces by rememberSaveable { mutableStateOf(false) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    val drawerVisible = drawerState.isOpen || drawerState.targetValue == DrawerValue.Open
    var subagentPanel by rememberSaveable(s.project?.id, s.task?.id) { mutableStateOf(false) }
    val subagents = remember(s.events) { s.events.filter { it.kind == "subagent" } }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
     val chatKey = s.composerKey
     var chatImagePick by remember(chatKey) { mutableStateOf<Triple<DraftKey, ChatMedia, java.io.File>?>(null) }
     val captureChatText: (String, Boolean) -> Unit = { text, copy ->
       if (copy) {
         runCatching { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)) }
           .onSuccess { model.notify("已复制") }.onFailure { model.notify("复制失败，请缩短选区后重试") }
       } else if (chatKey != null && model.appendChatSelection(chatKey, text)) {
         model.notify("已添加到对话")
       } else model.notify("当前会话暂不可添加")
     }
     val captureChatImage: (ChatMedia, java.io.File) -> Unit = { item, file ->
       chatKey?.let { chatImagePick = Triple(it, item, file) }
     }
     var directImageEditor by remember { mutableStateOf<Pair<DraftKey, java.io.File>?>(null) }
     val saveEditedImage: (ByteArray, String, String?) -> Unit = { bytes, ext, replacePath ->
       chatKey?.let { key -> model.attachEditedImage(key, bytes, ext, replacePath) }
     }
    val backDispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
    val guard = rememberEditorGuard(model)
    val context = LocalContext.current
    SideEffect {
      (context as? Activity)?.window?.let { window ->
        WindowCompat.getInsetsController(window, window.decorView).apply {
          isAppearanceLightStatusBars = !dark
          isAppearanceLightNavigationBars = !dark
        }
      }
    }
    var importTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val importLauncher =
      rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
          val target = importTarget
          guard {
            val persisted =
              runCatching {
                context.contentResolver.takePersistableUriPermission(
                  uri,
                  Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
              }
            if (persisted.isFailure) {
              model.notify("无法获取目录持久访问授权，请重新选择本地目录")
            } else {
              if (target == null) model.importDirectory(uri)
              else model.importIntoEmptyProject(target, uri)
              library = false
              history = false
            }
          }
        }
        importTarget = null
      }
    val exportLauncher =
      rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
      ) { uri ->
        uri?.let(model::exportTo)
      }
    val backgroundLauncher =
      rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::setBackgroundImage)
      }
    val pickPhotos = rememberPhotoPicker(s, model)
    val fontLauncher =
      rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::installFont)
      }
    val importProject: () -> Unit = {
      workspaces = false
      importTarget = null
      importLauncher.launch(null)
    }
    val chooseSource: () -> Unit = {
      importTarget = s.project?.id
      importLauncher.launch(null)
    }
    val deviceActions =
      LibraryActions(
        model.phone,
        model::importPhoneFile,
        { path ->
          guard {
            history = false
            library = false
            model.openFile(path)
          }
        },
        importProject,
      )
    val browse: () -> Unit = {
      guard {
        history = false
        library = true
      }
    }
    val exportProject: () -> Unit = {
      val name = s.project?.name?.replace(Regex("[^\\p{L}\\p{N}._-]"), "_") ?: "project"
      exportLauncher.launch("$name.zip")
    }
    LaunchedEffect(s.notice) {
      if (s.notice.isNotEmpty()) {
        activeNotice = s.notice
        noticeEpoch++
        model.consumeNotice()
      }
    }
    LaunchedEffect(noticeEpoch) {
      if (activeNotice.isNotEmpty()) {
        val ms =
          if (activeNotice.length > 26 || activeNotice.contains("失败") || activeNotice.contains("无法")) 3200L
          else 1600L
        kotlinx.coroutines.delay(ms)
        activeNotice = ""
      }
    }
    BackHandler(enabled = !drawerVisible && settingsRoot == null && (library || history || workspaces)) {
      if (library) library = false else if (history) history = false else workspaces = false
    }
    BackHandler(
      enabled =
        !drawerVisible &&
          settingsRoot == null &&
          !library &&
          !history &&
          !workspaces &&
          (s.project != null)
    ) {
      guard { if (s.tab != 0) model.setTab(0) else model.home() }
    }
    val wallpaper = rememberBackdrop(s.backgroundPath, s.backgroundRevision)
    val backdrop = rememberFrostedBackdrop(wallpaper, s.backgroundFrost)
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
      backdrop?.let {
        BackdropImage(it, s.backgroundFrost, "自定义工作台背景", Modifier.fillMaxSize())
      }
      val wide = maxWidth >= InkLayout.railBreakpoint
      val closeSidebar: ((() -> Unit) -> Unit) = { action ->
        drawerScope.launch {
          if (!wide) drawerState.close()
          action()
        }
      }
      LaunchedEffect(wide) { if (wide) drawerState.close() }
      val createConversation: () -> Unit = {
        closeSidebar {
          guard {
            history = false
            library = false
            model.newConversation()
          }
        }
      }
      val openSidebarTask: (Rows.Task) -> Unit = { task ->
        closeSidebar {
          guard {
            history = false
            library = false
            model.openTask(task)
          }
        }
      }
      val manageSidebarProjects: () -> Unit = { closeSidebar { workspaces = true } }
      val browseSidebar: () -> Unit = { closeSidebar { browse() } }
      val showConnections: () -> Unit = { settingsRoot = "模型连接" }
      val settingsSidebar: () -> Unit = { closeSidebar { settingsRoot = "设置" } }
      val historySidebar: () -> Unit = {
        closeSidebar {
          guard {
            library = false
            history = true
          }
        }
      }
      fun switchTab(tab: Int) {
        if (tab == s.tab) {
          library = false
          history = false
        } else guard {
          library = false
          history = false
          model.setTab(tab)
        }
      }
      fun selectPage(tab: Int) {
        // Start the page while the drawer slides away. A modal must wait for it to close.
        if (wide) switchTab(tab)
        else if (model.ui.value.editorDirty) closeSidebar { switchTab(tab) }
        else {
          drawerScope.launch { drawerState.close() }
          switchTab(tab)
        }
      }
      val changesSidebar: () -> Unit = { selectPage(2) }
      val filesSidebar: () -> Unit = { selectPage(1) }
      val showRunning: () -> Unit = {
        guard {
          library = false
          history = false
          model.showRunning()
        }
      }
      val showRunningTask: (String) -> Unit = { id ->
        guard {
          library = false
          history = false
          model.showRunning(id)
        }
      }
      val runningSidebar: () -> Unit = { closeSidebar(showRunning) }
      val navigationPanel: @Composable (Modifier) -> Unit = { modifier ->
        WorkbenchSidebar(
          s,
          modifier,
          createConversation,
          openSidebarTask,
          manageSidebarProjects,
          browseSidebar,
          settingsSidebar,
          { task -> guard { model.deleteConversation(task) } },
          historySidebar,
          changesSidebar,
          filesSidebar,
          runningSidebar,
          backdrop,
          rail = wide,
          overlay = history || library,
          onCopyId = { id ->
            runCatching { clipboard.setText(androidx.compose.ui.text.AnnotatedString(id)) }
              .onSuccess { model.notify("已复制会话 ID，粘贴到其他会话发送即可预览引用") }
              .onFailure { model.notify("复制会话 ID 失败") }
          },
        )
      }
      ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !wide,
        scrimColor = Color.Black.copy(alpha = if (dark) .42f else .16f),
        drawerContent = {
          if (!wide)
            ModalDrawerSheet(
              Modifier.width(300.dp),
              drawerShape = RectangleShape,
              drawerContainerColor = sidebarContainerColor(MaterialTheme.colorScheme),
            ) {
              navigationPanel(Modifier.fillMaxHeight())
            }
        },
      ) {
        Scaffold(
          modifier = Modifier.fillMaxSize(),
          containerColor = Color.Transparent,
          topBar = {
            WorkbenchTopBar(
              s,
              runtime,
              wide,
              library,
              history,
              onMenu = { drawerScope.launch { drawerState.open() } },
              onBack = {
                // Let the history pane clear its active search before closing.
                if (history) backDispatcher.onBackPressed() else guard { model.setTab(0) }
              },
              onRunning = showRunning,
              onSelectRunningTask = showRunningTask,
              onNewChat = { guard { model.newConversation() } },
              subagents = subagents,
              onOpenSubagents = { subagentPanel = true },
            )
          },
        ) { padding ->
          Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (wide) {
              navigationPanel(Modifier.width(InkLayout.railWidth).fillMaxHeight())
              VerticalDivider()
            }
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
              CompositionLocalProvider(LocalPaneBackEnabled provides !drawerVisible) {
                if (library)
                  PhoneLibraryPane(
                    s,
                    deviceActions,
                    { key ->
                      guard {
                        model.usePhoneReference(key)
                        library = false
                      }
                    },
                    { library = false },
                  )
                else if (history)
                   WorkspaceHistory(
                     s = s,
                     model = model,
                     open = { task -> guard { history = false; model.openTask(task) } },
                     delete = model::deleteConversation,
                     close = { history = false },
                     onCopyId = { id ->
                       runCatching { clipboard.setText(androidx.compose.ui.text.AnnotatedString(id)) }
                         .onSuccess { model.notify("已复制会话 ID，粘贴到其他会话发送即可预览引用") }
                         .onFailure { model.notify("复制会话 ID 失败") }
                     },
                   )
                else if (s.project == null)
                  HomeScreen(
                    s,
                    wide,
                    { t -> guard { model.openTask(t) } },
                    model::deleteConversation,
                    showConnections,
                    onCopyId = { id ->
                      runCatching { clipboard.setText(androidx.compose.ui.text.AnnotatedString(id)) }
                        .onSuccess { model.notify("已复制会话 ID，粘贴到其他会话发送即可预览引用") }
                        .onFailure { model.notify("复制会话 ID 失败") }
                    },
                  )
                else
                  AnimatedContent(
                    targetState = s.tab,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = {
                      val direction = if (targetState > initialState) 1 else -1
                      (fadeIn(tween(170, easing = FastOutSlowInEasing)) +
                        slideInHorizontally(tween(190, easing = FastOutSlowInEasing)) { direction * it / 24 })
                        .togetherWith(
                          fadeOut(tween(120, easing = FastOutSlowInEasing)) +
                            slideOutHorizontally(tween(150, easing = FastOutSlowInEasing)) { -direction * it / 32 }
                        )
                    },
                    label = "workbench-page-transition",
                  ) { tab ->
                    when (tab) {
                      0 ->
                        CompositionLocalProvider(
                          LocalChatTextAction provides captureChatText,
                          LocalChatImageAction provides captureChatImage,
                          LocalChatImageEditSave provides saveEditedImage,
                        ) {
                          TaskScreen(
                            s,
                            model,
                            showConnections,
                            deviceActions,
                            exportProject,
                            pickPhotos,
                          )
                        }
                      1 ->
                        if (!s.effectiveWorkDirectory)
                          PhoneLibraryPane(
                            s,
                            deviceActions,
                            model::usePhoneReference,
                            { model.setTab(0) },
                          )
                        else
                          FilesScreen(
                            s,
                            model,
                            { path -> guard { model.openFile(path) } },
                            { guard { if (model.ui.value.editorPath.isNotEmpty()) model.closeFile() } },
                            chooseSource,
                            browse,
                            { hit ->
                              guard {
                                model.openFile(
                                  hit.path,
                                  startLine = hit.line,
                                  startColumn = (hit.column - 80).coerceAtLeast(1),
                                  previewHit = true,
                                )
                              }
                            },
                            { path -> guard { model.createFile(path) } },
                          )
                      else ->
                        if (s.browseOnly)
                          CompositionLocalProvider(
                            LocalChatTextAction provides captureChatText,
                            LocalChatImageAction provides captureChatImage,
                            LocalChatImageEditSave provides saveEditedImage,
                          ) {
                            TaskScreen(
                              s,
                              model,
                              showConnections,
                              deviceActions,
                              exportProject,
                              pickPhotos,
                            )
                          }
                        else ChangesScreen(s, model)
                    }
                  }
              }
            }
          }
        }
      }
      AnimatedVisibility(
        visible = activeNotice.isNotEmpty(),
        enter = fadeIn(tween(140)),
        exit = fadeOut(tween(160)),
        modifier =
          Modifier.align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 56.dp, start = 16.dp, end = 16.dp),
      ) {
        var dragSum by remember(noticeEpoch) { mutableFloatStateOf(0f) }
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = scheme.surfaceContainerHigh.copy(alpha = .96f),
          contentColor = scheme.onSurface,
          border = BorderStroke(0.8.dp, scheme.outlineVariant.copy(alpha = .65f)),
          shadowElevation = 3.dp,
          modifier =
            Modifier.widthIn(max = 420.dp)
              .clickable { activeNotice = "" }
              .pointerInput(noticeEpoch) {
                detectHorizontalDragGestures(
                  onDragEnd = {
                    if (kotlin.math.abs(dragSum) > 48f) activeNotice = ""
                    dragSum = 0f
                  },
                  onDragCancel = { dragSum = 0f },
                ) { _, delta ->
                  dragSum += delta
                  if (kotlin.math.abs(dragSum) > 72f) activeNotice = ""
                }
              }
              .testTag("workbench-notice-pill"),
        ) {
          Text(
            activeNotice,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
          )
        }
      }
    }
    BackHandler(enabled = drawerVisible) { drawerScope.launch { drawerState.close() } }
    CompositionLocalProvider(
      LocalChatTextAction provides captureChatText,
      LocalChatImageAction provides captureChatImage,
      LocalChatImageEditSave provides saveEditedImage,
    ) {
    SubagentSidePanel(
      visible = subagentPanel,
      subagents = subagents,
      taskRunning = s.currentTaskRunning,
      durations = s.turnDurations,
      streams = model.replyStreams,
      subagentModelSummary = s.roleTargetSummary(s.subagentModel, "跟随主对话"),
      onConfigureModel = {
        subagentPanel = false
        settingsRoot = "子组模型"
      },
      onCopy = { text ->
        runCatching { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)) }
          .onSuccess { model.notify("已复制子组结论") }
          .onFailure { model.notify("结论过长，复制失败；可在面板中分段选择") }
      },
      onStopSubagent = model::cancelSubagent,
      onStopAllSubagents = model::cancelAllSubagents,
      onDismiss = { subagentPanel = false },
      loadEventDetail = model::loadEventDetail,
    )
    }
    chatImagePick?.let { (key, item, file) ->
      Dialog(onDismissRequest = { chatImagePick = null }) {
        Surface(shape = RoundedCornerShape(18.dp), color = scheme.surface, shadowElevation = 6.dp) {
          Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { model.applyChatImage(key, item, file, false); chatImagePick = null }) {
              Text("添加到对话")
            }
            TextButton(onClick = { directImageEditor = key to file; chatImagePick = null }) {
              Text("编辑后添加")
            }
            TextButton(onClick = { model.applyChatImage(key, item, file, true); chatImagePick = null }) {
              Text("复制")
            }
          }
        }
      }
    }
    directImageEditor?.let { (key, file) ->
      ImageEditorDialog(
        sourceFile = file,
        title = "编辑图片",
        confirmLabel = "添加到输入框",
        onDismiss = { directImageEditor = null },
        onSave = { bytes, ext ->
          directImageEditor = null
          model.attachEditedImage(key, bytes, ext, null)
        },
      )
    }
    if (workspaces)
      WorkspacePicker(
        s,
        { workspaces = false },
        { p ->
          workspaces = false
          guard {
            library = false
            history = false
            model.openProject(p.id)
          }
        },
        {
          workspaces = false
          guard {
            library = false
            history = false
            model.openHomeDirectory()
          }
        },
        importProject,
        { project ->
          if (project.id == model.ui.value.project?.id) {
            workspaces = false
            guard { model.deleteProject(project) }
          } else model.deleteProject(project)
        },
      )
    runtime.approval?.let { approval ->
      CommandApprovalDialog(approval, pendingCount = runtime.pendingApprovals, answer = model.runtime::answer)
    }
    settingsRoot?.let { root ->
      SettingsScreen(
        s,
        model,
        { backgroundLauncher.launch(arrayOf("image/*")) },
        { fontLauncher.launch(arrayOf("font/*", "application/octet-stream", "*/*")) },
        onClose = { settingsRoot = null },
        startPage = root,
        wallpaper = wallpaper,
      )
    }
    }
  }
}

@Composable
internal fun WorkbenchTopBar(
  s: WorkbenchUi,
  runtime: RuntimeStatus,
  wide: Boolean,
  library: Boolean,
  history: Boolean,
  onMenu: () -> Unit,
  onBack: () -> Unit,
  onRunning: () -> Unit,
  onNewChat: () -> Unit = {},
  subagents: List<dev.andcode.workbench.data.Rows.Event> = emptyList(),
  onOpenSubagents: () -> Unit = {},
  onSelectRunningTask: (String) -> Unit = { onRunning() },
) {
  val c = MaterialTheme.colorScheme
  val secondary = history || (s.project != null && s.tab != 0)
  val runningList = remember(s.runningId, s.runningIds) { s.activeRunningIds.toList() }
  val multiRunning = runningList.size > 1
  val returnToRun = runningList.isNotEmpty() && (multiRunning || secondary || !s.currentTaskRunning)
  var runningMenu by remember(runningList) { mutableStateOf(false) }
  val title =
    when {
      history -> "会话历史"
      s.project == null -> "AndCode"
      s.tab == 1 -> "工作区文件"
      s.tab == 2 -> "变更审查"
      else -> s.project.name
    }
  Surface(color = c.surface.copy(alpha = .96f)) {
    Column(Modifier.statusBarsPadding()) {
      if (!library) {
        Row(
          Modifier.fillMaxWidth()
            .heightIn(min = InkLayout.toolbar)
            .testTag("app-toolbar")
            .padding(horizontal = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (!wide)
            IconButton(
              onClick = onMenu,
              modifier =
                Modifier.testTag("open-navigation-drawer").semantics {
                  contentDescription = "打开项目与会话侧边栏"
                },
            ) {
              Glyph("menu")
            }
          else
            Box(
              Modifier.width(InkLayout.railWidth - 8.dp).padding(start = 14.dp),
              contentAlignment = Alignment.CenterStart,
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Glyph("brand", Modifier.size(26.dp))
                Text("AndCode", style = MaterialTheme.typography.titleLarge, color = c.primary)
              }
            }
          val workspace = s.project?.name?.takeIf { secondary && !history }
          Column(
            Modifier.weight(1f)
              .padding(start = if (wide) InkLayout.gutter else 4.dp, end = 4.dp)
          ) {
            if (!wide || s.project != null || history) WorkbenchTitle(title)
            if (workspace != null && !wide) WorkspaceCaption(workspace)
          }
          if (workspace != null && wide)
            WorkspaceCaption(workspace, Modifier.widthIn(max = 200.dp))
          if (returnToRun)
            Box {
              TextButton(
                onClick = {
                  if (multiRunning) runningMenu = true else onRunning()
                },
                modifier = Modifier.testTag("return-to-run").semantics {
                  contentDescription =
                    if (multiRunning) "查看 ${runningList.size} 个运行中的会话" else "返回运行中的会话"
                },
                contentPadding = PaddingValues(horizontal = 6.dp),
              ) {
                Glyph("activity", Modifier.size(17.dp))
                Spacer(Modifier.width(5.dp))
                Text(if (multiRunning) "运行中 · ${runningList.size}" else "运行中", maxLines = 1)
              }
              if (multiRunning) {
                DropdownMenu(
                  expanded = runningMenu,
                  onDismissRequest = { runningMenu = false },
                  modifier = Modifier.widthIn(min = 216.dp, max = 300.dp).testTag("running-tasks-menu"),
                ) {
                  val tasksById = remember(s.task, s.tasks, s.recentTasks) {
                    buildMap {
                      s.recentTasks.forEach { put(it.id, it) }
                      s.tasks.forEach { put(it.id, it) }
                      s.task?.let { put(it.id, it) }
                    }
                  }
                  val projectsById = remember(s.projects) { s.projects.associate { it.id to it.name } }
                  runningList.forEach { id ->
                    val row = tasksById[id]
                    val current = id == s.task?.id && !secondary
                    val label =
                      row?.prompt?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(36)
                        ?: "运行中会话"
                    val runStatus = runtime.runs[id]
                    val phaseText =
                      when {
                        runStatus?.approval != null -> "等待审批"
                        (runStatus?.retryAt ?: 0L) > 0L -> "待重试"
                        else -> "运行中"
                      }
                    val workspaceName =
                      row?.projectId?.takeIf { it != s.project?.id }?.let { projectsById[it] }
                    val meta =
                      listOfNotNull(
                        if (current) "当前" else null,
                        phaseText,
                        workspaceName,
                      ).joinToString(" · ")
                    DropdownMenuItem(
                      text = {
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                          Text(
                            label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (current) c.primary else c.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                          )
                          Text(
                            meta,
                            style = MaterialTheme.typography.labelSmall,
                            color = c.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                          )
                        }
                      },
                      onClick = {
                        runningMenu = false
                        onSelectRunningTask(id)
                      },
                      modifier = Modifier.testTag("running-task-item-$id"),
                    )
                  }
                }
              }
            }
          if (secondary)
            IconButton(
              onClick = onBack,
              modifier =
                Modifier.testTag("back-to-chat").semantics {
                  contentDescription = if (history) "返回" else "返回会话"
                },
            ) {
              Glyph(if (history) "back" else "chat")
            }
          else if (s.project != null) {
            if (subagents.isNotEmpty()) {
              SubagentTopPill(
                subagents = subagents,
                taskRunning = s.currentTaskRunning,
                onClick = onOpenSubagents,
                modifier = Modifier.padding(end = 2.dp),
              )
            }
            IconButton(
              onClick = onNewChat,
              enabled = !s.busy && !s.projectLoading,
              modifier =
                Modifier.testTag("top-new-chat").semantics {
                  contentDescription = "新建对话"
                },
            ) {
              Glyph("new", Modifier.size(21.dp))
            }
          }
        }
        HorizontalDivider(color = c.outlineVariant.copy(alpha = .48f), thickness = .5.dp)
      }
      // A live return button already identifies the run. Keep actionable notices visible,
      // and avoid showing a redundant "运行中" strip on the active chat screen itself.
      val visibleRuntime =
        if (s.currentTaskRunning && runtime.runs.isNotEmpty()) runtime.forTask(s.task?.id) else runtime
      val generic =
        visibleRuntime.phase == "运行中" &&
          visibleRuntime.networkWarning.isEmpty() &&
          visibleRuntime.retryAt == 0L
      if (visibleRuntime.active && (!generic || library)) RuntimeBanner(visibleRuntime)
      if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
  }
}

@Composable
private fun WorkspaceCaption(name: String, modifier: Modifier = Modifier) {
  Text(
    name,
    modifier,
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
  )
}
