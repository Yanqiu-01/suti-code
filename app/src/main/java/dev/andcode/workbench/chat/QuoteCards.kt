package dev.andcode.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Browser-tab style horizontal card deck for one or more quoted snippets above the composer. */
@Composable
internal fun ComposerQuoteDeck(
  entries: List<QuoteEntry>,
  editable: Boolean,
  onUpdateFeedback: (String, String) -> Unit,
  onRemove: (String) -> Unit,
) {
  if (entries.isEmpty()) return
  val c = MaterialTheme.colorScheme
  var focusedId by remember(entries.map { it.id }) { mutableStateOf<String?>(null) }
  val focusedIndex = entries.indexOfFirst { it.id == focusedId }.takeIf { it >= 0 }

  if (focusedIndex != null) {
    QuoteFocusDialog(
      entries = entries,
      index = focusedIndex,
      editable = editable,
      onSelectIndex = { nextIdx -> focusedId = entries.getOrNull(nextIdx)?.id },
      onUpdateFeedback = onUpdateFeedback,
      onRemove = { removeId ->
        val next = entries.filterNot { it.id == removeId }
        focusedId = next.getOrNull(focusedIndex.coerceAtMost(next.lastIndex))?.id
        onRemove(removeId)
      },
      onDismiss = { focusedId = null },
    )
  }

  LazyRow(
    modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 3.dp, bottom = 4.dp)
      .testTag("composer-quote-deck"),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    itemsIndexed(entries, key = { _, item -> item.id }) { index, entry ->
      val hasNote = entry.feedback.isNotBlank()
      val headline = entry.text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
      Surface(
        color = c.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        shadowElevation = 1.dp,
        border = BorderStroke(
          width = if (hasNote) 0.9.dp else 0.6.dp,
          color = if (hasNote) c.primary.copy(alpha = 0.55f) else c.outlineVariant.copy(alpha = 0.65f),
        ),
        modifier = Modifier
          .width(if (entries.size == 1) 244.dp else 188.dp)
          .clickable(role = Role.Button, onClickLabel = "放大编辑引用批注") {
            focusedId = entry.id
          }
          .testTag(if (index == 0) "composer-quote-chip" else "composer-quote-card-$index"),
      ) {
        Column(
          Modifier.padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 8.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Box(
              Modifier.width(3.dp).height(14.dp)
                .background(c.primary.copy(alpha = 0.85f), RoundedCornerShape(2.dp))
            )
            Text(
              if (entries.size > 1) "引用 ${index + 1}" else "引用",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Medium,
              color = c.primary,
            )
            if (hasNote) {
              Box(Modifier.size(5.dp).background(c.primary, CircleShape))
            }
            Spacer(Modifier.weight(1f))
            IconButton(
              enabled = editable,
              onClick = { onRemove(entry.id) },
              modifier = Modifier.size(26.dp)
                .testTag(if (index == 0) "composer-quote-clear" else "composer-quote-clear-$index")
                .semantics { contentDescription = "移除引用" },
            ) {
              Text("×", style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant)
            }
          }
          Text(
            headline,
            style = MaterialTheme.typography.bodySmall,
            color = c.onSurface.copy(alpha = 0.88f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(end = 4.dp),
          )
          Surface(
            color = if (hasNote) c.primaryContainer.copy(alpha = 0.45f) else c.surfaceContainerHighest.copy(alpha = 0.55f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().padding(end = 4.dp),
          ) {
            Text(
              if (hasNote) entry.feedback.trim() else "点此写批注…",
              style = MaterialTheme.typography.labelSmall,
              color = if (hasNote) c.onSurface else c.onSurfaceVariant.copy(alpha = 0.78f),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun QuoteFocusDialog(
  entries: List<QuoteEntry>,
  index: Int,
  editable: Boolean,
  onSelectIndex: (Int) -> Unit,
  onUpdateFeedback: (String, String) -> Unit,
  onRemove: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  val entry = entries.getOrNull(index) ?: return
  val c = MaterialTheme.colorScheme
  val focusRequester = remember { FocusRequester() }
  LaunchedEffect(entry.id) {
    if (editable) runCatching { focusRequester.requestFocus() }
  }
  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      shape = RoundedCornerShape(22.dp),
      color = c.surface,
      tonalElevation = 3.dp,
      shadowElevation = 8.dp,
      border = BorderStroke(0.8.dp, c.outlineVariant.copy(alpha = 0.65f)),
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 18.dp)
        .widthIn(max = 520.dp)
        .testTag("quote-focus-dialog"),
    ) {
      Column(
        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Row(
          Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Box(
            Modifier.width(3.dp).height(18.dp)
              .background(c.primary, RoundedCornerShape(2.dp))
          )
          Text(
            if (entries.size > 1) "引用 ${index + 1} / ${entries.size}" else "引用与批注",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
          )
          if (entries.size > 1) {
            TextButton(
              enabled = index > 0,
              onClick = { onSelectIndex(index - 1) },
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
              modifier = Modifier.height(32.dp).testTag("quote-focus-prev"),
            ) { Text("上一条") }
            TextButton(
              enabled = index < entries.lastIndex,
              onClick = { onSelectIndex(index + 1) },
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
              modifier = Modifier.height(32.dp).testTag("quote-focus-next"),
            ) { Text("下一条") }
          }
        }
        Surface(
          color = c.surfaceContainerLow,
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(0.6.dp, c.outlineVariant.copy(alpha = 0.5f)),
          modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp, max = 180.dp),
        ) {
          Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 10.dp)
          ) {
            Text(
              entry.text,
              style = MaterialTheme.typography.bodySmall,
              color = c.onSurfaceVariant,
            )
          }
        }
        Surface(
          color = c.surfaceContainerLowest,
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(0.8.dp, c.primary.copy(alpha = 0.45f)),
          modifier = Modifier.fillMaxWidth(),
        ) {
          BasicTextField(
            value = entry.feedback,
            onValueChange = { onUpdateFeedback(entry.id, it.take(QUOTE_FEEDBACK_LIMIT)) },
            enabled = editable,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.onSurface),
            cursorBrush = SolidColor(c.primary),
            minLines = 2,
            maxLines = 6,
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 10.dp)
              .focusRequester(focusRequester)
              .testTag("composer-quote-feedback")
              .semantics { contentDescription = "引用批注" },
            decorationBox = { inner ->
              Box {
                if (entry.feedback.isEmpty()) {
                  Text(
                    "写批注…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.onSurfaceVariant.copy(alpha = 0.7f),
                  )
                }
                inner()
              }
            },
          )
        }
        Row(
          Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          TextButton(
            enabled = editable,
            onClick = { onRemove(entry.id) },
            colors = ButtonDefaults.textButtonColors(contentColor = c.error),
            modifier = Modifier.testTag("quote-focus-delete"),
          ) {
            Text("删除引用")
          }
          FilledTonalButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("quote-focus-done"),
          ) {
            Text("完成")
          }
        }
      }
    }
  }
}

