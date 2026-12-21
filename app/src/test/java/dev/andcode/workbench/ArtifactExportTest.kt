package dev.andcode.workbench

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactExportTest {
  @Test fun duplicateFilesGetStableUniqueSuffixes() {
    assertEquals("app.apk", ArtifactExport.uniqueName("app.apk", emptySet()))
    assertEquals("app (1).apk", ArtifactExport.uniqueName("app.apk", setOf("app.apk")))
    assertEquals("app (3).apk", ArtifactExport.uniqueName("app.apk", setOf("app.apk", "app (1).apk", "app (2).apk")))
    assertEquals("README (1)", ArtifactExport.uniqueName("README", setOf("README")))
  }

  @Test fun autoSaveFiltersBuildArtifactsAndExplicitSaveOutputs() {
    assertTrue(ArtifactExport.isAutoSaveArtifact("build/app-release.apk"))
    assertTrue(ArtifactExport.isAutoSaveArtifact("dist/AndCode-1.4.5-source.zip"))
    assertFalse(ArtifactExport.isAutoSaveArtifact("shots/preview.png"))
    assertTrue(ArtifactExport.isAutoSaveArtifact("reports/output.pdf", listOf("reports/output.pdf")))
    assertFalse(ArtifactExport.isAutoSaveArtifact(""))
  }

  @Test fun probeDurationFormatsMillisAndSeconds() {
    assertEquals("1ms", formatProbeMillis(0L))
    assertEquals("420ms", formatProbeMillis(420L))
    assertEquals("1.5s", formatProbeMillis(1500L))
  }
}
