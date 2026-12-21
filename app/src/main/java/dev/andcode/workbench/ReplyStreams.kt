package dev.andcode.workbench

import androidx.compose.runtime.Stable
import dev.andcode.core.StepUsage
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

internal fun replyTextPrefix(text:String,limit:Int=30_000):String {
 require(limit>=0)
 var end=minOf(limit,text.length)
 if(end>0&&text[end-1].isHighSurrogate())end--
 return text.substring(0,end)
}

/** Mutable text and usage are observed by their message, never by the whole WorkbenchUi. */
@Stable internal class ReplyStreams(
 scope:CoroutineScope,
 private val intervalMillis:Long=50L,
 private val clock:()->Long=System::nanoTime,
 private val checkpoint:suspend(String,String,String)->Unit={_,_,_->},
 private val failed:(Throwable)->Unit={}
) {
 private class Slot(val taskId:String,val id:String){
  val visible=MutableStateFlow<String?>(null)
  val usage=MutableStateFlow<StepUsage?>(null)
  var snapshot:StepUsage?=null
  var latest="";var dirty=false;var first=true
  var checkpointAt:Long?=null;var checkpointText=""
  fun close(){visible.value=null;usage.value=null;snapshot=null}
 }
 private val lock=Any()
 private val slots=LinkedHashMap<String,Slot>()
 private val signal=Channel<Unit>(Channel.CONFLATED)
 init {
  require(intervalMillis>0)
  scope.launch {
   for(unit in signal){
    val writes=synchronized(lock){
     val now=clock();val result=mutableListOf<Triple<String,String,String>>()
     slots.values.forEach{s->
      s.usage.value=s.snapshot
      if(s.dirty){s.visible.value=s.latest;s.dirty=false}
      val previous=s.checkpointAt
      if(s.latest.isNotEmpty()&&s.latest!=s.checkpointText&&(previous==null||now-previous>=1_000_000_000L)){
       s.checkpointAt=now;s.checkpointText=s.latest;result+=Triple(s.taskId,s.id,s.latest)
      }
     };result
    }
    writes.forEach{(task,id,text)->
     try{checkpoint(task,id,text)}catch(e:CancellationException){throw e}catch(e:Exception){
      synchronized(lock){slots[id]?.takeIf{it.taskId==task&&it.checkpointText==text}?.checkpointText=""};failed(e)
     }
    }
    delay(intervalMillis)
    // Flush the last burst even if the network goes quiet before the next checkpoint.
    if(synchronized(lock){slots.values.any{it.latest.isNotEmpty()&&it.latest!=it.checkpointText}})signal.trySend(Unit)
   }
  }
 }
 fun open(task:String,id:String)=synchronized(lock){
  if(id !in slots){check(slots.size<256){"too many live reply slots"};slots[id]=Slot(task,id)};Unit
 }
 fun observe(id:String):StateFlow<String?> = synchronized(lock){slots[id]?.visible?.asStateFlow()?:EMPTY}
 fun observeUsage(task:String,id:String):StateFlow<StepUsage?> = synchronized(lock){
  slots[id]?.takeIf{it.taskId==task}?.usage?.asStateFlow()?:EMPTY_USAGE
 }
 fun latestUsage(task:String,id:String):StepUsage? = synchronized(lock){slots[id]?.takeIf{it.taskId==task}?.snapshot}
 fun offerUsage(task:String,id:String,value:StepUsage){
  synchronized(lock){
   val slot=slots[id]?.takeIf{it.taskId==task}?:return
   if(slot.snapshot==value)return
   slot.snapshot=value
   signal.trySend(Unit)
  }
 }
 /** True once, to create the transcript's first visible reply row. */
 fun offer(task:String,id:String,text:String,full:Boolean=false):Boolean=synchronized(lock){
  val slot=slots[id]?.takeIf{it.taskId==task}?:return false
  val bounded=if(full) text else replyTextPrefix(text)
  if(slot.latest==bounded)return false
  slot.latest=bounded;slot.dirty=true;signal.trySend(Unit)
  val first=slot.first&&bounded.isNotBlank();if(first)slot.first=false;first
 }
 fun latest(id:String):String?=synchronized(lock){slots[id]?.latest?.takeIf{it.isNotEmpty()}}
 fun end(id:String)=synchronized(lock){slots.remove(id)?.close();Unit}
 fun clearTask(taskId:String)=synchronized(lock){
  if(taskId.isBlank())return@synchronized
  val it=slots.entries.iterator()
  while(it.hasNext()){val entry=it.next();if(entry.value.taskId==taskId){entry.value.close();it.remove()}}
 }
 fun clear()=synchronized(lock){slots.values.forEach{it.close()};slots.clear()}
 internal fun count()=synchronized(lock){slots.size}
 companion object {
  private val EMPTY=MutableStateFlow<String?>(null).asStateFlow()
  private val EMPTY_USAGE=MutableStateFlow<StepUsage?>(null).asStateFlow()
 }
}
