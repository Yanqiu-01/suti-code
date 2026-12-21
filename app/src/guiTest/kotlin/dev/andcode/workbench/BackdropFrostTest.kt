package dev.andcode.workbench

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ReturningApplication::class, qualifiers = "zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class BackdropFrostTest {
  @get:Rule val ui = createComposeRule()

  @Test fun frostSliderInAppearancePreviewsAndPersistsTheSelectedPercentage() {
    val app = RuntimeEnvironment.getApplication() as ReturningApplication
    val model = app.engine
    val image = Bitmap.createBitmap(60, 100, Bitmap.Config.ARGB_8888).asImageBitmap()
    ui.setContent {
      MaterialTheme {
        SettingsScreen(model.ui.collectAsState().value, model, {}, {}, {},
          startPage = "外观", wallpaper = image)
      }
    }
    val slider = ui.onNodeWithTag("background-frost-slider").performScrollTo()
    ui.onNodeWithTag("background-frost-preview").assertExists()
    val inFrost = hasAnyAncestor(hasTestTag("background-frost-settings"))
    ui.onNode(inFrost and hasText("64%")).assertExists()
    for (percent in listOf(37, 100, 0)) {
      slider.performSemanticsAction(SemanticsActions.SetProgress) { it(percent.toFloat()) }
      ui.waitForIdle()
      ui.onNode(inFrost and hasText("$percent%")).assertExists()
      assertEquals(percent, model.ui.value.backgroundFrost)
      assertEquals(percent, app.getSharedPreferences("ui", 0).getInt("background.frost", -1))
    }
  }

  @Test fun highContrastEdgesAreSoftenedEvenOnAndroidNineWithoutEditingTheSource() = runBlocking {
    val pixels = IntArray(200 * 80) { if (it % 200 < 100) 0xff000000.toInt() else -1 }
    val source = Bitmap.createBitmap(pixels, 200, 80, Bitmap.Config.ARGB_8888)
    assertSame(source, frostBitmap(source, 0))
    val half = frostBitmap(source, 50)
    val full = frostBitmap(source, 100)
    val mid = half.getPixel(94, 42) and 255
    val high = full.getPixel(94, 42) and 255
    assertTrue("Expected a wider blurred edge: $mid, $high", mid in 1..126 && high in (mid+1)..127)
    assertEquals(0xff000000.toInt(), source.getPixel(99, 42))
    assertEquals(-1, full.getPixel(199, 79))
  }

  @Test fun noHalosOnNarrowOrUniformWallpapers() = runBlocking {
    for ((w,h) in listOf(1 to 1, 1 to 16, 11 to 1, 20 to 15)) {
      val sample = IntArray(w*h) { 0xffac7876.toInt() }
      val original = sample.copyOf()
      blurPixels(sample, w, h, 18)
      assertArrayEquals(original, sample)
    }
  }

  @Test fun zeroPreservesOriginalContrastAndStrongerFrostNeverAddsClutter() {
    assertEquals(.14f, backdropOpacity(0, false), .00001f)
    assertEquals(.16f, backdropOpacity(0, true), .00001f)
    for (dark in listOf(false, true)) for (rail in listOf(false, true)) {
      val levels = (0..100).map { backdropOpacity(it, dark, rail) }
      assertTrue(levels.zipWithNext().all { (a,b) -> a > b && b > 0 })
    }
  }
}
