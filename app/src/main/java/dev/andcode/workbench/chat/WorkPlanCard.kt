package dev.andcode.workbench

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.andcode.core.GoalStep

internal data class PlanFocus(val label: String, val step: GoalStep? = null) {
  val text = if (step == null) label else "$label · ${step.title}"
}

/** Use the same milestone for the summary and the initial scroll position. */
internal fun planFocus(steps: List<GoalStep>, live: Boolean, state: String): PlanFocus {
  val blocked = steps.firstOrNull { it.status == "blocked" }
  val current = steps.firstOrNull { it.status == "in_progress" }
  val next = steps.firstOrNull { it.status == "pending" }
  return when {
    !live && state in setOf("CANCELLED", "INTERRUPTED", "FAILED") ->
      PlanFocus(stateLabel(state), current ?: blocked ?: next)
    live && current != null -> PlanFocus("正在做", current)
    blocked != null -> PlanFocus("受阻", blocked)
    !live && state == "WAITING_APPROVAL" -> PlanFocus("等待审查")
    current != null -> PlanFocus("待继续", current)
    next != null -> PlanFocus("下一步", next)
    else -> PlanFocus("计划已完成")
  }
}

@Composable
internal fun TargetGoalCard(
  goal: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  steps: List<GoalStep> = emptyList(),
  live: Boolean = false,
  state: String = "",
  detailHeight: Dp = 180.dp,
  pinned: Boolean = true,
  onExpandedChange: (Boolean) -> Unit = {},
) {
  val target = goal.isNotBlank()
  val tag = if (target) "target-goal-card" else "work-plan"
  val hasPlan = steps.isNotEmpty()
  if (!target && !hasPlan) return
  var expanded by remember(goal, hasPlan) { mutableStateOf(false) }
  if (pinned) BackHandler(enabled = expanded && LocalPaneBackEnabled.current) {
    expanded = false
    onExpandedChange(false)
  }
  val c = MaterialTheme.colorScheme
  val done = steps.count { it.status == "completed" }
  val heading = when {
    !hasPlan -> "目标推进中"
    target -> "目标步骤 $done / ${steps.size}"
    else -> "工作计划  $done / ${steps.size}"
  }
  val focus = if (hasPlan) planFocus(steps, live, state) else PlanFocus(goal)
  val urgent = focus.step?.status == "blocked" || (!live && state == "FAILED")
  val ink = if (urgent) c.error else c.primary
  val toggle = {
    if (hasPlan) {
      val next = !expanded
      expanded = next
      onExpandedChange(next)
    } else onClick()
  }
  Surface(
    modifier = modifier.fillMaxWidth().testTag(tag).clickable(
      role = Role.Button,
      onClickLabel = if (!hasPlan) "调整目标" else if (expanded) "收起计划" else "展开计划",
      onClick = toggle,
    ).semantics {
      if (hasPlan) stateDescription = "已完成 $done 步，共 ${steps.size} 步，" + if (expanded) "已展开" else "已收起"
    },
    shape = InkLayout.panel,
    color = c.surface,
    border = BorderStroke(1.dp, c.outlineVariant.copy(alpha = .65f)),
  ) {
    Column {
      Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Glyph(if (target) "target" else "activity", Modifier.size(17.dp), ink)
        Column(Modifier.weight(1f).padding(vertical = 5.dp)) {
          Text(
            heading, Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelLarge,
            color = c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
          )
          Text(
            focus.text, Modifier.fillMaxWidth().testTag("plan-focus"),
            style = MaterialTheme.typography.bodySmall,
            color = if (urgent || live) ink else c.onSurfaceVariant,
            maxLines = if (hasPlan) 1 else 2, overflow = TextOverflow.Ellipsis,
          )
        }
        if (target) TextButton(
          onClick = onClick, modifier = Modifier.heightIn(min = 40.dp).testTag("target-edit"),
          contentPadding = PaddingValues(horizontal = 4.dp),
        ) { Text("调整", style = MaterialTheme.typography.labelMedium) }
        if (hasPlan) DisclosureArrow(expanded)
      }
      if (hasPlan) {
        Row(
          Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
            .testTag("plan-progress").semantics {
              progressBarRangeInfo = ProgressBarRangeInfo(done.toFloat(), 0f..steps.size.toFloat())
            },
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          steps.forEach { step ->
            val paper by animateColorAsState(
              when (step.status) {
                "completed" -> c.primary
                "blocked" -> c.error
                "in_progress" -> if (live) c.primary.copy(alpha = .46f) else c.outlineVariant
                else -> c.outlineVariant.copy(alpha = .48f)
              },
              tween(180), label = "plan-segment",
            )
            Spacer(Modifier.weight(1f).height(3.dp).background(paper, CircleShape))
          }
        }
        AnimatedVisibility(
          visible = expanded,
          enter = expandVertically(tween(180), expandFrom = Alignment.Top) + fadeIn(tween(130)),
          exit = shrinkVertically(tween(135), shrinkTowards = Alignment.Top) + fadeOut(tween(95)),
          label = "plan-disclosure",
        ) {
          // Position once on opening; a later receipt must not pull the reader away.
          val first = focus.step?.let { steps.indexOf(it) + (if (target) 1 else 0) } ?: 0
          val list = rememberLazyListState(initialFirstVisibleItemIndex = first)
          ChatSelection {
            LazyColumn(
              Modifier.fillMaxWidth().heightIn(max = detailHeight)
                .testTag(if (target) "target-milestones" else "plan-steps"),
              state = list,
              contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              if (target) item { Text(goal, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium) }
              items(steps.size) { index -> PlanLine(index, steps[index], live) }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun PlanLine(index: Int, step: GoalStep, live: Boolean) {
  val c = MaterialTheme.colorScheme
  val (label, ink) = when (step.status) {
    "completed" -> "完成" to c.secondary
    "blocked" -> "受阻" to c.error
    "in_progress" -> if (live) "进行中" to c.primary else "待继续" to c.onSurfaceVariant
    else -> "待办" to c.onSurfaceVariant
  }
  Row(
    Modifier.fillMaxWidth().testTag("plan-step-$index").semantics { stateDescription = label },
    horizontalArrangement = Arrangement.spacedBy(9.dp),
    verticalAlignment = Alignment.Top,
  ) {
    Box(
      Modifier.padding(top = 2.dp).size(20.dp).background(ink.copy(alpha = .12f), CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      when (step.status) {
        "completed" -> Glyph("check", Modifier.size(15.dp), ink)
        "blocked" -> Text("!", color = ink, style = MaterialTheme.typography.labelSmall)
        "in_progress" -> Glyph(if (live) "forward" else "stop", Modifier.size(13.dp), ink)
        else -> Text("${index + 1}", color = ink, style = MaterialTheme.typography.labelSmall)
      }
    }
    Column(Modifier.weight(1f)) {
      Text(step.title, Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelLarge, color = c.onSurface)
      if (step.evidence.isNotBlank()) Text(
        step.evidence, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant,
      )
    }
    Text(label, style = MaterialTheme.typography.labelMedium, color = ink)
  }
}
