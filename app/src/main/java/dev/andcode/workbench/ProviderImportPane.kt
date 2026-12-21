package dev.andcode.workbench

import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.andcode.core.*
import dev.andcode.workbench.data.ProfileChoice
import dev.andcode.workbench.data.Rows
import dev.andcode.workbench.data.connectionIdentity
import kotlinx.coroutines.*

private class ImportRow(val profile:ImportedProfile,val match:Boolean,val selected:Boolean)

private fun defaultRows(profiles:List<ImportedProfile>,existing:Set<ProfileIdentity>):List<ImportRow> {
 val seen=existing.toMutableSet()
 return profiles.map{val match=!seen.add(it.identity());ImportRow(it,match,!match)}
}

@Composable internal fun ProviderImportPane(
 existing:List<Rows.Profile>,busy:Boolean,
 save:(List<ProfileChoice>,(Int?)->Unit)->Unit,close:()->Unit
){
 val context=LocalContext.current
 val scope=rememberCoroutineScope()
 // Keep the parsed credentials only in this dialog's transient state, never in a saved bundle.
 var preview by remember{mutableStateOf<ProviderPreview?>(null)}
 var reading by remember{mutableStateOf(false)}
 var saving by remember{mutableStateOf(false)}
 var info by remember{mutableStateOf("")}
 var finished by remember{mutableStateOf(false)}
 fun read(source:()->String?){
  if(reading || saving)return
  info="";preview=null;reading=true
  scope.launch {
   try{
    val result=withContext(Dispatchers.IO){source()?.let(ProviderImport::parse)}
    if(result==null)info="没有读到配置文本，请重新选择文件或复制文本。" else preview=result
   }catch(e:CancellationException){throw e}catch(_:Exception){info="无法读取配置，请检查文件权限和格式。"}
   finally{reading=false}
  }
 }
 val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
  if(uri!=null)read{context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use{it.readText()}}
 }
 Column(Modifier.fillMaxSize()){
  Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){
   IconButton(onClick=close,enabled=!saving){Glyph("back")}
   Text("导入 API 配置",style=MaterialTheme.typography.titleLarge)
  }
  HorizontalDivider()
  Column(Modifier.fillMaxSize().padding(horizontal=18.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
   if(info.isNotEmpty())Text(info,color=if(finished)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
   if(finished){Button(onClick=close,modifier=Modifier.fillMaxWidth()){Text("完成")};return@Column}
   Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
    Button(enabled=!reading&&!saving,onClick={pick.launch(arrayOf("*/*"))},modifier=Modifier.weight(1f)){Text("选择文件")}
    OutlinedButton(enabled=!reading&&!saving,onClick={
     val clip=context.getSystemService(ClipboardManager::class.java)?.primaryClip
     val text=clip?.takeIf{it.itemCount>0}?.getItemAt(0)?.text?.toString()
     read{text}
    },modifier=Modifier.weight(1f)){Text("粘贴识别")}
   }
   if(reading)LinearProgressIndicator(Modifier.fillMaxWidth())
   val data=preview
   if(data==null && !reading){
    LazyColumn(verticalArrangement=Arrangement.spacedBy(12.dp)){
     item{Text("选择 UTF-8 文件，或复制配置后点「粘贴识别」。可一次导入多个连接。")}
     item{Text("支持 JSON 对象、数组和嵌套列表，带表头的 CSV、TSV 表格，以及用空行分组的键值文本。",style=MaterialTheme.typography.bodyMedium)}
     item{OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
      Text("键值示例",style=MaterialTheme.typography.titleSmall)
      Text("id = 我的连接\nurl = https://api.example.com/v1\napiKey = <密钥>\nmodel = model-a, model-b\nprotocol = Responses",style=MaterialTheme.typography.bodyMedium)
     }}}
     item{Text("按字段识别名称或 ID、地址、密钥和模型。请在预览中核对地址和协议。确认后密钥会在本机加密保存。",style=MaterialTheme.typography.bodySmall)}
    }
   }else if(data!=null){
    ImportPreview(data,existing,busy||saving,Modifier.weight(1f)){choices->
     saving=true;info=""
     save(choices){added->
      saving=false
      if(added==null)info="保存失败，请重试。" else {
       preview=null;finished=true
       info="已导入 $added 个连接" + if(added<choices.size)"，跳过 ${choices.size-added} 个重复项。" else "。"
      }
     }
    }
   }
  }
 }
}

@Composable internal fun ImportPreview(data:ProviderPreview,existing:List<Rows.Profile>,busy:Boolean,modifier:Modifier=Modifier,save:(List<ProfileChoice>)->Unit){
 val known=remember(existing){existing.mapNotNull{it.connectionIdentity()}.toSet()}
 var rows by remember(data,known){mutableStateOf(defaultRows(data.profiles,known))}
 val count=rows.count{it.selected}
 Column(modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)){
  Row(verticalAlignment=Alignment.CenterVertically){
   Text("已选 $count / ${rows.size}",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
   if(rows.isNotEmpty())TextButton(enabled=!busy,onClick={rows=if(count>0)rows.map{ImportRow(it.profile,it.match,false)} else defaultRows(rows.map{it.profile},known)}){Text(if(count>0)"全不选" else "选择新项")}
  }
  LazyColumn(Modifier.weight(1f).testTag("api-import-list"),verticalArrangement=Arrangement.spacedBy(10.dp)){
   if(data.skipped.isNotEmpty())item{Text("已跳过："+data.skipped.entries.joinToString(" · "){"${it.key} ${it.value}"},style=MaterialTheme.typography.bodyMedium)}
   if(rows.isNotEmpty())item{Text("核对下方地址。已匹配的连接默认跳过，手动勾选可另存一份。",style=MaterialTheme.typography.bodySmall)}
   itemsIndexed(rows){index,row->
    val p=row.profile
    OutlinedCard(Modifier.fillMaxWidth()){
     Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
      Row(verticalAlignment=Alignment.CenterVertically){
       Checkbox(checked=row.selected,enabled=!busy,onCheckedChange={checked->rows=rows.toMutableList().apply{set(index,ImportRow(p,row.match,checked))}},modifier=Modifier.testTag("api-choice-$index"))
       Text(p.name,style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
       if(row.match)Text(if(row.selected)"另存" else "已匹配",color=MaterialTheme.colorScheme.primary)
      }
      Text(p.baseUrl,style=MaterialTheme.typography.bodyMedium)
      Text("${p.models.size} 个模型 · "+p.models.joinToString("、"),style=MaterialTheme.typography.bodySmall)
      TextButton(enabled=!busy,onClick={
       val changed=p.withProtocol(p.protocol.next())
       val match=changed.identity() in known || rows.withIndex().any{(i,r)->i!=index && r.selected && r.profile.identity()==changed.identity()}
       rows=rows.toMutableList().apply{set(index,ImportRow(changed,match,!match && (row.selected||row.match)))}
      }){Text(p.protocol.title()+(if(p.inferred)"（默认）" else "")+" · 切换")}
      p.notes.forEach{Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.tertiary)}
     }
    }
   }
  }
  Button(modifier=Modifier.fillMaxWidth(),enabled=count>0&&!busy,onClick={save(rows.filter{it.selected}.map{ProfileChoice(it.profile,it.match)})}){Text("确认导入（$count）")}
 }
}
