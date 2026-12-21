package dev.andcode.workbench

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReplyStreamsTest {
 @Test fun mergesRapidOffersAndEmitsLatestTextAtMostEveryFiftyMilliseconds()=runTest {
  val streams=ReplyStreams(backgroundScope,clock={testScheduler.currentTime*1_000_000})
  streams.open("t","a");val seen=mutableListOf<String?>()
  backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)){streams.observe("a").toList(seen)}
  assertTrue(streams.offer("t","a","first"));runCurrent();assertEquals("first",seen.last())
  repeat(1000){assertFalse(streams.offer("t","a","delta-$it"))}
  advanceTimeBy(49);runCurrent();assertEquals("first",seen.last())
  advanceTimeBy(1);runCurrent();assertEquals(listOf(null,"first","delta-999"),seen)
 }
 @Test fun independentSubscribersDoNotReceiveOtherReplies()=runTest {
  val streams=ReplyStreams(backgroundScope)
  streams.open("t","a");streams.open("t","b")
  val a=streams.observe("a");val b=streams.observe("b")
  streams.offer("t","a","one");runCurrent();assertEquals("one",a.value);assertNull(b.value)
  advanceTimeBy(50);streams.offer("t","b","two");runCurrent()
  assertEquals("one",a.value);assertEquals("two",b.value)
 }
 @Test fun checkpointsNoMoreThanOncePerSecondPerReply()=runTest {
  val writes=mutableListOf<Triple<String,String,String>>()
  val streams=ReplyStreams(backgroundScope,clock={testScheduler.currentTime*1_000_000},checkpoint={task,id,text->writes+=Triple(task,id,text)})
  streams.open("task","a");streams.offer("task","a","start");runCurrent()
  assertEquals(listOf(Triple("task","a","start")),writes)
  repeat(19){advanceTimeBy(50);streams.offer("task","a","next-$it");runCurrent()}
  assertEquals(1,writes.size)
  advanceTimeBy(50);streams.offer("task","a","one-second");runCurrent()
  assertEquals(2,writes.size);assertEquals("one-second",writes.last().third)
 }
 @Test fun endAndClearReleaseFlowsAndPendingData()=runTest {
  val writes=mutableListOf<String>();val streams=ReplyStreams(backgroundScope,checkpoint={_,_,text->writes+=text})
  streams.open("t","a");streams.open("t","b");val a=streams.observe("a");val b=streams.observe("b")
  streams.offer("t","a","one");streams.offer("t","b","two");runCurrent()
  streams.offer("t","a","pending");streams.end("a");assertNull(a.value);assertNull(streams.latest("a"));assertEquals(1,streams.count())
  streams.clear();advanceTimeBy(100);runCurrent()
  assertNull(b.value);assertEquals(0,streams.count());assertFalse(writes.contains("pending"))
 }
 @Test fun rejectsMismatchedOrFinishedTaskWithoutResurrectingSlot()=runTest {
  val streams=ReplyStreams(backgroundScope);streams.open("t","a")
  assertFalse(streams.offer("other","a","wrong"));assertNull(streams.latest("a"))
  streams.end("a");assertFalse(streams.offer("t","a","late"));assertEquals(0,streams.count());assertNull(streams.observe("a").value)
 }
 @Test fun capsLiveTextAtThirtyThousandWithoutSplittingSurrogatePair()=runTest {
  val streams=ReplyStreams(backgroundScope);streams.open("t","a")
  streams.offer("t","a","x".repeat(29999)+"😀"+"tail");runCurrent()
  assertEquals(29999,streams.observe("a").value!!.length)
  assertFalse(streams.observe("a").value!!.last().isHighSurrogate())
 }
 @Test fun blankDeltaDoesNotUseFirstVisibleRowSignal()=runTest {
  val streams=ReplyStreams(backgroundScope);streams.open("t","a")
  assertFalse(streams.offer("t","a","  "));assertTrue(streams.offer("t","a"," hello"));assertFalse(streams.offer("t","a"," hello"))
 }
 @Test fun checkpointFailureDoesNotStopFutureStreaming()=runTest {
  var failures=0;val streams=ReplyStreams(backgroundScope,checkpoint={_,_,_->throw IllegalStateException("fixture")},failed={failures++})
  streams.open("t","a");streams.offer("t","a","first");runCurrent();assertEquals(1,failures)
  advanceTimeBy(50);streams.offer("t","a","second");runCurrent();assertEquals("second",streams.observe("a").value)
 }
 @Test fun sameReplyOpenIsIdempotentAndUnchangedTextIsNotCheckpointedAgain()=runTest {
  val writes=mutableListOf<String>();val streams=ReplyStreams(backgroundScope,clock={testScheduler.currentTime*1_000_000},checkpoint={_,id,_->writes+=id})
  streams.open("t","a");streams.open("t","a");assertEquals(1,streams.count())
  streams.offer("t","a","one");runCurrent();advanceTimeBy(1000)
  streams.open("t","b");streams.offer("t","b","two");runCurrent()
  assertEquals(listOf("a","b"),writes)
 }
 @Test fun quietNetworkStillFlushesTheLastBurstAtNextCheckpoint()=runTest {
  val writes=mutableListOf<String>();val streams=ReplyStreams(backgroundScope,clock={testScheduler.currentTime*1_000_000},checkpoint={_,_,text->writes+=text})
  streams.open("t","a");streams.offer("t","a","first");runCurrent()
  advanceTimeBy(50);streams.offer("t","a","last-burst");runCurrent()
  advanceTimeBy(950);runCurrent();assertEquals(listOf("first","last-burst"),writes)
 }
 @Test fun prefixesAlsoRemoveAnAlreadyTruncatedHighSurrogate(){
  assertEquals("x".repeat(29999),replyTextPrefix("x".repeat(29999)+"\uD83D"))
  assertEquals("😀",replyTextPrefix("😀"));assertEquals("",replyTextPrefix("😀",1))
 }

}
