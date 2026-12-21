package dev.andcode.workbench

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.andcode.core.*
import dev.andcode.workbench.platform.PhoneStorage
import dev.andcode.workbench.platform.StorageRoute
import dev.andcode.workbench.platform.storageRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private sealed interface ScopeLoad<out T> {
  data object Waiting : ScopeLoad<Nothing>
  data class Ready<T>(val value: T) : ScopeLoad<T>
  data class Error(val message: String) : ScopeLoad<Nothing>
}

@Composable
internal fun EditScopePicker(
  initialScope: EditScope,
  storage: PhoneStorage,
  onApply: (EditScope) -> Unit,
  onClose: () -> Unit,
) {
  var granted by remember { mutableStateOf(storage.editGranted()) }
  var epoch by remember { mutableIntStateOf(0) }
  var permissionNote by remember { mutableStateOf("") }
  fun recheck() {
    granted = storage.editGranted()
    epoch++
  }
  LifecycleResumeEffect(storage) {
    recheck()
    onPauseOrDispose {}
  }
  val special =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
      recheck()
      if (!granted) permissionNote = "未开启所有文件访问权限，无法直接读写手机目录。"
    }
  val legacy =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
      recheck()
      if (!granted) permissionNote = "原地编辑需要存储读写权限，仍可通过只读引用浏览文件。"
    }
  val ask: () -> Unit = {
    permissionNote = ""
    if (storageRoute(Build.VERSION.SDK_INT) == StorageRoute.SPECIAL) {
      if (storage.settingsIntents().none { intent -> runCatching { special.launch(intent) }.isSuccess }) {
        permissionNote = "系统没有提供授权页面。"
      }
    } else {
      legacy.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
    }
  }

  var workDir by rememberSaveable { mutableStateOf(initialScope.workDir) }
  var dirs by rememberSaveable { mutableStateOf<List<String>>(ArrayList(initialScope.directories)) }
  var files by rememberSaveable { mutableStateOf<List<String>>(ArrayList(initialScope.files)) }
  var showEnv by rememberSaveable { mutableStateOf(false) }

  fun currentScope() = EditScope(workDir, dirs, files).normalized()

  val tabs =
    remember(granted, epoch) {
      if (granted) runCatching { storage.volumes().map { VolumeTab(it.id, it.label) } }.getOrDefault(emptyList())
      else emptyList()
    }
  var vol by rememberSaveable { mutableStateOf("primary") }
  var dir by rememberSaveable { mutableStateOf("") }
  var q by rememberSaveable { mutableStateOf("") }
  var limit by rememberSaveable(vol, dir, q) { mutableIntStateOf(150) }

  val labels = tabs.map { it.id }
  LaunchedEffect(labels) {
    if (labels.isNotEmpty() && vol !in labels) {
      vol = labels.first()
      dir = ""
      q = ""
    }
  }

  fun go(path: String) {
    dir = path
    q = ""
  }

  fun back() {
    when {
      q.isNotEmpty() -> q = ""
      dir.isNotEmpty() -> go(dir.substringBeforeLast('/', ""))
      else -> onClose()
    }
  }

  BackHandler { back() }

  val title = tabs.firstOrNull { it.id == vol }?.label ?: "手机存储"
  val currentDirAbs = remember(vol, dir, granted, epoch) {
    if (granted) storage.library.resolveDirPath(vol, dir) else null
  }
  val scopeSnapshot = currentScope()
  val c = MaterialTheme.colorScheme

  fun toggleDirectory(absPath: String) {
    val clean = EditScope.normalizePath(absPath) ?: return
    if (clean == workDir) {
      workDir = ""
      return
    }
    dirs = if (clean in dirs) ArrayList(dirs - clean) else ArrayList(dirs + clean)
  }

  fun toggleWorkDir(absPath: String) {
    val clean = EditScope.normalizePath(absPath) ?: return
    if (workDir == clean) {
      workDir = ""
    } else {
      workDir = clean
      dirs = ArrayList(dirs.filterNot { it == clean })
    }
  }

  fun toggleFile(absPath: String) {
    val clean = EditScope.normalizePath(absPath) ?: return
    files = if (clean in files) ArrayList(files - clean) else ArrayList(files + clean)
  }

  Column(Modifier.fillMaxSize().padding(horizontal = 12.dp).testTag("edit-scope-picker")) {
    Row(
      Modifier.fillMaxWidth().heightIn(min = 52.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = { back() },
        modifier = Modifier.semantics { contentDescription = "返回" },
      ) {
        Glyph("back")
      }
      Text(
        "工作目录与编辑权限",
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.weight(1f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (scopeSnapshot.hasAny) {
        TextButton(
          onClick = {
            workDir = ""
            dirs = emptyList()
            files = emptyList()
          },
          modifier = Modifier.testTag("edit-scope-clear"),
        ) {
          Text("清空", color = c.error)
        }
      }
      Button(
        onClick = {
          onApply(currentScope())
          onClose()
        },
        modifier = Modifier.testTag("edit-scope-apply"),
      ) {
        Text("完成")
      }
    }

    if (scopeSnapshot.hasAny) {
      val dirCount = scopeSnapshot.effectiveDirectories.size
      val fileCount = scopeSnapshot.files.size
      val summary = buildList {
        if (scopeSnapshot.workDir.isNotBlank()) add("工作目录 ${scopeSnapshot.workDir.substringAfterLast('/')}")
        val extraDirs = scopeSnapshot.directories.size
        if (extraDirs > 0) add("目录 $extraDirs")
        if (fileCount > 0) add("文件 $fileCount")
      }.joinToString(" · ").ifBlank { "已授权 ${dirCount + fileCount} 项" }
      Surface(
        shape = RoundedCornerShape(12.dp),
        color = c.surfaceContainerLow,
        border = BorderStroke(0.7.dp, c.outlineVariant.copy(alpha = .5f)),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
      ) {
        Column(Modifier.fillMaxWidth()) {
          Row(
            Modifier.fillMaxWidth()
              .clickable(role = Role.Button) { showEnv = !showEnv }
              .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              "会话环境：$summary",
              style = MaterialTheme.typography.labelMedium,
              color = c.primary,
              modifier = Modifier.weight(1f),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Glyph(if (showEnv) "up" else "down", Modifier.size(14.dp), c.onSurfaceVariant)
          }
          if (showEnv) {
            HorizontalDivider(color = c.outlineVariant.copy(alpha = .4f))
            Column(
              Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              if (scopeSnapshot.workDir.isNotBlank()) {
                EnvEntryRow("工作目录", scopeSnapshot.workDir) { workDir = "" }
              }
              scopeSnapshot.directories.forEach { d ->
                EnvEntryRow("目录", d) { dirs = ArrayList(dirs - d) }
              }
              scopeSnapshot.files.forEach { f ->
                EnvEntryRow("文件", f) { files = ArrayList(files - f) }
              }
            }
          }
        }
      }
    }

    if (!granted) {
      Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Glyph("phone", Modifier.size(44.dp))
        Text("需要文件访问权限", style = MaterialTheme.typography.titleMedium)
        Text(
          if (Build.VERSION.SDK_INT >= 30) "开启「所有文件访问权限」后，选择本会话可编辑的手机目录或文件。"
          else "授予存储读写权限后，选择本会话可编辑的手机目录或文件。只读引用无需写权限。", 
          style = MaterialTheme.typography.bodySmall,
          color = c.onSurfaceVariant,
        )
        if (permissionNote.isNotBlank()) {
          Text(permissionNote, style = MaterialTheme.typography.bodySmall, color = c.error)
        }
        Button(onClick = ask, modifier = Modifier.testTag("edit-scope-authorize")) {
          Text("前往授权")
        }
      }
      return
    }

    if (tabs.isEmpty()) {
      EmptyState("没有已挂载的存储卷")
      return
    }

    if (tabs.size > 1) {
      LazyRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(bottom = 6.dp),
      ) {
        items(tabs, key = { it.id }) { v ->
          FilterChip(
            selected = vol == v.id,
            onClick = {
              vol = v.id
              go("")
            },
            label = { Text(v.label) },
          )
        }
      }
    }

    InkSearch(q, "搜索文件夹或文件", Modifier.testTag("edit-scope-query")) { q = it.take(240) }

    val crumbs = rememberScrollState()
    LaunchedEffect(dir, crumbs.maxValue) {
      if (crumbs.maxValue != Int.MAX_VALUE) crumbs.scrollTo(crumbs.maxValue)
    }
    Row(
      Modifier.fillMaxWidth().padding(top = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Row(
        Modifier.weight(1f).horizontalScroll(crumbs),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Glyph("phone", Modifier.size(16.dp))
        TextButton(onClick = { go("") }, contentPadding = PaddingValues(horizontal = 6.dp)) {
          Text(title, color = c.secondary)
        }
        var prefix = ""
        dir.split('/').filter { it.isNotEmpty() }.forEach { segment ->
          prefix = if (prefix.isEmpty()) segment else "$prefix/$segment"
          val target = prefix
          Glyph("forward", Modifier.size(12.dp))
          TextButton(onClick = { go(target) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
            Text(segment, color = if (target == dir) c.onSurface else c.secondary)
          }
        }
      }
    }

    if (currentDirAbs != null && q.isBlank()) {
      val isWorkDir = scopeSnapshot.workDir == currentDirAbs
      val isDirAllowed = scopeSnapshot.isDirectoryAuthorized(currentDirAbs)
      Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (isWorkDir) {
          FilledTonalButton(
            onClick = { toggleWorkDir(currentDirAbs) },
            modifier = Modifier.weight(1f).testTag("edit-scope-set-workdir"),
          ) {
            Text("当前工作目录 ✓", maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        } else {
          Button(
            onClick = { toggleWorkDir(currentDirAbs) },
            modifier = Modifier.weight(1f).testTag("edit-scope-set-workdir"),
          ) {
            Text("设为工作目录", maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        OutlinedButton(
          onClick = { toggleDirectory(currentDirAbs) },
          enabled = !isWorkDir,
          modifier = Modifier.weight(1f).testTag("edit-scope-toggle-dir"),
        ) {
          Text(
            if (isDirAllowed) "已授权整目录 ✓" else "授权整个目录",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }

    val state by
      key(vol, dir, q, limit, epoch) {
        produceState<ScopeLoad<DeviceListing>>(ScopeLoad.Waiting) {
          value =
            try {
              if (q.isNotBlank()) delay(220)
              ScopeLoad.Ready(withContext(Dispatchers.IO) { storage.library.list(vol, dir, q, limit) })
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              ScopeLoad.Error(e.message ?: "无法读取目录")
            }
        }
      }

    when (val r = state) {
      ScopeLoad.Waiting -> LinearProgressIndicator(Modifier.fillMaxWidth())
      is ScopeLoad.Error -> EmptyState("无法列出文件", r.message)
      is ScopeLoad.Ready -> {
        val result = r.value
        LazyColumn(
          Modifier.weight(1f)
            .fillMaxWidth()
            .background(c.surface, RoundedCornerShape(18.dp))
            .padding(horizontal = 4.dp)
            .testTag("edit-scope-list"),
          contentPadding = PaddingValues(vertical = 4.dp),
          state = key(vol, dir, q) { rememberLazyListState() },
        ) {
          if (result.hits.isEmpty()) {
            item { EmptyState(if (q.isBlank()) "此目录没有文件" else "未找到匹配项") }
          }
          items(result.hits, key = { it.path }) { hit ->
            val absPath =
              remember(vol, hit.path, hit.directory, epoch) {
                if (hit.directory) storage.library.resolveDirPath(vol, hit.path)
                else storage.library.resolveFilePath(DeviceRef(vol, hit.path))
              }
            val inherited =
              absPath != null &&
                ((hit.directory &&
                  scopeSnapshot.effectiveDirectories.any { parent ->
                    parent != absPath && java.io.File(absPath).toPath().startsWith(java.io.File(parent).toPath())
                  }) ||
                  (!hit.directory && scopeSnapshot.isDirectoryAuthorized(absPath)))
            val explicitlySelected =
              absPath != null &&
                if (hit.directory) (absPath == scopeSnapshot.workDir || absPath in scopeSnapshot.directories)
                else (absPath in scopeSnapshot.files)
            val checked = inherited || explicitlySelected

            Row(
              Modifier.fillMaxWidth()
                .clickable {
                  if (hit.directory) go(hit.path)
                  else if (absPath != null && !inherited) toggleFile(absPath)
                }
                .padding(horizontal = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Box(Modifier.weight(1f)) {
                FileResultRow(
                  hit,
                  q,
                  location =
                    when {
                      hit.directory && absPath == scopeSnapshot.workDir -> "工作目录"
                      inherited -> "已随目录授权"
                      q.isNotBlank() -> hit.parent.ifEmpty { title }
                      else -> ""
                    },
                )
              }
              Checkbox(
                checked = checked,
                enabled = absPath != null && !inherited,
                onCheckedChange = {
                  if (absPath == null || inherited) return@Checkbox
                  if (hit.directory) toggleDirectory(absPath) else toggleFile(absPath)
                },
                modifier = Modifier.testTag("edit-scope-check:${hit.path}"),
              )
            }
          }
          if (result.matched > result.hits.size) {
            item {
              if (limit < 2000) {
                TextButton(onClick = { limit = (limit + 150).coerceAtMost(2000) }) {
                  Text("显示更多")
                }
              } else {
                Text(
                  "请细化关键词或进入子目录",
                  style = MaterialTheme.typography.bodySmall,
                  modifier = Modifier.padding(12.dp),
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun EnvEntryRow(kind: String, path: String, onRemove: () -> Unit) {
  val c = MaterialTheme.colorScheme
  Row(
    Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(kind, style = MaterialTheme.typography.labelSmall, color = c.primary, fontWeight = FontWeight.Medium)
    Text(
      path,
      style = MaterialTheme.typography.bodySmall,
      color = c.onSurface,
      modifier = Modifier.weight(1f),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    TextButton(
      onClick = onRemove,
      contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
      modifier = Modifier.height(26.dp),
    ) {
      Text("×", style = MaterialTheme.typography.titleSmall, color = c.onSurfaceVariant)
    }
  }
}
