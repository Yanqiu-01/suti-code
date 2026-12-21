package dev.andcode.workbench

import dev.andcode.workbench.data.Rows
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ReviewNotesTest {
 private val owner=DraftKey("project","conversation")
 private fun patch(name:String,thread:String=owner.thread)=Rows.Patch().apply{
  projectId=owner.project;taskId=thread;id="id-$name";path="src/$name.kt";before="old";after="new"
 }
 @Test fun multiFileReviewStaysWithOwnerAndSeparatesOldAndNewLines(){
  val book=ReviewNotes();val a=patch("a");val b=patch("b");val other=patch("x","other")
  book.edit(a,ReviewLine(1,null),"保留旧检查")
  book.edit(a,ReviewLine(null,1),"补错误处理")
  book.edit(b,ReviewLine(null,1),"补测试")
  book.edit(other,ReviewLine(1,null),"另一会话")
  val batch=book.batch(b);assertEquals(2,batch.size)
  val text=reviewPrompt(owner,batch,listOf(a,b,other))
  for(s in listOf("原文件第 1 行（删除）","候选第 1 行（新增）","src/a.kt","id-b","保留旧检查","补错误处理","补测试","revise_patch"))assertTrue(s,text.contains(s))
  assertFalse(text.contains("另一会话"));assertThrows(IllegalArgumentException::class.java){reviewPrompt(owner,batch+book.batch(other),listOf(a,b,other))}
  book.remove(batch);assertNotNull(book.get(other));assertNull(book.get(a))
 }
 @Test fun sameIdRevisionOrApprovalInvalidatesComments(){
  val book=ReviewNotes();val p=patch("a");val line=ReviewLine(null,1);book.edit(p,line,"错误提示")
  val old=book.batch(p);val changed=patch("a").apply{after="NEW"}
  assertNull(book.get(changed));assertThrows(IllegalArgumentException::class.java){reviewPrompt(owner,old,listOf(changed))}
  p.status="APPLIED";assertThrows(IllegalArgumentException::class.java){reviewPrompt(owner,old,listOf(p))}
  book.prune(owner.project,listOf(changed));assertTrue(book.batch(changed).isEmpty())
 }
 @Test fun appendsToPendingDraftAndPreservesAttachmentsAndOtherConversations()=runTest {
  val store=mutableMapOf<DraftKey,ComposerDraft>();val q=ComposerDrafts(backgroundScope,{k,d->store[k]=d},{store[it]?:ComposerDraft()},{throw it})
  val other=DraftKey("project","other");q.stage(other,ComposerDraft("不要改"));q.stage(owner,ComposerDraft("我的草稿",listOf("a.txt")))
  val result=q.appendReview(owner,"审查意见");q.flush()
  assertEquals(ComposerDraft("我的草稿\n\n审查意见",listOf("a.txt")),result);assertEquals(result,store[owner]);assertEquals("不要改",store[other]?.body)
 }
 @Test fun commandDraftRemainsIntactAndLongDraftsAreNotSilentlyRejected()=runTest{
  val command=" /goal 保留命令"
  val commandDraft=ComposerDrafts(backgroundScope,{_,_->fail("不应改写命令草稿")},{ComposerDraft(command)},{throw it})
  assertTrue(runCatching{commandDraft.appendReview(owner,"新评语")}.isFailure)
  assertEquals(command,commandDraft.load(owner).body)
  val body="x".repeat(120000)
  val writes=mutableMapOf<DraftKey,ComposerDraft>()
  val longDraft=ComposerDrafts(backgroundScope,{key,value->writes[key]=value},{ComposerDraft(body)},{throw it})
  val merged=longDraft.appendReview(owner,"新评语")
  assertTrue(merged.body.length>120000);assertEquals(merged,writes[owner])
 }
 @Test fun reviewNotesPersistAcrossRestartAndTrackItemStatus(){
  val file=java.io.File.createTempFile("review-notes-",".json")
  file.delete()
  try{
   val p=patch("persist")
   val l1=ReviewLine(1,null);val l2=ReviewLine(null,2)
   val book1=ReviewNotes(file)
   book1.edit(p,l1,"保留旧逻辑")
   book1.edit(p,l2,"补充空值检查")
   book1.setStatus(p,l1,ReviewNoteStatus.RESOLVED)

   val book2=ReviewNotes(file)
   val loaded=book2.get(p)
   assertNotNull(loaded)
   assertEquals(2,loaded!!.items.size)
   assertEquals(ReviewNoteStatus.RESOLVED,loaded.items[l1]?.status)
   assertEquals(ReviewNoteStatus.OPEN,loaded.items[l2]?.status)

   val prompt=reviewPrompt(owner,book2.openBatch(p),listOf(p))
   assertTrue(prompt.contains("补充空值检查"))
   assertFalse(prompt.contains("保留旧逻辑"))

   book2.markResolved(book2.openBatch(p))
   val book3=ReviewNotes(file)
   assertEquals(0,book3.get(p)!!.openCount)
   assertEquals(2,book3.get(p)!!.resolvedCount)

   book3.clearCompleted(p)
   assertNull(ReviewNotes(file).get(p))
  }finally{file.delete()}
 }
}
