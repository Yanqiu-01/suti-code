package dev.andcode.workbench

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class LocalJobHistoryTest {
  private fun createJob(
    root: File,
    state: String,
    workBytes: Int,
    homeBytes: Int = 0,
    logBytes: Int = 0,
  ): String {
    val id = UUID.randomUUID().toString()
    val folder = File(root, id).apply { mkdirs() }
    val work = File(folder, "work").apply { mkdirs() }
    if (workBytes > 0) File(work, "artifact.bin").writeBytes(ByteArray(workBytes) { 1 })
    if (homeBytes > 0) {
      val home = File(folder, "home").apply { mkdirs() }
      File(home, "cache.dat").writeBytes(ByteArray(homeBytes) { 2 })
    }
    if (logBytes > 0) File(folder, "output.log").writeBytes(ByteArray(logBytes) { 3 })
    File(folder, "command.sh").writeText("echo ok\n")
    val meta = buildJsonObject {
      put("job_id", id)
      put("state", state)
      put("fingerprint", "fp-$id")
      put("output", "ok")
      put("exit_code", 0)
    }
    File(folder, "job.json").writeText(meta.toString())
    return id
  }

  @Test
  fun inspectAndPruneReclaimsTerminalPayloadsWhileKeepingJobJsonAndRunningJobs() {
    val root = Files.createTempDirectory("andcode-job-history").toFile()
    try {
      val done = createJob(root, "COMPLETED", workBytes = 4096, homeBytes = 1024, logBytes = 512)
      val failed = createJob(root, "FAILED", workBytes = 2048)
      val running = createJob(root, "RUNNING", workBytes = 8192)

      val before = LocalJobHistory.inspect(root)
      assertEquals(3, before.totalJobs)
      assertEquals(2, before.reclaimableJobs)
      assertTrue(before.reclaimableBytes >= 4096L + 1024L + 512L + 2048L)

      val result = LocalJobHistory.prune(root)
      assertEquals(2, result.prunedJobs)
      assertEquals(before.reclaimableBytes, result.freedBytes)

      // Terminal job payloads removed, job.json preserved and marked pruned.
      assertFalse(File(root, "$done/work").exists())
      assertFalse(File(root, "$done/home").exists())
      assertFalse(File(root, "$done/output.log").exists())
      assertFalse(File(root, "$done/command.sh").exists())
      val doneMeta = Json.parseToJsonElement(File(root, "$done/job.json").readText()).jsonObject
      assertEquals("fp-$done", doneMeta["fingerprint"]?.jsonPrimitive?.content)
      assertEquals(true, doneMeta["pruned"]?.jsonPrimitive?.boolean)

      assertFalse(File(root, "$failed/work").exists())
      assertTrue(File(root, "$failed/job.json").isFile)

      // Running job untouched.
      assertTrue(File(root, "$running/work/artifact.bin").isFile)

      val after = LocalJobHistory.inspect(root)
      assertEquals(3, after.totalJobs)
      assertEquals(0, after.reclaimableJobs)
      assertEquals(0L, after.reclaimableBytes)
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun pruneDoesNotFollowSymlinksOutsideJobDirectory() {
    val root = Files.createTempDirectory("andcode-job-symlink").toFile()
    val outside = Files.createTempDirectory("andcode-outside").toFile()
    try {
      val victim = File(outside, "keep.txt").apply { writeText("important") }
      val done = createJob(root, "COMPLETED", workBytes = 128)
      Files.createSymbolicLink(File(root, "$done/work/escape").toPath(), outside.toPath())

      LocalJobHistory.prune(root)
      assertTrue(victim.isFile)
      assertEquals("important", victim.readText())
      assertFalse(File(root, "$done/work").exists())
    } finally {
      root.deleteRecursively()
      outside.deleteRecursively()
    }
  }

  @Test
  fun pruneSkipsCorruptOrMissingMetadataAndTrimsReplayGuard() {
    val root = Files.createTempDirectory("andcode-job-corrupt").toFile()
    try {
      val missingMeta = java.util.UUID.randomUUID().toString()
      File(root, "$missingMeta/work").mkdirs()
      File(root, "$missingMeta/work/keep.bin").writeBytes(ByteArray(512))

      val corruptMeta = java.util.UUID.randomUUID().toString()
      File(root, "$corruptMeta/work").mkdirs()
      File(root, "$corruptMeta/work/keep.bin").writeBytes(ByteArray(512))
      File(root, "$corruptMeta/job.json").writeText("{bad json")

      val done = createJob(root, "COMPLETED", workBytes = 1024)
      File(root, "$done/job.json").writeText(
        """{"job_id":"$done","fingerprint":"fp-$done","state":"COMPLETED","exit_code":0,"output":"${"x".repeat(4096)}","artifacts":[{"path":"a.bin"}]}"""
      )

      val stats = LocalJobHistory.inspect(root)
      assertEquals(1, stats.reclaimableJobs)

      val result = LocalJobHistory.prune(root)
      assertEquals(1, result.prunedJobs)
      assertTrue(File(root, "$missingMeta/work/keep.bin").isFile)
      assertTrue(File(root, "$corruptMeta/work/keep.bin").isFile)
      val meta = Json.parseToJsonElement(File(root, "$done/job.json").readText()).jsonObject
      assertEquals("fp-$done", meta["fingerprint"]?.jsonPrimitive?.content)
      assertEquals(true, meta["pruned"]?.jsonPrimitive?.boolean)
      assertEquals(null, meta["output"])
      assertEquals(null, meta["artifacts"])
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun formatStorageBytesUsesClearUnits() {
    assertEquals("0 B", formatStorageBytes(0L))
    assertEquals("512 B", formatStorageBytes(512L))
    assertEquals("2 KiB", formatStorageBytes(2048L))
    assertEquals("1.5 MiB", formatStorageBytes(1572864L))
    assertEquals("2.00 GiB", formatStorageBytes(2L * 1024L * 1024L * 1024L))
  }
}
