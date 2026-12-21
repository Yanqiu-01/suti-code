package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class CoreBatch2FixesTest {
 @Rule @JvmField val temp = TemporaryFolder()

 @Test
 fun defaultTimeoutIsFifteenMinutes() {
  assertEquals(900, CommandRequest.DEFAULT_TIMEOUT_SECONDS)
  assertEquals(900, CommandRequest(command = "echo ok").timeoutSeconds)
 }

 @Test
 fun externalRunnerBlocksKeystoreWhileLocalRunnerAllowsIt(): Unit = runBlocking {
  val root = temp.newFolder("ws-ks")
  val w = Workspace(root)
  w.write("app.txt", "hello")
  w.writeFileBytes("debug.keystore", byteArrayOf(1, 2, 3, 4))
  w.writeFileBytes("release.jks", byteArrayOf(5, 6, 7, 8))
  w.writeFileBytes("debug.keystore.bin", byteArrayOf(9, 10, 11, 12))

  CandidateArchive.create(w, emptyList(), externalRunner = false).use { localSnap ->
   val tmp = temp.newFile("local.zip")
   localSnap.openZip().use { input -> tmp.outputStream().use { input.copyTo(it) } }
   ZipFile(tmp).use { zip ->
    val names = zip.entries().toList().map { it.name }.toSet()
    assertTrue("debug.keystore" in names)
    assertTrue("release.jks" in names)
    assertTrue("debug.keystore.bin" in names)
   }
  }

  CandidateArchive.create(w, emptyList(), externalRunner = true).use { extSnap ->
   val tmp = temp.newFile("ext.zip")
   extSnap.openZip().use { input -> tmp.outputStream().use { input.copyTo(it) } }
   ZipFile(tmp).use { zip ->
    val names = zip.entries().toList().map { it.name }.toSet()
    assertTrue("app.txt" in names)
    assertFalse("debug.keystore" in names)
    assertFalse("release.jks" in names)
    assertFalse("debug.keystore.bin" in names)
   }
  }

  val ksPatch = PatchDraft("p1", "release.jks", null, "abc")
  assertThrows(IllegalArgumentException::class.java) {
   runBlocking { CandidateArchive.create(w, listOf(ksPatch), externalRunner = true) }
  }
 }

 @Test
 fun readPageReadsTypicalSourceFileInOneShotWithoutMisleadingPartialBanner(): Unit = runBlocking {
  val root = temp.newFolder("ws-read")
  val w = Workspace(root)
  val content = (1..800).joinToString("\n") { "val line$it = $it" }
  w.write("Large.kt", content)
  val page = w.readPage("Large.kt")
  assertFalse(page.hasMore)
  assertFalse(page.partial)
  val formatted = page.toolText()
  assertFalse("Complete read must not claim partial pagination", formatted.contains("分段读取结果"))
  assertTrue(formatted.contains("800: val line800 = 800"))

  val paged = w.readPage("Large.kt", startLine = 1, maxLines = 10)
  assertTrue(paged.hasMore)
  assertTrue(paged.partial)
  assertTrue(paged.toolText().contains("以下为分段读取结果"))
 }

 @Test
 fun imageDownloadValidationBlocksPrivateAndNonHttpTargetsAndAllowsSameLoopbackApiHost() {
  assertThrows(IllegalArgumentException::class.java) {
   ImageApiClient.validateDownloadUrl("file:///etc/passwd")
  }
  assertThrows(IllegalArgumentException::class.java) {
   ImageApiClient.validateDownloadUrl("http://127.0.0.1:8080/a.png", allowedLoopbackHost = null)
  }
  assertThrows(IllegalArgumentException::class.java) {
   ImageApiClient.validateDownloadUrl("http://10.0.0.1/a.png", allowedLoopbackHost = "127.0.0.1")
  }
  assertThrows(IllegalArgumentException::class.java) {
   ImageApiClient.validateDownloadUrl("http://192.168.1.5/a.png", allowedLoopbackHost = "127.0.0.1")
  }
  assertThrows(IllegalArgumentException::class.java) {
   ImageApiClient.validateDownloadUrl("http://169.254.169.254/latest/meta-data", allowedLoopbackHost = "127.0.0.1")
  }
  val ok = ImageApiClient.validateDownloadUrl("http://127.0.0.1:8080/img.png", allowedLoopbackHost = "127.0.0.1")
  assertEquals("127.0.0.1", ok.host)
 }

 @Test
 fun imageDownloadBlocksRedirectToPrivateAddress(): Unit = runBlocking {
  val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
  val port = server.address.port
  server.createContext("/v1/images/generations") { ex ->
   val body = """{"data":[{"url":"http://127.0.0.1:$port/redirect"}]}""".toByteArray()
   ex.responseHeaders.add("Content-Type", "application/json")
   ex.sendResponseHeaders(200, body.size.toLong())
   ex.responseBody.use { it.write(body) }
  }
  server.createContext("/redirect") { ex ->
   ex.responseHeaders.add("Location", "http://169.254.169.254/secret.png")
   ex.sendResponseHeaders(302, -1)
   ex.close()
  }
  server.start()
  try {
   val client = ImageApiClient()
   val err = runCatching {
    client.generate(
     baseUrl = "http://127.0.0.1:$port/v1",
     apiKey = "sk-test-key-12345678",
     identity = ApiIdentity.CODEX,
     request = ImageGenerateRequest(prompt = "test"),
    )
   }.exceptionOrNull()
   assertNotNull(err)
   assertTrue(err!!.message.orEmpty().contains("不安全"))
  } finally {
   server.stop(0)
  }
 }

 @Test
 fun workspaceArchiveEntriesRejectsExcessiveChildren(): Unit = runBlocking {
  val root = temp.newFolder("ws-zip-limit")
  val zipFile = File(root, "many.zip")
  ZipOutputStream(zipFile.outputStream()).use { zos ->
   for (i in 0..20_005) {
    zos.putNextEntry(ZipEntry("f$i.txt"))
    zos.closeEntry()
   }
  }
  val w = Workspace(root)
  val err = runCatching { w.directoryListing("@archives/many.zip!") }.exceptionOrNull()
  assertNotNull(err)
  assertTrue(err!!.message.orEmpty().contains("超过上限"))
 }
}
