package dev.andcode.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SecretRegressionTest {
 @Test fun keyValidationDoesNotEchoInvalidHeaderValues():Unit=runBlocking {
  val key="private-key\ninvalid";val config=ApiConfig("id","test","https://example.test/v1","model",Protocol.CHAT,key)
  try{ApiClient().test(config);fail("invalid key must be refused before HTTP")}catch(e:IllegalArgumentException){assertFalse(e.message!!.contains("private-key"));assertTrue(e.message!!.contains("API Key"))}
 }
 @Test fun redactionHandlesJsonEscapedSecrets(){
  val key="ab\\cd\"ef";val config=ApiConfig("id","test","https://example.test/v1","m",Protocol.CHAT,key)
  val original=buildJsonObject{put("value",key)}.toString();val redacted=config.redact(original)
  assertEquals("[密钥已隐藏]",Json.parseToJsonElement(redacted).jsonObject.text("value"));assertFalse(config.toString().contains(key))
 }
 @Test fun shortKeysDoNotCorruptNormalContentOrProtocolFields(){
  val config=ApiConfig("id","test","https://example.test/v1","m",Protocol.CHAT,"a")
  val msg=Message("assistant","a normal assistant answer",calls=listOf(ToolCall("call_a","read_file","{\"path\":\"a.kt\"}")),callId="call_a")
  val cleaned=redactedMessages(listOf(msg),config).single()
  assertEquals("assistant",cleaned.role)
  assertEquals("a normal assistant answer",cleaned.content)
  assertEquals("call_a",cleaned.callId)
  assertEquals("call_a",cleaned.calls.single().id)
  assertEquals("read_file",cleaned.calls.single().name)
  assertEquals("{\"path\":\"a.kt\"}",cleaned.calls.single().arguments)
 }
 @Test fun redactionPreservesProtocolFieldsAndJsonKeys(){
  val key="secret_token_123"
  val config=ApiConfig("id","test","https://example.test/v1","m",Protocol.RESPONSES,key)
  val item=buildJsonObject{
   put("type","function_call")
   put("id",key)
   put("call_id",key)
   put("name",key)
   put("status","completed")
   put(key,"payload with $key inside")
  }
  val msg=Message("assistant","leaked $key",calls=listOf(ToolCall(key,key,"{\"v\":\"$key\"}")),callId=key,items=listOf(item))
  val cleaned=redactedMessages(listOf(msg),config).single()
  assertEquals("assistant",cleaned.role)
  assertEquals("leaked [密钥已隐藏]",cleaned.content)
  assertEquals(key,cleaned.callId)
  assertEquals(key,cleaned.calls.single().id)
  assertEquals(key,cleaned.calls.single().name)
  assertEquals("{\"v\":\"[密钥已隐藏]\"}",cleaned.calls.single().arguments)
  val cleanedItem=cleaned.items.single()
  assertEquals("function_call",cleanedItem.text("type"))
  assertEquals(key,cleanedItem.text("id"))
  assertEquals(key,cleanedItem.text("call_id"))
  assertEquals(key,cleanedItem.text("name"))
  assertEquals("payload with [密钥已隐藏] inside",cleanedItem.text(key))
 }
}
