package dev.andcode.workbench

import dev.andcode.core.GoalStep
import dev.andcode.workbench.data.Rows

/** Presentation projection only. Room audit records and provider history remain untouched. */
internal sealed interface TranscriptItem {
 val key:String
 data class Plan(val turn:String,val steps:List<GoalStep>):TranscriptItem { override val key="plan:$turn" }
 data class Results(val turn:String,val media:List<ChatMedia>,val changes:List<Rows.Event>):TranscriptItem {
  override val key="results:$turn"
 }
 data class User(val e:Rows.Event,val media:EventMedia?=null):TranscriptItem { override val key="user:${e.id}" }
 data class Reply(val e:Rows.Event,val shownMedia:Set<String> = emptySet()):TranscriptItem { override val key="reply:${e.id}" }
 data class Note(val e:Rows.Event):TranscriptItem { override val key="note:${e.id}" }
 data class Review(val e:Rows.Event):TranscriptItem { override val key="diff:${e.id}" }
 data class Activity(
  val steps:List<Rows.Event>,
  val closed:Boolean,
  val latestTurn:String="",
  val media:List<ChatMedia> = emptyList(),
  val taskRunning:Boolean = !closed,
 ):TranscriptItem {
  override val key="activity:${steps.first().id}"
  private val calls=steps.filterNot { it.kind in setOf("assistant_step","assistant","context") }
  // A run_command and its immediately following command_job are one operation.
  private val operations=steps.filterIndexed{i,e->e.kind!="command_job" || steps.getOrNull(i-1)?.kind!="run_command"}
  fun effectiveStatus(e:Rows.Event):String {
   val open=e.status in setOf("RUNNING","QUEUED")
   if(!open)return e.status
   if(e.kind=="subagent")return if(taskRunning) e.status else "INTERRUPTED"
   return if(closed) "INTERRUPTED" else e.status
  }
  val count=operations.count{it.kind !in setOf("assistant_step","assistant","context")}
  val failed=operations.count{it.status=="FAILED"}
  val stopped=operations.count{effectiveStatus(it) in setOf("CANCELLED","INTERRUPTED")}
  val active=steps.lastOrNull{effectiveStatus(it)=="RUNNING"}
  val liveSubagents=steps.count{it.kind=="subagent" && effectiveStatus(it) in setOf("RUNNING","QUEUED")}
  // No timers or effects: a disclosure belongs to one exact run phase. Results arriving in one
  // Room refresh (RUNNING already skipped) still invalidate the previous disclosure.
  val epoch=buildString{append(latestTurn).append(':').append(closed).append(':').append(taskRunning);steps.forEach{append('|').append(it.id).append(':').append(it.status)}}
  val summary:String get() {
   val workers=steps.filter{it.kind=="subagent"}
   if(liveSubagents>0)return "子智能体 ${workers.size-liveSubagents}/${workers.size}"
   active?.let{return "正在${it.title.trimEnd(' ','·')}"}
   val parts=mutableListOf<String>()
   fun describe(n:Int,label:String){if(n>0)parts+="$label $n 次"}
   describe(calls.count{it.kind=="phone_use"},"手机操作");describe(calls.count{it.kind=="curl"},"后台 curl")
   describe(calls.count{it.kind=="web_search"},"网页搜索");describe(calls.count{it.kind=="web_open"},"读取网页")
   val uniqueReads=calls.filter{it.kind=="read_file"}.map{readFileTargetPath(it) ?: it.id}.distinct().size
   describe(uniqueReads,"读取");describe(calls.count{it.kind in setOf("grep","search_code","find_files")},"搜索")
   describe(calls.count{it.kind in setOf("list_files","glob","workspace_info")},"浏览");describe(calls.count{it.kind in setOf("propose_patch","propose_patches")},"生成补丁");describe(calls.count{it.kind=="revise_patch"},"修订补丁")
   describe(calls.count{it.kind=="run_command"},"执行");describe(calls.count{it.kind=="read_patch"},"读取候选");describe(calls.count{it.kind=="retry"},"重试")
   describe(calls.count{it.kind=="subagent"},"子智能体");describe(calls.count{it.kind=="update_goal_plan"},"目标步骤");describe(calls.count{it.kind=="update_plan"},"更新计划")
   describe(calls.count{it.kind=="generate_image"},"生成图片");describe(calls.count{it.kind=="edit_image"},"编辑图片")
   val other=calls.count{it.kind !in setOf("phone_use","curl","web_search","web_open","read_file","grep","search_code","find_files","list_files","glob","workspace_info","propose_patch","propose_patches","revise_patch","run_command","read_patch","command_job","retry","subagent","dispatch_subagents","wait_subagents","read_subagent","update_goal_plan","update_plan","generate_image","edit_image")};describe(other,"其他工具")
   if(steps.any{it.kind=="context"})parts+="上下文压缩"
   return parts.joinToString(" · ").ifBlank{"工作记录"}
  }
 }
}

/** Keep expanded tool output readable on a phone, including minified files or thousands of short lines. */
internal fun toolPages(text:String):List<String>{
 if(text.isEmpty())return listOf("")
 val out=mutableListOf<String>();var start=0;var i=0;var lines=1
 while(i<text.length){
  val c=text[i];val width=if(c.isHighSurrogate()&&i+1<text.length&&text[i+1].isLowSurrogate())2 else 1
  if(i>start&&(i+width-start>1800||(c=='\n'&&lines>=26))){
   out+=text.substring(start,i);start=i;lines=1
  }
  i+=width;if(c=='\n')lines++
 }
 if(start<text.length)out+=text.substring(start)
 return out
}

