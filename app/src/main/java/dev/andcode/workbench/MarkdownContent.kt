package dev.andcode.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

internal val LocalReplyLinkHandler = staticCompositionLocalOf<((ReplyLink) -> Unit)?> { null }

internal sealed interface MarkdownBlock {
  data class Paragraph(val text: String) : MarkdownBlock

  data class Heading(val level: Int, val text: String) : MarkdownBlock

  data class Code(val language: String, val source: String) : MarkdownBlock

  data class ListItem(val marker: String, val text: String) : MarkdownBlock

  data class Quote(val text: String) : MarkdownBlock

  data class Table(
    val headers: List<String>,
    val rows: List<List<String>>,
    val alignments: List<TableAlignment>,
  ) : MarkdownBlock
}

private val headingPattern = Regex("^(#{1,6})\\s+(.+)$")
private val bulletPattern = Regex("^\\s*([-*+]\\s+|\\d+[.)]\\s+)(.*)$")

internal fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
  val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
  val result = mutableListOf<MarkdownBlock>()
  val paragraph = mutableListOf<String>()
  val code = mutableListOf<String>()
  var inCode = false
  var language = ""
  fun flushParagraph() {
    if (paragraph.isNotEmpty()) {
      result += MarkdownBlock.Paragraph(paragraph.joinToString("\n"))
      paragraph.clear()
    }
  }
  var lineIndex = 0
  while (lineIndex < lines.size) {
    val line = lines[lineIndex++]
    if (inCode) {
      if (line.trimStart().startsWith("```")) {
        result += MarkdownBlock.Code(language, code.joinToString("\n"))
        code.clear()
        inCode = false
        language = ""
      } else code += line
      continue
    }
    if (line.trimStart().startsWith("```")) {
      flushParagraph()
      inCode = true
      language = line.trim().removePrefix("```").trim()
      continue
    }
    if (line.isBlank()) {
      flushParagraph()
      continue
    }
    val table = readMarkdownTable(lines, lineIndex - 1)
    if (table != null) {
      flushParagraph()
      result += table.first
      lineIndex = table.second
      continue
    }
    val heading = headingPattern.matchEntire(line)
    if (heading != null) {
      flushParagraph()
      result += MarkdownBlock.Heading(heading.groupValues[1].length, heading.groupValues[2])
      continue
    }
    val bullet = bulletPattern.matchEntire(line)
    if (bullet != null) {
      flushParagraph()
      result += MarkdownBlock.ListItem(bullet.groupValues[1].trim(), bullet.groupValues[2])
      continue
    }
    if (line.trimStart().startsWith(">")) {
      flushParagraph()
      result += MarkdownBlock.Quote(line.trimStart().removePrefix(">").removePrefix(" "))
      continue
    }
    paragraph += line
  }
  flushParagraph()
  if (inCode) result += MarkdownBlock.Code(language, code.joinToString("\n"))
  return result
}

internal fun inlineMarkdown(
  text: String,
  codeBackground: Color,
  codeColor: Color,
  emphasisColor: Color = Color.Unspecified,
  linkColor: Color = emphasisColor,
  onLinkClick: ((ReplyLink) -> Unit)? = null,
): AnnotatedString {
  val output = AnnotatedString.Builder()
  for (span in replySpans(text)) {
    val start = output.length
    output.append(span.text)
    val finish = output.length
    if (finish <= start) continue
    val isWebLink = span.link?.web == true
    val baseStyle =
      SpanStyle(
        fontWeight = if (span.bold) FontWeight.Bold else null,
        fontStyle = if (span.italic) FontStyle.Italic else null,
        fontSize = if (span.code) 0.86.em else TextUnit.Unspecified,
        textDecoration =
          when {
            span.strike -> TextDecoration.LineThrough
            isWebLink -> TextDecoration.Underline
            else -> null
          },
        fontFamily = if (span.code) AndCodeMonoFont else null,
        background = if (span.code) codeBackground else Color.Unspecified,
        color =
          when {
            isWebLink -> linkColor
            span.code -> codeColor
            span.bold -> emphasisColor
            else -> Color.Unspecified
          },
      )
    val link = span.link
    if (link != null) {
      output.addLink(
        LinkAnnotation.Clickable(
          tag = link.value,
          styles = TextLinkStyles(style = baseStyle),
          linkInteractionListener = { onLinkClick?.invoke(link) },
        ),
        start,
        finish,
      )
    } else if (span.bold || span.italic || span.strike || span.code) {
      output.addStyle(baseStyle, start, finish)
    }
  }
  return output.toAnnotatedString()
}

@Composable
fun MarkdownContent(markdown: String, modifier: Modifier = Modifier) {
  val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
  MarkdownBlocksContent(blocks, modifier)
}

