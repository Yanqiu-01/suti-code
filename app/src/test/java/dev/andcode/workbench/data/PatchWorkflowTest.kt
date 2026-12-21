package dev.andcode.workbench.data

import dev.andcode.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PatchWorkflowTest {
 @get:Rule val temp=TemporaryFolder()
 private class MemoryStorage(val root:File):PatchStorage {
  private val rows=mutableMapOf<String,Rows.Patch>()
  var failOnStatus:String?=null
  private fun copy(p:Rows.Patch)=Rows.Patch().also { row->Rows.Patch::class.java.fields.forEach{it.set(row,it.get(p))} }
  override fun patch(id:String)=rows[id]?.let(::copy)
  override fun projectRoot(projectId:String)=root
  override fun save(patch:Rows.Patch){if(patch.status==failOnStatus)throw IOException("simulated journal failure");rows[patch.id]=copy(patch)}
  override fun unfinished()=rows.values.filter{it.status in setOf("APPLYING","UNDOING")}.map(::copy)
 }
 private data class Fixture(val w:Workspace,val store:MemoryStorage,val flow:PatchWorkflow,val id:String)
 private fun fixture(before:String?="one\ntwo\nthree\nfour\n",after:String="one\nTWO\nthree\nfour\n"):Fixture {
  val root=temp.newFolder();val w=Workspace(root);if(before!=null)w.write("src/main.txt",before)
  val storage=MemoryStorage(root);val row=Rows.Patch().apply{id="patch";projectId="project";path="src/main.txt";this.before=before;this.after=after;baseHash=sha(before);status="PENDING"};storage.save(row)
  return Fixture(w,storage,PatchWorkflow(storage),row.id)
 }
 @Test fun pendingPatchDoesNotWriteUntilApproved(){val f=fixture();assertEquals("one\ntwo\nthree\nfour\n",f.w.read("src/main.txt"));f.flow.apply(f.id);assertEquals("APPLIED",f.store.patch(f.id)!!.status);assertEquals("one\nTWO\nthree\nfour\n",f.w.read("src/main.txt"))}
 @Test fun rejectingPatchNeverWrites(){val f=fixture();val before=f.w.read("src/main.txt");f.flow.reject(f.id);assertEquals(before,f.w.read("src/main.txt"));assertEquals("REJECTED",f.store.patch(f.id)!!.status);assertThrows(IllegalArgumentException::class.java){f.flow.apply(f.id)}}
 @Test fun editedBaselineBlocksApplication(){val f=fixture();f.w.write("src/main.txt","user file\n");assertThrows(PatchConflict::class.java){f.flow.apply(f.id)};assertEquals("user file\n",f.w.read("src/main.txt"));assertEquals("PENDING",f.store.patch(f.id)!!.status)}
 @Test fun undoKeepsIndependentManualChanges(){val f=fixture();f.flow.apply(f.id);f.w.write("src/main.txt","ONE\nTWO\nthree\nfour\nextra\n");f.flow.undo(f.id);assertEquals("ONE\ntwo\nthree\nfour\nextra\n",f.w.read("src/main.txt"));assertEquals("UNDONE",f.store.patch(f.id)!!.status)}
 @Test fun overlappingUndoLeavesUserBytesUntouched(){val f=fixture();f.flow.apply(f.id);val current="one\nmanual\nthree\nfour\n";f.w.write("src/main.txt",current);assertThrows(PatchConflict::class.java){f.flow.undo(f.id)};assertEquals(current,f.w.read("src/main.txt"));assertEquals("APPLIED",f.store.patch(f.id)!!.status)}
 @Test fun newFileCanBeAppliedAndRemovedByUndo(){val f=fixture(null,"new file\n");f.flow.apply(f.id);assertEquals("new file\n",f.w.read("src/main.txt"));f.flow.undo(f.id);assertNull(f.w.snapshot("src/main.txt"));assertEquals("UNDONE",f.store.patch(f.id)!!.status)}
 @Test fun editedNewFileCannotBeDeletedByUndo(){val f=fixture(null,"new file\n");f.flow.apply(f.id);f.w.write("src/main.txt","edited new file\n");assertThrows(PatchConflict::class.java){f.flow.undo(f.id)};assertEquals("edited new file\n",f.w.read("src/main.txt"))}
 @Test fun failedInitialJournalCommitNeverTouchesFile(){val f=fixture();val before=f.w.read("src/main.txt");f.store.failOnStatus="APPLYING";assertThrows(IOException::class.java){f.flow.apply(f.id)};assertEquals(before,f.w.read("src/main.txt"));assertEquals("PENDING",f.store.patch(f.id)!!.status)}
 @Test fun recoveryRecognizesCompletedWriteAfterLostFinalCommit(){val f=fixture();f.store.failOnStatus="APPLIED";assertThrows(IOException::class.java){f.flow.apply(f.id)};assertEquals("APPLYING",f.store.patch(f.id)!!.status);assertEquals("one\nTWO\nthree\nfour\n",f.w.read("src/main.txt"));f.store.failOnStatus=null;f.flow.recover();assertEquals("APPLIED",f.store.patch(f.id)!!.status)}
 @Test fun recoveryOfUnwrittenApplicationReturnsToPending(){val f=fixture();val p=f.store.patch(f.id)!!;p.status="APPLYING";f.store.save(p);f.flow.recover();assertEquals("PENDING",f.store.patch(f.id)!!.status);assertEquals(p.before,f.w.read(p.path))}
 @Test fun recoveryOfApplicationWithManualEditsPreservesBytes(){val f=fixture();val p=f.store.patch(f.id)!!;p.status="APPLYING";f.store.save(p);f.w.write(p.path,"manual during interruption\n");f.flow.recover();assertEquals("PENDING",f.store.patch(f.id)!!.status);assertEquals("manual during interruption\n",f.w.read(p.path));assertThrows(PatchConflict::class.java){f.flow.apply(p.id)}}
 @Test fun recoveryRecognizesCompletedUndoAfterLostFinalCommit(){val f=fixture();f.flow.apply(f.id);f.store.failOnStatus="UNDONE";assertThrows(IOException::class.java){f.flow.undo(f.id)};assertEquals("UNDOING",f.store.patch(f.id)!!.status);f.store.failOnStatus=null;f.flow.recover();assertEquals("UNDONE",f.store.patch(f.id)!!.status);assertEquals("one\ntwo\nthree\nfour\n",f.w.read("src/main.txt"))}
 @Test fun recoveryRecognizesDeletedNewFileDuringUndo(){val f=fixture(null,"new file");f.flow.apply(f.id);f.store.failOnStatus="UNDONE";assertThrows(IOException::class.java){f.flow.undo(f.id)};assertNull(f.w.snapshot("src/main.txt"));f.store.failOnStatus=null;f.flow.recover();assertEquals("UNDONE",f.store.patch(f.id)!!.status)}
 @Test fun doubleApplyAndDoubleUndoAreBlocked(){val f=fixture();f.flow.apply(f.id);assertThrows(IllegalArgumentException::class.java){f.flow.apply(f.id)};f.flow.undo(f.id);assertThrows(IllegalArgumentException::class.java){f.flow.undo(f.id)}}
}
