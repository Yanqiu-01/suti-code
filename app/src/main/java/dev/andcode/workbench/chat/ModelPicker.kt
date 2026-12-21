package dev.andcode.workbench

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.andcode.core.ModelCatalog
import dev.andcode.workbench.data.Rows

/** Keep a previous turn's model available only on the connection that served it. */
internal fun Rows.Profile.modelChoices(task: Rows.Task?): List<String> {
  val saved = ModelCatalog.decode(modelsJson, model)
  val prior = task?.takeIf { it.profileId == id }?.model.orEmpty()
  return if (prior.isNotBlank() && prior !in saved) saved + prior else saved
}

// Reserve space on the right, but only draw the provider column until one is opened.
private class PickerPosition(val expandedWidth: Int, val gap: Int) : PopupPositionProvider {
  override fun calculatePosition(
    anchorBounds: IntRect,
    windowSize: IntSize,
    layoutDirection: LayoutDirection,
    popupContentSize: IntSize,
  ): IntOffset {
    val x = (anchorBounds.center.x - expandedWidth / 2)
      .coerceIn(gap, (windowSize.width - expandedWidth - gap).coerceAtLeast(gap))
    val y = (anchorBounds.top - popupContentSize.height - gap)
      .coerceIn(gap, (windowSize.height - popupContentSize.height - gap).coerceAtLeast(gap))
    return IntOffset(x, y)
  }
}

