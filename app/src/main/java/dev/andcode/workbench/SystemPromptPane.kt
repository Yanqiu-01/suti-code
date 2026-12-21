package dev.andcode.workbench

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import dev.andcode.core.SystemInstructions

@Composable internal fun SystemPromptPane(value:String,locked:Boolean,save:(String,()->Unit)->Unit,close:()->Unit){
 var draft by rememberSaveable(value){mutableStateOf(value)}
 val error=when{draft.length>SystemInstructions.MAX_CHARS->"超过 ${SystemInstructions.MAX_CHARS} 字符";'\u0000' in draft->"请移除无效字符";else->null}
 BackHandler(onBack=close)
 Box(Modifier.fillMaxSize(),contentAlignment=Alignment.TopCenter){Column(Modifier.widthIn(max=720.dp).fillMaxSize().padding(horizontal=18.dp).semantics{paneTitle="系统提示词"}){
  Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){IconButton(onClick=close,modifier=Modifier.semantics{contentDescription="关闭提示词编辑器"}){Glyph("back")};Text("系统提示词",style=MaterialTheme.typography.titleLarge)}
   OutlinedTextField(draft,{draft=it},modifier=Modifier.fillMaxWidth().weight(1f).padding(top=12.dp).testTag("system-prompt-input"),enabled=!locked,label={Text("自定义指令")},isError=error!=null,supportingText=if(error==null)null else ({Text(error)}))
  Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){TextButton(onClick={draft=""},enabled=!locked&&draft.isNotEmpty()){Text("清空")};Spacer(Modifier.weight(1f));TextButton(onClick=close){Text("取消")};Spacer(Modifier.width(6.dp));Button(onClick={save(draft,close)},enabled=!locked&&error==null,modifier=Modifier.testTag("save-system-prompt")){Text("保存")}}
 }}
}
