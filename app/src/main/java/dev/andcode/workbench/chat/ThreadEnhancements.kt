package dev.andcode.workbench

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

internal val HighlightAmber = Color(0xFFC4843E)

internal data class ThreadTurn(
  val number: Int,
  val userEventId: String,
  val promptPreview: String,
  val reversedIndex: Int,
  val weight: Float,
  val highlighted: Boolean,
  val hasCode: Boolean,
  val hasTools: Boolean,
)

internal data class SessionArtifactsSummary(
  val patchCount: Int,
  val codeTurnCount: Int,
  val highlightCount: Int,
  val pendingPatchCount: Int = 0,
) {
  val any: Boolean
    get() = patchCount > 0 || codeTurnCount > 0 || highlightCount > 0

  fun label(): String =
    buildList {
        if (patchCount > 0) {
          add(
            if (pendingPatchCount > 0) "$patchCount 文件变更 · $pendingPatchCount 待审"
            else "$patchCount 文件变更"
          )
        }
        if (codeTurnCount > 0) add("$codeTurnCount 代码块")
        if (highlightCount > 0) add("$highlightCount ★高亮")
      }
      .joinToString(" · ")
}

internal fun buildThreadTurns(
  items: List<TranscriptItem>,
  highlights: Set<String>,
): List<ThreadTurn> {
  if (items.isEmpty()) return emptyList()
  val total = items.size
  val turns = mutableListOf<ThreadTurn>()
  var currentNumber = 0
  var userEventId = ""
  var promptPreview = ""
  var userReversedIndex = 0
  var charWeight = 0
  var highlighted = false
  var hasCode = false
  var hasTools = false

  fun flush() {
    if (currentNumber <= 0) return
    val normalized = (charWeight / 600f).coerceIn(0.28f, 1f)
    turns +=
      ThreadTurn(
        number = currentNumber,
        userEventId = userEventId,
        promptPreview = promptPreview.ifBlank { "第 $currentNumber 轮对话" },
        reversedIndex = userReversedIndex,
        weight = normalized,
        highlighted = highlighted,
        hasCode = hasCode,
        hasTools = hasTools,
      )
  }

  items.forEachIndexed { idx, item ->
    val revIdx = total - 1 - idx
    when (item) {
      is TranscriptItem.User -> {
        flush()
        currentNumber += 1
        userEventId = item.e.id
        promptPreview =
          item.e.detail
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith(">") }
            ?: item.e.detail.replace('\n', ' ').trim()
        userReversedIndex = revIdx
        charWeight = item.e.detail.length
        highlighted = item.e.id in highlights
        hasCode = item.e.detail.contains("```")
        hasTools = false
      }
      is TranscriptItem.Reply -> {
        if (currentNumber > 0) {
          charWeight += item.e.detail.length
          if (item.e.id in highlights) highlighted = true
          if (item.e.detail.contains("```")) hasCode = true
        }
      }
      is TranscriptItem.Activity -> {
        if (currentNumber > 0) {
          charWeight += 120
          hasTools = true
        }
      }
      else -> Unit
    }
  }
  flush()
  return turns
}

@Composable
internal fun rememberThreadHighlights(taskId: String?): Pair<Set<String>, (String) -> Unit> {
  val context = LocalContext.current
  val prefs = remember(context) { context.getSharedPreferences("andcode_highlights", Context.MODE_PRIVATE) }
  var set by remember(taskId) {
    mutableStateOf(
      if (taskId.isNullOrBlank()) emptySet()
      else prefs.getStringSet("hl_$taskId", emptySet())?.toSet().orEmpty()
    )
  }
  val toggle: (String) -> Unit = remember(taskId, prefs) {
    { eventId ->
      if (!taskId.isNullOrBlank()) {
        val next = if (eventId in set) set - eventId else set + eventId
        set = next
        prefs.edit().putStringSet("hl_$taskId", next).apply()
      }
    }
  }
  return set to toggle
}

