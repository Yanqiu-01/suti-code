package dev.andcode.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ModelConfigurationTest {
 @Test fun onlyRequestedEffortsAreAccepted(){
  assertEquals(listOf("high","xhigh","max","ultra"),ReasoningEffort.values)
  for(v in listOf("low","medium","automatic","HIGH"))assertThrows(Exception::class.java){ReasoningEffort.validate(v)}
 }
 @Test fun ultraUsesMaxAndOtherEffortsRemainUnchanged(){
  for(p in Protocol.entries)for(effort in ReasoningEffort.values){
   val c=ApiConfig("id","api","https://example.test","model",p,"key",reasoningEffort=effort)
   val body=ApiClient.payload(c,emptyList(),"system",JsonArray(emptyList()))
   when(p){
    Protocol.CHAT -> {
     assertEquals(if(effort=="ultra")"max" else effort,body.text("reasoning_effort"))
     assertFalse(body.containsKey("reasoning"))
    }
    Protocol.RESPONSES -> {
     assertEquals(if(effort=="ultra")"max" else effort,body.obj("reasoning").text("effort"))
     assertFalse(body.containsKey("reasoning_effort"))
    }
    Protocol.CLAUDE -> {
     assertEquals("enabled",body.obj("thinking").text("type"))
     val budget=body.obj("thinking")["budget_tokens"]!!.jsonPrimitive.int
     assertEquals(when(effort){"high"->4096;"xhigh"->8192;else->16384},budget)
     assertTrue(body["max_tokens"]!!.jsonPrimitive.int > budget)
    }
    Protocol.GEMINI -> {
     val budget=body.obj("generationConfig").obj("thinkingConfig")["thinkingBudget"]!!.jsonPrimitive.int
     assertEquals(when(effort){"high"->8192;"xhigh"->16384;else->24576},budget)
    }
   }
  }
 }
 @Test fun oldConfigurationsDoNotAddAnUnrequestedParameter(){
  for(p in Protocol.entries){
   val body=ApiClient.payload(ApiConfig("id","api","https://example.test","model",p,"key"),emptyList(),"sys",JsonArray(emptyList()))
   assertFalse(body.containsKey("reasoning_effort"));assertFalse(body.containsKey("reasoning"))
   assertFalse(body.containsKey("thinking"));assertFalse(body.containsKey("generationConfig"))
  }
 }
 @Test fun legacyModelRemainsAvailable(){assertEquals(listOf("legacy"),ModelCatalog.decode("[]","legacy"));assertEquals(listOf("legacy"),ModelCatalog.decode("bad-json","legacy"))}
 @Test fun multipleModelsShareOneCatalogAndRoundtrip(){val models=listOf("one","two","vendor/three");assertEquals(models,ModelCatalog.decode(ModelCatalog.encode(models),"one"))}
 @Test fun modelIdsCanBeManualAndAreDeduplicated(){assertEquals(listOf("one","vendor/id"),ModelCatalog.normalize(listOf(" one ","vendor/id","one","")))}
 @Test fun invalidModelIdsFailBeforeRequest(){for(v in listOf("bad\nmodel","two models","x".repeat(257)))assertThrows(Exception::class.java){ModelCatalog.normalize(listOf(v))}}
 @Test fun ultraAppendsDelegationPolicyOnceOnlyWhenToolIsAvailable(){
  fun extractSystem(p:Protocol,body:JsonObject):String=when(p){
   Protocol.CHAT -> body.array("messages").first().jsonObject.text("content")
   Protocol.RESPONSES -> body.text("instructions")
   Protocol.CLAUDE -> body.text("system")
   Protocol.GEMINI -> body.obj("systemInstruction").array("parts").first().jsonObject.text("text")
  }
  for(p in Protocol.entries){
   val c=ApiConfig("id","api","https://example.test","model",p,"key",reasoningEffort="ultra")
   val tools=Agent.tools();val system=ReasoningEffort.system("ultra","system",tools)
   assertEquals(system,ReasoningEffort.system("ultra",system,tools))
   val body=ApiClient.payload(c,emptyList(),system,tools)
   val actual=extractSystem(p,body)
   assertTrue(actual.contains("dispatch_subagents"));assertTrue(actual.contains("up to 12 run concurrently"));assertTrue(actual.contains("read-only"))
   assertEquals(1,actual.split("[AndCode ultra delegation policy]").size-1)
   val child=ApiClient.payload(c,emptyList(),"child",JsonArray(emptyList()))
   val childSystem=extractSystem(p,child)
   assertEquals("child",childSystem)
  }
 }
 @Test fun maxDoesNotTurnOnUltraDelegation(){assertEquals("system",ReasoningEffort.system("max","system",Agent.tools()))}
 @Test fun minimalEnvironmentSpaceBudgetIsSeparateFromOptionalToolchains(){
  assertEquals(768L*1024*1024,LocalEnvironmentSpec.requiredFreeBytes(false,false))
  assertEquals(1280L*1024*1024,LocalEnvironmentSpec.requiredFreeBytes(false,true))
  assertEquals(4L*1024*1024*1024,LocalEnvironmentSpec.requiredFreeBytes(true,false))
 }

}
