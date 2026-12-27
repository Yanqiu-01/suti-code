package dev.andcode.workbench

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.andcode.core.SystemInstructions
import dev.andcode.core.readBytesLimited
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

@Composable
internal fun SystemPromptPane(value: String, locked: Boolean, save: (String, () -> Unit) -> Unit, close: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var draft by rememberSaveable(value) { mutableStateOf(value) }
  var importing by remember { mutableStateOf(false) }
  var importMessage by remember { mutableStateOf("") }
  var importError by remember { mutableStateOf("") }
  var previewOpen by rememberSaveable { mutableStateOf(false) }
  val canFinishImport by rememberUpdatedState(!locked)
  val error = when {
    draft.length > SystemInstructions.MAX_CHARS -> "超过 ${SystemInstructions.MAX_CHARS} 字符"
    '\u0000' in draft -> "请移除无效字符"
    else -> null
  }
  val importPrompt = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
    if (uri == null || importing || !canFinishImport) return@rememberLauncherForActivityResult
    importing = true
    importMessage = ""
    importError = ""
    scope.launch {
      try {
        val (name, prompt) = withContext(Dispatchers.IO) {
          val name = promptImportName(context, uri)
          val bytes = context.contentResolver.openInputStream(uri)?.use {
            it.readBytesLimited(SystemPromptImport.MAX_BYTES + 1)
          } ?: error("无法读取所选文件")
          require(bytes.size <= SystemPromptImport.MAX_BYTES) { "导入文件超过 128 KiB" }
          val text = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
          name to SystemPromptImport.parse(name, text)
        }
        if (canFinishImport) {
          draft = prompt
          importMessage = "$name 已载入草稿，保存后生效"
        } else {
          importError = "提示词设置已锁定，请空闲后重试"
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        importError = e.message ?: "导入失败"
      } finally {
        importing = false
      }
    }
  }
  BackHandler(onBack = close)

  BoxWithConstraints(Modifier.fillMaxSize().semantics { paneTitle = "系统提示词" }) {
    val wide = maxWidth >= 900.dp
    Column(
      Modifier.fillMaxSize().padding(horizontal = if (wide) 24.dp else 14.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = close, modifier = Modifier.semantics { contentDescription = "关闭提示词编辑器" }) { Glyph("back") }
        Text("系统提示词", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
      }
      Text(
        "设置适用于后续任务的工作指引。应用内置规则、工作区范围、工具和审批设置始终优先。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(
        Modifier.weight(1f).fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top,
      ) {
        Column(
          Modifier.weight(if (wide) 1.15f else 1f).fillMaxHeight(),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("你的指令", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text("${draft.length} / ${SystemInstructions.MAX_CHARS}", style = MaterialTheme.typography.labelSmall,
              color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
              modifier = Modifier.testTag("system-prompt-character-count"))
          }
          OutlinedTextField(
            value = draft,
            onValueChange = { draft = it; importMessage = ""; importError = "" },
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("system-prompt-input"),
            enabled = !locked && !importing,
            label = { Text("自定义工作指引") },
            placeholder = { Text("例如：优先给出结论；修改代码前先阅读相关文件；完成后运行针对性测试。") },
            isError = error != null,
            supportingText = if (error == null) null else ({ Text(error) }),
          )
          Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            OutlinedButton(
              enabled = !locked && !importing,
              onClick = { importPrompt.launch(arrayOf("text/markdown", "text/plain", "application/json", "application/*+json")) },
              modifier = Modifier.testTag("system-prompt-import"),
            ) { Text(if (importing) "正在读取…" else "导入 .md / .json") }
            TextButton(onClick = { previewOpen = true }, modifier = Modifier.testTag("system-prompt-preview-button")) { Text("预览") }
            TextButton(onClick = { draft = ""; importMessage = ""; importError = "" }, enabled = !locked && !importing && draft.isNotEmpty()) { Text("清空") }
          }
          if (importMessage.isNotBlank()) Text(importMessage, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("system-prompt-import-status"))
          if (importError.isNotBlank()) Text(importError, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("system-prompt-import-error"))
        }
        if (wide) SystemPromptPreviewCard(draft, Modifier.weight(0.9f).fillMaxHeight())
      }
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("保存后用于新请求；本轮运行中的指令不会改变。", Modifier.weight(1f),
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = close) { Text("取消") }
        Spacer(Modifier.width(6.dp))
        Button(
          onClick = { save(draft, close) },
          enabled = !locked && !importing && error == null,
          modifier = Modifier.testTag("save-system-prompt"),
        ) { Text("保存") }
      }
    }
  }

  if (previewOpen) AlertDialog(
    onDismissRequest = { previewOpen = false },
    title = { Text("提示词预览") },
    text = {
      Column(Modifier.heightIn(max = 500.dp).testTag("system-prompt-preview-dialog"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("以下自定义指令会追加到应用内置规则之后。", style = MaterialTheme.typography.bodySmall)
        SelectionContainer(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
          Text(
            draft.ifBlank { "（当前没有自定义指令，将使用应用内置规则。）" },
            modifier = Modifier.testTag("system-prompt-preview-content"),
            style = MaterialTheme.typography.bodyMedium,
          )
        }
      }
    },
    confirmButton = { TextButton(onClick = { previewOpen = false }) { Text("关闭") } },
  )
}

@Composable
private fun SystemPromptPreviewCard(draft: String, modifier: Modifier = Modifier) {
  val scheme = MaterialTheme.colorScheme
  Surface(
    modifier = modifier.testTag("system-prompt-wide-preview"),
    shape = RoundedCornerShape(18.dp),
    color = scheme.surfaceContainerLow,
    border = androidx.compose.foundation.BorderStroke(0.7.dp, scheme.outlineVariant),
  ) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Text("提示词预览", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
      Surface(shape = RoundedCornerShape(12.dp), color = scheme.primaryContainer.copy(alpha = .7f)) {
        Text("应用内置规则", Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
          style = MaterialTheme.typography.labelMedium, color = scheme.onPrimaryContainer)
      }
      Text("你的附加指令", style = MaterialTheme.typography.labelMedium, color = scheme.primary)
      Surface(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = scheme.surface,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, scheme.outlineVariant),
      ) {
        SelectionContainer(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
          Text(draft.ifBlank { "尚未设置自定义指令。" }, style = MaterialTheme.typography.bodyMedium)
        }
      }
      Text("启用的 Skills 会按现有规则合并。运行工具、工作区范围和审批权限由应用管理。",
        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    }
  }
}

private fun promptImportName(context: Context, uri: Uri): String {
  val displayName = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst()) cursor.getString(0) else null
    }
  }.getOrNull()
  return displayName?.takeIf { it.isNotBlank() }
    ?: uri.lastPathSegment.orEmpty().substringAfterLast('/').substringAfterLast(':').ifBlank { "prompt.md" }
}
