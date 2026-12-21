package dev.andcode.workbench

import dev.andcode.core.Workspace
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal data class DraftKey(val project:String,val thread:String) // Empty thread = new conversation in this project.
internal data class ComposerDraft(val body:String="",val files:List<String> = emptyList()) {
 val empty get()=body.isEmpty() && files.isEmpty()
 fun encodedFiles()=JsonArray(files.map(::JsonPrimitive)).toString()
 companion object {
  fun decode(body:String,raw:String):ComposerDraft {
   val parsed=runCatching{Json.parseToJsonElement(raw) as? JsonArray}.getOrNull()
   val refs=parsed?.mapNotNull{(it as? JsonPrimitive)?.takeIf{value->value.isString}?.contentOrNull}
     ?.filter(String::isNotBlank)?.distinct().orEmpty()
   return ComposerDraft(body,refs)
  }
 }
}

/** Accessed on the ViewModel's main scope. Conflate edits by owner, not across conversations. */
internal class ComposerDrafts(scope:CoroutineScope,private val write:suspend(DraftKey,ComposerDraft)->Unit,
 private val read:suspend(DraftKey)->ComposerDraft,private val onFailure:(Exception)->Unit) {
 private val pending=linkedMapOf<DraftKey,ComposerDraft>();private val lock=Mutex();private val signal=Channel<Unit>(Channel.CONFLATED)
 init {scope.launch {for(unit in signal){try{flush()}catch(e:CancellationException){throw e}catch(e:Exception){onFailure(e)}}}}
 fun stage(key:DraftKey,value:ComposerDraft){pending[key]=value;signal.trySend(Unit)}
 suspend fun load(key:DraftKey):ComposerDraft=lock.withLock {pending[key]?:read(key).let{pending[key]?:it}}
 /** Commit only the owner's feedback, keeping their unsent text and attachments. */
 suspend fun appendReview(key:DraftKey,feedback:String):ComposerDraft=lock.withLock {
  val prior=pending[key]?:read(key).let{pending[key]?:it}
  require(!prior.body.trimStart().startsWith('/')){"请先处理原会话中未发送的斜杠命令"}
  val body=if(prior.body.isEmpty())feedback else prior.body+"\n\n"+feedback
  val merged=prior.copy(body=body)
  write(key,merged)
  if(pending[key]===prior)pending.remove(key)
  merged
 }
 suspend fun prependQueued(key:DraftKey,prompts:List<String>):ComposerDraft=lock.withLock {
  val prior=pending[key]?:read(key).let{pending[key]?:it}
  val mergedBody=(prompts+listOfNotNull(prior.body.takeIf(String::isNotBlank))).joinToString("\n\n")
  val merged=prior.copy(body=mergedBody)
  write(key,merged)
  if(pending[key]===prior)pending.remove(key)
  merged
 }
 suspend fun flush(){lock.withLock {while(pending.isNotEmpty()){
  val (key,value)=pending.entries.first().toPair();write(key,value);if(pending[key]===value)pending.remove(key)
 }}}
 /** Pending edits arriving before a delete/send must not recreate the erased draft. */
 suspend fun <T> consume(key:DraftKey,transaction:suspend()->T):T=lock.withLock {
  val result=transaction();pending.remove(key);result
 }
 suspend fun <T> consumeProject(project:String,transaction:suspend()->T):T=lock.withLock {
  val result=transaction();pending.keys.removeAll{it.project==project};result
 }

}
