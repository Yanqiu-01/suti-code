package dev.andcode.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.andcode.core.*
import java.util.UUID

@Composable
internal fun RouteGroupListPane(
  s: WorkbenchUi,
  onCreate: () -> Unit,
  onEdit: (RouteGroupSpec) -> Unit,
  onSelect: (RouteGroupSpec) -> Unit,
  onResetHealth: (RouteGroupSpec) -> Unit,
  onDelete: (RouteGroupSpec) -> Unit,
  onTest: (RouteGroupSpec, (String) -> Unit, (String) -> Unit) -> Unit = { _, _, _ -> },
  onCancelTest: () -> Unit = {},
) {
  val c = MaterialTheme.colorScheme
  val protocolsByProfile = remember(s.profiles) {
    s.profiles.associate { p ->
      p.id to (runCatching { Protocol.valueOf(p.protocol) }.getOrDefault(Protocol.CHAT))
    }
  }
  var refreshTick by remember { mutableIntStateOf(0) }
  var testingGroupId by remember { mutableStateOf<String?>(null) }
  var testGeneration by remember { mutableIntStateOf(0) }
  var resultGroupId by remember { mutableStateOf<String?>(null) }
  var testOutput by remember { mutableStateOf("") }
  DisposableEffect(Unit) {
    onDispose {
      testGeneration++
      if (testingGroupId != null) onCancelTest()
    }
  }
  LaunchedEffect(s.routeGroups, testingGroupId) {
    val runningId = testingGroupId ?: return@LaunchedEffect
    if (s.routeGroups.none { it.id == runningId }) {
      testGeneration++
      testingGroupId = null
      resultGroupId = null
      testOutput = ""
      onCancelTest()
    }
  }
  val canSwitch = !s.currentTaskRunning && !s.currentTaskLaunching

  Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
    Row(
      Modifier.fillMaxWidth().heightIn(min = 44.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        "${s.routeGroups.size} 个路由组",
        Modifier.weight(1f),
        style = MaterialTheme.typography.labelMedium,
        color = c.onSurfaceVariant,
      )
      Button(
        onClick = onCreate,
        enabled = s.profiles.isNotEmpty(),
        modifier = Modifier.testTag("route-group-add"),
      ) {
        Text("新建路由组")
      }
    }

    if (s.profiles.isEmpty()) {
      EmptyState("暂无模型连接")
    } else if (s.routeGroups.isEmpty()) {
      EmptyState("暂无路由组")
    } else {
      LazyColumn(
        Modifier.weight(1f).testTag("route-group-list"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 18.dp),
      ) {
        items(s.routeGroups, key = { it.id }) { group ->
          val routeId = RouteGroupIds.toProfileId(group.id)
          val active = s.profileId == routeId
          val enabledTargets = group.enabledTargets.filter { t -> s.profiles.any { it.id == t.profileId } }
          val cooling = remember(group, protocolsByProfile, refreshTick) {
            RouteHealthRegistry.default.coolingCount(group, protocolsByProfile)
          }
          Surface(
            color = if (active) c.primaryContainer.copy(alpha = 0.28f) else c.surface,
            shape = RoundedCornerShape(14.dp),
            border =
              if (active) BorderStroke(1.dp, c.primary.copy(alpha = 0.5f))
              else BorderStroke(0.6.dp, c.outlineVariant.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth().testTag("route-group-card-${group.id}"),
          ) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Column(
                  Modifier.weight(1f).clickable(enabled = canSwitch && enabledTargets.isNotEmpty(), role = Role.Button) {
                    onSelect(group)
                  }
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    Text(
                      group.name,
                      style = MaterialTheme.typography.titleSmall,
                      fontWeight = FontWeight.SemiBold,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier.weight(1f, fill = false),
                    )
                    if (active) {
                      Text("使用中", style = MaterialTheme.typography.labelSmall, color = c.primary)
                    }
                  }
                  Text(
                    buildString {
                      append(group.strategy.title())
                      append(" · ")
                      append("${enabledTargets.size}/${group.targets.size} 节点启用")
                      if (group.stickySession) append(" · 会话粘性")
                      append(" · 冷却 ${group.cooldownSeconds}s")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = c.onSurfaceVariant,
                  )
                }
                IconButton(
                  onClick = { onEdit(group) },
                  modifier = Modifier.testTag("route-group-edit-${group.id}"),
                ) {
                  MessageInkImage("message_edit", null, Modifier.size(20.dp))
                }
              }

              if (enabledTargets.isNotEmpty()) {
                val preview =
                  enabledTargets.take(3).joinToString(" → ") { t ->
                    val name = s.profiles.firstOrNull { it.id == t.profileId }?.name ?: t.profileId
                    "$name/${t.model}"
                  } + if (enabledTargets.size > 3) " …" else ""
                Text(
                  preview,
                  style = MaterialTheme.typography.bodySmall,
                  color = c.onSurfaceVariant,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
                )
              }

              Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Text(
                  if (cooling > 0) "$cooling 个节点冷却中" else "全部节点就绪",
                  style = MaterialTheme.typography.labelSmall,
                  color = if (cooling > 0) HighlightAmber else c.secondary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f),
                )
                Row(
                  Modifier.horizontalScroll(rememberScrollState()),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                  if (testingGroupId == group.id) {
                    TextButton(
                      onClick = {
                        testGeneration++
                        testingGroupId = null
                        onCancelTest()
                        testOutput = "已取消路由组测试"
                      },
                      contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                      modifier = Modifier.testTag("route-group-cancel-test-${group.id}"),
                    ) {
                      Text("取消测试")
                    }
                  } else {
                    TextButton(
                      enabled = enabledTargets.isNotEmpty() && testingGroupId == null,
                      onClick = {
                        if (testingGroupId != null) return@TextButton
                        val generation = ++testGeneration
                        testingGroupId = group.id
                        resultGroupId = group.id
                        testOutput = "正在准备测试…"
                        onTest(
                          group,
                          { msg -> if (generation == testGeneration && testingGroupId == group.id) testOutput = msg },
                          { msg ->
                            if (generation == testGeneration && testingGroupId == group.id) {
                              testingGroupId = null
                              testOutput = msg
                            }
                          },
                        )
                      },
                      contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                      modifier = Modifier.testTag("route-group-test-${group.id}"),
                    ) {
                      Text("测试")
                    }
                  }
                  if (!active && enabledTargets.isNotEmpty()) {
                    TextButton(
                      enabled = canSwitch,
                      onClick = { onSelect(group) },
                      contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                      modifier = Modifier.testTag("route-group-use-${group.id}"),
                    ) {
                      Text("设为当前")
                    }
                  }
                  if (cooling > 0) {
                    TextButton(
                      onClick = {
                        onResetHealth(group)
                        refreshTick++
                      },
                      contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                      modifier = Modifier.testTag("route-group-reset-${group.id}"),
                    ) {
                      Text("重置冷却")
                    }
                  }
                  TextButton(
                    enabled = !s.busy && testingGroupId != group.id,
                    onClick = { if (testingGroupId != group.id) onDelete(group) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.testTag("route-group-delete-${group.id}"),
                  ) {
                    Text("删除", color = c.error)
                  }
                }
              }
              if (resultGroupId == group.id && testOutput.isNotBlank()) {
                Surface(
                  color = c.surfaceContainerLow,
                  shape = RoundedCornerShape(10.dp),
                  border = BorderStroke(0.5.dp, c.outlineVariant.copy(alpha = 0.5f)),
                  modifier = Modifier.fillMaxWidth().testTag("route-group-test-result-${group.id}"),
                ) {
                  Text(
                    testOutput,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                  )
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
internal fun RouteGroupEditorPane(
  s: WorkbenchUi,
  existing: RouteGroupSpec?,
  model: WorkbenchModel,
  onDone: () -> Unit,
) {
  val c = MaterialTheme.colorScheme
  val groupId = remember(existing) { existing?.id ?: UUID.randomUUID().toString() }
  var name by remember(existing) { mutableStateOf(existing?.name.orEmpty()) }
  var strategy by remember(existing) { mutableStateOf(existing?.strategy ?: RouteStrategy.PRIORITY) }
  var stickySession by remember(existing) { mutableStateOf(existing?.stickySession ?: true) }
  var cooldownText by remember(existing) {
    mutableStateOf((existing?.cooldownSeconds ?: RouteGroupSpec.DEFAULT_COOLDOWN_SECONDS).toString())
  }
  var targets by remember(existing) { mutableStateOf(existing?.targets.orEmpty()) }

  // New node draft state
  var addProfileId by remember(s.profiles) { mutableStateOf(s.profiles.firstOrNull()?.id.orEmpty()) }
  val addProfile = s.profiles.firstOrNull { it.id == addProfileId }
  val addModels = remember(addProfile) { addProfile?.modelChoices(null).orEmpty() }
  var addModelId by remember(addProfileId, addModels) {
    mutableStateOf(addModels.firstOrNull().orEmpty().ifBlank { addProfile?.model.orEmpty() })
  }
  var addEffort by remember { mutableStateOf("") }
  var addProviderMenu by remember { mutableStateOf(false) }
  var addModelMenu by remember { mutableStateOf(false) }
  var addEffortMenu by remember { mutableStateOf(false) }

  var testing by remember { mutableStateOf(false) }
  var testOutput by remember { mutableStateOf("") }
  var healthTick by remember { mutableIntStateOf(0) }

  DisposableEffect(groupId, targets) {
    testing = false
    testOutput = ""
    onDispose {
      if (testing) model.cancelProfileTest()
    }
  }

  val cooldownValue = cooldownText.toIntOrNull()
  val cooldownValid =
    cooldownValue != null &&
      cooldownValue in RouteGroupSpec.MIN_COOLDOWN_SECONDS..RouteGroupSpec.MAX_COOLDOWN_SECONDS
  val enabledValidCount =
    targets.count { t -> t.enabled && t.model.isNotBlank() && s.profiles.any { it.id == t.profileId } }
  val canSave = name.trim().isNotEmpty() && cooldownValid && enabledValidCount > 0 && !s.busy

  fun buildDraftSpec(): RouteGroupSpec =
    RouteGroupSpec(
      id = groupId,
      name = name.trim().ifBlank { "未命名路由组" },
      strategy = strategy,
      stickySession = stickySession,
      cooldownSeconds =
        (cooldownValue ?: RouteGroupSpec.DEFAULT_COOLDOWN_SECONDS)
          .coerceIn(RouteGroupSpec.MIN_COOLDOWN_SECONDS, RouteGroupSpec.MAX_COOLDOWN_SECONDS),
      targets = targets,
    )

  Column(
    Modifier.fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 16.dp, vertical = 10.dp)
      .testTag("route-group-editor"),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    OutlinedTextField(
      value = name,
      onValueChange = { name = it },
      singleLine = true,
      label = { Text("路由组名称") },
      modifier = Modifier.fillMaxWidth().testTag("route-editor-name"),
    )

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text("路由策略", style = MaterialTheme.typography.titleSmall)
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ModeChip(
          label = RouteStrategy.PRIORITY.title(),
          selected = strategy == RouteStrategy.PRIORITY,
          enabled = true,
          modifier = Modifier.weight(1f).testTag("route-strategy-priority"),
        ) {
          strategy = RouteStrategy.PRIORITY
        }
        ModeChip(
          label = RouteStrategy.ROUND_ROBIN.title(),
          selected = strategy == RouteStrategy.ROUND_ROBIN,
          enabled = true,
          modifier = Modifier.weight(1f).testTag("route-strategy-round-robin"),
        ) {
          strategy = RouteStrategy.ROUND_ROBIN
        }
      }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text("会话粘性", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
      Switch(
        checked = stickySession,
        onCheckedChange = { stickySession = it },
        modifier = Modifier.testTag("route-editor-sticky"),
      )
    }

    OutlinedTextField(
      value = cooldownText,
      onValueChange = { cooldownText = it.filter(Char::isDigit) },
      singleLine = true,
      label = { Text("基础冷却时长（秒）") },
      supportingText = if (cooldownValid) null else ({
        Text("${RouteGroupSpec.MIN_COOLDOWN_SECONDS}–${RouteGroupSpec.MAX_COOLDOWN_SECONDS} 秒")
      }),
      isError = !cooldownValid,
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
      modifier = Modifier.fillMaxWidth().testTag("route-editor-cooldown"),
    )

    HorizontalDivider(color = c.outlineVariant.copy(alpha = 0.5f))

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text(
        "节点列表（${targets.size}）",
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.weight(1f),
      )
      if (existing != null) {
        TextButton(
          onClick = {
            model.resetRouteGroupHealth(groupId)
            healthTick++
          },
          modifier = Modifier.testTag("route-editor-reset-health"),
        ) {
          Text("重置冷却")
        }
      }
    }

    if (targets.isNotEmpty()) {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        targets.forEachIndexed { index, target ->
          val profile = s.profiles.firstOrNull { it.id == target.profileId }
          val protocol =
            profile?.let { runCatching { Protocol.valueOf(it.protocol) }.getOrNull() }
              ?: Protocol.CHAT
          val health = remember(groupId, target, protocol, healthTick) {
            RouteHealthRegistry.default.status(groupId, target.profileId, target.model, protocol)
          }
          val remainingSec = (health.remainingMillis(System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
          var nodeEffortMenu by remember(index, target) { mutableStateOf(false) }

          Surface(
            color = c.surfaceContainerLow,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(0.6.dp, c.outlineVariant.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth().testTag("route-node-$index"),
          ) {
            Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Text(
                  "#${index + 1}",
                  style = MaterialTheme.typography.labelMedium,
                  color = c.primary,
                  fontWeight = FontWeight.SemiBold,
                )
                Column(Modifier.weight(1f)) {
                  Text(
                    profile?.name ?: "已删除连接 (${target.profileId})",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (profile == null) c.error else c.onSurface,
                  )
                  Text(
                    target.model,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
                Switch(
                  checked = target.enabled,
                  onCheckedChange = { checked ->
                    targets = targets.mapIndexed { i, item ->
                      if (i == index) item.copy(enabled = checked) else item
                    }
                  },
                  modifier = Modifier.testTag("route-node-enable-$index"),
                )
              }

              if (remainingSec > 0L) {
                Text(
                  "冷却中（剩余 ${remainingSec}s）${if (health.lastError.isNotBlank()) " · ${health.lastError}" else ""}",
                  style = MaterialTheme.typography.labelSmall,
                  color = HighlightAmber,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
                )
              }

              Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Box {
                  TextButton(
                    onClick = { nodeEffortMenu = true },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.testTag("route-node-effort-$index"),
                  ) {
                    Text(
                      "思考：${if (target.reasoningEffort.isBlank()) "继承" else effortDisplayLabel(target.reasoningEffort)}",
                      style = MaterialTheme.typography.labelSmall,
                    )
                  }
                  DropdownMenu(expanded = nodeEffortMenu, onDismissRequest = { nodeEffortMenu = false }) {
                    DropdownMenuItem(
                      text = { Text("继承路由组/供应商默认") },
                      onClick = {
                        targets = targets.mapIndexed { i, item ->
                          if (i == index) item.copy(reasoningEffort = "") else item
                        }
                        nodeEffortMenu = false
                      },
                    )
                    ReasoningEffort.allValues.forEach { eff ->
                      DropdownMenuItem(
                        text = { Text(effortDisplayLabel(eff)) },
                        onClick = {
                          targets = targets.mapIndexed { i, item ->
                            if (i == index) item.copy(reasoningEffort = eff) else item
                          }
                          nodeEffortMenu = false
                        },
                      )
                    }
                  }
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                  enabled = index > 0,
                  onClick = {
                    if (index !in 1..targets.lastIndex || targets.getOrNull(index) != target) return@TextButton
                    val mutable = targets.toMutableList()
                    val moved = mutable.removeAt(index)
                    mutable.add(index - 1, moved)
                    targets = mutable
                  },
                  contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                  modifier = Modifier.testTag("route-node-up-$index"),
                ) {
                  Text("上移", style = MaterialTheme.typography.labelSmall)
                }
                TextButton(
                  enabled = index < targets.lastIndex,
                  onClick = {
                    if (index !in 0 until targets.lastIndex || targets.getOrNull(index) != target) return@TextButton
                    val mutable = targets.toMutableList()
                    val moved = mutable.removeAt(index)
                    mutable.add(index + 1, moved)
                    targets = mutable
                  },
                  contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                  modifier = Modifier.testTag("route-node-down-$index"),
                ) {
                  Text("下移", style = MaterialTheme.typography.labelSmall)
                }
                TextButton(
                  onClick = { targets = targets.filterIndexed { i, _ -> i != index } },
                  contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                  modifier = Modifier.testTag("route-node-remove-$index"),
                ) {
                  Text("移除", style = MaterialTheme.typography.labelSmall, color = c.error)
                }
              }
            }
          }
        }
      }
    }

    // Add node section
    Surface(
      color = c.surface,
      shape = RoundedCornerShape(14.dp),
      border = BorderStroke(0.7.dp, c.outlineVariant.copy(alpha = 0.55f)),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("添加节点", style = MaterialTheme.typography.titleSmall)
        if (s.profiles.isEmpty()) {
          Text("暂无供应商连接", style = MaterialTheme.typography.bodySmall, color = c.error)
        } else {
          Box(Modifier.fillMaxWidth()) {
            SelectorField(
              label = "供应商",
              value = addProfile?.name ?: "选择供应商",
              enabled = true,
              modifier = Modifier.testTag("route-add-provider"),
              onClick = { addProviderMenu = true },
            )
            DropdownMenu(expanded = addProviderMenu, onDismissRequest = { addProviderMenu = false }) {
              s.profiles.forEach { p ->
                DropdownMenuItem(
                  text = { Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                  modifier = Modifier.testTag("route-add-provider-${p.id}"),
                  onClick = {
                    addProfileId = p.id
                    val models = p.modelChoices(null)
                    addModelId = models.firstOrNull().orEmpty().ifBlank { p.model }
                    addProviderMenu = false
                  },
                )
              }
            }
          }

          Box(Modifier.fillMaxWidth()) {
            SelectorField(
              label = "模型",
              value = addModelId.ifBlank { addProfile?.model.orEmpty().ifBlank { "选择模型" } },
              enabled = addModels.isNotEmpty(),
              modifier = Modifier.testTag("route-add-model"),
              onClick = { addModelMenu = true },
            )
            DropdownMenu(expanded = addModelMenu, onDismissRequest = { addModelMenu = false }) {
              addModels.forEach { m ->
                DropdownMenuItem(
                  text = { Text(m, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                  modifier = Modifier.testTag("route-add-model-$m"),
                  onClick = {
                    addModelId = m
                    addModelMenu = false
                  },
                )
              }
            }
          }

          Box(Modifier.fillMaxWidth()) {
            SelectorField(
              label = "节点思考强度（可选）",
              value = if (addEffort.isBlank()) "继承路由组/供应商默认" else effortDisplayLabel(addEffort),
              enabled = true,
              modifier = Modifier.testTag("route-add-effort"),
              onClick = { addEffortMenu = true },
            )
            DropdownMenu(expanded = addEffortMenu, onDismissRequest = { addEffortMenu = false }) {
              DropdownMenuItem(
                text = { Text("继承路由组/供应商默认") },
                onClick = {
                  addEffort = ""
                  addEffortMenu = false
                },
              )
              ReasoningEffort.allValues.forEach { eff ->
                DropdownMenuItem(
                  text = { Text(effortDisplayLabel(eff)) },
                  onClick = {
                    addEffort = eff
                    addEffortMenu = false
                  },
                )
              }
            }
          }

          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            OutlinedButton(
              enabled = addProfile != null && addModelId.isNotBlank(),
              onClick = {
                val chosenModel = addModelId.ifBlank { addProfile?.model.orEmpty() }
                if (addProfile != null && chosenModel.isNotBlank()) {
                  targets = targets + RouteTargetSpec(
                    profileId = addProfile.id,
                    model = chosenModel,
                    reasoningEffort = addEffort,
                    enabled = true,
                  )
                }
              },
              modifier = Modifier.testTag("route-add-confirm"),
            ) {
              Text("添加到路由组")
            }
          }
        }
      }
    }

    if (testOutput.isNotBlank()) {
      Surface(
        color = c.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(0.5.dp, c.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().testTag("route-test-result"),
      ) {
        Text(
          testOutput,
          style = MaterialTheme.typography.bodySmall,
          modifier = Modifier.padding(12.dp),
        )
      }
    }

    Row(
      Modifier.fillMaxWidth().padding(bottom = 18.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (testing) {
        OutlinedButton(
          onClick = {
            model.cancelProfileTest()
            testing = false
            testOutput = "已取消路由组测试"
          },
          modifier = Modifier.weight(1f).testTag("route-editor-cancel-test"),
        ) {
          Text("取消测试")
        }
      } else {
        OutlinedButton(
          enabled = enabledValidCount > 0,
          onClick = {
            testing = true
            testOutput = "正在准备测试…"
            model.testRouteGroup(
              spec = buildDraftSpec(),
              onProgress = { msg -> testOutput = msg },
              onDone = { msg ->
                testing = false
                testOutput = msg
              },
            )
          },
          modifier = Modifier.weight(1f).testTag("route-editor-test"),
        ) {
          Text("测试整组")
        }
      }
      Button(
        enabled = canSave,
        onClick = {
          model.saveRouteGroup(buildDraftSpec()) {
            onDone()
          }
        },
        modifier = Modifier.weight(1f).testTag("route-editor-save"),
      ) {
        Text("保存路由组")
      }
    }
  }
}


