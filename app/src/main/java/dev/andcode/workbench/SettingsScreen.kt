package dev.andcode.workbench

import androidx.compose.foundation.selection.toggleable

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.andcode.workbench.data.Rows

internal enum class SettingsPage(val title:String) {
 HOME("设置"), CONNECTIONS("模型连接"), ROUTES("路由组"), SUBAGENT("子组模型"), COMPACTION("压缩模型"),
 UA("请求标识（UA）"), PHONE_TOOLS("手机工具"), FILES("文件与存储"), EXECUTION("运行环境"), DIAGNOSTICS("运行诊断"),
 APPEARANCE("外观"), FONT("字体库"), CONTEXT("上下文"), SKILLS("Skills"), SYSTEM_PROMPT("系统提示词");
 companion object {
  fun fromTitle(raw:String):SettingsPage = when(raw) {
   "手机与网络" -> PHONE_TOOLS
   "运行诊断 / 刷新率" -> DIAGNOSTICS
   "编程环境" -> EXECUTION
   else -> entries.firstOrNull { it.title==raw } ?: HOME
  }
 }
}

@Composable
fun SettingsScreen(

  s: WorkbenchUi,
  model: WorkbenchModel,
  onChooseBackground: () -> Unit,
  onChooseFont: () -> Unit,
  onClose: () -> Unit,
  startPage: String = "设置",
  wallpaper: androidx.compose.ui.graphics.ImageBitmap? = null,
) {
  val initialPage = SettingsPage.fromTitle(startPage)
  var page by rememberSaveable(startPage) { mutableStateOf(initialPage) }
  var importing by remember { mutableStateOf(false) }
  var editor by remember { mutableStateOf(false) }
  var selected by remember { mutableStateOf<Rows.Profile?>(null) }
  var deleting by remember { mutableStateOf<Rows.Profile?>(null) }
  var routeEditor by remember { mutableStateOf(false) }
  var editingRoute by remember { mutableStateOf<dev.andcode.core.RouteGroupSpec?>(null) }
  var deletingRoute by remember { mutableStateOf<dev.andcode.core.RouteGroupSpec?>(null) }
  var query by rememberSaveable { mutableStateOf("") }
  var settingsQuery by rememberSaveable(startPage) { mutableStateOf("") }
  val connections = rememberLazyListState()
  var pageStack by rememberSaveable(startPage) { mutableStateOf(emptyList<String>()) }
  fun openPage(next: SettingsPage) {
    if (next == page) return
    pageStack = pageStack + page.title
    page = next
  }
  fun showRouteGroups() { openPage(SettingsPage.ROUTES) }
  fun selectRailPage(next: SettingsPage) {
    if (next == page && !editor && !routeEditor && !importing) return
    page = next
    pageStack = emptyList()
    importing = false
    editor = false
    routeEditor = false
    selected = null
    editingRoute = null
    settingsQuery = ""
  }
   val roleState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
   LaunchedEffect(page) { if (page == SettingsPage.SKILLS) model.refreshSkills() }

  fun back() {
    when {
      importing -> importing = false
      editor -> editor = false
      routeEditor -> routeEditor = false
      page == initialPage && pageStack.isEmpty() -> onClose()
      else -> {
        val parent = pageStack.lastOrNull()
        if (parent == null) page = initialPage
        else {
          page = SettingsPage.fromTitle(parent)
          pageStack = pageStack.dropLast(1)
        }
      }
    }
  }
  Dialog(
    onDismissRequest = ::back,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    HighRefreshDialogWindow()
    Surface(
      Modifier.fillMaxSize().systemBarsPadding().imePadding(),
      color = MaterialTheme.colorScheme.background,
    ) {
      BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 900.dp
        Row(
          Modifier.fillMaxSize(),
          horizontalArrangement = if (wide) Arrangement.Start else Arrangement.Center,
        ) {
          if (wide && !importing && !editor && !routeEditor) {
            SettingsNavigationRail(
              current = page,
              query = settingsQuery,
              onQueryChange = { settingsQuery = it },
              open = ::selectRailPage,
            )
          }
          Column(
            Modifier
              .then(if (wide) Modifier.weight(1f) else Modifier.widthIn(max = 680.dp).fillMaxWidth())
              .fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            when {
          importing ->
            ProviderImportPane(s.profiles, s.busy, model::importProfiles) {
              importing = false
              query = ""
            }
           page == SettingsPage.DIAGNOSTICS -> DiagnosticsPane(model.diagnostics, ::back)
           page == SettingsPage.EXECUTION -> ExecutionSettings(model, ::back)
           page == SettingsPage.SKILLS -> SkillsSettings(
             skills = s.skills,
             loading = s.skillsLoading,
             locked = s.busy || s.projectLoading || s.anyTaskRunning,
             notice = s.notice,
             onRefresh = model::refreshSkills,
             onSave = model::saveSkill,
             onToggle = model::setSkillEnabled,
             onDelete = model::deleteSkill,
             onBack = ::back,
           )
           page == SettingsPage.SYSTEM_PROMPT ->
            SystemPromptPane(
              s.customSystem,
              s.busy || s.projectLoading || s.anyTaskRunning,
              model::saveCustomPrompt,
              ::back,
            )
          else ->
            Column(Modifier.widthIn(max = 680.dp).fillMaxSize()) {
              PageHeading(
                when {
                  editor -> if (selected == null) "添加 API 配置" else "编辑 API 配置"
                  routeEditor -> if (editingRoute == null) "新建路由组" else "编辑路由组"
                  else -> page.title
                },
                ::back,
                "settings-back",
              )
              when {
                editor ->
                  ProfileForm(
                    selected,
                    s.defaultUa,
                    s.busy,
                    s.notice,
                    model,
                  ) {
                    editor = false
                  }
                routeEditor ->
                  RouteGroupEditorPane(
                    s = s,
                    existing = editingRoute,
                    model = model,
                    onDone = { routeEditor = false },
                  )
                page == SettingsPage.HOME -> SettingsIndex(s, model::setManualApproval) { openPage(SettingsPage.fromTitle(it)) }
                page == SettingsPage.UA ->
                  DefaultUaPane(s.defaultUa) {
                    model.setDefaultUa(it)
                    back()
                  }
                page == SettingsPage.FILES -> FileStorageSettings(model, s.events)
                page == SettingsPage.PHONE_TOOLS -> PhoneToolsPanel(s, model::selectPhoneAccess, model::cancelTask)
                page == SettingsPage.CONNECTIONS ->
                  ConnectionList(
                    s,
                    query,
                    { query = it },
                    connections,
                    { importing = true },
                    {
                      selected = it
                      editor = true
                    },
                    model::selectProfile,
                    { deleting = it },
                    openSettings = { openPage(SettingsPage.fromTitle(it)) },
                  )
                page == SettingsPage.ROUTES ->
                  RouteGroupListPane(
                    s = s,
                    onCreate = {
                      editingRoute = null
                      routeEditor = true
                    },
                    onEdit = {
                      editingRoute = it
                      routeEditor = true
                    },
                    onSelect = { group ->
                      val firstModel =
                        group.enabledTargets.firstOrNull { t -> s.profiles.any { it.id == t.profileId } }?.model
                          ?: group.targets.firstOrNull()?.model.orEmpty()
                      model.selectProfile(dev.andcode.core.RouteGroupIds.toProfileId(group.id), firstModel)
                    },
                    onResetHealth = { model.resetRouteGroupHealth(it.id) },
                    onDelete = { deletingRoute = it },
                    onTest = model::testRouteGroup,
                    onCancelTest = model::cancelProfileTest,
                  )
                page == SettingsPage.SUBAGENT || page == SettingsPage.COMPACTION -> roleState.SaveableStateProvider(page.title) {
                  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    if (page == SettingsPage.SUBAGENT) {
                      RoleModelCard(
                        followLabel = "跟随主对话", s = s, current = s.subagentModel,
                        editable = !s.busy, tagPrefix = "subagent-model",
                        onOpenRouteGroups = ::showRouteGroups, onSave = model::saveSubagentModel,
                      )
                    } else {
                      RoleModelCard(
                        followLabel = "跟随当前", s = s, current = s.compactionModel,
                        editable = !s.busy, tagPrefix = "compaction-model", allowEffortOnFollow = true,
                        onOpenRouteGroups = ::showRouteGroups, onSave = model::saveCompactionModel,
                      )
                    }
                  }
                }
                page == SettingsPage.FONT -> FontCatalogPane(s, model::downloadFont, model::selectFont)
                page == SettingsPage.CONTEXT ->
                  Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)
                  ) {
                    ContextSettings(s) { w, a, p, r, sum ->
                      model.saveContextPolicy(w, a, p, r, sum)
                    }
                  }
                else -> AppearancePane(s, model, onChooseBackground, onChooseFont, wallpaper) {
                  openPage(SettingsPage.FONT)
                }
              }
            }
        }
          }
        }
      }
    }
  }
  deleting?.let { p ->
    AlertDialog(
      onDismissRequest = { deleting = null },
      title = { Text("删除 ${p.name}？") },
      text = { Text("同时删除已存 API Key。历史任务保留模型和地址。") },
      confirmButton = {
        TextButton(
          enabled = !s.busy,
          onClick = {
            model.deleteProfile(p.id)
            deleting = null
          },
          modifier = Modifier.testTag("confirm-delete-connection"),
        ) {
          Text("删除")
        }
      },
      dismissButton = {
        TextButton(
          onClick = { deleting = null },
          modifier = Modifier.testTag("cancel-delete-connection"),
        ) {
          Text("取消")
        }
      },
    )
  }
  deletingRoute?.let { g ->
    AlertDialog(
      onDismissRequest = { deletingRoute = null },
      title = { Text("删除路由组「${g.name}」？") },
      text = { Text("保留供应商连接。") },
      confirmButton = {
        TextButton(
          enabled = !s.busy,
          onClick = {
            model.deleteRouteGroup(g.id)
            deletingRoute = null
          },
          modifier = Modifier.testTag("confirm-delete-route-group"),
        ) {
          Text("删除")
        }
      },
      dismissButton = {
        TextButton(
          onClick = { deletingRoute = null },
          modifier = Modifier.testTag("cancel-delete-route-group"),
        ) {
          Text("取消")
        }
      },
    )
  }
}

