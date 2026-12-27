package dev.andcode.workbench

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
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
   "选择要回退的轮次",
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
    val prompt = point.prompt.trimStart().take(160).ifBlank { "（空消息）" }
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
      Text(prompt, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (impact.hasChanges) {
       Text(
        impact.summary(),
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
       Text("›", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
      }
     }
    }
   }
  }
 }
}

@Composable
internal fun RewindConfirmation(
 
 enabled: Boolean,
 impact: RewindCheckpointImpact = RewindCheckpointImpact(),
 onCancel: () -> Unit,
 onConfirm: (Boolean) -> Unit,
) {
 var revertFiles by remember(impact) { mutableStateOf(impact.hasChanges) }
 var showPaths by remember(impact) { mutableStateOf(false) }
 AlertDialog(
  onDismissRequest = onCancel,
  modifier = Modifier.testTag("rewind-confirmation"),
  title = { Text("确认回退？") },
  text = {
   Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(
     "将移除本轮及之后的消息，原输入会放回输入框。",
     modifier = Modifier.testTag("rewind-confirmation-summary"),
    )
    if (impact.hasChanges) {
     Row(
      Modifier.fillMaxWidth().heightIn(min = 48.dp)
       .toggleable(revertFiles, role = Role.Checkbox, onValueChange = { revertFiles = it })
       .testTag("rewind-revert-files"),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
     ) {
      Checkbox(checked = revertFiles, onCheckedChange = null)
      Column(Modifier.weight(1f)) {
       Text("同时回退文件改动", style = MaterialTheme.typography.labelLarge)
       Text(impact.summary(), style = MaterialTheme.typography.bodySmall)
      }
     }
     if (impact.paths.isNotEmpty()) {
      TextButton(onClick = { showPaths = !showPaths }) {
       Text(if (showPaths) "收起文件" else "查看 ${impact.paths.size} 个文件")
      }
      if (showPaths) {
       Text("勾选后将撤销已应用的改动并取消待审补丁，冲突会跳过。", style = MaterialTheme.typography.bodySmall)
       impact.paths.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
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
   ) { Text("回退") }
  },
  dismissButton = {
   TextButton(onClick = onCancel, modifier = Modifier.testTag("cancel-rewind")) { Text("取消") }
  },
 )
}
