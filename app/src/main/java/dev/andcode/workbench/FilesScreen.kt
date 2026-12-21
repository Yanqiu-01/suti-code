package dev.andcode.workbench

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.andcode.core.*
import kotlinx.coroutines.*

@Composable
fun FilesScreen(
  s: WorkbenchUi,
  model: WorkbenchModel,
  onOpen: (String) -> Unit,
  onClose: () -> Unit,
  onChooseSource: () -> Unit,
  onPhone: () -> Unit,
  onHit: (CodeHit) -> Unit,
  onCreate: (String) -> Unit,
) {
  val canGoBack = LocalPaneBackEnabled.current && s.tab == 1
  var creating by rememberSaveable(s.project?.id, s.directoryPath, s.editorPath) { mutableStateOf(false) }
  BackHandler(enabled = canGoBack && !creating && s.editorPath.isNotEmpty()) { onClose() }
  var diagnostics by remember { mutableStateOf(false) }
  val folder = s.directoryPath
  var content by rememberSaveable(s.project?.id, s.fileRoot) { mutableStateOf(false) }
  var filter by rememberSaveable(s.project?.id, s.fileRoot) { mutableStateOf("") }
  var editing by rememberSaveable(s.project?.id, s.editorRoot, s.editorPath) { mutableStateOf(false) }
  var jumpLine by remember(s.editorRoot, s.editorPath) { mutableStateOf("1") }
  LaunchedEffect(s.project?.id, s.tab, s.fileRoot) {
    // A failed restore may have returned to the root since this frame was composed.
    val current = model.ui.value
    if (current.tab == 1 && current.project?.id == s.project?.id)
      model.listWorkspaceDirectory(current.directoryPath)
  }
  LaunchedEffect(s.editorPath, s.editorLoading) {
    if (s.editorDirty)
      editing = true
  }
  val q = if (content) "" else filter
  var looking by remember { mutableStateOf(false) }
  var problem by remember { mutableStateOf("") }
  val results by produceState<List<FileHit>>(emptyList(), s.project?.id, s.fileRoot, s.files, folder, q, s.editorPath) {
    problem = ""
    value = emptyList()
    val project = s.project ?: return@produceState
    looking = q.isNotBlank()
    try {
      if (q.isNotBlank()) delay(230)
      value = withContext(Dispatchers.IO) {
        if (q.isBlank()) projectFolder(s.files, folder, "", s.editorPath)
        else model.repo.workspace(project, scopeOverride = s.fileScope).browserMatches(folder, q, s.editorPath, s.files)
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      problem = e.message ?: "无法搜索文件"
    } finally {
      if (currentCoroutineContext().isActive) looking = false
    }
  }
  fun navigate(path: String) {
    filter = ""
    model.setQuery("")
    model.listWorkspaceDirectory(path)
  }
  val visibleQuery = if (content) s.query else filter
  BackHandler(
    enabled = canGoBack && !creating && s.editorPath.isEmpty() && (visibleQuery.isNotEmpty() || folder.isNotBlank())
  ) {
    when {
      visibleQuery.isEmpty() -> navigate(folder.substringBeforeLast('/', ""))
      content -> model.setQuery("")
      else -> filter = ""
    }
  }
  BackHandler(enabled = canGoBack && creating) { creating = false }
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val split = maxWidth >= InkLayout.splitBreakpoint
    Row(Modifier.fillMaxSize()) {
      if (s.editorPath.isEmpty() || split)
        Column(
          Modifier.then(if (split) Modifier.width(308.dp) else Modifier.weight(1f)).fillMaxHeight()
        ) {
          FileBrowserHeader(
            s,
            folder,
            results.size,
            content,
            filter,
            changeFolder = ::navigate,
            changeFilter = { filter = it.take(240) },
            changeMode = { if (content != it) model.clearSearch(); content = it },
            changeQuery = { model.clearSearch(); model.setQuery(it.take(200)) },
            search = model::search,
            phone = onPhone,
            diagnose = {
              diagnostics = true
              model.refresh()
            },
            create = { creating = !creating },
            creating = creating,
            submitFile = { name ->
              creating = false
              onCreate(name)
            },
          )
          val projectRunning = s.hasRunningTaskInProject(s.project?.id)
          if (s.files.isEmpty() && !s.editorLoading && q.isBlank()) {
            EmptyState(if (s.workspaceEmpty) "空目录" else s.workspaceSummary)
            if (s.workspaceEmpty && folder.isBlank() && !s.homeDirectory)
              OutlinedButton(
                onClick = onChooseSource,
                enabled = !s.busy && !projectRunning,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
              ) {
                Text("导入项目文件")
              }
            if (s.workspaceRetryable)
              OutlinedButton(
                onClick = model::retryEmptyImport,
                enabled = !s.busy && !projectRunning,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
              ) {
                Text("重试导入空副本")
              }
          }
          if (s.files.isNotEmpty() || q.isNotBlank())
            Surface(
              Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
              color = MaterialTheme.colorScheme.surface,
              shape = InkLayout.panel,
            ) {
              LazyColumn(
                state = key(folder, q) { androidx.compose.foundation.lazy.rememberLazyListState() },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 5.dp),
              ) {
                when {
                  looking -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                  problem.isNotBlank() -> item { EmptyState(problem) }
                  results.isEmpty() && q.isNotBlank() -> item { EmptyState("没有匹配的文件") }
                }
                items(results, key = { it.path }) { h ->
                  FileResultRow(
                    h,
                    q,
                    Modifier.background(
                        if (h.path == s.editorPath) MaterialTheme.colorScheme.secondaryContainer
                        else androidx.compose.ui.graphics.Color.Transparent,
                        InkLayout.row,
                      )
                      .clickable {
                        if (h.directory) {
                          navigate(h.path.removeSuffix("/"))
                        } else onOpen(h.path)
                      },
                    location = if (q.isBlank()) "" else h.parent,
                  ) {
                    if (h.directory) Glyph("forward", Modifier.size(16.dp))
                    else
                      TextButton(
                        onClick = { model.toggleReference(h.path) },
                        contentPadding = PaddingValues(3.dp),
                      ) {
                        Text(
                          if (h.path in s.references) "已引用" else "+引用",
                          style = MaterialTheme.typography.labelSmall,
                        )
                      }
                  }
                }
              }
            }
          if (s.files.isNotEmpty() && s.workspacePartial)
            Text(
              s.workspaceSummary,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
              modifier = Modifier.padding(12.dp),
            )
        }
      if (split) VerticalDivider()
      if (s.editorPath.isNotEmpty())
        Column(Modifier.weight(1f).fillMaxHeight()) {
          WorkspaceFilePane(
            s,
            model,
            onClose,
            editing,
            { editing = it },
            jumpLine,
            { jumpLine = it },
          )
        }
      else if (split)
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
          EmptyState("选择文件")
        }
    }
  }
  CodeResultsSheet(s, onHit, model::clearSearch)
  if (diagnostics)
    AlertDialog(
      onDismissRequest = { diagnostics = false },
      title = { Text("工作区诊断") },
      text = {
        Column(
          Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(s.project?.name.orEmpty(), fontWeight = FontWeight.SemiBold)
          Text(s.project?.copyStatus.orEmpty(), style = MaterialTheme.typography.bodySmall)
          Text(s.workspaceSummary, style = MaterialTheme.typography.bodyMedium)
          SelectionContainer {
            Text(
              s.workspaceDiagnostics.ifBlank { "正在读取…" },
              fontFamily = AndCodeMonoFont,
              style = MaterialTheme.typography.bodySmall,
            )
          }
          val projectRunning = s.hasRunningTaskInProject(s.project?.id)
          if (s.workspaceEmpty && folder.isBlank() && !s.homeDirectory)
            OutlinedButton(onClick = onChooseSource, enabled = !s.busy && !projectRunning) {
              Text("导入项目文件")
            }
          if (s.workspaceRetryable)
            Button(onClick = model::retryEmptyImport, enabled = !s.busy && !projectRunning) {
              Text("重试导入空副本")
            }
        }
      },
      confirmButton = { TextButton(onClick = { diagnostics = false }) { Text("关闭") } },
      dismissButton = { TextButton(onClick = model::refresh, enabled = !s.busy) { Text("刷新") } },
    )
}
