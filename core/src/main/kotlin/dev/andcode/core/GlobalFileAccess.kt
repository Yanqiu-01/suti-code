package dev.andcode.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

/**
 * Read-only access to absolute filesystem paths on the device (e.g. /storage/emulated/0/... or /sdcard/...),
 * including direct streaming inspection of ZIP/JAR/APK archive members via `path.zip!/inner/path`,
 * while still protecting the app's own private credential storage directory.
 */
internal object GlobalFileAccess {
  private val PRIVATE_APP_PATTERNS =
    listOf(
      Regex("^/data/data/dev\\.andcode(\\.[^/]+)?(/|$)"),
      Regex("^/data/user/\\d+/dev\\.andcode(\\.[^/]+)?(/|$)"),
      Regex("^/data/user_de/\\d+/dev\\.andcode(\\.[^/]+)?(/|$)"),
    )
  private val ARCHIVE_PATH_PATTERN =
    Regex("""^(.+?\.(?:zip|jar|apk))!(?:/(.*))?$""", RegexOption.IGNORE_CASE)
  private val ARCHIVE_EXTS = setOf("zip", "jar", "apk")
  private const val MAX_ARCHIVE_ENTRY_BYTES = 64L * 1024 * 1024

  private data class GlobalArchiveSpec(val file: File, val inner: String)

  fun isGlobalPath(path: String): Boolean {
    val trimmed = path.trim()
    return trimmed.startsWith("/") && !DeviceRef.isDevice(trimmed)
  }

  fun isArchivePath(path: String): Boolean =
    ARCHIVE_PATH_PATTERN.matches(path.trim())

  fun isArchiveName(path: String) = path.substringAfterLast('.', "").lowercase() in ARCHIVE_EXTS
  fun archiveBase(path: String) = ARCHIVE_PATH_PATTERN.matchEntire(path)?.groupValues?.get(1)
    ?: path.takeIf(::isArchiveName)

  private fun isArchiveFile(file: File): Boolean = file.isFile && isArchiveName(file.name)

  internal fun isProtectedAppPrivate(canonicalPath: String): Boolean =
    PRIVATE_APP_PATTERNS.any { it.containsMatchIn(canonicalPath) }

  private fun safeInnerPath(raw: String): String {
    val value = raw.trim().trim('/')
    if (value.isEmpty() || value.split('/').all { it.isBlank() || it == "." }) return ""
    require('\\' !in value && value.none { it.code < 32 }) { "归档成员路径无效：$raw" }
    val segments = value.split('/').filter { it.isNotBlank() && it != "." }
    require(segments.none { it == ".." }) { "归档成员路径无效：$raw" }
    return segments.joinToString("/")
  }

  private fun limitedZipStream(
    zip: ZipFile,
    entry: java.util.zip.ZipEntry,
    maxBytes: Long,
    onRead: (Long) -> Unit = {},
  ): java.io.InputStream {
    val declared = entry.size
    require(declared <= maxBytes) { "归档内单文件超过 ${maxBytes / 1024 / 1024} MiB 读取上限：${entry.name}" }
    val raw = zip.getInputStream(entry)
    return object : java.io.FilterInputStream(raw) {
      private var total = 0L
      private fun charge(n: Int) {
        if (n <= 0) return
        total += n
        require(total <= maxBytes) { "归档内单文件实际解压超过 ${maxBytes / 1024 / 1024} MiB 读取上限：${entry.name}" }
        onRead(n.toLong())
      }
      override fun read(): Int = super.read().also { if (it >= 0) charge(1) }
      override fun read(b: ByteArray, off: Int, len: Int): Int =
        super.read(b, off, len).also { if (it > 0) charge(it) }
    }
  }

