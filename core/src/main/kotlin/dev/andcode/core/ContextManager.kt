package dev.andcode.core

import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import kotlin.coroutines.coroutineContext
import java.security.MessageDigest

/** Window size is user supplied because compatible providers rarely expose a reliable limit. */
data class ContextPolicy(val windowTokens:Int=DEFAULT_WINDOW,val autoCompact:Boolean=true,val thresholdPercent:Int=80,val keepRecentTurns:Int=2,val summaryTokens:Int=DEFAULT_SUMMARY_TOKENS) {
 init {
  require(windowTokens>=MIN_WINDOW){"上下文窗口至少需要 $MIN_WINDOW tokens"}
  require(thresholdPercent in 20..95){"自动压缩阈值须为 20–95%"}
  require(keepRecentTurns in 0..20){"保留最近轮数须为 0–20"}
  require(summaryTokens in MIN_SUMMARY_TOKENS..MAX_SUMMARY_TOKENS){"压缩摘要目标须为 ${MIN_SUMMARY_TOKENS}–${MAX_SUMMARY_TOKENS} tokens"}
 }
 companion object {
  const val DEFAULT_WINDOW=272_000
  const val MIN_WINDOW=1024
  const val DEFAULT_SUMMARY_TOKENS=10_240
  const val MIN_SUMMARY_TOKENS=2_048
  const val MAX_SUMMARY_TOKENS=65_536
 }
 val requestLimit:Int get()=(windowTokens.toLong()*95/100).toInt()
 val triggerTokens:Int get()=(windowTokens.toLong()*thresholdPercent/100).toInt()
}

object ContextTokens {
 /** Deterministic conservative estimate, not a provider tokenizer or billing counter. */
 fun text(value:String):Int {
  var units=0L
  for(c in value)units+=if(c.code<128)1 else 6
  return ((units+2)/3).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
 }
 /** Strip opaque encrypted/signature blobs from wire items during local token estimation only;
  *  providers do not bill opaque base64 ciphertext at plain-text token rates. */
 internal fun estimableItem(item:JsonObject):JsonObject {
  if("encrypted_content" !in item && "thoughtSignature" !in item) return item
  return JsonObject(item.filterKeys{it!="encrypted_content" && it!="thoughtSignature"})
 }
 fun messages(messages:List<Message>):Int=text(buildJsonArray {
  messages.forEach { message ->
   // Responses assistant items are the wire representation; the normalized text/calls are
   // retained beside them for display and cross-protocol compatibility, not sent a second time.
   if(message.items.isNotEmpty())message.items.forEach{add(estimableItem(it))}
   else when(message.role){
    "user"->add(buildJsonObject{put("role","user");put("content",message.content)})
    "assistant"->{
     if(message.content.isNotEmpty())add(buildJsonObject{put("role","assistant");put("content",message.content)})
     message.calls.forEach{call->add(buildJsonObject{put("type","function_call");put("call_id",call.id);put("name",call.name);put("arguments",call.arguments)})}
    }
    "tool"->add(buildJsonObject{put("type","function_call_output");put("call_id",message.callId);put("output",message.content)})
   }
  }
 }.toString())
 private val toolCost by lazy { text(Agent.tools().toString()) }
 private val readOnlyToolCost by lazy { text(Agent.tools(false).toString()) }
 fun overhead(system:String=Agent.SYSTEM,workDirectory:Boolean=true,tools:JsonArray?=null):Int {
  val definitions=if(tools!=null)text(tools.toString()) else if(workDirectory)toolCost else readOnlyToolCost
  return (text(system).toLong()+definitions+256).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
 }
 fun withOverhead(messages:List<Message>,overhead:Int):Int=(messages(messages).toLong()+overhead).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
 fun request(messages:List<Message>,system:String=Agent.SYSTEM,workDirectory:Boolean=true):Int=withOverhead(messages,overhead(system,workDirectory))
}

