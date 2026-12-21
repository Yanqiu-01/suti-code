package dev.andcode.workbench

import dev.andcode.core.Workspace
import dev.andcode.workbench.data.PatchStorage
import dev.andcode.workbench.data.PatchWorkflow
import dev.andcode.workbench.data.Rows
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class AuditFixesTest {
  @Test
  fun patchRecoveryRecordsErrorOnFailureAndRecoversOnRetry() {
    val root = Files.createTempDirectory("andcode-patch-recover").toFile()
    try {
      val patch =
        Rows.Patch().apply {
          id = "p1"
          projectId = "proj"
          path = "Main.kt"
          before = "old"
          after = "new"
          status = "APPLYING"
        }
      var shouldFail = true
      var savedCount = 0
      val storage =
        object : PatchStorage {
          override fun patch(id: String) = if (id == patch.id) patch else null
          override fun projectRoot(projectId: String) = root
          override fun workspace(projectId: String): Workspace {
            if (shouldFail) throw IllegalStateException("storage offline")
            return Workspace(root)
          }
          override fun save(p: Rows.Patch) {
            savedCount++
          }
          override fun unfinished() = if (patch.status in setOf("APPLYING", "UNDOING")) listOf(patch) else emptyList()
        }
      val workflow = PatchWorkflow(storage)
      val failures = mutableListOf<String>()

      val failedFirst = workflow.recover { p, e -> failures += "${p.id}:${e.message}" }
      assertEquals(1, failedFirst)
      assertEquals("APPLYING", patch.status)
      assertTrue(patch.error.contains("storage offline"))
      assertEquals(listOf("p1:storage offline"), failures)
      assertTrue(savedCount >= 1)

      shouldFail = false
      root.resolve("Main.kt").writeText("new")
      val failedSecond = workflow.recover()
      assertEquals(0, failedSecond)
      assertEquals("APPLIED", patch.status)
      assertTrue(patch.error.contains("已恢复"))
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun mediaCopyBoundedEnforcesByteLimit() {
    val data = ByteArray(1024) { 7 }
    val okOut = ByteArrayOutputStream()
    val copied = MessageMediaFiles.copyBounded(ByteArrayInputStream(data), okOut, 1024L)
    assertEquals(1024L, copied)
    assertEquals(1024, okOut.size())

    val tooBig =
      runCatching {
        MessageMediaFiles.copyBounded(ByteArrayInputStream(data), ByteArrayOutputStream(), 512L)
      }
    assertTrue(tooBig.isFailure)
    assertTrue(tooBig.exceptionOrNull()?.message.orEmpty().contains("大小上限"))
  }

  @Test
  fun mediaTrimCacheEvictsOldestFilesWhileKeepingActiveFile() {
    val folder = Files.createTempDirectory("andcode-media-cache").toFile()
    try {
      val oldest = folder.resolve("a.jpg").apply { writeBytes(ByteArray(400)); setLastModified(1_000L) }
      val middle = folder.resolve("b.jpg").apply { writeBytes(ByteArray(400)); setLastModified(2_000L) }
      val newest = folder.resolve("c.jpg").apply { writeBytes(ByteArray(400)); setLastModified(3_000L) }

      MessageMediaFiles.trimCache(folder, maxBytes = 600L, keep = newest)

      assertFalse(oldest.exists())
      assertFalse(middle.exists())
      assertTrue(newest.exists())
    } finally {
      folder.deleteRecursively()
    }
  }
}
