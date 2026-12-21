package dev.andcode.core

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import com.sun.net.httpserver.HttpServer

class ApiContractTest {
 @Test fun chatStreamingRequestsProviderInputUsage(){
  val config=ApiConfig("id","test","https://api.example.com/v1","model",Protocol.CHAT,"key")
  val options=ApiClient.payload(config,listOf(Message("user","hi")),"system",JsonArray(emptyList())).obj("stream_options")
  assertTrue(options["include_usage"]!!.jsonPrimitive.boolean)
 }
 @Test fun baseUrlPrefixAndProtocolAreCombinedExactlyOnce(){
  assertEquals("https://api.example.com/proxy/v1/chat/completions",Urls.endpoint("https://api.example.com/proxy/v1/",Protocol.CHAT).toString())
  assertEquals("https://api.example.com/prefix/v2/responses",Urls.endpoint("https://api.example.com/prefix/v2/responses",Protocol.RESPONSES).toString())
  assertEquals("https://api.example.com/v1/models",Urls.models("https://api.example.com/v1/chat/completions").toString())
 }
 @Test fun urlValidationRejectsQueriesCredentialsFragmentsAndPlainHttp(){
  listOf("","https://user:pass@example.com/v1","https://api.example.com/v1?token=x","https://api.example.com/v1#fragment","http://api.example.com/v1").forEach { assertThrows(Exception::class.java){Urls.base(it)} }
  assertTrue(Urls.endpoint("http://127.0.0.1:1234/v1",Protocol.CHAT).toString().contains("127.0.0.1"))
 }
 @Test fun streamToolCallsAssembleAcrossSseFramesAndIgnoreEventMetadata(){
  fun frame(name:String,args:String,id:String="")=buildJsonObject {
   put("choices",buildJsonArray { add(buildJsonObject {
    put("delta",buildJsonObject { put("tool_calls",buildJsonArray { add(buildJsonObject {
     put("index",0);if(id.isNotEmpty())put("id",id)
     put("function",buildJsonObject {put("name",name);put("arguments",args)})
    }) }) })
   }) })
  }.toString()
  val stream="event: message\nid: 1\ndata: "+frame("read_","{\"path\":\"src/","call-a")+"\n\n"+
   "data: "+frame("file","Main.kt\"}")+"\n\ndata: [DONE]\n\n"
  val reply=SseParser.parse(stream.byteInputStream().bufferedReader(),Protocol.CHAT)
  assertEquals("read_file",reply.calls.single().name);assertEquals("call-a",reply.calls.single().id);assertEquals("{\"path\":\"src/Main.kt\"}",reply.calls.single().arguments)
 }
 @Test fun responsesCompressionRetriesPartialStreamAfterUpstreamResponseFailed():Unit=runBlocking {
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0);var requests=0
  server.createContext("/v1/responses"){exchange->
   exchange.requestBody.use{it.readBytes()};exchange.responseHeaders.add("Content-Type","text/event-stream");exchange.sendResponseHeaders(200,0)
   val frames=if(requests++==0) listOf(
    """{"type":"response.output_text.delta","delta":"partial"}""",
    """{"type":"response.failed","response":{"status":"failed","error":{"code":"upstream_error","message":"Upstream request failed"}}}""",
   ) else listOf(
    """{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"complete summary"}]}]}}""",
   )
   val body=frames.joinToString(""){frame->"data: $frame\n\n"}
   exchange.responseBody.use{it.write(body.toByteArray())}
  };server.start()
  try{
   val config=ApiConfig("id","test","http://127.0.0.1:${server.address.port}/v1","mock",Protocol.RESPONSES,"fake-key")
   val api=ApiClient(retryPolicy=RetryPolicy(maxAttempts=2,baseDelayMillis=0,maxDelayMillis=0,maxWaitMillis=1000))
   val reply=api.replyWithScreen(config,listOf(Message("user","history slice")),"summary",JsonArray(emptyList()),{},null,retryOnPartial=true){}
   assertEquals("complete summary",reply.text);assertEquals(2,requests)
  }finally{server.stop(0)}
 }
 @Test fun responsesStreamPreservesReasoningAndFunctionCallItems(){
  val json="""{"type":"response.completed","response":{"status":"completed","output":[{"type":"reasoning","encrypted_content":"opaque"},{"type":"function_call","call_id":"c1","name":"read_file","arguments":"{\"path\":\"main.kt\"}"}]}}"""
  val reply=SseParser.parse(("data: $json\n\n").byteInputStream().bufferedReader(),Protocol.RESPONSES)
  assertEquals(1,reply.calls.size);assertEquals(2,reply.items.size)
  val config=ApiConfig("id","test","https://api.test/proxy/v1","model",Protocol.RESPONSES,"key")
  val body=ApiClient.payload(config,listOf(Message("user","inspect"),Message("assistant",reply.text,reply.calls,items=reply.items),Message("tool","contents",callId="c1")),"system",JsonArray(emptyList())).toString()
  assertTrue(body.contains("opaque"));assertTrue(body.contains("function_call_output"))
 }
 @Test fun responsesStreamDeduplicatesOutputItemByCallId(){
  val frames=listOf(
   """{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","call_id":"call_1","name":"read_file","arguments":"{\"path\":\"a.kt\"}","status":"completed"}}""",
   """{"type":"response.completed","response":{"status":"completed","output":[{"type":"function_call","id":"fc_1","call_id":"call_1","name":"read_file","arguments":"{\"path\":\"a.kt\"}","status":"completed"}]}}""",
  ).joinToString(""){"data: $it\n\n"}
  val reply=SseParser.parse(frames.byteInputStream().bufferedReader(),Protocol.RESPONSES)
  assertEquals(1,reply.calls.size)
  assertEquals("call_1",reply.calls.single().id)
 }
 @Test fun chatStreamRetainsCallIdsAndAvoidsDuplicateFunctionNameChunks(){
  val frames=listOf(
   """{"choices":[{"delta":{"tool_calls":[{"id":"call-one","function":{"name":"read_","arguments":"{\"q\":"}}]}}]}""",
   """{"choices":[{"delta":{"tool_calls":[{"id":"","function":{"name":"read_file","arguments":"{\"q\":"}}]}}]}""",
   """{"choices":[{"delta":{"tool_calls":[{"id":"","function":{"name":"","arguments":"\"x\"}"}}]}}]}""",
   """{"choices":[{"finish_reason":"tool_calls","delta":{}}]}""",
   "[DONE]",
  ).joinToString(""){ "data: $it\n\n" }
  val reply=SseParser.parse(frames.byteInputStream().bufferedReader(),Protocol.CHAT)
  assertEquals("call-one",reply.calls.single().id)
  assertEquals("read_file",reply.calls.single().name)
  assertEquals("""{"q":"x"}""",reply.calls.single().arguments)
 }
 @Test fun claudeMissingBlockIndicesKeepParallelToolsSeparate(){
  val frames=listOf(
   """{"type":"content_block_start","content_block":{"type":"tool_use","id":"one","name":"read_file","input":{}}}""",
   """{"type":"content_block_start","content_block":{"type":"tool_use","id":"two","name":"list_files","input":{}}}""",
   """{"type":"content_block_delta","delta":{"type":"input_json_delta","partial_json":"{\"path\":\"b\"}"}}""",
   """{"type":"content_block_stop"}""",
   """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
   """{"type":"message_stop"}""",
  ).joinToString(""){ "data: $it\n\n" }
  val reply=SseParser.parse(frames.byteInputStream().bufferedReader(),Protocol.CLAUDE)
  assertEquals(listOf("one","two"),reply.calls.map{it.id})
  assertEquals("{}",reply.calls.first().arguments)
  assertEquals("""{"path":"b"}""",reply.calls.last().arguments)
 }
 @Test fun geminiParsesSerializedFunctionArgs(){
  val raw="""{"candidates":[{"content":{"parts":[{"functionCall":{"id":"c1","name":"read_file","args":"{\"path\":\"Main.kt\"}"}}]},"finishReason":"STOP"}]}"""
  val reply=SseParser.geminiArrayReply(buildJsonArray { add(Json.parseToJsonElement(raw)) })
  assertEquals("""{"path":"Main.kt"}""",reply.calls.single().arguments)
 }
 @Test fun incompleteStreamRejectsToolCalls(){
  val partial="data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"x\",\"function\":{\"name\":\"read_file\",\"arguments\":\"{}\"}}]}}]}\n\n"
  assertEquals(FailureKind.NETWORK,(assertThrows(ApiFailure::class.java){SseParser.parse(partial.byteInputStream().bufferedReader(),Protocol.CHAT)}).kind)
 }
 @Test fun contextLengthDetectionDistinguishesTokenLimitsFromGenericPayloadTooLarge(){
  assertTrue(ApiClient.isContextLengthFailure(400,"context_length_exceeded"))
  assertTrue(ApiClient.isContextLengthFailure(413,"maximum context length exceeded"))
  assertFalse(ApiClient.isContextLengthFailure(413,"request entity too large"))
 }
 @Test fun connectionErrorsAreClassifiedForSettingsUi(){
  assertEquals(FailureKind.AUTH,classifyFailure(401,"bad key"));assertEquals(FailureKind.AUTH,classifyFailure(403,"forbidden"));assertEquals(FailureKind.MODEL,classifyFailure(400,"model not found"));assertEquals(FailureKind.ADDRESS,classifyFailure(404,"route not found"));assertEquals(FailureKind.PROTOCOL,classifyFailure(422,"invalid request"));assertEquals(FailureKind.RATE_LIMIT,classifyFailure(429,"slow down"))
 }
 @Test fun cancellingCoroutineCancelsUnderlyingOkHttpStream()=runBlocking {
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0);val accepted=CountDownLatch(1)
  server.createContext("/v1/chat/completions"){exchange->
   exchange.requestBody.use { it.readBytes() };exchange.responseHeaders.add("Content-Type","text/event-stream");exchange.sendResponseHeaders(200,0);accepted.countDown()
   try {while(!Thread.currentThread().isInterrupted){exchange.responseBody.write("data: {\"choices\":[{\"delta\":{\"content\":\"x\"}}]}\n\n".toByteArray());exchange.responseBody.flush();Thread.sleep(20)}}catch(_:Exception){}finally{runCatching{exchange.close()}}
  };server.start()
  try {
   val config=ApiConfig("id","test","http://127.0.0.1:${server.address.port}/v1","mock",Protocol.CHAT,"fake-key")
   val job=launch(Dispatchers.IO){ApiClient().reply(config,listOf(Message("user","stop")),"system",Agent.tools()){} }
   assertTrue(accepted.await(3,TimeUnit.SECONDS));job.cancelAndJoin();assertTrue(job.isCancelled)
  } finally {server.stop(0)}
 }
 @Test fun claudeAndGeminiUrlsBuildExpectedEndpoints(){
  assertEquals("https://api.anthropic.com/v1/messages",Urls.endpoint("https://api.anthropic.com",Protocol.CLAUDE,"claude-sonnet-4-5").toString())
  assertEquals("https://api.anthropic.com/v1/messages",Urls.endpoint("https://api.anthropic.com/v1/messages",Protocol.CLAUDE,"claude-sonnet-4-5").toString())
  assertEquals("https://api.anthropic.com/v1/models",Urls.models("https://api.anthropic.com",Protocol.CLAUDE).toString())
  assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse",Urls.endpoint("https://generativelanguage.googleapis.com",Protocol.GEMINI,"gemini-2.5-pro").toString())
  assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse",Urls.endpoint("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent",Protocol.GEMINI,"models/gemini-2.5-pro").toString())
  assertEquals("https://generativelanguage.googleapis.com/v1beta/models",Urls.models("https://generativelanguage.googleapis.com",Protocol.GEMINI).toString())
 }
 @Test fun claudeSseAndPayloadSupportToolsAndAuthHeaders()=runBlocking {
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  var gotApiKey="";var gotVersion="";var gotPath="";var gotAuth=""
  server.createContext("/v1/messages"){exchange->
   gotApiKey=exchange.requestHeaders.getFirst("x-api-key").orEmpty()
   gotVersion=exchange.requestHeaders.getFirst("anthropic-version").orEmpty()
   gotAuth=exchange.requestHeaders.getFirst("Authorization").orEmpty()
   gotPath=exchange.requestURI.path
   exchange.requestBody.use { it.readBytes() }
   exchange.responseHeaders.add("Content-Type","text/event-stream")
   exchange.sendResponseHeaders(200,0)
   val sse=listOf(
    """{"type":"message_start","message":{"usage":{"input_tokens":120,"cache_read_input_tokens":30}}}""",
    """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
    """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Let me check"}}""",
    """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"signed-thinking"}}""",
    """{"type":"content_block_stop","index":0}""",
    """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
    """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Checking "}}""",
    """{"type":"content_block_stop","index":1}""",
    """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_1","name":"read_file","input":{}}}""",
    """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"path\":\"Main.kt\"}"}}""",
    """{"type":"content_block_stop","index":2}""",
    """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
    """{"type":"message_stop"}"""
   ).joinToString(""){"data: $it\n\n"}
   exchange.responseBody.use { it.write(sse.toByteArray()) }
  }
  server.start()
  try {
   val config=ApiConfig("id","claude","http://127.0.0.1:${server.address.port}/v1","claude-sonnet-4-5",Protocol.CLAUDE,"sk-ant-test")
   val deltas=StringBuilder()
   val reply=ApiClient().reply(config,listOf(Message("user","inspect"),Message("assistant","",listOf(ToolCall("t0","list_files","{}"))),Message("tool","a.kt",callId="t0"),Message("tool","b.kt",callId="t0")),"sys",Agent.tools()){deltas.append(it)}
   assertEquals("sk-ant-test",gotApiKey);assertEquals("Bearer sk-ant-test",gotAuth);assertEquals(ApiClient.ANTHROPIC_VERSION,gotVersion);assertEquals("/v1/messages",gotPath)
   assertEquals("Checking ",reply.text);assertEquals("Checking ",deltas.toString())
   assertEquals(150,reply.inputTokens)
   assertEquals("toolu_1",reply.calls.single().id);assertEquals("read_file",reply.calls.single().name);assertEquals("""{"path":"Main.kt"}""",reply.calls.single().arguments)
   assertTrue(reply.items.any { it.text("type")=="thinking" && it.text("signature")=="signed-thinking" })
   val payload=ApiClient.payload(config,listOf(Message("user","u1"),Message("assistant",reply.text,reply.calls,items=reply.items),Message("tool","a.kt",callId="toolu_1")),"sys",Agent.tools())
   assertTrue(payload.toString().contains("signed-thinking"))
   assertEquals("sys",payload.text("system"))
   assertEquals(3,payload.array("messages").size)
   assertEquals(1,payload.array("messages")[2].jsonObject.array("content").size)
  } finally {server.stop(0)}
 }
 @Test fun geminiSseModelsAndThoughtSignatureRoundtrip()=runBlocking {
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  var gotKey="";var gotUri=""
  server.createContext("/v1beta/models"){exchange->
   gotKey=exchange.requestHeaders.getFirst("x-goog-api-key").orEmpty()
   gotUri=exchange.requestURI.toString()
   exchange.requestBody.use { it.readBytes() }
   if(gotUri.contains(":streamGenerateContent")){
    exchange.responseHeaders.add("Content-Type","text/event-stream")
    exchange.sendResponseHeaders(200,0)
    val sse=listOf(
     """{"candidates":[{"content":{"role":"model","parts":[{"text":"Let me check.","thought":false},{"functionCall":{"id":"gc1","name":"read_file","args":{"path":"App.kt"}},"thoughtSignature":"sig-xyz"}]}}],"usageMetadata":{"promptTokenCount":210}}""",
     """{"candidates":[{"content":{"role":"model","parts":[{"text":" Done."}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":210}}"""
    ).joinToString(""){"data: $it\n\n"}
    exchange.responseBody.use { it.write(sse.toByteArray()) }
   } else {
    exchange.responseHeaders.add("Content-Type","application/json")
    exchange.sendResponseHeaders(200,0)
    val json="""{"models":[{"name":"models/gemini-2.5-pro","supportedGenerationMethods":["generateContent"]},{"name":"models/embedding-001","supportedGenerationMethods":["embedContent"]}]}"""
    exchange.responseBody.use { it.write(json.toByteArray()) }
   }
  }
  server.start()
  try {
   val config=ApiConfig("id","gemini","http://127.0.0.1:${server.address.port}","gemini-2.5-pro",Protocol.GEMINI,"AIza-test")
   val models=ApiClient().models(config)
   assertEquals(listOf("gemini-2.5-pro"),models)
   assertEquals("AIza-test",gotKey)
   val deltas=StringBuilder()
   val reply=ApiClient().reply(config,listOf(Message("user","hi")),"sys",Agent.tools()){deltas.append(it)}
   assertTrue(gotUri.contains("/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse"))
   assertEquals("Let me check. Done.",reply.text);assertEquals("Let me check. Done.",deltas.toString())
   assertEquals(210,reply.inputTokens)
   assertEquals("gc1",reply.calls.single().id);assertEquals("read_file",reply.calls.single().name)
   val nextPayload=ApiClient.payload(config,listOf(Message("user","hi"),Message("assistant",reply.text,reply.calls,items=reply.items),Message("tool","ok",callId="gc1")),"sys",Agent.tools())
   assertTrue(nextPayload.toString().contains("sig-xyz"))
   assertTrue(nextPayload.toString().contains("functionResponse"))
   assertFalse(nextPayload.array("tools").toString().contains("additionalProperties"))
  } finally {server.stop(0)}
 }
 @Test fun modelDiscoveryCapsRetriesAndRejectsHtmlOrBlankResponses()=runBlocking {
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  val mode=java.util.concurrent.atomic.AtomicReference("recover")
  val attempts=java.util.concurrent.atomic.AtomicInteger(0)
  server.createContext("/v1/models"){exchange->
   val n=attempts.incrementAndGet()
   exchange.requestBody.use { it.readBytes() }
   when(mode.get()) {
    "recover" -> if(n==1) {
     exchange.sendResponseHeaders(503,0);exchange.responseBody.use { it.write("busy".toByteArray()) }
    } else {
     exchange.responseHeaders.add("Content-Type","application/json")
     exchange.sendResponseHeaders(200,0)
     exchange.responseBody.use { it.write("""{"data":[{"id":"gpt-5"},{"id":"bad model"}]}""".toByteArray()) }
    }
    "always503" -> {
     exchange.sendResponseHeaders(503,0);exchange.responseBody.use { it.write("down".toByteArray()) }
    }
    "html" -> {
     exchange.responseHeaders.add("Content-Type","text/html")
     exchange.sendResponseHeaders(200,0)
     exchange.responseBody.use { it.write("<html><body>login</body></html>".toByteArray()) }
    }
   }
  }
  server.start()
  try {
   val client=ApiClient(retryPolicy=RetryPolicy(maxAttempts=10,unlimitedWait=true),retryDelay={})
   val config=ApiConfig("id","test","http://127.0.0.1:${server.address.port}/v1","gpt-5",Protocol.CHAT,"sk-test")
   val retries=mutableListOf<RetryNotice>()
   val recovered=client.models(config){retries+=it}
   assertEquals(listOf("gpt-5"),recovered)
   assertEquals(2,attempts.get())
   assertEquals(1,retries.size)

   attempts.set(0);mode.set("always503")
   val failed=runCatching{client.models(config)}.exceptionOrNull()
   assertTrue(failed is ApiFailure)
   assertEquals(2,attempts.get())

   attempts.set(0);mode.set("html")
   val htmlError=runCatching{client.models(config)}.exceptionOrNull()
   assertTrue(htmlError?.message.orEmpty(),htmlError?.message.orEmpty().contains("网页"))
   assertEquals(1,attempts.get())
  } finally {server.stop(0)}
 }
}