@Composable
internal fun SettingsIndex(
  s: WorkbenchUi,
  onManualApproval: (Boolean) -> Unit = {},
  open: (String) -> Unit,
) {
  val c = MaterialTheme.colorScheme
  Column(
    Modifier.fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = InkLayout.gutter, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    SectionLabel("模型与会话")
    InkGroup {
      InkEntry("connect", "模型连接", modifier = Modifier.testTag("settings-connections")) { open("模型连接") }
      InkRule()
      SystemPromptSettingsEntry(s.customSystem) { open("系统提示词") }
      InkRule()
      InkEntry("skills", "Skills", modifier = Modifier.testTag("settings-skills")) { open("Skills") }
      InkRule()
      InkEntry("context", "上下文") { open("上下文") }
    }
    SectionLabel("模型策略")
    InkGroup {
      InkEntry("target", "路由组", modifier = Modifier.testTag("settings-routes")) { open("路由组") }
      InkRule()
      InkEntry("spark", "子组模型", modifier = Modifier.testTag("settings-subagent-model")) { open("子组模型") }
      InkRule()
      InkEntry("context", "压缩模型", modifier = Modifier.testTag("settings-compaction-model")) { open("压缩模型") }
      InkRule()
      InkEntry("identity", "请求标识（UA）", modifier = Modifier.testTag("settings-ua")) { open("请求标识（UA）") }
    }
    SectionLabel("工具与执行")
    InkGroup {
      InkEntry("palette", "外观") { open("外观") }
      InkRule()
      InkEntry("mobile", "手机工具", modifier = Modifier.testTag("settings-phone-tools")) { open("手机工具") }
      InkRule()
      InkEntry("folder", "文件与存储", modifier = Modifier.testTag("settings-file-storage")) { open("文件与存储") }
      InkRule()
      InkEntry("terminal", "运行环境") { open("运行环境") }
      InkRule()
      Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
          .testTag("manual-approval-toggle")
          .toggleable(s.manualApproval, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onManualApproval)
          .padding(start = 15.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        InkBadge("activity")
        Text("命令与补丁审批", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
          fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, maxLines = 1,
          overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Switch(checked = s.manualApproval, onCheckedChange = null)
      }
    }
    SectionLabel("诊断")
    InkGroup {
      InkEntry("diagnostics", "运行诊断") { open("运行诊断") }
    }
    Text(
      "Suti-Code ${BuildConfig.VERSION_NAME}",
      style = MaterialTheme.typography.labelMedium,
      color = c.onSurfaceVariant,
      modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 12.dp),
    )
  }
}

@Composable
internal fun SystemPromptSettingsEntry(custom: String, onOpen: () -> Unit) {
  InkEntry(
    "prompt",
    "系统提示词",
    modifier = Modifier.testTag("settings-system-prompt-entry"),
    onClick = onOpen,
  )
}
