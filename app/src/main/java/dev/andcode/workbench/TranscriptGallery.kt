package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.*

/** The gallery belongs to the thread, not to a lazily disposed thumbnail. */
internal val LocalOpenPicture = staticCompositionLocalOf<((String, List<ChatMedia>, Int) -> Unit)?> { null }
private class PictureRequest(val id: String, val group: List<ChatMedia>, val index: Int, val rows: List<TranscriptItem>)
internal data class PictureSequence(val items: List<ChatMedia>, val start: Int)

internal suspend fun pictureSequence(
  rows: List<TranscriptItem>, id: String, group: List<ChatMedia>, index: Int,
  exists: suspend (String) -> Boolean,
): PictureSequence {
  val pictures = mutableListOf<ChatMedia>()
  var start = -1
  for (row in rows) {
    currentCoroutineContext().ensureActive()
    val key = when (row) {
      is TranscriptItem.User -> row.e.id
      is TranscriptItem.Reply -> row.e.id
      else -> row.key
    }
    if (key == id) {
      start = pictures.size + group.take(index).count { !it.video }
      pictures += group.filterNot { it.video }
      continue
    }
    when (row) {
      is TranscriptItem.User -> row.media?.keys?.forEach { path ->
        val item = ChatMedia(path, stored = true)
        if (!item.video) pictures += item
      }
      is TranscriptItem.Activity -> pictures += row.media.filterNot { it.video || it.commandImage }
      is TranscriptItem.Results -> pictures += row.media.filterNot { it.video }
      is TranscriptItem.Reply -> if (row.e.status != "RUNNING") {
        for (item in mediaReply(row.e.detail).items) {
          if (item.video || (!item.remote && item.source in row.shownMedia)) continue
          if (!item.implicit || item.remote || item.stored || exists(item.source)) pictures += item
        }
      }
      else -> Unit
    }
  }
  if (start !in pictures.indices) return PictureSequence(group, index)
  return PictureSequence(pictures, start)
}

@Composable
internal fun TranscriptGallery(rows: List<TranscriptItem>, content: @Composable () -> Unit) {
  val workspace = LocalMediaWorkspace.current
  val latest by rememberUpdatedState(rows)
  var open by remember(workspace) { mutableStateOf<PictureRequest?>(null) }
  val show: (String, List<ChatMedia>, Int) -> Unit = remember(workspace) {
    { id, group, index -> open = PictureRequest(id, group, index, latest) }
  }
  CompositionLocalProvider(LocalOpenPicture provides show) { content() }
  val request = open ?: return
  key(request) {
    val sequence by produceState<PictureSequence?>(null) {
      value = withContext(Dispatchers.IO) {
        try {
          val root by lazy { workspace?.invoke() }
          pictureSequence(request.rows, request.id, request.group, request.index) { path ->
            runCatching { root?.resolve(path)?.isFile == true }.getOrDefault(false)
          }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { PictureSequence(request.group, request.index) }
      }
    }
    val ready = sequence
    if (ready != null) {
      MediaGalleryFullscreenDialog(ready.items, ready.start, request.id, onDismiss = { open = null })
    } else {
      var slow by remember { mutableStateOf(false) }
      LaunchedEffect(Unit) { delay(180); slow = true }
      if (slow) Dialog(onDismissRequest = { open = null }) {
        Surface(shape = MaterialTheme.shapes.medium) {
          Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            TextButton(onClick = { open = null }) { Text("取消打开图片") }
          }
        }
      }
    }
  }
}
