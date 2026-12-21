package dev.andcode.workbench

import dev.andcode.core.text
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale

internal data class JobHistoryStats(
  val totalJobs: Int = 0,
  val reclaimableJobs: Int = 0,
  val reclaimableBytes: Long = 0L,
)

internal data class JobPruneResult(
  val prunedJobs: Int = 0,
  val freedBytes: Long = 0L,
)

internal fun formatStorageBytes(bytes: Long): String {
  val value = bytes.coerceAtLeast(0L)
  val kib = 1024.0
  val mib = kib * 1024.0
  val gib = mib * 1024.0
  return when {
    value >= gib -> String.format(Locale.US, "%.2f GiB", value / gib)
    value >= mib -> String.format(Locale.US, "%.1f MiB", value / mib)
    value >= kib -> String.format(Locale.US, "%.0f KiB", value / kib)
    else -> "$value B"
  }
}

/** Inspect and reclaim finished local runner job payloads while preserving job.json replay guards. */
internal object LocalJobHistory {
  private val uuid = Regex("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}")
  private val terminalStates = setOf("COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT", "INTERRUPTED")
  private val payloadNames = listOf("work", "home", "tmp", "output.log", "command.sh")

  fun inspect(jobsDir: File): JobHistoryStats {
    if (!jobsDir.isDirectory || Files.isSymbolicLink(jobsDir.toPath())) return JobHistoryStats()
    var totalJobs = 0
    var reclaimableJobs = 0
    var reclaimableBytes = 0L
    val entries = jobsDir.listFiles().orEmpty()
    for (folder in entries) {
      if (!uuid.matches(folder.name) || Files.isSymbolicLink(folder.toPath()) || !folder.isDirectory) continue
      totalJobs++
      val state = readJobState(folder) ?: continue
      if (state !in terminalStates) continue
      val bytes = payloadBytes(folder)
      if (bytes > 0L) {
        reclaimableJobs++
        reclaimableBytes += bytes
      }
    }
    return JobHistoryStats(totalJobs, reclaimableJobs, reclaimableBytes)
  }

  fun prune(jobsDir: File, keepJobIds: Set<String> = emptySet()): JobPruneResult {
    if (!jobsDir.isDirectory || Files.isSymbolicLink(jobsDir.toPath())) return JobPruneResult()
    var prunedJobs = 0
    var freedBytes = 0L
    val entries = jobsDir.listFiles().orEmpty()
    for (folder in entries) {
      if (!uuid.matches(folder.name) || folder.name in keepJobIds) continue
      if (Files.isSymbolicLink(folder.toPath()) || !folder.isDirectory) continue
      val state = readJobState(folder) ?: continue
      if (state !in terminalStates) continue
      val before = payloadBytes(folder)
      var attemptedAny = false
      for (name in payloadNames) {
        val target = File(folder, name)
        if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
          removeTreeNoFollow(target)
          attemptedAny = true
        }
      }
      if (attemptedAny) {
        val after = payloadBytes(folder)
        val actualFreed = (before - after).coerceAtLeast(0L)
        if (after == 0L || actualFreed > 0L) {
          markPruned(File(folder, "job.json"))
          prunedJobs++
          freedBytes += actualFreed
        }
      }
    }
    return JobPruneResult(prunedJobs, freedBytes)
  }

  private fun readJobState(folder: File): String? {
    val meta = File(folder, "job.json")
    if (!Files.isRegularFile(meta.toPath(), LinkOption.NOFOLLOW_LINKS) || meta.length() > 512 * 1024) return null
    return runCatching {
      Json.parseToJsonElement(meta.readText()).jsonObject.text("state").takeIf { it.isNotBlank() }
    }.getOrNull()
  }

  private fun markPruned(meta: File) {
    if (!Files.isRegularFile(meta.toPath(), LinkOption.NOFOLLOW_LINKS) || meta.length() > 512 * 1024) return
    runCatching {
      val existing = Json.parseToJsonElement(meta.readText()).jsonObject
      val updated = buildJsonObject {
        for (key in listOf("job_id", "fingerprint", "state", "exit_code", "created", "finished")) {
          existing[key]?.let { put(key, it) }
        }
        put("pruned", true)
        put("pruned_at", System.currentTimeMillis() / 1000.0)
      }
      val tmp = File(meta.parentFile, "job.tmp")
      tmp.writeText(updated.toString())
      if (!tmp.renameTo(meta)) {
        meta.writeText(updated.toString())
        tmp.delete()
      }
    }
  }

  private fun payloadBytes(folder: File): Long {
    var total = 0L
    for (name in payloadNames) {
      total += sizeNoFollow(File(folder, name))
    }
    return total
  }

  private fun sizeNoFollow(file: File): Long {
    val path = file.toPath()
    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return 0L
    if (Files.isSymbolicLink(path)) return 0L
    if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return runCatching { Files.size(path) }.getOrDefault(0L)
    if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return 0L
    var sum = 0L
    val stack = ArrayDeque<File>()
    stack.add(file)
    while (stack.isNotEmpty()) {
      val current = stack.removeLast()
      val children = current.listFiles() ?: continue
      for (child in children) {
        val cp = child.toPath()
        if (Files.isSymbolicLink(cp)) continue
        if (Files.isDirectory(cp, LinkOption.NOFOLLOW_LINKS)) {
          stack.add(child)
        } else if (Files.isRegularFile(cp, LinkOption.NOFOLLOW_LINKS)) {
          sum += runCatching { Files.size(cp) }.getOrDefault(0L)
        }
      }
    }
    return sum
  }

  private fun removeTreeNoFollow(target: File) {
    runCatching { dev.andcode.core.RootfsArchive.removeTree(target) }
  }
}
