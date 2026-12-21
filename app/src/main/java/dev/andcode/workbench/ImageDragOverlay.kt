package dev.andcode.workbench

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class DraggingChatImage(
  val item: ChatMedia,
  val file: File,
  val bitmap: Bitmap?,
  val startInRoot: Offset,
  val pointerInRoot: Offset,
) {
  val distancePx: Float
    get() = hypot(pointerInRoot.x - startInRoot.x, pointerInRoot.y - startInRoot.y)
}

internal class ChatImageDragState {
  var composerBounds by mutableStateOf<Rect?>(null)
  var active by mutableStateOf<DraggingChatImage?>(null)

  fun isOverComposer(pointer: Offset, marginPx: Float = 56f): Boolean {
    val rect = composerBounds ?: return false
    return pointer.x in (rect.left - marginPx)..(rect.right + marginPx) &&
      pointer.y in (rect.top - marginPx)..(rect.bottom + marginPx)
  }

  val hoveringComposer: Boolean
    get() = active?.let { isOverComposer(it.pointerInRoot) } == true

  fun start(item: ChatMedia, file: File, bitmap: Bitmap?, pointerInRoot: Offset) {
    active = DraggingChatImage(item, file, bitmap, pointerInRoot, pointerInRoot)
  }

  fun move(delta: Offset) {
    val cur = active ?: return
    active = cur.copy(pointerInRoot = cur.pointerInRoot + delta)
  }

  fun finish(
    minDragPx: Float,
    onDropToComposer: (ChatMedia, File) -> Unit,
    onTapLongPressFallback: (ChatMedia, File) -> Unit,
  ) {
    val cur = active
    active = null
    if (cur == null) return
    if (isOverComposer(cur.pointerInRoot)) {
      onDropToComposer(cur.item, cur.file)
    } else if (cur.distancePx < minDragPx) {
      onTapLongPressFallback(cur.item, cur.file)
    }
  }

  fun cancel() {
    active = null
  }
}

internal val LocalChatImageDrag = staticCompositionLocalOf<ChatImageDragState?> { null }
internal val LocalDropChatImage = staticCompositionLocalOf<((ChatMedia, File) -> Unit)?> { null }

@Composable
internal fun ChatImageDragGhost(
  dragState: ChatImageDragState,
  rootOrigin: Offset,
) {
  val current = dragState.active ?: return
  val hovering = dragState.hoveringComposer
  val c = MaterialTheme.colorScheme
  val density = LocalDensity.current
  val halfW = with(density) { 46.dp.toPx() }
  val halfH = with(density) { 46.dp.toPx() }
  val localPos = current.pointerInRoot - rootOrigin

  Box(
    Modifier
      .offset { IntOffset((localPos.x - halfW).roundToInt(), (localPos.y - halfH).roundToInt()) }
      .testTag("chat-image-drag-ghost"),
  ) {
    Surface(
      shape = RoundedCornerShape(16.dp),
      shadowElevation = 10.dp,
      color = c.surfaceContainerHigh,
      border = BorderStroke(
        width = if (hovering) 2.dp else 1.dp,
        color = if (hovering) c.primary else c.outlineVariant,
      ),
    ) {
      Column(
        Modifier.padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Box(
          Modifier.size(76.dp).clip(RoundedCornerShape(12.dp)).background(c.surfaceVariant),
          contentAlignment = Alignment.Center,
        ) {
          val bmp = current.bitmap
          if (bmp != null) {
            Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
          } else {
            Glyph("image")
          }
        }
        Text(
          if (hovering) "松手添加到输入框" else "拖到输入框添加",
          style = MaterialTheme.typography.labelSmall,
          color = if (hovering) c.primary else c.onSurfaceVariant,
          modifier = Modifier.padding(horizontal = 4.dp),
        )
      }
    }
  }
}
