package dev.andcode.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun AppearancePane(
  s: WorkbenchUi,
  model: WorkbenchModel,
  onChooseBackground: () -> Unit,
  onChooseFont: () -> Unit,
  wallpaper: ImageBitmap?,
  openFonts: () -> Unit,
) {
  Column(
    Modifier.fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = InkLayout.gutter, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(
      Modifier.horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      listOf("跟随系统", "浅色", "深色").forEachIndexed { i, name ->
        FilterChip(selected = s.theme == i, onClick = { model.setTheme(i) }, label = { Text(name) })
      }
    }
    SectionHeading("主题配色", "${MacaronPalette.presets.size} 款")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      MacaronPalette.presets.chunked(2).forEachIndexed { rowIndex, row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          row.forEachIndexed { column, preset ->
            val index = rowIndex * 2 + column
            PalettePresetCard(
              preset,
              index,
              s.palette == index,
              { model.setPalette(index) },
              Modifier.weight(1f),
            )
          }
          if (row.size == 1) Spacer(Modifier.weight(1f))
        }
      }
    }
    FontScaleSettings(s.fontScale, model::setFontScale)
    InterfaceFontSettings(s, model::selectFont, model::resetFont, model::removeFont, onChooseFont) {
      openFonts()
    }
    SectionHeading("工作台背景")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      Button(onClick = onChooseBackground, enabled = !s.busy) {
        Text(if (s.backgroundPath.isBlank()) "选择背景图片" else "更换背景图片")
      }
      if (s.backgroundPath.isNotBlank())
        OutlinedButton(onClick = model::clearBackgroundImage, enabled = !s.busy) { Text("恢复默认") }
    }
    BackgroundFrostSettings(s.backgroundFrost, wallpaper, model::setBackgroundFrost)
  }
}

@Composable
internal fun BackgroundFrostSettings(
  percent: Int,
  wallpaper: ImageBitmap?,
  onApply: (Int) -> Unit,
) {
  // Keep dragging local to the preview. Publish and save once on release.
  var preview by remember(percent) { mutableIntStateOf(percent) }
  val colors = MaterialTheme.colorScheme
  Column(
    Modifier.fillMaxWidth().testTag("background-frost-settings"),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    SectionHeading("背景毛玻璃", "$preview%")
    if (wallpaper != null) {
      val image = rememberFrostedBackdrop(wallpaper, preview)
      Surface(
        Modifier.fillMaxWidth().testTag("background-frost-preview"),
        shape = RoundedCornerShape(16.dp),
        color = colors.background,
        contentColor = colors.onBackground,
        border = BorderStroke(.5.dp, colors.outlineVariant),
      ) {
        Box(Modifier.fillMaxWidth().heightIn(min = 92.dp), contentAlignment = Alignment.Center) {
          image?.let { BackdropImage(it, preview, null, Modifier.matchParentSize()) }
          Text("正文阅读预览", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
        }
      }
    } else {
      Text("选择背景图片后可预览效果", style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant)
    }
    Slider(
      value = preview.toFloat(),
      onValueChange = { preview = it.roundToInt().coerceIn(0, 100) },
      onValueChangeFinished = { if (preview != percent) onApply(preview) },
      valueRange = 0f..100f,
      modifier = Modifier.fillMaxWidth().testTag("background-frost-slider").semantics {
        contentDescription = "背景毛玻璃强度"
      },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      Text("原图", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
      Text("柔雾", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    }
  }
}

@Composable
internal fun PalettePresetCard(
  preset: MacaronPalettePreset,
  index: Int,
  selected: Boolean,
  onSelect: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  val scheme = MaterialTheme.colorScheme
  OutlinedCard(
    onClick = { onSelect(index) },
    modifier = modifier.heightIn(min = 76.dp).testTag("palette-option-$index"),
    border =
      androidx.compose.foundation.BorderStroke(
        if (selected) 2.dp else 1.dp,
        if (selected) scheme.primary else scheme.outlineVariant,
      ),
    colors =
      CardDefaults.outlinedCardColors(
        containerColor =
          if (selected) scheme.primaryContainer.copy(alpha = .32f) else scheme.surface
      ),
  ) {
    Column(
      Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
      verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Text(
          preset.name,
          Modifier.weight(1f),
          style = MaterialTheme.typography.labelLarge,
          fontWeight = FontWeight.SemiBold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (selected) Text("✓", style = MaterialTheme.typography.labelLarge, color = scheme.primary)
      }
      Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        listOf(preset.primaryContainer, preset.secondaryContainer, preset.tertiaryContainer)
          .forEachIndexed { i, color ->
            Surface(
              shape = RoundedCornerShape(if (i == 1) 6.dp else 50.dp),
              color = color,
              border =
                androidx.compose.foundation.BorderStroke(
                  .6.dp,
                  scheme.outlineVariant.copy(alpha = .5f),
                ),
            ) {
              Spacer(Modifier.size(if (i == 1) 34.dp else 20.dp, 16.dp))
            }
          }
      }
    }
  }
}
