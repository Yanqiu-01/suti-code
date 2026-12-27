package dev.andcode.workbench

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.andcode.workbench.data.Rows

/**
 * Same action in home, history and tablet rail. Destructive actions require an explicit modal
 * confirmation.
 */
@Composable
internal fun ConversationEntry(
  task: Rows.Task,
  meta: String,
  selected: Boolean,
  canDelete: Boolean,
  armed: MutableState<String?>,
  onOpen: () -> Unit,
  onDelete: () -> Unit,
  short: Boolean = false,
  onCopyId: (String) -> Unit = {},
  sidebarOrder: SidebarOrder? = null,
  recentIds: List<String> = emptyList(),
) {
  val c = MaterialTheme.colorScheme
  val title = task.prompt.lineSequence().firstOrNull { it.isNotBlank() }?.take(120) ?: "未命名会话"
  val confirming = armed.value == task.id
  if (confirming) BackHandler { armed.value = null }
  Surface(
    modifier = Modifier.fillMaxWidth().then(sidebarOrder?.layer(task.id) ?: Modifier),
    shape = InkLayout.row,
    color =
      when {
        sidebarOrder?.held == task.id -> c.secondaryContainer
        short -> sidebarSelectionColor(selected)
        selected -> c.primaryContainer
        else -> c.surface
      },
  ) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Column(
        Modifier.weight(1f)
          .then(if (sidebarOrder != null) sidebarOrder.gesture(task.id, recentIds, onOpen, onCopyId)
            else Modifier.combinedClickable(role = Role.Button, onClick = onOpen, onLongClick = { onCopyId(task.id) }, onLongClickLabel = "复制会话 ID"))
          .testTag("open-thread-" + task.id)
          .heightIn(min = 52.dp)
          .padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.Center,
      ) {
        Text(
          title,
          Modifier.fillMaxWidth(),
          style = if (short) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
          fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
          maxLines = if (short) 1 else 2,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          when {
            sidebarOrder == null || sidebarOrder.held != task.id -> meta
            sidebarOrder.dragging -> "松手保存排序"
            recentIds.size > 1 -> "松手复制 · 拖动排序"
            else -> "松手复制会话 ID"
          },
          Modifier.fillMaxWidth(),
          style = MaterialTheme.typography.labelSmall,
          color = c.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      IconButton(
        enabled = canDelete,
        onClick = { armed.value = task.id },
        modifier =
          Modifier.testTag("delete-thread-" + task.id).semantics {
            contentDescription = "删除会话：$title"
          },
      ) {
        Glyph(
          "trash",
          Modifier.size(17.dp),
          when {
            !canDelete -> c.onSurface.copy(alpha = .38f)
            else -> c.onSurfaceVariant.copy(alpha = .76f)
          },
        )
      }
    }
  }
  if (confirming)
    AlertDialog(
      onDismissRequest = { armed.value = null },
      modifier = Modifier.testTag("delete-confirmation-${task.id}"),
      title = { Text("删除会话？") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            "消息、草稿和压缩记录将永久删除。项目文件及「变更」中的补丁保留。",
            style = MaterialTheme.typography.bodyMedium,
            color = c.onSurfaceVariant,
          )
        }
      },
      confirmButton = {
        TextButton(
          enabled = canDelete,
          onClick = {
            armed.value = null
            onDelete()
          },
          modifier = Modifier.testTag("confirm-delete-" + task.id),
          colors = ButtonDefaults.textButtonColors(contentColor = c.error),
        ) {
          Text("确认删除")
        }
      },
      dismissButton = {
        TextButton(
          onClick = { armed.value = null },
          modifier = Modifier.testTag("cancel-delete-" + task.id),
        ) {
          Text("取消")
        }
      },
    )
}

@Composable
internal fun ConversationHistoryView(
  s: WorkbenchUi,
  onOpen: (Rows.Task) -> Unit,
  onDelete: (Rows.Task) -> Unit,
  onClose: () -> Unit,
  onCopyId: (String) -> Unit = {},
) {
  var query by rememberSaveable(s.project?.id) { mutableStateOf("") }
  val armed = rememberSaveable(s.project?.id) { mutableStateOf<String?>(null) }
  val list = rememberLazyListState()
  fun filter(text: String) {
    if (text != query) list.requestScrollToItem(0)
    query = text
    armed.value = null
  }
  BackHandler(enabled = LocalPaneBackEnabled.current) {
    when {
      armed.value != null -> armed.value = null
      query.isNotEmpty() -> filter("")
      else -> onClose()
    }
  }
  val projects = remember(s.projects) { s.projects.associate { it.id to it.name } }
  val rows = remember(s.tasks, projects, query) {
    val key = query.trim()
    s.tasks.filter {
      it.prompt.contains(key, ignoreCase = true) ||
        projects[it.projectId].orEmpty().contains(key, ignoreCase = true)
    }
  }
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(
      Modifier.widthIn(max = InkLayout.readingWidth)
        .fillMaxSize()
        .padding(horizontal = InkLayout.gutter)
    ) {
      InkSearch(query, "搜索会话", Modifier.padding(top = 12.dp).testTag("history-query"), ::filter)
      Text("长按会话条目复制 ID", Modifier.fillMaxWidth().padding(top = 8.dp).testTag("history-copy-id-hint"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      LazyColumn(
        Modifier.fillMaxSize().testTag("history-list"),
        state = list,
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        if (rows.isEmpty()) item { EmptyState(if (query.isEmpty()) "暂无历史会话" else "没有匹配的会话") }
        items(rows, key = { it.id }) { t ->
          ConversationEntry(
            t,
            listOfNotNull(projects[t.projectId], stateLabel(t.state), formatTime(t.updated))
              .joinToString(" · "),
            s.task?.id == t.id,
            s.canDelete(t),
            armed,
            onOpen = { onOpen(t) },
            onDelete = { onDelete(t) },
            onCopyId = { onCopyId(it) },
          )
        }
      }
    }
  }
}
