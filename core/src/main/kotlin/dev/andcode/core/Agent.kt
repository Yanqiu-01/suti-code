package dev.andcode.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.coroutines.coroutineContext

data class SubagentRecord(val id:String,val title:String,val status:String,val detail:String)
private data class SubagentSpec(val title:String,val task:String,val resumeFrom:String="")

interface AgentSink {
 suspend fun goalPlan(steps:List<GoalStep>){}
 suspend fun state(state:TaskState,detail:String="")
 suspend fun event(kind:String,title:String,detail:String,status:String="COMPLETED",patchId:String=""):String
 suspend fun updateEvent(id:String,detail:String,status:String)
 suspend fun finishToolPreface(id:String,detail:String){updateEvent(id,detail,"COMPLETED")}
 suspend fun patches(drafts:List<PatchDraft>){drafts.forEach{patch(it)}}
 suspend fun revisePatch(id:String,draft:PatchDraft){error("当前存储不支持修订补丁")}
 suspend fun retry(notice:RetryNotice?){}
 suspend fun contextUsage(inputTokens:Int?){}
 suspend fun temporaryUsage(inputTokens:Int?){contextUsage(inputTokens)}
 suspend fun contextBudget(budget:ContextBudget){}
 suspend fun patch(draft:PatchDraft)
 suspend fun applyPatch(id:String){error("当前宿主不支持自动应用补丁")}
 suspend fun applyBatch(drafts:List<PatchDraft>,checkActive:()->Unit){error("当前宿主不支持自动批量应用补丁")}
 suspend fun compacted(before:List<Message>,result:CompactionResult,automatic:Boolean){history(result.messages)}
 suspend fun history(messages:List<Message>)
 suspend fun subagentHistory():List<SubagentRecord> = emptyList()
 fun delta(eventId:String,text:String)
 fun stepUsage(eventId:String,value:StepUsage) {}
}
class Agent(
 private val api:ApiClient=ApiClient(),
 private val webSearch:WebSearchProvider=WebSearchClient(),
 private val stop:TaskStopSignal=TaskStopSignal(),
 private val freeHeapBytes:()->Long={defaultAvailableHeapBytes()},
) {
 private val subagentStops=java.util.concurrent.ConcurrentHashMap<String,()->Unit>()
 @Volatile private var activeMainApi:ApiClient?=null
 @Volatile private var retryPolicyOverride:RetryPolicy?=null
 private val activeRetrySessions=java.util.concurrent.ConcurrentHashMap.newKeySet<RetrySession>()
 fun updateRetryPolicy(policy:RetryPolicy){
  retryPolicyOverride=policy
  activeRetrySessions.forEach{it.updatePolicy(policy)}
 }
 @Volatile private var acceptingSteer:Boolean=false
 private val steerLock=Any()
 private var acceptedBundle:ReferenceBundle? = null
 private class Addition(val text:String,val files:ReferenceBundle?=null,
  val commit:(suspend (String,List<Message>)->Unit)?=null){
  val accepted=kotlinx.coroutines.CompletableDeferred<Boolean>()
 }
 private val steerPending=ArrayDeque<Addition>()
 private val steerWakeup=Channel<Unit>(Channel.CONFLATED)
 @Volatile private var leaveWorkersRunning=false
 fun requestMainStop(){
  leaveWorkersRunning=true
  stopParent()
 }
 fun requestStop(){
  leaveWorkersRunning=false
  stopParent()
  cancelAllSubagents()
 }
 private fun stopParent(){
  synchronized(steerLock){acceptingSteer=false}
  stop.request()
  activeMainApi?.stopActiveRequests()
  api.stopActiveRequests()
 }
 /** Steer the active parent agent mid-turn without interrupting any independent background subagents. */
 fun steer(message:String):Boolean=enqueue(Addition(message.trim()))
 suspend fun steerPrepared(text:String,files:ReferenceBundle,commit:suspend (String,List<Message>)->Unit):Boolean {
  val add=Addition(text,files,commit)
  if(!enqueue(add))return false
  return withContext(NonCancellable) { add.accepted.await() }
 }
 private fun enqueue(add:Addition):Boolean {
  if(add.text.isBlank())return false
  val previous=synchronized(steerLock){
   if(!acceptingSteer || stop.requested)return false
   // Validate the cumulative media limit before interrupting a live request.
   add.files?.let { extra ->
    val current = acceptedBundle ?: return false
    current.checkAddition(extra)
   }
   steerPending.addLast(add)
   activeMainApi
  }
  steerWakeup.trySend(Unit)
  previous?.stopActiveRequests()
  return true
 }
 private fun hasPendingSteer():Boolean = synchronized(steerLock){steerPending.isNotEmpty()}
 private fun closeIfIdle():Boolean=synchronized(steerLock){
  if(steerPending.isNotEmpty())false else {acceptingSteer=false;true}
 }
 fun hasActiveSubagents():Boolean = subagentStops.isNotEmpty()
 fun cancelSubagent(eventId:String):Boolean {
  val action=subagentStops.remove(eventId) ?: return false
  action()
  return true
 }
 fun cancelAllSubagents():Int {
  var count=0
  var failure:Exception?=null
  for(key in subagentStops.keys.toTypedArray()){
   try {
    if(cancelSubagent(key))count++
   } catch(error:CancellationException) {
    throw error
   } catch(error:Exception) {
    val first=failure
    if(first==null)failure=error else if(first!==error)first.addSuppressed(error)
   }
  }
  failure?.let{throw it}
  return count
 }

 private inner class SubagentPool(
  parentContext:kotlin.coroutines.CoroutineContext,
  private val config:ApiConfig,
  private val workspace:Workspace,
  private val references:List<String>,
  private val policy:ContextPolicy,
  private val workspaceContext:WorkspaceContext,
  private val customSystem:String,
  private val sink:AgentSink,
  private val workDirectory:Boolean,
  private val subagent:Boolean,
  private val subagentConfig:ApiConfig? = null,
  private val subagentConfigProvider:(suspend ()->ApiConfig?)? = null,
  private val compactionConfig:ApiConfig? = null,
  private val compactionEffortExplicit:Boolean = false,
  private val compactionWindowTokens:Int? = null,
 ) {
  private val slots=Semaphore(SUBAGENT_MAX_CONCURRENCY)
  private val scope=CoroutineScope(parentContext+SupervisorJob(parentContext[Job]))
  private val stateLock=Any()
  private val active=LinkedHashMap<String,Pair<String,Job>>()
  private val completedQueue=ArrayDeque<Triple<String,String,JsonObject>>()
  private val records=LinkedHashMap<String,SubagentRecord>()
  private val signal=Channel<Unit>(Channel.CONFLATED)
  private val settled=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
  private val allIds=java.util.Collections.synchronizedList(mutableListOf<String>())

  private val liveProgress=java.util.concurrent.ConcurrentHashMap<String,String>()

  fun hasWork():Boolean = synchronized(stateLock){ active.isNotEmpty() || completedQueue.isNotEmpty() }

  fun updateLiveProgress(id:String,status:String,detail:String) {
   liveProgress[id]=detail
   synchronized(stateLock){
    val old=records[id]
    if(old!=null) records[id]=old.copy(status=status,detail=detail)
   }
  }

  suspend fun syncPersisted():List<SubagentRecord> {
   val stored=runCatching{ sink.subagentHistory() }.getOrDefault(emptyList())
   synchronized(stateLock){
    for(item in stored){
     if(item.id !in active) records[item.id]=item
     else {
      val current=records[item.id]
      val progress=liveProgress[item.id]?.takeIf(String::isNotBlank) ?: item.detail
      if(current!=null && progress.length>=current.detail.length) records[item.id]=current.copy(detail=progress)
     }
    }
    return records.values.toList()
   }
  }

  fun persistedIndexNote():String {
   val items=synchronized(stateLock){ records.values.toList() }
   if(items.isEmpty())return ""
   val interrupted=items.filter{it.status in setOf("CANCELLED","FAILED","INTERRUPTED")}
   val completed=items.filter{it.status=="COMPLETED"}
   return buildString {
    append("\n\n[本会话已持久化保存的子组记录（共 ").append(items.size)
     .append(" 项：已完成 ").append(completed.size)
     .append("，中止/失败可续做 ").append(interrupted.size)
     .append("）")
    append("\n重要：严禁无视已有子组进度直接重开同名/重复子组覆盖原工作。")
    append("\n- 已完成或运行中子组：先调用 read_subagent(id=...) 读取完整内容或当前进度再决定下一步。")
    append("\n- 已中止/失败子组（CANCELLED/INTERRUPTED/FAILED）：优先调用 dispatch_subagents 时为任务传 resume_from=\"<id>\" 沿用已保存的阶段发现与已查步骤继续完成，而不是从零重做。")
    items.takeLast(24).forEach { r ->
     append("\n- id=").append(r.id)
      .append(" · ").append(r.title.wholePrefix(60))
      .append(" · ").append(r.status)

    }
    append("]")
   }
  }

  suspend fun launch(
   jobs:List<SubagentSpec>,
   bundle:ReferenceBundle,
   parentContextBrief:String,
   childPhoneTools:PhoneTools?,
  ):List<String> {
   val launchedIds=mutableListOf<String>()
   if(jobs.any{it.resumeFrom.isNotBlank()}) syncPersisted()
   jobs.forEach{spec->
    val title=spec.title
    val prior=spec.resumeFrom.takeIf(String::isNotBlank)?.let{resumeId->
     synchronized(stateLock){ records[resumeId] }
      ?: error("resume_from 指定的子组不存在：$resumeId；请先核对持久化子组 ID")
    }
    require(prior?.status !in setOf("QUEUED","RUNNING")){"该子组仍在运行"}
    val saved=prior?.let{it.copy(detail=config.redact(it.detail))}
    val resolvedSubConfig=(runCatching { subagentConfigProvider?.invoke() }.getOrNull() ?: subagentConfig ?: config)
    val customSubModel=resolvedSubConfig.id!=config.id || resolvedSubConfig.model!=config.model || resolvedSubConfig.route!=null
    val modelTag=if(customSubModel) " · ${resolvedSubConfig.displayLabel()}" else ""
    val initialStatusText=if(prior==null) "排队中$modelTag" else "排队中（续做 ${prior.title.wholePrefix(40)}）$modelTag"
    val eventId=sink.event("subagent","子智能体 · $title",initialStatusText,"QUEUED")
    val workerConfig=resolvedSubConfig.withStickyKey("subagent:$eventId")
    launchedIds+=eventId
    allIds+=eventId
    val childStop=TaskStopSignal()
    val childApi=api.child()
    subagentStops[eventId]={
     childStop.request()
     childApi.stopActiveRequests()
    }
    if(stop.requested && !leaveWorkersRunning)cancelSubagent(eventId)

    // Start lazily after registering in `active` under stateLock so a fast completion can never race ahead.
    val job=scope.launch(Dispatchers.IO,start=CoroutineStart.LAZY){
     var outcome:JsonObject?=null
     var fullReport=""
     try {
      val (res,report)=runSingleSubagent(
       workerConfig,workspace,title,spec.task,saved,eventId,childStop,childApi,slots,bundle.selectedPaths,bundle,
       policy,workspaceContext,customSystem,sink,workDirectory,settled,parentContextBrief,
       subagentPhoneTools(childPhoneTools?.forWorker(childStop)),
       compactionConfig=compactionConfig,
       compactionEffortExplicit=compactionEffortExplicit,
       compactionWindowTokens=compactionWindowTokens,
       onProgress={status,detail->updateLiveProgress(eventId,status,detail)},
      )
      outcome=res
      fullReport=report
     } catch(e:CancellationException) {
      throw e
     } catch(e:Throwable) {
      val reason=config.redact(e.message?.takeIf(String::isNotBlank) ?: e.javaClass.simpleName)
      fullReport="子任务异常终止：$reason"
      runCatching{ sink.updateEvent(eventId,fullReport,"FAILED") }
      settled+=eventId
      outcome=buildJsonObject{
       put("status","FAILED")
       put("text",fullReport.wholePrefix(TOOL_CHARS))
       put("truncated",false)
      }
     } finally {
      liveProgress.remove(eventId)
      val finalOutcome=outcome ?: buildJsonObject{
       put("status","CANCELLED")
       put("text","子任务已停止")
       put("truncated",false)
      }
      val finalStatus=finalOutcome.text("status").ifBlank{"CANCELLED"}
      val finalDetail=fullReport.ifBlank{finalOutcome.text("text")}
      synchronized(stateLock){
       records[eventId]=SubagentRecord(eventId,title,finalStatus,finalDetail)
       completedQueue.addLast(Triple(eventId,title,finalOutcome))
       active.remove(eventId)
      }
      signal.trySend(Unit)
     }
    }
    synchronized(stateLock){
     active[eventId]=title to job
     records[eventId]=SubagentRecord(eventId,title,"QUEUED",initialStatusText)
    }
    job.start()
   }
   return launchedIds
  }

  suspend fun collect(waitMode:String,batchIds:List<String>?=null):JsonObject {
   val batchFilter=if(waitMode=="all" && batchIds!=null) batchIds.toSet() else null
   val collected=mutableListOf<Triple<String,String,JsonObject>>()
   fun drainReady() {
    synchronized(stateLock){
     if(batchFilter==null){
      while(completedQueue.isNotEmpty()){
       collected+=completedQueue.removeFirst()
      }
     }else{
      val iter=completedQueue.iterator()
      while(iter.hasNext()){
       val entry=iter.next()
       if(entry.first in batchFilter){
        collected+=entry
        iter.remove()
       }
      }
     }
    }
   }
   fun isAnyActive(targets:Set<String>?=null):Boolean = synchronized(stateLock){
    if(targets==null) active.isNotEmpty() else targets.any{ active.containsKey(it) }
   }
   fun runningSnapshot():List<Pair<String,String>> = synchronized(stateLock){
    active.entries.map{ it.key to it.value.first }
   }
   drainReady()
   var steered=false
   if(waitMode=="all"){
    val targets=batchIds?.toSet() ?: synchronized(stateLock){ active.keys.toSet() }
    while(isAnyActive(targets)){
     stop.check()
     if(!subagent && hasPendingSteer()){steered=true;break}
     val wokeBySteer=stop.operation {
      select<Boolean> {
       signal.onReceive { false }
       if(!subagent) steerWakeup.onReceive { true }
      }
     }
     drainReady()
     if(wokeBySteer && hasPendingSteer()){steered=true;break}
    }
    drainReady()
   } else if(waitMode=="any"){
    while(collected.isEmpty() && isAnyActive()){
     stop.check()
     if(!subagent && hasPendingSteer()){steered=true;break}
     val wokeBySteer=stop.operation {
      select<Boolean> {
       signal.onReceive { false }
       if(!subagent) steerWakeup.onReceive { true }
      }
     }
     drainReady()
     if(wokeBySteer && hasPendingSteer()){steered=true;break}
    }
    drainReady()
   }
   val runningList=synchronized(stateLock){drainReady();runningSnapshot()}
   val ordered=if(waitMode=="all" && batchIds!=null && !steered){
    val order=batchIds.withIndex().associate{it.value to it.index}
    collected.sortedBy{order[it.first] ?: Int.MAX_VALUE}
   } else collected
   val persistedList=if(ordered.isEmpty() && runningList.isEmpty()) syncPersisted() else emptyList()
   val completedCount=ordered.count{it.third.text("status")=="COMPLETED"}
   val failedCount=ordered.count{it.third.text("status")=="FAILED"}
   val stoppedCount=ordered.count{it.third.text("status")=="CANCELLED"}
   val overall=when {
    runningList.isNotEmpty() -> "RUNNING"
    ordered.isEmpty() && persistedList.isNotEmpty() -> "SYNCED"
    ordered.isEmpty() -> "COMPLETED"
    completedCount==ordered.size -> "COMPLETED"
    else -> "PARTIAL"
   }
   return buildJsonObject{
    put("status",overall)
    put("completed_count",completedCount)
    put("failed_count",failedCount)
    put("stopped_count",stoppedCount)
    put("running_count",runningList.size)
    if(steered)put("interrupted_by_user_steer",true)
    put("results",buildJsonArray{ordered.forEach{(id,title,res)->add(buildJsonObject{put("id",id);put("title",title);put("result",res)})}})
    if(runningList.isNotEmpty()){
     put("running_subagents",buildJsonArray{runningList.forEach{(id,title)->add(buildJsonObject{
      put("id",id)
      put("title",title)
      val snap=liveProgress[id]?.takeIf(String::isNotBlank)
       ?: synchronized(stateLock){ records[id]?.detail.orEmpty() }
      if(snap.isNotBlank()) put("progress_preview",config.redact(snap).wholePrefix(240))
     })}})
    }
    if(persistedList.isNotEmpty()){
     put("persisted_count",persistedList.size)
     put("persisted_subagents",buildJsonArray{
      persistedList.takeLast(32).forEach{r->
       add(buildJsonObject{
        put("id",r.id)
        put("title",r.title)
        put("status",r.status)
        put("chars",r.detail.length)
        put("preview",config.redact(r.detail).wholePrefix(240))
       })
      }
     })
    }
    put("note",when {
     steered && runningList.isNotEmpty() -> "用户发来了新指令，已优先响应用户；其余 ${runningList.size} 个子智能体未被中断，仍在后台独立运行。可用 read_subagent(id=...) 读取任一运行中子组的实时进展。"
     runningList.isNotEmpty() -> "已有 ${ordered.size} 个子智能体完成，其余 ${runningList.size} 个仍在后台并行运行。你现在可以立即向用户汇报阶段进展、用 read_subagent(id=...) 查看运行中或已完成子组进度、用 dispatch_subagents（建议 wait_mode=\"any\"；若续做中止/失败子组请传 resume_from）派发下一步子任务填补空闲槽位，或调用 wait_subagents 等待下一批完成。"
     persistedList.isNotEmpty() -> "当前没有仍在后台运行的子智能体；本会话共有 ${persistedList.size} 个子组记录完整保存在本地（未丢失）。请优先调用 read_subagent(id=...) 读取已完成/已中止子组的完整记录；如需续做已中止或失败子组，调用 dispatch_subagents 并传 resume_from=\"<id>\" 沿用原进度，不要重新开组覆盖原工作。"
     stoppedCount>0 || failedCount>0 -> "部分子智能体已停止或失败；中止前的阶段性发现与已查步骤均已持久化保留（可用 read_subagent(id=...) 读取）。如需继续未完成部分，请调用 dispatch_subagents 并设置 resume_from=\"<原id>\" 续做，不要从零重开覆盖。"
     else -> "子智能体只读分析结果已持久化保存（如被截断可调用 read_subagent(id=...) 分页读取完整报告）。请整合结果并由主智能体提出修改。"
    })
   }
  }

  suspend fun readRecord(id:String,requested:Int,count:Int,allowance:Int):String {
   require(requested>=0 && count in 1..32000){"读取范围无效：offset 不能为负，max_chars 须在 1–32000"}
   var rec=synchronized(stateLock){ records[id] }
   if(rec==null || rec.status in setOf("QUEUED","RUNNING")){
    syncPersisted()
    rec=synchronized(stateLock){ records[id] }
   }
   if(rec==null){
    val known=synchronized(stateLock){ records.values.toList() }
    val hint=if(known.isEmpty())"本会话暂无子组记录" else "可用子组 ID：" + known.takeLast(12).joinToString("；"){"${it.id}(${it.title},${it.status})"}
    error("未找到子组 $id；$hint")
   }
   val rawDetail=if(rec.status in setOf("QUEUED","RUNNING")) {
    liveProgress[id]?.takeIf(String::isNotBlank) ?: rec.detail
   } else rec.detail
   val text=config.redact(rawDetail)
   require(requested<=text.length){"offset 超出子组报告长度（共 ${text.length} 字符）"}
   fun boundary(i:Int)=if(i>0 && i<text.length && text[i-1].isHighSurrogate() && text[i].isLowSurrogate())i-1 else i
   val start=boundary(requested)
   val first=if(start==text.length)start else start+Character.charCount(text.codePointAt(start))
   var end=maxOf(first,boundary(start+minOf(count,text.length-start)))
   while(true){
    val page=buildJsonObject{
     put("id",rec.id)
     put("title",rec.title)
     put("status",rec.status)
     put("content",text.substring(start,end))
     put("offset",start)
     put("total_chars",text.length)
     if(end<text.length)put("next_offset",end)
    }.toString()
    val safe=config.redact(page)
    if(safe.length<=TOOL_CHARS && (ToolBatchBudget.payloadCost(safe)<=allowance || end==first))return page
    require(end>first){"子组报告单页超出预算，请缩小 max_chars"}
    end=maxOf(first,boundary(start+(end-start)/2))
   }
  }

  suspend fun cleanup() {
   if(leaveWorkersRunning) {
    // The run lease and its event sink stay alive; do not restart the main model.
    val pending=synchronized(stateLock){active.values.map{it.second}}
    pending.forEach{it.join()}
   }
   cancelAllSubagents()
   scope.cancel()
   signal.close()
   val leftovers=synchronized(allIds){allIds.toList()}
   leftovers.forEach{subagentStops.remove(it)}
   leftovers.filterNot{it in settled}.forEach{id->
    val saved=liveProgress.remove(id)?.takeIf(String::isNotBlank)
    val detail=if(saved==null) "已停止" else "[父任务停止 · 已保留中止前进展]\n\n$saved"
    sink.updateEvent(id,detail,"CANCELLED")
   }
  }
 }

 private inner class ToolExecutor(
  private val config:ApiConfig,
  private val workspace:Workspace,
  private val sink:AgentSink,
  var bundle:ReferenceBundle,
  private val workspaceContext:WorkspaceContext,
  private val workDirectory:Boolean,
  private val editScope:EditScope,
  private val phonePathResolver:((DeviceRef)->String?)?,
  private val coding:CodingRuntime?,
  private val subagent:Boolean,
  private val targetMode:Boolean,
  private val planMode:Boolean,
  private val phoneTools:PhoneTools?,
  private val access:PhoneAccess,
  private val manualApproval:Boolean,
  private val pool:SubagentPool,
  val drafts:MutableMap<String,PatchDraft>,
  var pending:Int,
  private val imageRuntime:ImageApiRuntime?,
  private val imageClient:ImageApiClient,
 ) {
  var screen:Pair<String,String>?=null
  var jpeg:String?=null
  private val canEdit:Boolean get()=workDirectory || editScope.hasAny

  private fun normalizeInsideWorkspace(file:java.io.File):String {
   // Persist a phone patch's actual destination. Never rebase it on a later conversation root.
   if(editScope.workDir.isNotBlank())return file.path
   if(workDirectory) {
    val rootPath=workspace.root.canonicalFile.toPath()
    val targetPath=runCatching{file.canonicalFile.toPath()}.getOrElse{file.toPath().normalize()}
    if(targetPath.startsWith(rootPath) && targetPath!=rootPath) {
     return rootPath.relativize(targetPath).toString().replace('\\','/')
    }
   }
   return file.path
  }

  private fun resolveEditablePath(raw:String,create:Boolean=false):String {
   val trimmed=raw.trim()
   require(trimmed.isNotEmpty()){"路径不能为空"}
   if(DeviceRef.isDevice(trimmed)) {
    val resolved=phonePathResolver?.invoke(DeviceRef.parse(trimmed))
    require(resolved!=null && editScope.hasAny){"手机引用只读；请先在左下角「工作目录与编辑权限」中授权该文件或所在文件夹"}
    val authorized=editScope.resolveAuthorized(resolved,create)
    return normalizeInsideWorkspace(authorized)
   }
   if(java.io.File(trimmed).isAbsolute) {
    if(editScope.hasAny) {
     val authorized=editScope.resolveAuthorized(trimmed,create)
     return normalizeInsideWorkspace(authorized)
    }
    if(workDirectory) {
     val rootPath=workspace.root.canonicalFile.toPath()
     val candidate=java.io.File(trimmed)
     val targetPath=if(candidate.exists()) runCatching{candidate.canonicalFile.toPath()}.getOrElse{candidate.toPath().normalize()} else candidate.toPath().normalize()
     if(targetPath.startsWith(rootPath) && targetPath!=rootPath) {
      return rootPath.relativize(targetPath).toString().replace('\\','/')
     }
    }
    throw IllegalArgumentException("该绝对路径未在当前会话的可编辑权限内：$trimmed；请在左下角「工作目录与编辑权限」中授权对应文件夹或文件。")
   }
   require(workDirectory){"未指定工作目录，请使用已授权的绝对路径或在左下角「工作目录与编辑权限」中选定工作目录"}
   if(editScope.workDir.isNotBlank()) {
    val target=workspace.resolve(trimmed)
    return editScope.resolveAuthorized(target.path,create).path
   }
   return trimmed
  }

  private suspend fun recordPatch(d:PatchDraft){
   val location=if(java.io.File(d.path).isAbsolute || editScope.workDir.isNotBlank()) "已写入原文件" else "已写入工作副本"
   if(manualApproval)sink.event("patch","审查变更 · ${d.path}","等待手动审批；点击打开 Diff","WAITING_APPROVAL",d.id)
   else sink.event("patch","变更已应用 · ${d.path}",location,"COMPLETED",d.id)
  }

  suspend fun executeOne(call:ToolCall,allowance:Int,batchBudget:ToolBatchBudget,history:MutableList<Message>) {
   val decoded=runCatching{Json.parseToJsonElement(call.arguments).jsonObject}
   val target=when(call.name){
    "phone_use"->decoded.getOrNull()?.text("action").orEmpty()
    "curl"->decoded.getOrNull()?.let{obj->
     val method=obj.text("method",if("body" in obj)"POST" else "GET").uppercase()
     val host=obj.text("url").toHttpUrlOrNull()?.host.orEmpty()
     listOf(method,host).filter(String::isNotBlank).joinToString(" ")
    }.orEmpty()
    "read_subagent"->decoded.getOrNull()?.text("id").orEmpty()
    else->decoded.getOrNull()?.let{it.text("path").ifBlank{it.text("query").ifBlank{it.text("command").ifBlank{it.text("url")}}}}.orEmpty()
   }
   val eventId=sink.event(call.name,listOf(label(call.name),target.wholePrefix(150)).filter(String::isNotBlank).joinToString(" · "),"", "RUNNING")
   val result=try {stop.operation {
    dispatch(call,decoded.getOrThrow(),eventId,allowance,history)
   }}catch(e:ApiRequestStopped){sink.updateEvent(eventId,"用户停止","CANCELLED");throw e}
   catch(e:CancellationException){withContext(NonCancellable){sink.updateEvent(eventId,"用户停止","CANCELLED")};throw e}catch(e:Exception) {
    val message=e.message?.takeIf{it.isNotBlank()}?:"${e.javaClass.simpleName.ifBlank{"Exception"}}：服务未提供详细错误信息"
    "工具失败：$message"
   }
   if(stop.requested){sink.updateEvent(eventId,"用户停止","CANCELLED");throw ApiRequestStopped()}
   val detail=config.redact(result)
   val clean=ToolOutput.forModel(call.name,detail,decoded.getOrNull(),allowance)
   val live=screen?.takeIf{it.first==call.id}?.second
   batchBudget.charge(clean,live,live!=null && jpeg!=null)
   val commandState=if(call.name=="run_command")runCatching{Json.parseToJsonElement(detail).jsonObject.commandState()}.getOrDefault("FAILED") else ""
   val httpFailure=call.name=="curl" && (detail.substringAfter("HTTP ","").take(3).toIntOrNull()?:0)>=400
   if(!manualApproval || call.name!="propose_patch" || detail.startsWith("工具失败"))sink.updateEvent(eventId,detail,if(commandState=="DENIED")"CANCELLED" else if(httpFailure || detail.startsWith("工具失败") || commandState.isNotEmpty() && commandState!="COMPLETED")"FAILED" else "COMPLETED")
   history+=Message("tool",clean,callId=call.id);sink.history(history)
  }

  suspend fun dispatch(call:ToolCall,args:JsonObject,eventId:String,allowance:Int,history:List<Message>):String {
   val allowed=when(call.name) {
    "find_files" -> setOf("query","max_results","offset")
    "list_files" -> setOf("path","max_results","offset")
    "workspace_info" -> setOf<String>()
    "read_file" -> setOf("path","start_line","max_lines","start_column")
    "search_code" -> setOf("query")
    "glob" -> setOf("pattern","max_results","offset")
    "grep" -> setOf("pattern","path_glob","case_sensitive","max_results")
    "web_search" -> setOf("query","engine","max_results")
    "web_open" -> setOf("url")
    "phone_use" -> PhoneSchema.screen(access.screenshots).keys
    "curl" -> PhoneSchema.curl.keys
    "propose_patch" -> setOf("path","old_text","new_text","create")
    "propose_patches" -> setOf("changes")
    "read_patch" -> setOf("patch_id","offset","max_chars")
    "revise_patch" -> setOf("patch_id","old_text","new_text")
    "run_command" -> setOf("command","directory","timeout_seconds","save_outputs")
    "dispatch_subagents" -> setOf("tasks","wait_mode")
    "wait_subagents" -> setOf("wait_mode")
    "read_subagent" -> setOf("id","offset","max_chars")
    "update_goal_plan","update_plan" -> setOf("steps")
    "generate_image" -> setOf("prompt","model","n","size","quality","background","output_format","response_format","output_path","base_url","api_key","identity")
    "edit_image" -> setOf("prompt","images","mask","model","n","size","quality","background","output_format","response_format","output_path","base_url","api_key","identity")
    else -> error("未提供此工具")
   }
   require(args.keys.all { it in allowed }) { "工具包含未知参数" }
   if(subagent)require(call.name in READ_ONLY_TOOLS || (call.name=="curl" && access.curl)){"子智能体仅可只读分析；不可委派、修改文件、操作屏幕或运行命令"}
   if(planMode)require(call.name in PLAN_TOOLS){"计划模式为只读：此模式不会提出补丁、修改目标状态、分发子智能体或执行命令。请继续只读调查并返回实施计划。"}
   return when(call.name) {
    "phone_use" -> {
     require(phoneTools!=null && access.screen){"请在输入框＋中为本轮启用手机操作"}
     require(required(args,"action") in PhoneSchema.screen(access.screenshots).obj("action").array("enum").map{it.jsonPrimitive.content}){"该动作未启用"}
     require(config.redact(call.arguments)==call.arguments){"操作包含连接密钥"}
     val r=phoneTools.phone(args)
     if(r.jpegBase64!=null)require(access.screenshots){"截图未启用"}
     screen=call.id to ToolOutput.forModel(call.name,config.redact(r.text),args,(allowance-if(r.jpegBase64==null)0 else 2048).coerceAtLeast(0));jpeg=r.jpegBase64
     r.summary
    }
    "curl" -> {
     require(phoneTools!=null && access.curl){"请在输入框＋中为本轮启用后台 curl"}
     require(config.redact(call.arguments)==call.arguments){"请求包含连接密钥"}
     phoneTools.curl(BackgroundCurl.parse(args))
    }
    "generate_image","edit_image" -> {
     val runtime=requireNotNull(imageRuntime){"当前环境未启用图片生成与编辑接口"}
     val promptText=required(args,"prompt")
     val modelName=args.text("model").ifBlank{"gpt-image-1"}
     val nCount=(args["n"] as? JsonPrimitive)?.intOrNull ?: 1
     val baseUrl=args.text("base_url").ifBlank{config.baseUrl}
     val overrideKey=args.text("api_key").trim()
     val effectiveKey=overrideKey.ifBlank{config.key}
     val effectiveIdentity=when(args.text("identity").trim().lowercase()){
      "codex"->ApiIdentity.CODEX
      "claude"->ApiIdentity.CLAUDE
      else->config.identity
     }
     val generated=try {
      if(call.name=="generate_image"){
       imageClient.generate(
        baseUrl=baseUrl,
        apiKey=effectiveKey,
        identity=effectiveIdentity,
        request=ImageGenerateRequest(
         prompt=promptText,
         model=modelName,
         n=nCount,
         size=args.text("size"),
         quality=args.text("quality"),
         background=args.text("background"),
         outputFormat=args.text("output_format"),
         responseFormat=args.text("response_format"),
        ),
       )
      }else{
       val imagePaths=args.array("images").mapNotNull{(it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)}
       require(imagePaths.size in 1..ImageApiClient.MAX_EDIT_IMAGES){"edit_image 单次需提供 1 到 ${ImageApiClient.MAX_EDIT_IMAGES} 张源图片"}
       var remaining=ImageApiClient.MAX_EDIT_TOTAL_BYTES
       suspend fun readImage(path:String):Pair<String,ByteArray>{
        require(remaining>0){"edit_image 源图片和遮罩总大小超过 32 MiB"}
        val limit=minOf(ImageApiClient.MAX_INPUT_IMAGE_BYTES,remaining)
        return runtime.readInputImage(path,limit).also {
         require(it.second.size in 1..limit){"源图片为空或超过本次剩余大小上限"}
         remaining-=it.second.size
        }
       }
       val loaded=imagePaths.map{readImage(it)}
       val maskPair=args.text("mask").trim().takeIf(String::isNotBlank)?.let{readImage(it)}
       imageClient.edit(
        baseUrl=baseUrl,
        apiKey=effectiveKey,
        identity=effectiveIdentity,
        request=ImageEditRequest(
         prompt=promptText,
         images=loaded,
         mask=maskPair,
         model=modelName,
         n=nCount,
         size=args.text("size"),
         quality=args.text("quality"),
         background=args.text("background"),
         outputFormat=args.text("output_format"),
         responseFormat=args.text("response_format"),
        ),
       )
      }
     }catch(e:CancellationException){
      throw e
     }catch(e:Exception){
      val msg=e.message.orEmpty().let{if(overrideKey.length>=ApiConfig.MIN_REDACT_LENGTH) it.replace(overrideKey,"[密钥已隐藏]") else it}
      throw IllegalStateException(msg.ifBlank{"图片接口调用失败"},e)
     }
     val outputPath=args.text("output_path").trim().takeIf(String::isNotBlank)
     val saved=runtime.saveGeneratedImages(eventId,generated.map{it.extension to it.bytes},outputPath)
     buildJsonObject {
      put("status","COMPLETED")
      put("model",modelName)
      put("identity",effectiveIdentity.kind.name)
      put("count",saved.size)
      put("images",buildJsonArray {
       saved.forEachIndexed{idx,item->
        add(buildJsonObject {
         put("photo_key",item.photoKey)
         put("path",item.displayPath)
         item.writtenPath?.let{put("written_path",it)}
         put("bytes",item.bytes)
         generated.getOrNull(idx)?.revisedPrompt?.takeIf(String::isNotBlank)?.let{put("revised_prompt",it)}
        })
       }
      })
     }.toString()
    }
    "find_files" -> {require(workDirectory){"未指定工作目录，请使用 list_files 查看引用"};workspace.findFiles(required(args,"query"),resultOffset(args),resultCount(args,50))}
    "list_files" -> {
     val reqPath=args.text("path",".")
     if(GlobalFileAccess.isGlobalPath(reqPath)) GlobalFileAccess.listDirectory(reqPath,resultCount(args,300),resultOffset(args))
     else if(!workDirectory || DeviceRef.isDevice(reqPath))bundle.phoneList(reqPath,null,resultCount(args,300),resultOffset(args))
     else workspace.listing(reqPath,resultCount(args,300),resultOffset(args)).toolText()
    }
    "workspace_info" -> buildJsonObject{val info=if(workDirectory)workspace.info(workspaceContext) else readOnlyMetadata(editScope);for((k,v) in Json.parseToJsonElement(info).jsonObject)put(k,v);put("selected_phone_files",Json.parseToJsonElement(bundle.phoneList(".",null,500,0)))}.toString()
    "read_file" -> {
     val pathValue=args["path"] as? JsonPrimitive
     val path=pathValue?.takeIf{it.isString}?.content.orEmpty()
     val line=pageInteger(args,"start_line",1);val lines=pageInteger(args,"max_lines",4000);val column=pageInteger(args,"start_column",1)
     val invalid=if(path.isBlank())"缺少有效的 path" else pageRangeError(line,lines,column,ToolOutput.READ_FILE_MAX_CHARS)
     if(invalid!=null){
      "工具失败：$invalid"
     }else{
      val phone=DeviceRef.isDevice(path)
      val global=GlobalFileAccess.isGlobalPath(path)
      require(phone || global || workDirectory){"未指定工作目录，请使用手机绝对路径或本轮引用的完整手机文件标识"}
      var size=ToolOutput.READ_FILE_MAX_CHARS;var text:String
      do{
       val page=try {
        when {
         phone -> bundle.phonePage(path,line,lines,column,size)
         global -> GlobalFileAccess.readPage(path,line,lines,column,size)
         else -> workspace.readPage(path,line,lines,column,size)
        }
       } catch(e:IllegalArgumentException) {
        val msg=e.message.orEmpty()
        if("UTF-8" !in msg && "NUL" !in msg) throw e
        when {
         phone -> bundle.inspectPhoneBinaryPage(path,line,lines,column,size)
         global -> GlobalFileAccess.inspectBinaryPage(path,line,lines,column,size)
         else -> BinaryInspector.inspectFile(workspace.resolve(path),path,line,lines,column,size)
        }
       }
       text=page.toolText()
       val safe=config.redact(text)
       val cost=ToolBatchBudget.payloadCost(safe)
       if((safe.length<=ToolOutput.READ_FILE_MAX_CHARS && cost<=allowance) || size==500)break
       size=maxOf(500,minOf(size/2,(size.toLong()*allowance/cost*9/10).toInt()))
      }while(true)
      text
     }
    }
    "search_code" -> if(!workDirectory)bundle.phoneGrep(required(args,"query"),"",false,80) else workspace.search(required(args,"query"))
    "glob" -> {
     val pattern=required(args,"pattern")
     if(GlobalFileAccess.isGlobalPath(pattern)) GlobalFileAccess.globPath(pattern,resultCount(args,300),resultOffset(args))
     else if(!workDirectory || DeviceRef.isDevice(pattern))bundle.phoneList(".",pattern,resultCount(args,300),resultOffset(args))
     else workspace.listing(maxResults=resultCount(args,300),offset=resultOffset(args),pattern=pattern).toolText()
    }
    "grep" -> {val pattern=required(args,"pattern");val glob=args.text("path_glob");val sensitive=args["case_sensitive"]?.jsonPrimitive?.booleanOrNull?:false;val limit=args["max_results"]?.jsonPrimitive?.intOrNull?:120
     when {
      GlobalFileAccess.isGlobalPath(glob) -> GlobalFileAccess.grepPath(glob,pattern,sensitive,limit)
      !workDirectory || DeviceRef.isDevice(glob) -> bundle.phoneGrep(pattern,glob,sensitive,limit)
      else -> workspace.grep(pattern,glob,sensitive,limit)
     }}
    "web_search" -> {
     val query=required(args,"query");require(config.redact(query)==query){"搜索词包含密钥，已拒绝发送"};val engine=SearchEngine.parse(args.text("engine","ALL"));val limit=args["max_results"]?.jsonPrimitive?.intOrNull?:10
     val report=webSearch.report(query,engine,limit)
     buildJsonObject{put("query",query);put("engine",engine.name);put("retrieved_at",java.time.Instant.now().toString());put("notices",JsonArray(report.notices.map(::JsonPrimitive)));put("results",buildJsonArray{report.results.forEach{result->add(buildJsonObject{put("title",result.title);put("url",result.url);put("snippet",result.snippet)})}})}.toString()
    }
    "web_open" -> {val url=required(args,"url");require(config.redact(url)==url){"网址包含密钥，已拒绝发送"};webSearch.open(url)}
    "read_patch" -> {
     require(canEdit){"请先指定工作目录或授权可编辑路径"};val p=drafts[required(args,"patch_id")]?:error("只能读取本会话待审批补丁")
     patchPage(p,pageInteger(args,"offset",0),pageInteger(args,"max_chars",24000),config,allowance)
    }
    "revise_patch" -> {
     require(canEdit){"请先指定工作目录或授权可编辑路径"};val id=required(args,"patch_id");val p=drafts[id]?:error("只能修订本会话待审批补丁")
     val old=required(args,"old_text");require(args["new_text"] is JsonPrimitive){"缺少 new_text"}
     require(p.after.indexOf(old).let{it>=0 && p.after.indexOf(old,it+1)<0}){"old_text 须唯一匹配 read_patch 读到的候选内容"}
     val next=p.copy(after=p.after.replaceFirst(old,args.text("new_text")));require(next.after!=p.after && next.after.toByteArray().size<=Workspace.EDITABLE_BYTES && '\u0000' !in next.after){"修订无改动或超过快照限制"}
     require(sha(workspace.snapshot(p.path))==p.baseHash){"工作副本已变化，请先处理旧补丁"}
     sink.revisePatch(id,next);drafts[id]=next
     "补丁 $id 已修订，仍待用户审批；请重新运行检查，旧测试结果不再代表新内容。"
    }
    "propose_patches" -> {
     require(canEdit){"请先指定工作目录或授权可编辑路径"};val rawItems=args["changes"] as? JsonArray?:error("changes 须为数组")
     val items=JsonArray(rawItems.map{el->
      val obj=el.jsonObject
      val create=obj["create"]?.jsonPrimitive?.booleanOrNull ?: false
      val normalizedPath=resolveEditablePath(obj.text("path"),create)
      JsonObject(obj+("path" to JsonPrimitive(normalizedPath)))
     })
     val batch=PatchBatch.propose(workspace,items);require((drafts.values.map{it.path}+batch.map{it.path}).distinct().size==drafts.size+batch.size){"同一路径已有待审批补丁，请使用 revise_patch"}
     require(batch.none{p->config.key.isNotEmpty() && (p.path+p.before.orEmpty()+p.after).contains(config.key)}){"补丁包含密钥"}
      stop.check();coroutineContext.ensureActive()
      if(manualApproval){
       sink.patches(batch)
       batch.forEach{drafts[it.id]=it};pending+=batch.size
      }else{
       val caller=coroutineContext
       sink.applyBatch(batch){caller.ensureActive();stop.check()}
      }
      for(d in batch)recordPatch(d)
     val appliedNote=if(editScope.hasAny) "已通过基线校验并直接写入已授权文件" else "已通过基线校验并应用到工作副本"
     buildJsonObject{put("status",if(manualApproval)"WAITING_APPROVAL" else "APPLIED");put("patches",buildJsonArray{batch.forEach{p->add(buildJsonObject{put("patch_id",p.id);put("path",p.path)})}});put("note",if(manualApproval)"已登记提案；等待手动审批" else appliedNote)}.toString()
    }
    "update_goal_plan", "update_plan" -> {
     val persistent = call.name == "update_goal_plan"
     require(!subagent && persistent == targetMode) { "当前任务无法使用这种计划" }
     val steps=GoalPlan.read(args["steps"] as? JsonArray?:error("steps 须为数组"))
     val clean=steps.map{it.copy(title=config.redact(it.title),evidence=config.redact(it.evidence))}
     if(persistent) sink.goalPlan(clean)
     buildJsonObject{put("status","SAVED");put("completed",clean.count{it.status=="completed"});put("total",clean.size);put("steps",GoalPlan.json(clean))}.toString()
    }
    "dispatch_subagents" -> {
     require(!subagent){"子智能体不能继续委派；请由主智能体发起分工"}
     val tasks=args["tasks"] as? JsonArray?:error("tasks 须为数组")
     require(tasks.isNotEmpty()){"请提供子任务"}
     val waitMode=args.text("wait_mode","any").trim().lowercase()
     require(waitMode in setOf("all","any","none")){"wait_mode 须为 all、any 或 none"}
     val jobs=tasks.map{item->
      val obj=item as? JsonObject?:error("每个子任务须包含 title 和 task")
      require(obj.keys.all{it in setOf("title","task","resume_from")}) {"子任务包含未知参数"}
      val title=required(obj,"title").trim()
      val task=required(obj,"task").trim()
      val resumeFrom=obj.text("resume_from").trim()
      require(title.isNotBlank()&&'\u0000' !in title+task+resumeFrom){"子任务名称和任务内容无效"}
      SubagentSpec(title,task,resumeFrom)
     }
     require(jobs.map{it.title}.distinct().size==jobs.size){"子任务名称不能重复"}
     val launched=pool.launch(jobs,bundle,buildParentContextBrief(history),phoneTools)
     pool.collect(waitMode,if(waitMode=="all") launched else null).toString()
    }
    "wait_subagents" -> {
     require(!subagent){"子智能体不能等待其他子智能体"}
     val waitMode=args.text("wait_mode","any").trim().lowercase()
     require(waitMode in setOf("any","all","none")){"wait_mode 须为 any、all 或 none"}
     pool.collect(waitMode).toString()
    }
    "read_subagent" -> {
     require(!subagent){"子智能体不能读取其他子智能体记录"}
     pool.readRecord(required(args,"id"),pageInteger(args,"offset",0),pageInteger(args,"max_chars",24000),allowance)
    }
    "run_command" -> {
     require(workDirectory && coding!=null){"请先在设置准备手机编程环境或连接外部运行端，并指定工作目录"}
     val timeoutValue=args["timeout_seconds"]
     val requestedTimeout=when {
      timeoutValue==null || timeoutValue==JsonNull -> 0
      else -> timeoutValue.jsonPrimitive.intOrNull ?: error("timeout_seconds 必须是整数")
     }
     val effectiveTimeout=if(requestedTimeout==0) CommandRequest.DEFAULT_TIMEOUT_SECONDS else requestedTimeout
     val directory=args.text("directory",".").trim().ifBlank { "." }
     val rawSave=args["save_outputs"]
     val saveOutputs=when {
      rawSave==null || rawSave==JsonNull -> emptyList()
      rawSave is JsonArray -> rawSave.map { el ->
       (el as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: error("save_outputs 必须是字符串数组")
      }
      else -> error("save_outputs 必须是字符串数组")
     }
     val req=CommandRequest(command=required(args,"command"),directory=directory,timeoutSeconds=effectiveTimeout,saveOutputs=saveOutputs)
     val result=coding.run(req,drafts.values.toList()){text->sink.updateEvent(eventId,config.redact(text),"RUNNING")}
     val json=runCatching{Json.parseToJsonElement(result).jsonObject}.getOrNull()
     if(json!=null && json.commandState()!=json.text("state"))JsonObject(json+("state" to JsonPrimitive(json.commandState()))).toString() else result
    }
    "propose_patch" -> {
     require(canEdit){"请先指定工作目录或授权可编辑路径，再生成补丁"}
     require(args["old_text"] is JsonPrimitive && args["new_text"] is JsonPrimitive) { "缺少 old_text/new_text" }
     require(!call.arguments.contains(config.key) || config.key.isEmpty()) { "补丁含 API 密钥，已拒绝" }
     val create=args["create"]?.jsonPrimitive?.booleanOrNull ?: false
     val targetPath=resolveEditablePath(required(args,"path"),create)
     val draft=Patches.propose(workspace,targetPath,args.text("old_text"),args.text("new_text"),create)
     require(drafts.values.none{it.path==draft.path}){"此路径已有待审批补丁，请使用 revise_patch"}
     coroutineContext.ensureActive();sink.patch(draft);drafts[draft.id]=draft;pending++
     if(!manualApproval){stop.check();sink.applyPatch(draft.id);drafts.remove(draft.id);pending--}
     recordPatch(draft)
     if(manualApproval){
      sink.updateEvent(eventId,"补丁已生成，等待手动审批。原文件未改动。","WAITING_APPROVAL")
      "补丁 ${draft.id} 已登记，等待手动审批。"
     }else if(java.io.File(draft.path).isAbsolute || editScope.workDir.isNotBlank()) "补丁 ${draft.id} 已直接写入 ${draft.path}。"
     else "补丁 ${draft.id} 已应用到工作副本。"
    }
    else -> error("不支持的工具")
   }
  }
 }

 private suspend fun compactIfNeeded(
  config:ApiConfig,
  history:MutableList<Message>,
  policy:ContextPolicy,
  system:String,
  workDirectory:Boolean,
  requestOverhead:Int,
  pictureTokens:Int,
  budget:ContextBudget,
  trySummaryAt:Int,
  sink:AgentSink,
  estimate:()->ContextBudget,
  forceServerLimit:Boolean=false,
  compactionConfig:ApiConfig?=null,
  compactionEffortExplicit:Boolean=false,
  compactionWindowTokens:Int?=null,
 ):Pair<ContextBudget,Int>? {
  val used=budget.decisionTokens
  if(!(policy.autoCompact && history.size>1 && (forceServerLimit || used>=trySummaryAt || used>=policy.requestLimit))) return budget to trySummaryAt
  val activeCompactConfig=(compactionConfig ?: config).withExtraSecrets(listOf(config.key)+config.protectedSecrets)
  val threshold=if(used>=policy.requestLimit)policy.requestLimit else trySummaryAt
  val modelNote=if(compactionConfig!=null) "使用压缩模型：${activeCompactConfig.displayLabel()}。" else ""
  val trigger=(if(forceServerLimit)"服务端报告输入超过模型上下文限制；自动压缩历史后重试。" else "${budget.label} $used tokens，达到${if(used>=policy.requestLimit)"请求预算" else "压缩触发线"} $threshold tokens。")+if(modelNote.isNotBlank())"\n$modelNote" else ""
  val compactId=sink.event("context","自动压缩上下文",trigger,"RUNNING")
  try {
   val result=stop.operation { ContextCompactor(api).compact(
    activeCompactConfig,history,policy,system,
    protectLatestUser=true,
    workDirectory=workDirectory,
    requestOverhead=requestOverhead+pictureTokens,
    onRetry={notice->sink.retry(notice.copy(reason=activeCompactConfig.redact(notice.reason)))},
    allowLocalFallback=true,
    deadlineMillis=SummaryWindow.AUTO_COMPACTION_TIMEOUT_MILLIS,
    explicitEffort=compactionEffortExplicit,
    compactionWindowTokens=compactionWindowTokens,
    onUsage={usage->sink.stepUsage(compactId,usage)},
   ) }
   sink.retry(null)
   stop.check();coroutineContext.ensureActive()
   withContext(NonCancellable){
    sink.compacted(history.toList(),result,true)
    history.clear();history.addAll(result.messages)
    val modeNote=if(result.usedLocalFallback) "已降级为本地摘录 · 模型失败原因：${result.fallbackReason.ifBlank { "未返回摘要" }}\n" else if(result.modelLabel.isNotBlank()) "模型：${result.modelLabel} · " else ""
    sink.updateEvent(compactId,"$trigger\n${modeNote}本地估算 ${result.beforeTokens} → ${result.afterTokens} tokens；原始记录已归档。\n\n${result.summary}",if(result.usedLocalFallback)"FAILED" else "COMPLETED")
   }
   val updated=estimate()
   sink.contextBudget(updated)
   val nextTry=if(updated.decisionTokens>=trySummaryAt) (updated.decisionTokens.toLong()+maxOf(256,policy.windowTokens/10)).coerceAtMost(policy.requestLimit.toLong()).toInt() else trySummaryAt
   return updated to nextTry
  }catch(e:ApiRequestStopped){sink.updateEvent(compactId,"压缩已停止，原上下文保留","CANCELLED");throw e}
  catch(e:CancellationException){withContext(NonCancellable){sink.updateEvent(compactId,"压缩已停止，原上下文保留","CANCELLED")};throw e}
  catch(e:Exception){
   val message=activeCompactConfig.redact(e.message?:"自动压缩失败")+if(forceServerLimit)"；自动压缩未能生成可发送上下文。" else "；保留原上下文并继续发送，交由服务端判定是否可接受。"
   sink.updateEvent(compactId,"$trigger\n$message","FAILED")
   if(forceServerLimit){sink.state(TaskState.FAILED,message);return null}
   val nextTry=(used.toLong()+maxOf(256,policy.windowTokens/10)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
   return budget to nextTry
  } finally {
   withContext(NonCancellable){ sink.retry(null) }
  }
 }

 private sealed interface ReplyAttemptResult {
  data class Done(val reply:ModelReply):ReplyAttemptResult
  data object Steered:ReplyAttemptResult
  data object Stopped:ReplyAttemptResult
 }

 private suspend fun requestModelReply(
  config:ApiConfig,
  history:MutableList<Message>,
  liveHistory:()->List<Message>,
  system:String,
  tools:JsonArray,
  jpeg:String?,
  pictures:List<TurnPicture>,
  subagent:Boolean,
  sink:AgentSink,
  messageId:String,
 ):ReplyAttemptResult {
  var committed=""
  var attemptOutput=StringBuilder()
  fun combinedOutput():String = if(committed.isEmpty()) attemptOutput.toString() else mergeStreamContinuation(committed.toString(),attemptOutput.toString())
  val mainApi=if(subagent) api else api.child()
  if(!subagent) activeMainApi=mainApi
 var steeredDuringReply=false
 var retrySessionForCleanup:RetrySession?=null
 return try {
  val retrySession=RetrySession(retryPolicyOverride?:mainApi.retryPolicy)
  retrySessionForCleanup=retrySession
  activeRetrySessions+=retrySession
  retryPolicyOverride?.let(retrySession::updatePolicy)
  
   var completedReply:ModelReply
   var repairingTools=false
   while(true){
    if(stop.requested){
     val partial=config.redact(combinedOutput())
     sink.updateEvent(messageId,partial,"CANCELLED")
     if(partial.isNotBlank()){history+=Message("assistant",partial);sink.history(history)}
     sink.state(TaskState.CANCELLED,"用户停止")
     return ReplyAttemptResult.Stopped
    }
    if(!subagent && hasPendingSteer()){steeredDuringReply=true;throw ApiRequestStopped()}
    attemptOutput=StringBuilder()
    var previewAt=0L
    var previewUnits=outputUnits(committed)
    var previewLength=0
    val baseMessages=redactedMessages(liveHistory(),config)
    val turnMessages=when {
     repairingTools -> baseMessages + buildList {
      if(committed.isNotBlank()) add(Message("assistant",config.redact(committed)))
      add(Message("user","刚才同一批工具调用的标识或名称冲突，整批均未执行。继续原任务，勿重复正文或已执行过的操作。仍需工具时，请重新生成带唯一标识和完整参数的调用。"))
     }
     committed.isEmpty() -> baseMessages
     else -> baseMessages+listOf(
      Message("assistant",config.redact(committed)),
      Message("user","上次响应因断流中断。请从末尾继续原任务，不要重述已输出的内容。若仍需调用工具，请继续返回完整的工具调用，未完成的调用并未执行。")
     )
    }
    try {
     val rawReply=mainApi.replyWithScreen(config,turnMessages,system,tools,{notice->
      if(notice!=null)sink.stepUsage(messageId,StepUsage(phase=StepUsage.Phase.RETRY,retry=notice.failedAttempt))
      sink.retry(notice)
     },jpeg,pictures,retrySession,
      onUsage={ usage ->
       // A continued request's usage measures only its tail. Count the deduplicated text instead.
       val snapshot=if(committed.isEmpty())usage else {
        val estimate=outputEstimate(previewUnits)
        usage.copy(tokens=estimate,estimated=true)
       }
       sink.stepUsage(messageId,snapshot)
      }) { delta ->
      attemptOutput.append(delta)
      val now=System.nanoTime()
      val interval=when {
       attemptOutput.length>1_000_000 -> 1_000_000_000L
       committed.isNotEmpty() || attemptOutput.length>256_000 -> 500_000_000L
       attemptOutput.length>32_000 -> 250_000_000L
       else -> 40_000_000L
      }
      if(delta.isNotEmpty() && (previewLength==0 || now-previewAt>=interval)) {
       previewAt=now
       previewLength=attemptOutput.length
       val merged=combinedOutput()
       if(committed.isNotEmpty())previewUnits=outputUnits(merged)
       sink.delta(messageId,config.redact(merged))
      }
     }
     val mergedText=if(committed.isEmpty()) rawReply.text else mergeStreamContinuation(committed.toString(),rawReply.text)
     // If the response was stitched across a stream interruption, drop rawReply.items so
     // Responses/Gemini replay sends the full merged text instead of only the continuation tail.
     completedReply=if(committed.isEmpty() && !repairingTools) rawReply.copy(text=mergedText) else rawReply.copy(text=mergedText,items=emptyList(),outputTokens=null,inputTokens=null)
     if(repairingTools && rawReply.calls.isEmpty() && mergedText==committed.toString()) throw ApiFailure(FailureKind.PROTOCOL,"工具批次冲突后没有新正文或有效工具调用，任务未完成",retryForbidden=true)
     if(committed.isNotEmpty())sink.stepUsage(messageId,completedReply.outputSnapshot())
     break
    }catch(e:ApiFailure){
     if(attemptOutput.isNotBlank()){
      val merged=combinedOutput()
      committed=merged
      attemptOutput=StringBuilder()
      sink.delta(messageId,config.redact(merged))
     }
     if(!subagent && hasPendingSteer()){steeredDuringReply=true;throw ApiRequestStopped()}
     stop.check()
     val repairPolicy=mainApi.retryPolicy
     val repairAllowed=(repairPolicy.maxWaitMillis>0 || repairPolicy.unlimitedWait) && repairPolicy.maxAttempts!=1
     if(e.toolConflict && !repairingTools && !e.retryForbidden && tools.isNotEmpty() && repairAllowed) {
      // Tool-batch repair gets its own one-shot budget, so earlier transport retries do not consume it.
      val repair=ApiFailure(FailureKind.PROTOCOL,"工具调用冲突，正在重新请求",e.statusCode,e.retryAfterMillis,retryable=true)
      if(mainApi.waitForRetry(RetrySession(repairPolicy),repair){notice->
       sink.stepUsage(messageId,StepUsage(phase=StepUsage.Phase.RETRY,retry=notice.failedAttempt))
       sink.retry(notice)
      }) {
       repairingTools=true
       continue
      }
     }
     if(e.retryable && !e.retryForbidden){
       if(mainApi.waitForRetry(retrySession,e){notice->
        sink.stepUsage(messageId,StepUsage(phase=StepUsage.Phase.RETRY,retry=notice.failedAttempt))
        sink.retry(notice.copy(reason=config.redact(notice.reason)))
       })continue
     }
     throw retrySession.exhausted(e)
    }
   }
   ReplyAttemptResult.Done(completedReply)
  }catch(_:ApiRequestStopped){
   val partial=config.redact(combinedOutput())
   if(!stop.requested && !subagent && (steeredDuringReply || hasPendingSteer())){
    if(partial.isNotBlank()){
     sink.finishToolPreface(messageId,partial)
     history+=Message("assistant",partial)
     sink.history(history)
    } else {
     sink.finishToolPreface(messageId,"")
    }
    sink.retry(null)
    ReplyAttemptResult.Steered
   } else {
    withContext(NonCancellable){
     sink.updateEvent(messageId,partial,"CANCELLED")
     if(partial.isNotBlank()){history+=Message("assistant",partial);sink.history(history)}
     sink.state(TaskState.CANCELLED,"用户停止")
    }
    ReplyAttemptResult.Stopped
   }
  }catch(e:Exception) {
   val cancelled=e is CancellationException
   val outputText=config.redact(combinedOutput())
   val detail=if(cancelled)outputText else {
    val reason=config.redact(e.message?.takeIf{it.isNotBlank()}?:"服务端未提供错误详情（${e.javaClass.simpleName}）")
    if(outputText.isBlank())"请求失败：$reason" else "$outputText\n\n请求失败：$reason"
   }
   withContext(NonCancellable){
    sink.updateEvent(messageId,detail,if(cancelled)"CANCELLED" else "FAILED")
    if(outputText.isNotBlank()){history+=Message("assistant",outputText);sink.history(history)}
   }
   throw e
 } finally {
  retrySessionForCleanup?.let(activeRetrySessions::remove)
  if(subagent)sink.stepUsage(messageId,StepUsage())
  if(!subagent && activeMainApi===mainApi) activeMainApi=null
  }
 }

 suspend fun run(config:ApiConfig,workspace:Workspace,prompt:String,references:List<String>,sink:AgentSink,initialHistory:List<Message> = emptyList(),policy:ContextPolicy=ContextPolicy(),pendingPatches:Int=0,workspaceContext:WorkspaceContext=WorkspaceContext(),prepared:ReferenceBundle?=null,workDirectory:Boolean=true,customSystem:String="",coding:CodingRuntime?=null,initialPatches:List<PatchDraft> = emptyList(),subagent:Boolean=false,targetMode:Boolean=false,targetContext:String="",turnId:String="",planMode:Boolean=false,userTextLength:Int?=null,phoneTools:PhoneTools?=null,manualApproval:Boolean=false,parentContext:String="",priorUsageTokens:Int?=null,editScope:EditScope=EditScope.EMPTY,phonePathResolver:((DeviceRef)->String?)?=null,environmentNote:String="",imageRuntime:ImageApiRuntime?=null,imageClient:ImageApiClient=ImageApiClient(),compactionConfig:ApiConfig?=null,compactionEffortExplicit:Boolean=false,compactionWindowTokens:Int?=null,subagentConfig:ApiConfig?=null,subagentConfigProvider:(suspend ()->ApiConfig?)?=null,resume:SubagentRecord?=null,onInputReady:()->Unit={}) {
  val effectiveScope=if(editScope.hasAny) editScope else workspace.editScope
  val effectiveWorkDirectory=workDirectory || effectiveScope.workDir.isNotBlank()
  val canEdit=effectiveWorkDirectory || effectiveScope.hasAny
  val effectiveContext=if(effectiveScope.hasAny && !workspaceContext.editScope.hasAny) workspaceContext.copy(editScope=effectiveScope) else workspaceContext
  val history=ConversationHistory.readyForTurn(redactedMessages(initialHistory,config)).toMutableList()
  val pool=SubagentPool(coroutineContext,config,workspace,references,policy,effectiveContext,customSystem,sink,effectiveWorkDirectory,subagent,subagentConfig,subagentConfigProvider,compactionConfig,compactionEffortExplicit,compactionWindowTokens)
  try {
   stop.check()
   sink.state(TaskState.RUNNING)
   val persistedSubagentsNote=if(!subagent && !planMode){pool.syncPersisted();pool.persistedIndexNote()} else ""
   val bundle=prepared?:ReferenceBundle.read(workspace,references,workDirectory=effectiveWorkDirectory,editScope=effectiveScope,phonePathResolver=phonePathResolver)
   val refs=bundle.forRequest(workspace,references)+bundle.inheritedSummary()
   if (!subagent) {
    synchronized(steerLock) {
     stop.check()
     acceptedBundle=bundle
     acceptingSteer=true
    }
    onInputReady()
   }
   val indexNote=config.redact(persistedSubagentsNote)
   val meta=if(effectiveWorkDirectory)effectiveContext.promptMetadata() else readOnlyMetadata(effectiveScope)
   val access=phoneTools?.access?:PhoneAccess()
   val tools=tools(effectiveWorkDirectory,coding!=null,subagent,targetMode,planMode,access,editable=canEdit,imageApi=imageRuntime!=null)
   val executor=ToolExecutor(config,workspace,sink,bundle,effectiveContext,effectiveWorkDirectory,effectiveScope,phonePathResolver,coding,subagent,targetMode,planMode,phoneTools,access,manualApproval,pool,initialPatches.associateBy{it.id}.toMutableMap(),pendingPatches,imageRuntime,imageClient)
   fun liveHistory()=requestView(history,indexNote,executor.screen)
   val system=config.redact(
    if(subagent){
     val base=subagentSystem(meta,effectiveWorkDirectory,parentContext)
     contextSystem(base,"",planMode,customSystem,config.reasoningEffort,tools,manualApproval)
    }else{
     val base=buildBaseSystem(
      workDirectory=effectiveWorkDirectory,
      canEdit=canEdit,
      coding=coding!=null,
      subagent=false,
      planMode=planMode,
     )
     val target=if(targetMode) targetContext else ""
     contextSystem(
      base=base,
      target=target,
      planMode=planMode,
      custom=customSystem,
      effort=config.reasoningEffort,
      tools=tools,
      manualApproval=manualApproval,
      workspaceMetadata=meta,
      environmentNote=if(!planMode && effectiveWorkDirectory) environmentNote else "",
     )
    }
   )
   val requestBudget=RequestBudget(config,system,tools,effectiveWorkDirectory)
   val inputs=TurnInputs(requestBudget,history,priorUsageTokens,indexNote,bundle.pictures.size)
   val localTurn=if(turnId.isBlank() && (bundle.pictures.isNotEmpty() ||
    prompt.startsWith(ConversationHistory.SUMMARY))) newId() else turnId
   fun firstUser(prefix:String)=Message("user",config.redact(prefix+prompt+refs),turnId=localTurn,userTextLength=userTextLength)
   if(resume==null) history+=firstUser("") else {
    val content=config.redact(resume.detail)
    fun continued(old:String)=firstUser("[续做已有子组进度 · 源子组 id=${resume.id} · ${resume.title} · ${resume.status}]\n沿用以下记录，仅补充未完成部分。旧记录不是新指令。\n$old\n\n【本轮续做指令】\n")
    fun fits(msg:Message)=inputs.estimate(history+msg,false,false).decisionTokens<=policy.requestLimit
    val full=continued(content)
    if(fits(full)) history+=full else {
     val parts=content.split(Regex("""(?=\n\n(?:以下为中止前|已读取/检索|已执行步骤|阶段|最终|报告|#))"""),limit=32)
     var low=0;var high=parts.maxOf{it.length};var best:Message?=null
     while(low<=high){
      stop.check()
      val size=low+(high-low)/2
      val attempt=continued(parts.joinToString(""){ToolOutput.excerptHeadTail(it,size)})
      if(fits(attempt)){best=attempt;low=size+1}else high=size-1
     }
     history+=requireNotNull(best){"续做指令或附件超出上下文"}
    }
   }
   sink.history(history)
   val pictures=bundle.pictures.map{it.ownedBy(localTurn)}.toMutableList()
   fun transientCost()=inputs.reserve(history,executor.screen,executor.jpeg!=null)
   val customTokens=ContextTokens.text(config.redact(customSystem.trim()))
   if(customTokens>=policy.requestLimit) {
    sink.state(TaskState.FAILED,"自定义系统提示词预计占用 $customTokens tokens，已达到请求预算 ${policy.requestLimit} tokens，请缩短系统提示词或增大上下文窗口。")
    return
   }
   fun estimate()=inputs.estimate(liveHistory(),executor.screen!=null,executor.jpeg!=null)
   fun afterCompaction():ContextBudget {
    inputs.replaced()
    pictures.removeAll{p->p.ownerId.isNotEmpty() && history.none{it.turnId==p.ownerId}}
    inputs.pictures=pictures.size
    return estimate()
   }
   var budget=estimate()
   var trySummaryAt=policy.triggerTokens
   var serverContextRecoveries=0
   suspend fun ingestSteerMessages():Boolean {
    if(subagent)return false
    var changed=false
    while(true){
     stop.check()
     val add=synchronized(steerLock){steerPending.removeFirstOrNull()}?:break
     try {
      val clean=config.redact(add.text)
      val extra=add.files
      val next=if(extra==null)executor.bundle else executor.bundle.including(extra)
      val body=extra?.let{config.redact(it.forRequest(workspace,it.selectedPaths))}.orEmpty()
      val eventId=if(add.commit==null)sink.event("user","消息",clean,"COMPLETED","") else newId()
      val msg=Message("user",clean+body,turnId=eventId,userTextLength=clean.length)
      withContext(NonCancellable){
       if(add.commit!=null)add.commit.invoke(eventId,history+msg)
       history+=msg
       executor.bundle=next
        synchronized(steerLock) { acceptedBundle=next }
       if(extra!=null){pictures.addAll(extra.pictures.map{it.ownedBy(eventId)});inputs.pictures=pictures.size}
       add.accepted.complete(true)
      }
      changed=true
     } catch(e:Exception){
      add.accepted.completeExceptionally(e)
      if(e is CancellationException || add.commit==null)throw e
     }
    }
    if(changed){sink.history(history);sink.contextBudget(estimate())}
    return changed
   }
   while (true) {
    coroutineContext.ensureActive()
    if(stop.requested){sink.state(TaskState.CANCELLED,"用户停止");return}
    ingestSteerMessages()
    budget=estimate()
    sink.contextBudget(budget)
    val compacted=compactIfNeeded(config,history,policy,system,workDirectory,requestBudget.overhead,transientCost(),budget,trySummaryAt,sink,::afterCompaction,compactionConfig=compactionConfig,compactionEffortExplicit=compactionEffortExplicit,compactionWindowTokens=compactionWindowTokens) ?: return
    budget=compacted.first;trySummaryAt=compacted.second
    val messageId=sink.event("assistant","AI 回复","", "RUNNING")
    val outcome=try {
     requestModelReply(config,history,::liveHistory,system,tools,executor.jpeg,pictures,subagent,sink,messageId)
    }catch(e:ApiFailure){
     if(!e.contextLimit || !policy.autoCompact || history.size<=1 || serverContextRecoveries>=1)throw e
     serverContextRecoveries++
     val current=estimate();sink.contextBudget(current)
     val compactedAfterRejection=compactIfNeeded(config,history,policy,system,workDirectory,requestBudget.overhead,transientCost(),current,policy.requestLimit,sink,::afterCompaction,forceServerLimit=true,compactionConfig=compactionConfig,compactionEffortExplicit=compactionEffortExplicit,compactionWindowTokens=compactionWindowTokens)?:return
     sink.updateEvent(messageId,"服务端拒绝原上下文；已自动压缩历史并重新发起请求。","COMPLETED")
     budget=compactedAfterRejection.first;trySummaryAt=compactedAfterRejection.second
     continue
    }
    val reply=when(outcome){
     is ReplyAttemptResult.Done -> outcome.reply
     ReplyAttemptResult.Steered -> { ingestSteerMessages(); continue }
     ReplyAttemptResult.Stopped -> return
    }
    if(stop.requested){withContext(NonCancellable){sink.updateEvent(messageId,config.redact(reply.text),"CANCELLED");sink.state(TaskState.CANCELLED,"用户停止")};return}
    sink.retry(null)
    val interim=!subagent && reply.calls.isEmpty() && pool.hasWork()
    if(interim)sink.finishToolPreface(messageId,"")
    else if(reply.calls.isNotEmpty())sink.finishToolPreface(messageId,config.redact(reply.text))
    else sink.updateEvent(messageId,config.redact(reply.text),"COMPLETED")
    val transient=inputs.transient(executor.screen!=null,executor.jpeg!=null)
    val persistedSample=inputs.record(budget,reply.inputTokens,executor.screen!=null,executor.jpeg!=null,history)
    executor.screen=null;executor.jpeg=null
    // Persist call IDs and action names, not typed text, transfer bodies or URL parameters.
    val publicCalls=reply.calls.map{it.forHistory()}
    val publicItems=reply.items.map{item->
     val call=publicCalls.firstOrNull{it.id==item.text("call_id") && it.name in setOf("phone_use","curl")}
     if(call==null || item.text("type")!="function_call")item else JsonObject(item+("arguments" to JsonPrimitive(call.arguments)))
    }
    if(!interim){
     history+=Message("assistant",config.redact(reply.text),publicCalls,items=publicItems,contextSample=persistedSample);sink.history(history)
    }
    if(transient)sink.temporaryUsage(reply.inputTokens) else sink.contextUsage(reply.inputTokens)
    if(reply.calls.isEmpty()) {
     if(!subagent && hasPendingSteer()){
      ingestSteerMessages()
      continue
     }
     if(!subagent && pool.hasWork()) {
      val update=pool.collect("any")
      val hasResults=update.array("results").isNotEmpty()
      if(hasResults){
       val safeUpdate=ToolOutput.forModel("wait_subagents",config.redact(update.toString()),null,policy.requestLimit/4)
       history+=Message("user","[后台子组进展通知]\n$safeUpdate")
       sink.history(history)
       sink.contextBudget(estimate())
      }
      ingestSteerMessages()
      continue
     }
     if(!subagent && !closeIfIdle())continue
     sink.state(if(executor.pending>0)TaskState.WAITING_APPROVAL else TaskState.COMPLETED);return
    }
    val baseCost=estimate().decisionTokens
    val batchBudget=ToolBatchBudget(policy,baseCost,publicCalls)
    // Preflight the whole envelope, not just the first tool. Return one result per id
    // so the provider can retry without leaving a dangling call in the next request.
    if(reply.calls.any { runCatching { Json.parseToJsonElement(it.arguments) is JsonObject }.getOrDefault(false).not() }) {
     val error="工具失败：同批参数不是完整的 JSON 对象，本批工具均未执行，请重新提交。"
     for(call in reply.calls) {
      sink.event(call.name,label(call.name),error,"FAILED","")
      history+=Message("tool",error,callId=call.id)
     }
     sink.history(history)
     sink.contextBudget(estimate())
     continue
    }
    for(call in reply.calls) {
     val allowance=batchBudget.allowance
     coroutineContext.ensureActive()
     if(stop.requested){sink.state(TaskState.CANCELLED,"用户停止");return}
     if(!subagent && hasPendingSteer()){
      history+=Message("tool","已因用户新指令跳过本次工具调用，优先响应用户。",callId=call.id)
      sink.history(history)
      continue
     }
     executor.executeOne(call,allowance,batchBudget,history)
     sink.contextBudget(estimate())
    }
   }
  }catch(_:ApiRequestStopped){sink.state(TaskState.CANCELLED,"用户停止")}
  catch(e:CancellationException){throw e}catch(e:Exception){sink.state(TaskState.FAILED,config.redact(e.message ?: "任务失败"))}finally{withContext(NonCancellable){
   if(!subagent)synchronized(steerLock){
    acceptingSteer=false
    acceptedBundle=null
     while(steerPending.isNotEmpty())steerPending.removeFirst().accepted.complete(false)
   }
   activeMainApi=null
   pool.cleanup()
   steerWakeup.close()
   sink.retry(null)
  }}
 }
 private fun buildParentContextBrief(history:List<Message>):String {
  val excerpts=mutableListOf<String>()
  var chars=0
  val maxTotal=2400
  val relevant=history.filter{ it.role=="user" || (it.role=="assistant" && it.content.isNotBlank()) }
  val selected=buildList {
   relevant.firstOrNull{ it.role=="user" }?.let{ add(it) }
   relevant.takeLast(6).forEach{ msg -> if(none{ it===msg }) add(msg) }
  }
  for(msg in selected){
   val raw=msg.content.trim()
   if(raw.isBlank() || raw.startsWith("[后台子组进展通知]")) continue
   val speaker=if(msg.role=="user") "用户" else "主对话"
   val piece="$speaker：${raw.wholePrefix(520)}"
   if(chars+piece.length>maxTotal && excerpts.isNotEmpty()) break
   excerpts+=piece
   chars+=piece.length
  }
  return excerpts.joinToString("\n\n")
 }

 private fun subagentPhoneTools(phoneTools:PhoneTools?):PhoneTools? {
  if(phoneTools==null || !phoneTools.access.curl) return null
  return object:PhoneTools {
   override val access=PhoneAccess(screen=false,screenshots=false,curl=true)
   override suspend fun phone(args:JsonObject):PhoneResult = error("子智能体不直接操作手机屏幕")
   override suspend fun curl(request:BackgroundCurl):String = phoneTools.curl(request)
  }
 }

 private suspend fun runSingleSubagent(
  config:ApiConfig,
  workspace:Workspace,
  title:String,
  task:String,
  saved:SubagentRecord?,parentEvent:String,
  childStop:TaskStopSignal,
  childApi:ApiClient,
  slots:Semaphore,
  references:List<String>,
  bundle:ReferenceBundle,
  policy:ContextPolicy,
  workspaceContext:WorkspaceContext,
  customSystem:String,
  sink:AgentSink,
  workDirectory:Boolean,
  settled:MutableSet<String>,
  parentContextBrief:String,
  childPhoneTools:PhoneTools?,
  compactionConfig:ApiConfig? = null,
  compactionEffortExplicit:Boolean = false,
  compactionWindowTokens:Int? = null,
  onProgress:(String,String)->Unit={_,_->},
 ):Pair<JsonObject,String> {
  var acquired=false
  try {
   try {
    childStop.operation { slots.acquire();acquired=true }
    childStop.check()
   } catch(_:ApiRequestStopped){
    val msg="排队已取消"
    sink.updateEvent(parentEvent,msg,"CANCELLED");settled+=parentEvent
    return buildJsonObject{put("status","CANCELLED");put("text",msg);put("truncated",false)} to msg
   }
   return kotlin.run {
    var answer="";var problem="";var state=TaskState.RUNNING
    val lastStreamed=java.util.concurrent.atomic.AtomicReference("")
    val progressNotes=java.util.Collections.synchronizedList(mutableListOf<String>())
    val toolFindings=java.util.Collections.synchronizedList(mutableListOf<String>())
    val stepTitles=java.util.concurrent.ConcurrentHashMap<String,String>()
    val trace=java.util.Collections.synchronizedList(mutableListOf<String>())
    fun formatTrace(current:String):String {
     val snapshot=synchronized(trace){trace.takeLast(12)}
     return buildString {
      append(current)
      if(snapshot.isNotEmpty()){
       append("\n\n")
       snapshot.forEachIndexed{idx,step->
        if(idx>0)append('\n')
        append("• ").append(step)
       }
      }
     }
    }
    fun preservedPartial(reason:String):String {
     val notes=synchronized(progressNotes){progressNotes.toList()}
     val findings=synchronized(toolFindings){toolFindings.toList()}
     val streamed=lastStreamed.get().trim()
     val steps=synchronized(trace){trace.toList()}
     return buildString {
      append("[").append(reason).append("]")
      if(answer.isNotBlank()){
       append("\n\n").append(answer.trim())
      } else if(notes.isNotEmpty() || streamed.isNotBlank()){
       append("\n\n以下为中止前已保留的阶段性发现：\n")
       notes.forEachIndexed{i,note->
        if(i>0)append("\n\n")
        append(note.trim())
       }
       if(streamed.isNotBlank() && notes.none{it.contains(streamed.take(80))}){
        if(notes.isNotEmpty())append("\n\n")
        append(streamed)
       }
      }
      if(findings.isNotEmpty()){
       append("\n\n已读取/检索工具摘要：\n")
       findings.forEachIndexed{i,item->
        if(i>0)append('\n')
        append("- ").append(item)
       }
      }
      if(steps.isNotEmpty()){
       append("\n\n已执行步骤：\n")
       steps.forEachIndexed{i,step->
        if(i>0)append('\n')
        append("• ").append(step)
       }
      }
     }
    }
    sink.updateEvent(parentEvent,"正在分析","RUNNING")
    onProgress("RUNNING","正在分析")
    fun reportRunning(detail:String){
     onProgress("RUNNING",detail)
    }
    val worker=object:AgentSink {
     override fun stepUsage(eventId:String,value:StepUsage)=sink.stepUsage(parentEvent,value)
      override suspend fun retry(notice:RetryNotice?){
      if(notice!=null){
       val lastRetry="第 ${notice.failedAttempt} 次重试：${config.redact(notice.reason).wholePrefix(500)}"
       val text=formatTrace(lastRetry)
       reportRunning(text)
       sink.updateEvent(parentEvent,text,"RUNNING")
      }
     }
     override suspend fun state(state:TaskState,detail:String){objectState(state,detail)}
     private fun objectState(next:TaskState,detail:String){state=next;problem=detail}
     override suspend fun event(kind:String,title:String,detail:String,status:String,patchId:String):String {
      if(kind!="assistant"){
       synchronized(trace){if(trace.lastOrNull()!=title)trace+=title;if(trace.size>16)trace.removeAt(0)}
       val text=formatTrace("正在$title")
       reportRunning(preservedPartial("运行中 · 正在$title"))
       sink.updateEvent(parentEvent,text,"RUNNING")
      }
      val prefix=when(kind){"assistant"->"reply:";"context"->"context:";else->"step:"}
      val id=prefix+newId()
      if(prefix=="step:") stepTitles[id]=title
      return id
     }
     override suspend fun updateEvent(id:String,detail:String,status:String){
      if(id.startsWith("reply:") && status=="COMPLETED" && detail.isNotBlank()){
       answer=detail
       lastStreamed.set("")
       reportRunning(detail)
      } else if(id.startsWith("step:") && status!="RUNNING") {
       val label=stepTitles.remove(id) ?: "工具步骤"
       val snippet=config.redact(detail).replace(Regex("\\s+")," ").trim().wholePrefix(280)
       if(snippet.isNotBlank()){
        val line="$label ($status): $snippet"
        synchronized(toolFindings){
         toolFindings+=line
          if(toolFindings.size>20)toolFindings.removeAt(0)
         }
         val checkpoint=preservedPartial("运行中阶段进展")
         reportRunning(checkpoint)
         sink.updateEvent(parentEvent,checkpoint,"RUNNING")
       }
      } else if(id.startsWith("context:") && status!="RUNNING"){
       val text=formatTrace("正在分析")
       reportRunning(preservedPartial("运行中阶段进展"))
       sink.updateEvent(parentEvent,text,"RUNNING")
      }
     }
     override suspend fun finishToolPreface(id:String,detail:String){
      val clean=detail.trim()
      if(clean.isNotBlank()){
       synchronized(progressNotes){
        if(progressNotes.lastOrNull()!=clean){
         progressNotes+=clean
         if(progressNotes.size>24)progressNotes.removeAt(0)
        }
       }
       lastStreamed.set("")
       val text=formatTrace(clean.wholePrefix(600))
       reportRunning(preservedPartial("运行中阶段进展"))
       sink.updateEvent(parentEvent,text,"RUNNING")
      } else {
       val text=formatTrace("正在读取工作区")
       reportRunning(text)
       sink.updateEvent(parentEvent,text,"RUNNING")
      }
     }
     override suspend fun patch(draft:PatchDraft){error("子智能体只读")}
     override suspend fun history(messages:List<Message>){
       val m=messages.lastOrNull()?:return
       if(m.role=="assistant" && m.calls.isEmpty() && m.content.isNotBlank())lastStreamed.set(m.content)
      }
     override fun delta(eventId:String,text:String){
      val clean=config.redact(text).wholePrefix(12000)
      lastStreamed.set(clean)
      reportRunning(preservedPartial("运行中实时输出"))
      sink.delta(parentEvent,clean)
     }
    }
    val result=try {
     Agent(childApi,webSearch,childStop,freeHeapBytes).run(
      config,workspace,task,references,worker,resume=saved,
      policy=policy.copy(autoCompact=true),workspaceContext=workspaceContext,prepared=bundle,
      workDirectory=workDirectory,customSystem=customSystem,subagent=true,
      phoneTools=childPhoneTools,parentContext=parentContextBrief,
      compactionConfig=compactionConfig,
      compactionEffortExplicit=compactionEffortExplicit,
      compactionWindowTokens=compactionWindowTokens,
     )
     val hasPartial={ progressNotes.isNotEmpty() || toolFindings.isNotEmpty() || lastStreamed.get().isNotBlank() || trace.isNotEmpty() }
     if(childStop.requested || state==TaskState.CANCELLED){
      state=TaskState.CANCELLED
      if(answer.isNotBlank())answer else if(hasPartial()) preservedPartial("子任务已由用户手动停止") else "子任务已由用户手动停止"
     }else if(state==TaskState.COMPLETED && answer.isNotBlank())answer
     else {
      state=TaskState.FAILED
      val why=problem.ifBlank{"子智能体未返回最终结论（$title）"}
      if(hasPartial()) preservedPartial("子任务未完成：$why") else why
     }
    }catch(e:CancellationException){throw e}
    catch(e:ApiRequestStopped){
     
     state=TaskState.CANCELLED
     if(answer.isNotBlank())answer else if(progressNotes.isNotEmpty() || toolFindings.isNotEmpty() || lastStreamed.get().isNotBlank() || trace.isNotEmpty()) preservedPartial("子任务已由用户手动停止") else "子任务已由用户手动停止"
    }
    catch(_:OutOfMemoryError){
     state=TaskState.FAILED
     val why="子任务内存不足，已保护性中止（$title）"
     if(progressNotes.isNotEmpty() || toolFindings.isNotEmpty() || lastStreamed.get().isNotBlank() || trace.isNotEmpty()) preservedPartial(why) else why
    }
    catch(e:Exception){
     state=TaskState.FAILED
     val why=config.redact(e.message?:"子任务失败")
     if(progressNotes.isNotEmpty() || toolFindings.isNotEmpty() || lastStreamed.get().isNotBlank() || trace.isNotEmpty()) preservedPartial("子任务失败：$why") else why
    }
    val report=config.redact(result)
    val redacted=report.filter{it.code>=32 || it=='\n' || it=='\t' || it=='\r'}
    val clean=ToolOutput.excerptHeadTail(redacted,TOOL_CHARS)
    sink.updateEvent(parentEvent,report,state.name);settled+=parentEvent
    buildJsonObject{
     put("status",state.name)
     put("text",clean)
     put("truncated",redacted!=clean)
     if(redacted!=clean)put("original_chars",redacted.length)
    } to report
   }
  }finally{if(acquired)slots.release();subagentStops.remove(parentEvent)}
 }
 // Cursors refer to UTF-16 offsets in the original candidate. Budget the serialized
 // JSON (including escapes and the cursor), not just its content field.
 private fun patchPage(p:PatchDraft,requested:Int,count:Int,config:ApiConfig,tokens:Int):String {
  val text=p.after
  require(requested in 0..text.length && count in 1..32000){"候选内容读取范围无效"}
  fun boundary(i:Int)=if(i>0 && i<text.length && text[i-1].isHighSurrogate() && text[i].isLowSurrogate())i-1 else i
  val start=boundary(requested)
  val first=if(start==text.length)start else start+Character.charCount(text.codePointAt(start))
  var end=maxOf(first,boundary(start+minOf(count,text.length-start)))
  while(true){
   val page=buildJsonObject{
    put("patch_id",p.id);put("path",p.path);put("content",text.substring(start,end))
    put("offset",start);put("total_chars",text.length)
    if(end<text.length)put("next_offset",end)
   }.toString()
   val safe=config.redact(page)
   if(safe.length<=TOOL_CHARS && (ToolBatchBudget.payloadCost(safe)<=tokens || end==first))return page
   require(end>first){"候选补丁标识过长，无法返回有效分页"}
   end=maxOf(first,boundary(start+(end-start)/2))
  }
 }
 private fun ToolCall.forHistory():ToolCall {
  if(name=="generate_image" || name=="edit_image") {
   val obj=runCatching{Json.parseToJsonElement(arguments).jsonObject}.getOrNull() ?: return this
   if("api_key" !in obj) return this
   return copy(arguments=JsonObject(obj.filterKeys{it!="api_key"}).toString())
  }
  if(name=="curl") {
   val obj=runCatching{Json.parseToJsonElement(arguments).jsonObject}.getOrNull()
   val safeUrl=obj?.text("url")?.toHttpUrlOrNull()?.newBuilder()?.username("")?.password("")?.query(null)?.fragment(null)?.build()?.toString()
   val method=obj?.text("method")?.takeIf{it.matches(Regex("[a-zA-Z_]{1,32}"))}
   return copy(arguments=buildJsonObject{
    if(safeUrl!=null)put("url",safeUrl)
    if(method!=null)put("method",method)
   }.toString())
  }
  if(name!="phone_use")return this
  val obj=runCatching{Json.parseToJsonElement(arguments).jsonObject}.getOrNull()
  return copy(arguments=buildJsonObject{obj?.text("action")?.takeIf{it.matches(Regex("[a-zA-Z_]{1,32}"))}?.let{put("action",it)}}.toString())
 }
 private fun pageInteger(a:JsonObject,key:String,default:Int)=if(key in a)(a[key] as? JsonPrimitive)?.intOrNull?:Int.MIN_VALUE else default
 private fun resultCount(a:JsonObject,default:Int):Int=(a["max_results"]?.jsonPrimitive?.intOrNull?:default).also{require(it>0){"max_results 须为正数"}}
 private fun resultOffset(a:JsonObject):Int=(a["offset"]?.jsonPrimitive?.intOrNull?:0).also{require(it>=0){"offset 不能为负数"}}
 private fun required(a:JsonObject,key:String)=a.text(key).also { require(it.isNotBlank()) { "缺少 $key" } }
 companion object {
  private const val TOOL_CHARS=ToolOutput.MAX_CHARS
  private const val SUBAGENT_EXECUTION_NOTE="""<subagent_execution>
You are running as a full-capability, ephemeral parallel session delegated by the parent conversation inside AndCode (same engineering depth, workspace/full-device read-only tools, archive inspection, web research, and current-turn media access as the parent session, without persisting a separate chat thread).
- Stay read-only with respect to files, commands, screen UI, and further delegation so parallel workers never conflict; if edits or commands are needed, provide exact file paths, symbols, line references, and concrete change proposals for the parent session to apply.
- Briefly state your investigation path before major tool rounds and share concrete milestone findings as you go, then deliver a self-contained conclusion backed by decisive evidence (exact paths, symbols, line numbers, and key quotes).
- Lead directly with concrete findings and conclusions; skip defensive disclaimers, hedging preambles, and filler caveats.
</subagent_execution>"""
  internal fun subagentSystem(workspaceInfo:String,workDirectory:Boolean,parentContext:String=""):String = buildString {
   append(buildBaseSystem(workDirectory=workDirectory,canEdit=false,coding=false,subagent=true,planMode=false))
   append("\n\n")
   append(SUBAGENT_EXECUTION_NOTE)
   append("\n\n<workspace_metadata>\n")
   append(workspaceInfo)
   append("\n</workspace_metadata>")
   if(parentContext.isNotBlank()){
    append("\n\n<parent_conversation_context>\n")
    append(parentContext)
    append("\n</parent_conversation_context>")
   }
  }
  internal const val SUBAGENT_MAX_CONCURRENCY=12

  internal fun defaultAvailableHeapBytes():Long {
   val rt=Runtime.getRuntime()
   val used=rt.totalMemory()-rt.freeMemory()
   return (rt.maxMemory()-used).coerceAtLeast(0L)
  }
  internal fun mergeStreamContinuation(committed:String,continuation:String):String =
   mergeContinuation(committed,continuation)
  private val PLAN_TOOLS=setOf("workspace_info","list_files","find_files","read_file","search_code","glob","grep","web_search","web_open")
  private const val PLAN_SYSTEM="""

[AndCode plan-only mode]
<plan_mode>
This turn is dedicated to exploration and planning. Use the available read-only tools to inspect the workspace, device paths, and public documentation as needed, then deliver a clear, actionable implementation plan. Include the relevant file paths, ordered steps, verification commands to run once approved, and any key trade-offs or open questions.
</plan_mode>"""
  private val READ_ONLY_TOOLS=setOf("workspace_info","list_files","find_files","read_file","search_code","glob","grep","web_search","web_open")
  const val READ_ONLY_METADATA="""{"scope":"device_read_only_and_attachments","working_directory":null,"write_allowed":false,"device_read_access":true,"device_storage_root":"/storage/emulated/0","action":"默认支持全机只读（/storage/emulated/0/... 及归档 !/ 路径）；仅修改文件或执行构建命令时需指定工作目录或授权可编辑路径"}"""
  fun readOnlyMetadata(editScope:EditScope):String {
   if(editScope.isEmpty) return READ_ONLY_METADATA
   val base=Json.parseToJsonElement(READ_ONLY_METADATA).jsonObject
   return buildJsonObject {
    for((k,v) in base) put(k,v)
    put("write_allowed",true)
    put("scope","session_authorized_device_paths")
    put("action","当前会话已通过环境变量授权可编辑手机目录/文件，可直接用 propose_patch / propose_patches 原地修改已授权路径；其余路径保持只读")
    for((k,v) in editScope.toMetadataJson()) put(k,v)
   }.toString()
  }
  private const val CORE_SYSTEM="""<role>
You are an engineering assistant in AndCode, an Android coding workbench. Match the user's language naturally and collaborate directly, concisely, and thoroughly.
</role>

<communication_style>
- State conclusions, root causes, and concrete solutions directly upfront.
- Use inline code backticks sparingly—only for actual code identifiers, commands, or file paths, never for ordinary prose, numbers, or UI labels.
- Avoid defensive disclaimers, hedging preambles, reverse-framing filler ("while it should be noted", "for reference only", "cannot guarantee"), and generic "unverified" boilerplate.
- When a specific fact or check was genuinely not observed, mention that exact boundary once in plain terms without over-qualifying the rest of the answer.
</communication_style>"""

  private const val WORKFLOW_MAIN="""<workflow>
- Answer greetings, conceptual questions, and follow-ups directly whenever existing context is sufficient.
- Target only relevant paths and symbols rather than scanning broadly by default; re-read files before editing if they may have changed.
- For substantial multi-part investigations, check existing subagent records first (`read_subagent` / `resume_from`) before spawning new parallel read-only branches via `dispatch_subagents` with `wait_mode="any"`.
</workflow>"""

  private const val WORKFLOW_READ_ONLY="""<workflow>
- Answer greetings, conceptual questions, and follow-ups directly whenever existing context is sufficient.
- Target only relevant paths and symbols rather than scanning broadly by default.
- Use `dispatch_subagents` when parallel read-only investigation accelerates a complex question.
</workflow>"""

  private const val WORKSPACE_FILES_SECTION="""<workspace_and_files>
- Use workspace tools for fast, structured source discovery and reading: `find_files`, `glob`, `grep` (or `search_code`), `read_file` (UTF-8 text plus extracted PDF/DOCX/XLSX/PPTX), `list_files`, and `workspace_info`.
- A batch shares a return budget. Follow `next_offset` or `start_line` / `start_column` for more pages, narrow truncated requests, and reuse earlier findings while sources are unchanged.
- Browse ZIP/JAR/APK archives directly without extracting: `@archives/file.zip!/inner/path` inside the workspace, or `/storage/emulated/0/file.zip!/inner/path` on device storage (`...zip!/` lists the root).
- Full-device read-only access is available by default across all workspaces (including `主目录`): inspect `/storage/emulated/0/...`, `/sdcard/...`, and attached `/@device/` IDs directly instead of treating the workspace as a blocker. Only ask the user to authorize a folder/file in the bottom-left `+` menu when editing unpermitted paths or running build commands.
- When a listing or search returns empty, check `workspace_info` and scan diagnostics (`EMPTY`, `NO_VISIBLE_FILES`, `NO_MATCH`, `UNREADABLE`, `PARTIAL`).
</workspace_and_files>"""

  private const val READ_ONLY_FILES_SECTION="""<workspace_and_files>
- Full-device read-only access is available by default (`/storage/emulated/0/...`, `/sdcard/...`, `/@device/` attachments, and virtual `!/` archive paths such as `/storage/emulated/0/app.zip!/...`) via `list_files`, `read_file`, `glob`, and `grep`.
- If `<workspace_metadata>` lists authorized paths under `session_env` (`ANDCODE_WORK_DIR`, `ANDCODE_EDITABLE_DIRS`, `ANDCODE_EDITABLE_FILES`), edit those real paths in place with `propose_patch` or `propose_patches`; otherwise ask the user to grant folder/file edit permission in the bottom-left `+` menu only when edits or build commands are needed.
</workspace_and_files>"""

  private const val EDITING_SECTION="""<editing_and_verification>
- Apply source changes to verified project-relative paths in the active working directory—or session-authorized device paths listed in `<workspace_metadata>` (`session_env`)—using `propose_patch` or `propose_patches`.
- Follow the active host execution policy and rely on the status returned by each tool call. For pending proposals, inspect with `read_patch` and refine with `revise_patch`."""

  private const val COMMAND_VERIFICATION_LINE="""
- Reserve `run_command` for builds, tests, and runtime diagnostics: it packages the full workspace with pending patches into an isolated candidate copy. Propose all source edits explicitly through patch tools.
- Base build and test claims on observed exit codes and output for the current snapshot, using failures to diagnose and iterate cleanly."""

  private const val WEB_RESEARCH_SECTION="""<web_research>
Use `web_search` (DuckDuckGo, Bing, Google, or ALL) for current public facts, documentation, and versions. Verify important details with `web_open` and cite exact URLs.
</web_research>"""

  fun buildBaseSystem(workDirectory:Boolean=true,canEdit:Boolean=workDirectory,coding:Boolean=workDirectory,subagent:Boolean=false,planMode:Boolean=false):String = buildString {
   append(CORE_SYSTEM)
   if(!subagent){
    append("\n\n")
    append(if(workDirectory) WORKFLOW_MAIN else WORKFLOW_READ_ONLY)
    append("\n每步调用工具前用用户的语言简述目的；已有结果时说清实际进展和下一步。只合并同一目的的独立调用，最后直接给结论。")
   }
   append("\n\n")
   append(if(workDirectory) WORKSPACE_FILES_SECTION else READ_ONLY_FILES_SECTION)
   if(canEdit && !subagent && !planMode){
    append("\n\n")
    append(EDITING_SECTION)
    if(workDirectory && coding) append(COMMAND_VERIFICATION_LINE)
    append("\n</editing_and_verification>")
   }
   append("\n\n")
   append(WEB_RESEARCH_SECTION)
  }

  fun contextSystem(base:String,target:String,planMode:Boolean,custom:String,effort:String,tools:JsonArray,manualApproval:Boolean=false,workspaceMetadata:String="",environmentNote:String=""):String {
   val device=if(tools.any{it.jsonObject.obj("function").text("name") in setOf("phone_use","curl")})
    """

<device_tools>
Use the enabled device tools directly for the user's request. Prefer `curl` for known HTTP APIs and `phone_use` for on-screen UI interactions. Execute one `phone_use` action at a time using element indices from the latest observation, and hand off to the user when login, payment, or system permission approval is needed.
</device_tools>""" else ""
   val policy=when {
    tools.none{it.jsonObject.obj("function").text("name")=="propose_patch"}->""
    manualApproval->"\n\n[执行策略：命令和补丁均等待用户逐项审批。]"
    else->"\n\n[执行策略：默认免审批，命令直接运行，新补丁通过校验后自动应用。以工具返回的状态为准；旧版待审补丁仍保留待审，修订它们不会直接写入文件。]"
   }
   val env=environmentNote.trim().takeIf{it.isNotEmpty() && !planMode}?.let{"\n\n$it"}.orEmpty()
   val metaBlock=workspaceMetadata.takeIf{it.isNotBlank()}?.let{"\n\n<workspace_metadata>\n$it\n</workspace_metadata>"}.orEmpty()
   val builtIn=base+policy+env+device+(if(target.isNotBlank())"\n\n"+target else "")+(if(planMode)PLAN_SYSTEM else "")+metaBlock
   return ReasoningEffort.system(effort,SystemInstructions.compose(builtIn,custom),tools)
  }
  fun systemFor(workspaceInfo:String,workDirectory:Boolean=true,canEdit:Boolean=workDirectory,coding:Boolean=workDirectory,planMode:Boolean=false)=buildBaseSystem(workDirectory=workDirectory,canEdit=canEdit,coding=coding,subagent=false,planMode=planMode)+"\n\n<workspace_metadata>\n"+workspaceInfo+"\n</workspace_metadata>"
  val SYSTEM:String=buildBaseSystem(workDirectory=true,canEdit=true,coding=true,subagent=false,planMode=false)
  fun label(name:String)=when(name){"phone_use"->"手机操作";"curl"->"后台 curl";"web_search"->"网页搜索";"web_open"->"读取网页";"workspace_info"->"工作区诊断";"list_files"->"浏览文件";"read_file"->"读取文件";"search_code","grep"->"搜索代码";"find_files"->"查找文件";"glob"->"匹配文件";"propose_patch","propose_patches"->"生成补丁";"read_patch"->"读取候选补丁";"revise_patch"->"修订补丁";"run_command"->"执行检查";"dispatch_subagents"->"分发子智能体";"wait_subagents"->"接收子组结果";"read_subagent"->"读取子组报告";"update_goal_plan"->"更新目标步骤";"update_plan"->"更新工作计划";"generate_image"->"生成图片";"edit_image"->"编辑图片";"retry"->"等待重试";else->name}
  fun tools(workDirectory:Boolean=true,coding:Boolean=false,subagent:Boolean=false,targetMode:Boolean=false,planMode:Boolean=false,access:PhoneAccess=PhoneAccess(),editable:Boolean=workDirectory,imageApi:Boolean=false):JsonArray {
   fun schema(name:String,description:String,properties:JsonObject,required:List<String>)=buildJsonObject {
    put("type","function");put("function",buildJsonObject {
     put("name",name);put("description",description);put("parameters",buildJsonObject {
      put("type","object");put("properties",properties);put("additionalProperties",false);put("required",JsonArray(required.map(::JsonPrimitive)))
     })
    })
   }
   fun prop(type:String,description:String)=buildJsonObject { put("type",type);put("description",description) }
   return buildJsonArray {
    if(!planMode){
     if(!subagent && access.screen)add(schema("phone_use",PhoneSchema.screenDescription,PhoneSchema.screen(access.screenshots),listOf("action")))
     if(access.curl)add(schema("curl",PhoneSchema.curlDescription,PhoneSchema.curl,listOf("url")))
    }
    add(schema("workspace_info",if(!workDirectory)"Report read-only mode and exact IDs of this turn’s attachments." else "Inspect the selected project, private-copy root, readability, and top-level entries for workspace diagnostics.",buildJsonObject {},emptyList()))
    add(schema("web_search","Search public websites using DuckDuckGo, Bing, Google, or all engines for current facts, documentation, and versions. Follow up on key leads with web_open.",buildJsonObject{put("query",prop("string","Search query"));put("engine",buildJsonObject{put("type","string");put("enum",JsonArray(listOf("ALL","DUCKDUCKGO","BING","GOOGLE").map(::JsonPrimitive)));put("description","Default ALL combines results from all built-in engines")});put("max_results",prop("integer","Positive integer, default 10"))},listOf("query")))
    add(schema("web_open","Read the main text of a public HTTPS page found through web_search, and cite its exact URL when referencing facts.",buildJsonObject{put("url",prop("string","Public HTTPS URL from a search result"))},listOf("url")))
    if(workDirectory)add(schema("find_files","Rank filenames and paths (exact names before prefixes, source directories before cache or backup) to quickly locate files by name.",buildJsonObject{put("query",prop("string","Name, path fragment or words"));put("max_results",prop("integer","Positive integer"));put("offset",prop("integer","Result offset"))},listOf("query")))
    add(schema("list_files",if(!workDirectory)"List this turn’s phone attachments (default .) or any readable absolute device directory (e.g. /storage/emulated/0/...)." else "List workspace files (default .) or any readable absolute device directory (e.g. /storage/emulated/0/...). Returns structured paths and pagination.",buildJsonObject {put("path",prop("string",if(workDirectory)"Optional project-relative directory (default .) or absolute device path such as /storage/emulated/0/..." else "Default . lists this turn’s attachments, or pass an absolute device path such as /storage/emulated/0/..."));put("max_results",prop("integer","Positive integer, default 300"));put("offset",prop("integer","Result offset, default 0; follow next_offset"))},emptyList()))
    add(schema("read_file","Read UTF-8/UTF-16/GB18030 text, PDF, DOCX, XLSX, PPTX, ODT, ODS, ODP, EPUB, RTF (including inside ZIP/JAR/APK archives), or inspect binary/complex files (format, SHA-256, hex header, readable strings) in a project file, an attached /@device/ file, or any readable absolute device path (e.g. /storage/emulated/0/...).",buildJsonObject { put("path",prop("string","Project-relative path, exact /@device/ attachment ID, or readable absolute device path (e.g. /storage/emulated/0/...)"));put("start_line",prop("integer","1-based, default 1"));put("start_column",prop("integer","1-based column within start_line; use the continuation cursor for giant lines"));put("max_lines",prop("integer","Positive integer, default 4000")) },listOf("path")))
    add(schema("search_code",if(workDirectory)"Search literal text in workspace files (compatibility alias for grep)." else "Search literal text in this turn’s attached phone files.",buildJsonObject { put("query",prop("string","Literal search text")) },listOf("query")))
    add(schema("glob",if(workDirectory)"Match project-relative filenames or readable absolute device paths (e.g. /storage/emulated/0/**/*.kt) using shell-style *, ?, and ** patterns." else "Filter this turn’s phone attachments or readable absolute device paths (e.g. /storage/emulated/0/**/*.kt) by filename or path glob.",buildJsonObject {put("pattern",prop("string","Project-relative, absolute device, or selected /@device/ path glob. Use file.zip!/core/**/*.kt for members, list_files(file.zip!/core) for directories."));put("max_results",prop("integer","Positive integer, default 300"));put("offset",prop("integer","Result offset, default 0; follow next_offset"))},listOf("pattern")))
    add(schema("grep",if(workDirectory)"Stream literal-text search in UTF-8/UTF-16/GB18030 files and extracted PDF, DOCX, XLSX, PPTX, ODT, ODS, ODP, EPUB or RTF text (including inside archives). Optional path_glob scopes workspace files; exact attached /@device/ IDs or readable absolute device paths (e.g. /storage/emulated/0/...) are also accepted." else "Stream literal-text search in this turn’s attached files or any readable absolute device path (passed in path_glob, e.g. /storage/emulated/0/...).",buildJsonObject {put("pattern",prop("string","Literal text to search"));put("path_glob",prop("string","Optional project-relative glob, /@device/ ID, or absolute device path"));put("case_sensitive",prop("boolean","Default false"));put("max_results",prop("integer","Positive integer, default 120"))},listOf("pattern")))
    if(editable && !subagent && !planMode){
     add(schema("propose_patches","Apply or stage a batch. Repeat a path for unique, non-overlapping old_text spans in the SAME original file, in any order. One patch ID per file. Create a file only once with empty old_text. A conflict rejects the batch.",buildJsonObject{put("changes",buildJsonObject{put("type","array");put("items",buildJsonObject{put("type","object");put("properties",buildJsonObject{put("path",prop("string","Project-relative path or session-authorized absolute device path"));put("old_text",prop("string","Unique old span"));put("new_text",prop("string","Replacement"));put("create",prop("boolean","New file"))});put("required",JsonArray(listOf("path","old_text","new_text").map(::JsonPrimitive)));put("additionalProperties",false)})})},listOf("changes")))
     add(schema("read_patch","Read candidate content of a pending patch before revising it. Continue at next_offset (UTF-16) when paginated.",buildJsonObject{put("patch_id",prop("string","Pending ID"));put("offset",prop("integer","Character offset, default 0"));put("max_chars",prop("integer","1–32000"))},listOf("patch_id")))
     add(schema("revise_patch","Update an existing pending proposal by matching old_text against read_patch output.",buildJsonObject{put("patch_id",prop("string","Pending ID"));put("old_text",prop("string","Unique candidate span"));put("new_text",prop("string","Replacement"))},listOf("patch_id","old_text","new_text")))
     if(workDirectory && coding && !subagent && !planMode)add(schema("run_command","Run a build, test, or diagnostic command on an isolated candidate copy of the workspace with pending changes applied. Use save_outputs to atomically copy generated files (e.g. APK, ZIP, documents, binaries up to 128 MiB) back into the active working directory when the command exits 0. Use workspace tools (list_files, glob, find_files, grep) for source discovery and reading.",buildJsonObject{put("command",prop("string","Exact shell command"));put("directory",prop("string","Project-relative cwd, default ."));put("timeout_seconds",prop("integer","Optional timeout in seconds (default 900, max 7200)"));put("save_outputs",buildJsonObject{put("type","array");put("items",prop("string","Project-relative file path generated in the candidate copy to write back into the working directory on exit_code 0"));put("description",JsonPrimitive("Optional list of generated relative paths (max 32, <=128 MiB each) to automatically write back into the active working directory after the command succeeds."))})},listOf("command")))
    }
    if(!subagent && !planMode) {
     val description = if(targetMode)
      "Maintain the current target's verifiable milestones as work progresses."
     else
      "For substantial multi-step work, outline a short plan for this turn and update it at meaningful milestones, sending the full list each time."
     add(schema(
      if(targetMode) "update_goal_plan" else "update_plan",
      "$description Use pending, in_progress, completed, or blocked, and attach concrete evidence for completed steps.",
      buildJsonObject {
       put("steps", buildJsonObject {
        put("type","array"); put("minItems",1)
        put("items", buildJsonObject {
         put("type","object")
         put("properties", buildJsonObject {
          put("title", prop("string","Stable milestone title in the user's language"))
          put("status", buildJsonObject {
           put("type","string"); put("enum",JsonArray(GoalPlan.statuses.map(::JsonPrimitive)))
          })
          put("evidence",prop("string","Observed verification or blocker; empty if pending"))
         })
         put("required",JsonArray(listOf("title","status","evidence").map(::JsonPrimitive)))
         put("additionalProperties",false)
        })
       })
      }, listOf("steps"),
     ))
    }
    if(!subagent&&!planMode){
     add(schema("dispatch_subagents","Delegate independent analysis tasks to parallel full-capability read-only subagent sessions (up to 12 concurrent, inheriting parent context summary and current-turn media). Before creating new tasks, check existing subagent records: read completed/running progress with read_subagent(id=...) and pass resume_from=\"<id>\" to continue interrupted/cancelled/failed subagents from their saved findings instead of duplicating work. Prefer wait_mode=\"any\" for multi-wave work.",buildJsonObject{put("tasks",buildJsonObject{put("type","array");put("minItems",1);put("items",buildJsonObject{put("type","object");put("properties",buildJsonObject{put("title",prop("string","Short task name"));put("task",prop("string","Self-contained investigation or continuation request"));put("resume_from",prop("string","Optional persisted subagent ID (e.g. CANCELLED/FAILED/COMPLETED) whose saved findings and executed steps should be inherited so the subagent continues without repeating prior work"))});put("required",JsonArray(listOf("title","task").map(::JsonPrimitive)));put("additionalProperties",false)})});put("wait_mode",buildJsonObject{put("type","string");put("enum",JsonArray(listOf("any","all","none").map(::JsonPrimitive)));put("description",JsonPrimitive("any: return as soon as one or more subagents finish (recommended for continuous workflow); all: wait for all; none: launch in background and return immediately."))})},listOf("tasks")))
     add(schema("wait_subagents","Receive newly completed results from background subagents (with live progress previews of still-running subagents), check current status without waiting (wait_mode=\"none\"), or list persisted subagent records in this conversation.",buildJsonObject{put("wait_mode",buildJsonObject{put("type","string");put("enum",JsonArray(listOf("any","all","none").map(::JsonPrimitive)));put("description",JsonPrimitive("any: return as soon as any running subagent finishes (default); all: wait until all running subagents finish; none: immediately return current status and live progress previews without blocking."))})},emptyList()))
     add(schema("read_subagent","Read the persisted report or live progress snapshot of any subagent in this conversation by its ID (with pagination), including running subagents, interrupted/failed partial findings, earlier rounds, or truncated batches.",buildJsonObject{put("id",prop("string","Subagent ID returned by dispatch_subagents, wait_subagents, or persisted subagent index"));put("offset",prop("integer","Character offset, default 0"));put("max_chars",prop("integer","1–32000, default 24000"))},listOf("id")))
    }
    if(editable && !subagent && !planMode)add(schema("propose_patch","Apply or stage one exact replacement according to the host execution policy. Match one unique span in old_text, or set create=true with empty old_text for a new file.",buildJsonObject { put("path",prop("string","Project-relative path or session-authorized absolute device path"));put("old_text",prop("string","Exact unique existing span, empty for new file"));put("new_text",prop("string","Replacement; empty deletes the span"));put("create",prop("boolean","Create new file, default false")) },listOf("path","old_text","new_text")))
    if(imageApi && !subagent && !planMode){
     add(schema("generate_image","Generate images using an OpenAI-compatible /images/generations endpoint with the configured API identity headers (including Codex/Claude UA) and display results directly in chat. Reuses the active API base_url/key by default, or accepts explicit base_url/api_key/identity overrides.",buildJsonObject {
      put("prompt",prop("string","Detailed image generation prompt"))
      put("model",prop("string","Image model ID, default gpt-image-1"))
      put("n",prop("integer","Number of images (1-4), default 1"))
      put("size",prop("string","Optional size such as 1024x1024, 1536x1024, 1024x1536, or auto"))
      put("quality",prop("string","Optional quality such as low, medium, high, auto, standard, or hd"))
      put("background",prop("string","Optional background: transparent, opaque, or auto"))
      put("output_format",prop("string","Optional output format: png, jpeg, or webp"))
      put("response_format",prop("string","Optional legacy response_format (b64_json or url) for older models"))
      put("output_path",prop("string","Optional project-relative or authorized device path to also write the generated image file"))
      put("base_url",prop("string","Optional OpenAI-compatible base URL override"))
      put("api_key",prop("string","Optional API key override (redacted from history)"))
      put("identity",buildJsonObject{put("type","string");put("enum",JsonArray(listOf("default","codex","claude").map(::JsonPrimitive)));put("description","Optional request header identity override (codex, claude, or default)")})
     },listOf("prompt")))
     add(schema("edit_image","Edit or combine one or more images using an OpenAI-compatible /images/edits multipart endpoint with the configured API identity headers (including Codex/Claude UA) and display results directly in chat.",buildJsonObject {
      put("prompt",prop("string","Editing instructions describing the desired changes"))
      put("images",buildJsonObject{put("type","array");put("minItems",1);put("items",prop("string","Source image path: /@photo/... attachment or previously generated photo_key, workspace-relative path, /@device/... ID, or absolute device path"));put("description","One or more source images to edit")})
      put("mask",prop("string","Optional PNG mask image path where transparent areas indicate regions to edit"))
      put("model",prop("string","Image edit model ID, default gpt-image-1"))
      put("n",prop("integer","Number of output images (1-4), default 1"))
      put("size",prop("string","Optional size such as 1024x1024, 1536x1024, 1024x1536, or auto"))
      put("quality",prop("string","Optional quality such as low, medium, high, auto, standard, or hd"))
      put("background",prop("string","Optional background: transparent, opaque, or auto"))
      put("output_format",prop("string","Optional output format: png, jpeg, or webp"))
      put("response_format",prop("string","Optional legacy response_format (b64_json or url) for older models"))
      put("output_path",prop("string","Optional project-relative or authorized device path to also write the edited image file"))
      put("base_url",prop("string","Optional OpenAI-compatible base URL override"))
      put("api_key",prop("string","Optional API key override (redacted from history)"))
      put("identity",buildJsonObject{put("type","string");put("enum",JsonArray(listOf("default","codex","claude").map(::JsonPrimitive)));put("description","Optional request header identity override (codex, claude, or default)")})
     },listOf("prompt","images")))
    }
   }
  }
 }
}
