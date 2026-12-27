package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsNavigationRail(
  current: SettingsPage,
  query: String,
  onQueryChange: (String) -> Unit,
  open: (SettingsPage) -> Unit,
) {
  val sections = listOf(
    "模型与会话" to listOf(
      SettingsPage.CONNECTIONS,
      SettingsPage.SYSTEM_PROMPT,
      SettingsPage.SKILLS,
      SettingsPage.CONTEXT,
    ),
    "模型策略" to listOf(
      SettingsPage.ROUTES,
      SettingsPage.SUBAGENT,
      SettingsPage.COMPACTION,
      SettingsPage.UA,
    ),
    "工作台" to listOf(
      SettingsPage.APPEARANCE,
      SettingsPage.FONT,
      SettingsPage.PHONE_TOOLS,
      SettingsPage.FILES,
      SettingsPage.EXECUTION,
    ),
    "诊断" to listOf(SettingsPage.DIAGNOSTICS),
  )
  val needle = query.trim()
  val colors = MaterialTheme.colorScheme
  Column(
    Modifier
      .width(248.dp)
      .fillMaxHeight()
      .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp)
      .verticalScroll(rememberScrollState())
      .testTag("settings-navigation-rail"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text("设置", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
    Text("模型、指令与工作环境", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    InkSearch(
      value = query,
      hint = "搜索设置",
      modifier = Modifier.testTag("settings-navigation-search"),
      change = onQueryChange,
    )
    sections.forEach { (section, pages) ->
      val visible = pages.filter { page ->
        needle.isBlank() || page.title.contains(needle, ignoreCase = true) ||
          (page == SettingsPage.FILES && "下载 保存 另存为 导出 自动保存 清理 临时文件 缓存".contains(needle))
      }
      if (visible.isNotEmpty()) {
        SectionLabel(section)
        InkGroup {
          visible.forEachIndexed { index, item ->
            if (index > 0) InkRule()
            Surface(
              Modifier.fillMaxWidth().testTag("settings-nav-${item.name}"),
              shape = InkLayout.row,
              color = if (item == current) colors.secondaryContainer.copy(alpha = .78f) else colors.surface,
            ) {
              InkEntry(item.navKind(), item.title, compact = true) { open(item) }
            }
          }
        }
      }
    }
    if (sections.none { (_, pages) -> pages.any { needle.isBlank() || it.title.contains(needle, ignoreCase = true) } }) {
      Text(
        "没有匹配的设置",
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
      )
    }
  }
}

private fun SettingsPage.navKind(): String = when (this) {
  SettingsPage.CONNECTIONS -> "connect"
  SettingsPage.SYSTEM_PROMPT -> "prompt"
  SettingsPage.SKILLS -> "skills"
  SettingsPage.CONTEXT -> "context"
  SettingsPage.ROUTES -> "target"
  SettingsPage.SUBAGENT -> "spark"
  SettingsPage.COMPACTION -> "context"
  SettingsPage.UA -> "identity"
  SettingsPage.APPEARANCE -> "palette"
  SettingsPage.FONT -> "font"
  SettingsPage.PHONE_TOOLS -> "mobile"
  SettingsPage.FILES -> "folder"
  SettingsPage.EXECUTION -> "terminal"
  SettingsPage.DIAGNOSTICS -> "diagnostics"
  else -> "settings"
}
