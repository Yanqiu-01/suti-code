package dev.andcode.workbench

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.andcode.workbench.data.DirectoryScope
import dev.andcode.workbench.data.Rows

// Drawer and tablet rail share an opaque base beneath their own wallpaper.
internal fun sidebarContainerColor(colors: ColorScheme) =
  colors.surfaceContainerLow.copy(alpha = 1f)

@Composable
internal fun WorkbenchSidebar(
  s: WorkbenchUi,
  modifier: Modifier = Modifier,
  onNewConversation: () -> Unit,
  onOpenTask: (Rows.Task) -> Unit,
  onManageProjects: () -> Unit,
  onBrowse: () -> Unit,
  onSettings: () -> Unit,
  onDeleteTask: (Rows.Task) -> Unit,
  onHistory: () -> Unit = {},
  onChanges: () -> Unit = {},
  onFiles: () -> Unit = {},
  onRunning: () -> Unit = {},
  background: androidx.compose.ui.graphics.ImageBitmap? = null,
  rail: Boolean = false,
  overlay: Boolean = false,
  onCopyId: (String) -> Unit = {},
) {
  val c = MaterialTheme.colorScheme
  val armed = rememberSaveable { mutableStateOf<String?>(null) }
  val order = rememberSidebarOrder()
  val byId = remember(s.recentTasks) { s.recentTasks.associateBy { it.id } }
  val orderedIds = order.ids(byId.keys.toList())
  Surface(
    color = sidebarContainerColor(c),
    contentColor = c.onSurface,
    modifier = modifier.fillMaxHeight().testTag("workbench-sidebar"),
  ) {
    Box(Modifier.fillMaxSize()) {
      if (background != null) {
        BackdropImage(
          background,
          s.backgroundFrost,
          "侧边栏背景",
          Modifier.fillMaxSize().testTag("sidebar-background-image"),
          sidebar = true,
        )
      }
      Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
        if (!rail)
          Row(
            Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
              Glyph("brand", Modifier.size(27.dp))
            }
            Column(Modifier.weight(1f)) {
              Text(
                "AndCode",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
              )
            }
          }
        FilledTonalButton(
          colors =
            ButtonDefaults.filledTonalButtonColors(
              containerColor = c.primaryContainer.copy(alpha = .72f),
              contentColor = c.onPrimaryContainer,
            ),
          onClick = onNewConversation,
          enabled = !s.busy && !s.projectLoading,
          modifier =
            Modifier.fillMaxWidth()
              .padding(top = 6.dp)
              .heightIn(min = 48.dp)
              .testTag("sidebar-new-chat"),
          shape = RoundedCornerShape(12.dp),
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        ) {
          Glyph("new", Modifier.size(20.dp), c.onPrimaryContainer)
          Spacer(Modifier.width(10.dp))
          Text(
            "新建会话",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Medium,
          )
          Spacer(Modifier.weight(1f))
        }
        LazyColumn(
          Modifier.weight(1f).fillMaxWidth().padding(top = 10.dp).testTag("sidebar-list"),
          state = order.list,
          verticalArrangement = Arrangement.spacedBy(2.dp),
          contentPadding = PaddingValues(bottom = 10.dp),
        ) {
          if (s.otherRunningIds.isNotEmpty())
            item(key = "running") {
              val count = s.activeRunningIds.size
              TextButton(onClick = onRunning, modifier = Modifier.fillMaxWidth()) {
                Text(if (count > 1) "切换运行中的会话（$count）" else "返回运行中的会话")
              }
            }
          item(key = "current-workspace") {
            val project = s.project
            val home = project?.let(DirectoryScope::isHome) == true
            val title =
              when {
                home -> "主目录"
                project == null -> "切换工作区"
                else -> project.name
              }
            Text(
              "工作区",
              Modifier.padding(start = 10.dp, top = 10.dp, bottom = 8.dp),
              style = MaterialTheme.typography.bodySmall,
              color = c.onSurfaceVariant,
            )
            Row(
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.surfaceVariant.copy(alpha = .78f))
                .clickable(
                  role = Role.Button,
                  onClickLabel = "切换工作区或导入项目",
                  onClick = onManageProjects,
                )
                .testTag("sidebar-current-workspace")
                .heightIn(min = 46.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
              Glyph(if (home) "home" else "workspace", Modifier.size(19.dp))
              Text(
                title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = c.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              Glyph("down", Modifier.size(15.dp))
            }
          }
          if (s.project != null && !s.browseOnly)
            item(key = "workspace-files") {
              CompactSidebarEntry(
                "folder",
                "工作区文件",
                c.secondary,
                onFiles,
                Modifier.testTag("sidebar-workspace-files"),
                selected = s.tab == 1 && !overlay,
              )
            }
          if (s.project != null && !s.browseOnly)
            item(key = "changes") {
              val count =
                remember(s.patches) {
                  s.patches.filter { it.status == "PENDING" }.distinctBy { it.path }.size
                }
              CompactSidebarEntry(
                "diff",
                "变更",
                c.primary,
                onChanges,
                Modifier.testTag("sidebar-changes"),
                count.takeIf { it > 0 }?.toString(),
                selected = s.tab == 2 && !overlay,
              )
            }
          item(key = "recent-header") {
            Row(
              Modifier.fillMaxWidth()
                .padding(start = 10.dp, top = 8.dp, bottom = 3.dp)
                .heightIn(min = 42.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                "最近会话",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
              )
              if (order.manual && orderedIds.size > 1)
                TextButton(onClick = { order.save(emptyList()) }, enabled = order.held == null,
                  modifier = Modifier.testTag("sidebar-reset-order"), contentPadding = PaddingValues(horizontal = 6.dp)) {
                  Text("按时间", style = MaterialTheme.typography.bodySmall)
                }
              if (s.project != null || s.recentTasks.isNotEmpty())
                TextButton(
                  onClick = onHistory,
                  modifier = Modifier.testTag("sidebar-history"),
                  contentPadding = PaddingValues(horizontal = 10.dp),
                ) {
                  Text("历史", style = MaterialTheme.typography.bodySmall)
                }
            }
          }
          if (s.recentTasks.isEmpty())
            item(key = "recent-empty") {
              Text(
                "暂无会话",
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
                modifier = Modifier.padding(start = 10.dp, top = 8.dp, bottom = 12.dp),
              )
            }
          items(orderedIds.mapNotNull(byId::get), key = { "sidebar-task-${it.id}" }) { task ->
            val status = when {
              s.isTaskRunning(task.id) -> "运行中"
              task.state in setOf("WAITING_APPROVAL", "FAILED", "INTERRUPTED") -> stateLabel(task.state)
              else -> null
            }
            val workspace = if (task.projectId != s.project?.id)
              s.projects.firstOrNull { it.id == task.projectId }?.name else null
            ConversationEntry(
              task,
              listOfNotNull(status, workspace, formatTime(task.updated)).joinToString(" · "),
              s.task?.id == task.id && s.tab == 0 && !overlay,
              s.canDelete(task),
              armed,
              { onOpenTask(task) },
              { onDeleteTask(task) },
              short = true,
              onCopyId = onCopyId,
              sidebarOrder = order,
              recentIds = orderedIds,
            )
          }
        }
        HorizontalDivider(
          Modifier.padding(vertical = 6.dp),
          color = c.outlineVariant.copy(alpha = .45f),
        )
        CompactSidebarEntry(
          "phone",
          "手机文件",
          c.onSurface,
          onBrowse,
          Modifier.testTag("sidebar-phone-files"),
        )
        CompactSidebarEntry(
          "settings",
          "设置",
          c.onSurface,
          onSettings,
          Modifier.testTag("sidebar-settings"),
        )
      }
    }
  }
}

