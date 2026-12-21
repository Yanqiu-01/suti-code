package dev.andcode.workbench

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import dev.andcode.core.readBytesLimited
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.nio.charset.CodingErrorAction

@Composable
internal fun SkillsSettings(
  skills: List<SkillDefinition>,
  loading: Boolean,
  locked: Boolean,
  notice: String,
  onRefresh: () -> Unit,
  onSave: (SkillDefinition, () -> Unit) -> Unit,
  onToggle: (String, Boolean) -> Unit,
  onDelete: (String, () -> Unit) -> Unit,
  onBack: () -> Unit,
) {
  val context = LocalContext.current
  var editing by remember { mutableStateOf<SkillDefinition?>(null) }
  var creating by remember { mutableStateOf(false) }
  var deleting by remember { mutableStateOf<SkillDefinition?>(null) }
  var importError by remember { mutableStateOf("") }
  var importing by remember { mutableStateOf(false) }
  val canCreate = !locked && !loading && skills.size < SkillCatalog.MAX_SKILLS
  val canFinishImport by rememberUpdatedState(canCreate)
  val scope = rememberCoroutineScope()
  val importSkill = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
    if (uri == null || importing || !canFinishImport) return@rememberLauncherForActivityResult
    importing = true
    importError = ""
    scope.launch {
      try {
        val skill = withContext(Dispatchers.IO) {
          val bytes = context.contentResolver.openInputStream(uri)?.use {
            it.readBytesLimited(SkillCatalog.MAX_FILE_BYTES + 1)
          } ?: error("无法读取所选技能文件")
          require(bytes.size <= SkillCatalog.MAX_FILE_BYTES) { "SKILL.md 超过 32 KiB" }
          val markdown = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
          SkillCatalog.parseMarkdown(SkillCatalog.newId(), uri.lastPathSegment ?: "导入技能", markdown)
        }
        if (canFinishImport) editing = skill
        else importError = "Skills 状态已变化，请空闲后重试"
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        importError = e.message ?: "技能文件无效"
      } finally {
        importing = false
      }
    }
  }

  Column(Modifier.fillMaxSize().widthIn(max = 680.dp)) {
    PageHeading("Skills", onBack, "skills-back")
    LazyColumn(
      Modifier.fillMaxSize(),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Text("技能保存在主目录的 .agents/skills/，可在文件页查看和编辑。启用后，正文会发送给当前模型供应商。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      item {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Button(enabled = canCreate && !importing, onClick = { creating = true }) { Text("新建 Skill") }
          OutlinedButton(enabled = canCreate && !importing, onClick = { importSkill.launch(arrayOf("text/markdown", "text/plain", "*/*")) }) { Text(if (importing) "正在读取…" else "导入 SKILL.md") }
          TextButton(enabled = !loading, onClick = onRefresh, modifier = Modifier.testTag("skills-refresh")) { Text(if (loading) "正在刷新…" else "刷新") }
        }
      }
      if (skills.isEmpty() && !loading) item { Text("还没有 Skill。新建后会写入主目录，或导入现有的 SKILL.md。", style = MaterialTheme.typography.bodyMedium) }
      if (skills.size >= SkillCatalog.MAX_SKILLS) item {
        Text("最多显示 ${SkillCatalog.MAX_SKILLS} 项技能。请先整理技能目录再新增。", style = MaterialTheme.typography.bodySmall)
      }
      if (notice.isNotBlank()) item { Text(notice, style = MaterialTheme.typography.bodySmall) }
      if (importError.isNotBlank()) item { Text(importError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
      items(skills, key = { it.id }) { skill ->
        Surface(
          modifier = Modifier.fillMaxWidth().testTag("skill-row-${skill.id}"),
          shape = RoundedCornerShape(14.dp),
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          border = androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Column(Modifier.weight(1f)) {
                Text(skill.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (skill.description.isNotBlank()) Text(skill.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
              Switch(
                checked = skill.enabled,
                enabled = !locked,
                onCheckedChange = { onToggle(skill.id, it) },
                modifier = Modifier.testTag("skill-enabled-${skill.id}"),
              )
              TextButton(enabled = !locked, onClick = { editing = skill }, modifier = Modifier.testTag("skill-edit-${skill.id}")) { Text("编辑") }
              TextButton(enabled = !locked, onClick = { deleting = skill }, modifier = Modifier.testTag("skill-delete-${skill.id}")) { Text("删除") }
            }
            Text("${skill.body.length} 字符 · ${if (skill.enabled) "已启用" else "已停用"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }

    }
  }

  if (creating || editing != null) {
    SkillEditorDialog(
      initial = editing,
      onDismiss = { creating = false; editing = null },
      onSave = { skill -> onSave(skill) { creating = false; editing = null } },
    )
  }
  deleting?.let { skill ->
    AlertDialog(
      onDismissRequest = { deleting = null },
      title = { Text("删除 Skill？") },
      text = { Text("将删除主目录中的 ${skill.name}/SKILL.md。此操作不会删除其他文件。") },
      confirmButton = {
        TextButton(onClick = { onDelete(skill.id) { deleting = null } }, modifier = Modifier.testTag("skill-confirm-delete")) { Text("删除") }
      },
      dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
    )
  }
}

@Composable
private fun SkillEditorDialog(
  initial: SkillDefinition?,
  onDismiss: () -> Unit,
  onSave: (SkillDefinition) -> Unit,
) {
  var draft by remember(initial?.id) {
    mutableStateOf(initial ?: SkillDefinition(SkillCatalog.newId(), "", "", "", false))
  }
  var error by remember { mutableStateOf("") }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (initial == null) "新建 Skill" else "编辑 Skill") },
    text = {
      Column(Modifier.fillMaxWidth().heightIn(max = 500.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(draft.name, { draft = draft.copy(name = it.take(100)) }, label = { Text("名称") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("skill-name"))
        OutlinedTextField(draft.description, { draft = draft.copy(description = it.take(260)) }, label = { Text("说明（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("skill-description"))
        OutlinedTextField(draft.body, { draft = draft.copy(body = it.take(SkillCatalog.MAX_FILE_BYTES)) }, label = { Text("技能指令 / SKILL.md 正文") }, minLines = 8, maxLines = 16, modifier = Modifier.fillMaxWidth().testTag("skill-body"))
        Text("上限 32 KiB；启用的技能与系统提示词合计最多 16,000 字符。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
      }
    },
    confirmButton = {
      TextButton(onClick = {
        runCatching { SkillCatalog.validate(draft) }
          .onSuccess { error = ""; onSave(draft.copy(name = draft.name.trim(), description = draft.description.trim(), body = draft.body.trim())) }
          .onFailure { error = it.message ?: "技能无效" }
      }, modifier = Modifier.testTag("skill-save")) { Text("保存") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
  )
}
