package dev.andcode.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspacePatchTest {
 @get:Rule val temp=TemporaryFolder()
 @Test fun rejectsTraversalAbsoluteAndSensitiveFiles(){
  val root=temp.newFolder("project");val w=Workspace(root)
  listOf("../secret","/etc/passwd",".env",".env.prod",".git/config","src/../outside","id_ed25519").forEach { assertThrows(IllegalArgumentException::class.java){w.resolve(it)} }
  assertTrue(w.resolve(".env.example").path.endsWith(".env.example"))
 }
 @Test fun rejectsFileAndDirectorySymlinks(){
  val root=temp.newFolder("links");val external=temp.newFolder("external");File(external,"secret.txt").writeText("private")
  val link=File(root,"outside");try{java.nio.file.Files.createSymbolicLink(link.toPath(),external.toPath())}catch(e:Exception){return}
  val w=Workspace(root);assertThrows(IllegalArgumentException::class.java){w.resolve("outside/secret.txt")}
 }
 @Test fun createsListsReadsAndSearchesInsideWorkspace()=runBlocking{
  val root=temp.newFolder("project-io");val w=Workspace(root);w.write("src/Main.kt","package sample\nfun hello() = \"hello\"\n")
  assertEquals("package sample\nfun hello() = \"hello\"\n",w.read("src/Main.kt"));assertTrue(w.list().contains("src/Main.kt"));assertTrue(w.search("hello").contains("src/Main.kt:2"))
 }
 @Test fun exactPatchIsProposedThenApplicationChecksBaseHash(){
  val root=temp.newFolder("patch");val file=File(root,"main.kt");file.writeText("fun main() {\n    println(\"old\")\n}\n")
  val w=Workspace(root);val patch=Patches.propose(w,"main.kt","println(\"old\")","println(\"new\")")
  assertEquals("fun main() {\n    println(\"old\")\n}\n",file.readText());assertEquals(patch.after,Patches.checkApply(w,patch))
  file.writeText(file.readText()+"// manual\n")
  assertThrows(PatchConflict::class.java){Patches.checkApply(w,patch)}
 }
 @Test fun proposalRejectsAmbiguousAndEmptySearch(){
  val root=temp.newFolder("ambiguous");File(root,"f.txt").writeText("same\nsame\n");val w=Workspace(root)
  assertThrows(IllegalArgumentException::class.java){Patches.propose(w,"f.txt","same","changed")}
  assertThrows(IllegalArgumentException::class.java){Patches.propose(w,"f.txt","","changed")}
  assertThrows(IllegalArgumentException::class.java){Patches.propose(w,"f.txt","missing","changed")}
 }
 @Test fun undoPreservesNonOverlappingUserEdits(){
  val before="one\ntwo\nthree\nfour\n";val after="one\nTWO\nthree\nfour\n";val current="ONE\nTWO\nthree\nfour\nfive\n"
  assertEquals("ONE\ntwo\nthree\nfour\nfive\n",ThreeWayUndo.revert(before,after,current))
 }
 @Test fun undoRefusesOverlappingUserEdits(){
  assertThrows(PatchConflict::class.java){ThreeWayUndo.revert("alpha\nbeta\nomega\n","alpha\nBETA\nomega\n","alpha\nmanual\nomega\n")}
 }
 @Test fun undoNewFileOnlyIfUnmodified(){
  val root=temp.newFolder("new-file");val w=Workspace(root);val p=Patches.propose(w,"new.kt","","fun main() {}",create=true)
  assertThrows(PatchConflict::class.java){Patches.undoText(w,p)};w.write(p.path,p.after);assertNull(Patches.undoText(w,p));w.write(p.path,"manual")
  assertThrows(PatchConflict::class.java){Patches.undoText(w,p)}
 }
 @Test fun multiHunkDiffAndUndoKeepChangesOutsidePatch(){
  val before="a\nb\nc\nd\ne\nf\ng\n";val after="a\nB\nc\nd\ne\nF\ng\n"
  val current="A\nB\nc\nd\ne\nF\ng\nextra\n"
  assertEquals("A\nb\nc\nd\ne\nf\ng\nextra\n",ThreeWayUndo.revert(before,after,current))
  assertTrue(diffPreview(before,after).any{it.first=='+'})
 }
}
