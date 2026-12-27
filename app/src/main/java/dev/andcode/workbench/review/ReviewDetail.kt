package dev.andcode.workbench

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.andcode.core.DiffRow
import dev.andcode.core.NumberedDiff
import dev.andcode.core.numberedDiff
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ReviewDetail(
  group: PatchFileGroup,
  s: WorkbenchUi,
  book: ReviewNotes,
  close: () -> Unit,
  prepare: (List<FileReview>) -> Unit,
  applyPatch: (String) -> Unit,
  reject: (String) -> Unit,
  undo: (String) -> Unit,
  retryRecovery: () -> Unit = {},
  loadPatch: suspend (String) -> dev.andcode.workbench.data.Rows.Patch? = { null },
) {
  var selected by rememberSaveable(s.reviewPatchId, group.path) { mutableStateOf("") }
  var history by rememberSaveable(s.reviewPatchId, group.path) { mutableStateOf(false) }
  val single = group.patches.firstOrNull { it.id == selected }
  val aggregate = single == null && group.multiple
  val p = single ?: group.focus
  val firstStub = group.firstPatch
  val lastActiveStub = group.lastActivePatch
  val needsBodyLoad =
    if (aggregate) !firstStub.bodyLoaded || (lastActiveStub != null && !lastActiveStub.bodyLoaded)
    else !p.bodyLoaded
  // A revision may replace the text without changing the patch ID.
  val loadedBodies = if (!needsBodyLoad) {
    (if (aggregate) group.before else p.before) to (if (aggregate) group.after else p.after)
  } else key(aggregate, p.id, firstStub.id, lastActiveStub?.id, firstStub.before, lastActiveStub?.after) {
    produceState<Pair<String?, String>?>(null) {
      value =
        if (aggregate) {

          val firstLoaded = if (firstStub.bodyLoaded) firstStub else loadPatch(firstStub.id) ?: firstStub
          val lastLoaded =
            when {
              lastActiveStub == null -> null
              lastActiveStub.id == firstStub.id -> firstLoaded
              lastActiveStub.bodyLoaded -> lastActiveStub
              else -> loadPatch(lastActiveStub.id) ?: lastActiveStub
            }
          val aggBefore = firstLoaded.before
          val aggAfter = lastLoaded?.after ?: aggBefore.orEmpty()
          aggBefore to aggAfter
        } else {
          val loaded = loadPatch(p.id) ?: p
          loaded.before to loaded.after
        }
    }.value
  }
  val bodyLoading = loadedBodies == null
  val before = loadedBodies?.first
  val after = loadedBodies?.second.orEmpty()
  // Re-entering the same patch after a revision must not reuse the previous row anchors.
  key(aggregate, p.id, bodyLoading, before, after, p.status, p.taskId) {
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var confirmation by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<DiffRow?>(null) }
    val ready = !s.busy && !s.isTaskRunning(p.taskId) && !s.projectLoading
    val pending = !aggregate && p.status == "PENDING"
    val other = s.composerKey != DraftKey(p.projectId,p.taskId)
    val owner = p.taskId.take(8) + " " + s.tasks.find { it.id == p.taskId }?.prompt.orEmpty().take(24)
    val fileReview = if (pending) book.get(p) else null
    val noteItems = fileReview?.items.orEmpty()
    val batch = book.openBatch(p)
    val openCount = batch.sumOf { it.openCount }
    val allBatch = book.batch(p)
    val totalCount = allBatch.sumOf { it.items.size }
    val completedInPatch = (fileReview?.resolvedCount ?: 0) + (fileReview?.dismissedCount ?: 0)
    val diff by
      produceState<NumberedDiff?>(null, bodyLoading, before, after) {
        value = if (bodyLoading) null else withContext(Dispatchers.Default) { numberedDiff(before, after) }
      }
    val scroll = rememberLazyListState()
    val back: () -> Unit = {
      when {
        edit != null -> edit = null
        summary -> summary = false
        history -> history = false
        single != null -> selected = ""
        else -> close()
      }
    }
    Dialog(
      onDismissRequest = back,
      properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
      HighRefreshDialogWindow()
      Surface(
        Modifier.fillMaxSize().systemBarsPadding().imePadding(),
        color = MaterialTheme.colorScheme.background,
      ) {
        val editing = edit
        if (history) {
          ReviewHistory(group, book, back) {
            selected = it
            history = false
          }
        } else if (ready && pending && editing != null) {
          val line = requireNotNull(editing.anchor)
          ReviewEditor(editing, line, noteItems[line], back) { body, status ->
            book.edit(p, line, body, status)
            edit = null
          }
        } else if (ready && summary && pending && batch.isNotEmpty()) {
          ReviewSummary(batch, owner, back) {
            summary = false
            prepare(batch)
          }
        } else
          Column(Modifier.fillMaxSize()) {
            Row(
              Modifier.fillMaxWidth().padding(12.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              IconButton(onClick = back, modifier = Modifier.testTag("review-back")) {
                Glyph("back")
              }
              Text(
                p.path,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
              )
              StatePill(p.status)
            }
            if (group.multiple)
              Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  if (aggregate) "累计改动" else "第 ${group.patches.indexOf(p)+1} 次修改",
                  Modifier.weight(1f),
                  style = MaterialTheme.typography.titleSmall,
                )
                if (!aggregate) TextButton(onClick = { selected = "" }) { Text("累计改动") }
                TextButton(
                  onClick = { history = true },
                  modifier = Modifier.testTag("review-history"),
                ) {
                  Text("历史 · ${group.patches.size}")
                }
              }
            Row(
              Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              listOf("Diff", "修改前", "修改后").forEachIndexed { i, label ->
                FilterChip(selected = mode == i, onClick = { mode = i }, label = { Text(label) })
              }
              diff?.let { Text(it.stats(), style = MaterialTheme.typography.labelLarge) }
            }
            if (!aggregate && p.error.isNotBlank()) {
              CompactError(p.error, "变更审查错误", "review-error")
            }
            if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (mode == 0 && pending)
              Text(
                      (if (other) "其他会话 $owner · " else "") +
                        if (ready) "点按代码行写评语" else "任务结束后可写评语",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
              )
            HorizontalDivider()
            Box(Modifier.weight(1f).fillMaxWidth()) {
              if (mode == 0) {
                val preview = diff
                if (preview == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
                else
                  LazyColumn(
                    Modifier.fillMaxSize(),
                    state = scroll,
                    contentPadding = PaddingValues(vertical = 8.dp),
                  ) {
                    items(preview.rows.size) { i ->
                      val row = preview.rows[i]
                      val anchor = row.anchor
                      ReviewRow(
                        row = row,
                        note = anchor?.let { noteItems[it] },
                        enabled = pending && ready,
                        onEdit = { edit = row },
                        onToggleStatus = { nextStatus ->
                          if (anchor != null) book.setStatus(p, anchor, nextStatus)
                        },
                      )
                    }
                  }
              } else if (bodyLoading) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
              } else
                Box(
                  Modifier.fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState())
                    .padding(16.dp)
                ) {
                  SelectionContainer {
                    Text(
                      if (mode == 1) before ?: "（新文件，原文件不存在）" else after,
                      fontFamily = AndCodeMonoFont,
                      style = MaterialTheme.typography.bodySmall,
                      softWrap = false,
                    )
                  }
                }
            }
            HorizontalDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
              if (pending && openCount > 0)
                FilledTonalButton(
                  onClick = { summary = true },
                  enabled = ready,
                  modifier = Modifier.fillMaxWidth().testTag("review-summary"),
                ) {
                  val progress = if (totalCount > openCount) "（总 $totalCount 条）" else ""
                  Text("汇总评语 · ${batch.size} 个文件 · $openCount 条待处理$progress")
                }
              else if (pending && completedInPatch > 0)
                TextButton(
                  onClick = { book.clearCompleted(p) },
                  enabled = ready,
                  modifier = Modifier.fillMaxWidth().testTag("review-clear-completed"),
                ) {
                  Text("已全部处理（$completedInPatch 条）· 清理已处理评语")
                }
              Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (aggregate) {
                  Button(
                    onClick = { if (group.pendingCount > 1) history = true else selected = p.id },
                    modifier = Modifier.fillMaxWidth().testTag("review-current"),
                  ) {
                    Text(
                      when {
                        group.pendingCount > 1 -> "选择待审查修改"
                        group.pendingCount == 1 -> "审查本次修改"
                        p.status == "APPLIED" -> "查看最近应用的修改"
                        else -> "查看最近修改"
                      }
                    )
                  }
                } else if (pending) {
                  OutlinedButton(
                    onClick = { confirmation = "拒绝" },
                    enabled = ready,
                    modifier = Modifier.weight(1f),
                  ) {
                    Text("拒绝")
                  }
                  Button(
                    onClick = {
                      if (other || noteItems.isNotEmpty()) confirmation = "应用" else applyPatch(p.id)
                    },
                    enabled = ready,
                    modifier = Modifier.weight(2f),
                  ) {
                    Text("应用")
                  }
                } else if (p.status == "APPLIED")
                  OutlinedButton(
                    onClick = { confirmation = "撤销" },
                    enabled = ready,
                    modifier = Modifier.fillMaxWidth(),
                  ) {
                    Text("撤销 AI 修改")
                  }
                else if (p.status == "APPLYING" || p.status == "UNDOING") {
                  OutlinedButton(
                    onClick = close,
                    modifier = Modifier.weight(1f),
                  ) {
                    Text("关闭")
                  }
                  Button(
                    onClick = retryRecovery,
                    enabled = ready,
                    modifier = Modifier.weight(2f).testTag("review-retry-recovery"),
                  ) {
                    Text("重试恢复")
                  }
                } else Button(onClick = close, modifier = Modifier.fillMaxWidth()) { Text("完成") }
              }
            }
          }
      }
    }
    if (ready) {
      if (confirmation.isNotEmpty())
        AlertDialog(
          onDismissRequest = { confirmation = "" },
          title = { Text(if (other) "${confirmation}会话 $owner 的修改？" else "${confirmation}这项修改？") },
          text = {
            Text(
              if (confirmation == "撤销") "撤销这项修改，保留不冲突的手动编辑。"
              else if (noteItems.isEmpty()) p.path
              else "此文件还有 ${noteItems.size} 条评语（其中 ${fileReview?.openCount ?: 0} 条待处理）。${confirmation}后将清除这些评语。"
            )
          },
          confirmButton = {
            TextButton(
              onClick = {
                when (confirmation) {
                  "撤销" -> undo(p.id)
                  "应用" -> applyPatch(p.id)
                  "拒绝" -> reject(p.id)
                }
                confirmation = ""
              }
            ) {
              Text(confirmation)
            }
          },
          dismissButton = { TextButton(onClick = { confirmation = "" }) { Text("取消") } },
        )
    } else
      LaunchedEffect(Unit) {
        summary = false
        edit = null
        confirmation = ""
      }
  }
}

