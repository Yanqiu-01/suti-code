package dev.andcode.workbench

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable internal fun InterfaceFontSettings(s:WorkbenchUi,onSelect:(String)->Unit,onDefault:()->Unit,onRemove:(String)->Unit,onInstall:()->Unit,onCatalog:()->Unit={}){
 var removing by remember{mutableStateOf<InstalledInterfaceFont?>(null)}
 SectionHeading("界面字体")
 OutlinedCard(Modifier.fillMaxWidth()){
  Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
   Row(Modifier.fillMaxWidth().clickable(enabled=!s.busy,role=Role.RadioButton,onClick=onDefault).testTag("font-default"),verticalAlignment=Alignment.CenterVertically){
    RadioButton(selected=s.fontPath.isBlank(),onClick=null);Spacer(Modifier.width(8.dp));Text("默认 · Anthropic Serif + 思源宋体",style=MaterialTheme.typography.bodyLarge)
   }
   s.installedFonts.forEach{font->Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
    Row(Modifier.weight(1f).clickable(enabled=!s.busy,role=Role.RadioButton){onSelect(font.path)}.heightIn(min=48.dp).testTag("font-select-${font.path.substringAfterLast('/')}") ,verticalAlignment=Alignment.CenterVertically){
     RadioButton(selected=s.fontPath==font.path,onClick=null);Spacer(Modifier.width(8.dp));Text(font.name,style=MaterialTheme.typography.bodyLarge,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
    TextButton(onClick={removing=font},enabled=!s.busy){Text("移除")}
   }}
   HorizontalDivider()
   Text("字体预览 Aa 中文 0123",style=MaterialTheme.typography.bodyLarge,modifier=Modifier.padding(vertical=6.dp).testTag("font-preview"))
   Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
    FilledTonalButton(onClick=onCatalog,modifier=Modifier.testTag("open-font-catalog")){Text("字体库 · 30 款")}
    OutlinedButton(onClick=onInstall,enabled=!s.busy,modifier=Modifier.testTag("install-font")){Text("导入字体")}
   }
  }
 }
 removing?.let{font->AlertDialog(onDismissRequest={removing=null},title={Text("移除 ${font.name}？")},text={Text("移除已安装的字体；正在使用时恢复默认 Anthropic Serif。以后可重新下载或导入。")},confirmButton={TextButton(enabled=!s.busy,onClick={removing=null;onRemove(font.path)},modifier=Modifier.testTag("confirm-remove-font")){Text("确认移除")}},dismissButton={TextButton(onClick={removing=null},modifier=Modifier.testTag("cancel-remove-font")){Text("取消")}})}
}
