package dev.andcode.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.andcode.core.ReasoningEffort
import dev.andcode.core.RoleModelConfig
import dev.andcode.core.RouteGroupIds

private enum class RoleTargetMode {
  FOLLOW,
  PROVIDER,
  ROUTE_GROUP,
}

@Composable
internal fun RoleModelCard(
  followLabel: String,
  s: WorkbenchUi,
  current: RoleModelConfig,
  editable: Boolean,
  tagPrefix: String,
  allowEffortOnFollow: Boolean = false,
  onOpenRouteGroups: (() -> Unit)? = null,
  onSave: (RoleModelConfig) -> Unit,
) {
  val c = MaterialTheme.colorScheme
  val initialMode =
    when {
      current.isFollowCurrent -> RoleTargetMode.FOLLOW
      current.isRouteGroup -> RoleTargetMode.ROUTE_GROUP
      else -> RoleTargetMode.PROVIDER
    }

  var mode by rememberSaveable(current) { mutableStateOf(initialMode) }
  var selectedProfileId by rememberSaveable(current, s.profiles) {
    mutableStateOf(
      if (!current.isFollowCurrent && !current.isRouteGroup && s.profiles.any { it.id == current.targetId }) {
        current.targetId
      } else {
        s.profiles.firstOrNull()?.id.orEmpty()
      }
    )
  }
  val selectedProfile = s.profiles.firstOrNull { it.id == selectedProfileId }
  val profileModels = remember(selectedProfile) { selectedProfile?.modelChoices(null).orEmpty() }

  var selectedModelId by rememberSaveable(current, selectedProfileId, profileModels) {
    mutableStateOf(
      when {
        !current.isFollowCurrent && !current.isRouteGroup && current.targetId == selectedProfileId && current.modelId.isNotBlank() ->
          current.modelId
        profileModels.isNotEmpty() -> profileModels.first()
        else -> selectedProfile?.model.orEmpty()
      }
    )
  }

  var selectedRouteId by rememberSaveable(current, s.routeGroups) {
    mutableStateOf(
      if (current.isRouteGroup && s.routeGroups.any { RouteGroupIds.toProfileId(it.id) == current.targetId }) {
        current.targetId
      } else {
        s.routeGroups.firstOrNull()?.let { RouteGroupIds.toProfileId(it.id) }.orEmpty()
      }
    )
  }

  var selectedEffort by rememberSaveable(current) { mutableStateOf(current.reasoningEffort) }
  var providerMenu by remember { mutableStateOf(false) }
  var modelMenu by remember { mutableStateOf(false) }
  var routeMenu by remember { mutableStateOf(false) }
  var effortMenu by remember { mutableStateOf(false) }

  val draft =
    when (mode) {
      RoleTargetMode.FOLLOW ->
        RoleModelConfig(
          targetId = "",
          modelId = "",
          reasoningEffort = if (allowEffortOnFollow) selectedEffort else "",
        )
      RoleTargetMode.PROVIDER ->
        RoleModelConfig(
          targetId = selectedProfileId,
          modelId = selectedModelId.ifBlank { selectedProfile?.model.orEmpty() },
          reasoningEffort = selectedEffort,
        )
      RoleTargetMode.ROUTE_GROUP ->
        RoleModelConfig(
          targetId = selectedRouteId,
          modelId = "",
          reasoningEffort = selectedEffort,
        )
    }

  val valid =
    when (mode) {
      RoleTargetMode.FOLLOW -> true
      RoleTargetMode.PROVIDER -> selectedProfile != null && draft.modelId.isNotBlank()
      RoleTargetMode.ROUTE_GROUP -> s.routeGroupFor(selectedRouteId) != null
    }
  val dirty = draft != current

  Surface(
    color = c.surface,
    shape = RoundedCornerShape(16.dp),
    border = BorderStroke(0.75.dp, c.outlineVariant.copy(alpha = 0.5f)),
    modifier = Modifier.fillMaxWidth().testTag("$tagPrefix-card"),
  ) {
    Column(
      Modifier.fillMaxWidth().padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      if (dirty) Text(
        "已保存 · ${s.roleTargetSummary(current, followLabel)}",
        style = MaterialTheme.typography.labelMedium,
        color = c.onSurfaceVariant,
        modifier = Modifier.testTag("$tagPrefix-summary"),
      )
      Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        ModeChip(
          label = followLabel,
          selected = mode == RoleTargetMode.FOLLOW,
          enabled = editable,
          modifier = Modifier.weight(1f).testTag("$tagPrefix-mode-follow"),
        ) {
          mode = RoleTargetMode.FOLLOW
        }
        ModeChip(
          label = "指定模型",
          selected = mode == RoleTargetMode.PROVIDER,
          enabled = editable,
          modifier = Modifier.weight(1f).testTag("$tagPrefix-mode-provider"),
        ) {
          mode = RoleTargetMode.PROVIDER
        }
        ModeChip(
          label = "路由组",
          selected = mode == RoleTargetMode.ROUTE_GROUP,
          enabled = editable,
          modifier = Modifier.weight(1f).testTag("$tagPrefix-mode-route"),
        ) {
          mode = RoleTargetMode.ROUTE_GROUP
        }
      }

      when (mode) {
        RoleTargetMode.FOLLOW -> Unit
        RoleTargetMode.PROVIDER -> {
          if (s.profiles.isEmpty()) {
            Text(
              "暂无模型连接",
              style = MaterialTheme.typography.bodySmall,
              color = c.error,
            )
          } else {
            Box(Modifier.fillMaxWidth()) {
              SelectorField(
                label = "供应商",
                value = selectedProfile?.name ?: "选择供应商",
                enabled = editable,
                modifier = Modifier.testTag("$tagPrefix-provider-picker"),
                onClick = { providerMenu = true },
              )
              DropdownMenu(expanded = providerMenu, onDismissRequest = { providerMenu = false }) {
                s.profiles.forEach { p ->
                  DropdownMenuItem(
                    text = { Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.testTag("$tagPrefix-provider-${p.id}"),
                    onClick = {
                      selectedProfileId = p.id
                      val models = p.modelChoices(null)
                      selectedModelId = models.firstOrNull().orEmpty().ifBlank { p.model }
                      providerMenu = false
                    },
                  )
                }
              }
            }

            Box(Modifier.fillMaxWidth()) {
              SelectorField(
                label = "模型",
                value = selectedModelId.ifBlank { selectedProfile?.model.orEmpty().ifBlank { "选择模型" } },
                enabled = editable && profileModels.isNotEmpty(),
                modifier = Modifier.testTag("$tagPrefix-model-picker"),
                onClick = { modelMenu = true },
              )
              DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                profileModels.forEach { m ->
                  DropdownMenuItem(
                    text = { Text(m, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.testTag("$tagPrefix-model-$m"),
                    onClick = {
                      selectedModelId = m
                      modelMenu = false
                    },
                  )
                }
              }
            }
          }
        }
        RoleTargetMode.ROUTE_GROUP -> {
          if (s.routeGroups.isEmpty()) {
            Row(
              Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                "尚未创建路由组",
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
                modifier = Modifier.weight(1f),
              )
              if (onOpenRouteGroups != null) {
                TextButton(
                  onClick = onOpenRouteGroups,
                  modifier = Modifier.testTag("$tagPrefix-open-routes"),
                ) {
                  Text("去创建")
                }
              }
            }
          } else {
            val activeGroup = s.routeGroupFor(selectedRouteId)
            Box(Modifier.fillMaxWidth()) {
              SelectorField(
                label = "路由组",
                value =
                  activeGroup?.let { g ->
                    val count = g.enabledTargets.count { t -> s.profiles.any { it.id == t.profileId } }
                    "${g.name}（${g.strategy.shortTitle()} · $count 节点）"
                  } ?: "选择路由组",
                enabled = editable,
                modifier = Modifier.testTag("$tagPrefix-route-picker"),
                onClick = { routeMenu = true },
              )
              DropdownMenu(expanded = routeMenu, onDismissRequest = { routeMenu = false }) {
                s.routeGroups.forEach { g ->
                  val routeProfileId = RouteGroupIds.toProfileId(g.id)
                  val count = g.enabledTargets.count { t -> s.profiles.any { it.id == t.profileId } }
                  DropdownMenuItem(
                    text = {
                      Text(
                        "${g.name}（${g.strategy.shortTitle()} · $count 节点）",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    },
                    modifier = Modifier.testTag("$tagPrefix-route-${g.id}"),
                    onClick = {
                      selectedRouteId = routeProfileId
                      routeMenu = false
                    },
                  )
                }
              }
            }
          }
        }
      }

      if (mode != RoleTargetMode.FOLLOW || allowEffortOnFollow) {
        Box(Modifier.fillMaxWidth()) {
          SelectorField(
            label = "思考强度",
            value = effortDisplayLabel(selectedEffort),
            enabled = editable,
            modifier = Modifier.testTag("$tagPrefix-effort-picker"),
            onClick = { effortMenu = true },
          )
          DropdownMenu(expanded = effortMenu, onDismissRequest = { effortMenu = false }) {
            DropdownMenuItem(
              text = { Text("默认") },
              modifier = Modifier.testTag("$tagPrefix-effort-default"),
              onClick = {
                selectedEffort = ""
                effortMenu = false
              },
            )
            ReasoningEffort.optionalValues.forEach { value ->
              DropdownMenuItem(
                text = { Text(effortDisplayLabel(value)) },
                modifier = Modifier.testTag("$tagPrefix-effort-$value"),
                onClick = {
                  selectedEffort = value
                  effortMenu = false
                },
              )
            }
          }
        }
      }

      Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (!current.isFollowCurrent || current.reasoningEffort.isNotBlank()) {
          TextButton(
            enabled = editable,
            onClick = {
              mode = RoleTargetMode.FOLLOW
              selectedEffort = ""
              onSave(RoleModelConfig())
            },
            modifier = Modifier.testTag("$tagPrefix-reset"),
          ) {
            Text("重置")
          }
        }
        Spacer(Modifier.width(4.dp))
        Button(
          enabled = editable && valid && dirty,
          onClick = { onSave(draft) },
          modifier = Modifier.testTag("$tagPrefix-save"),
        ) {
          Text("保存")
        }
      }
    }
  }
}

