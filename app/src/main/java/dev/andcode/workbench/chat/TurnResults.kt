package dev.andcode.workbench

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.andcode.workbench.data.Rows

@Composable
internal fun TurnResults(
  results: TranscriptItem.Results,
  patches: Map<String, Rows.Patch>,
  onReview: (String) -> Unit,
) {
  val changes = remember(results.changes, patches) {
    results.changes.asReversed().mapNotNull { patches[it.patchId] }.distinctBy { it.path }
      .sortedBy { it.status != "PENDING" }
  }
  if (changes.isEmpty() && results.media.isEmpty()) return
  val c = MaterialTheme.colorScheme
  Column(
    Modifier.fillMaxWidth().testTag("turn-results-${results.turn}"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    if (results.media.isNotEmpty()) {
      Text(
        "生成文件 · ${results.media.size}", style = MaterialTheme.typography.titleSmall,
        color = c.onSurface,
      )
      MediaStrip(results.media, results.key)
    }
    if (changes.isNotEmpty()) {
      var expanded by remember(results.turn) { mutableStateOf(false) }
      val pending = changes.count { it.status == "PENDING" }
      Surface(
        color = c.surface, shape = InkLayout.panel,
        border = BorderStroke(1.dp, c.outlineVariant.copy(alpha = .65f)),
      ) {
        if (changes.size == 1) ChangeShortcut(changes.single(), onReview)
        else Column {
          // The transcript is bottom-anchored. Grow upwards so the toggle stays under the finger.
          AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(180), expandFrom = Alignment.Bottom) + fadeIn(tween(130)),
            exit = shrinkVertically(tween(135), shrinkTowards = Alignment.Bottom) + fadeOut(tween(95)),
            label = "turn-changes",
          ) {
            LazyColumn(Modifier.heightIn(max = 216.dp).testTag("change-list-${results.turn}")) {
              items(changes, key = { it.id }) { patch ->
                Column {
                  ChangeShortcut(patch, onReview)
                  HorizontalDivider(Modifier.padding(horizontal = 12.dp))
                }
              }
            }
          }
          Row(
            Modifier.fillMaxWidth().testTag("turn-changes-${results.turn}")
              .clickable(role = Role.Button, onClickLabel = if (expanded) "收起变更" else "展开变更") {
                expanded = !expanded
              }
              .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
              .heightIn(min = 48.dp).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Glyph("diff", Modifier.size(18.dp))
            Text("变更 · ${changes.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            if (pending > 0) Text("$pending 待审查", style = MaterialTheme.typography.labelMedium, color = c.primary)
            DisclosureArrow(!expanded)
          }
        }
      }
    }
  }
}

@Composable
internal fun ChangeShortcut(patch: Rows.Patch, onReview: (String) -> Unit) {
  val c = MaterialTheme.colorScheme
  Row(
    Modifier.fillMaxWidth().testTag("thread-change-${patch.id}")
      .clickable(role = Role.Button, onClickLabel = "查看 ${patch.path} 的变更") { onReview(patch.id) }
      .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Glyph("diff", Modifier.size(18.dp))
    Column(Modifier.weight(1f)) {
      Text(patch.path.substringAfterLast('/'), Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelLarge,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
      if ('/' in patch.path) Text(
        patch.path.substringBeforeLast('/'), Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelSmall,
        color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
      )
    }
    Text(
      if (patch.status == "PENDING") "审查 Diff" else stateLabel(patch.status),
      style = MaterialTheme.typography.labelMedium,
      color = if (patch.status == "PENDING") c.primary else c.onSurfaceVariant,
    )
    Glyph("forward", Modifier.size(14.dp))
  }
}
