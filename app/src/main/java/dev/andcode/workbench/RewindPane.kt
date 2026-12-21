package dev.andcode.workbench

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.andcode.core.parseMessages

internal data class RewindCheckpointImpact(
 val appliedCount: Int = 0,
 val pendingCount: Int = 0,
 val paths: List<String> = emptyList(),
) {
 val hasChanges: Boolean get() = appliedCount > 0 || pendingCount > 0
 fun summary(): String {
  val parts = mutableListOf<String>()
  if (appliedCount > 0) parts += "$appliedCount 项已应用改动"
  if (pendingCount > 0) parts += "$pendingCount 项待审查补丁"
  return parts.joinToString("、")
 }
}

internal fun rewindCheckpointImpact(state: WorkbenchUi, eventId: String): RewindCheckpointImpact {
 val task = state.task ?: return RewindCheckpointImpact()
 val index = state.events.indexOfFirst { it.id == eventId }
 if (index < 0) return RewindCheckpointImpact()
 val cutoff = state.events[index].created
 val affectedIds = state.events.drop(index).mapNotNull { it.patchId.takeIf { id -> id.isNotBlank() } }.toSet()
 val relevant = state.patches.filter {
  it.taskId == task.id &&
   (it.status == "APPLIED" || it.status == "PENDING") &&
   (it.id in affectedIds || it.created >= cutoff)
 }
 if (relevant.isEmpty()) return RewindCheckpointImpact()
 return RewindCheckpointImpact(
  appliedCount = relevant.count { it.status == "APPLIED" },
  pendingCount = relevant.count { it.status == "PENDING" },
  paths = relevant.map { it.path }.distinct(),
 )
}

private fun rewindPoints(state: WorkbenchUi): List<ConversationBranchPoint> {
 val task = state.task ?: return emptyList()
 return runCatching { conversationBranchPoints(parseMessages(task.history), state.events) }.getOrDefault(emptyList())
}

internal fun rewindableUserEvents(state: WorkbenchUi) = rewindPoints(state).map { it.event }

@Composable
internal fun RewindPane(
 state: WorkbenchUi,
 onRewind: (String, Boolean) -> Unit,
 onClose: () -> Unit,
) {
 BackHandler(onBack = onClose)
 val userKeys = remember(state.events) { state.events.filter { it.kind == "user" }.map { it.id to it.detail } }
 val events = remember(state.task?.history, userKeys) { rewindPoints(state) }
 var selected by rememberSaveable(state.task?.id) { mutableStateOf<String?>(null) }
 events.firstOrNull { it.event.id == selected }?.let { point ->
  val impact = remember(state.events, state.patches, point.event.id) {
   rewindCheckpointImpact(state, point.event.id)
  }
  RewindConfirmation(
   prompt = point.prompt,
   enabled = !state.busy && !state.projectLoading && !state.currentTaskRunning && !state.currentTaskLaunching,
   impact = impact,
   onCancel = { selected = null },
   onConfirm = { revertFiles ->
    selected = null
    onRewind(point.event.id, revertFiles)
   },
  )
 }
 Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
  Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
   IconButton(onClick = onClose, modifier = Modifier.testTag("rewind-back")) { Glyph("back") }
   Text("回退到历史检查点", style = MaterialTheme.typography.titleMedium)
  }
  HorizontalDivider()
  Text(
   "选择一条用户消息，将会话历史回退到该消息之前，并把原始输入放回输入框。如该节点后有 AI 文件改动，可一并回退工作区文件。",
   style = MaterialTheme.typography.bodySmall,
   modifier = Modifier.padding(vertical = 12.dp),
  )
  if (events.isEmpty()) EmptyState("没有可回退的节点")
  else LazyColumn(
   Modifier.fillMaxSize(),
   contentPadding = PaddingValues(vertical = 8.dp),
   verticalArrangement = Arrangement.spacedBy(7.dp),
  ) {
   items(events.asReversed(), key = { it.event.id }) { point ->
    val event = point.event
    val prompt = point.prompt.ifBlank { "（空消息）" }
    val impact = remember(state.events, state.patches, event.id) {
     rewindCheckpointImpact(state, event.id)
    }
    Surface(
     Modifier.fillMaxWidth()
      .clickable(
       enabled = !state.busy && !state.projectLoading && !state.currentTaskRunning && !state.currentTaskLaunching,
       onClick = { selected = event.id },
      )
      .testTag("rewind-event-${event.id}"),
     shape = RoundedCornerShape(14.dp),
     color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
     Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(prompt, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
      if (impact.hasChanges) {
       Text(
        "含 ${impact.summary()}（可联合回退）",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.tertiary,
       )
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
       Text(
        formatTime(event.created),
        Modifier.weight(1f),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
       )
       Text("回退到此处 →", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
      }
     }
    }
   }
  }
 }
}

@Composable
internal fun RewindConfirmation(
 prompt: String,
 enabled: Boolean,
 impact: RewindCheckpointImpact = RewindCheckpointImpact(),
 onCancel: () -> Unit,
 onConfirm: (Boolean) -> Unit,
) {
 var revertFiles by remember(prompt, impact) { mutableStateOf(impact.hasChanges) }
 AlertDialog(
  onDismissRequest = onCancel,
  modifier = Modifier.testTag("rewind-confirmation"),
  title = { Text("回退到这轮发送前？") },
  text = {
   Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(prompt, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
    Text(
     if (impact.hasChanges && revertFiles)
      "本轮及之后的消息和模型上下文将被移除，原始输入放回输入框，并自动撤销此节点后的 AI 文件改动（保留不冲突的手动编辑）。"
     else
      "本轮及之后的消息和模型上下文将被移除，原始输入放回输入框。工作区文件保持现状。"
    )
    if (impact.hasChanges) {
     Row(
      Modifier.fillMaxWidth().clickable { revertFiles = !revertFiles }.testTag("rewind-revert-files"),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
     ) {
      Checkbox(checked = revertFiles, onCheckedChange = { revertFiles = it })
      Column(Modifier.weight(1f)) {
       Text("同时回退 AI 文件改动（联合检查点）", style = MaterialTheme.typography.labelLarge)
       Text(
        impact.summary() +
         if (impact.paths.isNotEmpty())
          " · " + impact.paths.take(3).joinToString("、") + if (impact.paths.size > 3) " 等" else ""
         else "",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
       )
      }
     }
    }
   }
  },
  confirmButton = {
   TextButton(
    onClick = { onConfirm(impact.hasChanges && revertFiles) },
    enabled = enabled,
    modifier = Modifier.testTag("confirm-rewind"),
   ) { Text("确认回退") }
  },
  dismissButton = {
   TextButton(onClick = onCancel, modifier = Modifier.testTag("cancel-rewind")) { Text("取消") }
  },
 )
}