@Composable
internal fun ModelPicker(
  s: WorkbenchUi,
  size: DpSize,
  onDismiss: () -> Unit,
  onManage: () -> Unit,
  onChoose: (String, String) -> Unit,
) {
  val density = LocalDensity.current
  val position = remember(size.width, density) {
    with(density) { PickerPosition(size.width.roundToPx(), 8.dp.roundToPx()) }
  }
  // Browsing must not persist a choice or reset the current connection's tools.
  var browsing by remember { mutableStateOf<String?>(null) }
  val provider = s.profiles.firstOrNull { it.id == browsing }
  val leftWidth = (size.width * .36f).coerceIn(120.dp, 172.dp)
  val gap = 6.dp
  Popup(
    popupPositionProvider = position,
    onDismissRequest = onDismiss,
    properties = PopupProperties(focusable = true),
  ) {
    // Each column grows upwards independently. Filtering the right list must never
    // move the provider or the management button out from under the user's finger.
    Box(Modifier.sizeIn(maxWidth = size.width, maxHeight = size.height).testTag("model-picker")) {
      Box(Modifier.matchParentSize().pointerInput(onDismiss) { detectTapGestures { onDismiss() } })
      Row(verticalAlignment = Alignment.Bottom) {
        ProviderList(
          s = s,
          browsing = provider?.id,
          modifier = Modifier.width(leftWidth),
          onManage = onManage,
          onSelectRoute = { group ->
            val firstModel =
              group.enabledTargets.firstOrNull { t -> s.profiles.any { it.id == t.profileId } }?.model
                ?: group.targets.firstOrNull()?.model.orEmpty()
            onChoose(dev.andcode.core.RouteGroupIds.toProfileId(group.id), firstModel)
          },
          onBrowse = { id ->
            browsing = if (browsing == id) null else id
          },
        )
        AnimatedVisibility(
          visible = provider != null,
          enter = expandHorizontally(tween(175), expandFrom = Alignment.Start) + fadeIn(tween(145)),
          exit = ExitTransition.None,
        ) {
          if (provider != null) key(provider.id) {
            ProviderModels(
              s,
              provider,
              Modifier.width(size.width - leftWidth).padding(start = gap),
              onChoose,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ProviderList(
  s: WorkbenchUi,
  browsing: String?,
  modifier: Modifier,
  onManage: () -> Unit,
  onSelectRoute: (dev.andcode.core.RouteGroupSpec) -> Unit,
  onBrowse: (String) -> Unit,
) {
  val c = MaterialTheme.colorScheme
  val first =
    if (dev.andcode.core.RouteGroupIds.isRoute(s.profileId)) 0
    else s.profiles.indexOfFirst { it.id == s.profileId }.coerceAtLeast(0)
  val state = rememberLazyListState(initialFirstVisibleItemIndex = first)
  Surface(modifier, shape = InkLayout.panel, color = c.surface, shadowElevation = 7.dp) {
    Column {
      Text(
        if (s.routeGroups.isNotEmpty()) "路由与供应商" else "供应商",
        Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        style = MaterialTheme.typography.titleSmall,
        color = c.onSurfaceVariant,
      )
      LazyColumn(
        state = state,
        modifier = Modifier.weight(1f, fill = false).testTag("model-provider-list"),
        contentPadding = PaddingValues(horizontal = 4.dp),
      ) {
        if (s.routeGroups.isNotEmpty()) {
          item(key = "header-routes") {
            Text(
              "路由组",
              Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
              style = MaterialTheme.typography.labelSmall,
              color = c.onSurfaceVariant,
            )
          }
          items(s.routeGroups, key = { "route:${it.id}" }) { group ->
            val routeProfileId = dev.andcode.core.RouteGroupIds.toProfileId(group.id)
            val active = s.profileId == routeProfileId
            val enabledCount = group.enabledTargets.count { t -> s.profiles.any { it.id == t.profileId } }
            Row(
              Modifier.fillMaxWidth()
                .clip(InkLayout.row)
                .background(if (active) c.primaryContainer.copy(alpha = .5f) else c.surface)
                .testTag("model-route-${group.id}")
                .semantics { selected = active }
                .clickable(
                  enabled = enabledCount > 0,
                  role = Role.Button,
                  onClickLabel = "选择路由组 ${group.name}",
                ) {
                  onSelectRoute(group)
                }
                .heightIn(min = 48.dp)
                .padding(horizontal = 8.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(Modifier.weight(1f)) {
                Text(
                  group.name,
                  style = MaterialTheme.typography.labelLarge,
                  color = if (active) c.primary else c.onSurface,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  "${group.strategy.shortTitle()} · $enabledCount 节点",
                  style = MaterialTheme.typography.labelSmall,
                  color = c.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              if (active) Glyph("check", Modifier.size(16.dp), c.primary)
            }
          }
          if (s.profiles.isNotEmpty()) {
            item(key = "header-providers") {
              HorizontalDivider(Modifier.padding(vertical = 4.dp), color = c.outlineVariant.copy(alpha = .5f))
              Text(
                "供应商",
                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = c.onSurfaceVariant,
              )
            }
          }
        }
        items(s.profiles, key = { it.id }) { p ->
          val active = p.id == s.profileId
          val open = p.id == browsing
          Row(
            Modifier.fillMaxWidth()
              .clip(InkLayout.row)
              .background(if (open) c.primaryContainer else c.surface)
              .testTag("model-provider-${p.id}")
              .semantics { selected = active }
              .clickable(role = Role.Button, onClickLabel = if (open) "收起模型" else "展开模型") {
                onBrowse(p.id)
              }
              .heightIn(min = 48.dp)
              .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              p.name,
              Modifier.weight(1f),
              style = MaterialTheme.typography.labelLarge,
              color = if (active) c.primary else c.onSurface,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
            Glyph(
              if (active) "check" else "forward",
              Modifier.size(16.dp),
              if (active) c.primary else c.onSurfaceVariant,
            )
          }
        }
      }
      HorizontalDivider()
      Row(
        Modifier.fillMaxWidth()
          .testTag("manage-model-connections")
          .clickable(role = Role.Button, onClick = onManage)
          .heightIn(min = 48.dp)
          .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
      ) {
        Glyph("connect", Modifier.size(16.dp))
        Text("管理连接", style = MaterialTheme.typography.labelMedium, color = c.primary)
      }
    }
  }
}

@Composable
private fun ProviderModels(
  s: WorkbenchUi,
  provider: Rows.Profile,
  modifier: Modifier,
  onChoose: (String, String) -> Unit,
) {
  val c = MaterialTheme.colorScheme
  val models = remember(provider, s.task?.profileId, s.task?.model) { provider.modelChoices(s.task) }
  val current = if (provider.id == s.profileId) s.modelId.ifBlank { provider.model } else null
  var query by remember { mutableStateOf("") }
  val visible = remember(models, query) {
    if (query.isBlank()) models else models.filter { it.contains(query.trim(), true) }
  }
  val first = models.indexOf(current).coerceAtLeast(0)
  val state = rememberLazyListState(initialFirstVisibleItemIndex = first)
  val searchable = models.size > 7
  Surface(modifier, shape = InkLayout.panel, color = c.surface, shadowElevation = 7.dp) {
    // A shrinking search result should not move the focused field.
    Column((if (searchable) Modifier.fillMaxHeight() else Modifier).padding(4.dp)) {
      if (searchable) {
        InkSearch(query, "搜索模型", Modifier.testTag("model-query")) {
          state.requestScrollToItem(if (it.isBlank()) first else 0)
          query = it
        }
      } else {
        Text(
          "模型 · ${provider.name}",
          Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
          style = MaterialTheme.typography.titleSmall,
          color = c.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      LazyColumn(state = state, modifier = Modifier.fillMaxWidth().testTag("model-options-list")) {
        if (visible.isEmpty()) item {
          Text("没有匹配的模型", Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
        }
        items(visible, key = { it }) { id ->
          ModelChoiceRow(id, current == id, Modifier.testTag("model-option-${provider.id}-$id")) {
            onChoose(provider.id, id)
          }
        }
      }
    }
  }
}

@Composable
internal fun ModelChoiceRow(id: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
  val c = MaterialTheme.colorScheme
  Row(
    modifier.fillMaxWidth()
      .clip(InkLayout.row)
      .background(if (active) c.primaryContainer.copy(alpha = .55f) else Color.Transparent)
      .selectable(selected = active, role = Role.RadioButton, onClick = onClick)
      .heightIn(min = 48.dp)
      .padding(horizontal = 10.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      id,
      Modifier.weight(1f),
      style = MaterialTheme.typography.labelLarge,
      color = if (active) c.primary else c.onSurface,
    )
    if (active) Glyph("check", Modifier.size(17.dp), c.primary)
  }
}
