package dev.andcode.workbench

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.andcode.workbench.data.Rows

@Composable
internal fun SubagentTopPill(
  subagents: List<Rows.Event>,
  taskRunning: Boolean = true,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (subagents.isEmpty()) return
  val scheme = MaterialTheme.colorScheme
  val activeCount =
    if (taskRunning) subagents.count { it.status == "RUNNING" || it.status == "QUEUED" } else 0
  val running = activeCount > 0
  Surface(
    color = if (running) HighlightAmber.copy(alpha = .14f) else scheme.surfaceContainerLow,
    shape = RoundedCornerShape(999.dp),
    border =
      BorderStroke(
        0.7.dp,
        if (running) HighlightAmber.copy(alpha = .45f) else scheme.outlineVariant.copy(alpha = .6f),
      ),
    modifier = modifier.clickable(role = Role.Button, onClick = onClick).testTag("top-subagents-pill"),
  ) {
    Row(
      Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      Box(
        Modifier.size(6.dp)
          .background(
            if (running) HighlightAmber else scheme.onSurfaceVariant.copy(alpha = .55f),
            CircleShape,
          )
      )
      Text(
        if (running) "子组 $activeCount/${subagents.size}" else "子组 ${subagents.size}",
        style = MaterialTheme.typography.labelSmall,
        fontWeight = if (running) FontWeight.SemiBold else FontWeight.Medium,
        color = if (running) HighlightAmber else scheme.onSurfaceVariant,
        maxLines = 1,
      )
    }
  }
}