  private fun parseArchiveSpec(rawPath: String): GlobalArchiveSpec? {
    val match = ARCHIVE_PATH_PATTERN.matchEntire(rawPath.trim()) ?: return null
    val archiveFile = resolveReadable(match.groupValues[1])
    if (!archiveFile.isFile) throw IOException("归档路径不是文件：${archiveFile.path}")
    val inner = safeInnerPath(match.groupValues[2])
    return GlobalArchiveSpec(archiveFile, inner)
  }

  private fun resolveReadable(rawPath: String): File {
    val clean = rawPath.trim()
    require(clean.isNotEmpty() && '\u0000' !in clean) { "路径无效" }
    val raw = File(clean)
    val canonical = try { raw.canonicalFile } catch(e: IOException) {
      throw IOException("无法解析手机路径，请检查挂载状态及访问权限：$clean", e)
    }
    require(!isProtectedAppPrivate(canonical.path)) { "不能读取应用自身私有凭据目录：$clean" }
    if (!canonical.exists()) {
      if ("!/" in clean) throw IOException("无法解析归档路径，请用 list_files 查看 file.zip!/ 后选择成员：$clean")
      if (!Files.notExists(canonical.toPath())) throw IOException("无法确认手机路径，请检查存储授权或受限目录：$clean")
      throw IOException("路径不存在：$clean")
    }
    if (!canonical.canRead()) {
      throw IOException("无法读取该手机路径（请确认已授予「所有文件访问权限」）：$clean")
    }
    return canonical
  }

  private suspend fun listArchiveDirectory(
    archiveFile: File,
    innerDir: String,
    maxResults: Int,
    offset: Int,
    displayArchive: String? = null,
  ): String {
    coroutineContext.ensureActive()
    val limit = maxResults.coerceAtLeast(1)
    val start = offset.coerceAtLeast(0)
    val archiveDisplay = displayArchive ?: archiveFile.path
    val prefix = if (innerDir.isEmpty()) "" else "$innerDir/"
    val entriesMap = linkedMapOf<String, Pair<Boolean, Long>>()
    ZipFile(archiveFile).use { zip ->
      val all = zip.entries()
      var scanned = 0
      var nameBytes = 0L
      while (all.hasMoreElements()) {
        coroutineContext.ensureActive()
        val entry = all.nextElement()
        val name = entry.name
        scanned++
        nameBytes += name.length.toLong() * 2L
        require(scanned <= 100_000 && nameBytes <= 16L * 1024 * 1024) { "归档目录条目过多或路径总长超出上限，已中止枚举" }
        if (name.startsWith("/") || '\\' in name || name.split('/').any { it == ".." }) continue
        if (!name.startsWith(prefix) || name == prefix) continue
        val rest = name.removePrefix(prefix).trimEnd('/')
        if (rest.isEmpty()) continue
        val child = rest.substringBefore('/')
        val isDir = '/' in rest || entry.isDirectory || name.endsWith('/')
        val existing = entriesMap[child]
        if (existing == null) {
          require(entriesMap.size < 20_000) { "归档单层目录子项超过上限，已中止枚举" }
          entriesMap[child] = isDir to (if (isDir) 0L else entry.size.coerceAtLeast(0L))
        } else if (!existing.first && isDir) {
          entriesMap[child] = true to 0L
        }
      }
      if (entriesMap.isEmpty() && innerDir.isNotEmpty() && zip.getEntry(prefix)?.isDirectory != true) {
        val exact = zip.getEntry(innerDir)
        if (exact != null && !exact.isDirectory) {
          val fullPath = "$archiveDisplay!/$innerDir"
          return buildJsonObject {
            put("path", fullPath)
            put("archive", archiveDisplay)
            put("kind", "archive_file")
            put("size", exact.size.coerceAtLeast(0L))
            put("items", buildJsonArray {
              add(buildJsonObject {
                put("name", innerDir.substringAfterLast('/'))
                put("path", fullPath)
                put("type", "file")
                put("size", exact.size.coerceAtLeast(0L))
              })
            })
            put("total", 1)
            put("truncated", false)
          }.toString()
        }
        throw IOException("归档内路径不存在：$archiveDisplay!/$innerDir")
      }
    }
    val sorted =
      entriesMap.entries.sortedWith(
        compareBy<Map.Entry<String, Pair<Boolean, Long>>>({ !it.value.first }, { it.key.lowercase() })
      )
    val page = sorted.drop(start).take(limit)
    val nextOffset = if (start + page.size < sorted.size) start + page.size else null
    val displayPath = if (innerDir.isEmpty()) "$archiveDisplay!/" else "$archiveDisplay!/$innerDir"
    return buildJsonObject {
      put("path", displayPath)
      put("archive", archiveDisplay)
      put("kind", "archive_directory")
      put("total", sorted.size)
      put("offset", start)
      if (nextOffset != null) put("next_offset", nextOffset)
      put("truncated", nextOffset != null)
      put(
        "items",
        buildJsonArray {
          page.forEach { (name, meta) ->
            val (isDir, size) = meta
            val rel = if (innerDir.isEmpty()) name else "$innerDir/$name"
            add(
              buildJsonObject {
                put("name", name)
                put("path", "$archiveDisplay!/$rel")
                put("type", if (isDir) "dir" else "file")
                if (!isDir) put("size", size)
              }
            )
          }
        },
      )
    }.toString()
  }

