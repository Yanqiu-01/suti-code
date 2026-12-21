package dev.andcode.core

import kotlinx.serialization.json.*

/** Bound the model's copy after escaping and redaction. Keep complete records in local events. */
internal object ToolOutput {
 const val MAX_CHARS=48000
 internal const val MIN_TRUNCATED_RECEIPT="{\"truncated\":true,\"note\":\"本批工具回传预算已耗尽，请分页或分批读取\"}"
 internal const val MIN_ERROR_TRUNCATED_RECEIPT="{\"truncated\":true,\"error\":true,\"note\":\"本批工具回传预算已耗尽，请分页或分批读取\"}"
 internal val MIN_RECEIPT_TOKENS by lazy { maxOf(ToolBatchBudget.payloadCost(MIN_TRUNCATED_RECEIPT), ToolBatchBudget.payloadCost(MIN_ERROR_TRUNCATED_RECEIPT)) }
 private val structured=setOf("run_command","web_search","list_files","glob","find_files","workspace_info",
  "propose_patches","update_goal_plan","update_plan","dispatch_subagents","wait_subagents","read_subagent","read_patch")
 private const val FAILURE="工具失败："

 const val READ_FILE_MAX_CHARS=160000

 fun forModel(tool:String,clean:String,args:JsonObject?,tokens:Int=Int.MAX_VALUE):String {
  var limit=if(tool=="read_file") READ_FILE_MAX_CHARS else MAX_CHARS
  // Re-render structured pages at a smaller character budget, then verify actual wire cost.
  while(limit>0){
   val page=render(tool,clean,args,limit) ?: break
   val cost=ToolBatchBudget.payloadCost(page)
   if(cost<=tokens)return page
   limit=minOf(limit-1,(page.length.toLong()*tokens/cost).toInt())
  }
  val obj=if(tool in structured)runCatching{Json.parseToJsonElement(clean).jsonObject}.getOrNull() else null
  val receipt=buildJsonObject{
   put("truncated",true)
   if(clean.startsWith(FAILURE))put("error",true)
   for(key in listOf("status","state","exit_code","patch_id","id","completed_count","stopped_count","failed_count","running_count","persisted_count"))obj?.get(key)?.let{put(key,it)}
   if(tool in setOf("dispatch_subagents","wait_subagents"))obj?.get("results")?.let{if(it is JsonArray){
    put("results_count",it.size)
    put("result_ids",buildJsonArray{it.forEach{item->(item as? JsonObject)?.text("id")?.takeIf(String::isNotBlank)?.let{id->add(JsonPrimitive(id))}}})
   }}
   if(tool in setOf("read_patch","read_subagent"))put("next_offset",args?.get("offset")?:JsonPrimitive(0))
   put("note",if(tool in setOf("dispatch_subagents","wait_subagents"))"本批回传额度有限，完整子组报告已持久化保存；请使用 read_subagent(id=...) 按 ID 读取任意子组的完整结果，进度未丢失" else "本批回传额度有限，完整内容已保留在本地记录；可按需聚焦读取")
  }.toString()
  val minimal=if(clean.startsWith(FAILURE)) MIN_ERROR_TRUNCATED_RECEIPT else MIN_TRUNCATED_RECEIPT
  return listOf(receipt,minimal).firstOrNull{ToolBatchBudget.payloadCost(it)<=tokens} ?: minimal
 }
 private fun render(tool:String,clean:String,args:JsonObject?,limit:Int):String? {
  if(clean.length<=limit)return clean
  if(tool=="read_file" && !clean.startsWith(FAILURE))return null // preserve the source cursor
  val marker="\n[节选，详见本地记录]"
  fun excerpt()=if(limit>marker.length)clean.wholePrefix(limit-marker.length)+marker else null
  if(tool !in structured)return excerpt()
  val prefix=if(clean.startsWith(FAILURE))FAILURE else ""
  val raw=clean.removePrefix(prefix)
  if(!raw.startsWith('{'))return excerpt()
  val data=runCatching{Json.parseToJsonElement(raw).jsonObject}.getOrNull()
   ?:return "${FAILURE}工具返回的结构化结果无法解析，详见本地记录"
  val budget=limit-prefix.length
  if(budget<2)return null
  val obj=data.with("truncated",JsonPrimitive(true))
  val page=when(tool){
   "run_command"->command(obj,budget)
   "web_search"->web(obj,budget)
   "propose_patches"->obj.with("patches",JsonArray(obj.array("patches").mapIndexed{i,item->
    buildJsonObject{put("change_number",i+1);put("patch_id",item.jsonObject.text("patch_id"))}
   })).toString()
   "update_goal_plan","update_plan"->shortenRows(obj,"steps","evidence",budget)
   "dispatch_subagents","wait_subagents"->fit(budget,budget){n->obj.with("results",JsonArray(obj.array("results").map{item->
    val row=item.jsonObject;val result=row.obj("result");val text=result.text("text")
    if(text.length<=n)row else row.with(
     "result",
     result.with("text",JsonPrimitive(excerptHeadTail(text,n)))
      .with("truncated",JsonPrimitive(true))
      .with("original_chars",JsonPrimitive(result["original_chars"]?.jsonPrimitive?.intOrNull?:text.length)),
    )
   }))}
   "list_files","glob","find_files"->listing(obj,args?.get("offset")?.jsonPrimitive?.intOrNull?:0,budget)
   "workspace_info"->JsonObject(obj-filteredInfo).toString()
   else->null
  }
  return if(page!=null && page.length<=budget)prefix+page else null
 }

