package dev.andcode.workbench

import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class TranscriptTest {
 private fun event(id:String,k:String,d:String="",s:String="COMPLETED")=Rows.Event().apply{this.id=id;kind=k;detail=d;status=s;title="$k · file"}
 private fun group(vararg e:Rows.Event,state:String="RUNNING")=transcript(e.toList(),state).filterIsInstance<TranscriptItem.Activity>().single()
 @Test fun retryRowsNeverCollapseARecoveredOrPartiallyFailedReply(){
  for(status in listOf("RUNNING","COMPLETED","FAILED")){
   val rows=listOf(event("u","user","问题"),event("a","assistant","已输出正文",status),event("r1","retry","断流"),event("r2","retry","空响应"))
   val view=transcript(rows,status)
   assertEquals(listOf("r1","r2"),view.filterIsInstance<TranscriptItem.Activity>().single().steps.map{it.id})
   assertEquals("已输出正文",(view.last() as TranscriptItem.Reply).e.detail)
   assertEquals(listOf("u","a","r1","r2"),rows.map{it.id})
  }
 }
 @Test fun screenshotSequenceProducesOneSummaryOneAnswerAndNoPlaceholder(){
  val view=transcript(listOf(event("u","user","找入口"),event("a","assistant"),event("r","read_file","missing","FAILED"),event("b","assistant"),event("g","grep","none"),event("c","assistant","结论")),"COMPLETED")
  assertEquals(3,view.size);val work=view[1] as TranscriptItem.Activity;assertEquals("读取 1 次 · 搜索 1 次",work.summary);assertEquals(1,work.failed);assertFalse(disclosureOpen(null,work.epoch));assertEquals("结论",(view[2] as TranscriptItem.Reply).e.detail)
 }
 @Test fun webSearchAndPageReadingAreNamedInToolSummary(){
  val group=group(event("s","web_search",s="COMPLETED"),event("o","web_open",s="COMPLETED"),event("g","grep",s="COMPLETED"))
  assertEquals("网页搜索 1 次 · 读取网页 1 次 · 搜索 1 次",group.summary)
 }
 @Test fun aLiveStepMayBeOpenedButCompletionInvalidatesIt(){
  val active=group(event("r","read_file",s="RUNNING"));val userClick=toggleDisclosure(null,active.epoch);assertTrue(disclosureOpen(userClick,active.epoch))
  val done=group(event("r","read_file","output"));assertFalse(disclosureOpen(userClick,done.epoch));assertEquals("output",done.steps.single().detail)
 }
 @Test fun rolloverClosesWithoutObservingIntermediateStatuses(){
  val a=group(event("r","read_file",s="RUNNING"));val b=group(event("r","read_file","ok"),event("g","grep","match"));assertFalse(disclosureOpen(a.epoch,b.epoch));assertEquals(2,b.count)
 }
 @Test fun partialResultRefreshDoesNotKeepClosingAnInspectedLiveStep(){
  val a=group(event("r","read_file","a","RUNNING"));val b=group(event("r","read_file","ab","RUNNING"));assertTrue(disclosureOpen(a.epoch,b.epoch))
 }
 @Test fun terminalTransitionsCloseAndCanBeReopenedManually(){
  for(status in listOf("COMPLETED","FAILED","CANCELLED","INTERRUPTED","WAITING_APPROVAL")){
   val a=group(event("r","read_file",s="RUNNING"));val b=group(event("r","read_file","kept",status),state=status)
   assertFalse(disclosureOpen(a.epoch,b.epoch));val reopened=toggleDisclosure(a.epoch,b.epoch);assertTrue(disclosureOpen(reopened,b.epoch));assertNull(toggleDisclosure(reopened,b.epoch))
  }
 }
 @Test fun endOfTurnClosesAnAlreadyCompletedStep(){
  val e=event("g","grep","match");val a=group(e);val b=group(e,state="COMPLETED");assertFalse(disclosureOpen(a.epoch,b.epoch))
 }
 @Test fun fullRowsAndIntermediateTextSurviveExpansion(){
  val a=group(event("p","assistant_step","先查看入口"),event("r","read_file","code"));assertEquals(listOf("先查看入口","code"),a.steps.map{it.detail});assertEquals(1,a.count)
 }
 @Test fun legacyPrefaceMayBeGroupedButFinalReplyRemainsVisible(){
  val a=transcript(listOf(event("s","assistant","先看源码"),event("r","list_files","[]"),event("f","assistant","最终答复")),"COMPLETED");assertEquals(2,a.size);assertEquals(2,(a.first() as TranscriptItem.Activity).steps.size);assertEquals("最终答复",(a.last() as TranscriptItem.Reply).e.detail)
 }
 @Test fun patchReviewIsNotHiddenByCollapsedTools(){
  val view=transcript(listOf(event("t","propose_patch",s="WAITING_APPROVAL"),event("p","patch").apply{patchId="review-this"},event("a","assistant","待审查")),"WAITING_APPROVAL");assertEquals(3,view.size);assertEquals("review-this",(view[1] as TranscriptItem.Review).e.patchId);assertEquals(1,(view[0] as TranscriptItem.Activity).count)
 }
 @Test fun groupsDoNotCrossUserTurnsIncludingAfterCancelledRequest(){
  val view=transcript(listOf(event("u1","user","one"),event("t1","glob",s="CANCELLED"),event("u2","user","two"),event("t2","glob")),"COMPLETED");val groups=view.filterIsInstance<TranscriptItem.Activity>();assertEquals(2,groups.size);assertEquals(1,groups[0].stopped);assertNotEquals(groups[0].key,groups[1].key)
 }
 @Test fun emptyRunningPlaceholdersNeverSplitAnExistingToolSummary(){
  val a=transcript(listOf(event("s","assistant_step"),event("r","read_file","a"),event("hold","assistant",s="RUNNING")),"RUNNING");assertEquals(1,a.size);assertEquals(1,(a.single() as TranscriptItem.Activity).count)
 }
 @Test fun largeToolTextIsNotInTheCollapsedLabel(){
  val a=group(event("x","grep","PRIVATE_OUTPUT_".repeat(1000)));assertFalse(a.summary.contains("PRIVATE_OUTPUT"));assertTrue(a.steps.first().detail.length>10000)
 }
 @Test fun emptyCancelledOrFailedAssistantIsNotShownAsSuccess(){for(status in listOf("FAILED","CANCELLED","INTERRUPTED")){val a=transcript(listOf(event("x","assistant",s=status)),status);assertEquals(status,(a.single() as TranscriptItem.Reply).e.status)}}
 @Test fun contextAndConfigDoNotInflateToolCallCount(){val a=transcript(listOf(event("m","config","switch"),event("c","context","compacted"),event("t","glob","[]")),"COMPLETED");assertTrue(a.first() is TranscriptItem.Note);val g=a.last() as TranscriptItem.Activity;assertEquals(1,g.count);assertTrue(g.summary.contains("上下文压缩"))}
 @Test fun firstVisibleFinalDeltaClosesManuallyInspectedFinishedGroup(){val e=event("t","grep","match");val before=group(e);val stream=transcript(listOf(e,event("a","assistant","第一段","RUNNING")),"RUNNING");assertFalse(disclosureOpen(before.epoch,(stream.first() as TranscriptItem.Activity).epoch));assertTrue(stream.last() is TranscriptItem.Reply)}

 @Test fun pagedDetailPreservesEveryCharacterAndNeverSplitsSurrogates(){val text="a".repeat(1799)+"🚀"+"\n".repeat(100)+"end";val pages=toolPages(text);assertEquals(text,pages.joinToString(""));assertTrue(pages.size>4);assertTrue(pages.all{it.isNotEmpty()&& !it.last().isHighSurrogate() && it.count{c->c=='\n'}<=26});assertEquals(listOf(""),toolPages(""))}

 @Test fun manuallyReopenedHistoryClosesWhenUserSendsANewTurn(){val old=listOf(event("u1","user","one"),event("r","read_file","x"),event("a","assistant","done"));val opened=transcript(old,"COMPLETED").filterIsInstance<TranscriptItem.Activity>().single().epoch;val next=transcript(old+event("u2","user","next"),"RUNNING").filterIsInstance<TranscriptItem.Activity>().single();assertFalse(disclosureOpen(opened,next.epoch))}
 @Test fun coalescedParallelCompletionsInvalidateDisclosureEvenIfLastItemDidNotChange(){val last=event("b","glob",s="RUNNING");val a=group(event("a","read_file",s="RUNNING"),last);val b=group(event("a","read_file","done"),last);assertFalse(disclosureOpen(a.epoch,b.epoch))}

 @Test fun danglingRunningRowsFromOldInterruptedThreadCannotLookLive(){val g=group(event("r","read_file",s="RUNNING"),state="CANCELLED");assertNull(g.active);assertEquals(1,g.stopped);assertTrue(g.closed)}

}
