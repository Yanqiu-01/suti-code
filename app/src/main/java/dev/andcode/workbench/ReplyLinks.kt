package dev.andcode.workbench

import dev.andcode.core.ImageReference
import dev.andcode.core.Workspace
import java.net.URLDecoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A file destination is always relative to the current project, never an Android file URI. */
internal data class ReplyLink(val value: String, val web: Boolean, val image: Boolean = false) {
  val html get() = !web && value.substringAfterLast('.', "").lowercase() in setOf("htm", "html")

  fun media(): ChatMedia? {
    if (web && !value.startsWith("https://", true)) return null
    val path = value.substringBefore('?').substringBefore('#')
    if (!ImageReference.media(path) && !(image && web)) return null
    return ChatMedia(value, artifactPath = if (web) null else value)
  }
}

private val knownFileExtensions = setOf(
  "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "mjs", "cjs",
  "json", "xml", "yaml", "yml", "toml", "properties", "gradle", "md", "txt",
  "sh", "bash", "zsh", "bat", "ps1", "c", "h", "cpp", "hpp", "cc", "rs", "go",
  "rb", "php", "sql", "html", "htm", "css", "scss", "less", "svg",
  "png", "jpg", "jpeg", "webp", "gif", "bmp", "ico",
  "pdf", "apk", "aab", "zip", "tar", "gz", "tgz", "7z", "rar", "jar", "so",
  "ttf", "otf", "woff", "woff2", "csv", "tsv", "parquet",
  "ini", "cfg", "conf", "log", "lock", "pro", "proto", "dart", "swift", "cs",
  "vue", "svelte", "mp4", "mp3", "wav", "webm", "mov", "docx", "xlsx", "pptx",
)
private val fileName = Regex("""[^/]+\.[a-z][a-z0-9]{0,9}""")
private fun isLikelyFileName(segment: String): Boolean {
  if (!fileName.matches(segment)) return false
  val ext = segment.substringAfterLast('.', "")
  return ext in knownFileExtensions
}
private val workspaceAliases = listOf("sandbox:/mnt/data/", "sandbox:/workspace/", "sandbox:/", "/workspace/", "/mnt/data/", "./")
private val webStart = Regex("https?://", RegexOption.IGNORE_CASE)
private fun forbidden(c: Char) = c.isISOControl() || c == '\\' || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069'

internal fun replyLink(raw: String, explicit: Boolean = false, image: Boolean = false): ReplyLink? {
  val address = raw.trim().removeSurrounding("<", ">")
  if (address.isEmpty() || address.any(::forbidden)) return null
  if (webStart.matchesAt(address, 0)) {
    val url = address.toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return ReplyLink(url.toString(), web = true, image = image)
  }
  val encoded = address.substringBefore('#').substringBefore('?')
  val decoded = try {
    URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8")
  } catch (_: IllegalArgumentException) { return null }
  val path = workspaceAliases.firstOrNull { decoded.startsWith(it) }?.let { decoded.removePrefix(it) } ?: decoded
  if (path.isBlank() || ':' in path || path.any(::forbidden) || '\uFFFD' in path) return null
  if (!explicit && !ImageReference.media(path) && !isLikelyFileName(path.substringAfterLast('/')) && '/' !in path) return null
  if (path.split('/').any { it.isBlank() || it == ".." || it == "." || Workspace.sensitive(it) }) return null
  return ReplyLink(path, web = false, image = image)
}

internal data class ReplySpan(
  val text: String,
  val link: ReplyLink? = null,
  val bold: Boolean = false,
  val code: Boolean = false,
  val italic: Boolean = false,
  val strike: Boolean = false,
)

private data class Token(val end: Int, val label: String, val link: ReplyLink?)
private val titleSuffix = Regex("""\s+["'][^"'\n]*["']$""")
private val mediaTag = Regex("""<(img|video|source)\s+[^<>\n]*?\bsrc\s*=\s*["']([^"'<>\n]+)["'][^<>\n]*>""", RegexOption.IGNORE_CASE)