@Composable
private fun ReviewHistory(
  group: PatchFileGroup,
  book: ReviewNotes,
  back: () -> Unit,
  choose: (String) -> Unit,
) {
  Column(Modifier.fillMaxSize()) {
    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = back) { Glyph("back") }
      Text("修改历史", style = MaterialTheme.typography.titleMedium)
    }
    LazyColumn(Modifier.fillMaxSize()) {
      items(group.patches.asReversed(), key = { it.id }) { p ->
        Row(
          Modifier.fillMaxWidth()
            .clickable { choose(p.id) }
            .testTag("review-history-${p.id}")
            .padding(horizontal = 18.dp, vertical = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Column(Modifier.weight(1f)) {
            Text("第 ${group.patches.indexOf(p)+1} 次修改", style = MaterialTheme.typography.titleSmall)
            Text(
                formatTime(p.created) + " · " + p.taskId.take(8),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          book.get(p)?.let {
            Text("${it.notes.size} 条评语", style = MaterialTheme.typography.labelSmall)
          }
          StatePill(p.status)
          Glyph("forward", Modifier.size(14.dp))
        }
        HorizontalDivider()
      }
    }
  }
}

@Composable
private fun ReviewRow(
  row: DiffRow,
  note: ReviewNoteItem?,
  enabled: Boolean,
  onEdit: () -> Unit,
  onToggleStatus: (ReviewNoteStatus) -> Unit,
) {
  val scheme = MaterialTheme.colorScheme
  val line = row.anchor
  if (line == null) {
    Text(
      row.text,
      style = MaterialTheme.typography.labelMedium,
      color = scheme.primary,
      modifier = Modifier.padding(12.dp),
    )
    return
  }
  val bg =
    when (row.sign) {
      '+' -> scheme.secondaryContainer
      '-' -> scheme.errorContainer
      else -> Color.Transparent
    }
  val fg =
    when (row.sign) {
      '+' -> scheme.onSecondaryContainer
      '-' -> scheme.onErrorContainer
      else -> scheme.onSurfaceVariant
    }
  val style = MaterialTheme.typography.bodySmall.copy(fontFamily = AndCodeMonoFont)
  Column(
    Modifier.fillMaxWidth()
      .background(bg)
      .testTag("review-line-${line.tag}")
      .then(if (enabled) Modifier.clickable(onClick = onEdit) else Modifier)
  ) {
    Row(
      Modifier.fillMaxWidth().heightIn(min = 38.dp).padding(horizontal = 8.dp, vertical = 5.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      val digits =
        maxOf(3, (row.oldLine ?: 0).toString().length, (row.newLine ?: 0).toString().length)
      Text(
        "${row.oldLine?.toString().orEmpty().padStart(digits)} ${row.newLine?.toString().orEmpty().padStart(digits)} ${row.sign} ",
        style = style,
        color = fg.copy(alpha = .78f),
      )
      Column(Modifier.weight(1f)) {
        SelectionContainer { Text(row.text.removeSuffix("\r"), style = style, color = fg) }
        if (row.noEol) Text("末尾无换行", style = MaterialTheme.typography.labelSmall, color = fg)
      }
    }
    if (note != null) {
      val cardColor =
        when (note.status) {
          ReviewNoteStatus.OPEN -> scheme.tertiaryContainer
          ReviewNoteStatus.RESOLVED -> scheme.surfaceContainerHigh
          ReviewNoteStatus.DISMISSED -> scheme.surfaceContainer
        }
      val textAlpha = if (note.status == ReviewNoteStatus.OPEN) 1f else 0.72f
      Surface(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, bottom = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = cardColor,
      ) {
        Row(
          Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              "评语 · ${note.status.label}",
              style = MaterialTheme.typography.labelSmall,
              color =
                if (note.status == ReviewNoteStatus.OPEN) scheme.primary
                else scheme.onSurfaceVariant,
            )
            Text(
              note.body,
              style = MaterialTheme.typography.bodyMedium,
              color = scheme.onSurface.copy(alpha = textAlpha),
              textDecoration =
                if (note.status == ReviewNoteStatus.DISMISSED) TextDecoration.LineThrough
                else TextDecoration.None,
            )
          }
          if (enabled) {
            TextButton(
              onClick = { onToggleStatus(note.status.next()) },
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
              modifier = Modifier.testTag("review-status-${line.tag}"),
            ) {
              Text(
                if (note.status == ReviewNoteStatus.OPEN) "标记已处理" else "重新打开",
                style = MaterialTheme.typography.labelSmall,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ReviewEditor(
  row: DiffRow,
  line: ReviewLine,
  prior: ReviewNoteItem?,
  close: () -> Unit,
  save: (String, ReviewNoteStatus) -> Unit,
) {
  var body by rememberSaveable(line.tag) { mutableStateOf(prior?.body.orEmpty()) }
  var status by rememberSaveable(line.tag) { mutableStateOf(prior?.status ?: ReviewNoteStatus.OPEN) }
  Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(line.label, style = MaterialTheme.typography.titleMedium)
    Column(
      Modifier.weight(1f).verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
      ) {
        Text(
          row.text.take(400).ifBlank { "（空行）" },
          modifier = Modifier.padding(12.dp),
          fontFamily = AndCodeMonoFont,
          maxLines = 4,
          overflow = TextOverflow.Ellipsis,
          style = MaterialTheme.typography.bodySmall,
        )
      }
      OutlinedTextField(
        body,
        { body = it },
        label = { Text("修改意见") },
        minLines = 2,
        maxLines = 6,
        modifier = Modifier.fillMaxWidth().testTag("review-note"),
        isError = body.length > 1000,
        supportingText = { Text("${body.length} / 1000") },
      )
      Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("状态", style = MaterialTheme.typography.labelMedium)
        ReviewNoteStatus.entries.forEach { option ->
          FilterChip(
            selected = status == option,
            onClick = { status = option },
            label = { Text(option.label) },
          )
        }
      }
      if (prior != null)
        TextButton(onClick = { save("", status) }) {
          Text("删除评语", color = MaterialTheme.colorScheme.error)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      TextButton(onClick = close) { Text("取消") }
      Button(onClick = { save(body, status) }, enabled = body.isNotBlank() && body.length <= 1000) {
        Text("保存评语")
      }
    }
  }
}

@Composable
private fun ReviewSummary(
  batch: List<FileReview>,
  title: String,
  close: () -> Unit,
  prepare: () -> Unit,
) {
  Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text("审查意见 · ${batch.sumOf { it.openCount }} 条待处理", style = MaterialTheme.typography.titleLarge)
    if (title.isNotBlank())
      Text(
        "原会话：$title",
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelLarge,
      )
    Text(
      "待处理评语会追加到原会话草稿，并自动标记为「已处理」；保留已有文字和附件。确认发送后模型才会收到。",
      style = MaterialTheme.typography.bodySmall,
    )
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      batch.forEach { file ->
        item {
          HorizontalDivider()
          Text(
            file.path,
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 12.dp),
          )
        }
        items(file.openItems.entries.toList()) { (line, item) ->
          Text(line.label, style = MaterialTheme.typography.labelMedium)
          Text(item.body, style = MaterialTheme.typography.bodyMedium)
        }
      }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      TextButton(onClick = close) { Text("继续审查") }
      Button(onClick = prepare, modifier = Modifier.testTag("review-prepare")) { Text("带回原会话") }
    }
  }
}
