package dev.andcode.workbench

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.andcode.core.*
import kotlinx.coroutines.*

@Composable
internal fun ColumnScope.WorkspaceFilePane(
  s: WorkbenchUi,
  model: WorkbenchModel,
  onClose: () -> Unit,
  editing: Boolean,
  changeEditing: (Boolean) -> Unit,
  jumpLine: String,
  changeJumpLine: (String) -> Unit,
) {
  if (s.editorRoot.isNotBlank() && s.editorRoot != s.fileRoot) {
    Text("已切换工作目录。请切回原目录后保存，或复制下方文本。", Modifier.padding(12.dp))
    TextButton(onClick = onClose) { Text("关闭文件") }
    SelectionContainer { Text(s.editorText, Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) }
    return
  }
  val picture = ImageReference.media(s.editorPath) && s.editorPaged
  val htmlFile =
    s.editorPath.substringAfterLast('.', "").lowercase() in setOf("html", "htm")
  var htmlPreviewFile by remember(s.project?.id, s.fileRoot, s.editorPath) { mutableStateOf<java.io.File?>(null) }
  val previewScope = rememberCoroutineScope()
  htmlPreviewFile?.let { file ->
    HtmlPreviewDialog(
      path = s.editorPath,
      file = file,
      workspaceRoot = runCatching { s.project?.let { model.repo.workspace(it, scopeOverride = s.fileScope).root } }.getOrNull(),
      onOpenSource = { htmlPreviewFile = null },
      onNotify = model::notify,
      onDismiss = { htmlPreviewFile = null },
    )
  }
  val wrap = s.editorPaged && DocumentText.supported(s.editorPath)
  Row(
    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    IconButton(onClick = onClose) { Glyph("back") }
    Column(Modifier.weight(1f)) {
      Text(
        s.editorPath.substringAfterLast('/') + (if (s.editorDirty) " •" else ""),
        style = MaterialTheme.typography.titleSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if ('/' in s.editorPath)
        Text(
          s.editorPath.substringBeforeLast('/'),
          style = MaterialTheme.typography.labelSmall,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
    }
    if (htmlFile && !s.editorLoading)
      TextButton(
        onClick = {
          val p = s.project ?: return@TextButton
          previewScope.launch {
            val file =
              withContext(Dispatchers.IO) {
                runCatching { model.repo.workspace(p, scopeOverride = s.fileScope).resolve(s.editorPath) }.getOrNull()
              }
            if (file != null && file.isFile) htmlPreviewFile = file
            else model.notify("无法加载网页预览：${s.editorPath}")
          }
        }
      ) { Text("网页预览") }
    if (s.editorPaged && s.editorFullAvailable)
      TextButton(onClick = { model.openFile(s.editorPath, fullFile = true) }) { Text("完整文件") }
    if (!picture)
      TextButton(
        onClick = { changeEditing(!editing) },
        enabled = !s.editorLoading && !s.editorPaged,
      ) {
        Text(if (editing) "预览" else "编辑")
      }
    if (!picture)
      TextButton(
        onClick = model::saveEditor,
        enabled = s.editorDirty && !s.busy && !s.editorLoading,
      ) {
        Text("保存")
      }
  }
  HorizontalDivider()
  if (s.editorLoading)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator()
        s.editorProgress?.value?.takeIf { it.isNotBlank() }?.let { Text(it) }
      }
    }
  else if (picture)
    PicturePreview("${s.fileRoot}/${s.editorPath}", Modifier.fillMaxWidth().weight(1f)) {
      val file = model.repo.workspace(requireNotNull(s.project), scopeOverride = s.fileScope).resolve(s.editorPath)
      if (ImageReference.video(s.editorPath)) VideoFrames.cover(file).bitmap
      else PhotoAttachments.decode(file)
    }
  else if (editing && !s.editorPaged)
    OutlinedTextField(
      value = s.editorText,
      onValueChange = model::setEditorText,
      modifier = Modifier.fillMaxWidth().weight(1f).padding(10.dp),
      textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = AndCodeMonoFont),
      label = { Text("UTF-8 编辑器") },
    )
  else
    key(s.editorRoot, s.editorPath, s.editorPageLine, s.editorNextColumn) {
      FilePreview(s.editorText, wrap, Modifier.weight(1f).fillMaxWidth())
    }
  if (s.editorPaged && !picture)
    Row(
      Modifier.fillMaxWidth().padding(horizontal = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      TextButton(onClick = { model.openFile(s.editorPath) }, enabled = !s.editorLoading) {
        Text("首页")
      }
      OutlinedTextField(
        value = jumpLine,
        onValueChange = { changeJumpLine(it.filter(Char::isDigit)) },
        label = { Text("跳到行") },
        singleLine = true,
        modifier = Modifier.weight(1f),
      )
      TextButton(
        onClick = { model.openFile(s.editorPath, startLine = jumpLine.toIntOrNull() ?: 1) },
        enabled = (jumpLine.toIntOrNull() ?: 0) > 0 && !s.editorLoading,
      ) {
        Text("跳转")
      }
      TextButton(
        onClick = {
          model.openFile(
            s.editorPath,
            startLine = s.editorNextLine,
            startColumn = s.editorNextColumn,
          )
        },
        enabled = s.editorHasMore && !s.editorLoading,
      ) {
        Text("下一页")
      }
    }
  Row(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      if (picture && ImageReference.video(s.editorPath)) "视频"
      else if (picture) "图片"
      else if (s.editorPaged) "分页预览 · 第 ${s.editorPageLine} 行起"
      else "${remember(s.editorText){s.editorText.count{it=='\n'}+1}} 行 · UTF-8",
      style = MaterialTheme.typography.labelSmall,
      modifier = Modifier.weight(1f),
    )
    TextButton(onClick = { model.toggleReference(s.editorPath) }) {
      Text(if (s.editorPath in s.references) "移除引用" else "引用")
    }
  }
}

/** Keep a huge line or thousands of newlines out of a single native text layout. */
@Composable
internal fun FilePreview(text: String, wrap: Boolean, modifier: Modifier = Modifier) {
  val parts = remember(text) { toolPages(text.ifEmpty { "（空文件）" }) }
  val scroll = if (wrap) Modifier else Modifier.horizontalScroll(rememberScrollState())
  SelectionContainer(modifier) {
    LazyColumn(Modifier.fillMaxSize().then(scroll), contentPadding = PaddingValues(12.dp)) {
      items(parts.size) { index ->
        val part = parts[index]
        val visible = if (index > 0 && part.startsWith('\n')) part.drop(1) else part
        Text(
          visible,
          modifier = Modifier,
          style = MaterialTheme.typography.bodySmall,
          fontFamily = AndCodeMonoFont,
          softWrap = wrap,
        )
      }
    }
  }
}
