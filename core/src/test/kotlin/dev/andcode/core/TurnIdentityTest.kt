package dev.andcode.core

import kotlinx.serialization.json.JsonArray
import org.junit.Assert.*
import org.junit.Test

class TurnIdentityTest {
 @Test fun localTurnIdentityRoundTripsWithoutChangingLegacyHistories(){
  val message=Message("user","检查项目",turnId="local-event-123")
  assertEquals(listOf(message),parseMessages(messagesJson(listOf(message))))
  assertEquals("",parseMessages("[{\"role\":\"user\",\"content\":\"old\"}]").single().turnId)
  assertFalse(messagesJson(listOf(Message("user","old"))).contains("turn_id"))
 }
 @Test fun turnIdentityIsNeverAddedToEitherProviderProtocol(){
  Protocol.entries.forEach{protocol->
   val config=ApiConfig("fixture","fixture","https://example.test/v1","fixture-model",protocol,"fixture-secret-key")
   val payload=ApiClient.payload(config,listOf(Message("user","hello",turnId="local-event-secret")),"system",JsonArray(emptyList())).toString()
   assertFalse(payload.contains("turn_id"));assertFalse(payload.contains("local-event-secret"))
  }
 }
 @Test fun portableHistoryRetainsLocalTurnIdentity(){
  val message=Message("user","检查项目",turnId="local-event-123")
  assertEquals(message.turnId,ConversationHistory.readyForTurn(listOf(message),portable=true).single().turnId)
 }
}
