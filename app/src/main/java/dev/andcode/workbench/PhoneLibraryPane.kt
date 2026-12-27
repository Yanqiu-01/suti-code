package dev.andcode.workbench

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.andcode.core.*
import dev.andcode.workbench.platform.*
import kotlinx.coroutines.*

/** Actions granted to the browser; no file writer or mutable project object is exposed here. */
internal data class LibraryActions(val storage:PhoneStorage,val importFile:(String)->Unit,val useCopy:(String)->Unit,val importProject:()->Unit)
internal data class VolumeTab(val id:String,val label:String)
private sealed interface Load<out T>{data object Waiting:Load<Nothing>;data class Ready<T>(val value:T):Load<T>;data class Error(val message:String):Load<Nothing>}

@Composable internal fun PhoneLibraryPane(s:WorkbenchUi,actions:LibraryActions,reference:(String)->Unit,close:()->Unit,staging:Boolean=false){
 val storage=actions.storage
 var granted by remember{mutableStateOf(storage.granted())};var epoch by remember{mutableIntStateOf(0)};var permissionNote by remember{mutableStateOf("")}
 fun recheck(){granted=storage.granted();epoch++}
 LifecycleResumeEffect(storage){recheck();onPauseOrDispose{}}
 val special=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){recheck();if(!granted)permissionNote="未开启手机文件读取，主目录仍可正常使用。"}
 val legacy=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){recheck();if(!granted)permissionNote="未获得读取权限，主目录仍可正常使用。"}
 val ask:()->Unit={permissionNote="";if(storageRoute(Build.VERSION.SDK_INT)==StorageRoute.SPECIAL){
  if(storage.settingsIntents().none{intent->runCatching{special.launch(intent)}.isSuccess})permissionNote="系统没有提供授权页面，主目录仍可正常使用。"
 }else legacy.launch(Manifest.permission.READ_EXTERNAL_STORAGE)}
 val tabs=remember(granted,epoch){if(granted)runCatching{storage.volumes().map{VolumeTab(it.id,it.label)}}.getOrDefault(emptyList()) else emptyList()}
 PhoneBrowser(granted,permissionNote,tabs,epoch,ask,{v,p,q,n->storage.library.list(v,p,q,n)},{r,line,col->storage.library.page(r,line,120,col,12000)},s.references,
  if(staging || s.editScope.workDir.isNotBlank())null else s.project?.takeUnless{s.browseOnly}?.let{p->PhoneStorage.sourcePrefix(p.originUri)},s.files,
  reference,actions.useCopy,actions.importFile,!s.busy&&!s.projectLoading,close,staging,actions.importProject,
  importTarget=when {
   s.project == null || !s.effectiveWorkDirectory -> if(staging) null else "主目录"
   s.editScope.workDir.isNotBlank() -> s.editScope.workDir
   s.homeDirectory -> "主目录"
   else -> s.project.name
  }, importEnabled=!s.currentTaskRunning&&!s.currentTaskLaunching,readPicture={ref->
   PhotoAttachments(storage.appContext).fromDevice(storage.library,ref){if(ImageReference.video(ref.path))VideoFrames.cover(it).bitmap else PhotoAttachments.decode(it)}
  })
}