internal val ColorScheme.emphasisInk: Color
  get() = androidx.compose.ui.graphics.lerp(primary, onSurface, .30f)

internal fun replyParagraphStyle(body: TextStyle, containsInlineCode: Boolean): TextStyle =
  if (!containsInlineCode) body else body.copy(
    textAlign = androidx.compose.ui.text.style.TextAlign.Start,
    lineBreak = androidx.compose.ui.text.style.LineBreak.Simple,
    hyphens = androidx.compose.ui.text.style.Hyphens.None,
  )

@Composable
private fun richText(text: String): AnnotatedString {
  val scheme = MaterialTheme.colorScheme
  val onLink = LocalReplyLinkHandler.current
  val codeBg = scheme.surfaceVariant.copy(alpha = 0.42f)
  return remember(text, codeBg, scheme.onSurface, scheme.primary, onLink) {
    inlineMarkdown(text, codeBg, scheme.onSurface, Color.Unspecified, scheme.primary, onLink)
  }
}

@Composable
private fun headingStyle(level: Int): androidx.compose.ui.text.TextStyle {
  val t = MaterialTheme.typography
  return when (level) {
    1 -> t.headlineSmall
    2 -> t.titleLarge
    3 -> androidx.compose.ui.text.lerp(t.titleMedium, t.titleLarge, .5f)
    else -> t.titleMedium
  }
}

@Composable
internal fun MarkdownBlocksContent(
  blocks: List<MarkdownBlock>,
  modifier: Modifier = Modifier,
  replyBody: TextStyle? = null,
) {
  val c = MaterialTheme.colorScheme
  val body = replyBody ?: MaterialTheme.typography.bodyLarge
  Column(modifier) {
    blocks.forEachIndexed { index, block ->
      val previous = blocks.getOrNull(index - 1)
      val gap =
        when {
          previous == null -> 0.dp
          block is MarkdownBlock.Heading -> 16.dp
          previous is MarkdownBlock.ListItem && block is MarkdownBlock.ListItem -> 4.dp
          previous is MarkdownBlock.Heading -> 6.dp
          else -> 10.dp
        }
      if (index > 0) Spacer(Modifier.height(gap))
      when (block) {
        is MarkdownBlock.Paragraph -> {
          val hasInlineCode = replySpans(block.text).any { it.code }
          val paragraphStyle = if (replyBody == null) body else replyParagraphStyle(body, hasInlineCode)
          Text(
            richText(block.text), style = paragraphStyle, color = c.onSurface,
            modifier = if (replyBody == null) Modifier else Modifier.fillMaxWidth(),
          )
        }
        is MarkdownBlock.Heading ->
          Text(
            richText(block.text),
            style = headingStyle(block.level),
            color = c.onSurface,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
          )
        is MarkdownBlock.ListItem ->
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
              if (block.marker.firstOrNull()?.isDigit() == true) block.marker.take(24) else "•",
              style = MaterialTheme.typography.bodyLarge,
              color = c.primary,
              fontWeight = FontWeight.SemiBold,
            )
            Text(
              richText(block.text),
              style = if (replyBody == null) body else replyParagraphStyle(body, replySpans(block.text).any { it.code }),
              color = c.onSurface,
              modifier = Modifier.weight(1f),
            )
          }
        is MarkdownBlock.Quote ->
          Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Spacer(
              Modifier.width(3.dp)
                .fillMaxHeight()
                .background(c.primary.copy(alpha = .65f), RoundedCornerShape(2.dp))
            )
            Text(
              richText(block.text),
              style = if (replyBody == null) body else replyParagraphStyle(body, replySpans(block.text).any { it.code }),
              color = c.onSurfaceVariant,
              modifier = Modifier.weight(1f),
            )
          }
        is MarkdownBlock.Table -> MarkdownTableContent(block)
        is MarkdownBlock.Code ->
          Surface(
            color = c.surfaceContainer,
            shape = InkLayout.row,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(Modifier.padding(12.dp)) {
              if (block.language.isNotBlank())
                Text(
                  block.language.take(60),
                  maxLines = 1,
                  style = MaterialTheme.typography.labelSmall,
                  color = c.primary,
                  modifier = Modifier.padding(bottom = 6.dp),
                )
              Text(
                block.source,
                style =
                  MaterialTheme.typography.bodySmall.copy(
                    fontFamily = AndCodeMonoFont,
                    color = c.onSurface,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Start,
                    lineBreak = androidx.compose.ui.text.style.LineBreak.Simple,
                    hyphens = androidx.compose.ui.text.style.Hyphens.None,
                  ),
                softWrap = true,
              )
            }
          }
      }
    }
  }
}
