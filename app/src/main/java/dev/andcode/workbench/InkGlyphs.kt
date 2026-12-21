package dev.andcode.workbench

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

// Shared renderer for the Fold glyphs. A deliberate caller tint supports control overlays.
internal const val ICON_ASSET_SIZE_DP = 23

@Composable
internal fun InkAsset(
  kind: String,
  modifier: Modifier = Modifier,
  color: Color? = null,
  description: String? = null,
  alpha: Float = 1f,
) {
  val dark = MaterialTheme.colorScheme.background.luminance() < .5f
  val assets = if (dark) darkGlyphAssets else lightGlyphAssets
  val resource = assets[kind] ?: assets.getValue("file")
  Image(
    painter = painterResource(resource),
    contentDescription = description,
    modifier = modifier,
    contentScale = ContentScale.Fit,
    colorFilter = color?.let { ColorFilter.tint(it) },
    alpha = alpha,
  )
}

@Composable
fun Glyph(kind: String, modifier: Modifier = Modifier, color: Color? = null) {
  InkAsset(kind, modifier.size(ICON_ASSET_SIZE_DP.dp), color)
}
