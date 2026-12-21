package dev.andcode.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ComplexFilesAndOutputsTest {
 @get:Rule val temp = TemporaryFolder()

 @Test
 fun readsUtf16BomAndGb18030TextWithoutBreakingBinaryErrors(): Unit = runBlocking {
  val root = temp.newFolder()
  val w = Workspace(root)

  val utf16Bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "你好 UTF-16 世界\n第二行".toByteArray(Charsets.UTF_16LE)
  w.writeFileBytes("utf16.txt", utf16Bytes)
  val utf16Page = w.readPage("utf16.txt")
  assertTrue(utf16Page.text, utf16Page.text.contains("你好 UTF-16 世界"))
  assertTrue(utf16Page.text, utf16Page.text.contains("第二行"))

  val gb = Charset.forName("GB18030")
  val gbBytes = "ASCII_HEADER_ONLY_ONCE\n中文 GBK 日志内容\n包含多行记录".toByteArray(gb)
  w.writeFileBytes("gbk.log", gbBytes)
  val gbPage = w.readPage("gbk.log")
  assertTrue(gbPage.text, gbPage.text.contains("中文 GBK 日志内容"))
  assertEquals(1, Regex("ASCII_HEADER_ONLY_ONCE").findAll(gbPage.text).count())
  assertTrue(w.grep("多行记录").contains("gbk.log:3"))

  val tinyGb = "中".toByteArray(gb)
  w.writeFileBytes("tiny-gb.txt", tinyGb)
  assertTrue(w.readPage("tiny-gb.txt").text.contains("中"))
 }

 @Test
 fun readsRelativeArchiveMemberWithoutNotRegularFileError(): Unit = runBlocking {
  val root = temp.newFolder()
  val archive = File(root, "bundle.zip")
  ZipOutputStream(archive.outputStream()).use { zip ->
   zip.putNextEntry(ZipEntry("src/Main.kt"))
   zip.write("fun main() = println(\"archive-ok\")\n".toByteArray(Charsets.UTF_8))
   zip.closeEntry()
  }
  val w = Workspace(root)
  val page = w.readPage("bundle.zip!/src/Main.kt")
  assertTrue(page.text, page.text.contains("archive-ok"))
  assertThrows(IllegalArgumentException::class.java) {
   runBlocking { w.readPage("bundle.zip!/../escape.txt") }
  }
 }

 @Test
 fun readsOdtEpubRtfAndDocumentsInsideArchives(): Unit = runBlocking {
  val root = temp.newFolder()
  val w = Workspace(root)

  // ODT
  val odt = File(root, "note.odt")
  ZipOutputStream(odt.outputStream()).use { z ->
   z.putNextEntry(ZipEntry("content.xml"))
   z.write("""<office:document-content xmlns:office="urn:o" xmlns:text="urn:t"><text:p>ODT 正文内容</text:p></office:document-content>""".toByteArray())
   z.closeEntry()
  }
  assertTrue(w.readPage("note.odt").text.contains("ODT 正文内容"))

  // EPUB
  val epub = File(root, "book.epub")
  ZipOutputStream(epub.outputStream()).use { z ->
   z.putNextEntry(ZipEntry("META-INF/container.xml"))
   z.write("""<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray())
   z.closeEntry()
   z.putNextEntry(ZipEntry("OEBPS/content.opf"))
   z.write("""<package><manifest><item id="c1" href="ch1.xhtml"/></manifest><spine><itemref idref="c1"/></spine></package>""".toByteArray())
   z.closeEntry()
   z.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
   z.write("""<html><body><h1>第一章</h1><p>EPUB 章节正文</p></body></html>""".toByteArray())
   z.closeEntry()
  }
  val epubText = w.readPage("book.epub").text
  assertTrue(epubText, epubText.contains("EPUB 章节正文"))

  // RTF
  File(root, "memo.rtf").writeText("""{\rtf1\ansi{\fonttbl{\f0 Arial;}}Hello \u20320?\u22909?\par Second line}""")
  val rtfText = w.readPage("memo.rtf").text
  assertTrue(rtfText, rtfText.contains("Hello 你好"))
  assertTrue(rtfText, rtfText.contains("Second line"))

  // DOCX inside a ZIP archive via GlobalFileAccess
  val docxBytes = java.io.ByteArrayOutputStream().also { baos ->
   ZipOutputStream(baos).use { z ->
    z.putNextEntry(ZipEntry("word/document.xml"))
    z.write("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>压缩包内的Word文档</w:t></w:r></w:p></w:body></w:document>""".toByteArray())
    z.closeEntry()
   }
  }.toByteArray()
  val outerZip = File(root, "bundle.zip")
  ZipOutputStream(outerZip.outputStream()).use { z ->
   z.putNextEntry(ZipEntry("docs/report.docx"))
   z.write(docxBytes)
   z.closeEntry()
  }
  val innerPage = GlobalFileAccess.readPage("${outerZip.absolutePath}!/docs/report.docx", 1, 50, 1, 8000)
  assertTrue(innerPage.text, innerPage.text.contains("压缩包内的Word文档"))
  val innerGrep = GlobalFileAccess.grepPath("${outerZip.absolutePath}!/docs/report.docx", "Word文档", true, 10)
  assertTrue(innerGrep, innerGrep.contains("docs/report.docx"))
 }

 @Test
 fun binaryInspectorAndKeystoreAccessWorkWhileBlockingPemAndEnv(): Unit = runBlocking {
  val root = temp.newFolder()
  val w = Workspace(root)

  // Keystore is now accessible in workspace; .pem and .env stay blocked
  val jksHeader = byteArrayOf(0xFE.toByte(), 0xED.toByte(), 0xFE.toByte(), 0xED.toByte()) + "androiddebugkey".toByteArray()
  File(root, "debug.keystore").writeBytes(jksHeader)
  File(root, "secret.pem").writeText("PRIVATE")
  File(root, ".env").writeText("SECRET=1")

  assertTrue(w.list().contains("debug.keystore"))
  assertFalse(w.list().contains("secret.pem"))
  assertFalse(w.list().contains(".env"))

  val inspected = BinaryInspector.inspectFile(w.resolve("debug.keystore"), "debug.keystore", 1, 80, 1, 8000)
  assertTrue(inspected.text, inspected.text.contains("Java KeyStore (JKS)"))
  assertTrue(inspected.text, inspected.text.contains("androiddebugkey"))
  assertTrue(inspected.text, inspected.text.contains("SHA-256:"))
 }

 @Test
 fun commandRequestValidatesSaveOutputsAndUploadIncludesThem(): Unit = runBlocking {
  val req = CommandRequest(command = "echo ok", saveOutputs = listOf("dist/app.apk", "report.pdf"))
  assertEquals(listOf("dist/app.apk", "report.pdf"), req.saveOutputs)
  assertThrows(IllegalArgumentException::class.java) {
   CommandRequest(command = "echo ok", saveOutputs = listOf("../escape.apk"))
  }
  assertThrows(IllegalArgumentException::class.java) {
   CommandRequest(command = "echo ok", saveOutputs = listOf(".env"))
  }
  assertThrows(IllegalArgumentException::class.java) {
   CommandRequest(command = "echo ok", saveOutputs = listOf("a.apk", "a.apk"))
  }

  val w = Workspace(temp.newFolder())
  w.write("a.txt", "ok")
  CandidateArchive.create(w, emptyList()).use { snap ->
   val wire = okio.Buffer()
   SnapshotUpload(req, snap, binary = true).writeTo(wire)
   val meta = Json.parseToJsonElement(wire.readUtf8(wire.readInt().toLong())).jsonObject
   val outs = meta.array("save_outputs").map { it.jsonPrimitive.content }
   assertEquals(listOf("dist/app.apk", "report.pdf"), outs)
  }
 }
}