internal fun readFileTargetPath(e:Rows.Event):String? {
 if(e.kind!="read_file")return null
 val target=e.title.substringAfter(" · ","").trim()
 return target.takeIf{it.isNotBlank()}
}

/** Merge repeated paginated read_file calls targeting the same file into a single display row. */
internal fun collapsedToolSteps(steps:List<Rows.Event>):List<Rows.Event> {
 if(steps.size<=1)return steps
 val out=mutableListOf<Rows.Event>()
 val readIndexByPath=mutableMapOf<String,Int>()
 val readPartsByPath=mutableMapOf<String,MutableList<Rows.Event>>()
 for(step in steps) {
  val path=readFileTargetPath(step)
  if(path==null) {
   out+=step
   continue
  }
  val existingIdx=readIndexByPath[path]
  if(existingIdx==null) {
   readIndexByPath[path]=out.size
   readPartsByPath[path]=mutableListOf(step)
   out+=step
  } else {
   readPartsByPath.getValue(path)+=step
  }
 }
 for((path,parts) in readPartsByPath) {
  if(parts.size<=1)continue
  val idx=readIndexByPath.getValue(path)
  val first=parts.first()
  val mergedStatus=when {
   parts.any{it.status=="RUNNING" || it.status=="QUEUED"} -> "RUNNING"
   parts.any{it.status=="FAILED"} -> "FAILED"
   parts.any{it.status=="CANCELLED" || it.status=="INTERRUPTED"} -> parts.last{it.status=="CANCELLED" || it.status=="INTERRUPTED"}.status
   else -> parts.last().status
  }
  val mergedDetail=parts.mapNotNull{it.detail.takeIf(String::isNotBlank)}.joinToString("\n\n---\n\n")
  out[idx]=Rows.Event().apply {
   id=first.id
   taskId=first.taskId
   kind=first.kind
   title="读取文件 · $path"
   detail=mergedDetail
   status=mergedStatus
   patchId=first.patchId
   created=first.created
   outputTokens=first.outputTokens
   outputEstimated=first.outputEstimated
  }
 }
 return out
}

internal fun disclosureOpen(openedAt:String?,epoch:String)=openedAt==epoch
internal fun toggleDisclosure(openedAt:String?,epoch:String):String?=if(disclosureOpen(openedAt,epoch))null else epoch

internal fun transcript(events:List<Rows.Event>,taskState:String?,patches:List<Rows.Patch> = emptyList()):List<TranscriptItem> {
 val taskRunning=taskState=="RUNNING"
 val paths=patches.associate{it.id to it.path}
 val shownMedia=mutableSetOf<String>()
 val attachments=events.filter{it.kind==EventMedia.KIND}.associate{it.title to EventMedia.decode(it.detail)}
 val latestTurn=events.lastOrNull{it.kind=="user"}?.id.orEmpty()
 val result=mutableListOf<TranscriptItem>();val steps=mutableListOf<Rows.Event>();val reviews=mutableListOf<Rows.Event>()
 fun flush(closed:Boolean){
  if(steps.isNotEmpty()){
   val media=steps.filter{it.kind in setOf("command_job","generate_image","edit_image")}.flatMap{step->
    val attached=attachments[step.id]?:return@flatMap emptyList<ChatMedia>()
    attached.keys.mapIndexed{i,key->ChatMedia(key,stored=true,artifactPath=attached.paths.getOrNull(i),
     commandImage=step.kind=="command_job" && !dev.andcode.core.ImageReference.video(key))}
   }.distinctBy{it.source}
   shownMedia+=media.mapNotNull{it.artifactPath}
   result+=TranscriptItem.Activity(steps.toList(),closed,latestTurn,media,taskRunning)
  }
  reviews.asReversed().distinctBy{paths[it.patchId]?:it.id}.asReversed().forEach{result+=TranscriptItem.Review(it)}
  steps.clear();reviews.clear()
 }
 // A reply row is opened before the HTTP call. Retry records are inserted later,
 // so group those with the preceding activity, never with the final answer.
 var cursor=0
 while(cursor<events.size){
  val e=events[cursor++]
  if(e.kind=="assistant"){
   while(cursor<events.size && events[cursor].kind=="retry")steps+=events[cursor++]
  }
  when(e.kind){
  EventMedia.KIND->Unit
  "user"->{flush(true);shownMedia.clear();result+=TranscriptItem.User(e,attachments[e.id])}
  "assistant_step"->if(e.detail.isNotBlank() || e.outputTokens!=null)steps+=e
  "assistant"->{
   // v1/v2 emitted a completed assistant event even when there was only a tool request.
   val next=events.getOrNull(cursor)
   when {
    e.detail.isBlank() && e.status in setOf("COMPLETED","RUNNING")->Unit
    e.status=="COMPLETED" && next!=null && next.kind !in setOf("assistant","assistant_step","user","context","config","patch")->steps+=e
    else->{flush(true);result+=TranscriptItem.Reply(e,shownMedia.toSet())}
   }
  }
  "patch"->reviews+=e
  "config"->{flush(true);result+=TranscriptItem.Note(e)}
  else->steps+=e
 } }
 flush(taskState!="RUNNING")
 return result
}
