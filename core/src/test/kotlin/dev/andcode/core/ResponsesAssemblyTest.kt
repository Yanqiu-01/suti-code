package dev.andcode.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ResponsesAssemblyTest {
    private fun read(vararg frames:String, protocol:Protocol=Protocol.RESPONSES) = SseParser.parse(
        frames.joinToString("") { "data: $it\n\n" }.reader().buffered(),protocol)
    private val start = """{"type":"response.output_item.added","output_index":1,"item":{"type":"function_call","id":"fc","call_id":"c","name":"read_file","status":"in_progress"}}"""
    private val args = """{"type":"response.function_call_arguments.delta","item_id":"fc","delta":"{\"path\":\"x\"}"}"""
    private val end = """{"type":"response.completed","response":{"status":"completed"}}"""
    @Test fun missingIndexCanUseUnambiguousItemIdButDeltaAloneIsInsufficient() {
        val done = """{"type":"response.function_call_arguments.done","item_id":"fc","arguments":"{\"path\":\"x\"}"}"""
        val reply = read(start,args,done,end)
        assertEquals(ToolCall("c","read_file","""{"path":"x"}"""),reply.calls.single())
        assertThrows(Exception::class.java) { read(start,args,end) }
        assertThrows(Exception::class.java) { read(start,args,done) }
    }
    @Test fun conflictLatchKeepsDrainingTextAndPreservesEarlierBody() {
        fun obj(raw: String) = Json.parseToJsonElement(raw).jsonObject
        val stream = ResponsesStream()
        stream.accept(obj("""{"type":"response.output_item.done","output_index":2,"item":{"type":"message","role":"assistant","content":[{"type":"output_text","text":"先前"}]}}"""), false)
        stream.accept(obj("""{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","id":"a","call_id":"a-call","name":"read_file","arguments":"{}"}}"""), false)
        stream.accept(obj("""{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","id":"b","call_id":"b-call","name":"read_file","arguments":"{}"}}"""), false)
        stream.accept(obj("""{"type":"response.output_item.done","output_index":3,"item":{"type":"message","role":"assistant","content":[{"type":"output_text","text":"后续"}]}}"""), false)
        assertThrows(ToolCallConflict::class.java) { stream.checkConflict() }
        val final = obj("""{"output":[{"output_index":3,"type":"message","role":"assistant","content":[{"type":"output_text","text":"后续"}]}]}""")
        assertEquals("先前后续", stream.textOnConflict(final) { value ->
            value?.jsonArray?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.content.orEmpty() }.orEmpty()
        })
    }

    @Test fun explicitDoneBridgesSeparateHeaderAndArgumentsOnly() {
        val header = start.replace("\"id\":\"fc\",", "")
        val done = """{"type":"response.output_item.done","output_index":1,"item":{"type":"function_call","id":"fc","call_id":"c","name":"read_file","arguments":"{\"path\":\"x\"}"}}"""
        assertEquals(ToolCall("c","read_file","""{"path":"x"}"""),read(header,args,done,end).calls.single())
        val cross = args.replace("\"item_id\"", "\"output_index\":2,\"item_id\"")
        assertThrows(ToolCallConflict::class.java) { read(header,cross,done,end) }
    }
    @Test fun blankFinalArgumentsDoNotOverwriteDoneItem() {
        val done = """{"type":"response.output_item.done","output_index":1,"item":{"type":"function_call","id":"fc","call_id":"c","name":"read_file","arguments":"{\"path\":\"x\"}"}}"""
        val response = """{"type":"response.completed","response":{"status":"completed","output":[{"type":"function_call","id":"fc","call_id":"c","name":"read_file","arguments":""}]}}"""
        assertEquals("""{"path":"x"}""",read(start,args,done,response).calls.single().arguments)
        assertThrows(Exception::class.java) { read(start,args,done,response.replace("\"c\"","\"other\"")) }
    }
    @Test fun repeatedRepresentationsAreMergedButRepeatedParagraphsAreKept() {
        val item = """{"type":"message","content":[{"type":"output_text","text":"正文"}]}"""
        val first = """{"type":"response.output_item.done","output_index":0,"item":$item}"""
        val full = """{"type":"message","id":"id1","role":"assistant","content":[{"type":"output_text","text":"正文","annotations":[]}]}"""
        val done = """{"type":"response.completed","response":{"status":"completed","output":[$full]}}"""
        assertEquals("正文",read(first,done).text)
        assertEquals("正文正文",read(first,done.replace(full,"$full,$item")).text)
    }
    @Test fun conflictingFinalPositionAndLateArgumentsFailClosed() {
        val done = """{"type":"response.function_call_arguments.done","item_id":"fc","arguments":"{}"}"""
        val conflict = """{"type":"response.completed","response":{"output":[{"type":"function_call","output_index":0,"id":"fc","call_id":"c","name":"read_file","arguments":"{}"}]}}"""
        assertThrows(Exception::class.java) { read(start,done,conflict) }
        assertThrows(Exception::class.java) { read(start,done,args,end) }
    }
    @Test fun sameTextInDifferentExplicitSlotsIsNotADuplicate() {
        val item = """{"type":"message","content":[{"type":"output_text","text":"x"}]}"""
        val first = """{"type":"response.output_item.done","output_index":0,"item":$item}"""
        val second = """{"type":"response.completed","response":{"output":[{"output_index":1,${item.drop(1)}]}}"""
        assertEquals("xx", read(first,second).text)
        assertEquals("x", read(first,first,end).text)
    }
    @Test fun mixedBrokenHistoryKeepsBothPlainTextAndTools() {
        fun raw(s:String)=Json.parseToJsonElement(s).jsonObject
        val bad = raw("""{"type":"message","content":[{"type":"output_text"}]}""")
        val opaque = raw("""{"type":"reasoning","encrypted_content":"ok","summary":[{"type":"summary_text"}],"content":[{"type":"reasoning_text"}]}""")
        val m = Message("assistant","说明",listOf(ToolCall("call","list_files","{}")),items=listOf(bad,opaque))
        val cfg = ApiConfig("a","test","https://example.test/v1","gpt",Protocol.RESPONSES,"")
        val input = ApiClient.payload(cfg,listOf(m),"system",JsonArray(emptyList())).array("input")
        assertEquals(3,input.size)
        assertEquals("ok",input[0].jsonObject.text("encrypted_content"))
        assertFalse("content" in input[0].jsonObject)
        assertTrue(input[0].jsonObject.array("summary").isEmpty())
        assertEquals("说明",input[1].jsonObject.text("content"))
        assertEquals("call",input[2].jsonObject.text("call_id"))
    }
    @Test fun distinctChatCallsWithoutIndicesAreNotConcatenated() {
        fun chunk(id:String)="""{"choices":[{"delta":{"tool_calls":[{"id":"$id","function":{"name":"list_files","arguments":"{}"}}]}}]}"""
        val reply = read(chunk("first"),chunk("second"),"[DONE]",protocol=Protocol.CHAT)
        assertEquals(listOf("first","second"),reply.calls.map { it.id })
    }
}
