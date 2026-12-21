package dev.andcode.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class GlobalFileAccessTest {
  @Test
  fun listsReadsAndGrepsAbsolutePaths() = runBlocking {
    val dir = Files.createTempDirectory("andcode-global-test").toFile()
    try {
      val sub = dir.resolve("notes").apply { mkdirs() }
      val file = sub.resolve("hello.txt").apply { writeText("alpha\nglobal-storage-ok\nomega\n") }

      assertTrue(GlobalFileAccess.isGlobalPath(dir.absolutePath))
      assertFalse(GlobalFileAccess.isGlobalPath("relative/file.txt"))
      assertFalse(GlobalFileAccess.isGlobalPath("/@device/primary/a.txt"))

      val listed = GlobalFileAccess.listDirectory(dir.absolutePath)
      assertTrue(listed.contains("\"name\":\"notes\""))

      val page = GlobalFileAccess.readPage(file.absolutePath, 1, 10, 1, 4000)
      assertTrue(page.toolText().contains("global-storage-ok"))

      val matched = GlobalFileAccess.grepPath(dir.absolutePath, "global-storage-ok", false, 10)
      assertTrue(matched.contains("global-storage-ok"))

      val recursive = GlobalFileAccess.grepPath("${dir.absolutePath}/**/*.txt", "global-storage-ok", true, 5)
      assertTrue(recursive, recursive.contains("hello.txt:"))
      val direct = GlobalFileAccess.grepPath("${dir.absolutePath}/*.txt", "global-storage-ok", true, 5)
      assertFalse(direct, direct.contains("hello.txt:"))
      val directGlob = GlobalFileAccess.globPath("${dir.absolutePath}/*.txt", 10, 0)
      assertTrue(directGlob, directGlob.contains("\"status\":\"NO_MATCH\""))
      val globbed = GlobalFileAccess.globPath("${dir.absolutePath}/**/*.txt", 10, 0)
      assertTrue(globbed.contains(file.canonicalPath))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun blocksAppPrivateCredentialPaths() = runBlocking {
    var blocked = false
    try {
      GlobalFileAccess.readPage("/data/data/dev.andcode.workbench/databases/app.db", 1, 10, 1, 4000)
    } catch (e: IllegalArgumentException) {
      blocked = e.message.orEmpty().contains("私有凭据")
    }
    assertTrue(blocked)
  }

  @Test
  fun grepSkipsSymbolicLinks() = runBlocking {
    val root = Files.createTempDirectory("andcode-global-symlink-root").toFile()
    val outside = Files.createTempDirectory("andcode-global-symlink-outside").toFile()
    try {
      root.resolve("visible.txt").writeText("visible-needle\n")
      val secretFile = outside.resolve("secret.txt").apply { writeText("symlink-secret-needle\n") }
      Files.createSymbolicLink(root.toPath().resolve("link-dir"), outside.toPath())
      Files.createSymbolicLink(root.toPath().resolve("link-file.txt"), secretFile.toPath())

      val visibleMatch = GlobalFileAccess.grepPath(root.absolutePath, "visible-needle", false, 10)
      assertTrue(visibleMatch.contains("visible-needle"))

      val secretMatch = GlobalFileAccess.grepPath(root.absolutePath, "symlink-secret-needle", false, 10)
      assertTrue(secretMatch.startsWith("未找到匹配："))
      assertFalse(secretMatch.contains("secret.txt"))
      assertFalse(secretMatch.contains("link-dir"))
      assertFalse(secretMatch.contains("link-file"))
    } finally {
      root.deleteRecursively()
      outside.deleteRecursively()
    }
  }
}
