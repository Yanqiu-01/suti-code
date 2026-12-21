package dev.andcode.workbench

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
import androidx.compose.ui.window.Dialog
import dev.andcode.workbench.data.DirectoryScope
import dev.andcode.workbench.data.Rows

private val Rows.Project.workspaceLabel: String get() {
  val source = originUri?.takeIf { it.isNotBlank() }?.let { android.net.Uri.parse(it).lastPathSegment }
  return "$name\n${source ?: "本地副本"} · ${id.take(8)}"
}

@Composable internal fun WorkspacePicker(s:WorkbenchUi,onClose:()->Unit,onOpen:(Rows.Project)->Unit,onHome:()->Unit,onChoose:()->Unit,onDelete:(Rows.Project)->Unit){
 val enabled=!s.busy&&!s.projectLoading
 var target by remember{mutableStateOf<Rows.Project?>(null)}
 Dialog(onDismissRequest=onClose){HighRefreshDialogWindow();Surface(shape=MaterialTheme.shapes.extraLarge,color=MaterialTheme.colorScheme.surface,modifier=Modifier.testTag("workspace-picker")){Column(Modifier.fillMaxWidth().heightIn(max=580.dp).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
  Row(verticalAlignment=Alignment.CenterVertically){Text("工作区",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold);TextButton(onClick=onClose){Text("完成")}}
  FilledTonalButton(onClick=onHome,enabled=enabled,modifier=Modifier.fillMaxWidth().testTag("default-workspace")){Glyph("folder",color=MaterialTheme.colorScheme.onSecondaryContainer);Spacer(Modifier.width(8.dp));Text("主目录",fontWeight=FontWeight.SemiBold)}
  OutlinedButton(onClick=onChoose,enabled=enabled,modifier=Modifier.fillMaxWidth().testTag("choose-workspace")){Text("导入外部项目")}
  LazyColumn(Modifier.weight(1f,fill=false),verticalArrangement=Arrangement.spacedBy(4.dp)){
   items(s.projects.filterNot(DirectoryScope::isHome),key={it.id}){p->
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
     Text(p.workspaceLabel,modifier=Modifier.weight(1f).clickable(enabled=enabled,role=Role.Button){onOpen(p)}.testTag("open-workspace-${p.id}").padding(vertical=16.dp,horizontal=8.dp),fontWeight=if(p.id==s.project?.id)FontWeight.Bold else FontWeight.SemiBold,color=if(p.id==s.project?.id)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,maxLines=3,overflow=TextOverflow.Ellipsis)
     IconButton(onClick={target=p},enabled=enabled,modifier=Modifier.testTag("delete-workspace-${p.id}").semantics{contentDescription="删除工作区：${p.workspaceLabel}"}){Glyph("trash",Modifier.size(18.dp),MaterialTheme.colorScheme.error)}
    }
   }
  }
 }}}
 target?.let{p->AlertDialog(onDismissRequest={target=null},title={Text("删除 ${p.workspaceLabel}？")},text={Text("删除其中的会话、补丁和私有文件。手机原目录保留。")},confirmButton={TextButton(onClick={target=null;onDelete(p)},enabled=enabled,modifier=Modifier.testTag("confirm-workspace-delete"),colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)){Text("删除")}},dismissButton={TextButton(onClick={target=null},modifier=Modifier.testTag("cancel-workspace-delete")){Text("取消")}})}
}
