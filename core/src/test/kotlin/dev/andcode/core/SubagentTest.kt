package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** All model replies are local fixtures. Real coroutine/HTTP concurrency and cancellation are exercised. */
class SubagentTest {
 @get:Rule val temp=TemporaryFolder()
 private class Sink:AgentSink {
  data class Entry(val kind:String,val title:String,val text:String,val status:String)
  val events=ConcurrentHashMap<String,Entry>()
  val states=Collections.synchronizedList(mutableListOf<TaskState>())
  val patches=Collections.synchronizedList(mutableListOf<PatchDraft>())
  @Volatile var history=emptyList<Message>()
  override suspend fun state(state:TaskState,detail:String){states+=state}
  override suspend fun event(kind:String,title:String,detail:String,status:String,patchId:String):String=newId().also{events[it]=Entry(kind,title,detail,status)}
  override suspend fun updateEvent(id:String,detail:String,status:String){events.computeIfPresent(id){_,old->old.copy(text=detail,status=status)}}
  override suspend fun finishToolPreface(id:String,detail:String){events.computeIfPresent(id){_,old->old.copy(kind="assistant_step",text=detail,status="COMPLETED")}}
  override suspend fun patch(draft:PatchDraft){patches+=draft}
  override suspend fun history(messages:List<Message>){history=messages.toList()}
  override suspend fun subagentHistory():List<SubagentRecord> =
   events.entries.filter{it.value.kind=="subagent"}.map{SubagentRecord(it.key,it.value.title.removePrefix("子智能体 · "),it.value.status,it.value.text)}
  override fun delta(eventId:String,text:String){}
 }
 private class Server(val protocol:Protocol=Protocol.CHAT,val handler:(JsonObject)->Pair<Int,String>):AutoCloseable {
  val requests=Collections.synchronizedList(mutableListOf<JsonObject>())
  private val pool=Executors.newFixedThreadPool(8)
  private val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  init {server.executor=pool;server.createContext("/"){e->
   try {
    val req=Json.parseToJsonElement(e.requestBody.use{it.readBytes().toString(Charsets.UTF_8)}).jsonObject;requests+=req
    val (code,body)=handler(req);val bytes=body.toByteArray()
    e.responseHeaders.add("Content-Type","application/json");e.sendResponseHeaders(code,bytes.size.toLong());e.responseBody.use{it.write(bytes)}
   }catch(_:Exception){e.close()}
  };server.start()}
  fun config()=ApiConfig("id","test","http://127.0.0.1:${server.address.port}/v1","mock-model",protocol,"fixture-key-123",reasoningEffort="ultra")
  override fun close(){server.stop(0);pool.shutdownNow();pool.awaitTermination(5,TimeUnit.SECONDS)}
 }
 private fun reply(protocol:Protocol,text:String="",calls:List<ToolCall> = emptyList()):String=if(protocol==Protocol.CHAT)buildJsonObject{
  put("choices",buildJsonArray{add(buildJsonObject{put("finish_reason",if(calls.isEmpty())"stop" else "tool_calls");put("message",buildJsonObject{put("role","assistant");put("content",text);put("tool_calls",buildJsonArray{calls.forEach{c->add(buildJsonObject{put("id",c.id);put("type","function");put("function",buildJsonObject{put("name",c.name);put("arguments",c.arguments)})})}})})})})
 }.toString() else buildJsonObject{put("status","completed");put("output",buildJsonArray{
  calls.forEach{c->add(buildJsonObject{put("type","function_call");put("call_id",c.id);put("name",c.name);put("arguments",c.arguments)})}
  if(text.isNotBlank())add(buildJsonObject{put("type","message");put("role","assistant");put("content",buildJsonArray{add(buildJsonObject{put("type","output_text");put("text",text)})})})
 })}.toString()
 private fun call(name:String,args:JsonObject=buildJsonObject{})=ToolCall(newId(),name,args.toString())
 private fun dispatch(vararg tasks:String)=call("dispatch_subagents",buildJsonObject{put("tasks",buildJsonArray{tasks.forEachIndexed{i,t->add(buildJsonObject{put("title","任务${i+1}");put("task",t)})}})})
 private fun system(r:JsonObject)=r.text("instructions").ifBlank{r.array("messages").firstOrNull()?.jsonObject?.text("content").orEmpty()}
 private fun child(r:JsonObject)=system(r).contains("<subagent_execution>")
 private fun input(r:JsonObject)=r.array("messages").ifEmpty{r.array("input")}
 private fun firstUser(r:JsonObject)=input(r).firstOrNull{it.jsonObject.text("role")=="user"}?.jsonObject?.text("content").orEmpty()
 private fun hasResult(r:JsonObject)=input(r).any{it.jsonObject.text("role")=="tool" || it.jsonObject.text("type")=="function_call_output"}
 private fun toolNames(r:JsonObject)=r.array("tools").map{it.jsonObject.let{t->t.text("name").ifBlank{t.obj("function").text("name")}}}.toSet()
 private fun result(s:Sink)=Json.parseToJsonElement(s.history.last{it.role=="tool"}.content).jsonObject

