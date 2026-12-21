package dev.andcode.workbench

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val DEFAULT_FROST = 64

// Leave the original wallpaper strengths unchanged at 0%. Fade as well as blur fine detail.
internal fun backdropOpacity(percent: Int, dark: Boolean, sidebar: Boolean = false): Float {
  val base = when {
    sidebar && dark -> .45f * .22f
    sidebar -> .78f * .37f
    dark -> .16f
    else -> .14f
  }
  return base * (1f - percent.coerceIn(0, 100) * .0035f)
}

@Composable
internal fun BackdropImage(
  image: ImageBitmap,
  percent: Int,
  description: String?,
  modifier: Modifier,
  sidebar: Boolean = false,
) {
  Image(
    bitmap = image,
    contentDescription = description,
    modifier = modifier,
    contentScale = ContentScale.Crop,
    alpha = backdropOpacity(percent, MaterialTheme.colorScheme.background.luminance() < .5f, sidebar),
  )
}

// One processed wallpaper for the entire shell. Changing tabs, streaming and scrolling reuse it.
@Composable
internal fun rememberFrostedBackdrop(source: ImageBitmap?, percent: Int): ImageBitmap? {
  if (source == null || percent <= 0) return source
  return key(source) {
    val result by produceState<ImageBitmap?>(null, percent) {
      value = withContext(Dispatchers.Default) {
        frostBitmap(source.asAndroidBitmap(), percent).asImageBitmap()
      }
    }
    result
  }
}

// Bitmap-space blur keeps the effect consistent on API 26+ and out of the foreground draw pass.
internal suspend fun frostBitmap(source: Bitmap, percent: Int): Bitmap {
  if (percent <= 0) return source
  val amount = percent.coerceAtMost(100) / 100f
  val longest = maxOf(source.width, source.height)
  val scale = (512f / longest).coerceAtMost(1f)
  val width = (source.width * scale).roundToInt().coerceAtLeast(1)
  val height = (source.height * scale).roundToInt().coerceAtLeast(1)
  val small = Bitmap.createScaledBitmap(source, width, height, true)
  val pixels = IntArray(width * height)
  val transparent = try {
    small.getPixels(pixels, 0, width, 0, 0, width, height)
    small.hasAlpha()
  } finally {
    if (small !== source) small.recycle()
  }
  if (transparent) {
    for (i in pixels.indices) {
      val p = pixels[i]
      val a = p ushr 24
      if (a < 255) pixels[i] = pack(a, (p shr 16 and 255) * a / 255,
        (p shr 8 and 255) * a / 255, (p and 255) * a / 255)
    }
  }
  val radius = (maxOf(width, height) * .035f * amount).roundToInt().coerceAtLeast(1)
  blurPixels(pixels, width, height, radius)
  if (transparent) {
    for (i in pixels.indices) {
      val p = pixels[i]
      val a = p ushr 24
      if (a in 1..254) pixels[i] = pack(a, (p shr 16 and 255) * 255 / a,
        (p shr 8 and 255) * 255 / a, (p and 255) * 255 / a)
    }
  }
  return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

private fun pack(a: Int, r: Int, g: Int, b: Int) =
  (a shl 24) or (r shl 16) or (g shl 8) or b

// Three sliding box filters approximate a Gaussian. Extend the edge pixels instead of adding a rim.
internal suspend fun blurPixels(pixels: IntArray, width: Int, height: Int, radius: Int) {
  if (radius <= 0) return
  val temporary = IntArray(pixels.size)
  val count = 2 * radius + 1
  val context = currentCoroutineContext()
  fun pass(input: IntArray, output: IntArray, cols: Int, rows: Int) {
    for (y in 0 until rows) {
      if (y % 32 == 0) context.ensureActive()
      val start = y * cols
      var a = radius
      var r = radius
      var g = radius
      var b = radius
      for (i in -radius..radius) {
        val p = input[start + i.coerceIn(0, cols - 1)]
        a += p ushr 24
        r += p shr 16 and 255
        g += p shr 8 and 255
        b += p and 255
      }
      for (x in 0 until cols) {
        // Transpose on write so the same loop handles both axes, including narrow images.
        output[x * rows + y] = pack(a / count, r / count, g / count, b / count)
        val entering = input[start + (x + radius + 1).coerceAtMost(cols - 1)]
        val leaving = input[start + (x - radius).coerceAtLeast(0)]
        a += (entering ushr 24) - (leaving ushr 24)
        r += (entering shr 16 and 255) - (leaving shr 16 and 255)
        g += (entering shr 8 and 255) - (leaving shr 8 and 255)
        b += (entering and 255) - (leaving and 255)
      }
    }
  }
  repeat(3) {
    pass(pixels, temporary, width, height)
    pass(temporary, pixels, height, width)
  }
}