@Composable
internal fun sidebarSelectionColor(selected: Boolean): androidx.compose.ui.graphics.Color {
  val fill = MaterialTheme.colorScheme.primaryContainer
  return animateColorAsState(
    targetValue = fill.copy(alpha = if (selected) 1f else 0f),
    animationSpec = tween(180),
    label = "sidebar-selection",
  ).value
}

@Composable
private fun CompactSidebarEntry(
  kind: String,
  title: String,
  tint: androidx.compose.ui.graphics.Color,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  badge: String? = null,
  selected: Boolean = false,
) {
  val c = MaterialTheme.colorScheme
  val rowColor = sidebarSelectionColor(selected)
  Row(
    modifier
      .fillMaxWidth()
      .clip(InkLayout.row)
      .background(rowColor)
      .semantics { this.selected = selected }
      .heightIn(min = 48.dp)
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = 14.dp, vertical = 7.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(11.dp),
  ) {
    Glyph(kind, Modifier.size(20.dp), tint)
    Text(
      title,
      Modifier.weight(1f),
      style = MaterialTheme.typography.titleSmall,
      fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
      color = if (selected) c.onPrimaryContainer else c.onSurface,
    )
    if (badge != null)
      Surface(color = c.tertiaryContainer, shape = CircleShape) {
        Text(
          badge,
          Modifier.testTag("pending-changes").padding(horizontal = 8.dp, vertical = 2.dp),
          style = MaterialTheme.typography.labelSmall,
          color = c.onTertiaryContainer,
        )
      }
  }
}
