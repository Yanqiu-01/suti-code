package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.andcode.core.ApiIdentity

internal data class UaDraft(val kind:ApiIdentity.Kind?,val custom:String){
 constructor(initial:ApiIdentity?):this(initial?.kind,initial?.custom.orEmpty())
 val valid get()=kind!=ApiIdentity.Kind.CUSTOM || ApiIdentity.validCustom(custom)
 fun choice():ApiIdentity?=kind?.let{ApiIdentity(it,if(it==ApiIdentity.Kind.CUSTOM)custom.trim(' ') else "")}
}

@Composable internal fun UaSelector(draft:UaDraft,global:ApiIdentity?,enabled:Boolean=true,change:(UaDraft)->Unit){
 val c=MaterialTheme.colorScheme
 var expanded by remember{mutableStateOf(false)}
 val label=draft.kind?.title?:"跟随全局 · ${global?.kind?.title}"
 Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
  Text(if(global==null)"全局默认 UA" else "连接 UA",style=MaterialTheme.typography.titleSmall)
  Box(Modifier.fillMaxWidth()){
   OutlinedButton(onClick={expanded=true},enabled=enabled,shape=MaterialTheme.shapes.medium,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("ua-select")){
    Text(label,Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis)
    Glyph("down",Modifier.size(17.dp),c.primary)
   }
   DropdownMenu(expanded=expanded,onDismissRequest={expanded=false},containerColor=c.surface,shape=MaterialTheme.shapes.large){
    val options=if(global==null)ApiIdentity.Kind.entries.toList() else listOf(null)+ApiIdentity.Kind.entries
    options.forEach{kind->
     DropdownMenuItem(text={Text(kind?.title?:"跟随全局")},trailingIcon={if(kind==draft.kind)Glyph("check",Modifier.size(17.dp),c.primary)},
      modifier=Modifier.testTag("ua-option-${kind?.name?:"DEFAULT"}"),onClick={expanded=false;change(draft.copy(kind=kind))})
    }
   }
  }
  if(draft.kind==ApiIdentity.Kind.CUSTOM){
   OutlinedTextField(value=draft.custom,onValueChange={change(draft.copy(custom=it))},singleLine=true,enabled=enabled,
    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Ascii),label={Text("User-Agent")},placeholder={Text("MyClient/1.0 (Android)")},
    isError=draft.custom.isNotEmpty()&&!draft.valid,supportingText=if(draft.valid || draft.custom.isEmpty())null else ({Text("请输入单行可打印 ASCII 字符")}),
    modifier=Modifier.fillMaxWidth().testTag("ua-custom"))
  }
  if(draft.valid)(draft.choice()?:global)?.let{ua->
   Surface(Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.medium,color=c.surfaceContainer){
    Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
     Text("请求头预览",style=MaterialTheme.typography.labelMedium,color=c.primary)
     SelectionContainer{Text(ua.headers().entries.joinToString("\n"){(key,value)->"$key: $value"},style=MaterialTheme.typography.bodySmall,color=c.onSurfaceVariant,modifier=Modifier.testTag("ua-preview"))}
    }
   }
  }
 }
}

@Composable internal fun DefaultUaPane(initial:ApiIdentity,save:(ApiIdentity)->Unit){
 var name by rememberSaveable(initial){mutableStateOf(initial.kind.name)}
 var custom by rememberSaveable(initial){mutableStateOf(initial.custom)}
 val draft=UaDraft(ApiIdentity.Kind.valueOf(name),custom)
 Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
  UaSelector(draft,null){name=requireNotNull(it.kind).name;custom=it.custom}
  Button(onClick={save(requireNotNull(draft.choice()))},enabled=draft.valid,modifier=Modifier.fillMaxWidth().testTag("ua-save")){Text("保存默认 UA")}
 }
}
