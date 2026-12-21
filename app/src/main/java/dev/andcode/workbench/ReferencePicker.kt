package dev.andcode.workbench

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import dev.andcode.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal typealias ReferenceLoader = suspend (String,String)->List<FileHit>

internal suspend fun Workspace.referenceHits(folder:String,query:String):List<FileHit>{
 if(query.isBlank())return browseDirectory(folder).entries.map{FileHit(it.path,it.directory)}.sortedWith(FileRelevance.browse)
 val matcher=FileRelevance.Query(query);val hits=mutableListOf<FileHit>()
 val scan=visitFiles(folder){path->matcher.hit(path)?.let(hits::add);true}
 scan.requireReadable()
 return hits.sortedWith(FileRelevance.best)
}

@Composable internal fun ReferencePicker(s:WorkbenchUi,apply:(List<String>)->Unit,close:()->Unit,library:LibraryActions?=null,load:ReferenceLoader?=null){
 var query by rememberSaveable(s.project?.id){mutableStateOf("")}
 var chosen by rememberSaveable(s.project?.id,s.task?.id){mutableStateOf<List<String>>(ArrayList(s.references))}
 var phone by rememberSaveable(s.project?.id,s.effectiveWorkDirectory){mutableStateOf(!s.effectiveWorkDirectory && library!=null)}
 var folder by rememberSaveable(s.project?.id){mutableStateOf("")}
 var error by remember{mutableStateOf("")}
 val latestLoad by rememberUpdatedState(load)
 val matches by produceState<List<FileHit>?>(null,s.project?.id,s.files,folder,query,phone){
  if(phone)return@produceState
  error="";value=null
  val loader=latestLoad
  val dir=folder;val search=query
  value=try{
   if(loader!=null){if(search.isNotBlank())delay(200);loader(dir,search)}
   else withContext(Dispatchers.Default){FileRelevance.project(s.files.filterNot{it.endsWith('/')},search,s.editorPath)}
  }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"无法读取目录";emptyList()}
 }
 fun up(){folder=folder.substringBeforeLast('/',"");query=""}
 fun toggle(key:String){if(key in chosen)chosen=ArrayList(chosen-key) else chosen=ArrayList(chosen+key)}
 BackHandler{if(folder.isNotBlank()&&!phone)up() else close()}
 Column(Modifier.fillMaxSize().padding(horizontal=12.dp)){
  Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){IconButton(onClick=close,modifier=Modifier.semantics{contentDescription="取消引用选择"}){Glyph("back")};Text("引用文件",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f));Text("已选 ${chosen.size} 项",style=MaterialTheme.typography.labelMedium)}
  if(library!=null&&s.effectiveWorkDirectory)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){FilterChip(selected=!phone,onClick={phone=false},label={Text("工作目录")});FilterChip(selected=phone,onClick={phone=true},label={Text("手机存储")})}
  if(phone && library!=null)Box(Modifier.weight(1f)){PhoneLibraryPane(s.copy(references=chosen),library,{key->toggle(key);if(s.effectiveWorkDirectory)phone=false},{if(!s.effectiveWorkDirectory)close() else phone=false},staging=true)}
  else{
   if(folder.isNotBlank())TextButton(onClick=::up,modifier=Modifier.testTag("reference-up")){Text("上一级 · $folder",maxLines=1)}
   OutlinedTextField(query,{query=it.take(240)},singleLine=true,label={Text("搜索文件名或路径")},modifier=Modifier.fillMaxWidth().testTag("reference-search"))
   LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("reference-results"),contentPadding=PaddingValues(vertical=6.dp)){
    val results=matches
    if(results==null)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
    else if(results.isEmpty())item{EmptyState(error.ifBlank{if(query.isBlank())"此目录没有文件" else "没有匹配的文件"})}
    items(results.orEmpty(),key={it.path}){hit->val path=hit.path
     if(hit.directory){
      FileResultRow(hit,query,Modifier.testTag("reference-dir:$path").clickable{folder=path;query=""}){Glyph("forward",Modifier.size(14.dp))}
      return@items
     }
     val selected=path in chosen
     FileResultRow(hit,query,Modifier.testTag("reference:$path").toggleable(value=selected,role=Role.Checkbox){toggle(path)}){Checkbox(checked=selected,onCheckedChange=null)}
    }
   }
  }
  Row(Modifier.fillMaxWidth().padding(vertical=4.dp),horizontalArrangement=Arrangement.End){TextButton(onClick=close){Text("取消")};Spacer(Modifier.width(8.dp));Button(onClick={apply(chosen.toList());close()},modifier=Modifier.testTag("apply-references")){Text("完成")}}
 }
}
