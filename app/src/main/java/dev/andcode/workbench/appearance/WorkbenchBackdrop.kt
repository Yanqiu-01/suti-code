package dev.andcode.workbench

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.key
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberBackdrop(
  path: String,
  revision: Long,
): androidx.compose.ui.graphics.ImageBitmap? {
  if (path.isBlank()) return null
  return key(path, revision) {
    val backdrop by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null) {
      value = withContext(Dispatchers.IO) { decodeBackground(path) }
    }
    backdrop
  }
}

private fun decodeBackground(path: String): androidx.compose.ui.graphics.ImageBitmap? =
  runCatching {
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeFile(path, bounds)
      if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
      var sample = PhotoAttachments.previewSampleSize(bounds.outWidth, bounds.outHeight, 1800)
      for (attempt in 0..1) {
        try {
          return BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply {
              inSampleSize = sample
              inPreferredConfig = Bitmap.Config.RGB_565
            },
          )?.asImageBitmap()
        } catch (_: OutOfMemoryError) {
          sample *= 2
        }
      }
      null
    }
    .getOrNull()