// Consume the whole destination, including balanced parentheses in URLs and Chinese filenames.
private fun markdownLinkAt(s: String, at: Int): Token? {
  val image = s[at] == '!'
  val start = at + if (image) 2 else 1
  var i = start
  while (i < s.length && s[i] !in "[]\n") i++
  if (!s.startsWith("](", i)) return null
  val label = s.substring(start, i)
  val dest = i + 2
  i = dest
  var depth = 1
  while (i < s.length && s[i] != '\n') {
    if (s[i] == '(') depth++
    if (s[i] == ')' && --depth == 0) {
      val address = s.substring(dest, i).trim().replace(titleSuffix, "")
      val link = replyLink(address, explicit = true, image = image)
      return Token(i + 1, if (link == null) s.substring(at, i + 1) else label.ifBlank { link.value }, link)
    }
    i++
  }
  return null
}

private const val boundaries = "\n\r\t ,;:!?<>\"'`*~[](){}|，。；：！？、（）【】《》“”‘’"
private val bareUrl = Regex("""https?://[^\s<>"'`*|，。；：！？、（）【】《》“”‘’]+""", RegexOption.IGNORE_CASE)
private fun tokenAt(s: String, at: Int): Token? {
  val c = s[at]
  if (c == '[' || s.startsWith("![", at)) return markdownLinkAt(s, at)
  if (c == '<') {
    mediaTag.matchAt(s, at)?.let { match ->
      val link = replyLink(match.groupValues[2], image = match.groupValues[1].equals("img", true)) ?: return null
      if (link.media() != null) return Token(match.range.last + 1, link.value.substringBefore('?').substringAfterLast('/'), link)
    }
    if (webStart.matchesAt(s, at + 1)) {
      val end = s.indexOf('>', at + 1)
      if (end > at) {
        val url = s.substring(at + 1, end)
        replyLink(url)?.let { return Token(end + 1, url, it) }
      }
    }
    return null
  }
  if (c == 'h' || c == 'H') bareUrl.matchAt(s, at)?.let { match ->
    var url = match.value.trimEnd('.', ',', ';', ':', '!', '?')
    for ((open, close) in listOf('(' to ')', '[' to ']')) {
      val extra = url.count { it == close } - url.count { it == open }
      if (extra > 0) url = url.dropLast(minOf(extra, url.length - url.trimEnd(close).length))
    }
    return Token(at + url.length, url, replyLink(url))
  }
  if (c in boundaries || (at > 0 && s[at - 1] !in boundaries)) return null
  var end = if (s.startsWith("sandbox:/", at)) at + 9 else at
  while (end < s.length && s[end] !in boundaries) end++
  val raw = s.substring(at, end).trimEnd('.')
  if ('.' !in raw || s.getOrNull(end) == '(' && raw.endsWith(".com")) return null
  val link = replyLink(raw) ?: return null
  return Token(at + raw.length, raw, link)
}

private val markers = listOf("**", "__", "~~", "`", "*", "_")

/** Shared by text rendering and media discovery so an inline code example can't trigger a fetch. */
internal fun replySpans(text: String): List<ReplySpan> {
  val result = mutableListOf<ReplySpan>()
  fun parse(s: String, style: ReplySpan, depth: Int) {
    var i = 0
    var plain = 0
    fun flush() { if (plain < i) result += style.copy(text = s.substring(plain, i)) }
    while (i < s.length) {
      val token = if (style.link == null) tokenAt(s, i) else null
      if (token != null) {
        flush()
        val label = token.label
        val linked = style.copy(text = label, link = token.link)
        if (token.link != null && depth < 4 && (label.startsWith("**") || label.startsWith('`')))
          parse(label, linked, depth + 1)
        else result += linked
        i = token.end
        plain = i
        continue
      }
      val marker = if (depth < 4 && s[i] in "*_~`") markers.firstOrNull { s.startsWith(it, i) } else null
      if (marker == null || marker.startsWith('_') && i > 0 && s[i - 1].isLetterOrDigit()) { i++; continue }
      val end = s.indexOf(marker, i + marker.length)
      if (end <= i + marker.length) { i += marker.length; continue }
      flush()
      val body = s.substring(i + marker.length, end)
      when (marker) {
        "`" -> {
          val whole = if (body.none(Char::isWhitespace) || body.contains(' ') && body.none { it in "=()[];\n" }) replyLink(body) else null
          result += style.copy(text = body, code = true, link = style.link ?: whole)
        }
        "**", "__" -> parse(body, style.copy(bold = true), depth + 1)
        "~~" -> parse(body, style.copy(strike = true), depth + 1)
        else -> parse(body, style.copy(italic = true), depth + 1)
      }
      i = end + marker.length
      plain = i
    }
    flush()
  }
  parse(text, ReplySpan(""), 0)
  return result
}