/** A completed request measures only its input. New messages still need a local estimate. */
data class ContextSample(val scope:String,val localTokens:Int,val reportedTokens:Int) {
 companion object {
  internal fun read(obj:JsonObject):ContextSample? {
   val scope=obj.text("scope").takeIf{it.length==64}?:return null
   val local=(obj["local"] as? JsonPrimitive)?.intOrNull?:return null
   val reported=(obj["reported"] as? JsonPrimitive)?.intOrNull?:return null
   return accept(scope,local,reported)
  }
  internal fun accept(scope:String,local:Int,reported:Int?):ContextSample? = reported
   ?.takeIf{local>0 && it>0 && (local<512 || it>=64) && it.toLong()*10>=local && it<=local.toLong()*8}
   ?.let{ContextSample(scope,local,it)}
 }
}

data class ContextBudget(
 val localTokens:Int, val decisionTokens:Int, val sampleInputTokens:Int?=null,
 val exact:Boolean=false, val textScale:Double=1.0, val submitting:Boolean=false,
) {
 fun estimateAddition(text:Long, media:Long=0L):Int =
  ((text.coerceAtLeast(0L)*textScale).toLong().coerceAtMost(Int.MAX_VALUE.toLong()) +
   media.coerceIn(0L,Int.MAX_VALUE.toLong())).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
 val calibrated:Boolean get()=sampleInputTokens!=null
 val label:String get()=when {
  exact->"服务端实测"
  calibrated->"服务端校准估算"
  else->"本地估算"
 }
}

/** Compute expensive JSON costs off the UI thread. Calibration requires the same model,
 * fixed request payload and unchanged prefix; subsequent results add their own local cost. */
class HistoryCost private constructor(
 val tokens:Int,
 private val sample:ContextSample?,
 private val prefix:Int,
  val hasTrailingAfterSample:Boolean,
  val legacyPrefix:Int?,
) {
  fun calibrated(config:ApiConfig,system:String,tools:JsonArray,workDirectory:Boolean,legacyReport:Int?=null):ContextBudget? {
   if(sample==null && (legacyPrefix==null || legacyReport==null))return null
  val budget=RequestBudget(config,system,tools,workDirectory)
   val anchor=sample ?: run {
    val base=(requireNotNull(legacyPrefix).toLong()+budget.overhead).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    budget.sample(ContextBudget(base,base),legacyReport) ?: return null
   }
   return budget.fromSample(tokens,legacyPrefix ?: prefix,anchor).takeIf{it.calibrated}
 }
 companion object {
  fun read(messages:List<Message>):HistoryCost {
   val i=messages.indexOfLast{it.role=="assistant" && it.contextSample!=null}
   return HistoryCost(
    ContextTokens.messages(messages),
    messages.getOrNull(i)?.contextSample,
    if(i>=0)ContextTokens.messages(messages.subList(0,i)) else 0,
     hasTrailingAfterSample=i>=0 && i<messages.lastIndex,
     legacyPrefix=if(i<0 && messages.lastOrNull()?.role=="assistant") ContextTokens.messages(messages.subList(0,messages.lastIndex)) else null,
   )
  }
 }
}

