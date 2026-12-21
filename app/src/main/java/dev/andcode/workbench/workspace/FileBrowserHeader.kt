package dev.andcode.workbench

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun FileBrowserHeader(
  s: WorkbenchUi,
  folder: String,
  count: Int,
  content: Boolean,
  filter: String,
  changeFolder: (String) -> Unit,
  changeFilter: (String) -> Unit,
  changeMode: (Boolean) -> Unit,
  changeQuery: (String) -> Unit,
  search: () -> Unit,
  phone: () -> Unit,
  diagnose: () -> Unit,
  create: () -> Unit,
  creating: Boolean = false,
  submitFile: (String) -> Unit = {},
) {
  val c = MaterialTheme.colorScheme
  var menu by remember { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth().padding(horizontal = InkLayout.gutter)) {
    Row(
      Modifier.fillMaxWidth().heightIn(min = 56.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      val crumbs = rememberScrollState()
      LaunchedEffect(folder, crumbs.maxValue) { crumbs.scrollTo(crumbs.maxValue) }
      Row(
        Modifier.weight(1f).horizontalScroll(crumbs),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = { changeFolder("") },
          modifier = Modifier.semantics { contentDescription = "根目录" },
        ) {
          Glyph("home", Modifier.size(20.dp), c.primary)
        }
        var prefix = ""
        folder
          .split('/')
          .filter { it.isNotBlank() }
          .forEach { name ->
            prefix = if (prefix.isBlank()) name else "$prefix/$name"
            val path = prefix
            Glyph("forward", Modifier.size(12.dp), c.onSurfaceVariant)
            TextButton(onClick = { changeFolder(path) }) { Text(name, maxLines = 1) }
          }
        Text(
          "$count 项",
          Modifier.padding(horizontal = 6.dp),
          style = MaterialTheme.typography.labelMedium,
          color = c.onSurfaceVariant,
        )
      }
      IconButton(
        onClick = create,
        enabled = !s.busy,
        modifier = Modifier.testTag("file-create").semantics {
          contentDescription = if (creating) "取消新建" else "新建文件"
        },
      ) {
        Glyph(if (creating) "close" else "new", Modifier.size(21.dp), c.primary)
      }
      Box {
        IconButton(
          onClick = { menu = true },
          modifier = Modifier.testTag("file-more").semantics { contentDescription = "更多文件操作" },
        ) {
          Glyph("more", Modifier.size(21.dp), c.onSurfaceVariant)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
          DropdownMenuItem(
            text = { Text("手机文件") },
            leadingIcon = { Glyph("phone") },
            onClick = {
              menu = false
              phone()
            },
          )
          DropdownMenuItem(
            text = { Text("工作区诊断") },
            leadingIcon = { Glyph("diagnostics") },
            onClick = {
              menu = false
              diagnose()
            },
          )
        }
      }
    }
    if (creating) {
      NewFileInput(folder, s.busy, submitFile)
      return@Column
    }
    Row(
      Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      if (content)
        InkSearch(s.query, "搜索内容", Modifier.weight(1f).testTag("file-query"), changeQuery)
      else InkSearch(filter, "搜索文件", Modifier.weight(1f).testTag("file-filter"), changeFilter)
      var choose by remember { mutableStateOf(false) }
      Box {
        TextButton(
          onClick = { choose = true },
          enabled = !s.busy,
          modifier = Modifier.testTag("file-search-mode"),
          contentPadding = PaddingValues(horizontal = 6.dp),
        ) {
          Text(if (content) "内容" else "文件名", maxLines = 1)
          Glyph("down", Modifier.size(14.dp))
        }
        DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
          listOf("文件名", "文件内容").forEachIndexed { i, label ->
            DropdownMenuItem(
              text = { Text(label) },
              onClick = {
                choose = false
                changeMode(i == 1)
              },
            )
          }
        }
      }
      if (content)
        IconButton(
          onClick = search,
          enabled = s.query.isNotBlank() && !s.busy,
          modifier = Modifier.testTag("file-search").semantics { contentDescription = "查找" },
        ) {
          Glyph("forward", Modifier.size(19.dp), c.primary)
        }
    }
  }
}

@Composable
private fun NewFileInput(folder: String, busy: Boolean, submit: (String) -> Unit) {
  val prefix = if (folder.isEmpty()) "" else "$folder/"
  var path by rememberSaveable(prefix, stateSaver = TextFieldValue.Saver) {
    mutableStateOf(TextFieldValue(prefix, TextRange(prefix.length)))
  }
  val name = path.text.trim()
  val valid = !busy && name.isNotEmpty() && !name.endsWith('/') && !name.endsWith('\\')
  val focus = remember { FocusRequester() }
  Row(
    Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    OutlinedTextField(
      value = path,
      onValueChange = { path = it },
      modifier = Modifier.weight(1f).focusRequester(focus).testTag("file-new-path"),
      label = { Text("相对路径") },
      singleLine = true,
      shape = InkLayout.row,
      textStyle = MaterialTheme.typography.bodyMedium,
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { if (valid) submit(name) }),
    )
    TextButton(onClick = { submit(name) }, enabled = valid) { Text("创建") }
  }
  LaunchedEffect(focus) { focus.requestFocus() }
}
