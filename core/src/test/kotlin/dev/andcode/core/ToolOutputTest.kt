package dev.andcode.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ToolOutputTest {
 private fun bounded(tool:String,source:JsonObject,offset:Int=0):JsonObject {
  val out=ToolOutput.forModel(tool,source.toString(),buildJsonObject{put("offset",offset)})
  assertTrue(out.length<=ToolOutput.MAX_CHARS)
  assertTrue(out.toByteArray().toString(Charsets.UTF_8)==out)
  return Json.parseToJsonElement(out).jsonObject
 }

 @Test fun shortenedListingAdvancesByWholeReturnedPathsOnly(){
  val files=(0..212).map{"第${it}份/"+"🧪\"".repeat(64)+".txt"}
  for(tool in listOf("list_files","glob","find_files")){
   val received=mutableListOf<String>();var at=11
   while(at<files.size){
    val page=files.drop(at).take(121)
    val next=at+page.size
    val obj=buildJsonObject{
     put("paths",JsonArray(page.map(::JsonPrimitive)));put("returned_count",page.size)
     put("has_more",next<files.size);if(next<files.size)put("next_offset",next)
     put("scan",buildJsonObject{put("state","PARTIAL");put("issue_count",2)})
    }
    val result=bounded(tool,obj,at);val paths=result.array("paths").map{it.jsonPrimitive.content}
    assertEquals("PARTIAL",result.obj("scan").text("state"));assertTrue(paths.isNotEmpty())
    assertEquals(paths.size,result["returned_count"]!!.jsonPrimitive.int)
    received+=paths;at+=paths.size
    assertEquals(at<files.size,result["has_more"]!!.jsonPrimitive.boolean)
    if(at<files.size)assertEquals(at,result["next_offset"]!!.jsonPrimitive.int) else assertFalse("next_offset" in result)
   }
   assertEquals(files.drop(11),received)
  }
 }

 @Test fun oversizedScanFailureRetainsFailureAndReadableDiagnostics(){
  val source=buildJsonObject{
   put("status","UNREADABLE");put("paths",buildJsonArray{});put("detail","🧪".repeat(25000))
   put("scan",buildJsonObject{put("state","UNREADABLE");put("issue_count",1);put("issues",buildJsonArray{add("x".repeat(40000))})})
  }
  val result=ToolOutput.forModel("list_files","工具失败：$source",null)
  assertTrue(result.startsWith("工具失败："));assertTrue(result.length<=ToolOutput.MAX_CHARS)
  val body=Json.parseToJsonElement(result.removePrefix("工具失败：")).jsonObject
  assertEquals("UNREADABLE",body.text("status"));assertEquals(1,body.obj("scan")["issue_count"]!!.jsonPrimitive.int)
 }

 @Test fun oversizedArtifactsPreserveCommandEvidenceAndWholeNames(){
  val artifacts=buildJsonArray{repeat(35){add(buildJsonObject{put("path","out/"+"🧪".repeat(800)+"-$it.zip");put("size",9000)})}}
  for(state in listOf("COMPLETED","FAILED","DENIED")){
   val input=buildJsonObject{
    put("state",state);put("exit_code",if(state=="COMPLETED")0 else 3);put("job_id","job")
    put("artifacts",artifacts);put("output","🧪".repeat(12000)+"\n末行")
   }
   val page=bounded("run_command",input);val shown=page.array("artifacts")
   assertEquals(state,page.text("state"));assertEquals(input["exit_code"],page["exit_code"]);assertEquals("job",page.text("job_id"))
   assertTrue(page.text("output").endsWith("末行"));assertEquals(35,page["artifact_count"]!!.jsonPrimitive.int)
   assertTrue(shown.isNotEmpty());assertEquals(artifacts.take(shown.size),shown)
  }
 }

 @Test fun hugeLinkIsOmittedRatherThanPartiallyCited(){
  val long="https://example.org/"+"a".repeat(52000);val url="https://example.org/paper"
  val obj=buildJsonObject{put("query","实验");put("results",buildJsonArray{for(link in listOf(long,url))add(buildJsonObject{
   put("title","参考");put("url",link);put("snippet","摘要")
  })})}
  val out=bounded("web_search",obj)
  assertEquals(2,out["result_count"]!!.jsonPrimitive.int);assertEquals(url,out.array("results").single().jsonObject.text("url"))
  assertTrue(out["truncated"]!!.jsonPrimitive.boolean)
 }

 @Test fun validSmallResultIsUnchangedAndBothClipDirectionsPreserveUnicode(){
  val raw="{\"state\":\"COMPLETED\", \"output\":\"🧪\"}"
  assertEquals(raw,ToolOutput.forModel("run_command",raw,null))
  assertEquals("末","🧪末".wholeSuffix(2));assertEquals("首","首🧪".wholePrefix(2))
  assertEquals("🧪末","首🧪末".wholeSuffix(3));assertEquals("首🧪","首🧪末".wholePrefix(3))
 }

 @Test fun smallTokenBudgetPreservesJsonAndDistributesChildReports(){
  val input=buildJsonObject{put("status","COMPLETED");put("results",buildJsonArray{repeat(15){i->add(buildJsonObject{
   put("title","T$i");put("result",buildJsonObject{put("status","COMPLETED");put("text","src/$i.kt:9 "+"中\"🧪".repeat(600))})
  })}})}
  val text=ToolOutput.forModel("dispatch_subagents",input.toString(),null,4096)
  assertTrue(ToolBatchBudget.payloadCost(text)<=4096)
  val entries=Json.parseToJsonElement(text).jsonObject.array("results");assertEquals(15,entries.size)
  entries.forEachIndexed{i,item->assertTrue(item.jsonObject.obj("result").text("text").startsWith("src/$i.kt:9"))}
 }
 @Test fun longTransportWithSmallOutputParsesWithoutChargingHeartbeats(){
  val stream=(":"+"x".repeat(8191)+"\r\n").repeat(1030)+"data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\r\n\r\ndata: [DONE]\r\n\r\n"
  assertEquals("ok",SseParser.parse(stream.reader().buffered(),Protocol.CHAT).text)
 }
 @Test fun enormousLineAndCumulativePayloadHaveSeparateLimits(){
  val giant="data: "+"x".repeat(2*1024*1024+10)
  val ex=assertThrows(ApiFailure::class.java){SseParser.parse(giant.reader().buffered(),Protocol.CHAT)}
  assertTrue(ex.sizeLimit);assertTrue(ex.message!!.contains("单行"))
  val data="data: {\"choices\":[{\"delta\":{\"content\":\""+"x".repeat(1000000)+"\"}}]}\n\n"
  val many=assertThrows(ApiFailure::class.java){SseParser.parse(data.repeat(5).reader().buffered(),Protocol.CHAT)}
  assertTrue(many.sizeLimit);assertTrue(many.message!!.contains("正文"))
 }

}