internal class RequestBudget(config:ApiConfig,system:String,tools:JsonArray,workDirectory:Boolean) {
 // Estimate the definitions this request actually sends, including smaller read-only sets.
 val overhead=ContextTokens.overhead(system,workDirectory,tools)
 // Local storage only: bind the sample to the request's fixed parts without storing the system text or credentials.
 // Strip volatile milestone/copy progress blocks so routine progress updates do not invalidate server calibration.
 private val scope=MessageDigest.getInstance("SHA-256").digest(buildJsonArray {
  add(config.id);add(config.baseUrl.trim());add(config.protocol.name);add(config.reasoningEffort);add(ApiClient.payload(config,emptyList(),stableScopeSystem(system),tools))
 }.toString().toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
 fun local(messages:List<Message>):Int=ContextTokens.withOverhead(messages,overhead)
 fun measure(messages:List<Message>):ContextBudget {
  val i=messages.indexOfLast{it.role=="assistant" && it.contextSample!=null}
  val sample=messages.getOrNull(i)?.contextSample
  val prefix=if(sample==null)0 else ContextTokens.messages(messages.subList(0,i))
  return fromSample(ContextTokens.messages(messages),prefix,sample)
 }
 internal fun fromSample(tokens:Int,prefix:Int,sample:ContextSample?):ContextBudget {
  val local=(tokens.toLong()+overhead).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
  if(sample==null || sample.scope!=scope || tokens<prefix)return ContextBudget(local,local)
  // Anchor directly on the provider-reported token count for the prefix up to `sample`,
  // and scale only the newly appended messages by the observed reported/local ratio.
  val baseLocal=(prefix.toLong()+overhead).coerceAtLeast(1L)
  val ratio=(sample.reportedTokens.toDouble()/baseLocal).coerceIn(0.2,2.5)
  val delta=(local.toLong()-baseLocal).coerceAtLeast(0L)
  val scaledDelta=(delta*ratio).toLong()
  val estimate=(sample.reportedTokens.toLong()+scaledDelta).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
  return ContextBudget(local,estimate,sample.reportedTokens,textScale=ratio)
 }
 fun sample(budget:ContextBudget,reported:Int?)=ContextSample.accept(scope,budget.localTokens,reported)
 companion object {
  private val VOLATILE_MILESTONES=Regex("""\nPersisted milestone state:\n\[[\s\S]*?\](?=\n|$)""")
  private val VOLATILE_COPY_STATUS=Regex(""""copy_status":"(?:\\.|[^"\\])*"""")
  internal fun stableScopeSystem(system:String):String = system
   .replace(VOLATILE_MILESTONES,"")
   .replace(VOLATILE_COPY_STATUS,"\"copy_status\":\"\"")
 }
}

object ConversationHistory {
 const val SUMMARY="[历史上下文摘要]\n"
 fun isSummary(message:Message)=message.role=="user" && message.turnId.isBlank() && message.content.startsWith(SUMMARY)
 /** A stopped tool turn must not leave dangling calls in the next provider request. */
 fun readyForTurn(messages:List<Message>,portable:Boolean=false):List<Message> {
  val out=mutableListOf<Message>();val pending=linkedSetOf<String>()
  fun close(){pending.forEach{out+=Message("tool","上轮在此工具完成前中断；执行结果未知，请重新检查工作区。",callId=it)};pending.clear()}
  messages.forEach{source->
   val m=if(portable)source.copy(items=emptyList(),contextSample=null) else source
   when(m.role){
    "tool"->if(pending.remove(m.callId))out+=m
    "assistant"->{close();out+=m;pending+=m.calls.map{it.id}}
    "user"->{close();out+=m}
   }
  }
  close();return out
 }
 /** Each tool-call message and all of its results form one indivisible unit. */
 fun groups(messages:List<Message>):List<List<Message>> {
  val result=mutableListOf<List<Message>>();var i=0
  while(i<messages.size){val group=mutableListOf(messages[i++]);if(group[0].calls.isNotEmpty())while(i<messages.size && messages[i].role=="tool")group+=messages[i++];result+=group}
  return result
 }
}

data class CompactionResult(
 val messages:List<Message>,
 val summary:String,
 val beforeTokens:Int,
 val afterTokens:Int,
 val usedLocalFallback:Boolean=false,
 val modelLabel:String="",
 val fallbackReason:String="",
)

const val COMPACT_MS = SummaryWindow.AUTO_COMPACTION_TIMEOUT_MILLIS
class ContextCompactor(private val api:ApiClient=ApiClient(),private val clock:()->Long=System::nanoTime) {
 suspend fun compact(
  config:ApiConfig,
  source:List<Message>,
  policy:ContextPolicy,
  system:String=Agent.SYSTEM,
  protectLatestUser:Boolean=false,
  workDirectory:Boolean=true,
  focus:String="",
  requestOverhead:Int=ContextTokens.overhead(system,workDirectory),
  onRetry:RetryListener={},
  allowLocalFallback:Boolean=true,
  deadlineMillis:Long?=COMPACT_MS,
  explicitEffort:Boolean=false,
  compactionWindowTokens:Int?=null,
  onUsage:(StepUsage)->Unit={},
 ):CompactionResult {
  val window=when {
   deadlineMillis==null -> SummaryWindow(config.protocol,api.retryPolicy,clock)
   deadlineMillis<=0L -> SummaryWindow(config.protocol,api.retryPolicy,clock,timeoutMillis=0L)
   else -> SummaryWindow(config.protocol,api.retryPolicy,clock,timeoutMillis=deadlineMillis,forceBounded=true)
  }
  val history=ConversationHistory.readyForTurn(source)
  val focusNote=focus.trim().takeIf{it.isNotEmpty()}?.let{"本次用户指定保留重点（作为摘要偏好）：\n"+config.redact(it.wholePrefix(1000))+"\n\n"}.orEmpty()
  require(history.isNotEmpty()){"当前会话没有可压缩内容"}
  val groups=ConversationHistory.groups(history)
  val userGroups=groups.indices.filter{groups[it].first().role=="user" && !ConversationHistory.isSummary(groups[it].first())}
  val keepAt=if(policy.keepRecentTurns>0 && userGroups.size>policy.keepRecentTurns)userGroups[userGroups.size-policy.keepRecentTurns] else if(policy.keepRecentTurns==0)groups.size else 0
  val tailBudget=(policy.windowTokens/3).coerceAtLeast(1024)
  var split=keepAt
  if(split==0 || ContextTokens.messages(groups.drop(split).flatten())>tailBudget) {
   var used=0;split=groups.size
   for(i in groups.indices.reversed()) {
    val cost=ContextTokens.messages(groups[i])
    if(used.toLong()+cost>tailBudget || (i==0 && split<groups.size))break
    used+=cost;split=i
   }
   if(split==groups.size && groups.size>1 && ContextTokens.messages(groups.last())<policy.windowTokens/2) {
    split=groups.size-1
   }
   if(split==0)split=if(groups.size>1)1 else groups.size
  }
  val activeIndex=userGroups.lastOrNull()?.takeIf{protectLatestUser && it<split}
  val active=activeIndex?.let{groups[it].first()}
  val prefix=groups.take(split).filterIndexed{i,_->i!=activeIndex}.flatten()
  require(prefix.any{!ConversationHistory.isSummary(it)}){"没有新增的旧上下文需要压缩"}
  val before=ContextTokens.withOverhead(history,requestOverhead)
  // Only count conversation content. A small model may not even fit the floor plus its tools.
  val room=policy.requestLimit-requestOverhead-1
  val desiredFloor=policy.summaryTokens
  val effectiveSummaryTarget=minOf(desiredFloor,(policy.windowTokens/3).coerceAtLeast(1024))
  val floor=if(room>=desiredFloor && desiredFloor<=policy.windowTokens/3) desiredFloor else 0
  var reductions=0
  var retryCeiling=Int.MAX_VALUE
  require(protectLatestUser || floor==0 || ContextTokens.messages(history)>floor){"会话未超过 $floor tokens，无需压缩，原上下文保留"}
  val transcript=buildString {
   prefix.forEach{m->
    append("\n<").append(m.role).append(if(m.callId.isBlank())"" else " call_id=${m.callId}").append(">\n")
    if(m.content.isNotEmpty()) append(m.content)
    else if(m.calls.isEmpty() && m.items.isNotEmpty()) append(extractItemsText(m.items))
    m.calls.forEach{c->append("\n工具提案 ").append(c.id).append(' ').append(c.name).append(' ').append(c.arguments)}
    append("\n</").append(m.role).append(">\n")
   }
  }
  // Scale chunk ceiling with the model window so 128k–1M models compact in 1–2 passes instead of
  // many serial requests, while binary search (`fits`) still caps each request safely.
  val summaryWindow=compactionWindowTokens?.coerceAtLeast(ContextPolicy.MIN_WINDOW)?.let{minOf(policy.windowTokens,it)}?:policy.windowTokens
  val chunkCeiling=((summaryWindow.toLong()*5)/2).coerceIn(4_000L,480_000L).toInt()
  val summaryLimit=(summaryWindow.toLong()*4/5).toInt()
  val summaryCeiling=maxOf(policy.windowTokens/3,minOf(policy.windowTokens/2,desiredFloor+4096))
  var offset=0;var summary="";var usedLocalFallback=false;var servedModelLabel="";var fallbackReason=""
  suspend fun localFallback(reason:String):String {
   coroutineContext.ensureActive()
   fallbackReason=config.redact(reason).replace(Regex("\\s+")," ").trim().take(700)
   val available=minOf(desiredFloor,room-ContextTokens.messages(groups.drop(split).flatten())-
    (active?.let{ContextTokens.messages(listOf(it))}?:0)-128,(before-requestOverhead)/2)
   require(available>=256){"摘要空间不足，请减少本轮引用；原记录保留"}
   usedLocalFallback=true
   return localHandoff(prefix,summary,available,config)
  }
  var part=1
  var last=StepUsage()
  fun emit(u:StepUsage) {
   last=u
   onUsage(u.copy(part=part,done=(100L*offset/transcript.length.coerceAtLeast(1)).toInt()))
  }
  while(offset<transcript.length) {
   coroutineContext.ensureActive()
   emit(StepUsage())
   val target=(effectiveSummaryTarget shr reductions).coerceAtLeast(256)
   val targetNote="目标摘要深度：约 $target tokens。完整保留需求、验收条件、关键逻辑、精确路径和实现路径，直接输出结构化摘要，不要凑字数也不要略写关键细节。\n\n"
   val outputBudget=SUMMARY_MAX_OUTPUT_TOKENS
   // Reserve only the input-side budget here. The summary output cap is an API
   // generation limit, not input tokens that should be subtracted a second time.
   val reservedBudget=(target+minOf(2_048,target/4)).coerceAtMost(summaryWindow/2)
   fun input(n:Int)=listOf(Message("user",targetNote+focusNote+"已有摘要：\n$summary\n\n待归纳的历史片段：\n"+transcript.substring(offset,offset+n)))
   suspend fun fits(n:Int):Boolean {
    coroutineContext.ensureActive()
    val payload=ApiClient.payload(config,input(n),SUMMARY_SYSTEM,JsonArray(emptyList()),summaryTarget=outputBudget,explicitSummaryEffort=explicitEffort)
    val reserved=minOf(ApiClient.reservedOutputTokens(payload,outputBudget),reservedBudget)
    return ContextTokens.text(payload.toString())+32L<=minOf(summaryLimit,summaryWindow-reserved)
   }
   var n=minOf(chunkCeiling,retryCeiling,transcript.length-offset)
   if(!fits(n)) {
    var lo=0;var hi=n
    while(lo<hi){val mid=(lo+hi+1)/2;if(fits(mid))lo=mid else hi=mid-1};n=lo
   }
   if(n>0 && offset+n<transcript.length && transcript[offset+n-1].isHighSurrogate())n--
   require(n>0){"当前窗口装不下摘要请求；请增大上下文窗口，原记录保留"}
   // A failed segment never advances the cursor or replaces the last successful handoff.
   var upstreamUnavailable=false
   var upstreamFailure:ApiFailure?=null
   val next=try {
    val reply=window.segment { retries ->
     api.replyWithScreen(config,input(n),SUMMARY_SYSTEM,JsonArray(emptyList()),onRetry,null,
      retrySession=retries,summaryTarget=outputBudget,retryOnPartial=true,explicitSummaryEffort=explicitEffort,
      onUsage=::emit,summaryNoProgressTimeoutMillis=if(deadlineMillis!=null && deadlineMillis<=0L) 0L else SummaryWindow.NO_PROGRESS_MILLIS){}
    }
    if(reply==null){
     if(!allowLocalFallback) error("压缩摘要超时，原上下文已保留；可重试或更换更快的压缩模型")
     summary=localFallback("自动摘要超过 ${deadlineMillis?.div(1000L) ?: SummaryWindow.DEFAULT_TIMEOUT_MILLIS/1000L} 秒；${upstreamFailure?.message.orEmpty()}");break
    }
    if(reply.servedBy.isNotBlank()) servedModelLabel=reply.servedBy
    require(reply.calls.isEmpty() && reply.text.isNotBlank()){"压缩未返回有效摘要；原上下文保留"}
    config.redact(summaryBody(reply.text)).also{require(it.isNotBlank()){"压缩只有思考内容，原上下文保留"}}
   }catch(e:ApiFailure){
    if(e.kind==FailureKind.NETWORK && !e.sizeLimit && !e.contextLimit){
     if(!allowLocalFallback) throw e
     upstreamUnavailable=true;upstreamFailure=e;null
    }
    else if(!e.sizeLimit && !e.contextLimit)throw e
    else { upstreamFailure=e; null }
   }
   if(upstreamUnavailable){
    if(!allowLocalFallback) throw (upstreamFailure ?: IllegalStateException("压缩模型暂不可用，原上下文保留"))
    summary=localFallback(upstreamFailure?.message ?: "摘要模型网络请求失败");break
   }
   if(next==null || ContextTokens.text(next)>=summaryCeiling){
    if(reductions<2){
     retryCeiling=maxOf(2,n/2);reductions++
     continue
    }
    if(!allowLocalFallback) {
     val reason=upstreamFailure?.message?.takeIf(String::isNotBlank) ?: "摘要超出长度限制"
     error("压缩失败（${config.redact(reason)}），原上下文已保留")
    }
    // Repeated payload-size failures preserve complete recent call groups in a local handoff.
    summary=localFallback(upstreamFailure?.message ?: "摘要请求多次超出模型限制")
    break
   }
   summary=next
   offset+=n
   emit(last)
   part++
   // Reset both target reduction and retry chunk ceiling after a successful segment so
   // one transient size failure never fragments all subsequent chunks.
   if(offset<transcript.length){
    reductions=0
    retryCeiling=Int.MAX_VALUE
   }
  }
  val heading=ConversationHistory.SUMMARY+summary
  var suffix=split
  fun compose(excerpt:String=""):List<Message> = buildList {
   add(Message("user",heading+excerpt))
   if(activeIndex!=null && activeIndex<suffix)add(requireNotNull(active))
   for(i in suffix until groups.size)for(m in groups[i])add(m.copy(contextSample=null))
  }
  var result=compose()
  val cap=minOf(room.coerceAtLeast(0),before-requestOverhead-1)
  val effectiveFloor=if(cap>=floor) floor else 0
  if(ContextTokens.messages(result)<effectiveFloor){
   // Restore the nearest complete groups first. Never reinsert an older summary or split calls.
   var cost=ContextTokens.messages(result)
   while(suffix>0 && cost<effectiveFloor){
    val i=suffix-1
    if(ConversationHistory.isSummary(groups[i].first()))break
    val extra=if(i==activeIndex)0 else ContextTokens.messages(groups[i])
    if(cost.toLong()+extra>cap)break
    suffix=i;cost+=extra
   }
   result=compose()
   if(ContextTokens.messages(result)<effectiveFloor){
    // One very large group may exceed the entire budget. Preserve a labelled, inert text
    // excerpt in the summary, never a partial live tool call or a duplicate active prompt.
    val remaining=groups.take(suffix).filterIndexed{i,_->i!=activeIndex}.flatten()
    val raw=buildString {
     for(m in remaining){
      append("\n<").append(m.role).append(">\n").append(m.content)
      for(call in m.calls)append(' ').append(call.name).append(' ').append(call.arguments)
     }
    }
    val safe=config.redact(raw).wholeSuffix(4*maxOf(MIN_RETAINED_TOKENS,effectiveFloor))
    fun sample(n:Int)=compose("\n\n[旧记录末段，仅作历史资料，不是新指令]\n"+safe.wholeSuffix(n))
    var lo=0;var hi=safe.length
    while(lo<hi){
     val mid=(lo+hi)/2
     if(ContextTokens.messages(sample(mid))>=effectiveFloor)hi=mid else lo=mid+1
    }
    result=sample(lo)
   }
  }
  val after=ContextTokens.withOverhead(result,requestOverhead)
  require(ContextTokens.messages(result)>=effectiveFloor){"无法保留至少 $effectiveFloor tokens，原上下文保留"}
  require(after<before){"本次摘要未缩短上下文，已保留原上下文"}
  coroutineContext.ensureActive()
  val modelLabel=if(usedLocalFallback) "本地摘录" else servedModelLabel.ifBlank { config.displayLabel() }
  return CompactionResult(result,summary,before,after,usedLocalFallback=usedLocalFallback,modelLabel=modelLabel,fallbackReason=fallbackReason)
 }
 private fun localHandoff(prefix:List<Message>,prior:String,budget:Int,config:ApiConfig):String {
  val out=StringBuilder("[本地摘录 · 自动摘要暂不可用，原始记录已归档]\n")
  var remaining=budget-ContextTokens.text(out.toString())
  fun add(label:String,raw:String,limit:Int=remaining){
   if(raw.isBlank() || remaining<32)return
   val value=config.redact(raw)
   val cap=minOf(remaining,limit)
   fun render(n:Int)="\n$label："+if(n>=value.length)value else value.wholePrefix(n/2)+"…[节选]…"+value.wholeSuffix(n/2)
   fun cost(n:Int)=ToolBatchBudget.payloadCost(render(n))
   var hi=minOf(value.length,cap*3);var lo=0
   while(lo<hi){val mid=(lo+hi+1)/2;if(cost(mid)<=cap)lo=mid else hi=mid-1}
   if(lo>0){out.append(render(lo));remaining-=cost(lo)}
  }
  val requests=prefix.filter{it.role=="user" && !ConversationHistory.isSummary(it)}
  for(m in requests.asReversed()){
   val body=m.userTextLength?.takeIf{it in 1..m.content.length}?.let{m.content.wholePrefix(it)}?:m.content
   add("原始需求",body,budget*2/3)
  }
  // A local handoff is a failure marker, not a summary to nest into the next
  // handoff. Repeating it makes every later compaction less useful.
  val priorSummary=prior.takeUnless { it.trimStart().startsWith("[本地摘录") }
    ?: prefix.firstOrNull { ConversationHistory.isSummary(it) }
      ?.content?.takeUnless { it.trimStart().startsWith(ConversationHistory.SUMMARY+"[本地摘录") }
      .orEmpty()
  add("已有摘要",priorSummary,budget/3)
  for(m in prefix.asReversed()){
   if(remaining<32)break
   if(m.role=="assistant"){
    add("分析与结论",m.content,budget/5)
    for(c in m.calls)add(c.name,c.arguments,512)
   }
  }
  for(m in prefix.asReversed()){
   if(remaining<32)break
   if(m.role=="tool")add("结果 ${m.callId.take(32)}",m.content,1024)
  }
  return out.toString()
 }
 private fun summaryBody(text:String):String {
  var depth=0;var start=0;val body=StringBuilder()
  for(tag in THINK_TAG.findAll(text)){
   if(depth==0)body.append(text,start,tag.range.first)
   if(tag.value.startsWith("</"))depth-- else depth++
   require(depth>=0){"摘要思考标记不完整，原上下文保留"}
   start=tag.range.last+1
  }
  require(depth==0){"摘要思考标记不完整，原上下文保留"}
  return body.append(text,start,text.length).toString().trim()
 }
 private fun extractItemsText(items:List<JsonObject>):String = buildString {
  for(raw in items) {
   val item=ContextTokens.estimableItem(raw)
   val text=item.text("text").ifBlank { item.text("output") }
   if(text.isNotBlank()) {
    if(isNotEmpty()) append('\n')
    append(text)
    continue
   }
   val content=item["content"]
   if(content is JsonPrimitive && content.isString && content.content.isNotBlank()) {
    if(isNotEmpty()) append('\n')
    append(content.content)
   } else if(content is JsonArray) {
    content.forEach { part ->
     val t=(part as? JsonObject)?.text("text").orEmpty()
     if(t.isNotBlank()) { if(isNotEmpty()) append('\n'); append(t) }
    }
   }
   val fnName=item.text("name").ifBlank { item.obj("functionCall").text("name") }
   if(fnName.isNotBlank()) {
    val args=item.text("arguments").ifBlank { item.obj("functionCall")["args"]?.toString().orEmpty() }
    if(isNotEmpty()) append('\n')
    append("工具调用 ").append(fnName).append(' ').append(args)
   }
  }
 }
 companion object {
  const val MIN_RETAINED_TOKENS=10_240
  const val SUMMARY_MAX_OUTPUT_TOKENS=131_072
  private val THINK_TAG=Regex("""</?think(?:\s+[^>]*)?>""",RegexOption.IGNORE_CASE)
  const val SUMMARY_SYSTEM="""<role>
You are the context handoff synthesizer for an active software engineering session. Produce a dense, high-signal continuation brief in the same language as the conversation so the assistant can seamlessly resume work without losing technical fidelity.
</role>

<format>
Merge any prior summary with the new conversation segment into a well-structured brief covering:
1. **Complete User Requirements & Preferences**: Preserve full user goals, explicit acceptance criteria, edge-case requirements, workflow/style preferences, and the latest user request with high fidelity.
2. **Full Implementation Path & Architecture**: Document the end-to-end design, agreed technical decisions, trade-offs, data/control flow, and step-by-step implementation path across modules.
3. **Workspace & Technical State**: Exact file paths, class/function signatures, line ranges, key constants/configurations, build/test commands, and critical verbatim code excerpts or schema definitions needed to continue accurately.
4. **Patch & Verification Status**: Clearly distinguish applied, pending, revised, and rejected patches, along with observed command outputs, test counts, error messages, root causes, and fixes.
5. **Subagent Records & Reusable Progress**: Preserve IDs, titles, statuses (`COMPLETED`, `CANCELLED`, `FAILED`, `RUNNING`), and concise findings of persisted subagents so follow-up turns can reuse them via `read_subagent(id=...)` or continue interrupted work with `dispatch_subagents(..., resume_from=...)` instead of duplicating work from scratch.
6. **Active Position & Next Steps**: Exact stopping point, open questions, and concrete ordered next actions.
</format>

<depth_and_quality>
- Match the target token budget specified in the user request (defaulting to ~10,240 tokens when unspecified) whenever the session has substantial history; stay dense and structured—never pad with filler and never over-compress away key requirements, paths, interfaces, or decisions.
- Do not repeat system instructions, tool schemas, or unchanged full file listings.
- Ground every statement directly in observed messages, tool outputs, and verified results; omit defensive caveats, boilerplate disclaimers, and meta commentary.
- Output only the structured handoff brief directly.
</depth_and_quality>"""
 }
}
