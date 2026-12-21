package dev.andcode.workbench

import dev.andcode.core.numberedDiff
import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class PatchFileGroupTest {
 private fun patch(name:String,at:Long,original:String?,updated:String,phase:String="APPLIED")=Rows.Patch().apply{
  id=name;projectId="p";taskId="t";path="movie.go";created=at;before=original;after=updated;status=phase
 }
 @Test fun historyIsKeptWhenFilteringAndCountsOnlyNetChanges(){
  val edits=listOf(patch("last",5,"two\n","one\nextra\n","PENDING"),patch("other",2,null,"new").apply{path="src/movie.go"},patch("first",1,"one\n","two\n"))
  val all=patchFileGroups(edits);assertEquals(listOf("movie.go","src/movie.go"),all.map{it.path})
  val file=patchFileGroups(edits,true).single();assertEquals(listOf("first","last"),file.patches.map{it.id})
  val diff=numberedDiff(file.before,file.after);assertEquals(1,diff.added);assertEquals(0,diff.removed)
  assertNull(all.last().before);assertEquals("last",file.focus.id)
 }
 @Test fun newestFirstTiesAndRejectedOrUndoneHistoryCannotOverrideActiveCandidate(){
  val edits=listOf(patch("rejected",3,"a","x","REJECTED"),patch("undone",2,"a","y","UNDONE"),patch("a",1,"b","a","PENDING"),patch("z",1,null,"b"))
  val file=patchFileGroups(edits).single();assertNull(file.before);assertEquals("a",file.after);assertEquals("PENDING",file.status)
  assertEquals(4,file.patches.size);assertEquals(1,file.pendingCount)
 }
 @Test fun differentPendingThreadsStaySeparateUnderOnePathAndChatEntry(){
  val edits=listOf(patch("x",4,"a","b","PENDING"),patch("y",3,"a","c","PENDING").apply{taskId="other"})
  val file=patchFileGroups(edits,true).single();assertEquals(2,file.pendingCount)
  val events=edits.asReversed().map{p->Rows.Event().apply{id="e${p.id}";kind="patch";patchId=p.id}}
  assertEquals("x",(transcript(events,"COMPLETED",edits).single() as TranscriptItem.Review).e.patchId)
  val book=ReviewNotes();file.patches.forEach{book.edit(it,ReviewLine(null,1),it.id)}
  assertEquals("x",book.batch(file.focus).single().id)
 }
}
