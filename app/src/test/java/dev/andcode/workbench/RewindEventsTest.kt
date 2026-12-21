package dev.andcode.workbench

import dev.andcode.core.ConversationHistory
import dev.andcode.core.Message
import dev.andcode.core.messagesJson
import dev.andcode.workbench.data.Rows
import org.junit.Assert.assertEquals
import org.junit.Test

class RewindEventsTest {
 private fun event(id:String,text:String)=Rows.Event().apply{this.id=id;kind="user";detail=text}
 @Test fun rewindNodesMapOnlyToMessagesStillPresentInContext(){
  val task=Rows.Task().apply{id="t";history=messagesJson(listOf(
   Message("user",ConversationHistory.SUMMARY+"older turns"),
   Message("user","middle"),Message("assistant","middle answer"),
   Message("user","latest"),Message("assistant","latest answer")
  ))}
  val users=listOf("old","middle","latest").mapIndexed{i,text->event("u$i",text)}
  assertEquals(listOf("u1","u2"),rewindableUserEvents(WorkbenchUi(task=task,events=users)).map{it.id})
 }
 @Test fun persistedTurnIdsDisambiguateRepeatedPrompts(){
  val history=listOf(Message("user","fix",turnId="u0"),Message("assistant","done"),Message("user","fix",turnId="u1"))
  val points=conversationBranchPoints(history,listOf(event("u0","fix"),event("u1","fix"),event("failed","fix")))
  assertEquals(listOf("u0","u1"),points.map{it.event.id});assertEquals(listOf(0,2),points.map{it.messageIndex})
 }
 @Test fun legacyAmbiguousRepeatedPromptsAreNotGuessed(){
  val history=listOf(Message("user","fix"),Message("assistant","done"))
  assertEquals(emptyList<ConversationBranchPoint>(),conversationBranchPoints(history,listOf(event("u0","fix"),event("u1","fix"))))
 }
 @Test fun aFailedUnrecordedTurnDoesNotShiftOlderHistory(){
  val history=listOf(Message("user","first"),Message("assistant","done"))
  val points=conversationBranchPoints(history,listOf(event("u0","first"),event("failed","other")))
  assertEquals(listOf("u0"),points.map{it.event.id})
 }
 @Test fun noHistoryIsPresentedAsARewindPoint(){
  val task=Rows.Task().apply{id="t";history="[]"}
  assertEquals(emptyList<Rows.Event>(),rewindableUserEvents(WorkbenchUi(task=task,events=listOf(event("u","message")))))
 }
 @Test fun rewindCheckpointImpactCountsAppliedAndPendingPatchesAfterTarget(){
  val task=Rows.Task().apply{id="t1"}
  val u1=Rows.Event().apply{id="u1";kind="user";detail="first";created=100}
  val p1Event=Rows.Event().apply{id="e1";kind="patch";patchId="p1";created=150}
  val u2=Rows.Event().apply{id="u2";kind="user";detail="second";created=200}
  val p2Event=Rows.Event().apply{id="e2";kind="patch";patchId="p2";created=250}
  val p3Event=Rows.Event().apply{id="e3";kind="patch";patchId="p3";created=300}
  val p1=Rows.Patch().apply{id="p1";taskId="t1";path="a.kt";status="APPLIED";created=150}
  val p2=Rows.Patch().apply{id="p2";taskId="t1";path="b.kt";status="APPLIED";created=250}
  val p3=Rows.Patch().apply{id="p3";taskId="t1";path="c.kt";status="PENDING";created=300}
  val other=Rows.Patch().apply{id="p4";taskId="other";path="d.kt";status="APPLIED";created=350}
  val ui=WorkbenchUi(task=task,events=listOf(u1,p1Event,u2,p2Event,p3Event),patches=listOf(p1,p2,p3,other))

  val impact=rewindCheckpointImpact(ui,"u2")
  assertEquals(1,impact.appliedCount)
  assertEquals(1,impact.pendingCount)
  assertEquals(listOf("b.kt","c.kt"),impact.paths)
 }
}
