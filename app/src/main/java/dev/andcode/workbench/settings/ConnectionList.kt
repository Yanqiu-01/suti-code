package dev.andcode.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.andcode.core.Protocol
import dev.andcode.workbench.data.Rows

@Composable
internal fun ConnectionList(
  s: WorkbenchUi,
  query: String,
  change: (String) -> Unit,
  state: androidx.compose.foundation.lazy.LazyListState,
  importAll: () -> Unit,
  edit: (Rows.Profile?) -> Unit,
  choose: (String, String) -> Unit,
  delete: (Rows.Profile) -> Unit,
  openSettings: ((String) -> Unit)? = null,
) {
  val c = MaterialTheme.colorScheme
  val connections = remember(s.profiles, s.task?.profileId, s.task?.model) {
    s.profiles.map { it to it.modelChoices(s.task) }
  }
  val text = query.trim()
  val rows = remember(connections, text) {
    connections.filter { (p, models) ->
      text.isEmpty() || p.name.contains(text, true) || p.baseUrl.contains(text, true) ||
        models.any { it.contains(text, true) }
    }
  }
  var menu by remember { mutableStateOf<String?>(null) }
  var expanded by remember(query, s.runningId, s.runningIds) { mutableStateOf<String?>(null) }
  val current = s.profiles.firstOrNull { it.id == s.profileId }
  val currentRoute = s.currentRouteGroup
  Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
    if (currentRoute != null) {
      val activeNodes = currentRoute.enabledTargets.count { t -> s.profiles.any { it.id == t.profileId } }
      Surface(
        color = c.primaryContainer.copy(alpha = .5f),
        shape = InkLayout.row,
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).testTag("connection-current"),
      ) {
        Row(
          Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Glyph("connect", Modifier.size(20.dp))
          Column(Modifier.weight(1f)) {
            Text(
              "当前路由组 · ${currentRoute.name}",
              style = MaterialTheme.typography.labelLarge,
              color = c.primary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              "${currentRoute.strategy.title()} · $activeNodes 个启用节点",
              style = MaterialTheme.typography.bodySmall,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    } else current?.let { p ->
      Surface(
        color = c.primaryContainer.copy(alpha = .5f),
        shape = InkLayout.row,
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).testTag("connection-current"),
      ) {
        Row(
          Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Glyph("connect", Modifier.size(20.dp))
          Column(Modifier.weight(1f)) {
            Text(
              "当前 · ${p.name}",
              style = MaterialTheme.typography.labelLarge,
              color = c.primary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              s.modelId.ifBlank { p.model },
              style = MaterialTheme.typography.bodySmall,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    }
    InkSearch(query, "搜索名称、地址或模型", Modifier.testTag("connection-query")) { next ->
      if (next != query) state.requestScrollToItem(0)
      change(next)
    }
    Row(
      Modifier.fillMaxWidth().heightIn(min = 48.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        "${rows.size} 个连接",
        Modifier.weight(1f),
        style = MaterialTheme.typography.labelMedium,
        color = c.onSurfaceVariant,
      )
      TextButton(onClick = { edit(null) }, modifier = Modifier.testTag("connection-add")) {
        Text("添加")
      }
      TextButton(onClick = importAll, modifier = Modifier.testTag("connection-import")) {
        Text("导入")
      }
      if (openSettings != null) {
        var options by remember { mutableStateOf(false) }
        Box {
          IconButton(
            onClick = { options = true },
            modifier = Modifier.testTag("connection-options").semantics { contentDescription = "模型设置" },
          ) { Glyph("more", Modifier.size(19.dp)) }
          DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
            for ((label, tag) in listOf(
              "路由组" to "connection-open-routes",
              "子组模型" to "settings-subagent-model",
              "压缩模型" to "settings-compaction-model",
              "请求标识（UA）" to "settings-ua",
            )) {
              DropdownMenuItem(
                text = { Text(label) },
                modifier = Modifier.testTag(tag),
                onClick = { options = false; openSettings(label) },
              )
            }
          }
        }
      }
    }
    if (rows.isEmpty()) EmptyState(if (query.isEmpty()) "暂无模型连接" else "没有匹配的连接")
    LazyColumn(
      state = state,
      modifier = Modifier.weight(1f).testTag("connection-list"),
      verticalArrangement = Arrangement.spacedBy(6.dp),
      contentPadding = PaddingValues(bottom = 16.dp),
    ) {
      rows.forEachIndexed { index, (p, models) ->
        val active = p.id == s.profileId
        val opened = expanded == p.id && models.size > 1
        fun select(id: String) {
          expanded = null
          if (!active || id != s.modelId.ifBlank { p.model }) choose(p.id, id)
        }
        item(key = p.id) {
          Surface(
            shape = InkLayout.row,
            color = if (active) c.primaryContainer.copy(alpha = .3f) else c.surface,
            border =
              if (active) BorderStroke(1.dp, c.primary.copy(alpha = .45f))
              else BorderStroke(.5.dp, c.outlineVariant.copy(alpha = .5f)),
            modifier = Modifier.fillMaxWidth().testTag("connection-card-${p.id}"),
          ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
              Column(
                Modifier.weight(1f)
                  .clickable(
                    enabled = !s.currentTaskRunning && !s.currentTaskLaunching,
                    role = Role.Button,
                    onClickLabel = if (models.size > 1) "选择 ${p.name} 的模型" else "使用 ${p.name}",
                    onClick = {
                      if (models.size == 1) select(models.first())
                      else if (opened) expanded = null
                      else {
                        expanded = p.id
                        state.requestScrollToItem(index)
                      }
                    },
                  )
                  .testTag("connection-select-${p.id}")
                  .padding(start = 14.dp, top = 10.dp, bottom = 10.dp)
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Text(
                    p.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                  if (active)
                    Text("使用中", style = MaterialTheme.typography.labelSmall, color = c.primary)
                  if (models.size > 1) Glyph(if (opened) "up" else "down", Modifier.size(15.dp))
                }
                Text(
                  "${models.size} 个模型 · ${runCatching { Protocol.valueOf(p.protocol).shortTitle() }.getOrDefault(p.protocol)}",
                  style = MaterialTheme.typography.labelSmall,
                  color = c.secondary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.padding(top = 2.dp),
                )
                Text(
                  p.baseUrl,
                  style = MaterialTheme.typography.bodySmall,
                  color = c.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              IconButton(
                onClick = { edit(p) },
                modifier =
                  Modifier.testTag("connection-edit-${p.id}").semantics {
                    contentDescription = "编辑 / 测试 ${p.name}"
                  },
              ) {
                MessageInkImage("message_edit", null, Modifier.size(22.dp))
              }
              Box {
                IconButton(
                  onClick = { menu = p.id },
                  modifier =
                    Modifier.testTag("connection-more-${p.id}").semantics {
                      contentDescription = "更多操作 ${p.name}"
                    },
                ) {
                  Glyph("more", Modifier.size(19.dp))
                }
                DropdownMenu(expanded = menu == p.id, onDismissRequest = { menu = null }) {
                  DropdownMenuItem(
                    text = { Text("删除连接", color = c.error) },
                    enabled = !s.busy,
                    onClick = {
                      menu = null
                      delete(p)
                    },
                    modifier = Modifier.testTag("connection-delete-${p.id}"),
                  )
                }
              }
            }
          }
        }
        if (opened) {
          val matches = if (text.isBlank()) models else models.filter { it.contains(text, true) }
          items(matches.ifEmpty { models }, key = { "model:${p.id}:$it" }) { id ->
            ModelChoiceRow(
              id,
              active && id == s.modelId.ifBlank { p.model },
              Modifier.padding(start = 14.dp).testTag("connection-model-${p.id}-$id"),
            ) { select(id) }
          }
        }
      }
    }
  }
}
