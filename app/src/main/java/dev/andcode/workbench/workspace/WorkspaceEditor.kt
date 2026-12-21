package dev.andcode.workbench

import dev.andcode.core.*
import dev.andcode.workbench.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

internal fun WorkbenchUi.editKey(path:String=editorPath, root:String=editorRoot) =
  DraftKey(project?.id.orEmpty(), "$root\u0000$path")

/** Owns transient file jobs. A directory refresh must never publish over another workspace. */
internal class WorkspaceEditor(
  private val repo: Repository,
  private val _ui: MutableStateFlow<WorkbenchUi>,
  private val scope: CoroutineScope,
  private val operation: (suspend () -> Unit) -> Unit,
  private val refreshProject: suspend (String) -> Unit,
  private val saveNavigation: () -> Unit,
  private val notify: (String) -> Unit,
) {
  private var fileJob: Job? = null
  private var editorVersion = 0L
  private fun draftFile(key: DraftKey) = java.io.File(repo.editDir(key.project), sha(key.thread))
  private val edits = ComposerDrafts(scope, { key, draft ->
    withContext(Dispatchers.IO) {
      val dest = draftFile(key)
      if (draft.empty) check(!dest.exists() || dest.delete()) else {
        dest.parentFile!!.mkdirs()
        val tmp = java.io.File.createTempFile("edit-", ".tmp", dest.parentFile)
        try {
          // Keep the marker for new files distinct from a real, empty baseline.
          tmp.writeText(JsonArray((listOf(draft.body) + draft.files).map(::JsonPrimitive)).toString())
          java.nio.file.Files.move(tmp.toPath(), dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } finally { tmp.delete() }
      }
      Unit
    }
  }, { key ->
    withContext(Dispatchers.IO) {
      val file = draftFile(key)
      if (!file.exists()) ComposerDraft() else {
        val parts = Json.parseToJsonElement(file.readText()).jsonArray.map { it.jsonPrimitive.content }
        require(parts.size in 2..3 && parts[1] == "v1") { "草稿格式错误，已保留原件" }
        ComposerDraft(parts.first(), parts.drop(1))
      }
    }
  }, { notify("文件草稿写入失败，请手动保存") })

  suspend fun delete(id: String) = edits.consumeProject(id) {
    val ok = repo.deleteProject(id)
    withContext(Dispatchers.IO) {
      val folder = repo.editDir(id)
      runCatching { !folder.exists() || folder.deleteRecursively() }.getOrDefault(false) && ok
    }
  }
  suspend fun finishEdit(key: DraftKey, discard: Boolean): Boolean {
    val start = _ui.value
    val version = editorVersion
    if (start.busy || start.editKey() != key) return false
    if (discard) edits.stage(key, ComposerDraft()) else stage(start)
    try { edits.flush() } catch (e: CancellationException) { throw e } catch (_: Exception) {
      if (version == editorVersion && _ui.value.editKey() == key) stage(_ui.value)
      notify("草稿处理失败，已留在编辑器")
      return false
    }
    val now = _ui.value
    if (version != editorVersion || now.editKey() != key) return false
    if (now.busy || now.editorText != start.editorText || now.editorBaseline != start.editorBaseline) {
      stage(now)
      return false
    }
    closeFile()
    return true
  }
  private fun stage(s: WorkbenchUi) = with(s) {
    edits.stage(editKey(), if (editorDirty) ComposerDraft(editorText, listOfNotNull("v1", editorBaseline)) else ComposerDraft())
  }
  fun edit(text: String) {
    val s = _ui.value
    if (!s.editorLoading && !s.editorPaged && s.editorPath.isNotBlank())
      stage(_ui.updateAndGet { it.copy(editorText = text) })
  }
  private fun WorkbenchUi.restore(d: ComposerDraft): WorkbenchUi {
    if (editorPaged || d.empty || editorBaseline == d.body) return this
    val original = d.files.getOrNull(1)
    return copy(editorText = d.body, editorBaseline = original,
      notice = if (original == editorBaseline) "已恢复文件草稿" else "原文件已变化，已保留草稿；请先复制草稿再重新打开原文")
  }
  private var directoryRequest = 0L
  private var directoryJob: Job? = null

  private fun closeReader() {
    editorVersion++
    fileJob?.cancel()
    fileJob = null
  }

  fun detach() {
    directoryRequest++
    directoryJob?.cancel()
    directoryJob = null
    listedRoot = null
    closeReader()
  }

  suspend fun awaitClosed() {
    val jobs = listOfNotNull(directoryJob, fileJob)
    detach()
    jobs.joinAll()
  }

  private var listedRoot: String? = null

  fun listWorkspaceDirectory(path: String) {
    val state = _ui.value
    val project = state.project ?: return
    val root = state.fileRoot
    val changed = listedRoot != null && listedRoot != root
    listedRoot = root
    if (state.editorPath.isNotBlank() && state.editorRoot != root) {
      closeReader()
      if (!state.editorDirty) _ui.update { it.clearEditor() }
      else notify("工作目录已切换，已保留未保存文本，请切回原目录后保存")
    }
    val safePath = if (changed) "" else path.trim('/')
    val request = ++directoryRequest
    directoryJob?.cancel()
    _ui.update {
      if (!changed && it.directoryPath == safePath) it
      else
        it.copy(
          directoryPath = safePath,
          files = emptyList(),
          workspaceSummary = "正在打开目录…",
          query = if (changed) "" else it.query,
          resumeFile = if (changed) "" else it.resumeFile,
          searchResult = null,
          workspaceRetryable = false,
          workspacePartial = false,
          workspaceEmpty = false,
        )
    }
    directoryJob =
      scope.launch {
        runCatching {
            withContext(Dispatchers.IO) {
              val workspace = repo.workspace(project, scopeOverride = state.fileScope)
              val listing = workspace.browseDirectory(safePath)
              val context =
                WorkspaceContext(
                  project.name,
                  project.copyStatus,
                  project.originUri.isNotBlank(),
                  project.id,
                )
              val info = workspace.info(context)
              val entries = listing.entries.map { it.path + (if (it.directory) "/" else "") }
              val report =
                buildJsonObject {
                    put("workspace", Json.parseToJsonElement(info))
                    put("scan", listing.traversal.json())
                    put("listed_entry_count", entries.size)
                    put("directory", safePath)
                  }
                  .toString()
              Triple(listing, entries to report, context)
            }
          }
          .onSuccess { (listing, result, context) ->
            if (
              request == directoryRequest &&
                _ui.value.project?.id == project.id && _ui.value.fileRoot == root &&
                _ui.value.directoryPath.trim('/') == safePath
            ) {
              val (entries, report) = result
              val empty = listing.traversal.examinedEntries == 0
              val retryable =
                safePath.isBlank() &&
                  context.imported &&
                  !project.copyStatus.startsWith("按需读取 SAF") &&
                  project.copyStatus != "已选择空工作目录" &&
                  empty
              _ui.update {
                it.copy(
                  files = entries,
                  directoryPath = safePath,
                  workspaceDiagnostics = report,
                  workspaceRetryable = retryable,
                  workspaceEmpty = empty,
                  workspacePartial = !listing.traversal.complete,
                  workspaceSummary = if (entries.isEmpty()) "当前目录没有文件" else "当前目录 ${entries.size} 项",
                )
              }
            }
          }
          .onFailure { e ->
            if (e is CancellationException) throw e
            if (
              request == directoryRequest &&
                _ui.value.project?.id == project.id &&
                _ui.value.fileRoot == root &&
                _ui.value.directoryPath.trim('/') == safePath
            ) {
              val message = "目录读取失败：${e.message?:"检查目录授权"}"
              _ui.update {
                it.copy(
                  files = emptyList(),
                  workspaceSummary = message,
                  workspaceEmpty = false,
                  notice = message,
                )
              }
            }
          }
      }
  }

  fun restoreWhenVisible() {
    val state = _ui.value
    if (state.projectLoading || state.editScope.workDir.isNotBlank()) return // saved project navigation is private-copy relative
    val path = state.resumeFile
    if (path.isBlank() || state.tab != 1 || state.editorPath.isNotEmpty()) return
    val folder = path.substringBeforeLast('/', "")
    _ui.update { it.copy(directoryPath = folder, files = emptyList()) }
    openFile(path, restoring = true)
  }

  fun openFile(
    path: String,
    switchTab: Boolean = true,
    startLine: Int = 1,
    startColumn: Int = 1,
    previewHit: Boolean = false,
    fullFile: Boolean = false,
    restoring: Boolean = false,
  ) {
    val state = _ui.value
    val p = state.project ?: return
    if (!state.effectiveWorkDirectory || java.io.File(path).isAbsolute) {
      notify("请选择工作目录内的文件")
      return
    }
    closeReader()
    val requestVersion = editorVersion
    val progress = androidx.compose.runtime.mutableStateOf("")
    val media = ImageReference.media(path)
    _ui.update {
      val hit = it.searchResult != null && (previewHit || it.fromHit && it.editorPath == path)
      it.clearEditor()
        .copy(
          editorPath = path,
          fromHit = hit,
          searchResult = if (hit) it.searchResult else null,
          editorRoot = state.fileRoot,
          editorProgress = if (media) null else progress,
          editorLoading = !media || restoring,
          editorPaged = media,
          tab = if (switchTab) 1 else it.tab,
        )
    }
    if (media && !restoring) {
      saveNavigation()
      return
    }
    fileJob =
      scope.launch {
        try {
          if (media) {
            withContext(Dispatchers.IO) { require(repo.workspace(p, scopeOverride = state.fileScope).resolve(path).isFile) }
            var applied = false
            _ui.update {
              if (requestVersion == editorVersion && it.project?.id == p.id && it.fileRoot == state.fileRoot && it.editorRoot == state.fileRoot && it.editorPath == path) {
                applied = true
                it.copy(editorLoading = false)
              } else it
            }
            if (applied) saveNavigation()
            return@launch
          }
          var document = false
          var archive = false
          val draftKey = state.editKey(path, state.fileRoot)
          val draft = edits.load(draftKey)
          val (text, baseline, page) =
            withContext(Dispatchers.IO) {
              val w = repo.workspace(p, scopeOverride = state.fileScope)
              val file = w.resolve(path)
              document = DocumentText.isDocument(file)
              archive = file.extension.equals("zip", true)
              if (
                document ||
                  archive ||
                  previewHit ||
                  startLine > 1 ||
                  startColumn > 1 ||
                  file.length() > Workspace.EDITABLE_BYTES ||
                  (!fullFile && draft.empty && file.length() > 18000)
              ) {
                val report: (String) -> Unit = { progress.value = it }
                val page = withContext(fileProgress.asContextElement(report)) {
                  w.readPage(path, startLine, 160, startColumn, 18000)
                }
                Triple(page.text, null, page)
              } else {
                val text = w.snapshot(path)
                require(text != null || !draft.empty) { "文件不存在" }
                Triple(text.orEmpty(), text, null)
              }
            }
          var applied = false
          _ui.update {
            if (requestVersion == editorVersion && it.project?.id == p.id && it.fileRoot == state.fileRoot && it.editorRoot == state.fileRoot && it.editorPath == path) {
              applied = true
              it.copy(
                editorText = text,
                editorBaseline = baseline,
                editorProgress = null,
                editorLoading = false,
                editorPaged = page != null,
                editorFullAvailable =
                  !document && !archive && page != null && page.bytes <= Workspace.EDITABLE_BYTES,
                editorPageLine = startLine,
                editorNextLine = page?.nextLine ?: 1,
                editorNextColumn = page?.nextColumn ?: 1,
                  editorHasMore = page?.hasMore ?: false,
                ).restore(draft)
              } else it
            }
          if (applied) {
            if (page == null && !draft.empty && baseline == draft.body) edits.stage(draftKey, ComposerDraft())
            saveNavigation()
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          currentCoroutineContext().ensureActive()
          val current = _ui.value
          if (
            requestVersion != editorVersion || current.project?.id != p.id ||
              current.fileRoot != state.fileRoot ||
              current.editorRoot != state.fileRoot ||
              current.editorPath != path
          ) return@launch
          if (restoring) {
            // Cancel the obsolete parent listing even if the user has already returned to chat.
            directoryRequest++
            directoryJob?.cancel()
            _ui.update { it.clearEditor().copy(directoryPath = "", files = emptyList()) }
            saveNavigation()
            if (_ui.value.tab == 1) listWorkspaceDirectory("")
          } else _ui.update {
            val msg = e.message ?: "无法打开文件"
            if (it.fromHit && it.searchResult != null) it.clearEditor().copy(hitError = msg)
            else it.clearEditor().copy(notice = msg)
          }
        }
      }
  }

  fun createFile(path: String) {
    val requestVersion = editorVersion
    val s = _ui.value
    val p = s.project ?: return
    if (!s.effectiveWorkDirectory || java.io.File(path).isAbsolute) {
      notify("请在工作目录内新建文件")
      return
    }
    operation {
      withContext(Dispatchers.IO) {
        val w = repo.workspace(p, scopeOverride = s.fileScope)
        require(w.snapshot(path) == null) { "文件已存在" }
      }
      val draft = edits.load(s.editKey(path, s.fileRoot))
      if (_ui.value.project?.id != p.id || _ui.value.fileRoot != s.fileRoot ||
          requestVersion != editorVersion || _ui.value.tab != s.tab ||
          _ui.value.editorDirty || _ui.value.editorPath != s.editorPath) return@operation
      closeReader()
      stage(_ui.updateAndGet {
        it.clearEditor().copy(searchResult = null, editorPath = path, editorRoot = s.fileRoot, tab = 1).restore(draft)
      })
      saveNavigation()
    }
  }

  fun closeFile() {
    closeReader()
    _ui.update { it.clearEditor() }
    saveNavigation()
  }

  fun saveEditor() {
    val requestVersion = editorVersion
    val s = _ui.value
    val p = s.project ?: return
    if (!s.effectiveWorkDirectory || s.editorPath.isBlank() || s.editorLoading || s.editorPaged) return
    if (s.editorRoot != s.fileRoot) {
      notify("工作目录已切换，请切回原目录后保存")
      return
    }
    operation {
      val taskId = s.task?.takeUnless { s.freshConversation }?.id
      repo.saveFile(p, s.editorPath, s.editorText, s.editorBaseline, taskId, s.editorRoot)
      val now = _ui.value
      if (requestVersion == editorVersion && !now.editorPaged && !now.editorLoading && now.editKey() == s.editKey()) {
        stage(_ui.updateAndGet { it.copy(editorBaseline = s.editorText) })
      }
      refreshProject(p.id)
      saveNavigation()
      notify(if (s.editScope.workDir.isBlank()) "文件已保存" else "已保存到手机工作目录")
    }
  }

  private var searchSeq = 0L
  fun search() {
    val seq = ++searchSeq
    val s = _ui.value
    val p = s.project ?: return
    val ticket = directoryRequest
    operation {
      val result = withContext(Dispatchers.IO) {
        repo.workspace(p, scopeOverride = s.fileScope).codeResults(s.query, s.editorPath, directory = s.directoryPath)
      }
      _ui.update {
        if (seq == searchSeq && ticket == directoryRequest && it.project?.id == p.id &&
            it.fileRoot == s.fileRoot && it.tab == s.tab && it.directoryPath == s.directoryPath && it.query == s.query)
          it.copy(searchResult = result, fromHit = false, hitError = null)
        else it
      }
    }
  }

  fun clearSearch() {
    searchSeq++
    _ui.update { it.copy(searchResult = null, fromHit = false, hitError = null) }
  }
}