 private val filteredInfo=setOf("visible_root_entries","project_name","copy_status")
 private fun JsonObject.with(name:String,value:JsonElement)=JsonObject(this+(name to value))

 /** Keep both the opening conclusion and the closing evidence/summary when truncating long reports. */
 internal fun excerptHeadTail(text:String,limit:Int):String {
  if(limit<=0)return ""
  if(text.length<=limit)return text
  val omitted=(text.length-limit).coerceAtLeast(1)
  val marker="\n…[已省略约 $omitted 字符，完整内容见本地子组面板]…\n"
  if(limit<=marker.length+32)return text.wholePrefix(limit)
  val body=limit-marker.length
  val head=(body*65)/100
  val tail=body-head
  return text.wholePrefix(head)+marker+text.wholeSuffix(tail)
 }

 // Search the encoded size, including any escaping, instead of cutting a JSON string.
 private inline fun fit(max:Int,budget:Int,render:(Int)->JsonObject):String? {
  var low=0;var high=max;var best:String?=null
  while(low<=high){
   val mid=low+(high-low)/2;val text=render(mid).toString()
   if(text.length<=budget){best=text;low=mid+1}else high=mid-1
  }
  return best
 }
 private fun command(obj:JsonObject,budget:Int):String? {
  val output=obj.text("output")
  val head=JsonObject(obj-"output")
  fun withTail(base:JsonObject)=fit(minOf(budget,output.length),budget){n->base.with("output",JsonPrimitive(output.wholeSuffix(n)))}
  withTail(head)?.let{return it}
  // An artifact path is an identifier. Drop whole records, never forge a partial path.
  val artifacts=head.array("artifacts")
  val small=JsonObject(head-"artifacts").with("artifact_count",JsonPrimitive(artifacts.size))
  val selected=fit(artifacts.size,budget/2){n->small.with("artifacts",JsonArray(artifacts.take(n)))}
  return withTail(if(selected==null)small else Json.parseToJsonElement(selected).jsonObject)
 }
 private fun shortenRows(obj:JsonObject,rows:String,field:String,budget:Int):String? {
  val list=obj.array(rows)
  return fit(list.maxOfOrNull{it.jsonObject.text(field).length}?:0,budget){n->
   obj.with(rows,JsonArray(list.map{item->val row=item.jsonObject;row.with(field,JsonPrimitive(row.text(field).wholePrefix(n)))}))
  }
 }
 private fun web(obj:JsonObject,budget:Int):String? {
  shortenRows(obj,"results","snippet",budget)?.let{return it}
  val rows=obj.array("results")
  val header=JsonObject(obj-"results").with("result_count",JsonPrimitive(rows.size))
  val kept=mutableListOf<JsonElement>()
  for(row in rows){
   val next=row.jsonObject.with("snippet",JsonPrimitive(""))
   if(header.with("results",JsonArray(kept+next)).toString().length<=budget)kept+=next
  }
  return header.with("results",JsonArray(kept)).toString()
 }
 private fun listing(obj:JsonObject,offset:Int,budget:Int):String? {
  val items=obj.array("items")
  if(items.isNotEmpty()) {
   val head=JsonObject(obj-"items")
   return fit(items.size,budget){n->
    if(n==0)JsonObject(emptyMap()) else head.with("items",JsonArray(items.take(n)))
     .with("next_offset",JsonPrimitive(offset.toLong()+n)).with("returned_count",JsonPrimitive(n))
   }?.takeUnless{it=="{}"}
  }
  val paths=obj.array("paths")
  var header=JsonObject(obj-setOf("paths","pattern","directory","detail"))
  if("scan" in obj)header=header.with("scan",JsonObject(obj.obj("scan")-"issues"))
  if(paths.isEmpty())return header.with("paths",paths).toString()
  val all=header.with("paths",paths).toString()
  if(all.length<=budget)return all
  // Recalculate the cursor from the paths actually returned, not the pre-redaction page.
  return fit(paths.size-1,budget){n->
   if(n==0)JsonObject(emptyMap()) else header.with("paths",JsonArray(paths.take(n)))
    .with("has_more",JsonPrimitive(true)).with("next_offset",JsonPrimitive(offset.toLong()+n))
    .with("returned_count",JsonPrimitive(n))
  }?.takeUnless{it=="{}"}
 }
}
