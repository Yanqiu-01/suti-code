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

  @Test fun explicitDeliveryExcludesIncidentalFiles() {
    val requested = listOf("dist/release.apk", "dist/source.zip")
    val receipt = """{"state":"COMPLETED","artifacts":[{"path":"build/core.jar","bytes":1},{"path":"debug.apk","bytes":3},{"path":"dist/release.apk","bytes":12},{"path":"dist/source.zip","bytes":10}]}"""
    assertEquals(requested, ArtifactExport.autoSaveCandidates(receipt, requested).map { it.first })
    assertFalse(ArtifactExport.isAutoSaveArtifact("other/source.zip", requested))
  }

  @Test fun oldGradleReceiptDoesNotClutterChatOrDownloads() {
    val base = "work/suti-test.a7o5my/project/Suti-Code-1.6.1/"
    val paths = listOf(
      "app/build/intermediates/compile_and_runtime_r_class_jar/debug/processDebugResources/R.jar",
      "app/build/intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar",
      "core/build/libs/core.jar", "gradle/wrapper/gradle-wrapper.jar",
      "app/build/intermediates/assets/debug/nested.zip", "app/build/tmp/other.apk",
      "app/build/outputs/native-debug-symbols/release/native-debug-symbols.zip",
    ).map { base + it }
    val meta = """{"job_id":"old","endpoint":"local"}"""
    val artifacts = paths.joinToString(",") { """{"path":"$it","bytes":12,"sha256":"${"a".repeat(64)}"}""" }
    val receipt = """{"job_id":"old","state":"COMPLETED","exit_code":0,"artifacts":[$artifacts]}"""
    assertTrue(generatedFiles("$meta\n$receipt").isEmpty())
    assertTrue(ArtifactExport.autoSaveCandidates(receipt, emptyList()).isEmpty())
    assertTrue(ArtifactExport.isBuildFile(base + "app/build/intermediates/packaged_res/debug/logo.png"))
    assertFalse(ArtifactExport.isBuildFile("dist/preview.png"))
    assertTrue(ArtifactExport.isAutoSaveArtifact(base + "app/build/outputs/apk/release/app-release.apk"))
    val requested = paths.first()
    val named = receipt.replace("\"artifacts\":", """"saved_outputs":["$requested"],"artifacts":""")
    assertEquals(requested, generatedFiles("$meta\n$named").single().path)
    assertEquals(requested, ArtifactExport.autoSaveCandidates(named, listOf(requested)).single().first)
  }

  @Test fun completedCommandCanHaveMissingOutputs() {
    val event = dev.andcode.workbench.data.Rows.Event().apply {
      kind = "command_job"; status = "COMPLETED"
      detail = "{}\n" + """{"state":"COMPLETED","exit_code":0,"unsaved_outputs":["dist/source.zip"]}"""
    }
    assertEquals("未写入工作目录：dist/source.zip", commandProblem(event))
    assertEquals("COMPLETED", event.status)
  }

  @Test fun generatedFileListFollowsTheReceiptAndExplicitOutputs() {
    val hash = "7".repeat(64)
    val meta = """{"job_id":"one","endpoint":"local"}"""
    val result = """{"job_id":"one","state":"COMPLETED","exit_code":0,"saved_outputs":["out/package.apk"],"unsaved_outputs":["out/source.zip"],"artifacts":[{"path":"out/debug.apk","bytes":12,"sha256":"$hash"},{"path":"out/package.apk","bytes":2,"sha256":"$hash"},{"path":"out/source.zip","bytes":3,"sha256":"$hash"}]}"""
    val list = generatedFiles("$meta\n$result")
    assertEquals(listOf("package.apk", "source.zip"), list.map { it.name })
    assertEquals(listOf(true, false), list.map { it.written })
    assertEquals("one", list.first().job)
    assertEquals(hash, list.last().sha256)
    assertTrue(generatedFiles(meta.replace("one", "two") + "\n" + result).isEmpty())
    assertTrue(generatedFiles("$meta\n" + result.replace("COMPLETED", "FAILED").replace(":0,", ":1,")).isEmpty())
    assertTrue(generatedFiles("$meta\n" + result.replace("out/", "../")).isEmpty())
    assertTrue(generatedFiles("$meta\n" + result.replace(hash, "bad")).isEmpty())
  }

  @Test fun probeDurationFormatsMillisAndSeconds() {
    assertEquals("1ms", formatProbeMillis(0L))
    assertEquals("420ms", formatProbeMillis(420L))
    assertEquals("1.5s", formatProbeMillis(1500L))
  }
}
