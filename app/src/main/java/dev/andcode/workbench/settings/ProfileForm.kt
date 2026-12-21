package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.andcode.core.ModelCatalog
import dev.andcode.core.Protocol
import dev.andcode.core.ReasoningEffort
import dev.andcode.workbench.data.Rows
import kotlinx.coroutines.launch

@Composable
internal fun ProfileForm(
  profile: Rows.Profile?,
  global: dev.andcode.core.ApiIdentity,
  busy: Boolean,
  notice: String,
  model: WorkbenchModel,
  onSaved: () -> Unit,
) {
  var name by remember(profile?.id) { mutableStateOf(profile?.name.orEmpty()) }
  var url by remember(profile?.id) { mutableStateOf(profile?.baseUrl.orEmpty()) }
  var modelId by remember(profile?.id) { mutableStateOf(profile?.model.orEmpty()) }
  var selectedModels by
    remember(profile?.id) {
      mutableStateOf(profile?.let { ModelCatalog.decode(it.modelsJson, it.model) }.orEmpty())
    }
  var effort by
    remember(profile?.id) {
      mutableStateOf(profile?.reasoningEffort?.takeIf { it in ReasoningEffort.values } ?: "high")
    }
  val sentEffort = effort
  var ua by
    remember(profile?.id) {
      mutableStateOf(UaDraft(profile?.let { model.repo.identities.load(it.id) }))
    }
  var protocol by
    remember(profile?.id) {
      mutableStateOf(profile?.protocol?.let { Protocol.valueOf(it) } ?: Protocol.CHAT)
    }
  // Deliberately not rememberSaveable: a plaintext secret must not enter saved-state Bundles.
  var key by remember(profile?.id) { mutableStateOf("") }
  var visible by remember(profile?.id) { mutableStateOf(false) }
  var revealing by remember(profile?.id) { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  // Probe state belongs to this form and endpoint, never to the running chat.
  val probe = remember(profile?.id, url, protocol, key, ua, global) { Any() }
  val request = remember(probe, name, modelId, effort) { Any() }
  var testing by remember(request) { mutableStateOf(false) }
  var result by remember(request) { mutableStateOf("") }
  var models by remember(probe) { mutableStateOf<List<String>>(emptyList()) }
  var modelMenu by remember(probe) { mutableStateOf(false) }
  DisposableEffect(model, request) {
    onDispose { if (testing) model.cancelProfileTest() }
  }
  val valid =
    ua.valid &&
      name.isNotBlank() &&
      url.isNotBlank() &&
      modelId.isNotBlank() &&
      (key.isNotBlank() || profile != null)
  Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    OutlinedTextField(
      value = name,
      onValueChange = { name = it },
      label = { Text("配置名称") },
      singleLine = true,
      modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
      value = url,
      onValueChange = { url = it.trim() },
      label = { Text("API Base URL") },
      placeholder = {
        Text(
          when (protocol) {
            Protocol.CLAUDE -> "https://api.anthropic.com/v1"
            Protocol.GEMINI -> "https://generativelanguage.googleapis.com/v1beta"
            else -> "https://api.example.com/v1"
          }
        )
      },
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
      singleLine = true,
      modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
      value = key,
      onValueChange = { key = it },
      label = { Text("API Key") },
      placeholder = {
        if (profile != null) Text("留空保留原密钥")
      },
      singleLine = true,
      visualTransformation =
        if (visible) VisualTransformation.None else PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
      trailingIcon = {
        TextButton(
          enabled = !revealing,
          onClick = {
            if (visible) {
              visible = false
            } else if (key.isEmpty() && profile != null) {
              revealing = true
              scope.launch {
                val saved = runCatching { model.repo.profileKey(profile.id) }.getOrDefault("")
                if (saved.isNotEmpty()) key = saved
                visible = true
                revealing = false
              }
            } else {
              visible = true
            }
          },
        ) {
          Text(if (visible) "隐藏" else "显示")
        }
      },
      modifier = Modifier.fillMaxWidth(),
    )
    Text("协议", style = MaterialTheme.typography.titleSmall)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilterChip(
          selected = protocol == Protocol.CHAT,
          onClick = { protocol = Protocol.CHAT },
          label = { Text(Protocol.CHAT.title()) },
        )
        FilterChip(
          selected = protocol == Protocol.RESPONSES,
          onClick = { protocol = Protocol.RESPONSES },
          label = { Text(Protocol.RESPONSES.title()) },
        )
      }
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilterChip(
          selected = protocol == Protocol.CLAUDE,
          onClick = { protocol = Protocol.CLAUDE },
          label = { Text(Protocol.CLAUDE.title()) },
        )
        FilterChip(
          selected = protocol == Protocol.GEMINI,
          onClick = { protocol = Protocol.GEMINI },
          label = { Text(Protocol.GEMINI.title()) },
        )
      }
    }
    UaSelector(ua, global, !testing && !busy) {
      ua = it
      result = ""
      models = emptyList()
      modelMenu = false
    }
    Text("模型", style = MaterialTheme.typography.titleSmall)
    OutlinedTextField(
      value = modelId,
      onValueChange = { modelId = it.trim() },
      label = { Text("模型 ID") },
      singleLine = true,
      modifier = Modifier.fillMaxWidth(),
    )
    TextButton(
      onClick = {
        if (modelId.isNotBlank()) selectedModels = (selectedModels + modelId.trim()).distinct()
      },
      enabled = modelId.isNotBlank(),
    ) {
      Text("添加此模型")
    }
    selectedModels.forEach { id ->
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = id == modelId, onClick = { modelId = id })
        Text(id, Modifier.weight(1f), maxLines = 2)
        TextButton(
          onClick = {
            selectedModels = selectedModels - id
            if (modelId == id) modelId = selectedModels.firstOrNull().orEmpty()
          }
        ) {
          Text("移除")
        }
      }
    }
    Text("思考强度", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      ReasoningEffort.values.forEach { value ->
        FilterChip(
          selected = effort == value,
          onClick = { effort = value },
          label = { Text(value) },
        )
      }
    }
    Box {
      OutlinedButton(
        enabled =
          ua.valid &&
            !testing &&
            !busy &&
            url.isNotBlank() &&
            (key.isNotBlank() || profile != null),
        onClick = {
          testing = true
          result = "正在读取模型列表…"
          model.testProfile(
            profile?.id,
            name,
            url,
            modelId,
            protocol,
            key,
            true,
            sentEffort,
            ua.choice(),
            onRetry = { result = it },
          ) { message, list ->
            result = message
            models = list
            testing = false
            modelMenu = list.isNotEmpty()
          }
        },
      ) {
        Text("获取模型列表")
      }
    }
    if (models.isNotEmpty() && !testing) {
      TextButton(onClick = { modelMenu = true }) { Text("从已获取的列表选择") }
    }
    if (modelMenu) {
      var query by remember { mutableStateOf("") }
      val matches = remember(models, query) { models.filter { it.contains(query.trim(), true) } }
      AlertDialog(
        onDismissRequest = { modelMenu = false },
        title = { Text("选择模型 · ${selectedModels.size}/300") },
        text = {
          Column(Modifier.fillMaxWidth()) {
            OutlinedTextField(query, { query = it }, singleLine = true,
              label = { Text("搜索模型 ID") }, modifier = Modifier.fillMaxWidth())
            if (matches.isEmpty()) Text("没有匹配的模型", Modifier.padding(vertical = 16.dp))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
              items(matches, key = { it }) { id ->
                val selected = id in selectedModels
                TextButton(
                  enabled = selected || selectedModels.size < 300,
                  modifier = Modifier.fillMaxWidth(),
                  onClick = {
                    if (selected) {
                      selectedModels = selectedModels - id
                      if (modelId == id) modelId = selectedModels.firstOrNull().orEmpty()
                    } else {
                      selectedModels = selectedModels + id
                      if (modelId.isBlank()) modelId = id
                    }
                  },
                ) { Text((if (selected) "✓  " else "＋  ") + id, Modifier.fillMaxWidth()) }
              }
            }
          }
        },
        confirmButton = { TextButton(onClick = { modelMenu = false }) { Text("完成选择") } },
      )
    }
    HorizontalDivider()
    if (testing) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LinearProgressIndicator(Modifier.weight(1f).testTag("profile-request-progress"))
        TextButton(onClick = {
          model.cancelProfileTest()
          testing = false
          result = "已取消请求"
        }) { Text("取消请求") }
      }
    }
    if (result.isNotBlank())
      Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
      ) {
        Text(result, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(14.dp))
      }
    if (notice.isNotBlank())
      Surface(color = MaterialTheme.colorScheme.errorContainer) {
        Text(notice, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
      }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      OutlinedButton(
        enabled = valid && !testing && !busy,
        modifier = Modifier.weight(1f),
        onClick = {
          testing = true
          result = "正在测试连接…"
          model.testProfile(
            profile?.id,
            name,
            url,
            modelId,
            protocol,
            key,
            false,
            sentEffort,
            ua.choice(),
            onRetry = { result = it },
          ) { message, _ ->
            result = message
            testing = false
          }
        },
      ) {
        Text("测试连接")
      }
      Button(
        enabled = valid && !testing && !busy,
        modifier = Modifier.weight(1f),
        onClick = {
          model.saveProfile(
            profile?.id,
            name,
            url,
            modelId,
            protocol,
            key,
            null,
            (selectedModels + modelId).distinct(),
            sentEffort,
            ua.choice(),
          ) {
            key = ""
            onSaved()
          }
        },
      ) {
        Text("保存")
      }
    }
    Spacer(Modifier.height(12.dp))
  }
}
