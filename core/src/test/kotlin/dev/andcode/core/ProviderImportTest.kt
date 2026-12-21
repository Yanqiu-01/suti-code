package dev.andcode.core

import org.junit.Assert.*
import org.junit.Test

class ProviderImportTest {
 @Test fun standaloneIdAndFullEndpoint(){
  val row=ProviderImport.parse("""{"ID":"alpha","URL":"https://example.org/v1/responses/","API_KEY":"test-secret","model":"o1"}""").profiles.single()
  assertEquals("alpha",row.name);assertEquals("https://example.org/v1",row.baseUrl);assertEquals(Protocol.RESPONSES,row.protocol)
  assertEquals("test-secret",row.apiKey);assertFalse(row.toString().contains("test-secret"))
 }
 @Test fun nestedCollectionDisabledAndEmpty(){
  val result=ProviderImport.parse("""{"settings":{"providers":[
   {"id":"internal","name":"A","baseUrl":"https://a.example","apiKey":"key-a","useResponseApi":true,"models":[{"modelId":"a","id":"uuid"},{"id":"b"},"a",{"type":"IMAGE","modelId":"img"},"bad id"],"customHeaders":[{}]},
   {"enabled":false,"name":"B","url":"https://b.example","key":"b","model":"b"},
   {"url":"https://c.example","key":"","model":"a"},
   {"url":"https://d.example","apiKey":"key-d","models":[]}]}}""")
  val row=result.profiles.single();assertEquals("A",row.name);assertEquals(listOf("a","b"),row.models)
  assertEquals(Protocol.RESPONSES,row.protocol);assertEquals(2,row.notes.size);assertEquals(3,result.skipped.values.sum())
 }
 @Test fun dictionaryAndNestedConfig(){
  val result=ProviderImport.parse("""{"connections":{"One":{"config":{"api_base":"https://a.test/v1","apiKey":"key-a"},"models":{"chat-a":{},"chat-b":{}}},"Two":{"endpoint":"https://b.test/chat/completions","key":"key-b","model_ids":["aa","bb"]}}}""")
  assertEquals(listOf("One","Two"),result.profiles.map{it.name});assertEquals(listOf("chat-a","chat-b"),result.profiles.first().models);assertTrue(result.profiles.first().inferred);assertFalse(result.profiles.last().inferred)
 }
 @Test fun plainBlocksAndEnv(){
  val rows=ProviderImport.parse("""OPENAI_BASE_URL=https://one.example/v1
OPENAI_API_KEY='secret=1'
OPENAI_MODEL=one

名称：自建
地址：https://two.example/v1
密钥：abc
模型：one，two
协议：Responses""").profiles
  assertEquals(2,rows.size);assertEquals("secret=1",rows[0].apiKey);assertEquals(listOf("one","two"),rows[1].models);assertEquals(Protocol.RESPONSES,rows[1].protocol)
 }
 @Test fun csvAndTabularImport(){
  val result=ProviderImport.parse("id,url,apiKey,models,protocol\nfirst,https://x.test/v1,k1,\"one,two\",responses\nsecond,https://y.test/v1,k2,y,Chat Completions")
  assertEquals(2,result.profiles.size);assertEquals(listOf("one","two"),result.profiles.first().models)
  assertEquals(Protocol.CHAT,result.profiles.last().protocol)
  assertEquals("svc",ProviderImport.parse("名称\t地址\tAPI Key\t模型\nsvc\thttps://x.test\tfixture\tm").profiles.single().name)
 }
 @Test fun rejectsInvalidAndNeverEchoesSecrets(){
  val bad="""[{"name":"a","url":"http://public.test","apiKey":"test-secret","model":"m"},{"name":"b","url":"https://example.com?access_token=xyz","key":"key2","model":"m"},{"type":"azureopenai","url":"https://x.test","apiKey":"key3","model":"m"},{"url":"https://a.test","model":"m","apiKey":"****"}]"""
  val result=ProviderImport.parse(bad);assertTrue(result.profiles.isEmpty());assertEquals(4,result.skipped.values.sum());assertFalse(result.skipped.toString().contains("test-secret"))
  assertFalse(ProviderImport.parse("{\"apiKey\":\"test-secret\"").skipped.toString().contains("test-secret"))
 }
 @Test fun importsClaudeAndGeminiProviders(){
  val raw="""[
   {"name":"Anthropic","type":"anthropic","url":"https://api.anthropic.com/v1/messages","apiKey":"sk-ant-1","models":["claude-sonnet-4-5"]},
   {"name":"Google","type":"gemini","url":"https://generativelanguage.googleapis.com","apiKey":"AIza-1","models":["gemini-2.5-pro"]}
  ]"""
  val rows=ProviderImport.parse(raw).profiles
  assertEquals(2,rows.size)
  assertEquals(Protocol.CLAUDE,rows[0].protocol);assertEquals("https://api.anthropic.com/v1",rows[0].baseUrl)
  assertEquals(Protocol.GEMINI,rows[1].protocol);assertEquals("https://generativelanguage.googleapis.com/v1beta",rows[1].baseUrl)
 }
 @Test fun duplicateUsesNormalizedAddressProtocolAndModelSet(){
  val result=ProviderImport.parse("""[{"name":"x","url":"https://one.example","apiKey":"k1","models":["x","y"]},{"name":"y","base_url":"https://one.example/v1/","api_key":"k1","models":["y","x"]},{"name":"z","url":"https://one.example/v1","apiKey":"k2","models":["x","y"]}]""")
  assertEquals(2,result.profiles.size);assertEquals(1,result.skipped["文件内重复"]);assertNotEquals(result.profiles[0].identity(),result.profiles[0].withProtocol(Protocol.RESPONSES).identity())
 }
 @Test fun noCrossRowKeyMixing(){
  val result=ProviderImport.parse("""{"providers":[{"id":"a","url":"https://a.test","model":"a"},{"id":"b","key":"only-b","model":"b"}],"other":{"key":"unrelated","url":"https://test.org","model":"other"}}""")
  assertTrue(result.profiles.isEmpty());assertEquals(2,result.skipped.values.sum())
 }
}
