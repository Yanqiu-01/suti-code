package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RetryPolicyTest {
 private fun failure(after:Long?=null)=ApiFailure(FailureKind.RATE_LIMIT,"retry",429,after,true)
 @Test fun sharedRetrySessionCountsRetriesAcrossRequestsAndStopsAtWindow(){
  var now=0L
  val session=RetrySession(RetryPolicy(maxAttempts=3,maxDelayMillis=20_000,maxWaitMillis=10_000),{now})
  val first=session.next(failure(),"HTTP 503")!!
  assertEquals(1,first.failedAttempt)
  assertEquals(0L,first.waitedMillis)
  now=2_000_000_000L
  val second=session.next(failure(),"HTTP 503")!!
  assertEquals(2,second.failedAttempt)
  assertTrue(second.waitedMillis in 2_000L..2_300L)
  now=10_000_000_000L
  assertNull(session.next(failure(),"HTTP 503"))
  val exhausted=session.exhausted(failure())
  assertTrue(exhausted.message.orEmpty().contains("已自动重试 2 次"))
 }
 @Test fun exponentialWaitIsBoundedAndUnlimitedWithinTimeWindow(){
  val p=RetryPolicy()
  assertEquals(2000L,p.waitMillis(failure(),1,0,.5))
  assertEquals(4000L,p.waitMillis(failure(),2,2000,.5))
  assertEquals(8000L,p.waitMillis(failure(),3,6000,.5))
  assertEquals(16000L,p.waitMillis(failure(),4,14000,.5))
  assertEquals(30000L,p.waitMillis(failure(),5,30000,.5))
  assertEquals(30000L,p.waitMillis(failure(),8,60000,.5))
  assertNull(p.waitMillis(failure(),10,RetryPolicy.DEFAULT_MAX_WAIT_MILLIS,.5))
  val capped=RetryPolicy(maxAttempts=4,maxDelayMillis=20_000,maxWaitMillis=60_000)
  assertNull(capped.waitMillis(failure(),4,0,.5))
 }
 @Test fun honorsServerWaitWithoutShorteningLongCooldown(){val p=RetryPolicy(maxAttempts=4,maxDelayMillis=20_000,maxWaitMillis=60_000);assertEquals(15000L,p.waitMillis(failure(15000),1,0,.5));assertNull(p.waitMillis(failure(21000),1,0,.5));assertNull(p.waitMillis(failure(15000),1,50000,.5))}
 @Test fun jitterStaysInsideDocumentedRange(){val p=RetryPolicy();assertEquals(1700L,p.waitMillis(failure(),1,0,0.0));assertEquals(2300L,p.waitMillis(failure(),1,0,1.0))}
 @Test fun authAndForbiddenRetriesEndImmediately(){val p=RetryPolicy();assertNull(p.waitMillis(ApiFailure(FailureKind.AUTH,"auth"),1,0));assertNull(p.waitMillis(ApiFailure(FailureKind.NETWORK,"no",retryable=true,retryForbidden=true),1,0))}
 @Test fun retryAfterSupportsSecondsDateAndInvalidValues(){val now=Instant.parse("2026-12-06T00:00:00Z");val date=DateTimeFormatter.RFC_1123_DATE_TIME.format(now.plusSeconds(7).atZone(ZoneOffset.UTC));assertEquals(7000L,RetryPolicy.retryAfter(date,now.toEpochMilli()));assertEquals(0L,RetryPolicy.retryAfter(date,now.plusSeconds(8).toEpochMilli()));assertEquals(5000L,RetryPolicy.retryAfter("5"));assertNull(RetryPolicy.retryAfter("-1"));assertNull(RetryPolicy.retryAfter("nonsense"));assertTrue(RetryPolicy.retryAfter(Long.MAX_VALUE.toString())!!>20000)}
 @Test fun persistentModeHonorsLongCooldownAndNeverRetriesPermanentErrors(){
  val p=RetryPolicy.forMinutes(0).persistent()
  assertEquals(600000L,p.waitMillis(failure(600000L),1001,86_400_000L))
  assertNull(p.waitMillis(ApiFailure(FailureKind.AUTH,"auth"),1,0))
  assertNull(p.waitMillis(ApiFailure(FailureKind.NETWORK,"no",retryable=true,retryForbidden=true),1,0))
  assertEquals(0L,RetrySession(p).next(failure(),"busy")!!.maxWaitMillis)
 }
 private suspend fun serve(statuses:List<Int>,headers:Map<String,String> = emptyMap(),stream:Boolean=false,run:suspend(ApiConfig,AtomicInteger)->Unit){
  val count=AtomicInteger();val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  server.createContext("/"){e->e.requestBody.use{it.readBytes()};val i=count.getAndIncrement();val code=statuses.getOrElse(i){statuses.last()};headers.forEach{(k,v)->e.responseHeaders.add(k,v)}
   val body=if(stream)"data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n" else if(code==200)"{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}" else "{\"error\":{\"message\":\"temporary\"}}"
   e.responseHeaders.add("Content-Type",if(stream)"text/event-stream" else "application/json");val bytes=body.toByteArray();e.sendResponseHeaders(code,bytes.size.toLong());e.responseBody.use{it.write(bytes)}
  };server.start();try{run(ApiConfig("id","test","http://127.0.0.1:${server.address.port}/v1","mock",Protocol.CHAT,"fake-test-key"),count)}finally{server.stop(0)}
 }
 @Test fun transientResponsesRetryAndNotifyWithoutDuplicatingToolExecution()=runBlocking{serve(listOf(429,503,200),mapOf("Retry-After" to "0")){c,count->val waits=mutableListOf<Long>();val notices=mutableListOf<RetryNotice>();val reply=ApiClient(retryDelay={waits+=it}).replyWithRetry(c,listOf(Message("user","test")),"system",JsonArray(emptyList()),{notices+=it}){};assertEquals("OK",reply.text);assertEquals(3,count.get());assertEquals(2,waits.size);assertEquals(listOf(1,2),notices.map{it.failedAttempt})}}
 @Test fun retryExhaustionStopsWhenTimeBudgetOrCapReached()=runBlocking{serve(listOf(503)){c,count->val result=runCatching{ApiClient(retryPolicy=RetryPolicy(maxAttempts=4,maxDelayMillis=20_000,maxWaitMillis=60_000),retryDelay={}).reply(c,emptyList(),"system",JsonArray(emptyList())){}};assertTrue(result.exceptionOrNull() is ApiFailure);assertEquals(4,count.get())}}
 @Test fun unlimitedRetryContinuesBeyondFourAttemptsInsideWindow()=runBlocking{serve(listOf(503,503,503,503,503,200),mapOf("Retry-After" to "0")){c,count->val waits=mutableListOf<Long>();val reply=ApiClient(retryPolicy=RetryPolicy.forMinutes(5),retryDelay={waits+=it}).replyWithRetry(c,listOf(Message("user","test")),"system",JsonArray(emptyList()),{}){};assertEquals("OK",reply.text);assertEquals(6,count.get());assertEquals(5,waits.size)}}
 @Test fun mergeStreamContinuationPreservesPrefixAndRemovesOverlap(){
  assertEquals("你好，前半段内容，这是后半段。",Agent.mergeStreamContinuation("你好，前半段内容","前半段内容，这是后半段。"))
  assertEquals("ABC123",Agent.mergeStreamContinuation("ABC","123"))
 }
 @Test fun agentResumesPartialStreamOnRetryWithoutSwallowingText()=runBlocking{
  val count=AtomicInteger()
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  server.createContext("/"){e->
   val req=e.requestBody.use{it.readBytes().decodeToString()}
   val turn=count.getAndIncrement()
   if(turn==0){
    e.responseHeaders.add("Content-Type","text/event-stream")
    e.sendResponseHeaders(200,0)
    e.responseBody.use{out->
     out.write("data: {\"choices\":[{\"delta\":{\"content\":\"你好，这是前半段内容\"}}]}\n\n".toByteArray())
     out.flush()
    }
   }else{
    assertTrue("continuation request must carry committed prefix",req.contains("你好，这是前半段内容"))
    val body="data: {\"choices\":[{\"delta\":{\"content\":\"前半段内容，接着把后半段补全。\"}}]}\n\ndata: [DONE]\n\n".toByteArray()
    e.responseHeaders.add("Content-Type","text/event-stream")
    e.sendResponseHeaders(200,body.size.toLong())
    e.responseBody.use{it.write(body)}
   }
  }
  server.start()
  val tempDir=java.io.File.createTempFile("agent-resume-","").apply{delete();mkdirs()}
  try{
   val config=ApiConfig("id","test","http://127.0.0.1:${server.address.port}/v1","mock",Protocol.CHAT,"fake-test-key")
   val deltas=mutableListOf<String>()
   var finalEventText=""
   var finalState:TaskState?=null
   val sink=object:AgentSink {
    override suspend fun state(state:TaskState,detail:String){finalState=state}
    override suspend fun event(kind:String,title:String,detail:String,status:String,patchId:String)=kind+"-1"
    override suspend fun updateEvent(id:String,detail:String,status:String){if(id=="assistant-1")finalEventText=detail}
    override suspend fun patch(draft:PatchDraft){}
    override suspend fun history(messages:List<Message>){}
    override fun delta(eventId:String,text:String){deltas+=text}
   }
   val api=ApiClient(retryPolicy=RetryPolicy.forMinutes(5),retryDelay={})
   Agent(api=api).run(config,Workspace(tempDir),"请回答",emptyList(),sink)
   assertEquals(2,count.get())
   assertEquals(TaskState.COMPLETED,finalState)
   assertEquals("你好，这是前半段内容，接着把后半段补全。",finalEventText)
   assertTrue("deltas should never shrink after partial output",deltas.all{it.startsWith("你好，这是前半段内容")})
  }finally{
   server.stop(0)
   tempDir.deleteRecursively()
  }
 }
 @Test fun explicitNoRetryAndLongCooldownDoNotLoop()=runBlocking{for(h in listOf(mapOf("X-Should-Retry" to "false"),mapOf("x-andcode-retry" to "false"),mapOf("Retry-After" to "3600"))){serve(listOf(429),h){c,count->runCatching{ApiClient(retryDelay={error("must not wait")}).reply(c,emptyList(),"s",JsonArray(emptyList())){}};assertEquals(1,count.get())}}}
 @Test fun authenticationAndParameterFailuresAreNotRetried()=runBlocking{for(code in listOf(400,401,403,422)){serve(listOf(code)){c,count->runCatching{ApiClient(retryDelay={error("must not wait")}).reply(c,emptyList(),"s",JsonArray(emptyList())){}};assertEquals(1,count.get())}}}
 @Test fun httpErrorsRetainCodeProviderMessageAndRetryRequestId()=runBlocking{
  val requests=AtomicInteger();val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  server.createContext("/"){e->e.requestBody.use{it.readBytes()};val attempt=requests.getAndIncrement();val status=if(attempt==0)502 else 200
   e.responseHeaders.add("Content-Type","application/json");if(attempt==0){e.responseHeaders.add("x-request-id","req-abc");val body="{\"error\":{\"code\":\"upstream_unavailable\",\"message\":\"gateway pool temporarily unavailable\"}}".toByteArray();e.sendResponseHeaders(status,body.size.toLong());e.responseBody.use{it.write(body)}}
   else{val body="{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}".toByteArray();e.sendResponseHeaders(status,body.size.toLong());e.responseBody.use{it.write(body)}}
  };server.start()
  try{
   val config=ApiConfig("id","test","http://127.0.0.1:${server.address.port}/v1","mock",Protocol.CHAT,"fake-test-key")
   val waits=mutableListOf<Long>();val notices=mutableListOf<RetryNotice>();val result=ApiClient(retryPolicy=RetryPolicy(maxAttempts=2),retryDelay={waits+=it}).replyWithRetry(config,listOf(Message("user","test")),"system",JsonArray(emptyList()),{notices+=it}){}
   assertEquals("OK",result.text);assertEquals(2,requests.get());assertEquals(1,waits.size)
   assertTrue(notices.single().reason,notices.single().reason.contains("HTTP 502"))
   assertTrue(notices.single().reason,notices.single().reason.contains("upstream_unavailable"))
   assertTrue(notices.single().reason,notices.single().reason.contains("gateway pool temporarily unavailable"))
   assertTrue(notices.single().reason,notices.single().reason.contains("req-abc"))
  }finally{server.stop(0)}
 }
 @Test fun emptySuccessfulHttpResponseRetriesWithinBudgetAndThenReturnsText()=runBlocking{
  val requests=AtomicInteger();val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  server.createContext("/"){e->e.requestBody.use{it.readBytes()};val attempt=requests.getAndIncrement();e.responseHeaders.add("Content-Type","application/json")
   if(attempt==0){e.sendResponseHeaders(200,0);e.responseBody.close()}
   else{val body="{\"choices\":[{\"message\":{\"content\":\"recovered\"}}]}".toByteArray();e.sendResponseHeaders(200,body.size.toLong());e.responseBody.use{it.write(body)}}
  };server.start()
  try{
   val config=ApiConfig("id","test","http://127.0.0.1:${server.address.port}/v1","mock",Protocol.CHAT,"fake-test-key")
   val notices=mutableListOf<RetryNotice>();val result=ApiClient(retryPolicy=RetryPolicy(maxAttempts=2),retryDelay={}).replyWithRetry(config,listOf(Message("user","test")),"system",JsonArray(emptyList()),{notices+=it}){}
   assertEquals("recovered",result.text);assertEquals(2,requests.get());assertEquals(1,notices.size)
  }finally{server.stop(0)}
 }
 @Test fun successfulHttpWithPartialStreamIsNeverReplayed()=runBlocking{serve(listOf(200),stream=true){c,count->val result=runCatching{ApiClient(retryDelay={error("must not replay")}).reply(c,emptyList(),"s",JsonArray(emptyList())){}};assertTrue(result.isFailure);assertEquals(1,count.get())}}
 @Test fun persistentModeResumesAfterLongServerCooldown():Unit=runBlocking {
  serve(listOf(429,503,200),mapOf("Retry-After" to "900")){c,count->
   val waits=mutableListOf<Long>()
   val client=ApiClient(RetryPolicy().persistent(),retryDelay={waits+=it})
   assertEquals("OK",client.reply(c,emptyList(),"sys",JsonArray(emptyList())){}.text)
   assertEquals(listOf(900000L,900000L),waits);assertEquals(3,count.get())
  }
 }
 @Test fun stopDuringPersistentBackoffDoesNotIssueAnotherRequest():Unit=runBlocking {
  serve(listOf(503)){c,count->
   val waiting=CompletableDeferred<Unit>()
   val client=ApiClient(RetryPolicy().persistent(),retryDelay={waiting.complete(Unit);awaitCancellation()})
   val job=async{runCatching{client.reply(c,emptyList(),"sys",JsonArray(emptyList())){}}.exceptionOrNull()}
   withTimeout(5000){waiting.await();client.stopActiveRequests();assertTrue(job.await() is ApiRequestStopped)}
   assertEquals(1,count.get())
  }
 }
 @Test fun cancellationDuringBackoffStopsFurtherRequests()=runBlocking{serve(listOf(503)){c,count->val waiting=CompletableDeferred<Unit>();val job=launch{ApiClient(retryDelay={waiting.complete(Unit);awaitCancellation()}).reply(c,emptyList(),"s",JsonArray(emptyList())){}};withTimeout(5000){waiting.await()};job.cancelAndJoin();assertEquals(1,count.get())}}
 @Test fun responsesStreamUpstreamErrorRetriesEvenWithBlankDeltaAndShouldRetryFalse()=runBlocking{
  val requests=AtomicInteger();val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  server.createContext("/"){e->
   e.requestBody.use{it.readBytes()}
   val attempt=requests.getAndIncrement()
   e.responseHeaders.add("Content-Type","text/event-stream")
   e.responseHeaders.add("X-Should-Retry","false")
   e.responseHeaders.add("x-request-id","9ffce897-2425-4713-ad8e-9f59b9056784")
   val body=if(attempt==0) {
    "data: {\"type\":\"response.output_text.delta\",\"delta\":\"   \"}\n\n" +
     "data: {\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"upstream_error\",\"message\":\"Upstream service temporarily unavailable\"}}}\n\n"
   } else {
    "data: {\"type\":\"response.output_text.delta\",\"delta\":\"recovered\"}\n\n" +
     "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"output\":[]}}\n\n"
   }
   val bytes=body.toByteArray()
   e.sendResponseHeaders(200,bytes.size.toLong())
   e.responseBody.use{it.write(bytes)}
  }
  server.start()
  try{
   val config=ApiConfig("id","test","http://127.0.0.1:${server.address.port}/v1","mock",Protocol.RESPONSES,"fake-test-key")
   val notices=mutableListOf<RetryNotice>()
   val result=ApiClient(retryPolicy=RetryPolicy(maxAttempts=3),retryDelay={}).replyWithRetry(config,listOf(Message("user","test")),"system",JsonArray(emptyList()),{notices+=it}){}
   assertEquals("recovered",result.text)
   assertEquals(2,requests.get())
   assertEquals(1,notices.size)
   assertTrue(notices.single().reason.contains("upstream_error"))
  }finally{server.stop(0)}
 }
 @Test fun cloudflare502WithLongRetryAfterAndShouldRetryFalseKeepsRetrying()=runBlocking{
  serve(listOf(502,502,502,200),mapOf("Retry-After" to "60","X-Should-Retry" to "false")){c,count->
   val waits=mutableListOf<Long>()
   val notices=mutableListOf<RetryNotice>()
   val reply=ApiClient(retryPolicy=RetryPolicy.forMinutes(5),retryDelay={waits+=it}).replyWithRetry(
    c,listOf(Message("user","test")),"system",JsonArray(emptyList()),{notices+=it}){}
   assertEquals("OK",reply.text)
   assertEquals(4,count.get())
   assertEquals(3,waits.size)
   assertTrue(waits.all{it<=30_000L})
   assertEquals(listOf(1,2,3),notices.map{it.failedAttempt})
  }
 }
 @Test fun allServer5xxAndClaudeApiErrorWith403RayIdKeepRetrying()=runBlocking{
  serve(listOf(500,507,529,200),mapOf("Retry-After" to "120","X-Should-Retry" to "false")){c,count->
   val waits=mutableListOf<Long>()
   val reply=ApiClient(retryPolicy=RetryPolicy.forMinutes(5),retryDelay={waits+=it}).replyWithRetry(
    c,listOf(Message("user","test")),"system",JsonArray(emptyList()),{}){}
   assertEquals("OK",reply.text)
   assertEquals(4,count.get())
   assertEquals(3,waits.size)
   assertTrue(waits.all{it<=30_000L})
  }
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  val calls=AtomicInteger()
  server.createContext("/"){e->
   e.requestBody.use{it.readBytes()}
   e.responseHeaders.add("Content-Type","text/event-stream")
   val body=if(calls.incrementAndGet()==1){
    "data: {\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"Upstream gateway failed req=cf9a40312b\"}}\n\n"
   } else {
    "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}\n\n" +
     "data: {\"type\":\"message_stop\"}\n\n"
   }
   val bytes=body.toByteArray()
   e.sendResponseHeaders(200,bytes.size.toLong())
   e.responseBody.use{it.write(bytes)}
  }
  server.start()
  try {
   val config=ApiConfig("id","claude","http://127.0.0.1:${server.address.port}/v1","claude-sonnet",Protocol.CLAUDE,"fake-test-key")
   val reply=ApiClient(retryPolicy=RetryPolicy(maxAttempts=3),retryDelay={}).replyWithRetry(
    config,listOf(Message("user","test")),"system",JsonArray(emptyList()),{}){}
   assertEquals("ok",reply.text)
   assertEquals(2,calls.get())
  }finally{server.stop(0)}
 }
}
