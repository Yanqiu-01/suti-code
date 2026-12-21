package dev.andcode.core

import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** Structured read-only inspection for complex/binary files when UTF-8/document text decoding is not applicable. */
internal object BinaryInspector {
 private const val MAX_SCAN_BYTES = 64L * 1024 * 1024
 private const val HEX_PREVIEW_BYTES = 256
 private const val MAX_STRINGS = 4000
 private const val MAX_STRING_LEN = 240

 suspend fun inspectFile(
  file: File,
  displayPath: String,
  startLine: Int,
  maxLines: Int,
  startColumn: Int,
  maxChars: Int,
 ): FilePage {
  require(file.isFile) { "不是普通文件" }
  return Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).use { input ->
   inspectStream(input, file.length(), displayPath, startLine, maxLines, startColumn, maxChars)
  }
 }

 suspend fun inspectStream(
  input: InputStream,
  declaredBytes: Long,
  displayPath: String,
  startLine: Int,
  maxLines: Int,
  startColumn: Int,
  maxChars: Int,
 ): FilePage {
  val digest = MessageDigest.getInstance("SHA-256")
  val head = ByteArrayOutputStream(HEX_PREVIEW_BYTES)
  val strings = mutableListOf<String>()
  val seen = LinkedHashSet<String>()
  val asciiRun = StringBuilder()
  var totalRead = 0L
  var truncatedScan = false
  val buf = ByteArray(32768)
  var utf16Buf = ByteArray(0)

  fun flushAscii() {
   if (asciiRun.length >= 4 && strings.size < MAX_STRINGS) {
    val s = asciiRun.toString().trim()
    if (s.length >= 4 && seen.add(s)) strings += s.take(MAX_STRING_LEN)
   }
   asciiRun.clear()
  }

  while (true) {
   coroutineContext.ensureActive()
   val n = input.read(buf)
   if (n < 0) break
   val room = (MAX_SCAN_BYTES - totalRead).coerceAtLeast(0L)
   val take = minOf(n.toLong(), room).toInt()
   if (take <= 0) {
    truncatedScan = true
    break
   }
   digest.update(buf, 0, take)
   if (head.size() < HEX_PREVIEW_BYTES) {
    val need = minOf(HEX_PREVIEW_BYTES - head.size(), take)
    head.write(buf, 0, need)
   }
   if (utf16Buf.size < 256 * 1024) {
    val need = minOf(256 * 1024 - utf16Buf.size, take)
    val next = ByteArray(utf16Buf.size + need)
    utf16Buf.copyInto(next)
    buf.copyInto(next, utf16Buf.size, 0, need)
    utf16Buf = next
   }
   if (strings.size < MAX_STRINGS) {
    for (i in 0 until take) {
     val b = buf[i].toInt() and 0xFF
     if (b in 0x20..0x7E) {
      if (asciiRun.length < MAX_STRING_LEN) asciiRun.append(b.toChar())
     } else {
      flushAscii()
     }
    }
   }
   totalRead += take
   if (take < n) {
    truncatedScan = true
    break
   }
  }
  flushAscii()

  // Also extract UTF-16LE readable segments (useful for OLE2 DOC/XLS/PPT, certificates, Windows binaries).
  if (strings.size < MAX_STRINGS && utf16Buf.size >= 8) {
   val wide = StringBuilder()
   fun flushWide() {
    if (wide.length >= 4 && strings.size < MAX_STRINGS) {
     val s = wide.toString().trim()
     if (s.length >= 4 && seen.add(s)) strings += s.take(MAX_STRING_LEN)
    }
    wide.clear()
   }
   var i = 0
   while (i + 1 < utf16Buf.size) {
    val ch = ((utf16Buf[i].toInt() and 0xFF) or ((utf16Buf[i + 1].toInt() and 0xFF) shl 8)).toChar()
    if ((ch.code in 0x20..0x7E) || (ch.code in 0x4E00..0x9FFF)) {
     if (wide.length < MAX_STRING_LEN) wide.append(ch)
    } else {
     flushWide()
    }
    i += 2
   }
   flushWide()
  }

  val headerBytes = head.toByteArray()
  val actualBytes = if (declaredBytes > 0L) declaredBytes else totalRead
  val format = detectFormat(headerBytes, displayPath)
  val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
  val report = buildString {
   append("[复杂/二进制文件只读检查]\n")
   append("路径: ").append(displayPath).append('\n')
   append("格式识别: ").append(format).append('\n')
   append("字节大小: ").append(actualBytes).append('\n')
   append(if (truncatedScan) "前 64 MiB SHA-256: " else "SHA-256: ").append(shaHex).append('\n')
   append("十六进制头（前 ").append(headerBytes.size).append(" 字节）:\n")
   var offset = 0
   while (offset < headerBytes.size) {
    val end = minOf(offset + 16, headerBytes.size)
    append("%04x: ".format(offset))
    for (j in offset until offset + 16) {
     if (j < end) append("%02x ".format(headerBytes[j].toInt() and 0xFF))
     else append("   ")
    }
    append(" |")
    for (j in offset until end) {
     val v = headerBytes[j].toInt() and 0xFF
     append(if (v in 0x20..0x7E) v.toChar() else '.')
    }
    append("|\n")
    offset += 16
   }
   if (strings.isNotEmpty()) {
    append("可读字符串摘录（共 ").append(strings.size).append(" 条）:\n")
    for (s in strings) append(s).append('\n')
   } else {
    append("可读字符串摘录: 无明显可读字符串\n")
   }
  }
  return textPageFromString(report, actualBytes, startLine, maxLines, startColumn, maxChars)
 }

 private fun detectFormat(h: ByteArray, path: String): String {
  fun starts(vararg bytes: Int): Boolean =
   h.size >= bytes.size && bytes.indices.all { (h[it].toInt() and 0xFF) == bytes[it] }
  val ext = path.substringAfterLast('.', "").lowercase()
  return when {
   starts(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "PNG 图像"
   starts(0xFF, 0xD8, 0xFF) -> "JPEG 图像"
   starts(0x47, 0x49, 0x46, 0x38) -> "GIF 图像"
   h.size >= 12 && starts(0x52, 0x49, 0x46, 0x46) && h[8].toInt() == 'W'.code && h[9].toInt() == 'E'.code -> "WebP 图像"
   starts(0x42, 0x4D) -> "BMP 图像"
   starts(0x25, 0x50, 0x44, 0x46, 0x2D) -> "PDF 文档"
   starts(0x50, 0x4B, 0x03, 0x04) -> when (ext) {
    "apk" -> "Android APK 安装包 (ZIP)"
    "jar" -> "Java JAR 归档 (ZIP)"
    "docx", "xlsx", "pptx" -> "Office OpenXML 文档 (ZIP)"
    else -> "ZIP 归档"
   }
   starts(0x1F, 0x8B) -> "GZIP 压缩文件"
   starts(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> "XZ 压缩文件"
   starts(0x28, 0xB5, 0x2F, 0xFD) -> "Zstandard (zstd) 压缩文件"
   starts(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> "7-Zip 压缩文件"
   starts(0x7F, 0x45, 0x4C, 0x46) -> "ELF 二进制/原生共享库 (.so)"
   starts(0x64, 0x65, 0x78, 0x0A) -> "Android DEX 字节码"
   starts(0xCA, 0xFE, 0xBA, 0xBE) -> "Java Class 字节码"
   starts(0x53, 0x51, 0x4C, 0x69, 0x74, 0x65, 0x20, 0x66) -> "SQLite 3 数据库"
   starts(0xFE, 0xED, 0xFE, 0xED) -> "Java KeyStore (JKS)"
   starts(0xCE, 0xCE, 0xCE, 0xCE) -> "Java KeyStore (JCEKS)"
   starts(0x30, 0x82) && ext in setOf("keystore", "jks", "p12", "pfx", "bin", "der", "cer", "crt") -> "PKCS12 / ASN.1 DER 密钥库或证书"
   starts(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) -> "Microsoft OLE2 复合文档（旧版 DOC/XLS/PPT）"
   starts(0x00, 0x61, 0x73, 0x6D) -> "WebAssembly (WASM) 模块"
   h.size >= 8 && h[4].toInt() == 'f'.code && h[5].toInt() == 't'.code && h[6].toInt() == 'y'.code && h[7].toInt() == 'p'.code -> "MP4 / ISO 媒体容器"
   else -> if (ext.isNotEmpty()) "二进制文件 (.$ext)" else "二进制文件"
  }
 }
}
