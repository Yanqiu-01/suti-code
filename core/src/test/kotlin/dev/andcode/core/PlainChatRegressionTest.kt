package dev.andcode.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PlainChatRegressionTest {
 private fun parse(protocol:Protocol,vararg frames:String):ModelReply=SseParser.parse(frames.joinToString(""){"data: $it\n\n"}.reader().buffered(),protocol)
 @Test fun ordinaryChatJsonNeedsNoTools(){
  val reply=SseParser.jsonReply(Json.parseToJsonElement("""{"choices":[{"finish_reason":"stop","message":{"content":"你好"}}]}""").jsonObject,Protocol.CHAT)
  assertEquals("你好",reply.text);assertTrue(reply.calls.isEmpty())
 }
 @Test fun chatJsonAcceptsTextContentParts(){
  val reply=SseParser.jsonReply(Json.parseToJsonElement("""{"choices":[{"message":{"content":[{"type":"text","text":"你好"},{"type":"text","text":"世界"}]}}]}""").jsonObject,Protocol.CHAT)
  assertEquals("你好世界",reply.text)
 }
 @Test fun chatStreamAcceptsTextContentPartsWithoutTools(){
  val reply=parse(Protocol.CHAT,"""{"choices":[{"delta":{"content":[{"type":"text","text":"你好"}]}}]}""","""{"choices":[{"delta":{},"finish_reason":"stop"}]}""","[DONE]")
  assertEquals("你好",reply.text);assertTrue(reply.calls.isEmpty())
 }
 @Test fun chatStreamReadsProviderPromptUsageAfterFinishChunk(){
  val reply=parse(Protocol.CHAT,"""{"choices":[{"delta":{"content":"ok"}}]}""","""{"choices":[{"delta":{},"finish_reason":"stop"}]}""","""{"choices":[],"usage":{"prompt_tokens":54906}}""","[DONE]")
  assertEquals(54906,reply.inputTokens)
 }
 @Test fun responsesStreamReadsProviderInputUsage(){
  val reply=parse(Protocol.RESPONSES,"""{"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":54906},"output":[{"type":"message","content":[{"type":"output_text","text":"ok"}]}]}}""")
  assertEquals(54906,reply.inputTokens)
 }
 @Test fun responsesCompletedCanUseAlreadyStreamedText(){
  val reply=parse(Protocol.RESPONSES,"""{"type":"response.output_text.delta","delta":"普通聊天"}""","""{"type":"response.completed","response":{"status":"completed"}}""")
  assertEquals("普通聊天",reply.text);assertTrue(reply.calls.isEmpty());assertTrue(reply.items.toString().contains("普通聊天"))
 }
 @Test fun responsesFinalTextIsNotDuplicated(){
  val reply=parse(Protocol.RESPONSES,"""{"type":"response.output_text.delta","delta":"hi"}""","""{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"hi"}]}]}}""")
  assertEquals("hi",reply.text);assertEquals(1,reply.items.size)
 }
 @Test fun completedItemCanSupplyFullToolWhenFinalOutputOmitted(){
  val reply=parse(Protocol.RESPONSES,"""{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","call_id":"c","name":"read_file","arguments":"{}","status":"completed"}}""","""{"type":"response.completed","response":{"status":"completed"}}""")
  assertEquals("c",reply.calls.single().id)
 }
 @Test fun partialToolCannotBeHiddenByCompletedText(){
  assertThrows(Exception::class.java){parse(Protocol.RESPONSES,"""{"type":"response.output_text.delta","delta":"text"}""","""{"type":"response.output_item.added","output_index":1,"item":{"type":"function_call","call_id":"c"}}""","""{"type":"response.completed","response":{"status":"completed"}}""")}
 }
 @Test fun textBeforeDisconnectStillFails(){
  for(p in Protocol.entries)assertThrows(ApiFailure::class.java){parse(p,if(p==Protocol.CHAT)"""{"choices":[{"delta":{"content":"partial"}}]}""" else """{"type":"response.output_text.delta","delta":"partial"}""")}
 }
 @Test fun textBeforeFailureOrIncompleteStillFails(){
  for(type in listOf("response.failed","response.incomplete"))assertThrows(ApiFailure::class.java){parse(Protocol.RESPONSES,"""{"type":"response.output_text.delta","delta":"partial"}""","""{"type":"$type"}""")}
 }
 @Test fun emptyReplyErrorIncludesProtocolFinishReasonAndRetryEligibility(){
  val e=assertThrows(EmptyReplyException::class.java){SseParser.jsonReply(Json.parseToJsonElement("""{"choices":[{"finish_reason":"stop","message":{"content":""}}]}""").jsonObject,Protocol.CHAT)}
  assertTrue(e.message!!.contains("空响应"))
  assertTrue(e.message!!.contains("协议=CHAT"))
  assertTrue(e.message!!.contains("结束原因=stop"))
  assertTrue(e.retryable)
 }
 @Test fun thinkingOnlyStreamExplainsWhyNoVisibleReplyArrived(){
  val e=assertThrows(EmptyReplyException::class.java){parse(Protocol.CLAUDE,
   """{"type":"message_start","message":{"usage":{"input_tokens":10}}}""",
   """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"plan"}}""",
   """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":" more"}}""",
   """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
   """{"type":"message_stop"}"""
  )}
  assertTrue(e.message!!.contains("仅收到思考内容"))
  assertTrue(e.message!!.contains("协议=CLAUDE"))
  assertTrue(e.retryable)
 }
 @Test fun incompleteFinalItemFails(){
  assertThrows(Exception::class.java){parse(Protocol.RESPONSES,"""{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","status":"incomplete","content":[{"type":"output_text","text":"partial"}]}]}}""")}
 }
}
