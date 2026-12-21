package dev.andcode.core

import kotlinx.serialization.json.*

object ReasoningEffort {
 val values=listOf("high","xhigh","max","ultra")
 val optionalValues=listOf("none","low","medium","high","xhigh","max")
 val allValues=listOf("none","low","medium","high","xhigh","max","ultra")
 const val ULTRA_POLICY="""[AndCode ultra delegation policy]
Use max reasoning. For multi-part investigations, proactively decompose independent branches into parallel read-only subagents via dispatch_subagents (up to 12 run concurrently) with wait_mode="any". Always check persisted subagent records first (`read_subagent` / `resume_from`) instead of duplicating prior work. Synthesize results as each worker completes, immediately dispatch follow-up or resumed tasks to fill freed slots, and cross-check findings before proposing the smallest coherent patch and its tests. Do not fabricate child results; ordinary short questions do not require delegation.
[/AndCode ultra delegation policy]"""
 fun apiValue(value:String)=when(value) {
  "ultra" -> "max"
  "none" -> ""
  else -> value
 }
 fun label(value:String):String = when(value) {
  "" -> "默认"
  "none" -> "关闭"
  else -> value
 }
 fun system(value:String,builtIn:String,tools:JsonArray):String {
  val delegates=tools.any{it.jsonObject["function"]?.jsonObject?.get("name")?.jsonPrimitive?.content=="dispatch_subagents"}
  return if(value=="ultra"&&delegates&&!builtIn.contains("[AndCode ultra delegation policy]"))"$builtIn\n\n$ULTRA_POLICY" else builtIn
 }

 fun validate(value:String){require(value.isEmpty() || value in allValues){"思考强度须为 none、low、medium、high、xhigh、max 或 ultra"}}
}
object ModelCatalog {
 fun normalize(ids:List<String>):List<String> {
  val result=ids.map{it.trim()}.filter{it.isNotEmpty()}.distinct()
  require(result.size<=300){"一个 API 最多保存 300 个模型"}
  require(result.all{it.length<=256 && it.none{c->c.isWhitespace() || c.isISOControl()}}){"模型 ID 不能包含空白或控制字符，长度最多 256"}
  return result
 }
 fun decode(json:String,legacy:String):List<String> {
  val ids=runCatching{Json.parseToJsonElement(json).jsonArray.map{it.jsonPrimitive.content}}.getOrDefault(emptyList())
  return normalize(listOf(legacy)+ids)
 }
 fun encode(ids:List<String>)=JsonArray(normalize(ids).map{JsonPrimitive(it)}).toString()
}
