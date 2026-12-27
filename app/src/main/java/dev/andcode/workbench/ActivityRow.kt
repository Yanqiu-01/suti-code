package dev.andcode.workbench

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.andcode.workbench.data.Rows

@Composable
internal fun DisclosureArrow(open: Boolean, nested: Boolean = false) {
  val angle by animateFloatAsState(
    targetValue = if (!open) 0f else if (nested) 90f else 180f,
    animationSpec = tween(if (open) 165 else 120),
    label = "disclosure-arrow",
  )
  Glyph(
    if (nested) "forward" else "down",
    Modifier.size(if (nested) 14.dp else 16.dp).graphicsLayer { rotationZ = angle },
  )
}

@Composable
internal fun ToolGroup(
  group: TranscriptItem.Activity,
  streams: ReplyStreams? = null,
  durationMs: Long = 0L,
  onStopSubagent: (String) -> Unit = {},
  onDisclosureChange: (Boolean) -> Unit = {},
  onStepCollapse: () -> Unit = {},
  liveRuntime: RuntimeStatus? = null,
  priorTokens: Map<String, TokenAccum> = emptyMap(),
  loadEventDetail: (suspend (Rows.Event) -> String)? = null,
  problems: List<String> = emptyList(),
) {
  val scheme = MaterialTheme.colorScheme
  var openedAt by remember(group.key) { mutableStateOf<String?>(null) }
  val open = disclosureOpen(openedAt, group.epoch)
  val hasLiveWork = group.active != null || group.liveSubagents > 0
  val displayedSummary = rememberStableActivitySummary(group.summary, hasLiveWork, group.key)
  val tick by rememberWorkTick(hasLiveWork && liveRuntime?.active == true)
  val liveElapsed = if (hasLiveWork && liveRuntime?.active == true) liveRuntime.workMillis(tick) else 0L
  Column(Modifier.fillMaxWidth().testTag("activity")) {
    Row(
      Modifier.widthIn(max = 248.dp)
        .then(if (hasLiveWork) Modifier.testTag("activity-shimmer-${group.key}") else Modifier)
        .padding(horizontal = 2.dp)
        .clickable(role = Role.Button, onClickLabel = if (open) "收起工具记录" else "展开工具记录") {
          val next = toggleDisclosure(openedAt, group.epoch)
          val nextOpen = disclosureOpen(next, group.epoch)
          openedAt = next
          onDisclosureChange(nextOpen)
        }
        .testTag("activity-disclosure-${group.key}")
        .semantics { stateDescription = if (open) "已展开" else "已折叠" }
        .heightIn(min = 32.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
        if (hasLiveWork) {
          Box(
            Modifier.size(6.dp)
              .background(HighlightAmber, CircleShape)
              .testTag("activity-live-indicator-${group.key}")
          )
        } else {
          Glyph("activity", Modifier.size(16.dp))
        }
      }
      Text(
        displayedSummary,
        Modifier.weight(1f, fill = false).testTag("activity-summary-${group.key}"),
        style = MaterialTheme.typography.labelMedium,
        color = if (hasLiveWork) scheme.onSurface.copy(alpha = 0.90f) else scheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (hasLiveWork && liveElapsed >= MIN_VISIBLE_DURATION_MS)
        Text(
          formatWorkDuration(liveElapsed),
          color = scheme.onSurfaceVariant.copy(alpha = 0.76f),
          style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
          maxLines = 1,
          modifier = Modifier.testTag("activity-live-duration-${group.key}"),
        )
      else if (!hasLiveWork && durationMs >= MIN_VISIBLE_DURATION_MS)
        Text(
          formatWorkDuration(durationMs),
          color = scheme.onSurfaceVariant.copy(alpha = 0.72f),
          style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
          maxLines = 1,
          modifier = Modifier.testTag("activity-duration-${group.key}"),
        )
      if (group.steps.any { it.status == "WAITING_APPROVAL" })
        Text("待审批", color = scheme.primary, style = MaterialTheme.typography.labelSmall)
      if (group.failed > 0)
        Text(
          "${group.failed} 失败",
          color = scheme.error,
          style = MaterialTheme.typography.labelSmall,
        )
      if (group.stopped > 0)
        Text(
          "${group.stopped} 项未完成",
          color = scheme.onSurfaceVariant,
          style = MaterialTheme.typography.labelSmall,
        )
      DisclosureArrow(open)
    }
    val failureDetails = problems
    if (!open && problems.any { it.startsWith("未写入工作目录：") }) {
      Text("有产物未写入工作目录，展开查看", Modifier.testTag("activity-unsaved-outputs"),
        style = MaterialTheme.typography.bodySmall, color = scheme.error)
    }
    AnimatedVisibility(
      visible = open,
      enter = expandVertically(tween(190), expandFrom = Alignment.Top) + fadeIn(tween(130)),
      exit = shrinkVertically(tween(145), shrinkTowards = Alignment.Top) + fadeOut(tween(100)),
      label = "activity-disclosure",
    ) {
      Column(
        Modifier.fillMaxWidth()
          .padding(start = 6.dp, end = 2.dp, top = 2.dp, bottom = 4.dp)
          .background(scheme.surfaceContainerLow, RoundedCornerShape(14.dp))
          .border(BorderStroke(0.6.dp, scheme.outlineVariant.copy(alpha = .5f)), RoundedCornerShape(14.dp))
          .padding(horizontal = 10.dp, vertical = 6.dp)
      ) {
        Text("执行过程", Modifier.testTag("activity-section-label"),
          style = MaterialTheme.typography.labelSmall, color = scheme.tertiary)
        failureDetails.forEach { problem ->
          ChatSelection {
            Text(
              problem,
              Modifier.padding(bottom = 6.dp).testTag("activity-error-summary"),
              style = MaterialTheme.typography.bodySmall,
              color = scheme.error,
            )
          }
        }
        val blocks = remember(group.steps) { progressBlocks(group.steps) }
        blocks.forEach { block ->
          key(block.key) {
            block.lead?.let { lead ->
              if (hasActivityProse(lead.detail, block.tools)) ChatSelection {
                MarkdownContent(lead.detail.trim(), Modifier.fillMaxWidth().testTag("activity-prose"))
              }
              StepProgress(lead, streams, priorTokens[lead.id] ?: TokenAccum())
            }
            val rows = remember(block.tools) { toolRows(block.tools) }
            rows.forEachIndexed { idx, row ->
              key(row.first.id) {
                val grouped = row.members.size > 1
                var expanded by remember(group.epoch) { mutableStateOf(false) }
                if (grouped) {
                  val phases = row.members.map(group::effectiveStatus)
                  val failures = phases.count { it == "FAILED" || it == "TIMED_OUT" }
                  val status = when {
                    failures > 0 -> "$failures 失败"
                    "WAITING_APPROVAL" in phases -> "待审批"
                    "RUNNING" in phases || "QUEUED" in phases -> "进行中"
                    "INTERRUPTED" in phases || "CANCELLED" in phases -> "未完成"
                    else -> ""
                  }
                  Row(
                    Modifier.fillMaxWidth().testTag("activity-tool-group-${row.first.id}")
                      .clickable(role = Role.Button) {
                        expanded = !expanded
                        if (!expanded) onStepCollapse()
                      }
                      .semantics { stateDescription = if (expanded) "已展开" else "已折叠" }
                      .heightIn(min = 42.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    Text(row.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.labelSmall,
                      color = if (failures > 0) scheme.error else scheme.onSurfaceVariant)
                    DisclosureArrow(expanded, nested = true)
                  }
                }
                if (!grouped || expanded) row.members.forEachIndexed { memberIndex, event ->
                  key(event.id) {
                    Step(event, group.effectiveStatus(event), group.epoch, streams,
                      isFirst = if (grouped) memberIndex == 0 else idx == 0,
                      isLast = if (grouped) memberIndex == row.members.lastIndex else idx == rows.lastIndex,
                      onStopSubagent = onStopSubagent, onStepCollapse = onStepCollapse,
                      loadEventDetail = loadEventDetail)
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

@Composable
private fun Step(
  e: Rows.Event,
  phase: String,
  epoch: String,
  streams: ReplyStreams?,
  isFirst: Boolean = false,
  isLast: Boolean = false,
  onStopSubagent: (String) -> Unit = {},
  onStepCollapse: () -> Unit = {},
  loadEventDetail: (suspend (Rows.Event) -> String)? = null,
) {
  var openedAt by remember(e.id) { mutableStateOf<String?>(null) }
  val token = "$epoch:${e.status}"
  val open = disclosureOpen(openedAt, token)
  val scheme = MaterialTheme.colorScheme
  val runningStep = phase == "RUNNING" || phase == "QUEUED"
  val failedStep = phase == "FAILED" || phase == "TIMED_OUT"
  val subagentStream = remember(streams,e.id,phase) {
    if(e.kind=="subagent" && runningStep && e.status=="RUNNING") streams?.observe(e.id) else null
  }
  val subagentLive = if(subagentStream!=null) {
    val latest by subagentStream.collectAsStateWithLifecycle()
    latest.orEmpty()
  } else ""
  val subagentPreview = when {
    e.kind != "subagent" -> ""
    runningStep -> subagentLive.takeLast(280).trim().ifBlank { e.detail.takeLast(280).trim() }
    e.detailLoaded || loadEventDetail == null -> e.detail.takeLast(280).trim()
    else -> key(e.id, e.detailVersion) {
      produceState("") { value = loadEventDetail(e).takeLast(280).trim() }.value
    }
  }
  val nodeColor =
    when {
      failedStep -> scheme.error
      runningStep -> androidx.compose.ui.graphics.Color(0xFFC4843E)
      else -> scheme.onSurfaceVariant.copy(alpha = .75f)
    }
  val lineColor = scheme.outlineVariant.copy(alpha = .65f)
  val dotBg = scheme.surfaceContainerLow
  Column(
    Modifier.fillMaxWidth()
      .drawBehind {
        val railX = 9.dp.toPx()
        val nodeY = 21.dp.toPx()
        val lineWidth = 1.dp.toPx()
        if (!isFirst) {
          drawLine(lineColor, Offset(railX, 0f), Offset(railX, nodeY), strokeWidth = lineWidth)
        }
        if (!isLast || open) {
          drawLine(lineColor, Offset(railX, nodeY), Offset(railX, size.height), strokeWidth = lineWidth)
        }
        if (runningStep) {
          drawCircle(nodeColor.copy(alpha = .24f), radius = 5.dp.toPx(), center = Offset(railX, nodeY))
          drawCircle(nodeColor, radius = 2.5.dp.toPx(), center = Offset(railX, nodeY))
        } else {
          drawCircle(
            if (open || failedStep) nodeColor else dotBg,
            radius = 3.5.dp.toPx(),
            center = Offset(railX, nodeY),
          )
          drawCircle(
            nodeColor,
            radius = 3.5.dp.toPx(),
            center = Offset(railX, nodeY),
            style = Stroke(width = 1.2.dp.toPx()),
          )
        }
      }
      .padding(start = 24.dp)
  ) {
      Row(
        Modifier.fillMaxWidth()
          .clickable(role = Role.Button) {
            val next = toggleDisclosure(openedAt, token)
            val nextOpen = disclosureOpen(next, token)
            openedAt = next
            if (!nextOpen) onStepCollapse()
          }
          .semantics { stateDescription = if (open) "已展开" else "已折叠" }
          .heightIn(min = 42.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Column(Modifier.weight(1f)) {
          Text(
            if (e.kind in setOf("assistant_step", "assistant")) "过程说明" else e.title.trimEnd(' ', '·'),
            style = MaterialTheme.typography.bodySmall,
            color = if (open) scheme.onSurface else scheme.onSurface.copy(alpha = .88f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
          if (e.kind == "subagent") {
            Text("只读", style = MaterialTheme.typography.labelSmall, color = scheme.secondary)
            if(runningStep && e.kind=="subagent") StepProgress(e,streams)
 if (!open && subagentPreview.isNotBlank()) {
  Text(
   subagentPreview,
   style = MaterialTheme.typography.labelSmall,
   color = if(subagentLive.isNotBlank()) scheme.onSurfaceVariant else scheme.secondary,
   maxLines = 2,
   overflow = TextOverflow.Ellipsis,
   modifier = Modifier.padding(top = 2.dp).testTag("subagent-live-preview-${e.id}"),
  )
 }
}
        }
        if (e.kind == "subagent" && runningStep) {
          TextButton(
            onClick = { onStopSubagent(e.id) },
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            modifier = Modifier.height(26.dp).testTag("stop-step-subagent-${e.id}"),
          ) {
            Text("停止", style = MaterialTheme.typography.labelSmall, color = scheme.error)
          }
        }
        Text(
          if (e.kind == "propose_patch" && e.status == "WAITING_APPROVAL") "已提出"
          else stateLabel(phase),
          style = MaterialTheme.typography.labelSmall,
          color = if (failedStep) scheme.error else scheme.onSurfaceVariant,
        )
        DisclosureArrow(open, nested = true)
      }
      if (e.kind == "subagent" && (e.detail.isNotBlank() || e.detailBytes > 0 || subagentLive.isNotBlank())) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
          TextButton(
            onClick = { openedAt = toggleDisclosure(openedAt, token) },
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            modifier = Modifier.heightIn(min = 28.dp).testTag("subagent-report-toggle-${e.id}"),
          ) { Text(if (open) "收起全文" else "展开全文", style = MaterialTheme.typography.labelSmall) }
        }
      }
      AnimatedVisibility(
        visible = open,
        enter = expandVertically(tween(165), expandFrom = Alignment.Top) + fadeIn(tween(120)),
        exit = shrinkVertically(tween(120), shrinkTowards = Alignment.Top) + fadeOut(tween(90)),
        label = "tool-output-disclosure",
      ) {
        Surface(
          color = scheme.surfaceContainer,
          shape = RoundedCornerShape(10.dp),
          border = BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = .5f)),
          modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("tool-output"),
        ) {
          val stream =
            remember(streams, e.id, phase) {
              if (phase == "RUNNING") streams?.observe(e.id) else null
            }
          val needsLazyDetail = stream == null && !e.detailLoaded && loadEventDetail != null
          val loadedDetail by
            produceState<String?>(if (needsLazyDetail) null else e.detail, e.id, e.detailVersion, e.mergedIds, needsLazyDetail) {
              val loader = loadEventDetail
              value = if (needsLazyDetail && loader != null) loader(e) else e.detail
            }
          val detail =
            if (stream != null) {
              val live by stream.collectAsStateWithLifecycle()
              live ?: e.detail
            } else loadedDetail.orEmpty()
          val detailLoading = needsLazyDetail && loadedDetail == null
          val chunks = remember(detail) { toolPages(detail) }
          Column(Modifier.fillMaxWidth().padding(10.dp)) {
            ChatSelection {
              androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp).testTag("tool-output-pages-${e.id}")) {
                items(chunks.size) { index ->
                  val text = chunks[index].ifEmpty {
                    when {
                      detailLoading -> "正在加载输出…"
                      phase == "RUNNING" -> "等待工具返回…"
                      else -> "无文本输出"
                    }
                  }
                  Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = AndCodeMonoFont))
                }
              }
            }
          }
        }
      }
  }
}
