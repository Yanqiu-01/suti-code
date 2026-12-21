package dev.andcode.workbench

import androidx.compose.runtime.*
import dev.andcode.workbench.data.Rows
import kotlinx.coroutines.CancellationException

/** Load only previews and only while History is visible. Local task state stays project-scoped. */
@Composable
internal fun WorkspaceHistory(
  s: WorkbenchUi,
  model: WorkbenchModel,
  open: (Rows.Task) -> Unit,
  delete: (Rows.Task) -> Unit,
  close: () -> Unit,
  onCopyId: (String) -> Unit = {},
) {
  val previews by produceState(s.recentTasks, model, s.recentTasks, s.tasks, s.deletingId) {
    try {
      value = model.repo.historyPreviews()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      model.notify(e.message ?: "无法加载会话历史")
    }
  }
  ConversationHistoryView(s.copy(tasks = previews), open, delete, close, onCopyId)
}
