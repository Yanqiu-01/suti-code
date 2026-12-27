package dev.andcode.workbench

import dev.andcode.core.*
import dev.andcode.workbench.data.Repository
import dev.andcode.workbench.data.Rows
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.OutputStream

/** Persist only verified outputs. The provider gets names, never Android storage keys. */
internal suspend fun saveCommandResult(repo:Repository,photos:PhotoAttachments,task:String,event:String,job:String,
 metadata:String,result:String,saveOutputs:List<String> = emptyList(),
 writeOutput:(suspend(String,Long,String,suspend(OutputStream)->Unit)->Unit)? = null,
 read:suspend(String,OutputStream)->Unit):String=withContext(Dispatchers.IO){
 val receipt=Json.parseToJsonElement(result).jsonObject
 require(receipt.text("job_id")==job)
 val saved=linkedMapOf<String,String>();val failed=mutableSetOf<String>()
 val savedOutputs=mutableListOf<String>();val unsavedOutputs=mutableListOf<String>()
 var committed=false
 try {
  val artifactMap=linkedMapOf<String,JsonObject>()
  for(item in receipt.array("artifacts")){
   val a=item as? JsonObject?:continue
   val path=a.text("path")
   if(path.isNotBlank() && path !in artifactMap)artifactMap[path]=a
  }
  for(item in receipt.array("artifacts")){
   currentCoroutineContext().ensureActive()
   val a=item as? JsonObject?:continue
   val path=a.text("path")
   if(!ImageReference.media(path) || path in saved)continue
   if(path !in saveOutputs && ArtifactExport.isBuildFile(path))continue
   try {
    require('\\' !in path && path.none(Char::isISOControl) && path.split('/').none{it in setOf("",".","..")})
    val size=a.text("bytes").toLong()
    saved[path]=photos.importArtifact(path,size,a.text("sha256")){out->read(path,out)}
   }catch(e:CancellationException){throw e}catch(_:Exception){failed+=path}
  }
  if(receipt.commandState()=="COMPLETED" && saveOutputs.isNotEmpty() && writeOutput!=null){
   for(path in saveOutputs.distinct()){
    currentCoroutineContext().ensureActive()
    val a=artifactMap[path]
    if(a==null){unsavedOutputs+=path;continue}
    try {
     val size=a.text("bytes").toLong()
     val sha=a.text("sha256")
     writeOutput(path,size,sha){out->read(path,out)}
     savedOutputs+=path
    }catch(e:CancellationException){throw e}catch(_:Exception){unsavedOutputs+=path}
   }
  }
  val detail=buildJsonObject{
   receipt.forEach{(name,value)->put(name,value)};put("state",receipt.commandState())
   put("saved_media",JsonArray(saved.keys.map(::JsonPrimitive)))
   if(failed.isNotEmpty())put("unsaved_media",JsonArray(failed.map(::JsonPrimitive)))
   if(savedOutputs.isNotEmpty())put("saved_outputs",JsonArray(savedOutputs.map(::JsonPrimitive)))
   if(unsavedOutputs.isNotEmpty())put("unsaved_outputs",JsonArray(unsavedOutputs.map(::JsonPrimitive)))
  }.toString()
  val media=if(saved.isEmpty())null else EventMedia(saved.values.toList(),paths=saved.keys.toList())
  currentCoroutineContext().ensureActive()
  withContext(NonCancellable){repo.finishCommand(task,event,"$metadata\n$detail",receipt.commandState(),media);committed=true}
  detail
 }finally{if(!committed)photos.discard(saved.values.toList())}
}

/** Also understands 1.0.21's two-line metadata/result format. */
internal fun commandProblem(event:Rows.Event):String? {
 if(event.kind!="command_job" || event.status in setOf("RUNNING","QUEUED"))return null
 val receipt=runCatching{Json.parseToJsonElement(event.detail.lineSequence().drop(1).first()).jsonObject}.getOrNull()?:return null
 return buildList {
  if(receipt.commandState() in setOf("FAILED","TIMED_OUT")){
   add(receipt.text("exit_code").takeIf{it.isNotBlank()}?.let{"退出码 $it"}?:stateLabel(receipt.commandState()))
   receipt.text("first_error").ifBlank{firstCommandError(receipt.text("output"))}.takeIf{it.isNotBlank()}?.let{add(it)}
  }
  val outputs=receipt.array("unsaved_outputs").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
  if(outputs.isNotEmpty())add("未写入工作目录："+outputs.joinToString("、"))
  val missing=receipt.array("unsaved_media").mapNotNull{(it as? JsonPrimitive)?.contentOrNull}
  if(missing.isNotEmpty())add("未保存："+missing.joinToString("、"))
 }.joinToString(" · ").ifBlank{null}
}
