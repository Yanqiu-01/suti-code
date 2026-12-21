package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.andcode.workbench.data.Rows

@Composable
internal fun HomeScreen(
  s: WorkbenchUi,
  wide: Boolean,
  onTask: (Rows.Task) -> Unit,
  onDelete: (Rows.Task) -> Unit,
  onSettings: () -> Unit,
  onCopyId: (String) -> Unit = {},
) {
  val armed = rememberSaveable { mutableStateOf<String?>(null) }
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyColumn(
      Modifier.widthIn(max = InkLayout.readingWidth).fillMaxSize(),
      contentPadding = PaddingValues(if (wide) 24.dp else 16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      if (s.profiles.isEmpty())
        item {
          FilledTonalButton(onClick = onSettings, modifier = Modifier.fillMaxWidth()) {
            Text("添加模型")
          }
        }
      item { SectionHeading("会话") }
      if (s.recentTasks.isEmpty()) item { EmptyState("暂无会话") }
      items(s.recentTasks, key = { "task.${it.id}" }) { t ->
        ConversationEntry(
          t,
          formatTime(t.updated),
          false,
          s.canDelete(t),
          armed,
          { onTask(t) },
          { onDelete(t) },
          onCopyId = onCopyId,
        )
      }
    }
  }
}
