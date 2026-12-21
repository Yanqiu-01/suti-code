package dev.andcode.workbench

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
  var page by rememberSaveable(startPage) { mutableStateOf(startPage) }
  var importing by remember { mutableStateOf(false) }
  var editor by remember { mutableStateOf(false) }
  var selected by remember { mutableStateOf<Rows.Profile?>(null) }
  var deleting by remember { mutableStateOf<Rows.Profile?>(null) }
  var routeEditor by remember { mutableStateOf(false) }
  var editingRoute by remember { mutableStateOf<dev.andcode.core.RouteGroupSpec?>(null) }
  var deletingRoute by remember { mutableStateOf<dev.andcode.core.RouteGroupSpec?>(null) }
  var query by rememberSaveable { mutableStateOf("") }
  val connections = rememberLazyListState()
  var routeParent by rememberSaveable(startPage) { mutableStateOf("模型连接") }
  fun showRouteGroups() {
    routeParent = page
    page = "路由组"
  }
   val roleState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
   LaunchedEffect(page) { if (page == "Skills") model.refreshSkills() }
  fun back() {
    when {
      importing -> importing = false
      editor -> editor = false
      routeEditor -> routeEditor = false
      page == startPage -> onClose()
      page == "字体库" -> page = "外观"
      page == "路由组" -> page = routeParent
      page == "子组模型" || page == "压缩模型" || page == "请求标识（UA）" -> page = "模型连接"
      else -> page = startPage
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
      Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        when {
          importing ->
            ProviderImportPane(s.profiles, s.busy, model::importProfiles) {
              importing = false
              query = ""
            }
           page == "运行诊断 / 刷新率" -> DiagnosticsPane(model.diagnostics, ::back)
           page == "编程环境" -> ExecutionSettings(model, ::back)
           page == "Skills" -> SkillsSettings(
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
           page == "系统提示词" ->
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
                  else -> page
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
                page == "设置" -> SettingsIndex(s, model::setManualApproval) { page = it }
                page == "请求标识（UA）" ->
                  DefaultUaPane(s.defaultUa) {
                    model.setDefaultUa(it)
                    back()
                  }
                page == "手机与网络" -> PhoneToolsPanel(s, model::selectPhoneAccess, model::cancelTask)
                page == "模型连接" ->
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
                    openSettings = { if (it == "路由组") showRouteGroups() else page = it },
                  )
                page == "路由组" ->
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
                page == "子组模型" || page == "压缩模型" -> roleState.SaveableStateProvider(page) {
                  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    if (page == "子组模型") {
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
                page == "字体库" -> FontCatalogPane(s, model::downloadFont, model::selectFont)
                page == "上下文" ->
                  Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)
                  ) {
                    ContextSettings(s) { w, a, p, r, sum ->
                      model.saveContextPolicy(w, a, p, r, sum)
                    }
                  }
                else -> AppearancePane(s, model, onChooseBackground, onChooseFont, wallpaper) {
                  page = "字体库"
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
      InkEntry(
        "connect",
        "模型连接",
        modifier = Modifier.testTag("settings-connections"),
      ) {
        open("模型连接")
      }
       InkRule()
       SystemPromptSettingsEntry(s.customSystem) { open("系统提示词") }
       InkRule()
       InkEntry("skills", "Skills", modifier = Modifier.testTag("settings-skills")) { open("Skills") }
       InkRule()
       InkEntry("context", "上下文") { open("上下文") }
    }
    SectionLabel("工作台")
    InkGroup {
      InkEntry("palette", "外观") { open("外观") }
      InkRule()
      InkEntry("mobile", "手机与网络", modifier = Modifier.testTag("settings-phone-tools")) {
        open("手机与网络")
      }
      InkRule()
      InkEntry("terminal", "编程环境") { open("编程环境") }
      InkRule()
      Row(
        Modifier.fillMaxWidth().padding(start = 15.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        InkBadge("activity")
        Text("命令与补丁审批", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Switch(
          checked = s.manualApproval,
          onCheckedChange = onManualApproval,
          modifier = Modifier.testTag("manual-approval-toggle"),
        )
      }
      InkRule()
      InkEntry("diagnostics", "运行诊断 / 刷新率") { open("运行诊断 / 刷新率") }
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
