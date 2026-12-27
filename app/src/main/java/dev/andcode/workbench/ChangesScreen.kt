package dev.andcode.workbench

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.andcode.core.NumberedDiff
import dev.andcode.core.numberedDiff
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun NumberedDiff.stats() = (if (coarse) "≈ " else "") + "+$added  −$removed"

@Composable
fun ChangesScreen(s: WorkbenchUi, model: WorkbenchModel) {
  ChangesView(
    s,
    model.reviews,
    model::reviewPatch,
    model::closeReview,
    model::prepareReview,
    model::applyPatch,
    model::rejectPatch,
    model::undoPatch,
    model::retryPatchRecovery,
    model::loadPatchBody,
  )
}

@Composable
internal fun ChangesView(
  s: WorkbenchUi,
  book: ReviewNotes,
  open: (String) -> Unit,
  close: () -> Unit,
  prepare: (List<FileReview>) -> Unit,
  applyPatch: (String) -> Unit,
  reject: (String) -> Unit,
  undo: (String) -> Unit,
  retryRecovery: () -> Unit = {},
  loadPatch: suspend (String) -> dev.andcode.workbench.data.Rows.Patch? = { null },
) {
  var pendingOnly by rememberSaveable { mutableStateOf(false) }
  val all = remember(s.patches) { patchFileGroups(s.patches) }
  val groups = if (pendingOnly) all.filter { it.pendingCount > 0 } else all
  LaunchedEffect(s.project?.id, s.patches, s.projectLoading) {
    if (!s.projectLoading) s.project?.let { book.prune(it.id, s.patches) }
  }
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(
      Modifier.widthIn(max = InkLayout.readingWidth)
        .fillMaxSize()
        .padding(horizontal = InkLayout.gutter)
    ) {
      Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          "${groups.size} 个文件",
          style = MaterialTheme.typography.titleSmall,
          modifier = Modifier.weight(1f),
        )
        FilterChip(
          selected = pendingOnly,
          onClick = { pendingOnly = !pendingOnly },
          label = { Text("待审查 ${all.count{it.pendingCount>0}}") },
        )
      }
      if (groups.isEmpty())
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          EmptyState(if (pendingOnly) "所有待审查项已处理" else "暂无变更提案")
        }
      else
        Surface(
          Modifier.fillMaxWidth().weight(1f, fill = false).padding(bottom = 12.dp),
          color = MaterialTheme.colorScheme.surface,
          shape = InkLayout.panel,
        ) {
          LazyColumn(
            contentPadding = PaddingValues(vertical = 4.dp),
            modifier = Modifier.testTag("review-files"),
          ) {
            items(groups, key = { it.path }) { group ->
              FileChangeRow(group, book) { open(group.focus.id) }
              if (group !== groups.last()) InkRule()
            }
          }
        }
    }
  }
  val group = all.firstOrNull { it.patches.any { p -> p.id == s.reviewPatchId } } ?: return
  ReviewDetail(group, s, book, close, prepare, applyPatch, reject, undo, retryRecovery, loadPatch)
}

@Composable
private fun FileChangeRow(group: PatchFileGroup, book: ReviewNotes, open: () -> Unit) {
  val p = group.focus
  val c = MaterialTheme.colorScheme
  val stats by
    produceState("", group.bodiesLoaded, group.before, group.after) {
      value =
        if (!group.bodiesLoaded) ""
        else withContext(Dispatchers.Default) { numberedDiff(group.before, group.after).stats() }
    }
  val notes = group.patches.sumOf { book.get(it)?.notes?.size ?: 0 }
  Row(
    Modifier.fillMaxWidth()
      .testTag("review-file-${p.id}")
      .clickable(onClick = open)
      .padding(horizontal = 14.dp, vertical = 13.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    FileBadge(group.path, false)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
      Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Text(
          group.path.substringAfterLast('/'),
          style = MaterialTheme.typography.titleSmall,
          modifier = Modifier.weight(1f),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        StatePill(group.status)
      }
      if ('/' in group.path)
        Text(
          group.path.substringBeforeLast('/'),
          style = MaterialTheme.typography.labelSmall,
          color = c.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          "${group.patches.size} 次修改",
          style = MaterialTheme.typography.labelMedium,
          color = c.onSurfaceVariant,
        )
        Text(
          stats,
          style = MaterialTheme.typography.labelMedium,
          color = c.secondary,
          modifier = Modifier.weight(1f),
        )
        if (
          androidx.compose.ui.platform.LocalDensity.current.fontScale *
            MaterialTheme.typography.bodyMedium.fontSize.value < 17f
        )
          Text(
            formatTime(group.latest.created),
            style = MaterialTheme.typography.labelSmall,
            color = c.onSurfaceVariant,
            maxLines = 1,
          )
      }
      if (notes > 0)
        Text("$notes 条评语待整理", style = MaterialTheme.typography.labelLarge, color = c.primary)
    }
  }
}
