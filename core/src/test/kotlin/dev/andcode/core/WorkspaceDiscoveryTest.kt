package dev.andcode.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class WorkspaceDiscoveryTest {
 @Test fun promptMetadataDoesNotReadOrEnumerateWorkspace(){
  val context=WorkspaceContext("demo","private copy",true,"project-1")
  val metadata=context.promptMetadata()
  assertTrue(metadata.contains("demo"));assertTrue(metadata.contains("文件按需读取"));assertFalse(metadata.contains("root_path"));assertFalse(metadata.contains("root_entry_count"));assertFalse(metadata.contains("visible_root_entries"))
 }
 @get:Rule val temp=TemporaryFolder()
 private class Unreadable(path:String):File(path){override fun listFiles():Array<File>?=null}
 @Test fun nullDirectoryListingIsAnErrorNotEmptySuccess():Unit=runBlocking {
  val root=temp.newFolder();val w=Workspace(Unreadable(root.path));val listing=w.listing()
  assertEquals("UNREADABLE",listing.traversal.state);assertFalse(listing.traversal.complete);assertTrue(listing.paths.isEmpty())
  assertTrue(listing.toolText().startsWith("工具失败："));assertTrue(listing.toolText().contains("目录枚举失败"));assertEquals("UNREADABLE",Json.parseToJsonElement(w.info()).jsonObject.text("root_state"))
  assertThrows(IOException::class.java){runBlocking{w.list()}};assertThrows(IOException::class.java){runBlocking{w.glob("**/*")}}
 }
 @Test fun grepAlsoReportsUnreadableRootsRatherThanNoMatches():Unit=runBlocking {
  val w=Workspace(Unreadable(temp.newFolder().path));val result=w.grep("anything");assertTrue(result.startsWith("工具失败："));assertFalse(result.contains("未找到匹配文本"))
 }
 @Test fun trueEmptyDirectoryHasAnExplicitCompleteState():Unit=runBlocking {
  val w=Workspace(temp.newFolder());val listing=w.listing()
  assertEquals("EMPTY",listing.traversal.state);assertTrue(listing.traversal.complete);assertEquals(1,listing.traversal.visitedDirectories)
  assertEquals("EMPTY",listing.json().text("status"));assertEquals(0,listing.json()["returned_count"]!!.jsonPrimitive.int)
 }
 @Test fun recursiveWildcardMatchesRootAndNestedFiles():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("README.md","readme");w.write("src/Main.kt","main");w.write("src/ui/Screen.kt","screen")
  assertEquals(setOf("README.md","src/Main.kt","src/ui/Screen.kt"),w.glob("**/*").toSet())
  val listing=w.listing(pattern="**/*");assertEquals("READY",listing.json().text("status"));assertEquals(3,listing.paths.size)
 }
 @Test fun filteringIsDistinguishedFromAnEmptyRoot():Unit=runBlocking {
  val root=temp.newFolder();File(root,".env").writeText("not-for-the-model");File(root,"node_modules").mkdir();File(root,"node_modules/a.js").writeText("generated");File(root,"build").mkdir()
  val report=Workspace(root).listing();assertEquals("NO_VISIBLE_FILES",report.traversal.state);assertEquals(1,report.traversal.skippedCredentials);assertEquals(2,report.traversal.skippedGenerated)
  assertFalse(report.toolText().contains("not-for-the-model"));assertFalse(Workspace(root).info().contains(".env\""))
 }
 @Test fun aPlainFileNamedBuildIsNotMistakenForADependencyDirectory():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("build","source script");assertEquals(listOf("build"),w.list())
 }
 @Test fun noGlobMatchIsNotReportedAsAnEmptyWorkspace():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("Main.kt","source");val report=w.listing(pattern="**/*.rs")
  assertEquals("NO_MATCH",report.json().text("status"));assertEquals("READY",report.traversal.state);assertEquals(1,report.traversal.visibleFiles)
 }
 @Test fun emptySubdirectoriesAreReportedAsNoVisibleFiles():Unit=runBlocking {
  val root=temp.newFolder();File(root,"empty").mkdir();val report=Workspace(root).listing();assertEquals("NO_VISIBLE_FILES",report.traversal.state);assertEquals(2,report.traversal.visitedDirectories)
 }
 @Test fun listingAFilenameAsADirectoryIsAnExplicitError():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("main.kt","code");val result=w.listing(directory="main.kt");assertEquals("NOT_DIRECTORY",result.traversal.state);assertTrue(result.toolText().startsWith("工具失败："))
 }
 @Test fun aRootDeletedAfterOpeningIsReportedMissing():Unit=runBlocking {
  val root=temp.newFolder();val w=Workspace(root);assertTrue(root.delete());assertEquals("MISSING",w.listing().traversal.state)
 }
 @Test fun aFailedChildDirectoryProducesPartialResultsAndDiagnostics():Unit=runBlocking {
  val real=temp.newFolder();val bad=File(real,"blocked").apply{mkdir()};val good=File(real,"main.kt").apply{writeText("source")}
  val root=object:File(real.path){override fun listFiles():Array<File> = arrayOf(Unreadable(bad.path),good)}
  val result=Workspace(root).listing();assertEquals(listOf("main.kt"),result.paths);assertEquals("PARTIAL",result.traversal.state);assertFalse(result.traversal.complete);assertTrue(result.toolText().contains("blocked"))
 }
 @Test fun paginationDoesNotRepeatOrLoseFiles():Unit=runBlocking {
  val w=Workspace(temp.newFolder());repeat(9){w.write("file-$it.kt","x")}
  val result=mutableListOf<String>();var offset=0
  do{val page=w.listing(maxResults=2,offset=offset);result+=page.paths;offset+=page.paths.size;if(!page.hasMore)break;assertEquals(offset,page.json()["next_offset"]!!.jsonPrimitive.int)}while(offset<100)
  assertEquals(w.list(),result);assertEquals(9,result.distinct().size)
 }
 @Test fun listingOutputBudgetKeepsTheJsonValidAndPaginates():Unit=runBlocking {
  val w=Workspace(temp.newFolder());repeat(100){w.write("file-$it-"+"x".repeat(150)+".kt","x")}
  val page=w.listing(maxResults=500);assertTrue(page.hasMore);assertTrue(page.toolText().length<19000);assertEquals(page.paths.size,Json.parseToJsonElement(page.toolText()).jsonObject.array("paths").size)
 }
 @Test fun scopedListingUsesProjectRelativePaths():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("src/a.kt","a");w.write("other/b.kt","b");assertEquals(listOf("src/a.kt"),w.listing("src").paths)
  assertThrows(IllegalArgumentException::class.java){runBlocking{w.listing("../outside")}}
 }
 @Test fun importedEmptyCopyAndNewProjectHaveDifferentRecoveryInstructions(){
  val w=Workspace(temp.newFolder());val imported=Json.parseToJsonElement(w.info(WorkspaceContext("P","已导入 0 个文件",true,"p"))).jsonObject
  assertTrue(imported.text("action").contains("重试导入空副本"));assertEquals("P",imported.text("project_name"));assertEquals("p",imported.text("project_id"))
  val home=Json.parseToJsonElement(w.info(WorkspaceContext("主目录","应用内主目录",false,"andcode-home",true))).jsonObject
  assertTrue(home.text("action").contains("新建项目"))
  assertTrue(home.text("action").contains("/storage/emulated/0"))
  assertTrue(home["device_read_access"]!!.jsonPrimitive.boolean)
 }
}