@Composable
internal fun SubagentSidePanel(
  visible: Boolean,
  subagents: List<Rows.Event>,
  taskRunning: Boolean = true,
  durations: Map<String, Long> = emptyMap(),
  streams: ReplyStreams?,
  subagentModelSummary: String = "",
  onConfigureModel: (() -> Unit)? = null,
  onCopy: (String) -> Unit,
  onStopSubagent: (String) -> Unit = {},
  onStopAllSubagents: () -> Unit = {},
  onDismiss: () -> Unit,
  loadEventDetail: (suspend (Rows.Event) -> String)? = null,
) {
  BackHandler(enabled = visible, onBack = onDismiss)
  val scheme = MaterialTheme.colorScheme
  Box(Modifier.fillMaxSize()) {
    AnimatedVisibility(
      visible = visible,
      enter = fadeIn(tween(180)),
      exit = fadeOut(tween(150)),
    ) {
      Box(
        Modifier.fillMaxSize()
          .background(Color.Black.copy(alpha = .28f))
          .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onDismiss,
          )
      )
    }

    AnimatedVisibility(
      visible = visible,
      enter = slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it },
      exit = slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { it },
      modifier = Modifier.align(Alignment.CenterEnd),
    ) {
      val ordered = remember(subagents) { subagents.asReversed() }
      val runningCount = remember(subagents, taskRunning) {
        if (taskRunning) subagents.count { it.status == "RUNNING" || it.status == "QUEUED" } else 0
      }
      val tick = rememberWorkTick(visible && runningCount > 0)
      val doneCount = remember(subagents) { subagents.count { it.status == "COMPLETED" } }
      val failCount = remember(subagents) { subagents.count { it.status == "FAILED" } }

      Surface(
        color = scheme.surface,
        shadowElevation = 6.dp,
        modifier =
          Modifier.fillMaxHeight()
            .widthIn(min = 280.dp, max = 336.dp)
            .fillMaxWidth(0.84f)
            .testTag("subagent-side-panel"),
      ) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
          Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                "子组进度",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
              )
                      val summary =
                buildList {
                    if (runningCount > 0) add("$runningCount 运行中")
                    if (doneCount > 0) add("$doneCount 已完成")
                    if (failCount > 0) add("$failCount 失败")
                  }
                  .joinToString(" · ")
                  .ifBlank { "共 ${subagents.size} 个子任务" }
              Text(
                summary,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
              )
            }
            if (runningCount > 0) {
              TextButton(
                onClick = onStopAllSubagents,
                modifier = Modifier.testTag("stop-all-subagents"),
              ) {
                Text("停止子组", color = scheme.error)
              }
            }
            TextButton(onClick = onDismiss) { Text("收起") }
          }
          HorizontalDivider(color = scheme.outlineVariant.copy(alpha = .5f), thickness = 0.5.dp)
          if (subagentModelSummary.isNotBlank() || onConfigureModel != null) {
            Row(
              Modifier.fillMaxWidth()
                .background(scheme.surfaceContainerLow.copy(alpha = .65f))
                .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                "子组模型：${subagentModelSummary.ifBlank { "跟随主对话" }}",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).testTag("subagent-panel-model-summary"),
              )
              if (onConfigureModel != null) {
                TextButton(
                  onClick = onConfigureModel,
                  contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                  modifier = Modifier.height(28.dp).testTag("subagent-panel-configure-model"),
                ) {
                  Text("设置", style = MaterialTheme.typography.labelSmall)
                }
              }
            }
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = .4f), thickness = 0.5.dp)
          }

          if (ordered.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
              Text(
                "当前会话尚未派出子智能体",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
              )
            }
          } else {
            LazyColumn(
              Modifier.fillMaxSize(),
              contentPadding = PaddingValues(12.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              items(ordered, key = { it.id }) { event ->
                SubagentCard(
                  event = event,
                  taskRunning = taskRunning,
                  durations = durations,
                  tick = tick,
                  streams = streams,
                  onCopy = onCopy,
                  onStop = { onStopSubagent(event.id) },
                  loadEventDetail = loadEventDetail,
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SubagentCard(
  event: Rows.Event,
  taskRunning: Boolean,
  durations: Map<String, Long>,
  tick: State<Long>,
  streams: ReplyStreams?,
  onCopy: (String) -> Unit,
  onStop: () -> Unit,
  loadEventDetail: (suspend (Rows.Event) -> String)? = null,
) {
  val scheme = MaterialTheme.colorScheme
  val effectiveStatus =
    if (!taskRunning && event.status in setOf("RUNNING", "QUEUED")) "INTERRUPTED" else event.status
  val isRunning = effectiveStatus == "RUNNING"
  val isQueued = effectiveStatus == "QUEUED"
  val isFailed = effectiveStatus == "FAILED"
  val isDone = effectiveStatus == "COMPLETED"
  var expanded by remember(event.id) { mutableStateOf(isRunning || isQueued) }
  val elapsedMs = if (isRunning || isQueued) {
    // Read the shared ticker only for live rows, never recompose completed reports every second.
    val offset = remember(event.id, event.created) {
      System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()
    }
    subagentDurationMs(event, taskRunning, durations, tick.value + offset)
  } else subagentDurationMs(event, taskRunning, durations, 0L)

  val stream =
    remember(streams, event.id, event.status, taskRunning) {
      if (isRunning) streams?.observe(event.id) else null
    }
  val liveText =
    if (stream != null) {
      val live by stream.collectAsStateWithLifecycle()
      live ?: event.detail
    } else event.detail

  val title =
    event.title
      .removePrefix("子智能体 · ")
      .removePrefix("子智能体·")
      .trim()
      .ifBlank { "子任务" }
  val statusText =
    when (effectiveStatus) {
      "RUNNING" -> "运行中"
      "QUEUED" -> "排队中"
      "COMPLETED" -> "已完成"
      "FAILED" -> "失败"
      "CANCELLED" -> "已停止"
      else -> stateLabel(effectiveStatus)
    }
  val dotColor =
    when {
      isRunning -> HighlightAmber
      isFailed -> scheme.error
      isDone -> scheme.onSurface
      else -> scheme.onSurfaceVariant.copy(alpha = .45f)
    }

  Surface(
    color = scheme.surfaceContainerLow,
    shape = RoundedCornerShape(14.dp),
    border =
      BorderStroke(
        0.7.dp,
        if (isRunning) HighlightAmber.copy(alpha = .45f) else scheme.outlineVariant.copy(alpha = .55f),
      ),
    modifier = Modifier.fillMaxWidth().testTag("subagent-card-${event.id}"),
  ) {
    Column(Modifier.fillMaxWidth()) {
      Row(
        Modifier.fillMaxWidth()
          .clickable(role = Role.Button) { expanded = !expanded }
          .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Box(Modifier.size(10.dp), contentAlignment = Alignment.Center) {
          if (isRunning) {
            Box(Modifier.size(10.dp).background(dotColor.copy(alpha = .24f), CircleShape))
            Box(Modifier.size(5.dp).background(dotColor, CircleShape))
          } else {
            Box(Modifier.size(6.5.dp).background(dotColor, CircleShape))
          }
        }
        Text(
          title,
          modifier = Modifier.weight(1f),
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.Medium,
          color = scheme.onSurface,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        if (isRunning || isQueued) {
          TextButton(
            onClick = onStop,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            modifier = Modifier.height(26.dp).testTag("stop-subagent-${event.id}"),
          ) {
            Text("停止", style = MaterialTheme.typography.labelSmall, color = scheme.error)
          }
        }
        if (elapsedMs >= MIN_VISIBLE_DURATION_MS) {
          Text(
            formatClockDuration(elapsedMs),
            maxLines = 1,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = scheme.onSurfaceVariant.copy(alpha = 0.72f),
          )
        }
        Text(
          statusText,
          style = MaterialTheme.typography.labelSmall,
          color =
            when {
              isRunning -> HighlightAmber
              isFailed -> scheme.error
              else -> scheme.onSurfaceVariant
            },
        )
      }

      if (isRunning) {
        StepProgress(event, streams)
        LinearProgressIndicator(
          modifier = Modifier.fillMaxWidth().height(1.8.dp),
          color = HighlightAmber,
          trackColor = scheme.outlineVariant.copy(alpha = .25f),
        )
      }

      if (!expanded && (liveText.isNotBlank() || (!event.detailLoaded && event.detailBytes > 0))) {
        Column(
          Modifier.fillMaxWidth()
            .clickable(role = Role.Button) { expanded = true }
            .padding(start = 30.dp, end = 12.dp, bottom = 6.dp),
        ) {
          Text(
            liveText.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
              .ifBlank { "报告已归档，展开按需加载全文" },
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(
              onClick = { expanded = true },
              contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
              modifier = Modifier.heightIn(min = 26.dp).testTag("subagent-panel-toggle-${event.id}"),
            ) {
              Text("展开全文", style = MaterialTheme.typography.labelSmall)
            }
          }
        }
      }

      if (expanded) {
        val needsLazyDetail = stream == null && !event.detailLoaded && loadEventDetail != null
        val loadedDetail by
          produceState<String?>(if (needsLazyDetail) null else liveText, event.id, event.detailVersion, needsLazyDetail) {
            val loader = loadEventDetail
            value = if (needsLazyDetail && loader != null) loader(event) else liveText
          }
        val effectiveText = if (stream != null) liveText else loadedDetail.orEmpty()
        val detailLoading = needsLazyDetail && loadedDetail == null
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = .35f), thickness = 0.5.dp)
        Column(
          Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          val body =
            effectiveText.ifBlank {
              when {
                detailLoading -> "正在加载报告…"
                isQueued -> "等待空闲并发槽位…"
                else -> "正在执行…"
              }
            }
          val chunks = remember(body) { messagePages(body) }
          ChatSelection {
            LazyColumn(
              Modifier.fillMaxWidth().heightIn(max = 320.dp).testTag("subagent-panel-pages-${event.id}"),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              items(chunks.size) { index ->
                val part = chunks[index]
                Text(
                  if (index > 0) part.removePrefix("\n") else part,
                  style = MaterialTheme.typography.bodySmall,
                  color = if (isFailed) scheme.error else scheme.onSurface.copy(alpha = .9f),
                )
              }
            }
          }
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(
              onClick = { expanded = false },
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
              modifier = Modifier.height(28.dp).testTag("subagent-panel-toggle-${event.id}"),
            ) {
              Text("收起全文", style = MaterialTheme.typography.labelSmall)
            }
            if (effectiveText.isNotBlank() && !isRunning && !isQueued) {
              TextButton(
                onClick = { onCopy(effectiveText) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(28.dp),
              ) {
                Text("复制结论", style = MaterialTheme.typography.labelSmall)
              }
            }
          }
        }
      }
    }
  }
}