  suspend fun listDirectory(
    rawPath: String,
    maxResults: Int = 300,
    offset: Int = 0,
    displayArchive: String? = null,
  ): String {
    coroutineContext.ensureActive()
    parseArchiveSpec(rawPath)?.let { spec ->
      // Some tool callers pass a pattern in list_files.path. Keep literal directory
      // listings unchanged; paginate member patterns exactly like glob.
      if ('*' in spec.inner || '?' in spec.inner) {
        return globArchive(spec.file, spec.inner, rawPath, maxResults, offset, displayArchive)
      }
      return listArchiveDirectory(spec.file, spec.inner, maxResults, offset, displayArchive)
    }
    val limit = maxResults.coerceAtLeast(1)
    val start = offset.coerceAtLeast(0)
    val target = resolveReadable(rawPath)
    if (isArchiveFile(target)) {
      return listArchiveDirectory(target, "", limit, start, displayArchive)
    }
    if (target.isFile) {
      return buildJsonObject {
        put("path", target.path)
        put("kind", "file")
        put("size", target.length())
        put("items", buildJsonArray {
          add(buildJsonObject {
            put("name", target.name)
            put("path", target.path)
            put("type", "file")
            put("size", target.length())
          })
        })
        put("total", 1)
        put("truncated", false)
      }.toString()
    }
    val children = target.listFiles()
      ?: throw IOException("无法列出该目录（请确认已授予「所有文件访问权限」）：${target.path}")
    val sorted =
      children.sortedWith(
        compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })
      )
    val page = sorted.drop(start).take(limit)
    val nextOffset = if (start + page.size < sorted.size) start + page.size else null
    return buildJsonObject {
      put("path", target.path)
      put("kind", "directory")
      put("total", sorted.size)
      put("offset", start)
      if (nextOffset != null) put("next_offset", nextOffset)
      put("truncated", nextOffset != null)
      put(
        "items",
        buildJsonArray {
          page.forEach { child ->
            add(
              buildJsonObject {
                put("name", child.name)
                put("path", child.path)
                put("type", if (child.isDirectory) "dir" else "file")
                if (child.isFile) put("size", child.length())
              }
            )
          }
        },
      )
    }.toString()
  }

  suspend fun readPage(
    rawPath: String,
    startLine: Int,
    maxLines: Int,
    startColumn: Int,
    maxChars: Int,
    displayArchive: String? = null,
  ): FilePage {
    coroutineContext.ensureActive()
    parseArchiveSpec(rawPath)?.let { spec ->
      val archiveDisplay = displayArchive ?: spec.file.path
      if (spec.inner.isEmpty()) {
        throw IOException("目标是归档根目录，请先使用 list_files 查看成员：$archiveDisplay!/")
      }
      ZipFile(spec.file).use { zip ->
        val entry = zip.getEntry(spec.inner) ?: run {
          // A ZIP can omit explicit directory entries. Only inspect the central directory.
          val prefix = spec.inner + "/"
          val entries = zip.entries()
          while (entries.hasMoreElements()) {
            coroutineContext.ensureActive()
            val name = entries.nextElement().name
            if (name.startsWith(prefix) && '\\' !in name && name.split('/').none { it == ".." }) {
              throw IOException("目标是归档内目录而非文件，请使用 list_files 查看：$archiveDisplay!/${spec.inner}")
            }
          }
          throw IOException("归档内文件不存在：$archiveDisplay!/${spec.inner}")
        }
        if (entry.isDirectory) {
          throw IOException("目标是归档内目录而非文件，请先使用 list_files 查看：$archiveDisplay!/${spec.inner}")
        }
        val size = entry.size
        require(size in -1L..MAX_ARCHIVE_ENTRY_BYTES) { "归档内单文件超过 64 MiB 读取上限：${spec.inner}" }
        if (DocumentText.supported(spec.inner)) {
          val ext = spec.inner.substringAfterLast('.', "bin").lowercase()
          val tmp = Files.createTempFile("andcode-archdoc-", ".$ext").toFile()
          try {
            limitedZipStream(zip, entry, MAX_ARCHIVE_ENTRY_BYTES).use { stream ->
              tmp.outputStream().use { out -> stream.copyTo(out, 65536) }
            }
            return readContentPage(tmp, startLine, maxLines, startColumn, maxChars)
          } finally {
            tmp.delete()
          }
        }
        limitedZipStream(zip, entry, MAX_ARCHIVE_ENTRY_BYTES).use { stream ->
          return readStreamPage(stream, size.coerceAtLeast(0L), startLine, maxLines, startColumn, maxChars)
        }
      }
    }
    val target = resolveReadable(rawPath)
    if (!target.isFile) {
      throw IOException("目标是目录而非文件，请先使用 list_files 查看：${target.path}")
    }
    if (isArchiveFile(target)) {
      val archiveDisplay = displayArchive ?: target.path
      throw IOException("这是压缩归档文件，请先用 list_files 浏览成员，或使用 $archiveDisplay!/成员路径 读取内部文件")
    }
    return readContentPage(target, startLine, maxLines, startColumn, maxChars)
  }

  internal suspend fun inspectBinaryPage(
    rawPath: String,
    startLine: Int,
    maxLines: Int,
    startColumn: Int,
    maxChars: Int,
    displayArchive: String? = null,
  ): FilePage {
    coroutineContext.ensureActive()
    parseArchiveSpec(rawPath)?.let { spec ->
      val archiveDisplay = displayArchive ?: spec.file.path
      require(spec.inner.isNotEmpty()) { "目标是归档根目录，请先使用 list_files 查看成员：$archiveDisplay!/" }
      ZipFile(spec.file).use { zip ->
        val entry = zip.getEntry(spec.inner) ?: throw IOException("归档内文件不存在：$archiveDisplay!/${spec.inner}")
        require(!entry.isDirectory) { "目标是归档内目录而非文件：$archiveDisplay!/${spec.inner}" }
        val size = entry.size
        require(size in -1L..MAX_ARCHIVE_ENTRY_BYTES) { "归档内单文件超过 64 MiB 读取上限：${spec.inner}" }
        limitedZipStream(zip, entry, MAX_ARCHIVE_ENTRY_BYTES).use { stream ->
          return BinaryInspector.inspectStream(stream, size.coerceAtLeast(0L), "$archiveDisplay!/${spec.inner}", startLine, maxLines, startColumn, maxChars)
        }
      }
    }
    val target = resolveReadable(rawPath)
    require(target.isFile) { "目标是目录而非文件：${target.path}" }
    return BinaryInspector.inspectFile(target, target.path, startLine, maxLines, startColumn, maxChars)
  }

  private suspend fun grepArchive(
    archiveFile: File,
    innerPrefix: String,
    pattern: String,
    caseSensitive: Boolean,
    limit: Int,
    maxChars: Int,
    displayArchive: String? = null,
  ): String {
    val archiveDisplay = displayArchive ?: archiveFile.path
    val wildcardAt = innerPrefix.indexOfFirst { it == '*' || it == '?' }
    val hasGlob = wildcardAt >= 0
    val literalDir =
      if (!hasGlob) innerPrefix
      else {
        val slash = innerPrefix.lastIndexOf('/', wildcardAt)
        if (slash <= 0) "" else innerPrefix.substring(0, slash)
      }
    val prefix = if (literalDir.isEmpty()) "" else "$literalDir/"
    val out = StringBuilder()
    var matches = 0
    var scannedFiles = 0
    var skippedFiles = 0
    var scopeExists = literalDir.isEmpty()
    var limited = false
    var byteBudget = 128L * 1024 * 1024
    val maxEntries = 2000
    ZipFile(archiveFile).use { zip ->
      val exact = if (!hasGlob && innerPrefix.isNotEmpty()) zip.getEntry(innerPrefix)?.takeIf { !it.isDirectory } else null
      if (exact != null) {
        require(exact.size in -1L..MAX_ARCHIVE_ENTRY_BYTES) { "归档内单文件超过 64 MiB 读取上限：${exact.name}" }
          val label = "$archiveDisplay!/${exact.name}"
          val (chunk, count) =
            if (DocumentText.supported(exact.name)) {
              val ext = exact.name.substringAfterLast('.', "bin").lowercase()
              val tmp = Files.createTempFile("andcode-archdoc-", ".$ext").toFile()
              try {
                limitedZipStream(zip, exact, MAX_ARCHIVE_ENTRY_BYTES).use { stream ->
                  tmp.outputStream().use { out -> stream.copyTo(out, 65536) }
                }
                grepFile(tmp, label, pattern, caseSensitive, limit, maxChars)
              } finally {
                tmp.delete()
              }
            } else {
              limitedZipStream(zip, exact, MAX_ARCHIVE_ENTRY_BYTES).use { stream ->
                grepStream(stream, label, pattern, caseSensitive, limit, maxChars) {}
              }
            }
          return if (count > 0) chunk.trimEnd('\n') else "未找到匹配：$pattern"
      }
      val all = zip.entries()
      while (all.hasMoreElements() && matches < limit && out.length < maxChars && scannedFiles < maxEntries) {
        coroutineContext.ensureActive()
        val entry = all.nextElement()
        val name = entry.name
        if (name == prefix || name.startsWith(prefix)) scopeExists = true
        if (entry.isDirectory || name.startsWith("/") || '\\' in name || name.split('/').any { it == ".." }) continue
        if (prefix.isNotEmpty() && !name.startsWith(prefix)) continue
        if (hasGlob) {
          val hit = innerPrefix == "**" || globMatches(innerPrefix, name)
          if (!hit) continue
        }
        if (entry.size > MAX_ARCHIVE_ENTRY_BYTES) { skippedFiles++; continue }
        if (byteBudget <= 0L || (entry.size > 0 && entry.size > byteBudget)) { limited = true; break }
        scannedFiles++
        val remainingMatches = (limit - matches).coerceAtLeast(1)
        val remainingChars = maxChars - out.length
        val label = "$archiveDisplay!/$name"
        val entryCap = minOf(MAX_ARCHIVE_ENTRY_BYTES, byteBudget)
        var actualRead = 0L
        val (chunk, count) = try {
          if (DocumentText.supported(name)) {
            val ext = name.substringAfterLast('.', "bin").lowercase()
            val tmp = Files.createTempFile("andcode-archdoc-", ".$ext").toFile()
            try {
              limitedZipStream(zip, entry, entryCap) { actualRead += it }.use { stream ->
                tmp.outputStream().use { out -> stream.copyTo(out, 65536) }
              }
              grepFile(tmp, label, pattern, caseSensitive, remainingMatches, remainingChars)
            } finally {
              tmp.delete()
            }
          } else {
            limitedZipStream(zip, entry, entryCap) { actualRead += it }.use { stream ->
              grepStream(stream, label, pattern, caseSensitive, remainingMatches, remainingChars) {}
            }
          }
        } catch(e:CancellationException) { throw e }
          catch(_:java.nio.charset.CharacterCodingException) { skippedFiles++; continue }
          catch(e:IllegalArgumentException) {
            if (e.message.orEmpty().contains("读取上限")) {
              if (actualRead >= byteBudget) { limited = true; break }
              skippedFiles++; continue
            }
            // Skip binary members, but do not hide unrelated argument or IO failures.
            if(!e.message.orEmpty().contains("NUL"))throw e
            skippedFiles++; continue
          } finally {
            byteBudget = (byteBudget - actualRead.coerceAtLeast(entry.size.coerceAtLeast(0L))).coerceAtLeast(0L)
          }
        if (count > 0) {
          if (out.isNotEmpty()) out.append('\n')
          out.append(chunk.trimEnd('\n'))
          matches += count
        }
      }
    }
    if (scannedFiles >= maxEntries) limited = true
    if (!scopeExists) throw IOException("归档内路径不存在：$archiveDisplay!/$innerPrefix")
    val diagnostic = "已在归档内扫描 $scannedFiles 个文件" + if(skippedFiles>0) "，跳过 $skippedFiles 个二进制或超限成员" else ""
    if (limited) return (out.toString()+"\n[仅扫描部分归档：$diagnostic，请指定子目录继续搜索]").wholePrefix(maxChars)
    return if (out.isEmpty()) "未找到匹配：$pattern（$diagnostic）" else out.toString().wholePrefix(maxChars)
  }

  suspend fun grepPath(
    rawPath: String,
    pattern: String,
    caseSensitive: Boolean,
    maxMatches: Int,
    maxChars: Int = 36000,
    displayArchive: String? = null,
  ): String {
    coroutineContext.ensureActive()
    require(pattern.isNotEmpty()) { "搜索内容不能为空" }
    val limit = maxMatches.coerceAtLeast(1)
    parseArchiveSpec(rawPath)?.let { spec ->
      return grepArchive(spec.file, spec.inner, pattern, caseSensitive, limit, maxChars, displayArchive)
    }
    val clean = rawPath.trim()
    val first = clean.indexOfFirst { it == '*' || it == '?' }
    val slash = if (first < 0) -1 else clean.lastIndexOf('/', first)
    val filter = if (slash < 0) "" else clean.substring(slash + 1)
    val target = resolveReadable(if (slash < 0) clean else clean.take(slash).ifEmpty { "/" })
    require(filter.isEmpty() || target.isDirectory) { "搜索模式的前缀必须是目录；归档成员请使用 file.zip!/路径" }
    if (isArchiveFile(target)) {
      return grepArchive(target, "", pattern, caseSensitive, limit, maxChars, displayArchive)
    }
    if (target.isFile) {
      val (text, _) = grepFile(target, target.path, pattern, caseSensitive, limit, maxChars)
      return text.ifBlank { "未找到匹配：$pattern" }
    }
    val out = StringBuilder()
    var matches = 0
    var scannedFiles = 0
    val queue = ArrayDeque<File>()
    val visited = hashSetOf(target.path)
    queue.add(target)
    val maxFilesToScan = 1500
    while (queue.isNotEmpty() && matches < limit && out.length < maxChars && scannedFiles < maxFilesToScan) {
      coroutineContext.ensureActive()
      val dir = queue.removeFirst()
      val entries = dir.listFiles() ?: continue
      for (entry in entries.sortedBy { it.name.lowercase() }) {
        if (matches >= limit || out.length >= maxChars || scannedFiles >= maxFilesToScan) break
        if (runCatching { Files.isSymbolicLink(entry.toPath()) }.getOrDefault(true)) continue
        val canonical = runCatching { entry.canonicalFile }.getOrNull() ?: continue
        if (isProtectedAppPrivate(canonical.path)) continue
        if (entry.isDirectory) {
          if (filter.isNotEmpty() && '/' !in filter && "**" !in filter) continue
          if (entry.name !in setOf(".git", "node_modules", "build", ".gradle") && visited.add(canonical.path)) {
            queue.add(entry)
          }
        } else if (entry.isFile && entry.canRead() && entry.length() <= 16L * 1024 * 1024) {
          scannedFiles++
          if (filter.isNotEmpty() && !globMatches(filter, entry.relativeTo(target).invariantSeparatorsPath)) continue
          val remainingMatches = (limit - matches).coerceAtLeast(1)
          val remainingChars = (maxChars - out.length).coerceAtLeast(200)
          val (chunk, count) = try {
            grepFile(entry, entry.path, pattern, caseSensitive, remainingMatches, remainingChars)
          } catch (e: CancellationException) { throw e }
            catch (_: IOException) { continue }
            catch (_: IllegalArgumentException) { continue }
          if (count > 0) {
            if (out.isNotEmpty()) out.append('\n')
            out.append(chunk)
            matches += count
          }
        }
      }
    }
    return if (out.isEmpty()) "未找到匹配：$pattern（已扫描 $scannedFiles 个文件）" else out.toString()
  }

  private suspend fun globArchive(
    archiveFile: File,
    innerPattern: String,
    rawPattern: String,
    maxResults: Int,
    offset: Int,
    displayArchive: String? = null,
  ): String {
    coroutineContext.ensureActive()
    val limit = maxResults.coerceAtLeast(1)
    val start = offset.coerceAtLeast(0)
    val archiveDisplay = displayArchive ?: archiveFile.path
    val wildcardAt = innerPattern.indexOfFirst { it == '*' || it == '?' }
    val hasGlob = wildcardAt >= 0
    val dirPrefix =
      if (innerPattern.isEmpty() || innerPattern == "**") ""
      else if (!hasGlob) "$innerPattern/"
      else {
        val slash = innerPattern.lastIndexOf('/', wildcardAt)
        if (slash <= 0) "" else innerPattern.substring(0, slash) + "/"
      }
    val matches = mutableListOf<String>()
    ZipFile(archiveFile).use { zip ->
      val all = zip.entries()
      while (all.hasMoreElements()) {
        coroutineContext.ensureActive()
        val entry = all.nextElement()
        val name = entry.name
        if (entry.isDirectory || name.startsWith("/") || '\\' in name || name.split('/').any { it == ".." }) continue
        val hit =
          when {
            innerPattern.isEmpty() || innerPattern == "**" -> true
            !hasGlob -> name == innerPattern || name.startsWith(dirPrefix)
            else ->
              (dirPrefix.isEmpty() || name.startsWith(dirPrefix)) &&
                globMatches(innerPattern, name)
          }
        if (hit) matches += "$archiveDisplay!/$name"
      }
    }
    matches.sortBy { it.lowercase() }
    val page = matches.drop(start).take(limit)
    val nextOffset = if (start + page.size < matches.size) start + page.size else null
    val displayDir = if (dirPrefix.isEmpty()) "$archiveDisplay!/" else "$archiveDisplay!/${dirPrefix.trimEnd('/')}"
    val displayPattern =
      if (displayArchive != null) {
        if (innerPattern.isEmpty()) "$archiveDisplay!/" else "$archiveDisplay!/$innerPattern"
      } else rawPattern
    return buildJsonObject {
      put("status", if (matches.isEmpty()) "NO_MATCH" else "READY")
      put("directory", displayDir)
      put("pattern", displayPattern)
      put("paths", JsonArray(page.map(::JsonPrimitive)))
      put("returned_count", page.size)
      put("offset", start)
      put("has_more", nextOffset != null)
      if (nextOffset != null) put("next_offset", nextOffset)
    }.toString()
  }

  suspend fun globPath(
    rawPattern: String,
    maxResults: Int = 300,
    offset: Int = 0,
    displayArchive: String? = null,
  ): String {
    coroutineContext.ensureActive()
    val clean = rawPattern.trim()
    require(clean.startsWith("/") && '\u0000' !in clean) { "路径模式无效" }
    parseArchiveSpec(clean)?.let { spec ->
      return globArchive(spec.file, spec.inner, clean, maxResults, offset, displayArchive)
    }
    val limit = maxResults.coerceAtLeast(1)
    val start = offset.coerceAtLeast(0)
    val wildcardAt = clean.indexOfFirst { it == '*' || it == '?' }
    val basePath =
      if (wildcardAt < 0) clean
      else {
        val slash = clean.lastIndexOf('/', wildcardAt)
        if (slash <= 0) "/" else clean.substring(0, slash)
      }
    val relPattern =
      if (wildcardAt < 0) ""
      else {
        val slash = clean.lastIndexOf('/', wildcardAt)
        clean.substring(slash + 1).trimStart('/')
      }
    val baseDir = resolveReadable(basePath)
    if (baseDir.isFile) {
      val matched = relPattern.isEmpty() || globMatches(relPattern, baseDir.name)
      val paths = if (matched && start == 0) listOf(baseDir.path) else emptyList()
      return buildJsonObject {
        put("status", if (paths.isEmpty()) "NO_MATCH" else "READY")
        put("directory", baseDir.path)
        put("pattern", clean)
        put("paths", JsonArray(paths.map(::JsonPrimitive)))
        put("returned_count", paths.size)
        put("offset", start)
        put("has_more", false)
      }.toString()
    }
    val matches = mutableListOf<String>()
    val queue = ArrayDeque<Pair<File, String>>()
    val visited = hashSetOf(baseDir.path)
    queue.add(baseDir to "")
    var scanned = 0
    val maxScanned = 3000
    while (queue.isNotEmpty() && scanned < maxScanned) {
      coroutineContext.ensureActive()
      val (dir, prefix) = queue.removeFirst()
      val entries = dir.listFiles() ?: continue
      for (entry in entries.sortedBy { it.name.lowercase() }) {
        if (scanned >= maxScanned) break
        if (runCatching { Files.isSymbolicLink(entry.toPath()) }.getOrDefault(true)) continue
        val canonical = runCatching { entry.canonicalFile }.getOrNull() ?: continue
        if (isProtectedAppPrivate(canonical.path)) continue
        val rel = if (prefix.isEmpty()) entry.name else "$prefix/${entry.name}"
        if (entry.isDirectory) {
          if (relPattern.isNotEmpty() && '/' !in relPattern && "**" !in relPattern) continue
          if (entry.name !in setOf(".git", "node_modules", "build", ".gradle") && visited.add(canonical.path)) {
            queue.add(entry to rel)
          }
        } else if (entry.isFile && entry.canRead()) {
          scanned++
          val hit = relPattern.isEmpty() || globMatches(relPattern, rel)
          if (hit) matches += entry.path
        }
      }
    }
    val page = matches.drop(start).take(limit)
    val nextOffset = if (start + page.size < matches.size) start + page.size else null
    return buildJsonObject {
      put("status", if (matches.isEmpty()) "NO_MATCH" else "READY")
      put("directory", baseDir.path)
      put("pattern", clean)
      put("paths", JsonArray(page.map(::JsonPrimitive)))
      put("returned_count", page.size)
      put("offset", start)
      put("has_more", nextOffset != null)
      if (nextOffset != null) put("next_offset", nextOffset)
    }.toString()
  }
}
