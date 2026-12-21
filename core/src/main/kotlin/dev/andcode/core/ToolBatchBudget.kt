package dev.andcode.core

import kotlinx.serialization.json.*

/** Reserve the envelope of every result before dividing the remaining payload. */
internal class ToolBatchBudget(policy:ContextPolicy, used:Int, calls:List<ToolCall>) {
 private val envelopes=calls.sumOf { ContextTokens.messages(listOf(Message("tool",callId=it.id))).toLong()+2 }
 private val spare=policy.requestLimit.toLong()-1-used-envelopes
 private val maxQuota=(policy.windowTokens/4).coerceIn(8192,65536).toLong()
 private val floorQuota=minOf(4096L,(policy.windowTokens/8).coerceAtLeast(1024).toLong())
 // When local estimate already exceeds requestLimit (passthrough mode), keep a small safe floor
 // instead of collapsing tool allowance to 0 and breaking read_file / read_subagent pagination.
 private val quota=if(spare<=0L) floorQuota else minOf(spare,maxQuota)
 private var remaining=quota.coerceAtLeast(0).toInt()
 private var count=calls.size
 val allowance:Int get() {
  val left=count.coerceAtLeast(1)
  val reserve=(left-1)*ToolOutput.MIN_RECEIPT_TOKENS
  if(remaining<=0) return 0
  return if(remaining>reserve) maxOf(ToolOutput.MIN_RECEIPT_TOKENS,(remaining-reserve)/left) else remaining/left
 }
 fun charge(content:String,live:String?=null,image:Boolean=false){
  val cost=maxOf(payloadCost(content),live?.let(::payloadCost)?:0)+if(image)2048 else 0
  remaining=(remaining-cost).coerceAtLeast(0)
  count--
 }
 companion object {
  // JSON escaping of newlines, quotes and controls is part of the next request.
  fun payloadCost(content:String)=ContextTokens.text(JsonPrimitive(content).toString())
 }
}
