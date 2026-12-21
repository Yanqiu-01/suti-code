package dev.andcode.workbench

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch

internal typealias NavigationGuard = (() -> Unit) -> Unit

private class PendingExit(val key: DraftKey, val path: String, val proceed: () -> Unit)

/** Hold a single intent, not a captured copy of the editor contents or its dirty flag. */
@Composable
internal fun rememberEditorGuard(model: WorkbenchModel): NavigationGuard {
  var pending by remember(model) { mutableStateOf<PendingExit?>(null) }
  val scope = rememberCoroutineScope()
  var saving by remember { mutableStateOf(false) }
  pending?.let { exit ->
    fun leave(discard: Boolean) {
      if (saving) return
      saving = true
      scope.launch {
        try {
          if (model.finishEdit(exit.key, discard)) {
            pending = null
            exit.proceed()
          }
        } finally { saving = false }
      }
    }
    AlertDialog(
      onDismissRequest = { if (!saving) pending = null },
      title = { Text("未保存的编辑") },
      text = { Text(exit.path) },
      confirmButton = {
        TextButton(
          modifier = Modifier.testTag("discard-edit"),
          onClick = { leave(true) },
        ) { Text("放弃并继续") }
      },
      dismissButton = {
        TextButton(onClick = { leave(false) }) { Text("保留草稿") }
        TextButton(enabled = !saving, onClick = { pending = null }) { Text("返回编辑") }
      },
    )
  }
  return remember(model) {
    { action: () -> Unit ->
      val s = model.ui.value
      if (s.editorPath.isNotBlank() && s.busy) model.notify("请等当前操作完成")
      else if (s.editorDirty) pending = PendingExit(s.editKey(), s.editorPath, action)
      else action()
    }
  }
}
