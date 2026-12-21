package dev.andcode.workbench

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

class ComposerDraftsTest {
 private val a=DraftKey("p","A");private val b=DraftKey("p","B");private val fresh=DraftKey("p","")
 @Test fun queuedEditsAreScopedToConversationAndNewComposer()=runTest{
  val store=mutableMapOf<DraftKey,ComposerDraft>();val q=ComposerDrafts(backgroundScope,{k,d->store[k]=d},{store[it]?:ComposerDraft()},{throw it})
  q.stage(a,ComposerDraft("A1",listOf("src/A.kt")));q.stage(b,ComposerDraft("B1"));q.stage(a,ComposerDraft("A2",listOf("src/A.kt")));q.stage(fresh,ComposerDraft("未发送的新对话"));q.stage(DraftKey("q",""),ComposerDraft("其他项目"));assertEquals("B1",q.load(b).body);q.flush();assertEquals("A2",store[a]?.body);assertEquals(listOf("src/A.kt"),store[a]?.files);assertEquals(4,store.size)
 }
 @Test fun restoringReferencesDoesNotTruncateLongSelections(){
  val files=(1..32).map{"file-$it.txt"}
  val encoded=files.joinToString(prefix="[",postfix="]"){"\"$it\""}
  assertEquals(files,ComposerDraft.decode("draft",encoded).files)
 }
 @Test fun reopeningReadsSavedTextAndFileReferences()=runTest{
  val saved=ComposerDraft("继续",listOf("a/Main.kt","b/Main.kt"));val q=ComposerDrafts(backgroundScope,{_,_->},{saved},{throw it});assertEquals(saved,q.load(a));assertEquals(saved,ComposerDraft.decode(saved.body,saved.encodedFiles()))
 }
 @Test fun consumeDiscardsBufferedEditsOnlyForDeletedOrSentThread()=runTest{
  val store=mutableMapOf(a to ComposerDraft("old"));val q=ComposerDrafts(backgroundScope,{k,d->store[k]=d},{store[it]?:ComposerDraft()},{throw it});q.stage(a,ComposerDraft("pending"));q.stage(b,ComposerDraft("keep"));q.consume(a){store.remove(a)};q.flush();assertNull(store[a]);assertEquals("keep",store[b]?.body)
 }
 @Test fun failureLeavesPendingTextAndReferencesIntact()=runTest{
  val q=ComposerDrafts(backgroundScope,{_,_->},{ComposerDraft()},{throw it});val text=ComposerDraft("输入",listOf("x"));q.stage(a,text);try{q.consume<Unit>(a){error("injected")};fail()}catch(_:IllegalStateException){};assertEquals(text,q.load(a))
 }
 @Test fun deletionWaitsForInFlightWriteRatherThanRevivingIt()=runTest{
  val entered=CompletableDeferred<Unit>();val resume=CompletableDeferred<Unit>();val store=mutableMapOf<DraftKey,ComposerDraft>();val q=ComposerDrafts(backgroundScope,{k,d->entered.complete(Unit);resume.await();store[k]=d},{store[it]?:ComposerDraft()},{throw it});q.stage(a,ComposerDraft("old"));val writing=launch{q.flush()};entered.await();val deleting=async{q.consume(a){store.remove(a)}};assertFalse(deleting.isCompleted);resume.complete(Unit);writing.join();deleting.await();q.flush();assertTrue(store.isEmpty())
 }
 @Test fun editArrivingWhileDiskReadIsPendingBeatsStaleDiskValue()=runTest{
  val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();val q=ComposerDrafts(backgroundScope,{_,_->},{entered.complete(Unit);release.await();ComposerDraft("stale")},{throw it});val loading=async{q.load(a)};entered.await();q.stage(a,ComposerDraft("new"));release.complete(Unit);assertEquals("new",loading.await().body)
 }
 @Test fun newInputAndClearedInputAreNotReassignedToOtherThread()=runTest{
  val store=mutableMapOf(a to ComposerDraft("secret"),b to ComposerDraft("second"));val q=ComposerDrafts(backgroundScope,{k,d->if(d.empty)store.remove(k) else store[k]=d},{store[it]?:ComposerDraft()},{throw it});q.stage(a,ComposerDraft());q.flush();assertNull(store[a]);assertEquals("second",q.load(b).body);assertEquals(ComposerDraft(),q.load(fresh))
 }
 @Test fun deletingWorkspaceConsumesAllBufferedDraftsForOnlyThatWorkspace()=runTest {
  val other=DraftKey("q","Q");val store=mutableMapOf<DraftKey,ComposerDraft>()
  val q=ComposerDrafts(backgroundScope,{k,d->store[k]=d},{store[it]?:ComposerDraft()},{throw it})
  q.stage(a,ComposerDraft("A"));q.stage(b,ComposerDraft("B"));q.stage(fresh,ComposerDraft("new"));q.stage(other,ComposerDraft("other"))
  q.consumeProject("p"){store.keys.removeAll{it.project=="p"}};q.flush()
  assertEquals(setOf(other),store.keys);assertEquals(ComposerDraft(),q.load(a));assertEquals("other",store[other]?.body)
 }
 @Test fun failedWorkspaceDeleteKeepsAllBufferedDrafts()=runTest {
  val q=ComposerDrafts(backgroundScope,{_,_->},{ComposerDraft()},{throw it});q.stage(a,ComposerDraft("A"));q.stage(b,ComposerDraft("B"))
  try{q.consumeProject<Unit>("p"){error("injected")};fail()}catch(_:IllegalStateException){}
  assertEquals("A",q.load(a).body);assertEquals("B",q.load(b).body)
 }

}
