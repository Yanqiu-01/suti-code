package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.test.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class StreamingTimeoutTest {
 @Test fun silentThinkingOutlivesOrdinaryClientReadAndCallTimeouts():Unit=runBlocking {
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0);val requests=AtomicInteger()
  server.createContext("/"){e->requests.incrementAndGet();e.requestBody.use{it.readBytes()};Thread.sleep(300)
   e.responseHeaders.add("Content-Type","text/event-stream");e.sendResponseHeaders(200,0)
   e.responseBody.use{it.write("data: {\"choices\":[{\"delta\":{\"content\":\"done\"}}]}\n\ndata: [DONE]\n\n".toByteArray())};e.close()
  };server.start()
  try{
   val client=OkHttpClient.Builder().readTimeout(40,TimeUnit.MILLISECONDS).callTimeout(60,TimeUnit.MILLISECONDS).build()
   val c=ApiConfig("id","fixture","http://127.0.0.1:${server.address.port}","mock",Protocol.CHAT,"fixture-key")
   val reply=withTimeout(5000){ApiClient(client).reply(c,emptyList(),"sys",Agent.tools()){}}
   assertEquals("done",reply.text);assertEquals(1,requests.get())
  }finally{server.stop(0)}
 }
 @Test fun streamHasNoTotalDeadlineOrIdleReadTimeout():Unit=runBlocking {
  var readTimeout=-1;var deadline=0L
  val client=OkHttpClient.Builder().addInterceptor{chain->
   readTimeout=chain.readTimeoutMillis();deadline=chain.call().timeout().timeoutNanos()
   Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
    .body(ResponseBody.create("application/json".toMediaType(),"{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}" )).build()
  }.build()
  ApiClient(client).reply(ApiConfig("id","fixture","https://example.test","mock",Protocol.CHAT,"key"),emptyList(),"sys",Agent.tools()){}
  assertEquals(0,readTimeout);assertEquals(0L,deadline)
 }
 @Test fun interruptedBodyIsNetworkFailureAndNeverAutomaticallyReplayed():Unit=runBlocking {
  val requests=AtomicInteger();val body=object:ResponseBody(){
   override fun contentType()="text/event-stream".toMediaType()
   override fun contentLength()=-1L
   private val data=Buffer().writeUtf8("data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n")
   private val input=object:Source{
    override fun read(sink:Buffer,byteCount:Long):Long=if(data.size>0)data.read(sink,byteCount) else throw IOException("fixture disconnect fixture-key")
    override fun timeout()=Timeout.NONE
    override fun close(){}
   }.buffer()
   override fun source():BufferedSource=input
  }
  val client=OkHttpClient.Builder().addInterceptor{chain->requests.incrementAndGet();Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK").body(body).build()}.build()
  var partial="";val stages=CopyOnWriteArrayList<String>()
  val failure=try{ApiClient(client=client,networkFailure={stage,_->stages+=stage}).reply(ApiConfig("id","fixture","https://example.test","mock",Protocol.CHAT,"fixture-key"),emptyList(),"sys",Agent.tools()){partial+=it};error("must fail")}catch(e:ApiFailure){e}
  assertEquals(FailureKind.NETWORK,failure.kind);assertTrue(failure.retryable);assertEquals("partial",partial);assertEquals(1,requests.get())
  assertTrue(stages.single().matches(Regex("api-stream-[0-9]+s")));assertFalse(failure.message.orEmpty().contains("fixture-key"))
 }

 @Test fun headerFailureRecordsOnlyFixedStageAndElapsedSeconds():Unit=runBlocking {
  val stages=CopyOnWriteArrayList<String>()
  val client=OkHttpClient.Builder().addInterceptor{throw IOException("PRIVATE_PROMPT fixture-key")}.build()
  val failure=try{ApiClient(retryPolicy=RetryPolicy(maxAttempts=1),client=client,networkFailure={stage,_->stages+=stage})
   .reply(ApiConfig("id","fixture","https://example.test","mock",Protocol.CHAT,"fixture-key"),emptyList(),"sys",Agent.tools()){};error("must fail")}catch(e:ApiFailure){e}
  assertEquals(FailureKind.NETWORK,failure.kind);assertTrue(stages.single().matches(Regex("api-headers-[0-9]+s")))
  assertFalse(stages.single().contains("PRIVATE_PROMPT"));assertFalse(failure.message.orEmpty().contains("fixture-key"))
 }
 @Test fun activeCancellationNeverRecordsNetworkFailure():Unit=runBlocking {
  val entered=CountDownLatch(1);val release=CountDownLatch(1);val stages=CopyOnWriteArrayList<String>()
  val body=object:ResponseBody(){
   override fun contentType()="text/event-stream".toMediaType()
   override fun contentLength()=-1L
   private val input=object:Source{
    override fun read(sink:Buffer,byteCount:Long):Long{entered.countDown();check(release.await(5,TimeUnit.SECONDS));throw IOException("cancelled fixture")}
    override fun timeout()=Timeout.NONE
    override fun close(){}
   }.buffer()
   override fun source():BufferedSource=input
  }
  val client=OkHttpClient.Builder().addInterceptor{chain->Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK").body(body).build()}.build()
  try{
   val job=launch(Dispatchers.Default){ApiClient(client=client,networkFailure={stage,_->stages+=stage}).reply(ApiConfig("id","fixture","https://example.test","mock",Protocol.CHAT,"key"),emptyList(),"sys",Agent.tools()){}}
   assertTrue(withContext(Dispatchers.IO){entered.await(5,TimeUnit.SECONDS)})
   job.cancelAndJoin();release.countDown()
   withTimeout(5000){while(client.dispatcher.runningCallsCount()>0)delay(10)}
   assertTrue(stages.isEmpty())
  }finally{release.countDown()}
 }
 @Test fun stoppingAgentDuringStreamingKeepsOwnerAndRecordsPartialReply():Unit=runBlocking {
  val entered=CountDownLatch(1);val release=CountDownLatch(1);val stages=CopyOnWriteArrayList<String>()
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  server.createContext("/"){e->e.requestBody.use{it.readBytes()};e.responseHeaders.add("Content-Type","text/event-stream");e.sendResponseHeaders(200,0)
   try{e.responseBody.use{out->out.write("data: {\"choices\":[{\"delta\":{\"content\":\"PARTIAL\"}}]}\n\n".toByteArray());out.flush();entered.countDown();release.await(5,TimeUnit.SECONDS);out.write("data: [DONE]\n\n".toByteArray())}}catch(_:Exception){}
  };server.start()
  val api=ApiClient(networkFailure={stage,_->stages+=stage});val agent=Agent(api);val states=CopyOnWriteArrayList<TaskState>();val events=CopyOnWriteArrayList<Pair<String,String>>()
  val sink=object:AgentSink{
   override suspend fun state(state:TaskState,detail:String){states+=state}
   override suspend fun event(kind:String,title:String,detail:String,status:String,patchId:String):String="assistant-event"
   override suspend fun updateEvent(id:String,detail:String,status:String){events+=detail to status}
   override suspend fun patch(draft:PatchDraft){}
   override suspend fun history(messages:List<Message>){}
   override fun delta(eventId:String,text:String){events+=text to "DELTA"}
  }
  val config=ApiConfig("id","fixture","http://127.0.0.1:${server.address.port}/v1","mock",Protocol.CHAT,"fixture-key")
  val owner=async(Dispatchers.IO){agent.run(config,Workspace(java.io.File(System.getProperty("java.io.tmpdir"))),"回复",emptyList(),sink,workDirectory=false)}
  try{
   assertTrue(withContext(Dispatchers.IO){entered.await(5,TimeUnit.SECONDS)})
   agent.requestStop();release.countDown()
   withTimeout(5000){owner.await()}
   assertTrue("协程 owner 未被取消",owner.isCompleted&&!owner.isCancelled)
   assertEquals(TaskState.CANCELLED,states.last());assertTrue(events.any{it.first=="PARTIAL"&&it.second=="DELTA"});assertTrue(events.any{it.second=="CANCELLED"});assertTrue(stages.isEmpty())
  }finally{release.countDown();server.stop(0)}
 }
 @Test fun stopBeforeRequestRegistrationCannotStartANewNetworkCall():Unit=runBlocking {
  val requests=AtomicInteger()
  val client=OkHttpClient.Builder().addInterceptor{requests.incrementAndGet();throw IOException("request should not start")}.build()
  val api=ApiClient(client=client);api.stopActiveRequests()
  val stopped=runCatching{api.reply(configFixture(),emptyList(),"sys",Agent.tools()) { }}.exceptionOrNull()
  assertTrue(stopped is ApiRequestStopped);assertEquals(0,requests.get())
 }
 @Test fun stopSignalCancelsOnlyTheIsolatedOperation(){runBlocking {
  val stop=TaskStopSignal();val owner=currentCoroutineContext()
  val work=async {
   try{stop.operation{awaitCancellation()};false}catch(_:ApiRequestStopped){true}
  }
  yield();stop.request()
  assertTrue(withTimeout(1000){work.await()});assertTrue(owner.isActive)
 }}
 @Test fun explicitStopCancelsOnlyRequestAndReturnsAHandledStopSignal():Unit=runBlocking {
  val entered=CountDownLatch(1);val release=CountDownLatch(1);val stages=CopyOnWriteArrayList<String>()
  val body=object:ResponseBody(){
   override fun contentType()="text/event-stream".toMediaType()
   override fun contentLength()=-1L
   private val input=object:Source{
    override fun read(sink:Buffer,byteCount:Long):Long{entered.countDown();release.await(5,TimeUnit.SECONDS);throw IOException("stopped fixture")}
    override fun timeout()=Timeout.NONE
    override fun close(){}
   }.buffer()
   override fun source():BufferedSource=input
  }
  val client=OkHttpClient.Builder().addInterceptor{chain->Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK").body(body).build()}.build()
  val api=ApiClient(client=client,networkFailure={stage,_->stages+=stage})
  val job=async(Dispatchers.IO){runCatching{api.reply(configFixture(),emptyList(),"sys",Agent.tools()) { }}.exceptionOrNull()}
  try{
   assertTrue(withContext(Dispatchers.IO){entered.await(5,TimeUnit.SECONDS)})
   api.stopActiveRequests();release.countDown()
   assertTrue(withTimeout(5000){job.await()} is ApiRequestStopped)
   assertTrue(stages.isEmpty())
  }finally{release.countDown()}
 }
 private fun configFixture()=ApiConfig("id","fixture","https://example.test","mock",Protocol.CHAT,"fixture-key")
 @Test @OptIn(ExperimentalCoroutinesApi::class) fun connectionTestStopsAtSixtySecondsInsteadOfTaskDeadline()=runTest {
  val release=CountDownLatch(1);val stages=CopyOnWriteArrayList<String>()
  val client=OkHttpClient.Builder().addInterceptor{chain->
   release.await(5,TimeUnit.SECONDS)
   Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK").body(ResponseBody.create("application/json".toMediaType(),"{}" )).build()
  }.build()
  try{
   val result=async{try{ApiClient(client=client,networkFailure={stage,_->stages+=stage}).test(ApiConfig("id","fixture","https://example.test","mock",Protocol.CHAT,"key"));null}catch(e:ApiFailure){e}}
   runCurrent();advanceTimeBy(60_001);runCurrent()
   val failure=result.await()!!;assertEquals(FailureKind.NETWORK,failure.kind);assertFalse(failure.retryable);assertTrue(failure.message.orEmpty().contains("60 秒"));assertTrue(stages.isEmpty())
  }finally{release.countDown()}
 }
}
