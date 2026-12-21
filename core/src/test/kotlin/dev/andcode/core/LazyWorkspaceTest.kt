package dev.andcode.core

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

class LazyWorkspaceTest {
 @get:Rule val temp=TemporaryFolder()
 private class Source(private val tree:Map<String,List<Pair<String,Boolean>>>,val files:Map<String,ByteArray>):WorkspaceSource {
  val opened=AtomicInteger();val listings=mutableListOf<String>()
  override fun entries(directory:String):List<WorkspaceNode>? {
   listings+=directory
   return tree[directory]?.map{WorkspaceNode(it.first,it.second)}
  }
  override fun open(path:String):InputStream?=files[path]?.let{opened.incrementAndGet();ByteArrayInputStream(it)}
 }
 private fun source()=Source(mapOf(
  "" to listOf("src" to true,"README.md" to false,".env" to false,"node_modules" to true),
  "src" to listOf("Main.kt" to false,"nested" to true),
  "src/nested" to listOf("Other.kt" to false)
 ),mapOf("README.md" to "original readme".toByteArray(),"src/Main.kt" to "fun main() {}".toByteArray(),"src/nested/Other.kt" to "class Other".toByteArray(),".env" to "secret".toByteArray()))
 @Test fun choosingAndListingDirectoryReadsMetadataOnly():Unit=runBlocking {
  val root=temp.newFolder();val source=source();val workspace=Workspace(root,source)
  val page=workspace.directoryListing()
  assertEquals(listOf("README.md","src"),page.entries.map{it.path});assertTrue(page.entries.last().directory)
  assertEquals(0,source.opened.get());assertFalse(java.io.File(root,"README.md").exists())
  assertEquals(listOf(""),source.listings.takeLast(1))
 }
 @Test fun openingFileCreatesPrivateCopyAndEditsNeverChangeSource():Unit=runBlocking {
  val root=temp.newFolder();val source=source();val workspace=Workspace(root,source)
  assertEquals("original readme",workspace.read("README.md"));assertEquals(1,source.opened.get())
  workspace.write("README.md","edited")
  assertEquals("edited",workspace.read("README.md"));assertEquals("original readme",String(source.files.getValue("README.md")))
 }
 @Test fun nestedDirectoryListingAndSearchAreOnDemand():Unit=runBlocking {
  val root=temp.newFolder();val source=source();val workspace=Workspace(root,source)
  assertEquals(listOf("src/Main.kt","src/nested/Other.kt"),workspace.glob("**/*.kt").sorted())
  assertEquals("Main.kt",workspace.directoryListing("src").entries.first().path.substringAfterLast('/'))
  assertEquals(0,source.opened.get())
 }
 @Test fun privateEditedFilesOverrideSourceAndSensitivePathsStayHidden():Unit=runBlocking {
  val root=temp.newFolder();val source=source();val workspace=Workspace(root,source)
  workspace.write("src/Main.kt","private")
  assertEquals("private",workspace.read("src/Main.kt"));assertFalse(workspace.list().any{it==".env"})
  assertEquals("fun main() {}",String(source.files.getValue("src/Main.kt")))
 }
 @Test fun absentSourcePathIsNotReportedAsAnEmptyDirectory():Unit=runBlocking {
  val workspace=Workspace(temp.newFolder(),source())
  val page=workspace.listing("missing")
  assertEquals("MISSING",page.traversal.rootState);assertFalse(page.traversal.complete)
 }
 @Test fun candidateSnapshotIncludesUnmaterializedFilesAndApprovedChanges():Unit=runBlocking {
  val workspace=Workspace(temp.newFolder(),source());val before=workspace.read("README.md")
  val patch=Patches.propose(workspace,"README.md",before,"candidate")
  val archive=CandidateArchive.create(workspace,listOf(patch))
  assertTrue(archive.files>=3);assertEquals("original readme",String(source().files.getValue("README.md")))
 }
 @Test fun concurrentReadersMaterializeOneSharedSourceFileOnlyOnce():Unit=runBlocking {
  val opened=AtomicInteger();val source=object:WorkspaceSource {
   override fun entries(directory:String)=if(directory.isEmpty())listOf(WorkspaceNode("source.kt",false)) else null
   override fun open(path:String):InputStream {opened.incrementAndGet();Thread.sleep(80);return ByteArrayInputStream("SHARED_SOURCE".toByteArray())}
  }
  val workspace=Workspace(temp.newFolder(),source)
  val results=kotlinx.coroutines.coroutineScope{(1..6).map{async(kotlinx.coroutines.Dispatchers.IO){workspace.read("source.kt")}}.map{it.await()}}
  assertEquals(List(6){"SHARED_SOURCE"},results);assertEquals(1,opened.get())
 }

}
