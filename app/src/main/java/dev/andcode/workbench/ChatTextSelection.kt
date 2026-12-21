package dev.andcode.workbench

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

internal val LocalChatTextAction = staticCompositionLocalOf<((String, Boolean) -> Unit)?> { null }
private object AddQuote
private object CopySelection

/** Keep native handles and links. Read the actual range when the action is chosen. */
@Composable
internal fun ChatSelection(
  modifier: Modifier = Modifier,
  state: SelectionState = rememberSelectionState(),
  content: @Composable () -> Unit,
) {
  val action = LocalChatTextAction.current
  val menu = if (action == null) modifier else modifier
    .filterTextContextMenuComponents { it.key === AddQuote || it.key === CopySelection }
    .appendTextContextMenuComponents {
      fun applySelection(copy: Boolean) {
        val text = state.selectedTexts.joinToString("\n") { it.text }
        if (text.isNotEmpty()) action(text, copy)
        state.clear()
      }
      item(key = AddQuote, label = "添加到对话") { applySelection(false); close() }
      item(key = CopySelection, label = "复制") { applySelection(true); close() }
    }
  SelectionContainer(state, menu, content)
}

/** Observe, never consume: a scroll or a link tap still belongs to the transcript. */
internal fun Modifier.observeSelectionTouch(onPress: (Boolean) -> Unit) = pointerInput(Unit) {
  awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    onPress(true)
    try {
      do {
        val event = awaitPointerEvent(PointerEventPass.Final)
        val finger = event.changes.firstOrNull { it.id == down.id } ?: break
        // A drag is reading, not a held selection. Do not queue a burst until finger-up.
        if ((finger.position - down.position).getDistance() > viewConfiguration.touchSlop) break
      } while (event.changes.any { it.pressed })
    } finally { onPress(false) }
  }
}
