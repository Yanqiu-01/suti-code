package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shared geometry for the phone drawer, reading column and editor split. */
internal object InkLayout {
  val gutter = 16.dp
  val panel = RoundedCornerShape(18.dp)
  val row = RoundedCornerShape(12.dp)
  val composer = RoundedCornerShape(22.dp)
  val readingWidth = 800.dp
  val railBreakpoint = 840.dp
  val splitBreakpoint = 680.dp
  val railWidth = 288.dp
  val toolbar = 56.dp
}

@Composable
internal fun PageHeading(
  title: String,
  back: () -> Unit,
  tag: String,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier.fillMaxWidth().heightIn(min = InkLayout.toolbar).padding(horizontal = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    IconButton(
      onClick = back,
      modifier = Modifier.testTag(tag).semantics { contentDescription = "返回" },
    ) {
      Glyph("back")
    }
    Text(
      title,
      Modifier.weight(1f).padding(horizontal = 4.dp),
      style = MaterialTheme.typography.titleLarge,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
internal fun SectionLabel(title: String) {
  Text(
    title,
    Modifier.padding(start = 6.dp, top = 4.dp),
    style = MaterialTheme.typography.labelLarge,
    color = MaterialTheme.colorScheme.primary,
  )
}

@Composable
internal fun WorkbenchTitle(projectName: String?, modifier: Modifier = Modifier) {
  Text(
    projectName ?: "AndCode",
    modifier = modifier,
    style = MaterialTheme.typography.titleMedium,
    fontWeight = FontWeight.SemiBold,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
  )
}

@Composable
fun SectionHeading(title: String, detail: String = "") {
  Row(
    Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      title,
      style = MaterialTheme.typography.titleMedium,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier.weight(1f),
    )
    if (detail.isNotBlank())
      Text(
        detail,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
  }
}

@Composable
fun EmptyState(title: String, detail: String = "", modifier: Modifier = Modifier) {
  Column(
    modifier.fillMaxWidth().padding(vertical = 30.dp, horizontal = 16.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    if (detail.isNotBlank()) {
      Spacer(Modifier.height(8.dp))
      Text(
        detail,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
fun StatePill(state: String) {
  val scheme = MaterialTheme.colorScheme
  val (bg, fg) =
    when (state) {
      "FAILED" -> scheme.errorContainer to scheme.onErrorContainer
      "PENDING",
      "WAITING_APPROVAL" -> scheme.tertiaryContainer to scheme.onTertiaryContainer
      "RUNNING",
      "当前选择" -> scheme.primaryContainer to scheme.onPrimaryContainer
      "APPLIED",
      "COMPLETED" -> scheme.secondaryContainer to scheme.onSecondaryContainer
      else -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
  Surface(color = bg, contentColor = fg, shape = RoundedCornerShape(10.dp)) {
    Text(
      stateLabel(state),
      style = MaterialTheme.typography.labelSmall,
      modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
    )
  }
}

fun formatTime(time: Long): String =
  SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(time))