 @Test fun childToolCatalogHasOnlyReadCapabilitiesEvenWhenCommandsExist(){
  val names=Agent.tools(coding=true,subagent=true).map{it.jsonObject.obj("function").text("name")}.toSet()
  assertEquals(setOf("workspace_info","find_files","list_files","read_file","search_code","glob","grep","web_search","web_open"),names)
  assertTrue(Agent.tools().toString().contains("dispatch_subagents"))
  assertTrue(Agent.tools(workDirectory=false).toString().contains("dispatch_subagents"))
  assertFalse(Agent.tools(workDirectory=false,subagent=true).toString().contains("find_files"))
 }
 @Test fun childCanActuallySearchUsingTheParentWebProvider():Unit=runBlocking {
  val searches=AtomicInteger()
  val provider=object:WebSearchProvider {
   override suspend fun search(query:String,engine:SearchEngine,limit:Int):List<WebResult>{searches.incrementAndGet();return listOf(WebResult("SOURCE_FOUND","https://example.org/releases","evidence"))}
   override suspend fun open(url:String)="web body"
  }
  Server{r->200 to if(child(r)) {
   if(hasResult(r))reply(Protocol.CHAT,"检索证据 SOURCE_FOUND https://example.org/releases")
   else reply(Protocol.CHAT,calls=listOf(call("web_search",buildJsonObject{put("query","public version");put("engine","BING")})))
  }else if(hasResult(r))reply(Protocol.CHAT,"已汇总联网调查") else reply(Protocol.CHAT,calls=listOf(dispatch("查当前公开版本")))}.use{server->
   val sink=Sink();Agent(webSearch=provider).run(server.config(),Workspace(temp.newFolder()),"联网调查",emptyList(),sink)
   assertEquals(1,searches.get());assertEquals(TaskState.COMPLETED,sink.states.last())
   assertTrue(sink.events.values.any{it.kind=="subagent"&&it.status=="COMPLETED"&&it.text.contains("SOURCE_FOUND")})
  }
 }
 @Test fun bothProtocolsRunThreeIndependentReadTasksWithAtMostThreeConcurrent():Unit=runBlocking {
  for(proto in listOf(Protocol.CHAT,Protocol.RESPONSES)){
   val active=AtomicInteger();val maximum=AtomicInteger();val started=AtomicInteger();val together=CountDownLatch(3)
   Server(proto){r->
    if(child(r)){
     if(!hasResult(r)){
      val n=active.incrementAndGet();maximum.accumulateAndGet(n,Math::max);val index=started.incrementAndGet()
      if(index<=3){together.countDown();together.await(5,TimeUnit.SECONDS)}
      active.decrementAndGet()
      200 to reply(proto,calls=listOf(call("read_file",buildJsonObject{put("path","src/Main.kt")})))
     }else 200 to reply(proto,"已读取入口：src/Main.kt")
    }else 200 to if(hasResult(r))reply(proto,"已汇总三个子任务") else reply(proto,calls=listOf(dispatch("JOB_A","JOB_B","JOB_C")))
   }.use{server->
    val w=Workspace(temp.newFolder());w.write("src/Main.kt","SOURCE_MARKER");val sink=Sink()
    Agent().run(server.config(),w,"分别调查",emptyList(),sink,initialHistory=listOf(Message("user","PRIVATE_PARENT_HISTORY"),Message("assistant","before")))
    assertEquals(3,maximum.get());assertEquals(3,started.get());assertEquals(TaskState.COMPLETED,sink.states.last())
    assertEquals(3,sink.events.values.count{it.kind=="subagent"&&it.status=="COMPLETED"})
    val out=result(sink);assertEquals("COMPLETED",out.text("status"));assertEquals(3,out.array("results").size)
    for(req in server.requests.filter(::child)){
     assertTrue("child should receive parent context brief",req.toString().contains("PRIVATE_PARENT_HISTORY"))
     assertTrue("child should inherit full main system prompt",system(req).contains("<workspace_and_files>"))
     assertFalse("child should not receive editing instructions",system(req).contains("<editing_and_verification>"))
     assertTrue(req.toString().contains("SOURCE_MARKER")==hasResult(req))
     assertEquals(1,listOf("JOB_A","JOB_B","JOB_C").count{firstUser(req).contains(it)})
     assertFalse("dispatch_subagents" in toolNames(req));assertFalse("propose_patch" in toolNames(req))
     val effort=if(proto==Protocol.CHAT)req.text("reasoning_effort") else req.obj("reasoning").text("effort")
     assertEquals("max",effort);assertEquals("mock-model",req.text("model"))
    }
    assertTrue(sink.patches.isEmpty());assertEquals("SOURCE_MARKER",w.read("src/Main.kt"))
   }
  }
 }
 @Test fun forgedChildEditCommandAndRecursiveDispatchAreRejectedByExecution():Unit=runBlocking {
  val attempted=listOf(
   call("propose_patch",buildJsonObject{put("path","main.kt");put("old_text","old");put("new_text","hacked")}),
   call("propose_patches",buildJsonObject{put("changes",buildJsonArray{})}),
   call("revise_patch",buildJsonObject{put("patch_id","x");put("old_text","old");put("new_text","hacked")}),
   call("read_patch",buildJsonObject{put("patch_id","x")}),
   call("run_command",buildJsonObject{put("command","touch bad")}),dispatch("RECURSIVE_JOB")
  )
  Server {r->200 to if(child(r)){if(hasResult(r))reply(Protocol.CHAT,"已按只读边界结束") else reply(Protocol.CHAT,calls=attempted)}else if(hasResult(r))reply(Protocol.CHAT,"完成") else reply(Protocol.CHAT,calls=listOf(dispatch("INVESTIGATE")))}.use{server->
   val w=Workspace(temp.newFolder());w.write("main.kt","old");val sink=Sink();var commands=0
   val runtime=object:CodingRuntime{override suspend fun run(request:CommandRequest,patches:List<PatchDraft>,output:suspend(String)->Unit):String{commands++;return "{}"}}
   Agent().run(server.config(),w,"调查",emptyList(),sink,coding=runtime)
   assertEquals(0,commands);assertEquals("old",w.read("main.kt"));assertTrue(sink.patches.isEmpty())
   val workerResult=server.requests.filter(::child).last().toString()
   assertEquals(6,Regex("子智能体仅可只读分析").findAll(workerResult).count())
   assertFalse(server.requests.any{firstUser(it).contains("RECURSIVE_JOB")&&child(it)})
  }
 }
 @Test fun readOnlyChildrenInheritOnlyTheExplicitPhoneAttachments():Unit=runBlocking {
  val phone=temp.newFolder();java.io.File(phone,"chosen.kt").writeText("VISIBLE_PHONE_TEXT");java.io.File(phone,"hidden.kt").writeText("PRIVATE_PHONE_TEXT")
  val ref=DeviceRef("primary","chosen.kt").key;val denied=DeviceRef("primary","hidden.kt").key
  val w=Workspace(temp.newFolder());w.write("secret.kt","PRIVATE_ANCHOR_TEXT")
  val bundle=ReferenceBundle.read(w,listOf(ref),DeviceLibrary({true}){listOf(DeviceVolume("primary","phone",phone))},false)
  Server {r->200 to if(child(r)){if(hasResult(r))reply(Protocol.CHAT,"仅分析已选文件") else reply(Protocol.CHAT,calls=listOf(call("read_file",buildJsonObject{put("path",ref)}),call("read_file",buildJsonObject{put("path",denied)}),call("read_file",buildJsonObject{put("path","secret.kt")})))}else if(hasResult(r))reply(Protocol.CHAT,"完成") else reply(Protocol.CHAT,calls=listOf(dispatch("ANALYZE_ATTACHMENT")))}.use{server->
   val sink=Sink();Agent().run(server.config(),w,"分析",listOf(ref),sink,prepared=bundle,workDirectory=false)
   val wire=server.requests.filter(::child).joinToString();assertTrue(wire.contains("VISIBLE_PHONE_TEXT"));assertFalse(wire.contains("PRIVATE_PHONE_TEXT"));assertFalse(wire.contains("PRIVATE_ANCHOR_TEXT"));assertTrue(wire.contains("未在本轮被引用"))
   assertTrue(wire.contains("未指定工作目录"));assertEquals(TaskState.COMPLETED,sink.states.last())
  }
 }
 @Test fun multipleBatchesAndLargeFanoutAreAllowed():Unit=runBlocking {
  val parents=AtomicInteger();val workers=AtomicInteger()
  Server {r->200 to if(child(r)){workers.incrementAndGet();reply(Protocol.CHAT,"child result")}else when(parents.incrementAndGet()){
   1->reply(Protocol.CHAT,calls=listOf(dispatch("A","B","C","D","E","F","G","H","J")))
   2->reply(Protocol.CHAT,calls=listOf(dispatch("I")))
   else->reply(Protocol.CHAT,"不再分发")
  }}.use{server->val sink=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),"调查",emptyList(),sink);assertEquals(10,workers.get());assertEquals(TaskState.COMPLETED,sink.states.last())}
 }
 @Test fun invalidBatchIsRejectedBeforeStartingAnyChild():Unit=runBlocking {
  val valid=buildJsonObject{put("title","one");put("task","task")}
  val invalid=listOf(buildJsonArray{},buildJsonArray{repeat(9){add(valid)}},buildJsonArray{add(valid);add(valid)},buildJsonArray{add(buildJsonObject{put("title","name")})},buildJsonArray{add(buildJsonObject{put("title","x");put("task","t");put("model","other")})},buildJsonArray{add(buildJsonObject{put("title"," ");put("task","t")})})
  for(batch in invalid)Server {r->200 to if(hasResult(r))reply(Protocol.CHAT,"已拒绝无效分发") else reply(Protocol.CHAT,calls=listOf(call("dispatch_subagents",buildJsonObject{put("tasks",batch)})))}.use{server->
   val sink=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),"调查",emptyList(),sink)
   assertFalse(server.requests.any(::child));assertTrue(sink.events.values.none{it.kind=="subagent"});assertTrue(sink.history.any{it.role=="tool"&&it.content.startsWith("工具失败：")})
  }
 }
 @Test fun childrenInheritMainWindowAndAutomaticallyCompactLargeToolHistory():Unit=runBlocking {
  val parentTurns=AtomicInteger();val childTurns=AtomicInteger();val summaries=AtomicInteger()
  val w=Workspace(temp.newFolder());val large="界".repeat(18000)
  w.write("large-a.txt",large);w.write("large-b.txt",large)
  Server {r->when {
   firstUser(r).contains("待归纳的历史片段")-> {summaries.incrementAndGet();200 to reply(Protocol.CHAT,"保留了两份文件的读取结论")}
   child(r)->if(childTurns.incrementAndGet()<=2)200 to reply(Protocol.CHAT,calls=listOf(
    call("read_file",buildJsonObject{put("path","large-a.txt");put("max_lines",300);put("start_column",1+(childTurns.get()-1)*4000)}),
    call("read_file",buildJsonObject{put("path","large-b.txt");put("max_lines",300);put("start_column",1+(childTurns.get()-1)*4000)})
   )) else 200 to reply(Protocol.CHAT,"两份文件均已读取并完成交叉核对")
   else->if(parentTurns.incrementAndGet()==1)200 to reply(Protocol.CHAT,calls=listOf(dispatch("交叉核对大文件"))) else 200 to reply(Protocol.CHAT,"已收到压缩后的子任务报告")
  }}.use{server->
   val sink=Sink();val policy=ContextPolicy(windowTokens=65_536,autoCompact=true,thresholdPercent=20,keepRecentTurns=1)
   Agent().run(server.config(),w,"委派读取并核对",emptyList(),sink,policy=policy)
   val out=result(sink)
   assertEquals("COMPLETED",out.text("status"));assertEquals(1,sink.events.values.count{it.kind=="subagent"&&it.status=="COMPLETED"})
   assertTrue("subagent calls=${childTurns.get()} summaries=${summaries.get()}",childTurns.get()>=2);assertTrue("automatic summary never ran",summaries.get()>0)
   assertTrue(out.toString().contains("两份文件均已读取并完成交叉核对"));assertFalse(out.toString().contains("上下文接近设定容量"))
  }
 }
 @Test fun incompleteResponsesChildReturnsItsApiFailureAndParentContinues():Unit=runBlocking {
  Server(Protocol.RESPONSES){r->
   if(child(r)) 200 to """{"status":"incomplete","incomplete_details":{"reason":"upstream disconnected"},"output":[]}"""
   else 200 to if(hasResult(r))reply(Protocol.RESPONSES,"已收到子任务失败详情") else reply(Protocol.RESPONSES,calls=listOf(dispatch("检查响应中断")))
  }.use{server->
   val sink=Sink();Agent(api=ApiClient(retryPolicy=RetryPolicy(maxAttempts=1))).run(server.config(),Workspace(temp.newFolder()),"委派调查",emptyList(),sink)
   val out=result(sink)
   assertEquals("PARTIAL",out.text("status"));assertTrue(out.toString(),out.toString().contains("API 错误") || out.toString().contains("未完成"));assertTrue(out.toString(),out.toString().contains("upstream disconnected"))
   assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(1,sink.events.values.count{it.kind=="subagent"&&it.status=="FAILED"})
   assertEquals(3,server.requests.size);assertTrue(sink.history.any{it.role=="tool"&&it.content.contains("PARTIAL")})
  }
 }
 @Test fun failedChildReturnsPartialStatusWithoutDiscardingSiblingResult():Unit=runBlocking {
  Server {r->if(child(r)&&firstUser(r).contains("BAD"))401 to "{\"error\":{\"message\":\"denied fixture-key-123\"}}" else 200 to if(child(r))reply(Protocol.CHAT,"GOOD_FINDING") else if(hasResult(r))reply(Protocol.CHAT,"汇总成功项与失败项") else reply(Protocol.CHAT,calls=listOf(dispatch("GOOD","BAD")))}.use{server->
   val sink=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),"调查",emptyList(),sink)
   val out=result(sink);assertEquals("PARTIAL",out.text("status"));assertTrue(out.toString().contains("GOOD_FINDING"));assertTrue(out.toString().contains("FAILED"));assertFalse(out.toString().contains("fixture-key-123"))
   assertEquals(1,sink.events.values.count{it.kind=="subagent"&&it.status=="FAILED"});assertEquals(TaskState.COMPLETED,sink.states.last())
  }
 }
 @Test fun cancellingParentStopsAllRunningAndQueuedChildren():Unit=runBlocking {
  val arrived=CountDownLatch(5);val release=CountDownLatch(1);val children=AtomicInteger()
  Server {r->if(child(r)){children.incrementAndGet();arrived.countDown();release.await(10,TimeUnit.SECONDS);200 to reply(Protocol.CHAT,"late")}else 200 to reply(Protocol.CHAT,calls=listOf(dispatch("A","B","C","D","E")))}.use{server->
   val sink=Sink();val job=launch(Dispatchers.Default){Agent(freeHeapBytes={80L*1024L*1024L}).run(server.config(),Workspace(temp.newFolder()),"调查",emptyList(),sink)}
   try{withTimeout(10000){while(arrived.count>0)delay(20)};job.cancelAndJoin();assertEquals(5,children.get());assertEquals(5,sink.events.values.count{it.kind=="subagent"&&it.status=="CANCELLED"});assertFalse(sink.states.contains(TaskState.COMPLETED))}finally{release.countDown();job.cancelAndJoin()}
  }
 }
 @Test fun childCanContinuePastFormerStepCeiling():Unit=runBlocking {
  val count=AtomicInteger()
  Server {r->200 to if(child(r)){if(count.incrementAndGet()<=120)reply(Protocol.CHAT,calls=listOf(call("workspace_info"))) else reply(Protocol.CHAT,"第 121 轮完成了完整调查")}
   else if(hasResult(r))reply(Protocol.CHAT,"收到完整子任务报告") else reply(Protocol.CHAT,calls=listOf(dispatch("LONG_INVESTIGATION")))}.use{server->
   val sink=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),"调查",emptyList(),sink)
   assertEquals(121,count.get());assertEquals("COMPLETED",result(sink).text("status"));assertTrue(result(sink).toString().contains("第 121 轮完成了完整调查"))
   assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(1,sink.events.values.count{it.kind=="subagent"&&it.status=="COMPLETED"})
  }
 }
 @Test fun delayedChildIsNotCutOffByIndependentDeadline():Unit=runBlocking {
  Server {r->if(child(r)){Thread.sleep(900);200 to reply(Protocol.CHAT,"late")}else 200 to if(hasResult(r))reply(Protocol.CHAT,"已收到") else reply(Protocol.CHAT,calls=listOf(dispatch("SLOW")))}.use{server->
   val sink=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),"调查",emptyList(),sink)
   assertEquals("COMPLETED",result(sink).text("status"));assertTrue(result(sink).toString().contains("late"))
  }
 }
 @Test fun escapedLongResultsStayValidJsonAndSecretsAreRedacted():Unit=runBlocking {
  val long="fixture-key-123"+("\"\\\t\n".repeat(9000))
  Server {r->200 to if(child(r))reply(Protocol.CHAT,long) else if(hasResult(r))reply(Protocol.CHAT,"完成") else reply(Protocol.CHAT,calls=listOf(dispatch("A","B","C")))}.use{server->
   val sink=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),"调查",emptyList(),sink)
   val raw=sink.history.last{it.role=="tool"}.content;val out=Json.parseToJsonElement(raw).jsonObject
   assertTrue(raw.length<=ToolOutput.MAX_CHARS);assertEquals(3,out.array("results").size);assertFalse(raw.contains("fixture-key-123"))
   out.array("results").forEach{assertTrue(it.jsonObject.obj("result")["truncated"]!!.jsonPrimitive.boolean)}
   assertTrue(sink.events.values.none{it.text.contains("fixture-key-123")})
  }
 }
 @Test fun cancellationKeepsACompletedChildResultWhileStoppingTheOthers():Unit=runBlocking {
  val release=CountDownLatch(1);val started=AtomicInteger()
  Server {r->if(child(r)){
   if(started.incrementAndGet()==1)200 to reply(Protocol.CHAT,"KEPT_FINDING") else {release.await(15,TimeUnit.SECONDS);200 to reply(Protocol.CHAT,"late")}
  }else 200 to reply(Protocol.CHAT,calls=listOf(dispatch("FAST","SLOW_B","SLOW_C")))}.use{server->
   val sink=Sink();val job=launch(Dispatchers.Default){Agent().run(server.config(),Workspace(temp.newFolder()),"调查",emptyList(),sink)}
   try{
    withTimeout(10000){while(started.get()<3||sink.events.values.none{it.kind=="subagent"&&it.status=="COMPLETED"})delay(20)}
    job.cancelAndJoin();assertEquals(1,sink.events.values.count{it.kind=="subagent"&&it.status=="COMPLETED"&&it.text=="KEPT_FINDING"});assertEquals(2,sink.events.values.count{it.kind=="subagent"&&it.status=="CANCELLED"})
   }finally{release.countDown();job.cancelAndJoin()}
  }
 }



 @Test fun traceChildPreservesFullReportLocallyAndReturnsBoundedUnicodeToParent():Unit=runBlocking {
  val report="x".repeat(ToolOutput.MAX_CHARS-1)+"𠀀"+"y".repeat(9598)+"🧪文末"
  Server{r->200 to if(child(r))reply(Protocol.CHAT,report) else if(hasResult(r))reply(Protocol.CHAT,"整合完成") else reply(Protocol.CHAT,calls=listOf(dispatch("复核")))}.use{server->
   val sink=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),"审阅",emptyList(),sink)
   val row=result(sink).array("results").single().jsonObject.obj("result")
   assertTrue(row["truncated"]!!.jsonPrimitive.boolean);val snippet=row.text("text")
   assertTrue(snippet.length<=ToolOutput.MAX_CHARS);assertFalse(snippet.last().isHighSurrogate())
   assertEquals(report,sink.events.values.single{it.kind=="subagent"}.text)
  }
 }
 @Test fun availableHeapDoesNotLowerRequestedSubagentConcurrency():Unit=runBlocking {
  Server{r->200 to if(child(r))reply(Protocol.CHAT,"CHILD_COMPLETED") else if(hasResult(r))reply(Protocol.CHAT,"子组完成") else reply(Protocol.CHAT,calls=listOf(dispatch("HEAVY")))}.use{server->
   val sink=Sink()
   Agent(freeHeapBytes={8L*1024L*1024L}).run(server.config(),Workspace(temp.newFolder()),"分析大文件",emptyList(),sink)
   assertEquals("COMPLETED",result(sink).text("status"))
   assertTrue(result(sink).toString().contains("CHILD_COMPLETED"))
   assertEquals(TaskState.COMPLETED,sink.states.last())
  }
 }
 @Test fun inheritedPhoneKeysStayReadableWithoutResampling():Unit=runBlocking {
  val w=Workspace(temp.newFolder())
  val reader=object:SelectedDeviceReader {
   override suspend fun page(ref:DeviceRef,startLine:Int,maxLines:Int,startColumn:Int,maxChars:Int)=FilePage("hello inherited",15L,1,16,false)
   override suspend fun grep(ref:DeviceRef,pattern:String,caseSensitive:Boolean,maxMatches:Int,maxChars:Int)="${ref.path}:1:hello inherited" to 1
  }
  val key="/@device/primary/Download/big-log.txt"
  val bundle=ReferenceBundle.read(w,emptyList(),device=reader,inheritedPhoneKeys=listOf(key))
  assertEquals(listOf(key),bundle.phoneKeys)
  assertEquals("",bundle.forRequest(w,emptyList()))
  assertTrue(bundle.inheritedSummary().contains(key))
  assertTrue(bundle.phoneList(".",null,20,0).contains(key))
  assertTrue(bundle.phoneGrep("inherited","",false,10).contains("hello inherited"))
  assertEquals("hello inherited",bundle.phonePage(key,1,10,1).toolText().lines().last())
 }
 @Test fun phoneAttachmentsStillRunThreeSubagentsConcurrently():Unit=runBlocking {
  val phone=temp.newFolder();java.io.File(phone,"notes.txt").writeText("ATTACHED_DEVICE_FILE")
  val ref=DeviceRef("primary","notes.txt").key
  val w=Workspace(temp.newFolder())
  val bundle=ReferenceBundle.read(w,listOf(ref),DeviceLibrary({true}){listOf(DeviceVolume("primary","phone",phone))},true)
  assertEquals(listOf(ref),bundle.phoneKeys)
  val active=AtomicInteger();val maximum=AtomicInteger();val together=CountDownLatch(3)
  Server(Protocol.CHAT){r->
   if(child(r)){
    if(!hasResult(r)){
     val n=active.incrementAndGet();maximum.accumulateAndGet(n,Math::max)
     together.countDown();together.await(5,TimeUnit.SECONDS)
     active.decrementAndGet()
     200 to reply(Protocol.CHAT,calls=listOf(call("read_file",buildJsonObject{put("path",ref)})))
    }else 200 to reply(Protocol.CHAT,"并发读取附件完成")
   }else 200 to if(hasResult(r))reply(Protocol.CHAT,"三组并发完成") else reply(Protocol.CHAT,calls=listOf(dispatch("A","B","C")))
  }.use{server->
   val sink=Sink()
   Agent(freeHeapBytes={256L*1024L*1024L}).run(server.config(),w,"并行核查",listOf(ref),sink,prepared=bundle)
   assertEquals(3,maximum.get())
   assertEquals(TaskState.COMPLETED,sink.states.last())
   assertEquals(3,sink.events.values.count{it.kind=="subagent"&&it.status=="COMPLETED"})
  }
 }
 @Test fun twelveSubagentsRunConcurrently():Unit=runBlocking {
  val active=AtomicInteger();val maximum=AtomicInteger();val together=CountDownLatch(12)
  val tasks=(1..12).map{"TASK_$it"}.toTypedArray()
  val pool=Executors.newFixedThreadPool(16)
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  server.executor=pool
  server.createContext("/"){e->
   try {
    val req=Json.parseToJsonElement(e.requestBody.use{it.readBytes().toString(Charsets.UTF_8)}).jsonObject
    val body=if(child(req)){
     val n=active.incrementAndGet();maximum.accumulateAndGet(n,Math::max)
     together.countDown();together.await(8,TimeUnit.SECONDS)
     active.decrementAndGet()
     reply(Protocol.CHAT,"完成")
    }else if(hasResult(req)) reply(Protocol.CHAT,"12 路汇总完成")
    else reply(Protocol.CHAT,calls=listOf(dispatch(*tasks)))
    val bytes=body.toByteArray()
    e.responseHeaders.add("Content-Type","application/json");e.sendResponseHeaders(200,bytes.size.toLong());e.responseBody.use{it.write(bytes)}
   }catch(_:Exception){e.close()}
  }
  server.start()
  try {
   val config=ApiConfig("id","test","http://127.0.0.1:${server.address.port}/v1","mock-model",Protocol.CHAT,"fixture-key-123",reasoningEffort="ultra")
   val sink=Sink()
   Agent(freeHeapBytes={512L*1024L*1024L}).run(config,Workspace(temp.newFolder()),"12路并行分析",emptyList(),sink)
   assertEquals(12,maximum.get())
   assertEquals(TaskState.COMPLETED,sink.states.last())
   assertEquals(12,sink.events.values.count{it.kind=="subagent"&&it.status=="COMPLETED"})
  }finally{server.stop(0);pool.shutdownNow();pool.awaitTermination(5,TimeUnit.SECONDS)}
 }
 @Test fun stoppingOneSubagentCancelsOnlyThatChildAndParentContinues():Unit=runBlocking {
  val slowStarted=CountDownLatch(1);val releaseSlow=CountDownLatch(1)
  Server(Protocol.CHAT){r->
   if(child(r)){
    if(firstUser(r).contains("SLOW_CHILD")){
     slowStarted.countDown()
     releaseSlow.await(5,TimeUnit.SECONDS)
     200 to reply(Protocol.CHAT,"不应返回")
    }else 200 to reply(Protocol.CHAT,"FAST_OK")
   }else if(hasResult(r)) 200 to reply(Protocol.CHAT,"已基于已完成子任务汇总")
   else 200 to reply(Protocol.CHAT,calls=listOf(dispatch("SLOW_CHILD","FAST_CHILD")))
  }.use{server->
   val sink=Sink()
   val agent=Agent(freeHeapBytes={256L*1024L*1024L})
   val job=launch(Dispatchers.Default){agent.run(server.config(),Workspace(temp.newFolder()),"并行分析",emptyList(),sink)}
   try {
    withTimeout(5_000){while(slowStarted.count>0)delay(20)}
    val slowId=sink.events.entries.first{it.value.kind=="subagent" && it.value.title.contains("任务1")}.key
    assertTrue(agent.cancelSubagent(slowId))
    withTimeout(10_000){job.join()}
    assertEquals(TaskState.COMPLETED,sink.states.last())
    assertEquals("CANCELLED",sink.events[slowId]?.status)
    assertEquals(1,sink.events.values.count{it.kind=="subagent" && it.status=="COMPLETED"})
    val out=result(sink)
    assertEquals("PARTIAL",out.text("status"))
    assertEquals(1,out["completed_count"]!!.jsonPrimitive.int)
    assertEquals(1,out["stopped_count"]!!.jsonPrimitive.int)
   }finally{releaseSlow.countDown();job.cancelAndJoin()}
  }
 }
 @Test fun waitModeAnyReturnsFirstCompletedChildImmediatelyAndAllowsFollowUpDispatch():Unit=runBlocking {
  val releaseSlow=CountDownLatch(1)
  val followUpDispatched=CountDownLatch(1)
  val parentStep=AtomicInteger()
  Server(Protocol.CHAT){r->
   if(child(r)){
    val prompt=firstUser(r)
    when {
     prompt.contains("SLOW_CHILD") -> {
      followUpDispatched.await(5,TimeUnit.SECONDS)
      releaseSlow.await(5,TimeUnit.SECONDS)
      200 to reply(Protocol.CHAT,"SLOW_DONE")
     }
     prompt.contains("FOLLOW_UP") -> {
      followUpDispatched.countDown()
      releaseSlow.countDown()
      200 to reply(Protocol.CHAT,"FOLLOW_UP_DONE")
     }
     else -> 200 to reply(Protocol.CHAT,"FAST_DONE")
    }
   } else when(parentStep.incrementAndGet()){
    1 -> 200 to reply(Protocol.CHAT,calls=listOf(call("dispatch_subagents",buildJsonObject{
     put("wait_mode","any")
     put("tasks",buildJsonArray{
      add(buildJsonObject{put("title","快组");put("task","FAST_CHILD")})
      add(buildJsonObject{put("title","慢组");put("task","SLOW_CHILD")})
     })
    })))
    2 -> {
     val toolOut=input(r).last{it.jsonObject.text("role")=="tool"}.jsonObject.text("content")
     assertTrue("expected FAST_DONE before SLOW_DONE: $toolOut",toolOut.contains("FAST_DONE") && !toolOut.contains("SLOW_DONE"))
     200 to reply(Protocol.CHAT,"快组已完成，继续派发下一步",calls=listOf(call("dispatch_subagents",buildJsonObject{
      put("wait_mode","all")
      put("tasks",buildJsonArray{
       add(buildJsonObject{put("title","后续组");put("task","FOLLOW_UP")})
      })
     })))
    }
    else -> 200 to reply(Protocol.CHAT,"全部子组已完成汇总")
   }
  }.use{server->
   val sink=Sink()
   Agent().run(server.config(),Workspace(temp.newFolder()),"持续工作流",emptyList(),sink)
   assertEquals(TaskState.COMPLETED,sink.states.last())
   assertEquals(3,sink.events.values.count{it.kind=="subagent" && it.status=="COMPLETED"})
   assertTrue(followUpDispatched.count==0L)
  }
 }
 @Test fun steerInterruptsMainWaitWithoutStoppingIndependentSubagents():Unit=runBlocking {
  val childStarted=CountDownLatch(1)
  val steerObservedByMain=CountDownLatch(1)
  val releaseChild=CountDownLatch(1)
  val parentStep=AtomicInteger()
  Server(Protocol.CHAT){r->
   if(child(r)){
    childStarted.countDown()
    releaseChild.await(8,TimeUnit.SECONDS)
    200 to reply(Protocol.CHAT,"BG_CHILD_SURVIVED")
   } else when(parentStep.incrementAndGet()){
    1 -> 200 to reply(Protocol.CHAT,calls=listOf(call("dispatch_subagents",buildJsonObject{
     put("wait_mode","all")
     put("tasks",buildJsonArray{
      add(buildJsonObject{put("title","后台审计");put("task","LONG_AUDIT")})
     })
    })))
    2 -> {
     val messages=input(r).toString()
     assertTrue("expected steer user message: $messages",messages.contains("先回答我别停子组"))
     assertTrue("expected subagent still running: $messages",messages.contains("后台审计"))
     steerObservedByMain.countDown()
     releaseChild.countDown()
     200 to reply(Protocol.CHAT,"收到新指令，后台子组仍在运行")
    }
    else -> {
     val messages=input(r).toString()
     assertTrue("expected surviving child result: $messages",messages.contains("BG_CHILD_SURVIVED"))
     200 to reply(Protocol.CHAT,"后台子组已完成并汇总")
    }
   }
  }.use{server->
   val sink=Sink()
   val agent=Agent()
   val job=launch(Dispatchers.Default){agent.run(server.config(),Workspace(temp.newFolder()),"开始并行审计",emptyList(),sink)}
   try {
    withTimeout(5_000){while(childStarted.count>0)delay(20)}
    assertTrue(agent.steer("先回答我别停子组"))
    withTimeout(5_000){while(steerObservedByMain.count>0)delay(20)}
    withTimeout(8_000){job.join()}
    assertEquals(TaskState.COMPLETED,sink.states.last())
    assertEquals(1,sink.events.values.count{it.kind=="subagent" && it.status=="COMPLETED" && it.text.contains("BG_CHILD_SURVIVED")})
    assertEquals(0,sink.events.values.count{it.kind=="subagent" && it.status=="CANCELLED"})
    assertTrue(sink.events.values.any{it.kind=="user" && it.text.contains("先回答我别停子组")})
   } finally {
    releaseChild.countDown()
    job.cancelAndJoin()
   }
  }
 }

 @Test fun persistedSubagentsSurviveAcrossTurnsAndCanBeReadById():Unit=runBlocking {
  val persistedId="sub-persisted-1"
  val longReport="第一部分关键发现：主模块入口在 App.kt:42。\n"+"证据行".repeat(600)+"\n最终结论：验证通过。"
  val sink=Sink()
  sink.events[persistedId]=Sink.Entry("subagent","子智能体 · 架构审计",longReport,"COMPLETED")
  val mainTurns=AtomicInteger()
  Server { r ->
   when(mainTurns.incrementAndGet()){
    1 -> {
     assertTrue("parent should see persisted subagent index",firstUser(r).contains(persistedId))
     200 to reply(Protocol.CHAT,calls=listOf(call("wait_subagents",buildJsonObject{put("wait_mode","any")})))
    }
    2 -> {
     val waitText=input(r).last().jsonObject.text("content")
     val waitObj=Json.parseToJsonElement(waitText).jsonObject
     assertEquals("SYNCED",waitObj.text("status"))
     assertEquals(1,waitObj["persisted_count"]?.jsonPrimitive?.int)
     assertTrue(waitText.contains(persistedId))
     200 to reply(Protocol.CHAT,calls=listOf(call("read_subagent",buildJsonObject{put("id",persistedId);put("offset",0);put("max_chars",500)})))
    }
    3 -> {
     val page1=Json.parseToJsonElement(input(r).last().jsonObject.text("content")).jsonObject
     assertEquals(persistedId,page1.text("id"))
     assertEquals("COMPLETED",page1.text("status"))
     assertTrue(page1.text("content").contains("第一部分关键发现"))
     val next=page1["next_offset"]!!.jsonPrimitive.int
     assertTrue(next>0)
     200 to reply(Protocol.CHAT,calls=listOf(call("read_subagent",buildJsonObject{put("id",persistedId);put("offset",next);put("max_chars",4000)})))
    }
    else -> {
     val page2=Json.parseToJsonElement(input(r).last().jsonObject.text("content")).jsonObject
     assertTrue(page2.text("content").contains("最终结论：验证通过"))
     200 to reply(Protocol.CHAT,"已从持久化子组档案完整恢复进度")
    }
   }
  }.use{ server ->
   Agent().run(server.config(),Workspace(temp.newFolder()),"继续查看子组结果",emptyList(),sink)
    assertFalse(sink.history.filter{it.role=="user"}.any{it.content.contains(persistedId)})
    assertFalse(sink.history.any{it.content.contains("[本会话已持久化保存的子组记录")})
   assertEquals(TaskState.COMPLETED,sink.states.last())
  }
 }

 @Test fun subagentFailurePreservesPartialProgressNotes():Unit=runBlocking {
  val childTurns=AtomicInteger()
  Server { r ->
   if(child(r)){
    if(childTurns.incrementAndGet()==1){
     200 to reply(Protocol.CHAT,"阶段发现：已定位入口文件 Main.kt 第 12 行存在锁竞争。",calls=listOf(call("read_file",buildJsonObject{put("path","Main.kt")})))
    } else {
     400 to """{"error":{"message":"bad upstream"}}"""
    }
   } else {
    if(hasResult(r)){
     val toolText=input(r).last().jsonObject.text("content")
     assertTrue("expected preserved progress in failed subagent result: $toolText",toolText.contains("阶段发现：已定位入口文件 Main.kt"))
     200 to reply(Protocol.CHAT,"已保留子组中止前的阶段发现")
    } else 200 to reply(Protocol.CHAT,calls=listOf(dispatch("锁竞争排查")))
   }
  }.use{ server ->
   val w=Workspace(temp.newFolder());w.write("Main.kt","fun main(){}\n")
   val sink=Sink()
   Agent().run(server.config(),w,"排查锁竞争",emptyList(),sink)
   assertEquals(TaskState.COMPLETED,sink.states.last())
   val sub=sink.events.values.single{it.kind=="subagent"}
   assertEquals("FAILED",sub.status)
   assertTrue(sub.text.contains("阶段发现：已定位入口文件 Main.kt"))
  }
 }

 @Test fun subagentReceivesCurrentTurnPictures():Unit=runBlocking {
  val fakeJpeg=byteArrayOf((-1).toByte(),(-40).toByte(),1,2,3,(-1).toByte(),(-39).toByte())
  val childSawImage=AtomicInteger()
  Server { r ->
   if(child(r)){
    if(r.toString().contains("data:image/jpeg;base64,")) childSawImage.incrementAndGet()
    200 to reply(Protocol.CHAT,"子组已看图完成分析")
   } else if(hasResult(r)) 200 to reply(Protocol.CHAT,"主控汇总完毕")
   else 200 to reply(Protocol.CHAT,calls=listOf(dispatch("识图分析")))
  }.use{ server ->
   val w=Workspace(temp.newFolder())
   val photoRef=ImageReference.newPhoto("jpg")
   val bundle=ReferenceBundle.read(w,listOf(photoRef),imageReader={TurnPicture(fakeJpeg)})
   val sink=Sink()
   Agent().run(server.config(),w,"分析截图",listOf(photoRef),sink,prepared=bundle)
   assertEquals(TaskState.COMPLETED,sink.states.last())
   assertTrue("child should receive turn pictures",childSawImage.get()>0)
  }
 }

 @Test fun resumeFromInterruptedSubagentInheritsSavedProgressAndLiveReadWorks():Unit=runBlocking {
  val childTurns=AtomicInteger()
  val childToolDone=CountDownLatch(1)
  val releaseRunningChild=CountDownLatch(1)
  val parentTurns=AtomicInteger()
  var resumedPromptSeen=""
  var liveReadContent=""
  Server { r ->
   if(child(r)){
    val userPrompt=firstUser(r)
    when {
     userPrompt.contains("LIVE_PROGRESS_CHECK") -> {
      if(!hasResult(r)) {
       200 to reply(Protocol.CHAT,"阶段进展：准备读取 Core.kt",calls=listOf(call("read_file",buildJsonObject{put("path","Core.kt")})))
      } else {
       childToolDone.countDown()
       releaseRunningChild.await(5,TimeUnit.SECONDS)
       200 to reply(Protocol.CHAT,"实时子组分析完毕")
      }
     }
     userPrompt.contains("续做已有子组进度") -> {
      resumedPromptSeen=userPrompt
      200 to reply(Protocol.CHAT,"基于原进度补齐了最终结论：已完成闭环")
     }
     else -> {
      if(childTurns.incrementAndGet()==1){
       200 to reply(Protocol.CHAT,"已定位锁竞争在 Core.kt:8",calls=listOf(call("read_file",buildJsonObject{put("path","Core.kt")})))
      } else {
       400 to """{"error":{"message":"upstream interrupted"}}"""
      }
     }
    }
   } else when(parentTurns.incrementAndGet()){
    1 -> 200 to reply(Protocol.CHAT,calls=listOf(call("dispatch_subagents",buildJsonObject{
     put("wait_mode","none")
     put("tasks",buildJsonArray{
      add(buildJsonObject{put("title","实时子组");put("task","LIVE_PROGRESS_CHECK")})
     })
    })))
    2 -> {
     childToolDone.await(5,TimeUnit.SECONDS)
     val runningId=Json.parseToJsonElement(input(r).last().jsonObject.text("content")).jsonObject
      .array("running_subagents").first().jsonObject.text("id")
     200 to reply(Protocol.CHAT,calls=listOf(call("read_subagent",buildJsonObject{put("id",runningId)})))
    }
    3 -> {
     liveReadContent=input(r).last().jsonObject.text("content")
     releaseRunningChild.countDown()
     200 to reply(Protocol.CHAT,calls=listOf(call("wait_subagents",buildJsonObject{put("wait_mode","all")})))
    }
    4 -> 200 to reply(Protocol.CHAT,calls=listOf(dispatch("首轮中断任务")))
    5 -> {
     val failedId=Json.parseToJsonElement(input(r).last().jsonObject.text("content")).jsonObject
      .array("results").first().jsonObject.text("id")
     200 to reply(Protocol.CHAT,calls=listOf(call("dispatch_subagents",buildJsonObject{
      put("wait_mode","all")
      put("tasks",buildJsonArray{
       add(buildJsonObject{
        put("title","续做中断任务")
        put("task","基于既有发现继续完成最终验证")
        put("resume_from",failedId)
       })
      })
     })))
    }
    else -> 200 to reply(Protocol.CHAT,"已读取运行中进度并成功续做中断子组")
   }
  }.use{ server ->
   val w=Workspace(temp.newFolder());w.write("Core.kt","fun core(){ /* CORE_MARKER */ }\n")
   val sink=Sink()
   Agent().run(server.config(),w,"验证子组进度读取与续做",emptyList(),sink)
   assertEquals(TaskState.COMPLETED,sink.states.last())
   assertTrue("live read_subagent should contain live progress or tool findings: $liveReadContent",
    liveReadContent.contains("准备读取 Core.kt") || liveReadContent.contains("CORE_MARKER"))
   assertTrue("resumed child should receive preserved findings: $resumedPromptSeen",
    resumedPromptSeen.contains("已定位锁竞争在 Core.kt:8") && resumedPromptSeen.contains("CORE_MARKER"))
  }
 }
}
