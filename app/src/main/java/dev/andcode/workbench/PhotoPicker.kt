package dev.andcode.workbench

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import android.net.Uri
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.andcode.core.Workspace
import dev.andcode.core.ImageReference
import dev.andcode.core.ReferenceBundle
import kotlinx.coroutines.*
import java.io.File

internal fun galleryRequest()=PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)

private data class PendingGalleryPick(
 val owner:DraftKey,
 val allUris:List<Uri>,
 val imageUris:List<Uri>,
 val videoUris:List<Uri>,
)

@Composable internal fun rememberPhotoPicker(s:WorkbenchUi,model:WorkbenchModel):()->Unit {
 val app=LocalContext.current.applicationContext
 val scope=rememberCoroutineScope()
 var project by rememberSaveable{mutableStateOf<String?>(null)}
 var thread by rememberSaveable{mutableStateOf("")}
 var pendingPick by remember{mutableStateOf<PendingGalleryPick?>(null)}
 var editQueue by remember{mutableStateOf<List<File>>(emptyList())}
 var editOwner by remember{mutableStateOf<DraftKey?>(null)}
 var editVideos by remember{mutableStateOf<List<Uri>>(emptyList())}
 var editIndex by remember{mutableIntStateOf(0)}
 var editedResults by remember{mutableStateOf<List<Pair<ByteArray,String>>>(emptyList())}
 var preparingEdit by remember{mutableStateOf(false)}

 fun cleanupQueue(files:List<File>){ files.forEach{runCatching{it.delete()}} }

 val picker=rememberLauncherForActivityResult(PickMultipleVisualMedia(ReferenceBundle.MAX_PICTURES)){uris->
  val owner=project;project=null
  val distinct=uris.distinct()
  if(owner!=null && distinct.isNotEmpty()) {
   val key=DraftKey(owner,thread)
   val videos=mutableListOf<Uri>()
   val images=mutableListOf<Uri>()
   for(u in distinct) {
    val mime=runCatching{app.contentResolver.getType(u)}.getOrNull().orEmpty()
    if(mime.startsWith("video/")) videos+=u else images+=u
   }
   if(images.isEmpty()) {
    model.attachPhotos(key,distinct)
   } else {
    pendingPick=PendingGalleryPick(key,distinct,images,videos)
   }
  }
 }

 pendingPick?.let { pick ->
  Dialog(onDismissRequest = { if(!preparingEdit) pendingPick=null }) {
   Surface(
    shape=RoundedCornerShape(20.dp),
    color=MaterialTheme.colorScheme.surface,
    tonalElevation=3.dp,
    shadowElevation=6.dp,
    modifier=Modifier.fillMaxWidth().testTag("photo-pick-mode-dialog"),
   ) {
    Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
     Text(
      if(pick.imageUris.size>1) "已选 ${pick.imageUris.size} 张图片" else "已选图片",
      style=MaterialTheme.typography.titleMedium,
     )
     Text(
      "可直接加入输入框，或先用画笔、区域文字和形状裁切编辑后再加入。",
      style=MaterialTheme.typography.bodySmall,
      color=MaterialTheme.colorScheme.onSurfaceVariant,
     )
     Row(
      Modifier.fillMaxWidth(),
      horizontalArrangement=Arrangement.End,
      verticalAlignment=Alignment.CenterVertically,
     ) {
      TextButton(
       enabled=!preparingEdit,
       onClick={
        pendingPick=null
        model.attachPhotos(pick.owner,pick.allUris)
       },
       modifier=Modifier.testTag("photo-pick-direct"),
      ) { Text("直接添加到输入框") }
      Spacer(Modifier.width(6.dp))
      FilledTonalButton(
       enabled=!preparingEdit,
       onClick={
        preparingEdit=true
        scope.launch {
         val staged=mutableListOf<File>()
         try {
          withContext(Dispatchers.IO) {
           for(uri in pick.imageUris) {
            val tmp=File.createTempFile("pick-edit-",".img",app.cacheDir)
            try {
             requireNotNull(app.contentResolver.openInputStream(uri)).use{input->
              tmp.outputStream().use{out->
               val buf=ByteArray(65536);var total=0L
               while(true){
                currentCoroutineContext().ensureActive()
                val n=input.read(buf);if(n<0)break
                total+=n;require(total<=256L*1024*1024){"图片超过大小上限"}
                out.write(buf,0,n)
               }
              }
             }
             staged+=tmp
            } catch(t:Throwable) { tmp.delete();throw t }
           }
          }
          pendingPick=null
          editOwner=pick.owner
          editVideos=pick.videoUris
          editQueue=staged
          editIndex=0
          editedResults=emptyList()
         } catch(e:CancellationException) {
          cleanupQueue(staged)
          throw e
         } catch(_:Exception) {
          cleanupQueue(staged)
          pendingPick=null
          model.notify("无法加载所选图片进行编辑")
         } finally {
          preparingEdit=false
         }
        }
       },
       modifier=Modifier.testTag("photo-pick-edit"),
      ) {
       if(preparingEdit) CircularProgressIndicator(Modifier.size(16.dp),strokeWidth=2.dp)
       else Text("编辑后再添加")
      }
     }
    }
   }
  }
 }

 val currentEditFile=editQueue.getOrNull(editIndex)
 val activeEditOwner=editOwner
 if(currentEditFile!=null && activeEditOwner!=null) {
  val total=editQueue.size
  val isLast=editIndex>=total-1
  ImageEditorDialog(
   sourceFile=currentEditFile,
   title=if(total>1) "编辑图片 (${editIndex+1} / $total)" else "编辑图片",
   confirmLabel=if(isLast) "添加到输入框" else "下一张",
   onDismiss={
    cleanupQueue(editQueue)
    editQueue=emptyList();editOwner=null;editVideos=emptyList();editedResults=emptyList();editIndex=0
   },
   onSave={ bytes, ext ->
    val nextResults=editedResults+(bytes to ext)
    if(isLast) {
     val owner=activeEditOwner;val videos=editVideos;val files=editQueue
     editQueue=emptyList();editOwner=null;editVideos=emptyList();editedResults=emptyList();editIndex=0
     cleanupQueue(files)
     model.attachEditedBatch(owner,nextResults,videos)
    } else {
     editedResults=nextResults
     editIndex+=1
    }
   },
  )
 }

 return {
  val key=s.composerKey
  if(key!=null && !s.busy && !s.projectLoading){
   project=key.project;thread=key.thread
   try{picker.launch(galleryRequest())}catch(e:Exception){project=null;model.notify("无法打开系统相册")}
  }
 }
}

