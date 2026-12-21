package dev.andcode.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

@Composable
internal fun RowScope.ModelControls(
  s: WorkbenchUi,
  actions: ThreadActions,
  compact: Boolean,
  contextDetails: Boolean,
  onContextDetails: (Boolean) -> Unit,
  onManageConnections: () -> Unit,
  pickerSize: DpSize,
) {
  val c = MaterialTheme.colorScheme
  val routeGroup = s.currentRouteGroup
  val profile = s.profiles.find { it.id == s.profileId }
  val current = s.modelId.ifBlank { profile?.model.orEmpty() }
  val routeNodeCount =
    routeGroup?.enabledTargets?.count { t -> s.profiles.any { it.id == t.profileId } } ?: 0
  val primaryLabel =
    when {
      routeGroup != null -> routeGroup.name
      current.isNotBlank() -> current
      else -> "选择模型"
    }
  val secondaryLabel =
    when {
      routeGroup != null -> "路由 · ${routeGroup.strategy.shortTitle()} · $routeNodeCount 节点"
      profile != null && (s.profiles.size > 1 || s.routeGroups.isNotEmpty()) -> profile.name
      else -> ""
    }
  val effectiveEffort = s.effectiveReasoningEffort(s.profileId).ifBlank { "high" }
  var menu by remember(s.project?.id, s.task?.id, s.runningId, s.runningIds) { mutableStateOf(false) }
  var effortMenu by remember { mutableStateOf(false) }
  val meter = s.contextMeter()
  val fraction = meter.fraction
  val locked = s.currentTaskRunning || s.currentTaskLaunching
  Box(Modifier.weight(1f)) {
    Row(
      Modifier.fillMaxWidth()
        .clip(InkLayout.row)
        .background(c.primaryContainer.copy(alpha = .38f))
        .testTag("composer-model")
        .clickable(enabled = !locked, role = Role.Button) {
          if (s.profiles.isEmpty() && s.routeGroups.isEmpty()) onManageConnections() else menu = true
        }
        .heightIn(min = 42.dp)
        .padding(horizontal = if (compact) 4.dp else 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
      Column(Modifier.weight(1f)) {
        Text(
          primaryLabel,
          Modifier.fillMaxWidth(),
          style =
            if (compact) MaterialTheme.typography.labelMedium
            else MaterialTheme.typography.labelLarge,
          color = c.primary,
          maxLines = 1,
          softWrap = false,
          overflow = TextOverflow.Ellipsis,
        )
        if (secondaryLabel.isNotBlank())
          Text(
            secondaryLabel,
            Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.labelSmall,
            color = c.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
      }
      if (!compact) Glyph("down", Modifier.size(12.dp))
    }
    if (menu && (s.profiles.isNotEmpty() || s.routeGroups.isNotEmpty()))
      ModelPicker(
        s,
        pickerSize,
        onDismiss = { menu = false },
        onManage = {
          menu = false
          onManageConnections()
        },
        onChoose = { id, model ->
          menu = false
          if (id != s.profileId || model != current) actions.selectModel(id, model)
        },
      )
  }
  Box {
    Row(
      Modifier.testTag("reasoning-effort-button")
        .clickable(enabled = !locked && (profile != null || routeGroup != null), role = Role.Button) {
          effortMenu = true
        }
        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
        .padding(horizontal = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.Center,
    ) {
      Text(
        effectiveEffort,
        style = MaterialTheme.typography.labelMedium,
        color = c.onSurfaceVariant,
        maxLines = 1,
      )
      if (!compact) Glyph("down", Modifier.padding(start = 3.dp).size(12.dp))
    }
    DropdownMenu(expanded = effortMenu, onDismissRequest = { effortMenu = false }) {
      dev.andcode.core.ReasoningEffort.values.forEach { v ->
        DropdownMenuItem(
          text = { Text(v) },
          modifier = Modifier.testTag("reasoning-effort-option-$v"),
          onClick = {
            actions.selectEffort(v)
            effortMenu = false
          },
        )
      }
    }
  }
  if (!compact) VerticalDivider(Modifier.height(14.dp), color = c.outlineVariant)
  Box {
    Row(
      Modifier.testTag("context-usage")
        .clickable(role = Role.Button, onClick = { onContextDetails(true) })
        .semantics {
          contentDescription = "查看上下文：${meter.source} ${meter.used} tokens，${meter.percent}"
        }
        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
        .padding(horizontal = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    ) {
      CircularProgressIndicator(
        progress = { fraction },
        modifier = Modifier.size(16.dp),
        strokeWidth = 2.dp,
        trackColor = c.outlineVariant,
        color = if (meter.used >= s.contextPolicy.requestLimit) c.error else c.primary,
      )
      if (!compact) Text(meter.percent, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
    if (contextDetails)
      ContextDetails(
        s,
        onClose = { onContextDetails(false) },
        onCompact = {
          onContextDetails(false)
          actions.compactContext("")
        },
      )
  }
}
