package dev.andcode.core

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

class ProjectImportTest {
 @get:Rule val temp=TemporaryFolder()
 private class Source(val tree:Map<String,List<ImportEntry>?>,val data:Map<String,ByteArray> = emptyMap()):ImportTreeSource {
  override val rootId="root"
  override suspend fun children(directoryId:String)=tree[directoryId]
  override suspend fun open(fileId:String):InputStream=ByteArrayInputStream(data[fileId]?:error("missing source file"))
 }
 private fun source()=Source(mapOf("root" to listOf(ImportEntry("main","Main.kt",false))),mapOf("main" to "source".toByteArray()))
 private fun stage()=Workspace(temp.newFolder())
 @Test fun nullProviderQueryFailsRatherThanSucceedingWithZeroFiles():Unit=runBlocking {
  val w=stage();try{ProjectImporter(Source(mapOf("root" to null))).importTo(w);fail("must fail")}catch(e:IOException){assertTrue(e.message!!.contains("查询没有返回结果"))};assertTrue(w.list().isEmpty())
 }
 @Test fun trueEmptySourceRequiresAnExplicitSourceSelection():Unit=runBlocking {
  try{ProjectImporter(Source(mapOf("root" to emptyList()))).importTo(stage());fail("must reject empty import")}catch(e:IllegalArgumentException){assertTrue(e.message!!.contains("没有导入任何文件"));assertTrue(e.message!!.contains("新建项目"))}
 }
 @Test fun nestedSourceEnumerationFailuresAreNotSilentlySkipped():Unit=runBlocking {
  val source=Source(mapOf("root" to listOf(ImportEntry("dir","src",true)),"dir" to null))
  try{ProjectImporter(source).importTo(stage());fail("must fail")}catch(e:IOException){assertTrue(e.message!!.contains("src"))}
 }
 @Test fun revokedPermissionIsAnActionableImportFailure():Unit=runBlocking {
  val source=object:ImportTreeSource{override val rootId="root";override suspend fun children(directoryId:String):List<ImportEntry> = throw SecurityException("目录授权失效");override suspend fun open(fileId:String):InputStream=error("never")}
  try{ProjectImporter(source).importTo(stage());fail("must fail")}catch(e:IOException){assertTrue(e.message!!.contains("授权失效"));assertTrue(e.cause is SecurityException)}
 }
 @Test fun successfulImportCopiesNestedTextAndBinaryAssets():Unit=runBlocking {
  val image=byteArrayOf(0,1,2,3,-1);val source=Source(mapOf("root" to listOf(ImportEntry("src","src",true),ImportEntry("image","asset.bin",false)),"src" to listOf(ImportEntry("main","Main.kt",false))),mapOf("main" to "hello".toByteArray(),"image" to image))
  val w=stage();val report=ProjectImporter(source).importTo(w)
  assertEquals(2,report.files);assertEquals(10L,report.bytes);assertEquals(2,report.directories);assertEquals("hello",w.read("src/Main.kt"));assertArrayEquals(image,w.readFileBytes("asset.bin"))
 }
 @Test fun skippedOnlySourcesAreNotRegisteredAsSuccessfulImports():Unit=runBlocking {
  val source=Source(mapOf("root" to listOf(ImportEntry("secret",".env",false),ImportEntry("deps","node_modules",true))))
  try{ProjectImporter(source).importTo(stage());fail("must reject filtered-only import")}catch(e:IllegalArgumentException){assertTrue(e.message!!.contains("凭据 1"));assertTrue(e.message!!.contains("构建目录 1"))}
 }
 @Test fun aNormalFileNamedBuildCanBeImported():Unit=runBlocking {
  val w=stage();val source=Source(mapOf("root" to listOf(ImportEntry("script","build",false))),mapOf("script" to "echo build".toByteArray()));assertEquals(1,ProjectImporter(source).importTo(w).files);assertEquals("echo build",w.read("build"))
 }
 @Test fun duplicateNamesCannotOverwritePreviouslyImportedFiles():Unit=runBlocking {
  val source=Source(mapOf("root" to listOf(ImportEntry("one","Main.kt",false),ImportEntry("two","Main.kt",false))),mapOf("one" to "first".toByteArray(),"two" to "second".toByteArray()))
  val w=stage();assertThrows(IllegalArgumentException::class.java){runBlocking{ProjectImporter(source).importTo(w)}};assertEquals("first",w.read("Main.kt"))
 }
 @Test fun recursiveProviderIdsAreRejected():Unit=runBlocking {
  val source=Source(mapOf("root" to listOf(ImportEntry("root","loop",true))))
  try{ProjectImporter(source).importTo(stage());fail("must reject cycle")}catch(e:IllegalArgumentException){assertTrue(e.message!!.contains("循环"))}
 }
 @Test fun providerFilenamesCannotEscapeTheCopy():Unit=runBlocking {
  val source=Source(mapOf("root" to listOf(ImportEntry("bad","../escape",false))),mapOf("bad" to byteArrayOf(1)))
  assertThrows(IllegalArgumentException::class.java){runBlocking{ProjectImporter(source).importTo(stage())}}
 }
 @Test fun failureToOpenAnIndividualFilePreventsAReportedSuccess():Unit=runBlocking {
  val source=Source(mapOf("root" to listOf(ImportEntry("missing","Main.kt",false))))
  try{ProjectImporter(source).importTo(stage());fail("must fail")}catch(e:IOException){assertTrue(e.message!!.contains("Main.kt"))}
 }
 @Test fun emptyCopyRepairSwitchesMetadataOnlyAfterImportCompletes():Unit=runBlocking {
  val old=temp.newFolder();val staging=stage();var storedRoot:File?=null
  val report=EmptyCopyRecovery.recover(old,staging,{ProjectImporter(source()).importTo(it)}){root,result->assertTrue(old.exists());assertEquals("source",File(root,"Main.kt").readText());assertEquals(1,result.files);storedRoot=root}
  assertEquals(1,report.files);assertEquals(staging.root,storedRoot);assertFalse(old.exists());assertTrue(staging.root.exists())
 }
 @Test fun existingUserFilesPreventRepairAndAreNeverOverwritten():Unit=runBlocking {
  val old=temp.newFolder();File(old,"user.kt").writeText("manual");val staging=stage();var committed=false
  assertThrows(IllegalArgumentException::class.java){runBlocking{EmptyCopyRecovery.recover(old,staging,{ProjectImporter(source()).importTo(it)}){_,_->committed=true}}}
  assertFalse(committed);assertEquals("manual",File(old,"user.kt").readText());assertFalse(staging.root.exists())
 }
 @Test fun newUserFilesDuringImportAlsoPreventTheMetadataSwitch():Unit=runBlocking {
  val old=temp.newFolder();val staging=stage();var committed=false
  assertThrows(IllegalArgumentException::class.java){runBlocking{EmptyCopyRecovery.recover(old,staging,{val report=ProjectImporter(source()).importTo(it);File(old,"new.kt").writeText("manual");report}){_,_->committed=true}}}
  assertFalse(committed);assertEquals("manual",File(old,"new.kt").readText());assertFalse(staging.root.exists())
 }
 @Test fun importFailureLeavesOldEmptyCopyAndRemovesStaging():Unit=runBlocking {
  val old=temp.newFolder();val staging=stage();var committed=false
  assertThrows(IOException::class.java){runBlocking{EmptyCopyRecovery.recover(old,staging,{ProjectImporter(Source(mapOf("root" to null))).importTo(it)}){_,_->committed=true}}}
  assertFalse(committed);assertTrue(old.exists());assertFalse(staging.root.exists())
 }
 @Test fun metadataFailureAlsoPreservesOldCopyAndCleansStaging():Unit=runBlocking {
  val old=temp.newFolder();val staging=stage()
  assertThrows(IOException::class.java){runBlocking{EmptyCopyRecovery.recover(old,staging,{ProjectImporter(source()).importTo(it)}){_,_->throw IOException("storage failure")}}}
  assertTrue(old.exists());assertFalse(staging.root.exists())
 }
 @Test fun cancellationDuringRepairCannotSwitchOrLeakStaging():Unit=runBlocking {
  val old=temp.newFolder();val staging=stage();var committed=false
  val job=launch(start=CoroutineStart.UNDISPATCHED){EmptyCopyRecovery.recover(old,staging,{awaitCancellation()}){_,_->committed=true}}
  job.cancelAndJoin();assertFalse(committed);assertTrue(old.exists());assertFalse(staging.root.exists())
 }
 @Test fun anUnlistableOldRootCannotBeTreatedAsAnEmptyCopy():Unit=runBlocking {
  val actual=temp.newFolder();val old=object:File(actual.path){override fun listFiles():Array<File>?=null};val staging=stage()
  assertThrows(IOException::class.java){runBlocking{EmptyCopyRecovery.recover(old,staging,{ProjectImporter(source()).importTo(it)}){_,_->fail("must not commit")}}};assertTrue(actual.exists());assertFalse(staging.root.exists())
 }
 @Test fun explicitWorkDirectoryMayBeGenuinelyEmpty():Unit=runBlocking {
  val w=stage();val r=ProjectImporter(Source(mapOf("root" to emptyList()))).importTo(w,allowEmptyDirectory=true);assertEquals(0,r.files);assertEquals(1,r.directories)
 }
 @Test fun explicitWorkDirectoryStillRejectsFilteredOnlyOrUnqueryableSources():Unit=runBlocking {
  for(entries in listOf<List<ImportEntry>?>(null,listOf(ImportEntry("secret",".env",false))))assertThrows(Exception::class.java){runBlocking{ProjectImporter(Source(mapOf("root" to entries))).importTo(stage(),allowEmptyDirectory=true)}}
 }
 @Test fun bindingAnEmptyDirectoryPreservesTheConversationAnchorOnFailure():Unit=runBlocking {
  val old=temp.newFolder();val staging=stage();assertThrows(IOException::class.java){runBlocking{EmptyCopyRecovery.recover(old,staging,{ProjectImporter(Source(mapOf("root" to emptyList()))).importTo(it,true)},allowEmptyDirectory=true){_,_->throw IOException("commit failed")}}};assertTrue(old.isDirectory);assertFalse(staging.root.exists())
 }

}
