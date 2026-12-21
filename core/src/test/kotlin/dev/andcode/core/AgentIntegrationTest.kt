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
import java.util.concurrent.atomic.AtomicInteger

class AgentIntegrationTest {
 @get:Rule val temp=TemporaryFolder()
 private class Sink:AgentSink {
  val eventStates=mutableMapOf<String,String>()
  val prefaces=mutableListOf<String>();val completedReplies=mutableListOf<String>();val kinds=mutableMapOf<String,String>()
  val drafts=mutableListOf<PatchDraft>();val states=mutableListOf<TaskState>();val messages=mutableListOf<List<Message>>();val events=mutableMapOf<String,String>();val reportedUsage=mutableListOf<Int>()
  override suspend fun state(state:TaskState,detail:String){states+=state}
  override suspend fun event(kind:String,title:String,detail:String,status:String,patchId:String):String=newId().also{events[it]=detail;kinds[it]=kind}
  override suspend fun updateEvent(id:String,detail:String,status:String){eventStates[id]=status;events[id]=detail;if(kinds[id]=="assistant"&&status=="COMPLETED")completedReplies+=detail}
  override suspend fun finishToolPreface(id:String,detail:String){prefaces+=detail;events[id]=detail;kinds[id]="assistant_step"}
  override suspend fun patch(draft:PatchDraft){drafts+=draft}
  override suspend fun revisePatch(id:String,draft:PatchDraft){val i=drafts.indexOfFirst{it.id==id};check(i>=0);drafts[i]=draft}
  override suspend fun history(messages:List<Message>){this.messages+=messages.toList()}
  override suspend fun contextUsage(inputTokens:Int?){if(inputTokens!=null)reportedUsage+=inputTokens}
  override fun delta(eventId:String,text:String){}
 }
 private class Server(val responses:List<Pair<Int,String>>):AutoCloseable {
  val requests=Collections.synchronizedList(mutableListOf<JsonObject>());val headers=Collections.synchronizedList(mutableListOf<String>())
  val identities=Collections.synchronizedList(mutableListOf<Map<String,List<String>>>())
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0);val index=AtomicInteger()
  init{server.createContext("/"){e->
   val body=e.requestBody.use{it.readBytes().toString(Charsets.UTF_8)}
   if(body.isNotBlank())requests+=Json.parseToJsonElement(body).jsonObject
   headers+=e.requestHeaders.getFirst("Authorization").orEmpty()
   identities+=e.requestHeaders.entries.associate{it.key.lowercase() to it.value.toList()}
    .filterKeys{it in setOf("user-agent","x-app","anthropic-version","x-stainless-package-version","x-stainless-runtime-version","originator","version") || it.startsWith("x-codex-") || it.startsWith("x-andcode-")}
   val response=responses.getOrElse(index.getAndIncrement()){500 to "unexpected call"};val bytes=response.second.toByteArray()
   e.responseHeaders.add("Content-Type",if(response.second.startsWith("data:"))"text/event-stream" else "application/json")
   e.sendResponseHeaders(response.first,bytes.size.toLong());e.responseBody.use{it.write(bytes)}
  };server.start()}
  val url get()="http://127.0.0.1:${server.address.port}/proxy/v1"
  override fun close(){server.stop(0)}
 }
 private fun config(server:Server,protocol:Protocol=Protocol.CHAT)=ApiConfig("id","mock",server.url,"mock-model",protocol,"fake-test-key")

 private fun assertClientIdentity(server:Server){
  val expected=mapOf(
   "user-agent" to listOf("claude-cli/2.1.346 (external, sdk-cli)"),
   "x-app" to listOf("cli"),
   "anthropic-version" to listOf("2023-06-01"),
   "x-stainless-package-version" to listOf("0.128.0"),
   "x-stainless-runtime-version" to listOf("v26.12.1")
  )
  assertTrue(server.identities.isNotEmpty())
  server.identities.forEach{assertEquals(expected,it)}
 }
 private fun call(id:String,name:String,args:JsonObject)=ToolCall(id,name,args.toString())
 private fun chat(text:String="",calls:List<ToolCall> = emptyList())=buildJsonObject {
  put("choices",buildJsonArray{add(buildJsonObject{put("finish_reason",if(calls.isEmpty())"stop" else "tool_calls");put("message",buildJsonObject{
   put("role","assistant");put("content",text);put("tool_calls",buildJsonArray{calls.forEach{c->add(buildJsonObject{put("id",c.id);put("type","function");put("function",buildJsonObject{put("name",c.name);put("arguments",c.arguments)})})}})
  })})})
 }.toString()
 private fun responses(calls:List<ToolCall> = emptyList(),text:String="")=buildJsonObject{
  put("status","completed");put("output",buildJsonArray{
   add(buildJsonObject{put("type","reasoning");put("encrypted_content","opaque-reasoning")})
   calls.forEach{c->add(buildJsonObject{put("type","function_call");put("call_id",c.id);put("name",c.name);put("arguments",c.arguments)})}
   if(text.isNotBlank())add(buildJsonObject{put("type","message");put("role","assistant");put("content",buildJsonArray{add(buildJsonObject{put("type","output_text");put("text",text)})})})
  })
 }.toString()
 private fun conflictingReply(text:Boolean=true):String=buildString {
  fun frame(s:String){append("data: ").append(s).append("\n\n")}
  if(text)frame("""{"type":"response.output_text.delta","delta":"已查看。"}""")
  frame("""{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","id":"a","call_id":"unsafe-first","name":"list_files","arguments":"{}"}}""")
  frame("""{"type":"response.output_item.added","output_index":1,"item":{"type":"function_call","id":"b","call_id":"bad-id","name":"read_file"}}""")
  frame("""{"type":"response.output_item.done","output_index":1,"item":{"type":"function_call","id":"b","call_id":"bad-id","name":"list_files","arguments":"{}"}}""")
  if(text)frame("""{"type":"response.output_text.delta","delta":"接下来核对。"}""")
  frame("""{"type":"response.completed","response":{"status":"completed"}}""")
 }
 @Test fun conflictingBatchDrainsTextAndResumesOnceWithoutExecutingItsTools():Unit=runBlocking {
  Server(listOf(200 to conflictingReply(),200 to responses(text="已查看。接下来核对。结果正常。"))).use { server ->
   val sink=Sink()
   Agent(ApiClient(retryDelay={})).run(config(server,Protocol.RESPONSES),Workspace(temp.newFolder()),"检查",emptyList(),sink)
   assertEquals(TaskState.COMPLETED,sink.states.last())
   assertEquals(2,server.requests.size)
   assertEquals(listOf("已查看。接下来核对。结果正常。"),sink.completedReplies)
   val followup=server.requests.last().array("input").toString()
   assertTrue("已查看。接下来核对。" in followup && "整批均未执行" in followup)
   assertFalse("bad-id" in followup || "unsafe-first" in followup)
   assertFalse(sink.kinds.containsValue("list_files"))
   assertFalse(sink.messages.flatten().any{it.role=="tool" || it.calls.isNotEmpty() || "整批均未执行" in it.content})
  }
 }
 @Test fun conflictingBatchWithNoTextAcceptsOnlyNewValidatedTools():Unit=runBlocking {
  Server(listOf(200 to conflictingReply(false),200 to responses(listOf(ToolCall("fresh","list_files","{}"))),200 to responses(text="好了"))).use { server ->
   val sink=Sink()
   Agent(ApiClient(retryDelay={})).run(config(server,Protocol.RESPONSES),Workspace(temp.newFolder()),"检查",emptyList(),sink)
   assertEquals(TaskState.COMPLETED,sink.states.last())
   assertEquals(3,server.requests.size)
   assertEquals(listOf("fresh"),sink.messages.last().filter{it.role=="tool"}.map{it.callId})
  }
 }
 @Test fun conflictingBatchHonoursStopAndRetryBudget():Unit=runBlocking {
  for(mode in listOf("stop","disabled","repeat","exhausted","noProgress")) {
   val replies=when(mode){"exhausted"->listOf(503 to "busy",200 to conflictingReply(),200 to responses(text="结果正常。"));"noProgress"->listOf(200 to conflictingReply(),200 to responses(text="已查看。接下来核对。"));else->List(3){200 to conflictingReply()}}
    Server(replies).use { server ->
    val sink=Sink();val stop=TaskStopSignal()
    val policy=when(mode){"disabled"->RetryPolicy.forMinutes(0);"exhausted"->RetryPolicy(maxAttempts=2,baseDelayMillis=0,maxDelayMillis=0,maxWaitMillis=1_000);else->RetryPolicy().persistent()}
    Agent(ApiClient(policy,{if(mode=="stop")stop.request()}),stop=stop).run(config(server,Protocol.RESPONSES),Workspace(temp.newFolder()),"检查",emptyList(),sink)
    assertEquals(when(mode){"stop","disabled"->1;"repeat"->2;"exhausted"->3;else->2},server.requests.size)
    assertEquals(when(mode){"stop"->TaskState.CANCELLED;"exhausted"->TaskState.COMPLETED;else->TaskState.FAILED},sink.states.last())
    assertFalse(sink.kinds.containsValue("list_files"))
    if(mode!="noProgress")assertTrue(sink.messages.last().last().content.contains("接下来核对。"))
   }
  }
 }
 @Test fun deviceToolsFollowGrantsAndLeaveReadOnlyModesUnchanged(){
  val all=PhoneAccess(true,true,true)
  fun names(a:PhoneAccess,child:Boolean=false,plan:Boolean=false)=Agent.tools(false,false,child,false,plan,a).map{it.jsonObject.obj("function").text("name")}.toSet()
  val base=names(PhoneAccess());assertFalse("curl" in base);assertFalse("phone_use" in base)
  assertEquals(base+"curl",names(PhoneAccess(curl=true)));assertEquals(base+"phone_use",names(PhoneAccess(screen=true)))
  assertEquals(base+setOf("phone_use","curl"),names(all));assertFalse("curl" in names(all,plan=true));assertFalse("phone_use" in names(all,child=true))
  assertFalse("\"screenshot\"" in Agent.tools(access=PhoneAccess(screen=true)).toString());assertTrue("\"screenshot\"" in Agent.tools(access=all).toString())
 }
 @Test fun phoneImageSentOnlyOnceAndNeverStoredInEitherProtocol():Unit=runBlocking{
  for(protocol in listOf(Protocol.CHAT,Protocol.RESPONSES)){
   val call=ToolCall("snap","phone_use","""{"action":"screenshot"}""")
   val transfer=ToolCall("transfer","curl","""{"url":"https://example.org/?hidden=yes","method":"POST","body":"USER_BODY"}""")
   fun response(c:ToolCall?)=200 to (if(protocol==Protocol.CHAT)chat("received",listOfNotNull(c)) else responses(listOfNotNull(c),"received"))
   Server(listOf(response(call),response(transfer),response(null))).use{server->
    val sink=Sink();val device=object:PhoneTools{
     override val access=PhoneAccess(true,true,true)
     override suspend fun phone(args:JsonObject)=PhoneResult("截图完成","SCREEN_TEXT","U0NSRUVO")
     override suspend fun curl(request:BackgroundCurl):String{assertEquals("POST",request.method);return "HTTP 200 / DEMO"}
    }
    Agent().run(config(server,protocol),Workspace(temp.newFolder()),"查看界面并调用指定接口",emptyList(),sink,phoneTools=device)
    assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(3,server.requests.size)
    val second=server.requests[1].toString();assertTrue("SCREEN_TEXT" in second);assertTrue("data:image/jpeg;base64,U0NSRUVO" in second)
    val blocks=server.requests[1].array(if(protocol==Protocol.CHAT)"messages" else "input").last().jsonObject.array("content")
    assertEquals(if(protocol==Protocol.CHAT)"image_url" else "input_image",blocks.last().jsonObject.text("type"))
    val last=server.requests.last().toString();assertTrue("HTTP 200 / DEMO" in last)
    for(phrase in listOf("SCREEN_TEXT","U0NSRUVO","USER_BODY","hidden=yes")){
     assertFalse(phrase in last);assertFalse(phrase in messagesJson(sink.messages.flatten()));assertFalse(sink.events.values.any{phrase in it})
    }
    val curlHistoryArgs=sink.messages.flatten().flatMap{it.calls}.first{it.name=="curl"}.arguments
    assertTrue("https://example.org/" in curlHistoryArgs)
    assertFalse("hidden=yes" in curlHistoryArgs)
   }
  }
 }
 @Test fun deviceCallsCannotRunWithMissingGrant():Unit=runBlocking{
  val calls=listOf(ToolCall("c","curl","""{"url":"https://example.org"}"""),ToolCall("s","phone_use","""{"action":"screenshot"}"""))
  Server(listOf(200 to chat(calls=calls),200 to chat("请授权"))).use{server->
   val sink=Sink();val device=object:PhoneTools{
    override val access=PhoneAccess(screen=true)
    override suspend fun phone(args:JsonObject):PhoneResult=throw AssertionError()
    override suspend fun curl(request:BackgroundCurl):String=throw AssertionError()
   }
   Agent().run(config(server),Workspace(temp.newFolder()),"测试权限",emptyList(),sink,phoneTools=device)
   assertEquals(2,sink.messages.last().count{it.role=="tool" && it.content.startsWith("工具失败")})
  }
 }
 @Test fun agentSearchesTheWebThenReadsAndReturnsSourceUrl()=runBlocking{
  val provider=object:WebSearchProvider {
   override suspend fun search(query:String,engine:SearchEngine,limit:Int)=listOf(WebResult("Current release","https://example.org/releases","Release announcement"))
   override suspend fun open(url:String)="标题：Current release\\nURL：$url\\n正文：最新版本 4.2"
  }
  val searchCall=call("web1","web_search",buildJsonObject{put("query","current project version");put("engine","ALL")})
  val openCall=call("web2","web_open",buildJsonObject{put("url","https://example.org/releases")})
  Server(listOf(200 to chat(calls=listOf(searchCall)),200 to chat(calls=listOf(openCall)),200 to chat("最新版本是 4.2，来源：https://example.org/releases"))).use{server->
   val sink=Sink();Agent(webSearch=provider).run(config(server),Workspace(temp.newFolder()),"查询当前项目版本",emptyList(),sink)
   assertEquals(3,server.requests.size)
   assertTrue(sink.messages.flatMap{it}.any{it.role=="tool"&&it.content.contains("https://example.org/releases")})
   assertTrue(sink.completedReplies.last().contains("https://example.org/releases"))
   assertTrue("web_search" in Agent.tools(workDirectory=false).map{it.jsonObject.obj("function").text("name")})
  }
 }
 @Test fun bypassAppliesSingleAndBatchBeforeCommand():Unit=runBlocking{
  val w=Workspace(temp.newFolder());w.write("note.txt","a")
  fun change(path:String,old:String,next:String)=buildJsonObject{put("path",path);put("old_text",old);put("new_text",next);put("create",old.isEmpty())}
  val calls=listOf(call("a","propose_patch",change("note.txt","a","b")),
   call("b","propose_patches",buildJsonObject{put("changes",buildJsonArray{add(change("note.txt","b","c"));add(change("extra.txt","","d"))})}),
   call("c","run_command",buildJsonObject{put("command","true")}))
  val stored=Sink();val sink=object:AgentSink by stored{
   override suspend fun applyPatch(id:String){val d=stored.drafts.single{it.id==id};w.write(d.path,Patches.checkApply(w,d))}
   override suspend fun applyBatch(drafts:List<PatchDraft>,checkActive:()->Unit){
    checkActive();drafts.forEach{Patches.checkApply(w,it)};stored.patches(drafts);drafts.forEach{applyPatch(it.id)}
   }
  }
  var ran=false
  val coding=object:CodingRuntime{override suspend fun run(request:CommandRequest,patches:List<PatchDraft>,output:suspend(String)->Unit):String{
   assertTrue(patches.isEmpty());assertEquals("c",w.read("note.txt"));assertEquals("d",w.read("extra.txt"));ran=true;return """{"state":"COMPLETED","exit_code":0}"""
  }}
  Server(listOf(200 to chat(calls=calls),200 to chat("完成"))).use{server->
   Agent().run(config(server),w,"更新并检查",emptyList(),sink,coding=coding)
   assertTrue(ran);assertEquals(TaskState.COMPLETED,stored.states.last());assertTrue("默认免审批" in server.requests.first().toString())
   assertTrue(stored.messages.last().any{it.role=="tool"&&"APPLIED" in it.content});assertFalse("WAITING_APPROVAL" in stored.eventStates.values)
  }
 }
 @Test fun sameFileBatchStagesOneDraftAndRejectsAnOverlappingBatch():Unit=runBlocking {
  fun edit(path:String,old:String,next:String)=buildJsonObject{put("path",path);put("old_text",old);put("new_text",next)}
  fun batch(vararg edits:JsonObject)=call("edits","propose_patches",buildJsonObject{put("changes",JsonArray(edits.toList()))})
  for(overlap in listOf(false,true)){
   val w=Workspace(temp.newFolder());w.write("a.txt","left and right");w.write("b.txt","keep")
   val edit=batch(edit("a.txt","right","R"),edit("b.txt","keep","ok"),edit(w.resolve("a.txt").absolutePath,if(overlap)"and right" else "left","L"))
   val sink=Sink()
   Server(listOf(200 to chat(calls=listOf(edit)),200 to chat("完成"))).use{server->
    Agent().run(config(server),w,"修改",emptyList(),sink,manualApproval=true)
   }
   assertEquals("left and right",w.read("a.txt"));assertEquals("keep",w.read("b.txt"))
   if(overlap){assertTrue(sink.drafts.isEmpty());assertTrue(sink.messages.last().any{it.role=="tool" && "重叠" in it.content})}
   else {
    assertEquals(listOf("a.txt","b.txt"),sink.drafts.map{it.path});assertEquals("L and R",sink.drafts.first().after)
    val result=Json.parseToJsonElement(sink.messages.last().single{it.role=="tool"}.content).jsonObject
    assertEquals(sink.drafts.map{it.id},result.array("patches").map{it.jsonObject.text("patch_id")})
   }
  }
 }
 @Test fun chatAgentReadsThenProposesWithoutModifyingWorkspace()=runBlocking{
  val read=call("r1","read_file",buildJsonObject{put("path","main.kt")})
  val edit=call("p1","propose_patch",buildJsonObject{put("path","main.kt");put("old_text","old");put("new_text","new")})
  Server(listOf(200 to chat(calls=listOf(read)),200 to chat(calls=listOf(edit)),200 to chat("已生成补丁，等待审查"))).use{server->
   val w=Workspace(temp.newFolder());w.write("main.kt","old\n");val sink=Sink();Agent().run(config(server),w,"修改文件",emptyList(),sink,manualApproval=true)
   assertTrue("命令和补丁均等待用户逐项审批" in server.requests.first().toString());assertFalse("默认免审批" in server.requests.first().toString())
   assertEquals("old\n",w.read("main.kt"));assertEquals("new\n",sink.drafts.single().after);assertEquals(TaskState.WAITING_APPROVAL,sink.states.last())
   assertEquals(3,server.requests.size);assertTrue(server.requests.last().toString().contains("tool_call_id"));assertTrue(server.headers.all{it=="Bearer fake-test-key"})
   assertClientIdentity(server)
  }
 }
 @Test fun responsesAgentKeepsReasoningAndToolCallOutput()=runBlocking{
  val c=call("c1","list_files",buildJsonObject{})
  Server(listOf(200 to responses(listOf(c)),200 to responses(text="分析完成"))).use{server->
   val w=Workspace(temp.newFolder());w.write("file.kt","content");val sink=Sink();Agent().run(config(server,Protocol.RESPONSES),w,"分析",emptyList(),sink)
   assertEquals(TaskState.COMPLETED,sink.states.last());assertTrue(server.requests.last().toString().contains("opaque-reasoning"));assertTrue(server.requests.last().toString().contains("function_call_output"));assertTrue(sink.drafts.isEmpty());assertClientIdentity(server)
  }
 }
 @Test fun agentUsesGlobAndGrepToolsWithoutShellExecution()=runBlocking{
  val glob=call("g1","glob",buildJsonObject{put("pattern","**/*.kt")})
  val grep=call("g2","grep",buildJsonObject{put("pattern","needle");put("path_glob","**/*.kt")})
  Server(listOf(200 to chat(calls=listOf(glob)),200 to chat(calls=listOf(grep)),200 to chat("找到了源码匹配"))).use{server->
   val w=Workspace(temp.newFolder());w.write("src/Main.kt","val needle = true\n");val sink=Sink();Agent().run(config(server),w,"查找 needle",emptyList(),sink)
   assertEquals(3,server.requests.size)
   assertTrue(sink.events.values.any{it.contains("src/Main.kt")})
   assertTrue(sink.events.values.any{it.contains("src/Main.kt:1:5: val needle")})
   val names=Agent.tools().map{it.jsonObject.obj("function").text("name")}.toSet()
   assertTrue("glob" in names);assertTrue("grep" in names);assertFalse("bash" in names)
  }
 }
 @Test fun agentReadsAndCitesFilesOverPrevious512KiBLimit()=runBlocking{
  val read=call("r1","read_file",buildJsonObject{put("path","settings.gradle.kts");put("start_line",540);put("max_lines",5)})
  Server(listOf(200 to chat(calls=listOf(read)),200 to chat("已读取尾部配置"))).use{server->
   val w=Workspace(temp.newFolder());val text=buildString{repeat(539){append("line-$it ").append('x'.toString().repeat(1000)).append('\n')};append("include(\":app\")\n")};w.writeFileBytes("settings.gradle.kts",text.toByteArray())
   val sink=Sink();Agent().run(config(server),w,"读取 Gradle 配置",emptyList(),sink)
   assertTrue(sink.messages.flatMap{it}.any{it.role=="tool" && it.content.contains("include(\":app\")")})
  }
 }
 @Test fun unsupportedExecutionToolIsRefusedAndNeverProposesChanges()=runBlocking{
  val shell=call("bad","execute",buildJsonObject{put("command","touch hacked")})
  Server(listOf(200 to chat(calls=listOf(shell)),200 to chat("没有可用执行环境"))).use{server->val w=Workspace(temp.newFolder());val sink=Sink();Agent().run(config(server),w,"run",emptyList(),sink);assertFalse(w.resolve("hacked").exists());assertTrue(sink.drafts.isEmpty());assertTrue(sink.events.values.any{it.contains("未提供此工具")})}
 }
 @Test fun secretInPatchArgumentsIsBlocked()=runBlocking{
  val c=call("bad","propose_patch",buildJsonObject{put("path","leak.txt");put("old_text","");put("new_text","fake-test-key");put("create",true)})
  Server(listOf(200 to chat(calls=listOf(c)),200 to chat("已拒绝密钥补丁"))).use{server->val w=Workspace(temp.newFolder());val sink=Sink();Agent().run(config(server),w,"task",emptyList(),sink);assertTrue(sink.drafts.isEmpty());assertNull(w.snapshot("leak.txt"));assertTrue(sink.events.values.none{it.contains("fake-test-key")})}
 }
 @Test fun sensitiveReferencesFailBeforeMakingNetworkRequest()=runBlocking{
  Server(emptyList()).use{server->val w=Workspace(temp.newFolder());val sink=Sink();Agent().run(config(server),w,"read",listOf(".env"),sink);assertEquals(TaskState.FAILED,sink.states.last());assertEquals(0,server.requests.size)}
 }
 @Test fun realConnectionTestActuallySendsRequestAndRedactsProviderEcho()=runBlocking{
  Server(listOf(200 to chat("OK fake-test-key"))).use{server->
   val result=ApiClient().test(config(server))
   assertEquals(1,server.requests.size);assertTrue(result.contains("OK"));assertFalse(result.contains("fake-test-key"))
   assertClientIdentity(server)
  }
 }
 @Test fun codexIdentityCoversModelsBothProtocolsAndRetries():Unit=runBlocking {
  val client=ApiClient(retryDelay={})
  for(protocol in listOf(Protocol.CHAT,Protocol.RESPONSES)){
   val reply=if(protocol==Protocol.CHAT)chat("OK") else responses(text="OK")
   Server(listOf(200 to """{"data":[{"id":"one"}]}""",503 to "{}",200 to reply)).use{server->
    val c=ApiConfig("id","mock",server.url,"one",protocol,"fake-test-key",identity=ApiIdentity.CODEX)
    assertEquals(listOf("one"),client.models(c));assertTrue(client.test(c).contains("OK"))
    assertEquals(3,server.identities.size)
    val window=server.identities.first().getValue("x-codex-window-id").single()
    assertEquals(window,java.util.UUID.fromString(window).toString())
    val expected=mapOf("user-agent" to listOf("codex_cli_rs/0.171.0 (Ubuntu 22.4.0; x86_64) xterm-256color"),
     "originator" to listOf("codex_cli_rs"),"version" to listOf("0.171.0"),"x-codex-window-id" to listOf(window))
    server.identities.forEach{assertEquals(expected,it)}
    assertTrue(server.headers.all{it=="Bearer fake-test-key"});assertEquals(server.requests.first(),server.requests.last())
   }
  }
 }
 @Test fun switchingIdentitiesOnOneClientDoesNotMixHeaders():Unit=runBlocking {
  val client=ApiClient(retryDelay={});val custom=ApiIdentity(ApiIdentity.Kind.CUSTOM,"Example-Study/4.0 (Android; arm64)")
  Server(List(4){200 to chat("OK")}).use{server->
   for(identity in listOf(ApiIdentity.CODEX,custom,ApiIdentity.CLAUDE,custom)){
    val c=ApiConfig("id","mock",server.url,"mock-model",Protocol.CHAT,"fake-test-key",identity=identity)
    val sink=Sink();Agent(client).run(c,Workspace(temp.newFolder()),"你好",emptyList(),sink)
    assertEquals(TaskState.COMPLETED,sink.states.last())
   }
   val expected=mapOf("user-agent" to listOf(custom.userAgent))
   assertEquals(expected,server.identities[1]);assertEquals(expected,server.identities[3])
   assertEquals("codex_cli_rs",server.identities[0]["originator"]?.single())
   assertEquals(5,server.identities[2].size);assertEquals("cli",server.identities[2]["x-app"]?.single())
   assertTrue(server.requests.none{custom.userAgent in it.toString()})
  }
 }
 @Test fun customIdentityRejectsEmptyAndBrokenHeaderValues(){
  for(raw in listOf("", "   ", "two\r\nlines", "a\tb", "bad\u0000", "客户端")){
   assertTrue(runCatching{ApiIdentity(ApiIdentity.Kind.CUSTOM,raw)}.isFailure)
  }
  assertEquals("Study/1.2",ApiIdentity(ApiIdentity.Kind.CUSTOM," Study/1.2 ").userAgent)
 }
 @Test fun claudeCliHeadersSurviveRetriesOnBothProtocols()=runBlocking {
  for(protocol in listOf(Protocol.CHAT,Protocol.RESPONSES)){
   val ok=if(protocol==Protocol.CHAT)chat("OK") else responses(text="OK")
   Server(listOf(503 to "{}",200 to ok)).use{server->
    val result=ApiClient(retryDelay={}).test(config(server,protocol))
    assertTrue(result.contains("OK"));assertEquals(2,server.identities.size)
    assertClientIdentity(server)
    assertEquals(server.requests.first(),server.requests.last())
   }
  }
 }
 @Test fun blankHttp200ShowsDiagnosticInAssistantMessageAndTaskError()=runBlocking {
  Server(listOf(200 to "")).use{server->
   val sink=Sink()
   Agent(api=ApiClient(retryPolicy=RetryPolicy(maxAttempts=1),retryDelay={})).run(
    config(server),Workspace(temp.newFolder()),"请回答",emptyList(),sink
   )
   assertEquals(TaskState.FAILED,sink.states.last())
   val id=sink.kinds.entries.single{it.value=="assistant"}.key
   val message=sink.events[id].orEmpty()
   assertEquals("FAILED",sink.eventStates[id])
   assertTrue(message,message.contains("请求失败"))
   assertTrue(message,message.contains("HTTP 200"))
   assertTrue(message,message.contains("空白响应体"))
   assertEquals(1,server.requests.size)
  }
 }
 @Test fun httpAuthFailureHasActionableKindAndRedactedMessage()=runBlocking{
  Server(listOf(401 to """{"error":{"message":"bad fake-test-key"}}""")).use{server->try{ApiClient().test(config(server));fail("expected authentication failure")}catch(e:ApiFailure){assertEquals(FailureKind.AUTH,e.kind);assertFalse(e.message!!.contains("fake-test-key"))}}
 }
 @Test fun modelsEndpointReadsCompatibleList()=runBlocking{
  Server(listOf(200 to """{"data":[{"id":"one"},{"id":"two"},{"id":"one"}]}""")).use{server->assertEquals(listOf("one","two"),ApiClient().models(config(server)));assertEquals(1,server.headers.size);assertClientIdentity(server)}
 }
 @Test fun persistedHistoryRedactsNestedProtocolItemsAndCalls(){
  val config=ApiConfig("id","name","https://api.test/v1","model",Protocol.RESPONSES,"secret-key")
  val source=listOf(Message("assistant","secret-key",listOf(ToolCall("call","propose_patch","{\"new_text\":\"secret-key\"}")),items=listOf(buildJsonObject{put("type","reasoning");put("nested",buildJsonArray{add("secret-key")})})))
  val clean=messagesJson(redactedMessages(source,config));assertFalse(clean.contains("secret-key"));assertTrue(messagesJson(source).contains("secret-key"));assertEquals(1,parseMessages(clean).size)
 }
 @Test fun cancellationBackendNeverAdvertisesExecution()=runBlocking{
  val backend=UnavailableExecutionBackend();assertFalse(backend.available);try{backend.execute("echo test","."){};fail("must be unavailable")}catch(_:IllegalStateException){}
 }
 @Test fun workspaceDiagnosticsAndStructuredListingsReachTheModel():Unit=runBlocking {
  val info=call("info","workspace_info",buildJsonObject{})
  val list=call("list","list_files",buildJsonObject{})
  val glob=call("glob","glob",buildJsonObject{put("pattern","**/*")})
  Server(listOf(200 to chat(calls=listOf(info)),200 to chat(calls=listOf(list)),200 to chat(calls=listOf(glob)),200 to chat("源码已找到"))).use{server->
   val w=Workspace(temp.newFolder());w.write("src/Main.kt","source");val sink=Sink()
   Agent().run(config(server),w,"审计项目",emptyList(),sink,workspaceContext=WorkspaceContext("当前项目","已导入 1 个文件",true,"project-123"))
   val host=server.requests.first().array("messages").first().jsonObject.text("content");assertTrue(host.contains("project-123"));assertTrue(host.contains("当前项目"));assertFalse(host.contains(w.root.absolutePath));assertTrue(host.contains("文件按需读取"))
   val results=sink.messages.last().filter{it.role=="tool"};assertEquals(3,results.size);assertTrue(results.all{it.content.isNotBlank()})
   val listResult=Json.parseToJsonElement(results[1].content).jsonObject;assertEquals("src/Main.kt",listResult.array("paths").single().jsonPrimitive.content);assertEquals("READY",listResult.text("status"))
   assertEquals(listResult.array("paths"),Json.parseToJsonElement(results[2].content).jsonObject.array("paths"))
  }
 }
 @Test fun sourceListingDoesNotDependOnCandidateSnapshotSize():Unit=runBlocking {
  val list=call("list","list_files",buildJsonObject{})
  Server(listOf(200 to chat(calls=listOf(list)),200 to chat("列出了大文件工作区"))).use{server->
   val w=Workspace(temp.newFolder());val chunk=ByteArray(1024*1024)
   w.resolve("large-source.bin").outputStream().use{out->repeat(25){out.write(chunk)}}
   val sink=Sink();Agent().run(config(server),w,"列出工作区源码",emptyList(),sink)
   val listing=Json.parseToJsonElement(sink.messages.last().single{it.role=="tool"}.content).jsonObject
   assertEquals("large-source.bin",listing.array("paths").single().jsonPrimitive.content)
   assertEquals(TaskState.COMPLETED,sink.states.last())
  }
 }
 @Test fun emptyImportedWorkspaceExplainsRecoveryInsteadOfReturningAnEmptyString():Unit=runBlocking {
  val list=call("list","list_files",buildJsonObject{})
  val info=call("info","workspace_info",buildJsonObject{})
  Server(listOf(200 to chat(calls=listOf(list)),200 to chat(calls=listOf(info)),200 to chat("请重试导入空副本"))).use{server->
   val sink=Sink();Agent().run(config(server),Workspace(temp.newFolder()),"审计",emptyList(),sink,workspaceContext=WorkspaceContext("已导入项目","已导入 0 个文件",true,"id"))
   val tools=sink.messages.last().filter{it.role=="tool"};assertEquals("EMPTY",Json.parseToJsonElement(tools[0].content).jsonObject.text("status"));assertTrue(tools[1].content.contains("重试导入空副本"));assertFalse(tools.any{it.content.isBlank()})
  }
 }
 @Test fun failedDirectoryEnumerationReachesTheModelAsAnExplicitToolFailure():Unit=runBlocking {
  val folder=temp.newFolder();val root=object:java.io.File(folder.path){override fun listFiles():Array<java.io.File>?=null}
  val list=call("list","list_files",buildJsonObject{})
  Server(listOf(200 to chat(calls=listOf(list)),200 to chat("目录无法读取"))).use{server->
   val sink=Sink();Agent().run(config(server),Workspace(root),"审计",emptyList(),sink)
   val tool=sink.messages.last().single{it.role=="tool"}.content;assertTrue(tool.startsWith("工具失败："));assertTrue(tool.contains("UNREADABLE"));assertTrue(tool.contains("目录枚举失败"))
  }
 }
 @Test fun listFilesCanInspectASubdirectoryAndReturnANextPage():Unit=runBlocking {
  val list=call("list","list_files",buildJsonObject{put("path","src");put("max_results",1);put("offset",0)})
  Server(listOf(200 to chat(calls=listOf(list)),200 to chat("已列出第一页"))).use{server->
   val w=Workspace(temp.newFolder());w.write("src/A.kt","a");w.write("src/B.kt","b");w.write("other.kt","other");val sink=Sink();Agent().run(config(server),w,"浏览",emptyList(),sink)
   val result=Json.parseToJsonElement(sink.messages.last().single{it.role=="tool"}.content).jsonObject
   assertEquals(listOf("src/A.kt"),result.array("paths").map{it.jsonPrimitive.content});assertEquals(1,result["next_offset"]!!.jsonPrimitive.int);assertFalse(result.toString().contains("other.kt"))
  }
 }

 @Test fun bothProtocolsRouteToolOnlyFrameToActivityAndFinalTextToProse():Unit=runBlocking {
  for(proto in listOf(Protocol.CHAT,Protocol.RESPONSES)){
   val tools=if(proto==Protocol.CHAT)"""{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":"","tool_calls":[{"id":"l1","type":"function","function":{"name":"list_files","arguments":"{}"}}]}}]}""" else """{"status":"completed","output":[{"type":"function_call","call_id":"l1","name":"list_files","arguments":"{}"}]}"""
   val final=if(proto==Protocol.CHAT)"""{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"最终答复"}}]}""" else """{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"最终答复"}]}]}"""
   Server(listOf(200 to tools,200 to final)).use{server->val sink=Sink();Agent().run(config(server,proto),Workspace(temp.newFolder()),"检查项目",emptyList(),sink);assertEquals(listOf(""),sink.prefaces);assertEquals(listOf("最终答复"),sink.completedReplies);assertEquals(1,sink.kinds.values.count{it=="list_files"});assertEquals(TaskState.COMPLETED,sink.states.last())}
  }
 }

 @Test fun composerReferencesAreDeliveredOnWireByBothProtocols():Unit=runBlocking{
  for(proto in listOf(Protocol.CHAT,Protocol.RESPONSES)){
   Server(listOf(200 to if(proto==Protocol.CHAT)chat("完成") else responses(text="完成"))).use{server->val w=Workspace(temp.newFolder());w.write("app/Main.kt","BOUND_TEXT_APP");w.write("test/Main.kt","BOUND_TEXT_TEST");val refs=listOf("test/Main.kt");val bundle=ReferenceBundle.read(w,refs);Agent().run(config(server,proto),w,"仅解释引用",refs,Sink(),prepared=bundle);val wire=server.requests.single().toString();assertTrue(wire.contains("test/Main.kt"));assertTrue(wire.contains("BOUND_TEXT_TEST"));assertFalse(wire.contains("BOUND_TEXT_APP"))}
  }
 }

 @Test fun customInstructionsAreSystemOnlyOnWireInBothProtocols():Unit=runBlocking {
  for(proto in listOf(Protocol.CHAT,Protocol.RESPONSES))Server(listOf(200 to if(proto==Protocol.CHAT)chat("done") else responses(text="done"))).use{server->
   val w=Workspace(temp.newFolder());val sink=Sink();Agent().run(config(server,proto),w,"用户问题",emptyList(),sink,customSystem="CUSTOM_SYSTEM_MARKER：用简洁中文。",workspaceContext=WorkspaceContext("当前项目"))
   val req=server.requests.single();val sys=if(proto==Protocol.CHAT)req.array("messages").first().jsonObject.text("content") else req.text("instructions")
   assertTrue(sys.contains("CUSTOM_SYSTEM_MARKER"));assertTrue(sys.contains("当前项目"));assertTrue(sys.contains("默认免审批"));assertFalse(messagesJson(sink.messages.last()).contains("CUSTOM_SYSTEM_MARKER"))
  }
 }
 @Test fun readOnlyConversationCanReadOnlyThisTurnsExactPhoneAttachments():Unit=runBlocking {
  val phone=temp.newFolder();java.io.File(phone,"chosen.kt").writeText("ATTACHED_PHONE_TEXT");java.io.File(phone,"hidden.kt").writeText("UNSELECTED_PHONE_TEXT")
  val lib=DeviceLibrary({true}){listOf(DeviceVolume("primary","手机",phone))};val ref=DeviceRef("primary","chosen.kt").key
  for(proto in listOf(Protocol.CHAT,Protocol.RESPONSES)){
   val calls=listOf(call("info","workspace_info",buildJsonObject{}),call("read","read_file",buildJsonObject{put("path",ref)}),call("no","read_file",buildJsonObject{put("path",DeviceRef("primary","hidden.kt").key)}))
   Server(listOf(200 to if(proto==Protocol.CHAT)chat(calls=calls) else responses(calls),200 to if(proto==Protocol.CHAT)chat("done") else responses(text="done"))).use{server->
    val w=Workspace(temp.newFolder());w.write("hidden.kt","PRIVATE_ANCHOR");val refs=listOf(ref);val sink=Sink();val prepared=ReferenceBundle.read(w,refs,lib,false)
    Agent().run(config(server,proto),w,"分析手机文件",refs,sink,prepared=prepared,workDirectory=false)
    val wire=server.requests.joinToString();assertTrue(wire.contains("ATTACHED_PHONE_TEXT"));assertFalse(wire.contains("UNSELECTED_PHONE_TEXT"));assertFalse(wire.contains("PRIVATE_ANCHOR"));assertTrue(sink.events.values.any{it.contains("未在本轮被引用")})
    assertEquals(TaskState.COMPLETED,sink.states.last());val toolNames=server.requests.first().array("tools").map{if(proto==Protocol.CHAT)it.jsonObject.obj("function").text("name") else it.jsonObject.text("name")};assertFalse("propose_patch" in toolNames);assertFalse("find_files" in toolNames)
   }
  }
 }
 @Test fun readOnlyModeRejectsForgedPatchCallsAndProjectRelativeReads():Unit=runBlocking {
  val bad=listOf(call("p","propose_patch",buildJsonObject{put("path","hidden.kt");put("old_text","old");put("new_text","new")}),call("r","read_file",buildJsonObject{put("path","hidden.kt")}))
  Server(listOf(200 to chat(calls=bad),200 to chat("请指定工作目录"))).use{server->
   val w=Workspace(temp.newFolder());w.write("hidden.kt","old");val sink=Sink();Agent().run(config(server),w,"修改",emptyList(),sink,workDirectory=false)
   assertEquals("old",w.read("hidden.kt"));assertTrue(sink.drafts.isEmpty());assertTrue(sink.events.values.any{it.contains("请先指定工作目录")});assertFalse(server.requests.joinToString().contains("1: old"))
  }
 }
 @Test fun mixedProjectAndPhoneReferencesAreSeparateAndPhoneCannotBePatched():Unit=runBlocking {
  val phone=temp.newFolder();java.io.File(phone,"Main.kt").writeText("PHONE_ORIGINAL");val lib=DeviceLibrary({true}){listOf(DeviceVolume("primary","手机",phone))};val ref=DeviceRef("primary","Main.kt").key
  val change=call("bad","propose_patch",buildJsonObject{put("path",ref);put("old_text","PHONE_ORIGINAL");put("new_text","bad")})
  Server(listOf(200 to chat(calls=listOf(change)),200 to chat("ready"))).use{server->val w=Workspace(temp.newFolder());w.write("Main.kt","WORK_COPY");val refs=listOf(ref,"Main.kt");val sink=Sink();Agent().run(config(server),w,"比较",refs,sink,prepared=ReferenceBundle.read(w,refs,lib));assertTrue(server.requests.first().toString().contains("PHONE_ORIGINAL"));assertTrue(server.requests.first().toString().contains("WORK_COPY"));assertTrue(sink.drafts.isEmpty());assertEquals("PHONE_ORIGINAL",java.io.File(phone,"Main.kt").readText());assertEquals("WORK_COPY",w.read("Main.kt"))}
 }
 @Test fun oldHistoryDoesNotGrantANewTurnPhoneReadCapability():Unit=runBlocking {
  val ref=DeviceRef("primary","old.kt").key
  Server(listOf(200 to chat(calls=listOf(call("r","read_file",buildJsonObject{put("path",ref)}))),200 to chat("重新选择文件"))).use{server->val sink=Sink();Agent().run(config(server),Workspace(temp.newFolder()),"继续",emptyList(),sink,initialHistory=listOf(Message("user","先前选过 $ref"),Message("assistant","知道了")),workDirectory=false);assertTrue(sink.events.values.any{it.startsWith("工具失败：") && it.contains("未在本轮被引用")});assertTrue(sink.drafts.isEmpty())}
 }
 @Test fun selectedPhoneGlobsAndGrepNeverEnumerateUnselectedFiles():Unit=runBlocking {
  val phone=temp.newFolder();java.io.File(phone,"chosen.kt").writeText("needle");java.io.File(phone,"not-selected.kt").writeText("needle SECRET")
  val w=Workspace(temp.newFolder());val ref=DeviceRef("primary","chosen.kt").key;val lib=DeviceLibrary({true}){listOf(DeviceVolume("primary","手机",phone))};val bundle=ReferenceBundle.read(w,listOf(ref),lib,false)
  assertFalse(bundle.phoneList(".","**/*.kt",300,0).contains("not-selected"));assertTrue(bundle.phoneGrep("needle","",false,80).contains("chosen.kt:1:1:"));assertFalse(bundle.phoneGrep("needle","",false,80).contains("SECRET"));assertThrows(IllegalArgumentException::class.java){runBlocking{bundle.phonePage(DeviceRef("primary","not-selected.kt").key,1,80,1)}}
 }
 @Test fun permissionRevocationStopsSubsequentToolRead():Unit=runBlocking {
  val phone=temp.newFolder();java.io.File(phone,"f").writeText("allowed");var access=true;val lib=DeviceLibrary({access}){listOf(DeviceVolume("primary","手机",phone))};val w=Workspace(temp.newFolder());val ref=DeviceRef("primary","f").key;val r=ReferenceBundle.read(w,listOf(ref),lib,false);access=false
  assertThrows(IllegalArgumentException::class.java){runBlocking{r.phonePage(ref,1,80,1)}}
 }
 @Test fun customPromptBudgetIsCheckedBeforeSending():Unit=runBlocking {
  Server(emptyList()).use{server->val sink=Sink();Agent().run(config(server),Workspace(temp.newFolder()),"hi",emptyList(),sink,policy=ContextPolicy(4096),customSystem="中文".repeat(5000));assertTrue(server.requests.isEmpty());assertEquals(TaskState.FAILED,sink.states.last())}
 }

 @Test fun rankedFindFilesToolFindsSourceBeforeLooseDuplicates():Unit=runBlocking {
  val call=call("find","find_files",buildJsonObject{put("query","Main.kt");put("max_results",1)})
  Server(listOf(200 to chat(calls=listOf(call)),200 to chat("找到了"))).use{server->val w=Workspace(temp.newFolder());w.write("cache/Main.kt","cached");w.write("src/Main.kt","source");val sink=Sink();Agent().run(config(server),w,"定位 Main.kt",emptyList(),sink);val tool=Json.parseToJsonElement(sink.messages.last().single{it.role=="tool"}.content).jsonObject;assertEquals("src/Main.kt",tool.array("paths").single().jsonPrimitive.content);assertEquals(1,tool["next_offset"]!!.jsonPrimitive.int)}
 }

 @Test fun candidateLoopRunsRealTestsRepairsPendingPatchAndVerifiesAgain()=runBlocking {
  val root=java.io.File(System.getProperty("user.dir")).let{if(java.io.File(it,"tools/andcode-runner.py").exists())it else it.parentFile}
  val runtime=temp.newFolder("runner");val pairing=java.io.File(runtime,"pairing.json");val log=java.io.File(runtime,"runner.log")
  val process=ProcessBuilder("python3",java.io.File(root,"tools/andcode-runner.py").absolutePath,"--root",java.io.File(runtime,"state").absolutePath,"--port","0","--pairing-file",pairing.absolutePath).redirectErrorStream(true).redirectOutput(log).start()
  try {
   try {
    withTimeout(20000){while(!pairing.exists()){delay(50);check(process.isAlive){log.readText()}}}
   } catch(e:kotlinx.coroutines.TimeoutCancellationException) {
    throw AssertionError("runner pairing timeout (alive=${process.isAlive}): ${if(log.exists()) log.readText() else "<no log>"}",e)
   }
   val pair=Json.parseToJsonElement(pairing.readText()).jsonObject;val client=RunnerClient(RunnerConfig(pair.text("url"),pair.text("token")))
   assertTrue(client.health().contains("python3"))
   val big=Workspace(temp.newFolder("binary-upload"))
   java.io.RandomAccessFile(big.resolve("big.bin"),"rw").use { it.setLength(65L*1024*1024) }
   CandidateArchive.create(big,emptyList()).use { snapshot ->
    val receipt=client.execute(CommandRequest(command="wc -c < big.bin"),snapshot){}
    val result=Json.parseToJsonElement(receipt).jsonObject
    assertEquals("COMPLETED",result.commandState());assertEquals(snapshot.digest,result.text("snapshot_sha256"))
    assertEquals((65*1024*1024).toString(),result.text("output").trim())
   }
   val w=Workspace(temp.newFolder("candidate"));w.write("main.py","def add(a,b): return 0\n")
   val propose=call("p","propose_patches",buildJsonObject{put("changes",buildJsonArray{
    add(buildJsonObject{put("path","main.py");put("old_text","return 0");put("new_text","return a-b")})
    add(buildJsonObject{put("path","test_main.py");put("old_text","");put("new_text","import unittest\nfrom main import add\nclass Test(unittest.TestCase):\n def test_add(self): self.assertEqual(3,add(1,2))\n");put("create",true)})
   })})
   val command=call("run1","run_command",buildJsonObject{put("command","python3 -m unittest -v");put("timeout_seconds",10)})
   val replies=Collections.synchronizedList(mutableListOf(200 to chat(calls=listOf(propose)),200 to chat(calls=listOf(command)),200 to chat("placeholder"),200 to chat(calls=listOf(command.copy(id="run2"))),200 to chat("测试已通过，两个补丁等待审批")))
   val sink=Sink();val results=mutableListOf<JsonObject>()
   val coding=object:CodingRuntime{override suspend fun run(request:CommandRequest,patches:List<PatchDraft>,output:suspend(String)->Unit):String {
    val result=CandidateArchive.create(w,patches).use{snap->client.execute(request,snap,output)};results+=Json.parseToJsonElement(result).jsonObject
    if(results.size==1){val id=patches.first{it.path=="main.py"}.id;replies[2]=200 to chat(calls=listOf(call("fix","revise_patch",buildJsonObject{put("patch_id",id);put("old_text","return a-b");put("new_text","return a+b")})))}
    return result
   }}
   Server(replies).use{server->Agent().run(config(server),w,"修复加法并验证",emptyList(),sink,coding=coding,manualApproval=true);assertEquals(5,server.requests.size)}
   assertEquals(listOf("FAILED","COMPLETED"),results.map{it.text("state")});assertTrue(results.first().text("output").contains("AssertionError"));assertEquals(0,results.last()["exit_code"]?.jsonPrimitive?.int)
   assertEquals(TaskState.WAITING_APPROVAL,sink.states.last());assertEquals(2,sink.drafts.size);assertTrue(sink.drafts.first{it.path=="main.py"}.after.contains("a+b"));assertEquals("def add(a,b): return 0\n",w.read("main.py"));assertNull(w.snapshot("test_main.py"));assertNotEquals(results[0].text("snapshot_sha256"),results[1].text("snapshot_sha256"))
  }finally{process.destroy();if(!process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS)){process.destroyForcibly();process.waitFor()}}
 }
 @Test fun malformedToolArgumentsAreReturnedAndDoNotCrashRecovery()=runBlocking {
  Server(listOf(200 to chat(calls=listOf(ToolCall("bad","read_file","not-json"))),200 to chat("参数错误已处理"))).use{server->val sink=Sink();Agent().run(config(server),Workspace(temp.newFolder()),"分析",emptyList(),sink);assertEquals(TaskState.COMPLETED,sink.states.last());assertTrue(sink.messages.flatten().any{it.role=="tool"&&it.content.startsWith("工具失败")})}
 }
 @Test fun brokenSecondCallPreventsExecutionOfTheFirst()=runBlocking {
  val calls=listOf(ToolCall("first","list_files","{}"),ToolCall("bad","read_file","{"))
  Server(listOf(200 to chat(calls=calls),200 to chat("已纠正"))).use { server ->
   val sink=Sink();Agent().run(config(server),Workspace(temp.newFolder()),"检查",emptyList(),sink)
   val results=sink.messages.flatten().filter{it.role=="tool"}.distinctBy{it.callId}
   assertEquals(listOf("first","bad"),results.map{it.callId})
   assertTrue(results.all{"本批工具均未执行" in it.content})
   assertEquals(TaskState.COMPLETED,sink.states.last())
  }
 }
 @Test fun invalidReadPaginationReturnsToolFeedbackBeforeOpeningAFile():Unit=runBlocking {
  val bad=listOf(
   buildJsonObject{put("path","never-open");put("start_line",0)},
   buildJsonObject{put("path","never-open");put("start_column",0)},
   buildJsonObject{put("path","never-open");put("max_lines",0)},
   buildJsonObject{put("path","never-open");put("max_lines",-1)},
   buildJsonObject{put("path","never-open");put("max_lines",9999999999999L)},
   buildJsonObject{put("path","never-open");put("max_lines",JsonArray(emptyList()))},
   buildJsonObject{put("path","never-open");put("start_line",1.5)},
   buildJsonObject{put("path",JsonObject(emptyMap()))}
  )
  for(args in bad)Server(listOf(200 to chat(calls=listOf(call("invalid-page","read_file",args))),200 to chat("参数错误已处理"))).use{server->
   val sink=Sink();Agent().run(config(server),Workspace(temp.newFolder()),"检查文件",emptyList(),sink)
   assertEquals(args.toString(),TaskState.COMPLETED,sink.states.last())
   val failure=sink.messages.flatten().first{it.role=="tool"}.content
   assertTrue(failure,failure.startsWith("工具失败：读取行列范围无效")||failure.startsWith("工具失败：缺少有效的 path"))
   assertEquals(2,server.requests.size)
  }
 }
 @Test fun invalidPageCanBeCorrectedInTheSameTurnWithoutLosingTheConversation():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("main.kt","ORIGINAL_FILE\nnext line")
  val invalid=call("bad-page","read_file",buildJsonObject{put("path","main.kt");put("start_line",0)})
  val valid=call("fixed-page","read_file",buildJsonObject{put("path","main.kt");put("start_line",1);put("max_lines",1)})
  Server(listOf(200 to chat(calls=listOf(invalid)),200 to chat(calls=listOf(valid)),200 to chat("已读到正确内容"))).use{server->
   val sink=Sink();Agent().run(config(server),w,"读取第一行",emptyList(),sink)
   assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(3,server.requests.size)
   val tools=sink.messages.last().filter{it.role=="tool"}
   assertTrue(tools[0].content.startsWith("工具失败"));assertTrue(tools[1].content.contains("ORIGINAL_FILE"))
   assertEquals("ORIGINAL_FILE\nnext line",w.read("main.kt"))
  }
 }
 @Test fun repeatedInvalidPaginationReturnsAllFailuresAndAllowsRecovery():Unit=runBlocking {
  val calls=(1..72).map{call("bad-$it","read_file",buildJsonObject{put("path","never-open");put("start_line",0)})}
  Server(listOf(200 to chat(calls=calls),200 to chat("已纠正"))).use{server->
   val sink=Sink();Agent().run(config(server),Workspace(temp.newFolder()),"读取",emptyList(),sink)
   assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(2,server.requests.size)
   assertEquals(72,sink.messages.last().count{it.role=="tool"})
   assertTrue(sink.messages.last().filter{it.role=="tool"}.all{it.content.startsWith("工具失败")})
  }
 }
 @Test fun commandToolIsNeverOfferedWithoutAnExecutionBackend(){assertFalse(Agent.tools().toString().contains("run_command"));assertTrue(Agent.tools(coding=true).toString().contains("run_command"));assertFalse(Agent.tools(workDirectory=false,coding=true).toString().contains("run_command"))}

 @Test fun planModeOffersOnlyReadToolsAndRejectsForgedWriteCalls():Unit=runBlocking {
  val forged=call("forged","propose_patch",buildJsonObject{put("path","main.kt");put("old_text","old");put("new_text","new")})
  Server(listOf(200 to chat(calls=listOf(forged)),200 to chat("实施计划：先检查入口，再补测试。"))).use{server->
   val w=Workspace(temp.newFolder());w.write("main.kt","old");val sink=Sink()
   Agent().run(config(server),w,"先检查改造方案",emptyList(),sink,coding=object:CodingRuntime{override suspend fun run(request:CommandRequest,patches:List<PatchDraft>,output:suspend(String)->Unit)="SHOULD NOT RUN"},planMode=true)
   val offered=server.requests.first().array("tools").map{it.jsonObject.obj("function").text("name")}.toSet()
   assertTrue("read_file" in offered);assertTrue("grep" in offered)
   assertTrue(offered.intersect(setOf("propose_patch","propose_patches","revise_patch","run_command","dispatch_subagents","update_goal_plan")).isEmpty())
   assertTrue(server.requests[1].array("messages").last().jsonObject.text("content").contains("只读"))
   assertTrue(sink.drafts.isEmpty());assertEquals("old",w.read("main.kt"));assertEquals(TaskState.COMPLETED,sink.states.last())
  }
 }
 @Test fun planModeEnforcesPermissionsEvenWhenWorkspaceIsNotWritable(){
  val names=Agent.tools(workDirectory=false,coding=true,targetMode=true,planMode=true).map{it.jsonObject.obj("function").text("name")}.toSet()
  assertTrue(names.containsAll(setOf("workspace_info","list_files","read_file","web_search","web_open")))
  assertTrue(names.none{it in setOf("find_files","propose_patch","run_command","dispatch_subagents","update_goal_plan")})
 }



 private suspend fun patchPage(source:String,offset:Int,limit:Int):JsonObject {
  val draft=PatchDraft("p","文稿.txt",null,source)
  val request=call("a","read_patch",buildJsonObject{put("patch_id","p");put("offset",offset);put("max_chars",limit)})
  return Server(listOf(200 to chat(calls=listOf(request)),200 to chat("完毕"))).use{server->
   val sink=Sink();Agent().run(config(server),Workspace(temp.newFolder()),"核对候选原文",emptyList(),sink,initialPatches=listOf(draft))
   val result=sink.messages.last().single{it.role=="tool"}.content
   assertTrue(result.length<=ToolOutput.MAX_CHARS);assertEquals(result.toByteArray().toString(Charsets.UTF_8),result)
   assertEquals(result,server.requests.last().array("messages").last().jsonObject.text("content"))
   Json.parseToJsonElement(result).jsonObject
  }
 }
 @Test fun tracePatchReadCursorNeverSplitsASupplementaryCharacter():Unit=runBlocking {
  val src="abc🧪xyz";val page=patchPage(src,0,4);assertEquals("abc",page.text("content"))
  val next=page["next_offset"]!!.jsonPrimitive.int;assertEquals(3,next)
  assertEquals(src,page.text("content")+patchPage(src,next,7).text("content"))
  val mid=patchPage(src,4,5);assertEquals(3,mid["offset"]!!.jsonPrimitive.int);assertEquals("🧪xyz",mid.text("content"))
 }
 @Test fun traceQuotedPatchPageRemainsJsonAndCanBeReconstructed():Unit=runBlocking {
  val src="\t\"\\\n".repeat(3000)+"END";val out=StringBuilder();var cursor=0
  do {
   val page=patchPage(src,cursor,12000);assertEquals(cursor,page["offset"]!!.jsonPrimitive.int)
   val part=page.text("content");assertTrue(part.isNotEmpty());out.append(part)
   val next=page["next_offset"]?.jsonPrimitive?.int?:break
   assertEquals(cursor+part.length,next);cursor=next
  }while(cursor<src.length)
  assertEquals(src,out.toString())
 }

 private suspend fun singleTool(request:ToolCall,agent:Agent=Agent(),coding:CodingRuntime?=null,workspace:Workspace=Workspace(temp.newFolder()),target:Boolean=false):String {
  return Server(listOf(200 to chat(calls=listOf(request)),200 to chat("已收到"))).use{server->
   val sink=Sink();agent.run(config(server),workspace,"测试工具结果",emptyList(),sink,coding=coding,targetMode=target,manualApproval=true)
   val result=sink.messages.last().single{it.role=="tool"}.content
   assertTrue(result.length<=ToolOutput.MAX_CHARS);assertTrue(result==result.toByteArray().toString(Charsets.UTF_8))
   assertEquals(result,server.requests.last().array("messages").last().jsonObject.text("content"));result
  }
 }
 @Test fun round2LargeCommandRetainsExitStateEvidenceAndOutputTail():Unit=runBlocking {
  val coding=object:CodingRuntime{override suspend fun run(request:CommandRequest,patches:List<PatchDraft>,output:suspend(String)->Unit)=buildJsonObject{
   put("state","COMPLETED");put("job_id",request.id);put("exit_code",0);put("output","\t\"\\\n".repeat(9500)+"末行 🧪")
   put("snapshot_sha256","snapshot-id");put("tested_pending_patch_ids",buildJsonArray{add("patch-id")})
  }.toString()}
  val payload=singleTool(call("c1","run_command",buildJsonObject{put("command","fixture")}),coding=coding)
  val v=Json.parseToJsonElement(payload).jsonObject;assertEquals("COMPLETED",v.text("state"));assertEquals(0,v["exit_code"]!!.jsonPrimitive.int)
  assertEquals("snapshot-id",v.text("snapshot_sha256"));assertEquals("patch-id",v.array("tested_pending_patch_ids").single().jsonPrimitive.content)
  assertTrue(v.text("output").endsWith("末行 🧪"));assertTrue(v["truncated"]!!.jsonPrimitive.boolean)
 }
 @Test fun round2ExtensiveWebResultsKeepLinksWholeAndParseable():Unit=runBlocking {
  val rows=(1..10).map{WebResult("来源 $it","https://example.org/$it/"+"a".repeat(850),"\"🧪\t".repeat(950))}
  val provider=object:WebSearchProvider {
   override suspend fun search(query:String,engine:SearchEngine,limit:Int)=rows
   override suspend fun open(url:String)=""
  }
  val payload=singleTool(call("web","web_search",buildJsonObject{put("query","查询");put("max_results",10)}),Agent(webSearch=provider))
  val v=Json.parseToJsonElement(payload).jsonObject;assertTrue(v["truncated"]!!.jsonPrimitive.boolean)
  assertEquals(rows.map{it.url},v.array("results").map{it.jsonObject.text("url")});assertTrue(v.array("results").all{it.jsonObject.text("snippet").isNotEmpty()})
 }
 @Test fun round2GoalReceiptKeepsAllStepsAndEvidence():Unit=runBlocking {
  val steps=(1..7).map{GoalStep("步骤$it"+"\u0001".repeat(108)+"。","completed","证据"+"\u0001".repeat(385)+"。")}
  val payload=singleTool(call("goal","update_goal_plan",buildJsonObject{put("steps",GoalPlan.json(steps))}),target=true)
  val v=Json.parseToJsonElement(payload).jsonObject;assertEquals("SAVED",v.text("status"));assertEquals(7,v["completed"]!!.jsonPrimitive.int)
  assertEquals(steps.map{it.title},v.array("steps").map{it.jsonObject.text("title")});assertEquals(steps.map{it.evidence},v.array("steps").map{it.jsonObject.text("evidence")})
 }
 @Test fun round2LargePatchReceiptReturnsEveryIdInInputOrder():Unit=runBlocking {
  val names=(1..42).map{"folder-address/".repeat(4)+("a".repeat(177)+"/").repeat(9)+"$it.kt"}
  val payload=singleTool(call("p","propose_patches",buildJsonObject{put("changes",buildJsonArray{names.forEach{name->add(buildJsonObject{
   put("path",name);put("old_text","");put("new_text","正文");put("create",true)
  })}})}))
  val v=Json.parseToJsonElement(payload).jsonObject;assertEquals("WAITING_APPROVAL",v.text("status"))
  val ids=v.array("patches").map{it.jsonObject.text("patch_id")};assertEquals(names.size,ids.distinct().size);assertFalse(ids.any{it.isBlank()})
  assertTrue(v["truncated"]!!.jsonPrimitive.boolean)
 }

 @Test fun localEventRemainsCompleteWhenCommandReceiptIsClipped():Unit=runBlocking {
  val request=call("job","run_command",buildJsonObject{put("command","fixture")})
  val original="首行\n"+"\t\"🧪".repeat(9500)+"\n末行"
  for((state,eventState) in listOf("COMPLETED" to "COMPLETED","FAILED" to "FAILED","DENIED" to "CANCELLED")){
   val receipt=buildJsonObject{put("state",state);put("output",original);put("exit_code",if(state=="COMPLETED")0 else 1)}.toString()
   val backend=object:CodingRuntime{override suspend fun run(request:CommandRequest,patches:List<PatchDraft>,output:suspend(String)->Unit)=receipt}
   Server(listOf(200 to chat(calls=listOf(request)),200 to chat("已收到"))).use{server->
    val sink=Sink();Agent().run(config(server),Workspace(temp.newFolder()),"运行检查",emptyList(),sink,coding=backend)
    val key=sink.kinds.entries.single{it.value=="run_command"}.key
    assertEquals(eventState,sink.eventStates[key]);assertEquals(receipt,sink.events[key])
    val sent=server.requests.last().array("messages").last().jsonObject.text("content")
    assertTrue(sent.length<=ToolOutput.MAX_CHARS);val page=Json.parseToJsonElement(sent).jsonObject
    assertEquals(state,page.text("state"));assertTrue(page.text("output").endsWith("末行"))
    assertTrue(page["truncated"]!!.jsonPrimitive.boolean)
   }
  }
 }
 @Test fun expandedFileOutputUsesOriginalColumnsForBothReaders():Unit=runBlocking {
  val w=Workspace(temp.newFolder());val path="原文.txt";val token="<S3CR>";val raw=token.repeat(7500)+"🧪尾部";w.write(path,raw)
  val phone=DeviceRef("primary",path).key;val library=DeviceLibrary({true}){listOf(DeviceVolume("primary","存储",w.root))}
  for(id in listOf(path,phone)){
   val refs=if(id==phone)listOf(phone) else emptyList();val bundle=ReferenceBundle.read(w,refs,library,id!=phone)
   var column=1;val joined=StringBuilder()
   while(column<=raw.length){
    val request=call("read","read_file",buildJsonObject{put("path",id);put("start_column",column)})
    val text=Server(listOf(200 to chat(calls=listOf(request)),200 to chat("完成"))).use{server->
     val cfg=ApiConfig("mock","mock",server.url,"mock-model",Protocol.CHAT,"fake-test-key",protectedSecrets=listOf(token))
     Agent().run(cfg,w,"分页读取",refs,Sink(),prepared=bundle,workDirectory=id!=phone)
     server.requests.last().array("messages").last().jsonObject.text("content")
    }
    assertTrue(text.length<=ToolOutput.MAX_CHARS);assertFalse(text.contains(token))
    val marker="\n[后续内容：start_line=1, start_column="
    val data=text.substringAfter('\n').substringBefore(marker).removePrefix(if(column==1)"1: " else "1:$column: ")
    joined.append(data)
    if(marker !in text)break
    val next=text.substringAfter(marker).removeSuffix("]").toInt();assertTrue(next>column)
    assertEquals(raw.substring(column-1,next-1).replace(token,"[密钥已隐藏]"),data);column=next
   }
   assertTrue(column>1);assertEquals(raw.replace(token,"[密钥已隐藏]"),joined.toString().replace(token,"[密钥已隐藏]"))
  }
 }
}
