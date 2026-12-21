package dev.andcode.workbench

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Recover only our abandoned artifact staging files, never workspace files or live candidates. */
internal fun cleanStaleCandidateZips(cache: File, now: Long = System.currentTimeMillis()) {
  val name = Regex("andcode-candidate-[0-9]+\\.zip")
  val cutoff = now - 24L * 60 * 60 * 1000
  val base = cache.toPath()
  val declaredTemp = System.getProperty("java.io.tmpdir")?.let(::File)?.toPath()?.toAbsolutePath()?.normalize()
  val owned = base.toAbsolutePath().normalize()
  val directories = listOfNotNull(owned, declaredTemp?.takeIf { it.startsWith(owned) }).distinct()
  for (dir in directories) runCatching {
    if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return@runCatching
    Files.newDirectoryStream(dir) { item -> name.matches(item.fileName.toString()) }.use { files ->
      for (file in files) runCatching {
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) &&
          Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis() < cutoff) {
          Files.deleteIfExists(file)
        }
      }
    }
  }
}
