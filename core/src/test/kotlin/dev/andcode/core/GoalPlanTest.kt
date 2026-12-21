package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class GoalPlanTest {
 @get:Rule val temp=TemporaryFolder()
 private fun names(tools:JsonArray)=tools.map{it.jsonObject.obj("function").text("name")}
 @Test fun toolOnlyAppearsForTargetModeParent(){
  assertFalse("update_goal_plan" in names(Agent.tools()))
  assertTrue("update_goal_plan" in names(Agent.tools(targetMode=true)))
  assertTrue("update_goal_plan" in names(Agent.tools(workDirectory=false,targetMode=true)))
  assertFalse("update_goal_plan" in names(Agent.tools(subagent=true,targetMode=true)))
 }
 @Test fun completedMilestonesRequireObservedEvidence(){
  val valid=listOf(GoalStep("定位", "completed","已读取 src/Main.kt"),GoalStep("验证","in_progress"),GoalStep("交付"))
  assertEquals(valid,GoalPlan.read(GoalPlan.json(valid)))
  assertThrows(IllegalArgumentException::class.java){GoalPlan.read(GoalPlan.json(listOf(GoalStep("验证","completed"))))}
 }
 @Test fun parallelWorkAndLongPlansSurviveRoundTrip(){
  val plan=List(48){GoalStep("步骤$it"+"a".repeat(122),"in_progress","b".repeat(500))}
  assertEquals(plan,GoalPlan.decode(GoalPlan.json(plan).toString()))
 }
 @Test fun rejectsDuplicateOrInvalidPlans(){
  for(steps in listOf(emptyList(),listOf(GoalStep("重复"),GoalStep("重复")),listOf(GoalStep("")),listOf(GoalStep("unknown","invented")),listOf(GoalStep("test","blocked","\u0000")))){
   assertThrows(IllegalArgumentException::class.java){GoalPlan.read(GoalPlan.json(steps))}
  }
 }
 @Test fun fieldsMustBeStringsRatherThanMalformedModelTypes(){
  for(text in listOf("[{\"title\":7,\"status\":\"pending\",\"evidence\":\"\"}]","[{\"title\":\"a\",\"status\":null,\"evidence\":\"\"}]","[{\"title\":\"a\",\"status\":\"pending\",\"evidence\":{}}]")){
   assertThrows(IllegalArgumentException::class.java){GoalPlan.read(Json.parseToJsonElement(text).jsonArray)}
  }
 }
 @Test fun persistedJsonRoundTripsAndCorruptStateDoesNotBreakTheUi(){
  val steps=listOf(GoalStep("解释😀","completed","资料已核对"),GoalStep("执行","blocked","等待用户批准"))
  assertEquals(steps,GoalPlan.decode(GoalPlan.json(steps).toString()));assertTrue(GoalPlan.decode("invalid").isEmpty());assertTrue(GoalPlan.decode("").isEmpty())
 }
 @Test fun turnPlanIsAvailableOnlyForNormalParent() {
  for(work in listOf(false,true)) {
   assertTrue("update_plan" in names(Agent.tools(workDirectory=work)))
   assertFalse("update_plan" in names(Agent.tools(workDirectory=work,subagent=true)))
   assertFalse("update_plan" in names(Agent.tools(workDirectory=work,planMode=true)))
   assertFalse("update_plan" in names(Agent.tools(workDirectory=work,targetMode=true)))
  }
 }
 @Test fun bothApiProtocolsDeliverStructuredPlansToTheSink() = exercisePlans(true)
 @Test fun bothApiProtocolsRecordTurnPlanWithoutSettingTarget() = exercisePlans(false)
 private fun exercisePlans(target:Boolean):Unit=runBlocking {
  val name = if(target) "update_goal_plan" else "update_plan"
  for(protocol in listOf(Protocol.CHAT,Protocol.RESPONSES)){
   val calls=AtomicInteger();val plans=mutableListOf<List<GoalStep>>();val states=mutableListOf<TaskState>();var lastHistory=emptyList<Message>()
   val steps=listOf(GoalStep("定位","completed","已阅读入口文件"),GoalStep("修改","in_progress"),GoalStep("验证","pending"))
   val arguments=buildJsonObject{put("steps",GoalPlan.json(steps))}.toString()
   val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
   server.createContext("/"){exchange->
    val request=Json.parseToJsonElement(exchange.requestBody.use{it.readBytes().toString(Charsets.UTF_8)}).jsonObject
    val first=calls.getAndIncrement()==0
    val tool=if(protocol==Protocol.CHAT)request.array("tools").any{it.jsonObject.obj("function").text("name")==name} else request.array("tools").any{it.jsonObject.text("name")==name}
    check(tool);check(request.toString().contains("TARGET_FIXTURE") == target)
    val body=if(protocol==Protocol.CHAT)buildJsonObject{put("choices",buildJsonArray{add(buildJsonObject{put("message",buildJsonObject{put("role","assistant");put("content",if(first)"" else "继续实施")
     if(first)put("tool_calls",buildJsonArray{add(buildJsonObject{put("id","plan-1");put("type","function");put("function",buildJsonObject{put("name",name);put("arguments",arguments)})})})
    })})})} else buildJsonObject{put("status","completed");put("output",buildJsonArray{if(first)add(buildJsonObject{put("type","function_call");put("call_id","plan-1");put("name",name);put("arguments",arguments)}) else add(buildJsonObject{put("type","message");put("role","assistant");put("content",buildJsonArray{add(buildJsonObject{put("type","output_text");put("text","继续实施")})})})})}
    val bytes=body.toString().toByteArray();exchange.responseHeaders.add("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.size.toLong());exchange.responseBody.use{it.write(bytes)}
   };server.start()
   try{
    val events=mutableMapOf<String,String>();var receipt=""
    val sink=object:AgentSink{
     override suspend fun goalPlan(steps:List<GoalStep>){plans+=steps}
     override suspend fun state(state:TaskState,detail:String){states+=state}
     override suspend fun event(kind:String,title:String,detail:String,status:String,patchId:String)=newId().also { events[it]=kind }
     override suspend fun updateEvent(id:String,detail:String,status:String){if(events[id]==name && status=="COMPLETED")receipt=detail}
     override suspend fun patch(draft:PatchDraft){fail("planning must not create patches")}
     override suspend fun history(messages:List<Message>){lastHistory=messages.toList()}
     override fun delta(eventId:String,text:String){}
    }
    Agent().run(ApiConfig("id","test","http://127.0.0.1:${server.address.port}","mock",protocol,"fixture-key"),Workspace(temp.newFolder()),"推进目标",emptyList(),sink,targetMode=target,targetContext="TARGET_FIXTURE")
    assertEquals(steps,GoalPlan.read(Json.parseToJsonElement(receipt).jsonObject.array("steps")))
    assertEquals(if(target) listOf(steps) else emptyList(),plans);assertEquals(TaskState.COMPLETED,states.last());assertEquals(2,calls.get());assertTrue(lastHistory.any{it.role=="tool"&&it.content.contains("SAVED")})
   }finally{server.stop(0)}
  }
 }
}
