package dev.andcode.workbench

import dev.andcode.core.ContextBudget
import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class ContextMeterTest {
 @Test fun gridUsesTheDisplayedTotalAndNoPhantomEmptyHistory(){
  val parts=contextParts("[]","x".repeat(9000),6000)
  assertEquals(listOf(0,1),parts.map{it.index})
  val meter=ContextMeter(5440,272000,"本地估算")
  val cells=contextGrid(parts,meter)
  assertEquals(400,cells.size);assertEquals(392,cells.count{it==-1})
  assertEquals(4,cells.count{it==0});assertEquals(4,cells.count{it==1})
  assertEquals("2%",meter.percent);assertEquals(266560,meter.remaining)
 }
 @Test fun runningBudgetOverridesTheLastReportOnlyOnTheCurrentThread(){
  val task=Rows.Task().apply{id="t";profileId="p";model="m"}
  val state=WorkbenchUi(task=task,profileId="p",modelId="m",usageTokens=84100,contextTokensExact=true,runningId="t",lastContextBudget=ContextBudget(99000,94000,84100))
  assertEquals("服务端校准估算",state.contextMeter().source);assertEquals(94000,state.contextMeter().used)
  // Uncalibrated local estimate must not clobber a verified provider usage figure for the same config.
  val uncalibrated=state.copy(lastContextBudget=ContextBudget(199000,199000,null))
  assertEquals(84100,uncalibrated.contextMeter().used)
  assertEquals("上次请求 · 服务端",uncalibrated.contextMeter().source)
  val other=state.copy(runningId="other");assertEquals(84100,other.contextMeter().used)
  assertEquals("上次请求 · 服务端",other.contextMeter().source)
  assertEquals("上次请求 · 原模型",other.copy(modelId="different").contextMeter().source)
 }
 @Test fun parallelThreadsNeverBorrowAnUnkeyedReport(){
  val task=Rows.Task().apply{id="a";profileId="p";model="m"}
  val foreign=ContextBudget(81000,79000,70000)
  val state=WorkbenchUi(task=task,profileId="p",modelId="m",runningIds=setOf("a","b"),
   usageTokens=1234,lastContextBudget=foreign,liveContextBudgets=mapOf("b" to foreign))
  assertNull(state.contextAnchor())
  assertEquals(1234,state.contextMeter().used)
  assertNull(state.copy(liveContextBudgets=emptyMap()).currentLastContextBudget)
  val own=ContextBudget(7200,7000,6800)
  assertEquals(7000,state.copy(liveContextBudgets=mapOf("a" to own,"b" to foreign)).contextMeter().used)
 }
 @Test fun changedModelUsesLocalHistoryForBothDraftAndLabel(){
  val t=Rows.Task().apply{id="a";profileId="p";model="before"}
  val state=WorkbenchUi(task=t,profileId="p",modelId="after",historyTokens=1800,contextOverhead=200,
   usageTokens=91000,savedBudget=ContextBudget(94000,91000,90000))
  assertNull(state.contextAnchor())
  assertEquals(2000,state.contextMeter().used)
  val draft=state.copy(contextTokensExact=true,pendingEstimate=500 to "")
  assertEquals(2500,draft.contextMeter().used)
  assertEquals("发送前估算 · 本地估算 2K + 待发送 500",draft.contextMeter().source)
  assertEquals(2500,draft.submissionBudget()?.decisionTokens)
 }
 @Test fun gridHandlesZeroOverflowAndUnknownParts(){
  val meter=ContextMeter(0,1024,"本地估算")
  assertTrue(contextGrid(emptyList(),meter).all{it<0})
  assertEquals("<1%",meter.copy(used=1).percent)
  assertEquals(200,contextGrid(emptyList(),meter.copy(used=512)).count{it==4})
  val full=meter.copy(used=2048);assertEquals("200%",full.percent);assertEquals(0,full.remaining)
  val parts=listOf(ContextPart("a",Int.MAX_VALUE,0),ContextPart("b",Int.MAX_VALUE,1))
  assertEquals(200,contextGrid(parts,full).count{it==1})
  assertEquals("272K",shortTokens(272000));assertEquals("1.5M",shortTokens(1500000))
 }

 @Test fun changedProtocolEndpointOrEffortUsesLocalTotalWithoutMixingOldUsage(){
  val profile=Rows.Profile().apply{id="p";protocol="CHAT";baseUrl="https://example.test/v1";model="m";reasoningEffort="high"}
  val task=Rows.Task().apply{id="t";profileId="p";protocol="CHAT";baseUrl="https://example.test/v1";model="m";reasoningEffort="high"}
  fun meter()=WorkbenchUi(task=task,profileId="p",profiles=listOf(profile),modelId="m").recountContext(368,12221)
  assertEquals(12221,meter().contextMeter().used)
  fun verifyLocal(){val s=meter();assertEquals("本地估算",s.contextMeter().source);assertEquals(368+s.contextOverhead,s.contextMeter().used)}
  profile.protocol="RESPONSES";verifyLocal();profile.protocol="CHAT"
  profile.baseUrl="https://other.test/v1";verifyLocal();profile.baseUrl="https://example.test/v1/"
  profile.reasoningEffort="ultra";verifyLocal();assertTrue(meter().projectSystem.contains("[AndCode ultra delegation policy]"))
  profile.reasoningEffort="high";assertEquals(12221,meter().contextMeter().used)
 }
 @Test fun planWithTargetHasGoalButNoInstructionsToInvokeMissingTools(){
  val p=Rows.Profile().apply{id="api";reasoningEffort="ultra"}
  val s=WorkbenchUi(planMode=true,targetGoal="复核文稿",profileId="api",profiles=listOf(p),contextCommands=true).recountContext()
  assertTrue(s.projectSystem.contains("复核文稿"));assertTrue(s.projectSystem.contains("[AndCode plan-only mode]"))
  assertFalse(s.projectSystem.contains("Call update_goal_plan"));assertFalse(s.projectSystem.contains("[AndCode ultra delegation policy]"))
  assertEquals(dev.andcode.core.ContextTokens.overhead(s.projectSystem,true,dev.andcode.core.Agent.tools(planMode=true)),s.contextOverhead)
 }

 @Test fun rankingUsesEachCallsOwnTurnEvenWhenIdsRepeat(){
  val raw=dev.andcode.core.messagesJson(listOf("grep","read_file","grep").flatMap { name ->
   listOf(dev.andcode.core.Message("assistant",calls=listOf(dev.andcode.core.ToolCall("same",name,"{}"))),
    dev.andcode.core.Message("tool",if(name=="grep")"hit" else "文".repeat(1000),callId="same"))
  })
  val ranking=contextParts(raw,"",0).single{it.index==3}.ranking
  assertEquals(listOf("read_file","grep"),ranking.map{it.name});assertEquals(listOf(1,2),ranking.map{it.count})
 }

}
