package dev.andcode.workbench

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.andcode.core.*
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun projectFolder(files:List<String>,folder:String,query:String,open:String):List<FileHit>{
 val prefix=if(folder.isEmpty())"" else "$folder/"
 if(query.isNotBlank()){
  val matcher=FileRelevance.Query(query,open);val hits=mutableListOf<FileHit>()
  files.forEachIndexed{i,path->
   if(i%128==0)coroutineContext.ensureActive()
   if(path.startsWith(prefix))matcher.hit(path.removeSuffix("/"),directory=path.endsWith('/'))?.let(hits::add)
  }
  return hits.sortedWith(FileRelevance.browse)
 }
 val unique=linkedMapOf<String,Boolean>();val projects=mutableSetOf<String>();val matcher=FileRelevance.Query("",open)
 files.forEachIndexed{i,path->if(i%128==0)coroutineContext.ensureActive();if(path.startsWith(prefix)){val sub=path.removePrefix(prefix);val first=sub.substringBefore('/');val key=prefix+first;unique[key]='/' in sub;if('/' in sub&&FileRelevance.isMarker(sub.substringAfter('/')))projects+=key}}
 return unique.map{(path,dir)->matcher.hit(path,dir,projectRoot=path in projects)!!}.sortedWith(FileRelevance.browse)
}
@Composable internal fun CodeResultsSheet(r:CodeResults,open:(CodeHit)->Unit,close:()->Unit) =
 CodeResultsSheet(WorkbenchUi(searchResult = r), open, close)

@Composable internal fun CodeResultsSheet(s:WorkbenchUi,open:(CodeHit)->Unit,close:()->Unit){
 val r=s.searchResult ?: return
 val scroll=key(s.fileRoot,r){rememberLazyListState()}
 if(s.fromHit)return
 val groups=remember(r){r.hits.groupBy{it.path}}
 Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)){HighRefreshDialogWindow();Surface(Modifier.fillMaxSize().systemBarsPadding()){Column(Modifier.fillMaxSize().padding(horizontal=16.dp)){
  Row(verticalAlignment=Alignment.CenterVertically){Text("内容搜索",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge);TextButton(onClick=close){Text("关闭")}}
  Text("“${r.query}” · ${groups.size} 个文件 · 显示 ${r.hits.size} 行",style=MaterialTheme.typography.labelLarge)
  if(r.skipped>0||r.partial||r.limited)Text(listOfNotNull(if(r.skipped>0)"跳过 ${r.skipped} 个非文本或不可读文件" else null,if(r.partial)"部分目录未扫描" else null,if(r.limited)"已达展示上限（每个文件最多 4 行）" else null).joinToString(" · "),style=MaterialTheme.typography.bodySmall)
  if(groups.isEmpty())EmptyState("没有匹配的内容")
  s.hitError?.let{Text(it,color=MaterialTheme.colorScheme.error)}
  LazyColumn(Modifier.fillMaxSize(),state=scroll,contentPadding=PaddingValues(vertical=12.dp)){
   groups.forEach{(path,hits)->item(key="group:$path"){Surface(shape=MaterialTheme.shapes.medium,color=MaterialTheme.colorScheme.secondaryContainer,modifier=Modifier.fillMaxWidth()){Text(path,Modifier.padding(10.dp),color=MaterialTheme.colorScheme.onSecondaryContainer,style=MaterialTheme.typography.labelLarge)}}
    items(hits,key={"hit:${it.path}:${it.line}:${it.column}"}){h->Column(Modifier.fillMaxWidth().clickable{open(h)}.padding(horizontal=10.dp,vertical=8.dp)){Text("第 ${h.line} 行 · 第 ${h.column} 列",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary);Text(highlighted(h.snippet,r.query),style=MaterialTheme.typography.bodySmall,fontFamily=AndCodeMonoFont,maxLines=3,overflow=TextOverflow.Ellipsis)}}
   }
  }
 }}}
}