@Composable internal fun PhotoChip(path:String,remove:()->Unit,onPreview:()->Unit = {}){
 val video=ImageReference.video(path)
 val app=LocalContext.current.applicationContext
 val action=LocalChatImageAction.current
 val workspace=LocalMediaWorkspace.current
 val device=LocalDraftDevice.current
 val item=remember(path){ChatMedia(path,stored=ImageReference.isStored(path))}
 val preview by produceState<Pair<java.io.File,Bitmap>?>(null,item,workspace,device){
   value=withContext(Dispatchers.IO){
     try {
       val src=item.previewFile(app,workspace,device)
       src to if(video) VideoFrames.cover(src,192).bitmap else PhotoAttachments.decode(src,320)
     } catch(e:CancellationException){throw e} catch(_:Exception){null}
   }
 }
 val file=preview?.first
 val thumb=preview?.second
 val c=MaterialTheme.colorScheme
 Box(Modifier.size(104.dp,72.dp).clip(RoundedCornerShape(12.dp)).background(c.surfaceVariant),contentAlignment=Alignment.Center){
  Box(Modifier.fillMaxSize().combinedClickable(
    role=Role.Button,
    onClickLabel="预览${if(video)"视频" else "图片"}",
    onClick=onPreview,
    onLongClick=if(!video && file!=null && action!=null){{action(item,file)}} else null,
  ).semantics{contentDescription=if(video)"预览相册视频" else "预览相册图片"},contentAlignment=Alignment.Center){
   val image=thumb
   if(image==null)Glyph("image") else Image(image.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
   if(video)Box(Modifier.size(24.dp).background(androidx.compose.ui.graphics.Color.Black.copy(alpha=.6f),CircleShape),contentAlignment=Alignment.Center){Glyph("play",Modifier.size(16.dp),androidx.compose.ui.graphics.Color.White)}
  }
  IconButton(
    onClick=remove,
    modifier=Modifier.align(Alignment.TopEnd).size(36.dp).semantics{
      contentDescription=if(video)"移除相册视频" else "移除相册图片"
    },
  ) {
    Box(Modifier.size(24.dp).background(c.surface,CircleShape),contentAlignment=Alignment.Center){
      Glyph("close",Modifier.size(18.dp))
    }
  }
 }
}

@Composable internal fun PicturePreview(id:String,modifier:Modifier,load:suspend ()->Bitmap){
 key(id){
  val result by produceState<Result<Bitmap>?>(null){
   value=try{Result.success(withContext(Dispatchers.IO){load()})}catch(e:CancellationException){throw e}catch(e:Exception){Result.failure(e)}
  }
  Box(modifier,contentAlignment=Alignment.Center){
   val r=result
   when {
    r==null->CircularProgressIndicator()
    r.isSuccess->Image(r.getOrThrow().asImageBitmap(),"图片预览",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
    else->Text("图片无法预览，请检查格式或重新选择")
   }
  }
 }
}
