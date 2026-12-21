package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test

class PhotoDecodeBudgetTest {
 @Test fun sampleKeepsRasterWithinPixelBudget() {
  for ((width, height) in listOf(6000 to 4000, 4095 to 4095, 24000 to 24000, 32000 to 8000)) {
   val sample = PhotoAttachments.previewSampleSize(width, height, 3072).toLong()
   assertTrue(sample >= 2)
   assertTrue(((width + sample - 1) / sample) * ((height + sample - 1) / sample) <= 6_000_000)
  }
  assertEquals(1, PhotoAttachments.previewSampleSize(1280, 960, 2048))
 }
}
