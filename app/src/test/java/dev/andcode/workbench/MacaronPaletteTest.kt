package dev.andcode.workbench

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class MacaronPaletteTest {
 private fun contrast(a:Color,b:Color):Double{val l=a.luminance().toDouble();val r=b.luminance().toDouble();return (maxOf(l,r)+.05)/(minOf(l,r)+.05)}
 private fun pairs(c:ColorScheme)=listOf(c.onSurface to c.surface,c.onBackground to c.background,c.onPrimary to c.primary,c.onSecondary to c.secondary,c.onTertiary to c.tertiary,c.onError to c.error,c.onPrimaryContainer to c.primaryContainer,c.onSecondaryContainer to c.secondaryContainer,c.onTertiaryContainer to c.tertiaryContainer,c.onErrorContainer to c.errorContainer,c.onSurfaceVariant to c.surfaceContainer,c.onSurfaceVariant to c.surfaceVariant,c.onSurfaceVariant to c.primaryContainer,c.onSurfaceVariant to c.secondaryContainer,c.onSurfaceVariant to c.tertiaryContainer,c.onSurfaceVariant to c.surfaceContainerHighest,c.primary to c.surface,c.error to c.surface)
 @Test fun everyLightMacaronPaletteKeepsTextAndControlsAccessible(){MacaronPalette.presets.indices.forEach{i->pairs(MacaronPalette.scheme(i,false)).forEach{(a,b)->assertTrue("palette=$i $a on $b: ${contrast(a,b)}",contrast(a,b)>=4.5)}}}
 @Test fun everyDarkMacaronPaletteKeepsTextAndControlsAccessible(){MacaronPalette.presets.indices.forEach{i->pairs(MacaronPalette.scheme(i,true)).forEach{(a,b)->assertTrue("palette=$i $a on $b: ${contrast(a,b)}",contrast(a,b)>=4.5)}}}
 @Test fun bodyAndMutedLabelsRemainReadableOverBrightOrDarkWallpaper(){MacaronPalette.presets.indices.forEach{i->for((dark,opacity) in listOf(false to .14f,true to .16f)){val c=MacaronPalette.scheme(i,dark);for(wall in listOf(Color.White,Color.Black)){val bg=wall.copy(alpha=opacity).compositeOver(c.background);assertTrue("palette=$i wallpaper body",contrast(c.onSurface,bg)>=4.5);assertTrue("palette=$i wallpaper muted",contrast(c.onSurfaceVariant,bg)>=4.5)}}}}
 @Test fun markdownEmphasisRemainsReadableOnWallpaper(){
  for (index in MacaronPalette.presets.indices) {
   for ((dark, alpha) in listOf(false to .14f, true to .16f)) {
    val scheme = MacaronPalette.scheme(index, dark)
    assertNotEquals(scheme.onSurface, scheme.emphasisInk)
    for (paper in listOf(Color.White, Color.Black)) {
     val backdrop = paper.copy(alpha = alpha).compositeOver(scheme.background)
     val ratio = contrast(scheme.emphasisInk, backdrop)
     assertTrue("palette=$index dark=$dark contrast=$ratio", ratio >= 4.5)
    }
   }
  }
 }
 @Test fun allPresetNamesAndAccentFamiliesAreDistinct(){assertEquals(listOf("暖纸 · 炭墨","豆蔻粉 · 粉蓝","晴空蓝 · 樱花粉","浅橙 · 浅粉","薄荷 · 奶油"),MacaronPalette.presets.map{it.name});assertEquals(5,MacaronPalette.presets.map{it.primaryContainer}.toSet().size);assertEquals(5,MacaronPalette.presets.map{it.secondaryContainer}.toSet().size)}
 @Test fun eachPaletteKeepsThreeDistinctPastelRolesAndOneErrorRole(){MacaronPalette.presets.indices.forEach{i->val c=MacaronPalette.scheme(i,false);assertEquals(4,setOf(c.primaryContainer,c.secondaryContainer,c.tertiaryContainer,c.errorContainer).size)}}
}