/** Persistent card rendering for quoted excerpts + annotations inside sent user bubbles. */
@Composable
internal fun SentQuoteCards(
  quotes: List<QuoteEntry>,
  eventId: String,
) {
  if (quotes.isEmpty()) return
  val c = MaterialTheme.colorScheme
  var expandedIndex by remember(eventId, quotes) { mutableStateOf<Int?>(null) }

  expandedIndex?.let { idx ->
    val entry = quotes.getOrNull(idx)
    if (entry != null) {
      Dialog(
        onDismissRequest = { expandedIndex = null },
        properties = DialogProperties(usePlatformDefaultWidth = false),
      ) {
        Surface(
          shape = RoundedCornerShape(20.dp),
          color = c.surface,
          tonalElevation = 3.dp,
          shadowElevation = 6.dp,
          border = BorderStroke(0.8.dp, c.outlineVariant.copy(alpha = 0.6f)),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).widthIn(max = 500.dp),
        ) {
          Column(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
              Text(
                if (quotes.size > 1) "引用 ${idx + 1} / ${quotes.size}" else "引用原文",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
              )
              TextButton(onClick = { expandedIndex = null }) { Text("关闭") }
            }
            Surface(
              color = c.surfaceContainerLow,
              shape = RoundedCornerShape(12.dp),
              modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
            ) {
              Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                Text(entry.text, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
              }
            }
            if (entry.feedback.isNotBlank()) {
              Text("批注", style = MaterialTheme.typography.labelMedium, color = c.primary)
              Text(
                entry.feedback,
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                  .testTag("sent-quote-feedback-details"),
                style = MaterialTheme.typography.bodyMedium,
                color = c.onSurface,
              )
            }
          }
        }
      }
    }
  }

  Column(
    modifier = Modifier.fillMaxWidth().testTag("sent-quote-cards-$eventId"),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    quotes.forEachIndexed { idx, entry ->
      Surface(
        color = c.surface.copy(alpha = 0.72f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(0.6.dp, c.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
          .fillMaxWidth()
          .clickable(role = Role.Button, onClickLabel = "查看引用详情") { expandedIndex = idx }
          .testTag("sent-quote-card-$eventId-$idx"),
      ) {
        Column(
          Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
          verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
          ) {
            Box(
              Modifier.padding(top = 2.dp).width(2.5.dp).height(26.dp)
                .background(c.primary.copy(alpha = 0.8f), RoundedCornerShape(2.dp))
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              if (quotes.size > 1) {
                Text(
                  "引用 ${idx + 1}",
                  style = MaterialTheme.typography.labelSmall,
                  color = c.primary,
                )
              }
              Text(
                entry.text.trim(),
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
          if (entry.feedback.isNotBlank()) {
            HorizontalDivider(thickness = 0.5.dp, color = c.outlineVariant.copy(alpha = 0.45f))
            Text(
              entry.feedback.trim(),
              maxLines = 3,
              overflow = TextOverflow.Ellipsis,
              style = MaterialTheme.typography.bodyMedium,
              color = c.onSurface,
            )
          }
        }
      }
    }
  }
}
