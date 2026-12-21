package dev.andcode.workbench

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import java.io.File

/**
 * Merged Anthropic Serif (Latin/digits/punctuation) + Source Han Serif SC (CJK)
 * for Regular (400) and Bold (650/700), plus Anthropic Serif Italic.
 */
@OptIn(ExperimentalTextApi::class)
internal val AnthropicSerifFont =
  FontFamily(
    Font(R.font.anthropic_serif_sc_regular, weight = FontWeight.Light, style = FontStyle.Normal),
    Font(R.font.anthropic_serif_sc_regular, weight = FontWeight.Normal, style = FontStyle.Normal),
    Font(R.font.anthropic_serif_sc_regular, weight = FontWeight.Medium, style = FontStyle.Normal),
    Font(R.font.anthropic_serif_sc_bold, weight = FontWeight.SemiBold, style = FontStyle.Normal),
    Font(R.font.anthropic_serif_sc_bold, weight = FontWeight.Bold, style = FontStyle.Normal),
    Font(
      R.font.anthropic_serif_italic,
      weight = FontWeight.Normal,
      style = FontStyle.Italic,
      variationSettings = FontVariation.Settings(FontVariation.weight(400)),
    ),
    Font(
      R.font.anthropic_serif_italic,
      weight = FontWeight.Bold,
      style = FontStyle.Italic,
      variationSettings = FontVariation.Settings(FontVariation.weight(650)),
    ),
  )

internal val MapleMonoNfFont =
  FontFamily(
    Font(R.font.maple_mono_nf_regular, weight = FontWeight.Normal, style = FontStyle.Normal),
    Font(R.font.maple_mono_nf_regular, weight = FontWeight.Medium, style = FontStyle.Normal),
    Font(R.font.maple_mono_nf_bold, weight = FontWeight.SemiBold, style = FontStyle.Normal),
    Font(R.font.maple_mono_nf_bold, weight = FontWeight.Bold, style = FontStyle.Normal),
    Font(R.font.maple_mono_nf_italic, weight = FontWeight.Normal, style = FontStyle.Italic),
    Font(R.font.maple_mono_nf_italic, weight = FontWeight.Bold, style = FontStyle.Italic),
  )

internal val AndCodeDefaultFont = AnthropicSerifFont
internal val AndCodeSansFont = AndCodeDefaultFont
internal val AndCodeMonoFont = MapleMonoNfFont

private fun readableTypography(font: FontFamily, scale: Float = 1f): Typography =
  Typography().let { t ->
    fun androidx.compose.ui.text.TextStyle.scaled() =
      copy(
        fontFamily = font,
        fontSize = (fontSize.value * scale).sp,
        lineHeight = (lineHeight.value * scale).sp,
      )
    t.copy(
      displayLarge = t.displayLarge.copy(fontWeight = FontWeight.Bold).scaled(),
      displayMedium = t.displayMedium.copy(fontWeight = FontWeight.Bold).scaled(),
      displaySmall = t.displaySmall.copy(fontWeight = FontWeight.Bold).scaled(),
      headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.SemiBold).scaled(),
      headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.SemiBold).scaled(),
      headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.SemiBold).scaled(),
      titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 29.sp).scaled(),
      titleMedium = t.titleMedium.copy(fontWeight = FontWeight.Medium, fontSize = 18.sp, lineHeight = 25.sp).scaled(),
      titleSmall = t.titleSmall.copy(fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp).scaled(),
      bodyLarge =
        t.bodyLarge.copy(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 25.sp, letterSpacing = .08.sp).scaled(),
      bodyMedium =
        t.bodyMedium.copy(fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 23.sp, letterSpacing = .05.sp).scaled(),
      bodySmall = t.bodySmall.copy(fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp).scaled(),
      labelLarge = t.labelLarge.copy(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 19.sp).scaled(),
      labelMedium = t.labelMedium.copy(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp, letterSpacing = .08.sp).scaled(),
      labelSmall = t.labelSmall.copy(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp, letterSpacing = .08.sp).scaled(),
    )
  }

internal val WorkbenchTypography = readableTypography(AndCodeDefaultFont)

@Composable
internal fun workbenchTypography(fontPath: String, fontScale: Float = 1f): Typography =
  remember(fontPath, fontScale) {
    val family =
      if (fontPath.isBlank()) AndCodeDefaultFont
      else
        runCatching {
            val file = File(fontPath)
            require(file.isFile && file.length() > 0)
            FontFamily(Font(file, FontWeight.Normal))
          }
          .getOrDefault(AndCodeDefaultFont)
    readableTypography(family, fontScale)
  }
