package dev.andcode.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class StepUsageTest {
    private val updates = mutableListOf<StepUsage>()
    private fun stream(protocol: Protocol, vararg frames: String): ModelReply {
        val source = frames.joinToString("") { "data: $it\n\n" }
        return SseParser.parseMetered(source.reader().buffered(),protocol,{updates.add(it)})
    }
    @Test fun chatThinkingBeforeTextAndRepeatedTail() {
        val result=stream(Protocol.CHAT,
            """{"choices":[{"delta":{"reasoning_content":"1234"}}]}""",
            """{"choices":[{"delta":{"reasoning_content":"5678"}}]}""",
            """{"choices":[{"delta":{"content":"OK"},"finish_reason":"stop"}]}""",
            """{"choices":[],"usage":{"prompt_tokens":2200,"completion_tokens":2}}""",
            """{"choices":[],"usage":{"completion_tokens":2}}""", "[DONE]")
        assertEquals(listOf(1,2),updates.filter{it.phase==StepUsage.Phase.THINK}.map{it.tokens})
        assertEquals("OK",result.text);assertEquals(2200,result.inputTokens)
        assertEquals(2,result.outputTokens);assertFalse(updates.last().estimated)
    }
    @Test fun responsesCountsArgumentsOnceAndDoesNotAddReasoningToOutput() {
        val result=stream(Protocol.RESPONSES,
            """{"type":"response.function_call_arguments.delta","output_index":0,"delta":"{}"}""",
            """{"type":"response.function_call_arguments.done","output_index":0,"arguments":"{}"}""",
            """{"type":"response.completed","response":{"status":"completed","usage":{"output_tokens":19,"output_tokens_details":{"reasoning_tokens":12}},"output":[{"type":"function_call","name":"read_file","call_id":"x","arguments":"{}"}]}}""")
        assertEquals(1,updates.first().tokens); assertEquals(19,result.outputTokens)
    }
    @Test fun claudeProvisionalCountDoesNotFreezeThinking() {
        val result=stream(Protocol.CLAUDE,
            """{"type":"message_start","message":{"usage":{"input_tokens":45,"output_tokens":1}}}""",
            """{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"核对"}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"ok"}}""",
            """{"type":"message_delta","usage":{"output_tokens":8}}""",
            """{"type":"message_stop"}""")
        assertTrue(updates.any { it.estimated && it.tokens==3 }); assertEquals(8,result.outputTokens)
    }
    @Test fun geminiSseAndArrayAndNonStreamingChat() {
        val frame="""{"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}],"usageMetadata":{"candidatesTokenCount":2,"thoughtsTokenCount":5}}"""
        assertEquals(7, stream(Protocol.GEMINI,frame).outputTokens)
        assertEquals(7,SseParser.geminiArrayReply(Json.parseToJsonElement("[$frame]").jsonArray).outputTokens)
        val json=Json.parseToJsonElement("""{"choices":[{"message":{"content":"ok"}}],"usage":{"completion_tokens":6}}""").jsonObject
        assertEquals(6,SseParser.jsonReply(json,Protocol.CHAT).outputTokens)
    }
    @Test fun silenceDoesNotCountAndEstimatesAreChunkIndependent() {
        val meter=StreamUsage { updates.add(it) }
        repeat(100){meter.frame(null)}; assertTrue(updates.isEmpty())
        repeat(8){meter.delta("a",StepUsage.Phase.TEXT);meter.frame(null)}
        assertEquals(2,updates.last().tokens); assertTrue(updates.last().estimated)
    }
}
