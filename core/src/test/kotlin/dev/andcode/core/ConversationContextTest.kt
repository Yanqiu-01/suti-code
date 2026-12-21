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

class ConversationContextTest {
 @get:Rule val temp=TemporaryFolder()
 private class Sink:AgentSink {
  var messages=emptyList<Message>();var compactions=0;val states=mutableListOf<TaskState>();val budgets=mutableListOf<ContextBudget>()
  override suspend fun contextBudget(budget:ContextBudget){budgets+=budget}
  override suspend fun state(state:TaskState,detail:String){states+=state}
  override suspend fun event(kind:String,title:String,detail:String,status:String,patchId:String)=newId()
  override suspend fun updateEvent(id:String,detail:String,status:String){}
  override suspend fun patch(draft:PatchDraft){}
  override suspend fun history(messages:List<Message>){this.messages=messages.toList()}
  override suspend fun compacted(before:List<Message>,result:CompactionResult,automatic:Boolean){compactions++;messages=result.messages}
  override fun delta(eventId:String,text:String){}
 }
 private class Mock(val respond:(JsonObject)->Pair<Int,String>):AutoCloseable {
  val requests=Collections.synchronizedList(mutableListOf<JsonObject>())
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  init {server.createContext("/"){e->
   val request=Json.parseToJsonElement(e.requestBody.use{it.readBytes().toString(Charsets.UTF_8)}).jsonObject;requests+=request
   val (status,text)=respond(request);val bytes=text.toByteArray();e.responseHeaders.add("Content-Type","application/json");e.sendResponseHeaders(status,bytes.size.toLong());e.responseBody.use{it.write(bytes)}
  };server.start()}
  fun config(protocol:Protocol=Protocol.CHAT)=ApiConfig("test","mock","http://127.0.0.1:${server.address.port}/v1","mock",protocol,"fake-test-key")
  override fun close(){server.stop(0)}
 }
 companion object {
  private fun chat(text:String,reported:Int?=null)=buildJsonObject{if(reported!=null)put("usage",buildJsonObject{put("prompt_tokens",reported)});put("choices",buildJsonArray{add(buildJsonObject{put("finish_reason","stop");put("message",buildJsonObject{put("role","assistant");put("content",text)})})})}.toString()
  private fun isSummaryRequest(o:JsonObject)=o.array("messages").firstOrNull()?.jsonObject?.text("content")==ContextCompactor.SUMMARY_SYSTEM
 }
 @Test fun followingTurnIncludesPriorUserAndAssistant():Unit=runBlocking {
  Mock{200 to chat("接着解释项目")}.use{server->
   val prior=listOf(Message("user","我的项目叫 Alpha"),Message("assistant","已记住 Alpha"));val sink=Sink()
   Agent().run(server.config(),Workspace(temp.newFolder()),"它叫什么？",emptyList(),sink,parseMessages(messagesJson(prior)))
   val messages=server.requests.single().array("messages")
   assertEquals("我的项目叫 Alpha",messages[1].jsonObject.text("content"));assertEquals("已记住 Alpha",messages[2].jsonObject.text("content"));assertEquals("它叫什么？",messages[3].jsonObject.text("content"));assertEquals(4,sink.messages.size)
  }
 }
 @Test fun responsesFollowingTurnRetainsPriorProtocolItems():Unit=runBlocking {
  Mock{200 to """{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"续聊完成"}]}]}"""}.use{server->
   val prior=listOf(Message("user","记住编号 987"),Message("assistant","已记住",items=listOf(buildJsonObject{put("type","reasoning");put("encrypted_content","opaque")},buildJsonObject{put("type","message");put("role","assistant");put("content",buildJsonArray{add(buildJsonObject{put("type","output_text");put("text","已记住")})})})))
   Agent().run(server.config(Protocol.RESPONSES),Workspace(temp.newFolder()),"继续",emptyList(),Sink(),prior)
   assertTrue(server.requests.single().toString().contains("opaque"));assertTrue(server.requests.single().toString().contains("987"))
  }
 }
 @Test fun interruptedCallsReceiveExplicitUnknownResults(){
  val call=ToolCall("a","read_file","{\"path\":\"a\"}");val ready=ConversationHistory.readyForTurn(listOf(Message("assistant",calls=listOf(call))))
  assertEquals("tool",ready.last().role);assertEquals("a",ready.last().callId);assertTrue(ready.last().content.contains("未知"))
 }
 @Test fun onlyUnfinishedCallsAreClosedAndOrphansAreRemoved(){
  val ready=ConversationHistory.readyForTurn(listOf(Message("tool","orphan",callId="orphan"),Message("assistant",calls=listOf(ToolCall("a","x","{}"),ToolCall("b","x","{}"))),Message("tool","done",callId="a"),Message("user","继续")))
  assertEquals(4,ready.size);assertEquals("done",ready[1].content);assertEquals("b",ready[2].callId);assertEquals("user",ready.last().role)
 }
 @Test fun switchingProviderDropsOpaqueItemsWithoutLosingToolSemantics(){
  val source=listOf(Message("assistant",calls=listOf(ToolCall("a","glob","{}")),items=listOf(buildJsonObject{put("encrypted_content","opaque")})),Message("tool","a.kt",callId="a"))
  val portable=ConversationHistory.readyForTurn(source,true);assertTrue(portable.all{it.items.isEmpty()});assertEquals("a",portable.first().calls.single().id);assertEquals("a.kt",portable.last().content)
 }
 @Test fun groupsNeverSplitParallelToolCallsAndResults(){
  val source=listOf(Message("user","任务"),Message("assistant",calls=listOf(ToolCall("a","x","{}"),ToolCall("b","x","{}"))),Message("tool","1",callId="a"),Message("tool","2",callId="b"),Message("assistant","完成"))
  val groups=ConversationHistory.groups(source);assertEquals(listOf(1,3,1),groups.map{it.size})
 }
 @Test fun shortHistoryIsPreservedWithoutBillingForSummary():Unit=runBlocking {
  Mock{200 to chat("不会调用")}.use{server->
   val error=runCatching{ContextCompactor().compact(server.config(),listOf(Message("user","x".repeat(20000))),ContextPolicy())}.exceptionOrNull()
   assertTrue(error!!.message!!.contains("10240"));assertTrue(server.requests.isEmpty())
  }
 }
 @Test fun floorCountsOnlyHistoryAndPreservesToolPairsAndProtectedUser():Unit=runBlocking {
  Mock{200 to chat("简短摘要")}.use{server->
   val active=Message("user","继续当前工作",turnId="live")
   val prior=listOf(Message("user","早期记录".repeat(4200)),active,Message("assistant",calls=listOf(ToolCall("job","read_file","{}"))),Message("tool","数".repeat(8500),callId="job"))
   val r=ContextCompactor().compact(server.config(),prior,ContextPolicy(keepRecentTurns=0),protectLatestUser=true)
   assertTrue(ContextTokens.messages(r.messages)>=ContextCompactor.MIN_RETAINED_TOKENS);assertTrue(r.afterTokens<r.beforeTokens)
   assertEquals(prior.takeLast(3),r.messages.drop(1));assertEquals(1,r.messages.count{it.turnId=="live"})
  }
 }
 @Test fun oversizedSingleRecordUsesSafeTailAndStaysInsideBudget():Unit=runBlocking {
  Mock{200 to chat("摘要")}.use{server->
   val prior=listOf(Message("user","🧪".repeat(15000)+" fake-test-key END"))
   val r=ContextCompactor().compact(server.config(),prior,ContextPolicy(32768))
   assertTrue(ContextTokens.messages(r.messages)>=ContextCompactor.MIN_RETAINED_TOKENS);assertTrue(r.afterTokens<ContextPolicy(32768).requestLimit)
   assertTrue(r.messages.first().content.endsWith("END"));assertFalse(messagesJson(r.messages).contains("fake-test-key"))
  }
 }
 @Test fun manualCompactionKeepsRecentTurnsAndShortensHistory():Unit=runBlocking {
  Mock{200 to chat("目标：调整项目。旧记录已核查，下一步继续。")}.use{server->
   val prior=listOf(Message("user","旧需求 "+"文".repeat(12000)),Message("assistant","旧分析 "+"y".repeat(8000)),Message("user","最近第一轮"),Message("assistant","最近第一轮答复"),Message("user","最近第二轮"),Message("assistant","最近第二轮答复"))
   val result=ContextCompactor().compact(server.config(),prior,ContextPolicy(128000,true,80,2))
   assertTrue(ConversationHistory.isSummary(result.messages.first()));assertEquals(prior.takeLast(4),result.messages.takeLast(4));assertTrue(result.afterTokens<result.beforeTokens);assertEquals(1,server.requests.size);assertEquals(6,prior.size)
  }
 }
 @Test fun oversizedHistoryUsesBoundedSummaryChunks():Unit=runBlocking {
  Mock{200 to chat("目标和进度已整理；继续检查文件。")}.use{server->
   val source=listOf(Message("user","old "+"文".repeat(13000)),Message("assistant","old done"),Message("user","keep"),Message("assistant","keep reply"))
   val policy=ContextPolicy(8192,true,80,1);val result=ContextCompactor().compact(server.config(),source,policy)
   assertTrue(server.requests.size>3);assertTrue(server.requests.all{ContextTokens.text(it.toString())<policy.windowTokens});assertTrue(result.afterTokens<policy.triggerTokens)
  }
 }
 @Test fun automaticCompactionRunsBeforeContextWouldOverflow():Unit=runBlocking {
  Mock{o->200 to chat(if(isSummaryRequest(o))"旧任务：分析结构，下一步回答当前问题。" else "当前问题的回答")}.use{server->
   val prior=listOf(Message("user","历史 "+"x".repeat(26000)),Message("assistant","旧分析"),Message("user","上一轮"),Message("assistant","已答复"));val sink=Sink()
   Agent().run(server.config(),Workspace(temp.newFolder()),"继续分析",emptyList(),sink,prior,ContextPolicy(8192,true,80,1))
   assertEquals(1,sink.compactions);assertEquals(TaskState.COMPLETED,sink.states.last());assertTrue(ConversationHistory.isSummary(sink.messages.first()));assertEquals("当前问题的回答",sink.messages.last().content)
  }
 }
 @Test fun disabledAutomaticCompactionDoesNotIssueSummaryRequests():Unit=runBlocking {
  Mock{200 to chat("完成")}.use{server->
   val sink=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),"继续",emptyList(),sink,listOf(Message("user","old "+"x".repeat(12000)),Message("assistant","old")),ContextPolicy(128000,false,20,2))
   assertEquals(0,sink.compactions);assertEquals(1,server.requests.size)
  }
 }
 @Test fun compressionHttpFailureLeavesSourceUnchanged():Unit=runBlocking {
  Mock{400 to """{"error":{"code":"invalid_request","message":"invalid summary request"}}"""}.use{server->
   val source=listOf(Message("user","文".repeat(10000)),Message("assistant","y".repeat(10000)));val original=messagesJson(source)
   try{ContextCompactor(ApiClient(retryPolicy=RetryPolicy(maxAttempts=1))).compact(server.config(),source,ContextPolicy());fail("expected failure")}catch(_:ApiFailure){}
   assertEquals(original,messagesJson(source))
  }
 }
 @Test fun nonReducingSummaryIsRejected():Unit=runBlocking {
  Mock{200 to chat("verbose ".repeat(400))}.use{server->
   try{ContextCompactor().compact(server.config(),listOf(Message("user","短问"),Message("assistant","短答")),ContextPolicy(16000));fail("must preserve old context")}catch(e:IllegalArgumentException){assertTrue(e.message!!.contains("未缩短"))}
  }
 }
 @Test fun summariesCannotPersistAnEchoedApiKey():Unit=runBlocking {
  Mock{200 to chat("摘要 fake-test-key 目标已保留")}.use{server->val result=ContextCompactor().compact(server.config(),listOf(Message("user","文".repeat(10000)),Message("assistant","done")),ContextPolicy());assertFalse(messagesJson(result.messages).contains("fake-test-key"));assertFalse(result.summary.contains("fake-test-key"))}
 }
 @Test fun invalidPoliciesHaveActionableBounds(){
  assertThrows(IllegalArgumentException::class.java){ContextPolicy(100)};assertThrows(IllegalArgumentException::class.java){ContextPolicy(thresholdPercent=100)};assertEquals(217600,ContextPolicy().triggerTokens)
 }
 @Test fun tokenEstimatesIncludeToolsSystemAndNonAscii(){assertTrue(ContextTokens.request(emptyList())>100);assertTrue(ContextTokens.text("中文")>ContextTokens.text("ab"));assertTrue(ContextTokens.request(listOf(Message("user","abc")))>ContextTokens.request(emptyList()))}
 @Test fun responsesHistoryItemsAreCountedOnceNotWithTheirDisplayCopies(){
  val items=listOf(buildJsonObject{put("type","reasoning");put("encrypted_content","opaque-reasoning")},buildJsonObject{put("type","message");put("role","assistant");put("content",buildJsonArray{add(buildJsonObject{put("type","output_text");put("text","较长的模型回复".repeat(1000))})})})
  val message=Message("assistant","较长的模型回复".repeat(1000),items=items)
  val estimable=JsonArray(items.map(ContextTokens::estimableItem))
  assertEquals(ContextTokens.text(estimable.toString()),ContextTokens.messages(listOf(message)))
  assertTrue(ContextTokens.messages(listOf(message))<ContextTokens.text(JsonArray(items).toString()))
  assertTrue(ContextTokens.messages(listOf(message))<ContextTokens.text(messagesJson(listOf(message))))
 }
 @Test fun secondCompactionWithoutNewOldContentIsNotCommitted():Unit=runBlocking {
  Mock{200 to chat("摘要")}.use{server->try{ContextCompactor().compact(server.config(),listOf(Message("user",ConversationHistory.SUMMARY+"摘要"),Message("assistant","保留答复")),ContextPolicy());fail("no new content")}catch(e:IllegalArgumentException){assertTrue(e.message!!.contains("没有新增"));assertEquals(0,server.requests.size)}}
 }
 @Test fun automaticCompressionAlsoRunsBetweenCompleteToolTurns():Unit=runBlocking {
  var normalRequests=0
  Mock{o->
   if(isSummaryRequest(o))200 to chat("任务：读取 f。已读取部分内容，下一步回答用户。")
   else if(normalRequests++==0)200 to """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":"","tool_calls":[{"id":"read-1","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"f\",\"max_lines\":300}"}}]}}]}"""
   else 200 to chat("读完了，继续当前会话")
  }.use{server->
   val w=Workspace(temp.newFolder());w.write("f",(1..250).joinToString("\n"){"line-$it "+"x".repeat(120)});val sink=Sink()
   val prior=listOf(Message("user","上一轮已确认项目入口："+"p".repeat(1000)),Message("assistant","已记录入口与验收要求"))
   Agent().run(server.config(),w,"读取 f",emptyList(),sink,initialHistory=prior,policy=ContextPolicy(8192,true,80,0))
   assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(1,sink.compactions);assertEquals(2,normalRequests)
   val request=server.requests.last().array("messages");assertFalse(request.any{it.jsonObject.text("role")=="tool"})
  }
 }
 @Test fun cancellingAnInProgressSummaryDoesNotReplaceHistory():Unit=runBlocking {
  Mock{Thread.sleep(300);200 to chat("摘要")}.use{server->
   val original=listOf(Message("user","x".repeat(26000)),Message("assistant","旧回答"));val sink=Sink()
   val job=launch{Agent().run(server.config(),Workspace(temp.newFolder()),"继续",emptyList(),sink,original,ContextPolicy(8192,true,80,1))}
   withTimeout(5000){while(server.requests.isEmpty())delay(5)};job.cancelAndJoin()
   assertEquals(0,sink.compactions);assertEquals(original.first(),sink.messages.first());assertFalse(sink.messages.any{ConversationHistory.isSummary(it)})
  }
 }
 @Test fun reasoningMarkupIsNotPartOfTheSavedSummary():Unit=runBlocking {
  Mock{200 to chat("<think>private planning</think>\n目标与下一步已保留")}.use{server->
   val result=ContextCompactor().compact(server.config(),listOf(Message("user","文".repeat(10000)),Message("assistant","done")),ContextPolicy())
   assertEquals("目标与下一步已保留",result.summary)
  }
 }
 @Test fun summaryToolCallsAreRejectedBeforeAnyToolCanRun():Unit=runBlocking {
  Mock{200 to """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":"先调用工具","tool_calls":[{"id":"bad","type":"function","function":{"name":"read_file","arguments":"{}"}}]}}]}"""}.use{server->
   try{ContextCompactor().compact(server.config(),listOf(Message("user","文".repeat(10000)),Message("assistant","done")),ContextPolicy());fail("summary tools must be rejected")}catch(e:IllegalArgumentException){assertTrue(e.message!!.contains("原上下文保留"))}
   assertEquals(1,server.requests.size)
  }
 }

 @Test fun localEstimateDoesNotBlockRequestsWhenAutomaticCompactionIsDisabled():Unit=runBlocking {
  Mock{200 to chat("ok")}.use{server->
   val w=Workspace(temp.newFolder());val history=listOf(Message("user","旧需求"+"x".repeat(20000)),Message("assistant","记住了"))
   val sink=Sink();Agent().run(server.config(),w,"继续",emptyList(),sink,history,ContextPolicy(6000,false,80,1))
   assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(1,server.requests.size)
   assertEquals("继续",server.requests.single().array("messages").last().jsonObject.text("content"))
  }
 }
 @Test fun firstTurnLocalEstimateDoesNotHardBlockProviderRequest():Unit=runBlocking {
  Mock{200 to chat("服务端接受")}.use{server->
   val s=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),"原样保留".repeat(2600),emptyList(),s,policy=ContextPolicy(4096,true,80,0))
   assertEquals(1,server.requests.size);assertEquals(TaskState.COMPLETED,s.states.last());assertEquals("原样保留".repeat(2600),server.requests.single().array("messages").last().jsonObject.text("content"))
  }
 }
 @Test fun shortCustomSystemWithLongFirstTurnStillSendsProviderRequest():Unit=runBlocking {
  Mock{200 to chat("服务端接受")}.use{server->
   val s=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),"原样保留".repeat(2600),emptyList(),s,policy=ContextPolicy(4096,true,80,0),customSystem="保持简洁回答")
   assertEquals(1,server.requests.size);assertEquals(TaskState.COMPLETED,s.states.last());assertEquals("原样保留".repeat(2600),server.requests.single().array("messages").last().jsonObject.text("content"))
  }
 }
 @Test fun providerContextLimitForcesAutomaticCompactionEvenWhenLocalEstimateFits():Unit=runBlocking {
  var rejected=false
  Mock{req->when {
   isSummaryRequest(req)->200 to chat("历史需求已归纳，工作进度与验收条件已保留。")
   !rejected->{rejected=true;400 to """{"error":{"code":"context_length_exceeded","message":"maximum context length exceeded"}}"""}
   else->200 to chat("服务端校准后继续成功")
  }}.use{server->
   val sink=Sink();val prior=listOf(Message("user","旧需求 "+"x".repeat(60000)),Message("assistant","上一轮已完成部分工作"))
   Agent().run(server.config(),Workspace(temp.newFolder()),"继续执行",emptyList(),sink,prior,ContextPolicy())
   assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(1,sink.compactions)
   assertEquals(3,server.requests.size);assertTrue(isSummaryRequest(server.requests[1]));assertTrue(server.requests.any(::isSummaryRequest))
   assertTrue(server.requests.last().toString().contains("历史需求已归纳"))
  }
 }
 @Test fun autoCompactionKeepsLatestUserInstructionVerbatimWithZeroKeptTurns():Unit=runBlocking {
  Mock{r->200 to chat(if(isSummaryRequest(r))"之前的工作已整理" else "完成")}.use{server->
   val latest="只比较 A.kt 和 B.kt，不生成补丁。";val s=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),latest,emptyList(),s,listOf(Message("user","x".repeat(22000)),Message("assistant","done")),ContextPolicy(8192,true,60,0));assertEquals(1,s.compactions);assertEquals(TaskState.COMPLETED,s.states.last());assertEquals(latest,server.requests.last().array("messages").last().jsonObject.text("content"))
  }
 }
 @Test fun priorContextBeyondLocalWindowIsSentForProviderJudgment():Unit=runBlocking {
  Mock{200 to chat("已正常继续")}.use{server->
   val w=Workspace(temp.newFolder());val prior=listOf(Message("user","x".repeat(26000)),Message("assistant","已保留"))
   val sink=Sink();Agent().run(server.config(),w,"继续",emptyList(),sink,prior,ContextPolicy(8192,false,80,1))
   assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(1,server.requests.size)
   assertTrue(server.requests.single().array("messages").size>2)
  }
 }
 @Test fun oversizedToolOutputIsPagedBeforeTheNextProviderRequest():Unit=runBlocking {
  val toolReply="""{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":"","tool_calls":[{"id":"read-budget","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"large.txt\",\"max_lines\":300}"}}]}}]}"""
  Mock{req->200 to if(req.array("messages").last().jsonObject.text("role")=="tool")chat("ok") else toolReply}.use{server->
   val w=Workspace(temp.newFolder());w.write("large.txt","中文内容".repeat(5000))
   val sink=Sink();Agent().run(server.config(),w,"读取",emptyList(),sink,policy=ContextPolicy(8192,false,80,1))
   assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(2,server.requests.size)
   assertTrue(sink.messages.any{it.role=="tool"&&it.content.contains("中文内容") && "start_column=" in it.content})
   assertTrue(sink.budgets.all{it.decisionTokens<ContextPolicy(8192).requestLimit})
  }
 }
 @Test fun workspaceMetadataCountsTowardsBudget(){val h=listOf(Message("user","short"));val overhead=ContextTokens.overhead(Agent.systemFor("长项目名".repeat(25)));assertTrue(ContextTokens.withOverhead(h,overhead)>ContextTokens.request(h));assertEquals(ContextTokens.withOverhead(h,overhead),ContextTokens.request(h,Agent.systemFor("长项目名".repeat(25))))}
 @Test fun beforeAndAfterUseHostSystemNotPlainDefault():Unit=runBlocking {
  Mock{200 to chat("进度")}.use{server->val h=listOf(Message("user","文".repeat(16000)),Message("assistant","done"));val sys=Agent.systemFor("项目元数据");val r=ContextCompactor().compact(server.config(),h,ContextPolicy(),sys);assertEquals(ContextTokens.request(h,sys),r.beforeTokens);assertEquals(ContextTokens.request(r.messages,sys),r.afterTokens)}
 }
 @Test fun smallSummaryPayloadsIncludingEscapingAndCarriedSummaryFit():Unit=runBlocking {
  Mock{200 to chat("压缩进度".repeat(30))}.use{server->val win=3072;val h=listOf(Message("user",("中\"\\\n").repeat(5500)),Message("assistant","done"));ContextCompactor().compact(server.config(),h,ContextPolicy(win,true,75,0));assertTrue(server.requests.size>5);assertTrue(server.requests.all{ContextTokens.text(it.toString())+32L<=win.toLong()*4/5})}
 }

 @Test fun lowThresholdAndNonReducingSummaryDoNotBlockASmallValidWindow():Unit=runBlocking {
  Mock{req->200 to chat(if(isSummaryRequest(req))"冗长".repeat(300) else "继续完成")}.use{server->val h=listOf(Message("user","hi"),Message("assistant","ok"));val sink=Sink();Agent().run(server.config(),Workspace(temp.newFolder()),"再问",emptyList(),sink,h,ContextPolicy(6144,true,20,0));assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(0,sink.compactions);assertTrue(server.requests.any(::isSummaryRequest));assertEquals("hi",server.requests.last().array("messages")[1].jsonObject.text("content"))}
 }
 @Test fun failedAutomaticSummaryFallsBackToLocalHandoffAndContinues():Unit=runBlocking {
  Mock{req->if(isSummaryRequest(req))500 to """{"error":{"message":"summary unavailable"}}""" else 200 to chat("继续完成")}.use{server->
   val sink=Sink();Agent(api=ApiClient(retryPolicy=RetryPolicy(maxAttempts=1))).run(server.config(),Workspace(temp.newFolder()),"继续",emptyList(),sink,listOf(Message("user","x".repeat(24000)),Message("assistant","old")),ContextPolicy(8192,true,80,1))
   assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(2,server.requests.size);assertTrue(isSummaryRequest(server.requests.first()));assertFalse(isSummaryRequest(server.requests.last()))
   assertTrue(sink.messages.first().content.startsWith(ConversationHistory.SUMMARY+"[本地摘录"));assertEquals(1,sink.compactions)
  }
 }

 @Test fun providerUsageTriggersCompactionAcrossSavedTurnsBeforeLocalEstimateReachesThreshold():Unit=runBlocking {
  val policy=ContextPolicy(12000,true,80,1)
  Mock{req->200 to if(isSummaryRequest(req))chat("旧需求已归档") else chat("完成",10_000)}.use{server->
   val cfg=server.config();val w=Workspace(temp.newFolder());val first=Sink()
   Agent().run(cfg,w,"旧任务 "+"x".repeat(5800),emptyList(),first,policy=policy)
   assertTrue(first.budgets.first().localTokens<policy.triggerTokens)
   assertNotNull(first.messages.last().contextSample)
   val saved=parseMessages(messagesJson(first.messages));val second=Sink()
   Agent().run(cfg,w,"继续",emptyList(),second,saved,policy)
   assertEquals(1,second.compactions);assertEquals(TaskState.COMPLETED,second.states.last())
   val used=second.budgets.first()
   assertTrue(used.localTokens<policy.triggerTokens);assertTrue(used.decisionTokens>=policy.triggerTokens)
   assertEquals(10_000,used.sampleInputTokens);assertFalse(second.budgets.last().calibrated)
   assertEquals("继续",server.requests.last().array("messages").last().jsonObject.text("content"))
   assertFalse(server.requests.any{it.toString().contains("context_sample")})
  }
 }
 @Test fun lowerServiceUsageAvoidsEarlyCompactionButChangingSystemRestoresFallback():Unit=runBlocking {
  val policy=ContextPolicy(12000,true,80,1)
  Mock{req->200 to if(isSummaryRequest(req))chat("旧需求已归档") else chat("完成",6250)}.use{server->
   val cfg=server.config();val w=Workspace(temp.newFolder());val first=Sink()
   Agent().run(cfg,w,"旧任务 "+"x".repeat(25000),emptyList(),first,policy=ContextPolicy())
   val second=Sink();Agent().run(cfg,w,"继续",emptyList(),second,first.messages,policy)
   assertTrue(second.budgets.first().localTokens>=policy.triggerTokens)
   assertTrue(second.budgets.first().decisionTokens<policy.triggerTokens)
   assertEquals(0,second.compactions);assertEquals(TaskState.COMPLETED,second.states.last())
   val changed=Sink();Agent().run(cfg,w,"继续",emptyList(),changed,first.messages,policy,customSystem="本轮输出英文")
   assertFalse(changed.budgets.first().calibrated);assertEquals(1,changed.compactions)
  }
 }
 @Test fun obviouslyInconsistentUsageDoesNotReplaceFallback():Unit=runBlocking {
  Mock{200 to chat("完成",15)}.use{server->
   val cfg=server.config();val w=Workspace(temp.newFolder());val first=Sink()
   Agent().run(cfg,w,"问题",emptyList(),first);assertNull(first.messages.last().contextSample)
   val second=Sink();Agent().run(cfg,w,"继续",emptyList(),second,first.messages)
   assertFalse(second.budgets.single().calibrated)
  }
 }
 @Test fun manualCompactionFocusIsIncludedOnlyInSummaryRequests():Unit=runBlocking {
  Mock{200 to chat("保留接口决策")}.use{server->
   val before=listOf(Message("user","文".repeat(16000)),Message("assistant","done"))
   val r=ContextCompactor().compact(server.config(),before,ContextPolicy(),focus="优先保留 API 更动")
   assertTrue(server.requests.all{isSummaryRequest(it) && it.array("messages").last().jsonObject.text("content").contains("优先保留 API 更动")})
   assertFalse(messagesJson(r.messages).contains("优先保留 API 更动"))
  }
 }


 @Test fun auditUserPastedSummaryHeaderIsStillALiveTurn():Unit=runBlocking {
  Mock{200 to chat("已归纳旧记录")}.use{server->
   val user=Message("user",ConversationHistory.SUMMARY+"这是我粘贴的资料，请逐句核对",turnId="manual-input")
   val src=listOf(Message("user","旧记录".repeat(3000)),Message("assistant","reply"),user)
   val r=ContextCompactor().compact(server.config(),src,ContextPolicy(keepRecentTurns=0),protectLatestUser=true)
   assertEquals(user,r.messages.last());assertFalse(ConversationHistory.isSummary(user))
  }
 }
 @Test fun auditUnclosedReasoningDoesNotReplaceTheSource():Unit=runBlocking {
  Mock{200 to chat("<think>unfinished");}.use{server->
   val source=listOf(Message("user","资料文本段".repeat(2000)))
   val attempt=runCatching{ContextCompactor().compact(server.config(),source,ContextPolicy())}
   assertTrue("reasoning-only response committed as transcript",attempt.isFailure);assertEquals(1,server.requests.size)
  }
 }
 @Test fun auditSummaryNeverReceivesSystemOrToolsForEitherProtocol():Unit=runBlocking {
  for(proto in listOf(Protocol.CHAT,Protocol.RESPONSES)){
   Mock{200 to if(proto==Protocol.CHAT)chat("已归纳") else """{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"已归纳"}]}]}"""}.use{server->
    val config=server.config(proto);val custom="SYSTEM_ONLY_101";val source=listOf(Message("user","SAMPLE数据样本".repeat(2500)),Message("assistant","done"))
    val r=ContextCompactor().compact(config,source,ContextPolicy(keepRecentTurns=0),custom)
    val req=server.requests.single();assertFalse("tools" in req);assertFalse(req.toString().contains(custom));assertTrue(req.toString().contains("SAMPLE"))
    val next=ApiClient.payload(config,r.messages,custom,Agent.tools());assertTrue(next.toString().contains(custom));assertFalse(messagesJson(r.messages).contains(custom))
   }
  }
 }

 @Test fun auditAutomaticSummaryOmitsCurrentUserAndReferencesButSendsBothVerbatim():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("sample.txt","MARKER_ATTACHED_NOW")
  val latest=ConversationHistory.SUMMARY+"MARKER_USER_NOW";val refs=listOf("sample.txt")
  val expected=latest+ReferenceBundle.read(w,refs).forRequest(w,refs)
  val previous=listOf(Message("user","old "+"x".repeat(22000)),Message("assistant","done"))
  Mock{req->200 to chat(if(isSummaryRequest(req))"已归纳旧记录" else "完成")}.use{server->
   val sink=Sink();Agent().run(server.config(),w,latest,refs,sink,previous,ContextPolicy(8192,true,60,0),customSystem="SYSTEM_AUDIT_ONLY")
   assertEquals(1,sink.compactions);assertEquals(TaskState.COMPLETED,sink.states.last())
   val summaries=server.requests.filter(::isSummaryRequest);assertTrue(summaries.isNotEmpty())
   assertTrue(summaries.none{it.toString().contains("MARKER_")||it.toString().contains("SYSTEM_AUDIT_ONLY")||"tools" in it})
   val wire=server.requests.last().array("messages");assertTrue(wire.first().jsonObject.text("content").contains("SYSTEM_AUDIT_ONLY"))
   assertEquals(expected,wire.last().jsonObject.text("content"))
  }
 }

 @Test fun thirtyReadsAreBoundedTogetherAndAllHaveRealCursors():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("big.kt","界".repeat(32000))
  val tools=buildJsonArray{repeat(30){i->add(buildJsonObject{
   put("id","id$i");put("type","function");put("function",buildJsonObject{put("name","read_file");put("arguments","{\"path\":\"big.kt\"}")})
  })}}
  val batch="""{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","tool_calls":$tools}}]}"""
  Mock{req->200 to if(req.array("messages").last().jsonObject.text("role")=="tool")chat("done") else batch}.use{server->
   val sink=Sink();val policy=ContextPolicy()
   Agent().run(server.config(),w,"审查",emptyList(),sink,policy=policy)
   assertEquals(TaskState.COMPLETED,sink.states.last());assertEquals(2,server.requests.size)
   val pages=sink.messages.filter{it.role=="tool"};assertEquals(30,pages.size)
   assertTrue(sink.budgets.all{it.decisionTokens<policy.requestLimit})
   assertTrue(pages.sumOf{ToolBatchBudget.payloadCost(it.content)}<=65536)
   for((i,m) in pages.withIndex()){
    assertEquals("id$i",m.callId);val col=m.content.substringAfter("start_column=").removeSuffix("]").toInt()
    assertEquals(m.content.count{it=='界'}+1,col);assertTrue(col>1)
   }
   println("30 reads: payload=${pages.sumOf{ToolBatchBudget.payloadCost(it.content)}} peak=${sink.budgets.maxOf{it.decisionTokens}}")
  }
 }
 @Test fun compressionRetriesSameSliceAndCommitsOnlyCompleteReply():Unit=runBlocking {
  var attempts=0
  Mock{200 to if(attempts++==0)"""{"choices":[{"finish_reason":"length","message":{"content":"partial-only"}}]}""" else chat("完整摘要")}.use{server->
   val active=Message("user","当前需求",turnId="now")
   val source=listOf(Message("user","FIRST"+"文".repeat(25000)+"LAST"),active)
   val result=ContextCompactor().compact(server.config(),source,ContextPolicy(),protectLatestUser=true)
   assertTrue(server.requests.size>=3);assertTrue(server.requests.take(2).all{"FIRST" in it.toString()})
   assertTrue(server.requests.last().toString().contains("LAST"));assertTrue(server.requests.none{"partial-only" in it.toString()})
   assertEquals("完整摘要",result.summary);assertEquals(active,result.messages.last())
  }
 }
 @Test fun repeatedSizeFailureFallsBackWithoutOrphaningCallsOrLosingLatestUser():Unit=runBlocking {
  Mock{413 to "too large"}.use{server->
   val active=Message("user","当前指令原文",turnId="active")
   val history=listOf(Message("user","验收标准 A"),Message("assistant",calls=listOf(ToolCall("r","read_file","{\"path\":\"src/App.kt\"}"))),Message("tool","文".repeat(70000),callId="r"),active)
   val policy=ContextPolicy(65536);val result=ContextCompactor().compact(server.config(),history,policy,protectLatestUser=true)
   assertEquals(3,server.requests.size);assertTrue(result.summary.startsWith("[本地摘录"));assertTrue("验收标准 A" in result.summary);assertTrue("src/App.kt" in result.summary)
   assertTrue(result.afterTokens<policy.requestLimit);assertTrue(ContextTokens.messages(result.messages)>=ContextPolicy.DEFAULT_SUMMARY_TOKENS)
   assertEquals(active,result.messages.last());assertEquals(1,result.messages.count{it==active});assertEquals(result.messages,ConversationHistory.readyForTurn(result.messages))
  }
 }
 @Test fun legacy231PercentSessionRecoversAfterStreamOverflowAndKeepsLatestInstruction():Unit=runBlocking {
  val policy=ContextPolicy()
  val calls=(1..15).map{ToolCall("group-$it","dispatch_subagents","{}")}
  val history=listOf(Message("user","验收：保留任务和实现路径"),Message("assistant",calls=calls))+
   calls.map{Message("tool","结果".repeat(10400),callId=it.id)}
  var attempts=0
  Mock{req->when {
   !isSummaryRequest(req)->200 to chat("接续成功")
   attempts++==0->200 to ("data: "+"x".repeat(2*1024*1024+32)+"\n\n")
   else->200 to chat("验收：保留任务和实现路径；入口 src/Main.kt")
  }}.use{server->
   val sink=Sink();val latest="继续核查主入口，保留当前分支"
   Agent().run(server.config(),Workspace(temp.newFolder()),latest,emptyList(),sink,parseMessages(messagesJson(history)),policy)
   val before=sink.budgets.first().decisionTokens;val after=sink.budgets.last().decisionTokens
   assertTrue(before in 625000..640000);assertTrue(after in ContextPolicy.DEFAULT_SUMMARY_TOKENS until policy.triggerTokens)
   assertEquals(1,sink.compactions);assertEquals(TaskState.COMPLETED,sink.states.last())
   assertTrue(server.requests.filter(::isSummaryRequest).all{latest !in it.toString() && ContextTokens.text(it.toString())<=policy.windowTokens*4/5})
   assertTrue("10240 tokens" in server.requests.last(::isSummaryRequest).toString())
   val normal=server.requests.single{!isSummaryRequest(it)}.array("messages")
   assertEquals(latest,normal.last().jsonObject.text("content"));assertEquals(1,normal.count{it.jsonObject.text("content")==latest})
   assertTrue(normal.none{it.jsonObject.text("role")=="tool"});assertTrue("src/Main.kt" in normal.toString())
   println("legacy recovery: before=$before after=$after summaryRequests=$attempts")
  }
 }
 @Test fun historyCalibrationSurvivesToolResultsAndMissingUsageButNotScopeChange():Unit=runBlocking {
  Mock{200 to chat("ok")}.use{server->
   val config=server.config();val tools=Agent.tools();val meter=RequestBudget(config,"sys",tools,true)
   val initial=listOf(Message("user","a".repeat(15000)))
   val sample=meter.sample(meter.measure(initial),5000)!!
   val history=initial+Message("assistant",calls=listOf(ToolCall("t","grep","{}")),contextSample=sample)+Message("tool","hit",callId="t")+Message("assistant","result")
   val saved=HistoryCost.read(parseMessages(messagesJson(history)))
   assertEquals(meter.measure(history),saved.calibrated(config,"sys",tools,true));assertTrue(meter.measure(history).calibrated)
   assertNull(saved.calibrated(config,"different",tools,true))
  }
 }
 @Test fun priorServerUsagePreventsJumpTo100PercentAutoCompaction():Unit=runBlocking {
  val policy=ContextPolicy(windowTokens=20_000,autoCompact=true,thresholdPercent=80,keepRecentTurns=1)
  Mock{req->200 to if(isSummaryRequest(req))chat("不应压缩") else chat("继续成功",10_400)}.use{server->
   // Local estimate for this Chinese history exceeds 100% of 20K window, but provider last reported 50% (10,000).
   val prior=listOf(Message("user","中文项目历史记录".repeat(1600)),Message("assistant","已分析核心结构"))
   val sink=Sink()
   Agent().run(server.config(),Workspace(temp.newFolder()),"继续排查下一步",emptyList(),sink,prior,policy,priorUsageTokens=10_000)
   assertEquals(0,sink.compactions)
   assertEquals(1,server.requests.size)
   assertEquals(TaskState.COMPLETED,sink.states.last())
   assertTrue(sink.budgets.first().calibrated)
   assertTrue("expected calibrated decision near 50%, got ${sink.budgets.first().decisionTokens}",sink.budgets.first().decisionTokens<policy.triggerTokens)
  }
 }
 @Test fun targetMilestoneUpdatesKeepServerCalibrationScopeStable():Unit=runBlocking {
  Mock{200 to chat("ok")}.use{server->
   val config=server.config();val tools=Agent.tools()
   val sys1="base\nPersisted milestone state:\n[{\"title\":\"第一步\",\"status\":\"in_progress\",\"evidence\":\"\"}]"
   val sys2="base\nPersisted milestone state:\n[{\"title\":\"第一步\",\"status\":\"completed\",\"evidence\":\"已通过\"}]"
   val meter1=RequestBudget(config,sys1,tools,true)
   val initial=listOf(Message("user","文".repeat(12000)))
   val sample=meter1.sample(meter1.measure(initial),10_000)!!
   val history=initial+Message("assistant","done",contextSample=sample)+Message("user","下一步")
   val meter2=RequestBudget(config,sys2,tools,true)
   val budget=meter2.measure(history)
   assertTrue("milestone change must not drop server calibration",budget.calibrated)
   assertEquals(10_000,budget.sampleInputTokens)
  }
 }
 @Test fun largeWindowCompactsInSinglePassWithout40kFragmentation():Unit=runBlocking {
  Mock{200 to chat("结构化交接摘要：已完成关键分析，下一步实施修复。")}.use{server->
   val prior=listOf(
    Message("user","a".repeat(95_000)),
    Message("assistant","b".repeat(25_000)),
    Message("user","最近问题"),
    Message("assistant","最近答复"),
   )
   val r=ContextCompactor().compact(server.config(),prior,ContextPolicy(windowTokens=272_000,keepRecentTurns=1))
   assertEquals(1,server.requests.size)
   assertTrue(r.afterTokens<r.beforeTokens)
  }
 }
 @Test fun retryCeilingResetsAfterSuccessfulChunk():Unit=runBlocking {
  var call=0
  Mock{
   call++
   if(call==1) 413 to """{"error":{"message":"payload too large"}}"""
   else 200 to chat("阶段摘要 $call")
  }.use{server->
   val prior=listOf(Message("user","a".repeat(30_000)),Message("assistant","ok"))
   val r=ContextCompactor(ApiClient(retryPolicy=RetryPolicy(maxAttempts=1))).compact(server.config(),prior,ContextPolicy(windowTokens=20_000,keepRecentTurns=0))
   assertTrue("expected retry ceiling reset instead of fragmentation, got ${server.requests.size} calls",server.requests.size<=4)
   assertTrue(r.afterTokens<r.beforeTokens)
  }
 }
 @Test fun gptSummaryDeadlineIncludesSuccessfulChunks():Unit=runBlocking {
  val now=java.util.concurrent.atomic.AtomicLong(0L)
  Mock{now.addAndGet(241_000_000_000L);200 to chat("上游摘要")}.use{server->
   val history=listOf(Message("user","A".repeat(180000)),Message("assistant","ok"))
   val result=ContextCompactor(clock=now::get).compact(server.config(),history,ContextPolicy(windowTokens=20000,keepRecentTurns=0))
   assertEquals(2,server.requests.size)
   assertTrue(result.summary.startsWith("[本地摘录"))
   assertTrue(result.afterTokens<result.beforeTokens)
  }
 }
 @Test fun summaryBackoffRecoversOnSamePart():Unit=runBlocking {
  var call=0
  val waits=mutableListOf<Long>()
  Mock{when(++call){1->429 to "limit";2->503 to "busy";else->200 to chat("完整摘要")}}.use{server->
   val history=listOf(Message("user","文".repeat(25000)))
   val result=ContextCompactor(ApiClient(retryDelay={waits+=it})).compact(server.config(),history,ContextPolicy(keepRecentTurns=0))
   assertEquals(3,server.requests.size);assertEquals(1,server.requests.distinct().size)
   assertEquals(2,waits.size);assertEquals("完整摘要",result.summary)
  }
 }
 @Test fun cancelledSummaryDoesNotFallBackToLocalText():Unit=runBlocking {
  val waiting=CompletableDeferred<Unit>()
  Mock{503 to "busy"}.use{server->
   val history=listOf(Message("user","文".repeat(25000)))
   val op=async {ContextCompactor(ApiClient(retryDelay={waiting.complete(Unit);awaitCancellation()})).compact(server.config(),history,ContextPolicy(keepRecentTurns=0))}
   withTimeout(5000){waiting.await()};op.cancelAndJoin()
   assertTrue(op.isCancelled);assertEquals(1,server.requests.size)
  }
 }
 @Test fun compactionAppliesCrossProtocolLimitsAndLowersReasoning() {
  val msgs=listOf(Message("user","summarize"))
  val chatClassic=ApiClient.payload(ApiConfig("1","p","https://api.example.com/v1","gpt-4o",Protocol.CHAT,"sk-123456",reasoningEffort="max"),msgs,ContextCompactor.SUMMARY_SYSTEM,JsonArray(emptyList()),summaryTarget=10_240)
  assertEquals(10_240,(chatClassic["max_tokens"] as JsonPrimitive).int)
  assertEquals("low",chatClassic.text("reasoning_effort"))
  val chatGpt5=ApiClient.payload(ApiConfig("2","p","https://api.example.com/v1","gpt-5.4",Protocol.CHAT,"sk-123456",reasoningEffort="xhigh"),msgs,ContextCompactor.SUMMARY_SYSTEM,JsonArray(emptyList()),summaryTarget=10_240)
  assertEquals(10_240,(chatGpt5["max_completion_tokens"] as JsonPrimitive).int)
  assertEquals("low",chatGpt5.text("reasoning_effort"))
  val responses=ApiClient.payload(ApiConfig("3","p","https://api.example.com/v1","gpt-5.4",Protocol.RESPONSES,"sk-123456",reasoningEffort="ultra"),msgs,ContextCompactor.SUMMARY_SYSTEM,JsonArray(emptyList()),summaryTarget=10_240)
  assertEquals(10_240,(responses["max_output_tokens"] as JsonPrimitive).int)
  assertEquals("low",responses.obj("reasoning").text("effort"))
  val claude=ApiClient.payload(ApiConfig("4","p","https://api.anthropic.com/v1","claude-sonnet-4",Protocol.CLAUDE,"sk-123456",reasoningEffort="max"),msgs,ContextCompactor.SUMMARY_SYSTEM,JsonArray(emptyList()),summaryTarget=10_240)
  assertEquals(10_240,(claude["max_tokens"] as JsonPrimitive).int)
  assertNull(claude["thinking"])
  val gemini=ApiClient.payload(ApiConfig("5","p","https://generativelanguage.googleapis.com/v1beta","gemini-2.5-pro",Protocol.GEMINI,"sk-123456",reasoningEffort="max"),msgs,ContextCompactor.SUMMARY_SYSTEM,JsonArray(emptyList()),summaryTarget=10_240)
  assertEquals(10_240,(gemini.obj("generationConfig")["maxOutputTokens"] as JsonPrimitive).int)
  assertNull(gemini.obj("generationConfig")["thinkingConfig"])
 }

}
