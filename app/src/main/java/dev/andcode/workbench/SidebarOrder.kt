package dev.andcode.workbench

import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.zIndex
import kotlin.math.abs

/** Only the recent list's IDs are ordered. Recency, history and project membership stay untouched. */
internal class SidebarOrder(val list: LazyListState, private val prefs: SharedPreferences) {
  private var saved by mutableStateOf(prefs.getString("recent", null).orEmpty().lines().filter(String::isNotBlank))
  private var preview by mutableStateOf<List<String>?>(null)
  var held by mutableStateOf<String?>(null)
    private set
  private var center by mutableFloatStateOf(0f)
  private var distance = 0f
  private var started = false
  val manual get() = saved.isNotEmpty()
  val dragging get() = preview != null

  fun ids(recent: List<String>): List<String> {
    val order = preview ?: saved
    return recent.filterNot { it in order } + order.filter { it in recent }
  }

  fun save(ids: List<String>) {
    saved = ids.distinct().take(20)
    prefs.edit().apply {
      if (saved.isEmpty()) remove("recent") else putString("recent", saved.joinToString("\n"))
    }.apply()
  }

  private fun item(id: String) = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "sidebar-task-$id" }

  fun begin(id: String): Boolean {
    val row = item(id) ?: return false
    if (held != null) return false
    center = row.offset + row.size / 2f
    held = id
    started = false
    distance = 0f
    return true
  }

  fun move(dy: Float, slop: Float, rows: List<String>) {
    distance += dy
    if (!started) {
      if (abs(distance) < slop) return
      started = true
      preview = rows
      center += distance
    } else center += dy
    reorder()
  }

  private fun reorder() {
    val id = held ?: return
    val rows = preview ?: return
    val from = rows.indexOf(id)
    if (from < 0) return
    var to = from
    for (row in list.layoutInfo.visibleItemsInfo) {
      val key = (row.key as? String)?.takeIf { it.startsWith("sidebar-task-") } ?: continue
      val i = rows.indexOf(key.removePrefix("sidebar-task-"))
      if (i < 0) continue
      val mid = row.offset + row.size / 2f
      if (i < from && center <= mid) to = minOf(to, i)
      if (i > from && center >= mid) to = maxOf(to, i)
    }
    if (from != to) preview = rows.toMutableList().apply { add(to, removeAt(from)) }
  }

  fun scrollSpeed(): Float {
    if (!dragging) return 0f
    val row = item(held ?: return 0f) ?: return 0f
    val layout = list.layoutInfo
    val band = row.size * .8f
    return when {
      list.canScrollBackward && center < layout.viewportStartOffset + band -> center - layout.viewportStartOffset - band
      list.canScrollForward && center > layout.viewportEndOffset - band -> center - layout.viewportEndOffset + band
      else -> 0f
    }.coerceIn(-band, band) / 6f
  }

  suspend fun scrollEdge() {
    val speed = scrollSpeed()
    if (speed != 0f && list.scrollBy(speed) != 0f) reorder()
  }

  fun finish(id: String, commit: Boolean, copy: (String) -> Unit) {
    if (held != id) return
    val order = preview
    held = null
    preview = null
    if (commit) {
      if (order == null) copy(id) else save(order)
    }
  }

  fun layer(id: String): Modifier = if (held != id) Modifier else Modifier.zIndex(2f).graphicsLayer {
    val row = item(id)
    translationY = if (row == null || !dragging) 0f else center - row.offset - row.size / 2f
    scaleX = .98f
    scaleY = .98f
    shadowElevation = 6f * density
  }
}

@Composable
internal fun rememberSidebarOrder(): SidebarOrder {
  val context = LocalContext.current.applicationContext
  val list = androidx.compose.foundation.lazy.rememberLazyListState()
  val order = remember(context, list) { SidebarOrder(list, context.getSharedPreferences("sidebar-order", 0)) }
  val nearEdge by remember(order) { derivedStateOf { order.scrollSpeed() != 0f } }
  LaunchedEffect(order, nearEdge) {
    while (nearEdge) {
      withFrameNanos { }
      order.scrollEdge()
    }
  }
  return order
}

@Composable
internal fun SidebarOrder.gesture(id: String, rows: List<String>, open: () -> Unit, copy: (String) -> Unit): Modifier {
  val currentRows by rememberUpdatedState(rows)
  val currentCopy by rememberUpdatedState(copy)
  val haptics = LocalHapticFeedback.current
  val i = rows.indexOf(id)
  return Modifier.clickable(role = Role.Button, onClick = open)
    .semantics {
      onLongClick("复制会话 ID") { copy(id); true }
      customActions = buildList {
        if (i > 0) add(CustomAccessibilityAction("上移会话") { save(rows.toMutableList().apply { add(i - 1, removeAt(i)) }); true })
        if (i in 0 until rows.lastIndex) add(CustomAccessibilityAction("下移会话") { save(rows.toMutableList().apply { add(i + 1, removeAt(i)) }); true })
      }
    }
    .pointerInput(id, this) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // Leave ordinary scrolling and short taps to LazyColumn / clickable until the timeout.
        val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        if (!begin(id)) return@awaitEachGesture
        var commit = false
        try {
          haptics.performHapticFeedback(HapticFeedbackType.LongPress)
          while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == press.id } ?: break
            val up = change.changedToUp()
            if (change.isConsumed || event.changes.size != 1) { change.consume(); break }
            val dy = change.positionChange().y
            change.consume()
            if (dy != 0f) move(dy, viewConfiguration.touchSlop, currentRows)
            if (!change.pressed) { commit = up; break }
          }
        } finally {
          finish(id, commit, currentCopy)
        }
      }
    }
}
