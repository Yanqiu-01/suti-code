package dev.andcode.workbench

import dev.andcode.core.ContextTokens
import dev.andcode.core.Urls
import dev.andcode.core.parseMessages
import java.util.Locale
import kotlin.math.roundToInt

internal data class ContextMeter(val used:Int,val capacity:Int,val source:String){
 val fraction get()=(used.toFloat()/capacity).coerceIn(0f,1f)
 val remaining get()=(capacity-used).coerceAtLeast(0)
 val percent get()=when{
  used in 1 until capacity && usagePercent(used,capacity)==0L->"<1%"
  else->"${usagePercent(used,capacity)}%"
 }
}
internal fun WorkbenchUi.contextMeter():ContextMeter = meterDetails().first
internal fun WorkbenchUi.contextAnchor():dev.andcode.core.ContextBudget? = meterDetails().second
private fun WorkbenchUi.meterDetails():Pair<ContextMeter,dev.andcode.core.ContextBudget?> {
 val live=currentLastContextBudget
 val routeGroup=currentRouteGroup
 val previousModel=task!=null && (task.profileId!=profileId || (routeGroup==null && task.model!=modelId))
 val profile=effectiveProfileFor(profileId)
 val effortNow=effectiveReasoningEffort(profileId).ifBlank{"high"}
 val differentConfig=(contextTokensExact || savedBudget != null) && !previousModel && task!=null && profile!=null && routeGroup==null && (
  task.protocol!=profile.protocol || task.reasoningEffort.ifBlank{"high"}!=effortNow ||
  (task.baseUrl.isNotBlank() && runCatching{Urls.base(profile.baseUrl,dev.andcode.core.Protocol.valueOf(profile.protocol)).toString()}.getOrNull()!=task.baseUrl))
 // Never let an uncalibrated local guess clobber a verified provider usage figure for the same model/config.
 val saved = savedBudget?.takeIf { task != null && !previousModel && !differentConfig }
 val budget = when {
  live?.submitting == true -> live
  differentConfig || previousModel -> null
  live?.calibrated == true -> live
  saved != null -> saved
  contextTokensExact -> null
  else -> live
 }
 // An old provider measurement is not the cost of the newly selected model.
 // Legacy histories without a local count can still show the original report, explicitly labelled.
 val useLocal = differentConfig || (previousModel && (historyTokens != null || !contextTokensExact || pendingEstimate != null))
 val local = ((historyTokens ?: 1).toLong() + contextOverhead).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
 val base = budget?.decisionTokens ?: if (useLocal) local else contextTokens
 val source = when {
  budget != null -> budget.label
  useLocal || !contextTokensExact -> "本地估算"
  previousModel -> "上次请求 · 原模型"
  else -> "上次请求 · 服务端"
 }
 val extra = pendingEstimate?.first ?: 0
 val label = if (pendingEstimate == null) source else
  "发送前估算${pendingEstimate.second} · $source ${shortTokens(base)} + 待发送 ${shortTokens(extra)}"
 return ContextMeter((base.toLong()+extra).coerceIn(0L,Int.MAX_VALUE.toLong()).toInt(),contextPolicy.windowTokens,label) to budget
}
// Keep the exact preview during the short interval between clearing a draft and receiving
// the agent's first budget. It is replaced, never added to the live request.
internal fun WorkbenchUi.submissionBudget(): dev.andcode.core.ContextBudget? {
 val extra = pendingEstimate?.first?.takeIf { it > 0 } ?: return null
 val preview = contextMeter().used
 val local = ((historyTokens ?: 1).toLong()+contextOverhead+extra).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
 return dev.andcode.core.ContextBudget(local,preview,submitting=true)
}
internal fun shortTokens(n:Int):String {
 if(n<1000)return n.toString()
 val (divisor,suffix)=if(n>=1_000_000)1_000_000.0 to "M" else 1000.0 to "K"
 return String.format(Locale.ROOT,"%.1f",n/divisor).removeSuffix(".0")+suffix
}
internal data class ToolUsage(val name:String,val count:Int,val tokens:Int)
internal data class ContextPart(val label:String,val tokens:Int,val index:Int,val ranking:List<ToolUsage> = emptyList())
internal fun contextParts(raw:String,system:String,overhead:Int):List<ContextPart>{
 val messages=parseMessages(raw)
 val (results,dialogue)=messages.partition{it.role=="tool"}
 val byTool=linkedMapOf<String,MutableList<dev.andcode.core.Message>>()
 var calls=emptyMap<String,String>()
 for(m in messages)when(m.role){
  "assistant"->calls=m.calls.associate{it.id to it.name}
  "user"->calls=emptyMap()
  "tool"->byTool.getOrPut(calls[m.callId]?:"其他"){mutableListOf()}+=m
 }
 val ranking=byTool.map{(name,rows)->ToolUsage(name,rows.size,ContextTokens.messages(rows))}.sortedByDescending{it.tokens}
 val base=ContextTokens.text(system)
 return listOf(ContextPart("系统",base,0),ContextPart("工具定义",(overhead-base).coerceAtLeast(0),1),
  ContextPart("对话与引用",if(dialogue.isEmpty())0 else ContextTokens.messages(dialogue),2),
  ContextPart("工具结果",if(results.isEmpty())0 else ContextTokens.messages(results),3,ranking)).filter{it.tokens>0}
}
// The total follows the meter. The local breakdown determines the relative mix only.
internal fun contextGrid(parts:List<ContextPart>,meter:ContextMeter):List<Int>{
 val count=(meter.fraction*400).roundToInt()
 val total=parts.sumOf{it.tokens.toLong()}
 if(total==0L)return List(400){if(it<count)4 else -1}
 var cumulative=0L
 return buildList {
  for(part in parts){
   cumulative+=part.tokens
   val end=(cumulative.toDouble()/total*count).roundToInt()
   while(size<end)add(part.index)
  }
  while(size<400)add(-1)
 }
}