@Composable
internal fun ThreadMinimapRail(
  turns: List<ThreadTurn>,
  activeTurnNumber: Int,
  onJump: (ThreadTurn) -> Unit,
  modifier: Modifier = Modifier,
) {
  if (turns.size < 4) return
  val scheme = MaterialTheme.colorScheme
  var railHeight by remember { mutableIntStateOf(1) }
  var previewIndex by remember { mutableIntStateOf(-1) }

  fun indexForY(y: Float): Int {
    if (turns.isEmpty() || railHeight <= 0) return 0
    val ratio = (y / railHeight.toFloat()).coerceIn(0f, 0.999f)
    return (ratio * turns.size).toInt().coerceIn(0, turns.lastIndex)
  }

  val activeIdx =
    turns.indexOfFirst { it.number == activeTurnNumber }.let { if (it >= 0) it else turns.lastIndex }
  val activeNum = turns[activeIdx].number

  Row(
    modifier = modifier.padding(start = 2.dp, top = 48.dp, bottom = 52.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    Column(
      modifier =
        Modifier.width(18.dp)
          .testTag("thread-minimap")
          .semantics(mergeDescendants = true) {
            contentDescription = "会话缩略导航，共 ${turns.size} 轮，当前第 $activeNum 轮"
            stateDescription = "第 $activeNum / ${turns.size} 轮"
            customActions =
              buildList {
                if (activeIdx > 0) {
                  add(
                    CustomAccessibilityAction("上一轮") {
                      onJump(turns[activeIdx - 1])
                      true
                    }
                  )
                }
                if (activeIdx < turns.lastIndex) {
                  add(
                    CustomAccessibilityAction("下一轮") {
                      onJump(turns[activeIdx + 1])
                      true
                    }
                  )
                }
                add(
                  CustomAccessibilityAction("跳到第一轮") {
                    onJump(turns.first())
                    true
                  }
                )
                add(
                  CustomAccessibilityAction("跳到最新一轮") {
                    onJump(turns.last())
                    true
                  }
                )
              }
          }
          .onSizeChanged { railHeight = it.height.coerceAtLeast(1) }
          .pointerInput(turns) {
            detectTapGestures { offset ->
              val idx = indexForY(offset.y)
              onJump(turns[idx])
            }
          }
          .pointerInput(turns) {
            detectVerticalDragGestures(
              onDragStart = { offset -> previewIndex = indexForY(offset.y) },
              onVerticalDrag = { change, _ ->
                change.consume()
                previewIndex = indexForY(change.position.y)
              },
              onDragEnd = {
                if (previewIndex in turns.indices) onJump(turns[previewIndex])
                previewIndex = -1
              },
              onDragCancel = { previewIndex = -1 },
            )
          }
          .padding(vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
      horizontalAlignment = Alignment.Start,
    ) {
      turns.forEachIndexed { idx, turn ->
        val selected = idx == previewIndex || (previewIndex < 0 && turn.number == activeTurnNumber)
        val dashWidth =
          if (selected) 11.dp
          else (4f + turn.weight * 4.5f).dp
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          Box(
            Modifier.width(dashWidth)
              .height(if (selected) 2.5.dp else 1.5.dp)
              .background(
                when {
                  selected -> scheme.onSurface
                  turn.highlighted -> HighlightAmber.copy(alpha = .85f)
                  else -> scheme.onSurfaceVariant.copy(alpha = .28f)
                },
                RoundedCornerShape(2.dp),
              )
          )
          if (turn.highlighted) {
            Box(
              Modifier.size(3.5.dp).background(HighlightAmber, CircleShape)
            )
          }
        }
      }
    }

    AnimatedVisibility(
      visible = previewIndex in turns.indices,
      enter = fadeIn(),
      exit = fadeOut(),
    ) {
      val preview = turns.getOrNull(previewIndex)
      if (preview != null) {
        Surface(
          color = scheme.surface.copy(alpha = .96f),
          shape = RoundedCornerShape(14.dp),
          shadowElevation = 3.dp,
          border = BorderStroke(0.8.dp, scheme.outlineVariant.copy(alpha = .65f)),
          modifier = Modifier.widthIn(max = 220.dp),
        ) {
          Column(
            Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Text(
                "第 ${preview.number} 轮",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
              )
              if (preview.highlighted) {
                Text(
                  "★ 已高亮",
                  style = MaterialTheme.typography.labelSmall,
                  color = HighlightAmber,
                )
              }
            }
            Text(
              preview.promptPreview,
              style = MaterialTheme.typography.bodySmall,
              color = scheme.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    }
  }
}

@Composable
internal fun StickyPromptAnchor(
  turns: List<ThreadTurn>,
  activeTurn: ThreadTurn?,
  visible: Boolean,
  onJump: (ThreadTurn) -> Unit,
  modifier: Modifier = Modifier,
) {
  val scheme = MaterialTheme.colorScheme
  AnimatedVisibility(
    visible = visible && activeTurn != null,
    enter = fadeIn(),
    exit = fadeOut(),
    modifier = modifier.padding(top = 6.dp, start = 28.dp, end = 28.dp),
  ) {
    val turn = activeTurn ?: return@AnimatedVisibility
    Surface(
      color = scheme.surfaceContainerLow.copy(alpha = .82f),
      shape = RoundedCornerShape(999.dp),
      border = BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = .45f)),
      modifier =
        Modifier.widthIn(max = 260.dp)
          .clickable(role = Role.Button) { onJump(turn) }
          .testTag("sticky-prompt-anchor"),
    ) {
      Row(
        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Text(
          turn.number.toString().padStart(2, '0'),
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.SemiBold,
          color = if (turn.highlighted) HighlightAmber else scheme.onSurfaceVariant.copy(alpha = .78f),
        )
        Text(
          turn.promptPreview,
          style = MaterialTheme.typography.labelSmall,
          color = scheme.onSurface.copy(alpha = .82f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
internal fun SessionArtifactsPill(
  summary: SessionArtifactsSummary,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (!summary.any) return
  val scheme = MaterialTheme.colorScheme
  val hasPending = summary.pendingPatchCount > 0
  Surface(
    color = if (hasPending) scheme.primaryContainer.copy(alpha = .45f) else scheme.surface.copy(alpha = .95f),
    shape = RoundedCornerShape(999.dp),
    border =
      BorderStroke(
        0.7.dp,
        if (hasPending) scheme.primary.copy(alpha = .55f) else scheme.outlineVariant.copy(alpha = .65f),
      ),
    modifier =
      modifier
        .clickable(role = Role.Button, onClick = onClick)
        .testTag("session-artifacts-pill"),
  ) {
    Row(
      Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Text(
        "本会话：${summary.label()} ↗",
        style = MaterialTheme.typography.labelSmall,
        color = if (hasPending) scheme.primary else scheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
internal fun ThreadIndexDialog(
  turns: List<ThreadTurn>,
  patches: List<dev.andcode.workbench.data.Rows.Patch>,
  onJumpTurn: (ThreadTurn) -> Unit,
  onReviewPatch: (String) -> Unit,
  onDismiss: () -> Unit,
  initialFilter: String = if (patches.isNotEmpty()) "patches" else "all",
) {
  val scheme = MaterialTheme.colorScheme
  var filter by remember(initialFilter) { mutableStateOf(initialFilter) }
  val orderedPatches =
    remember(patches) {
      patches.sortedBy { it.status != "PENDING" }
    }
  val filtered =
    remember(turns, filter) {
      when (filter) {
        "highlight" -> turns.filter { it.highlighted }
        "code" -> turns.filter { it.hasCode }
        else -> turns
      }
    }
  Dialog(onDismissRequest = onDismiss) {
    HighRefreshDialogWindow()
    Surface(
      shape = RoundedCornerShape(22.dp),
      color = scheme.surface,
      border = BorderStroke(0.8.dp, scheme.outlineVariant.copy(alpha = .6f)),
      modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp).testTag("thread-index-dialog"),
    ) {
      Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Text("对话索引与产物", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
          TextButton(onClick = onDismiss) { Text("关闭") }
        }
        Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          listOf(
            "all" to "全部 ${turns.size}",
            "highlight" to "★ 高亮 ${turns.count { it.highlighted }}",
            "code" to "</> 代码 ${turns.count { it.hasCode }}",
            "patches" to "变更 ${patches.size}",
          ).forEach { (key, label) ->
            val selected = filter == key
            Surface(
              color = if (selected) scheme.onSurface else scheme.surfaceContainerLow,
              shape = RoundedCornerShape(999.dp),
              modifier = Modifier.testTag("thread-index-tab-$key").clickable { filter = key },
            ) {
              Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) scheme.surface else scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
              )
            }
          }
        }
        if (filter == "patches") {
          if (orderedPatches.isEmpty()) {
            Text(
              "当前会话暂无文件变更",
              style = MaterialTheme.typography.bodySmall,
              color = scheme.onSurfaceVariant,
              modifier = Modifier.padding(vertical = 18.dp),
            )
          } else {
            val pendingCount = orderedPatches.count { it.status == "PENDING" }
            if (pendingCount > 0) {
              Text(
                "$pendingCount 项待审查 · 点击查看 Diff",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.primary,
                modifier = Modifier.padding(horizontal = 4.dp),
              )
            }
            LazyColumn(
              modifier = Modifier.testTag("thread-index-patches"),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              items(orderedPatches, key = { it.id }) { patch ->
                Surface(
                  color = scheme.surfaceContainerLow,
                  shape = RoundedCornerShape(12.dp),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  ChangeShortcut(patch) { patchId ->
                    onDismiss()
                    onReviewPatch(patchId)
                  }
                }
              }
            }
          }
        } else if (filtered.isEmpty()) {
          Text(
            "暂无匹配记录",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 18.dp),
          )
        } else {
          LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(filtered, key = { it.userEventId }) { turn ->
              Surface(
                color = scheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                modifier =
                  Modifier.fillMaxWidth().clickable {
                    onDismiss()
                    onJumpTurn(turn)
                  },
              ) {
                Row(
                  Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Text(
                    "#${turn.number}",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (turn.highlighted) HighlightAmber else scheme.onSurfaceVariant,
                  )
                  Text(
                    turn.promptPreview,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                  )
                  if (turn.highlighted) {
                    Text("★", color = HighlightAmber, style = MaterialTheme.typography.labelMedium)
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}