@Composable
internal fun ModeChip(
  label: String,
  selected: Boolean,
  enabled: Boolean,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  val c = MaterialTheme.colorScheme
  Surface(
    color = if (selected) c.primaryContainer else c.surfaceContainerLow,
    shape = RoundedCornerShape(10.dp),
    border =
      BorderStroke(
        width = if (selected) 1.dp else 0.5.dp,
        color = if (selected) c.primary.copy(alpha = 0.65f) else c.outlineVariant.copy(alpha = 0.6f),
      ),
    modifier = modifier.clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick),
  ) {
    Box(
      Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 9.dp),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) c.primary else c.onSurfaceVariant,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
internal fun SelectorField(
  label: String,
  value: String,
  enabled: Boolean,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  val c = MaterialTheme.colorScheme
  Surface(
    color = c.surfaceContainerLow,
    shape = RoundedCornerShape(12.dp),
    border = BorderStroke(0.7.dp, c.outlineVariant.copy(alpha = 0.65f)),
    modifier = modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick),
  ) {
    Row(
      Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Column(Modifier.weight(1f)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant)
        Text(
          value,
          style = MaterialTheme.typography.bodyMedium,
          color = if (enabled) c.onSurface else c.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Glyph("down", Modifier.size(14.dp), c.onSurfaceVariant)
    }
  }
}

internal fun effortDisplayLabel(effort: String): String =
  when (effort.trim()) {
    "" -> "默认"
    "none" -> "关闭（none）"
    "low" -> "低（low）"
    "medium" -> "中（medium）"
    "high" -> "高（high）"
    "xhigh" -> "很高（xhigh）"
    "max" -> "最高（max）"
    "ultra" -> "极致（ultra）"
    else -> ReasoningEffort.label(effort)
  }
