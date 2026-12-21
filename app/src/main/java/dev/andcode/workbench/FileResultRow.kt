package dev.andcode.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.andcode.core.FileHit

@Composable
internal fun highlighted(text: String, query: String): AnnotatedString {
  val ink = MaterialTheme.colorScheme.primary
  return remember(text, query, ink) {
    buildAnnotatedString {
      append(text)
      val q = query.trim()
      if (q.isNotEmpty()) {
        var at = 0
        while (at < text.length) {
          val pos = text.indexOf(q, at, true)
          if (pos < 0) break
          addStyle(SpanStyle(color = ink, fontWeight = FontWeight.Bold), pos, pos + q.length)
          at = pos + q.length
        }
      }
    }
  }
}

@Composable
internal fun FileResultRow(
  hit: FileHit,
  query: String,
  modifier: Modifier = Modifier,
  location: String = hit.parent.ifEmpty { "根目录" },
  trailing: @Composable () -> Unit = {},
) {
  val c = MaterialTheme.colorScheme
  Row(
    modifier
      .fillMaxWidth()
      .heightIn(min = if (location.isBlank()) 50.dp else 58.dp)
      .padding(horizontal = 10.dp, vertical = 3.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    FileBadge(hit.name, hit.directory)
    Column(Modifier.weight(1f)) {
      Text(
        highlighted(hit.name, query),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (location.isNotBlank())
        Text(
          highlighted(location, query),
          style = MaterialTheme.typography.labelSmall,
          color = c.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
    }
    if (hit.reason.isNotEmpty())
      Text(hit.reason, style = MaterialTheme.typography.labelSmall, color = c.primary, maxLines = 1)
    trailing()
  }
}

@Composable
internal fun FileBadge(path: String, directory: Boolean) {
  val name = path.substringAfterLast('/')
  val c = MaterialTheme.colorScheme
  val kind =
    remember(name, directory) {
      if (directory) "folder"
      else if (dev.andcode.core.ImageReference.video(name)) "video"
      else if (dev.andcode.core.ImageReference.matches(name)) "image"
      else
        when (name.substringAfterLast('.', "").lowercase()) {
          "pdf" -> "pdf"
          "csv",
          "tsv",
          "xls",
          "xlsx",
          "ods" -> "sheet"
          "ppt",
          "pptx",
          "odp" -> "slides"
          "kt",
          "kts",
          "java",
          "c",
          "cpp",
          "h",
          "rs",
          "py",
          "ts",
          "js",
          "go",
          "json",
          "xml",
          "sh",
          "html",
          "css",
          "toml",
          "yaml",
          "sql" -> "code"
          "svg" -> "image"
          "zip",
          "tar",
          "rar",
          "gz",
          "7z" -> "archive"
          else -> "file"
        }
    }
  val ink =
    when (kind) {
      "folder",
      "file" -> c.secondary
      "sheet" -> if (c.surface.luminance() > .5f) Color(0xff337858) else Color(0xff90d5b3)
      "pdf" -> if (c.surface.luminance() > .5f) Color(0xffad494c) else Color(0xffffb3ae)
      "image",
      "video",
      "code" -> c.tertiary
      else -> c.primary
    }
  Box(
    Modifier.size(36.dp).background(ink.copy(alpha = .09f), InkLayout.row),
    contentAlignment = Alignment.Center,
  ) {
    Glyph(kind, Modifier.size(22.dp))
  }
}