@Composable internal fun PhoneBrowser(granted:Boolean,note:String,volumes:List<VolumeTab>,epoch:Int,authorize:()->Unit,
 list:suspend(String,String,String,Int)->DeviceListing,read:suspend(DeviceRef,Int,Int)->FilePage,selected:List<String>,copyPrefix:String?,copyFiles:List<String>,
 attach:(String)->Unit,openCopy:(String)->Unit,importFile:(String)->Unit,canChoose:Boolean,close:()->Unit,staging:Boolean=false,importProject:()->Unit={},importTarget:String?=if(staging)null else "主目录",importEnabled:Boolean=true,readPicture:(suspend (DeviceRef)->android.graphics.Bitmap)?=null){
 var vol by rememberSaveable{mutableStateOf("primary")};var dir by rememberSaveable{mutableStateOf("")};var q by rememberSaveable{mutableStateOf("")}
 var preview by rememberSaveable{mutableStateOf<String?>(null)};var limit by rememberSaveable(vol,dir,q){mutableIntStateOf(150)}
 val labels=volumes.map{it.id};LaunchedEffect(labels){if(labels.isNotEmpty()&&vol !in labels){vol=labels.first();dir="";q="";preview=null}}
 fun go(path:String){dir=path;q="";preview=null}
 fun back(){when{preview!=null->preview=null;q.isNotEmpty()->q="";dir.isNotEmpty()->go(dir.substringBeforeLast('/',""));else->close()}}
 BackHandler(enabled = LocalPaneBackEnabled.current) { back() }
 val title=volumes.firstOrNull{it.id==vol}?.label?:"手机存储"
 val currentList by rememberUpdatedState(list);val currentRead by rememberUpdatedState(read)
 val c=MaterialTheme.colorScheme
 Column(Modifier.fillMaxSize().padding(horizontal=16.dp)){
  Row(Modifier.fillMaxWidth().heightIn(min=62.dp),verticalAlignment=Alignment.CenterVertically){
   IconButton(onClick={back()},modifier=Modifier.semantics{contentDescription="返回上一级"}){Glyph("back")}
   Text("手机文件",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
   if(preview!=null || !granted)Text("只读",style=MaterialTheme.typography.labelMedium,color=c.secondary)
  }
  if(!granted){Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
   Glyph("phone",Modifier.size(48.dp))
   Text("浏览手机存储",style=MaterialTheme.typography.titleMedium);Text("需要文件访问权限",style=MaterialTheme.typography.bodySmall)
   Text("系统会显示“所有文件访问权”；其他应用的私有数据不在可读范围内。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
   if(note.isNotBlank())Text(note,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
   Button(onClick=authorize,modifier=Modifier.testTag("phone-authorize")){Text("授权读取手机文件")};if(!staging)OutlinedButton(onClick=importProject,enabled=canChoose){Text("导入外部项目")}
  };return@Column}
  if(volumes.isEmpty()){EmptyState("没有已挂载的存储卷");return@Column}
  val key=preview
  if(key!=null){val ref=remember(key){DeviceRef.parse(key)};var line by rememberSaveable(key){mutableIntStateOf(1)};var col by rememberSaveable(key){mutableIntStateOf(1)}
   val picture=ImageReference.media(ref.path)
   val state by key(key,line,col,epoch){produceState<Load<FilePage>>(Load.Waiting){if(!picture)value=try{Load.Ready(withContext(Dispatchers.IO){currentRead(ref,line,col)})}catch(e:CancellationException){throw e}catch(e:Exception){Load.Error(e.message?:"无法读取文件内容")}}}
   val wrap=DocumentText.supported(ref.path)
   val parent=ref.path.substringBeforeLast('/',"");FileResultRow(FileHit(ref.path),q,location="$title / ${parent.ifEmpty{"根目录"}}")
   HorizontalDivider();Box(Modifier.fillMaxWidth().weight(1f)){
    if(picture)PicturePreview("$key:$epoch",Modifier.fillMaxSize()){requireNotNull(readPicture)(ref)}
    else when(val r=state){Load.Waiting->CircularProgressIndicator(Modifier.align(Alignment.Center));is Load.Error->EmptyState("无法预览",r.message);is Load.Ready->key(key,line,col){FilePreview(r.value.text,wrap,Modifier.fillMaxSize())}}
   }
   val page=(state as? Load.Ready)?.value;if(!picture)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("第 $line 行起",Modifier.weight(1f),style=MaterialTheme.typography.labelSmall);TextButton(onClick={line=1;col=1},enabled=line!=1||col!=1){Text("首页")};TextButton(onClick={page?.let{line=it.nextLine;col=it.nextColumn}},enabled=page?.hasMore==true){Text("下一页")}}
   val relative=copyPrefix?.takeIf{key.startsWith(it)}?.let(key::removePrefix)?.takeIf{it in copyFiles}
   if(relative==null && importTarget!=null) {
    Text("导入到：$importTarget",style=MaterialTheme.typography.labelSmall,maxLines=2,overflow=TextOverflow.Ellipsis,color=c.onSurfaceVariant)
    Text("导入会复制原文件，供后续构建使用；引用只读。",style=MaterialTheme.typography.labelSmall,color=c.onSurfaceVariant)
   }
   Row(Modifier.fillMaxWidth().padding(bottom=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
    if(relative!=null || importTarget!=null) OutlinedButton(
     onClick={if(relative!=null)openCopy(relative) else importFile(key)},
     enabled=canChoose && (relative!=null || importEnabled),modifier=Modifier.weight(1f).testTag("phone-import")
    ){Text(when { relative!=null -> "打开工作副本"; importTarget=="主目录" -> "导入主目录"; else -> "导入工作目录" })}
    Button(onClick={attach(key);if(staging)preview=null},enabled=(picture || page!=null),modifier=Modifier.weight(1f).testTag("phone-attach")){Text(if(staging&&key in selected)"取消引用" else if(staging)"选为引用" else "引用到会话")}
   }
  }else{
   if(volumes.size>1)LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){items(volumes,key={it.id}){v->FilterChip(selected=vol==v.id,onClick={vol=v.id;go("")},label={Text(v.label)})}}
   InkSearch(q,"搜索此目录及子目录",Modifier.testTag("phone-query")){q=it.take(240)}
   val crumbs=rememberScrollState()
   LaunchedEffect(dir,crumbs.maxValue){if(crumbs.maxValue!=Int.MAX_VALUE)crumbs.scrollTo(crumbs.maxValue)}
   Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
    Row(Modifier.weight(1f).horizontalScroll(crumbs),verticalAlignment=Alignment.CenterVertically){
     Glyph("phone",Modifier.size(18.dp))
     TextButton(onClick={go("")},contentPadding=PaddingValues(horizontal=8.dp)){Text(title,color=c.secondary)}
     var prefix="";dir.split('/').filter{it.isNotEmpty()}.forEach{segment->
      prefix=if(prefix.isEmpty())segment else "$prefix/$segment";val target=prefix
      Glyph("forward",Modifier.size(13.dp));TextButton(onClick={go(target)},contentPadding=PaddingValues(horizontal=8.dp)){Text(segment,color=if(target==dir)c.onSurface else c.secondary)}
     }
    }
    Text("只读",modifier=Modifier.padding(start=8.dp),style=MaterialTheme.typography.labelMedium,color=c.secondary)
   }
   val state by key(vol,dir,q,limit,epoch){produceState<Load<DeviceListing>>(Load.Waiting){value=try{if(q.isNotBlank())delay(220);Load.Ready(withContext(Dispatchers.IO){currentList(vol,dir,q,limit)})}catch(e:CancellationException){throw e}catch(e:Exception){Load.Error(e.message?:"无法读取目录")}}}
   when(val r=state){Load.Waiting->LinearProgressIndicator(Modifier.fillMaxWidth());is Load.Error->EmptyState("无法列出文件",r.message);is Load.Ready->{val result=r.value
    Row(Modifier.fillMaxWidth().padding(start=4.dp,end=4.dp,bottom=8.dp),horizontalArrangement=Arrangement.SpaceBetween){
     Text(if(q.isBlank())"目录内容" else "按相关性排列",style=MaterialTheme.typography.labelLarge,color=c.onSurfaceVariant)
     Text(if(result.matched>result.hits.size)"${result.hits.size} / ${result.matched}" else "${result.matched} 项",style=MaterialTheme.typography.labelMedium,color=c.onSurfaceVariant)
    }
    if(result.limited||result.issues>0)Text(listOfNotNull(if(result.limited)"已达扫描上限，请进入具体目录继续搜索" else null,if(result.issues>0)"${result.issues} 处不可读" else null).joinToString(" · "),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
    LazyColumn(Modifier.weight(1f).fillMaxWidth().background(c.surface,androidx.compose.foundation.shape.RoundedCornerShape(20.dp)).padding(horizontal=5.dp),contentPadding=PaddingValues(vertical=5.dp),state=key(vol,dir,q){rememberLazyListState()}){
     if(result.hits.isEmpty())item{EmptyState(if(q.isBlank())"没有可浏览的文件" else "未找到匹配项")}
     items(result.hits,key={it.path}){h->FileResultRow(h,q,Modifier.testTag("phone:${h.path}").clickable{if(h.directory)go(h.path) else preview=DeviceRef(vol,h.path).key},location=if(q.isBlank())"" else h.parent.ifEmpty{title}){if(h.directory)Glyph("forward",Modifier.size(14.dp)) else if(DeviceRef(vol,h.path).key in selected)Text("已选",style=MaterialTheme.typography.labelSmall)}}
     if(result.matched>result.hits.size)item{if(limit<2000)TextButton(onClick={limit=(limit+150).coerceAtMost(2000)}){Text("显示更多")}else Text("请细化关键词或进入子目录",style=MaterialTheme.typography.bodySmall)}
    }
   }}
  }
 }
}
