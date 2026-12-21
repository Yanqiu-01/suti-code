package dev.andcode.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class DeviceLibraryTest {
 @get:Rule val temp=TemporaryFolder()
 private fun library(root:File,allowed:()->Boolean={true})=DeviceLibrary(allowed){listOf(DeviceVolume("primary","手机",root))}
 private fun put(root:File,path:String,text:String="source"){File(root,path).apply{parentFile.mkdirs();writeText(text)}}
 @Test fun browsingIsOneLevelAndDirectoriesPrecedeLooseFiles():Unit=runBlocking {
  val root=temp.newFolder();put(root,"z-project/settings.gradle.kts");put(root,"z-project/src/Main.kt");put(root,"a-note.txt")
  val r=library(root).list("primary","","");assertEquals(listOf("z-project","a-note.txt"),r.hits.map{it.path});assertTrue(r.hits.first().project);assertFalse(r.recursive)
 }
 @Test fun recursiveSearchRanksTheWholeScopeInsteadOfTraversalFirstPage():Unit=runBlocking {
  val root=temp.newFolder();repeat(30){put(root,"Download/Main-old-$it.kt")};put(root,"Code/App/settings.gradle.kts");put(root,"Code/App/src/Main.kt");put(root,"Main-notes.txt")
  val r=library(root).list("primary","","Main",limit=2);assertEquals("Code/App/src/Main.kt",r.hits.first().path);assertEquals(2,r.hits.size);assertEquals(32,r.matched);assertTrue(r.recursive)
 }
 @Test fun sameNameSourceRanksAheadOfCacheAndLooseCopy():Unit=runBlocking {
  val root=temp.newFolder();put(root,"cache/Main.kt");put(root,"Download/Main.kt");put(root,"app/settings.gradle.kts");put(root,"app/src/Main.kt")
  assertEquals(listOf("app/src/Main.kt","Download/Main.kt","cache/Main.kt"),library(root).list("primary","","Main.kt").hits.map{it.path})
 }
 @Test fun scopeLimitsSearchWithoutGuessingAnAbsolutePath():Unit=runBlocking {
  val root=temp.newFolder();put(root,"alpha/src/Main.kt");put(root,"beta/Main.kt")
  assertEquals(listOf("alpha/src/Main.kt"),library(root).list("primary","alpha","Main.kt").hits.map{it.path})
 }
 @Test fun permissionDenialAndRevocationNeverReturnAFalseEmptySuccess():Unit=runBlocking {
  val root=temp.newFolder();put(root,"src/f.kt");var allowed=false;val lib=library(root){allowed}
  assertThrows(IllegalArgumentException::class.java){runBlocking{lib.list("primary","","")}}
  allowed=true;assertEquals(1,lib.list("primary","src","").hits.size);allowed=false
  assertThrows(IllegalArgumentException::class.java){runBlocking{lib.page(DeviceRef("primary","src/f.kt"),1,80,1,5000)}}
 }
 @Test fun unmappedAndUnmountedVolumesAreRejected():Unit=runBlocking {
  val root=temp.newFolder();put(root,"f");val lib=library(root)
  assertThrows(IllegalStateException::class.java){runBlocking{lib.list("other","","")}}
  root.deleteRecursively();assertThrows(IllegalArgumentException::class.java){runBlocking{lib.list("primary","","")}}
 }
 @Test fun protectedCredentialsAppDataAndGeneratedFilesStayOut():Unit=runBlocking {
  val root=temp.newFolder();for(p in listOf(".env",".ssh/id_rsa","Android/data/org.test/f.kt","Android/obb/app/asset.kt","src/node_modules/dep/Main.kt","build/generated.kt","secret.pem"))put(root,p,"SECRET")
  put(root,"src/Main.kt");val r=library(root).list("primary","",".kt");assertEquals(listOf("src/Main.kt"),r.hits.map{it.path});assertFalse(r.toString().contains("SECRET"))
 }
 @Test fun pathAndIdValidationRejectTraversalControlCharactersAndCredentials(){
  for(p in listOf("../x","/sdcard/a","a//b","a/./b","a\\b","a\nfile","a/\u202ef",".env","Android/data/x","a/node_modules/x","key.pem"))assertThrows(p,IllegalArgumentException::class.java){DeviceRef("primary",p)}
  for(v in listOf("","../primary","a/b","a\n"))assertThrows(IllegalArgumentException::class.java){DeviceRef(v,"f")}
  val r=DeviceRef("primary","Code/中文 Main.kt");assertEquals(r,DeviceRef.parse(r.key));assertTrue(DeviceRef.label(r.key).contains("手机"))
 }
 @Test fun symlinkFilesAndDirectoriesCannotEscapeMountedStorage():Unit=runBlocking {
  val root=temp.newFolder();val outside=temp.newFolder();put(outside,"Main.kt","OUTSIDE")
  Files.createSymbolicLink(File(root,"link").toPath(),outside.toPath());Files.createSymbolicLink(File(root,"alias.kt").toPath(),File(outside,"Main.kt").toPath())
  val lib=library(root);assertTrue(lib.list("primary","","Main").hits.isEmpty());assertThrows(IllegalArgumentException::class.java){runBlocking{lib.page(DeviceRef("primary","link/Main.kt"),1,80,1,5000)}}
 }
 @Test fun filePagesAndContentSearchNeverMutateTheOriginal():Unit=runBlocking {
  val root=temp.newFolder();put(root,"Code/Main.kt","one\nneedle\nthree");val lib=library(root);val ref=DeviceRef("primary","Code/Main.kt")
  val page=lib.page(ref,2,1,1,5000);assertEquals("2: needle\n",page.text);assertTrue(page.hasMore);assertTrue(lib.grep(ref,"needle",false,5,18000).first.contains("${ref.key}:2:1:"));assertEquals("one\nneedle\nthree",File(root,ref.path).readText())
 }
 @Test fun binaryAndInvalidUtf8PreviewsFailExplicitly():Unit=runBlocking {
  val root=temp.newFolder();File(root,"binary").writeBytes(byteArrayOf(0,1,2));File(root,"invalid").writeBytes(byteArrayOf(-1,-2))
  for(name in listOf("binary","invalid"))assertThrows(Exception::class.java){runBlocking{library(root).page(DeviceRef("primary",name),1,80,1,5000)}}
 }
 @Test fun scanBudgetIsVisibleAndDoesNotMasqueradeAsACompleteSearch():Unit=runBlocking {
  val root=temp.newFolder();repeat(20){put(root,"folder-$it/a.kt")};val r=library(root).list("primary","","not-found",budget=3);assertTrue(r.limited);assertEquals(3,r.examined)
 }
 @Test fun missingScopeIsAnExplicitError():Unit=runBlocking{assertThrows(IllegalArgumentException::class.java){runBlocking{library(temp.newFolder()).list("primary","gone","Main")}}}
 @Test fun longSingleLineAndLargePhoneFilesUseTheSameStreamingReader():Unit=runBlocking{
  val root=temp.newFolder();val f=File(root,"large.txt");f.outputStream().use{out->val block=ByteArray(8192){97};repeat(1100){out.write(block)};out.write("needle-tail".toByteArray())};val lib=library(root);val ref=DeviceRef("primary",f.name)
  val r=lib.page(ref,1,2,1,1000);assertTrue(r.hasMore);assertTrue(r.text.length<=1020);assertTrue(lib.grep(ref,"needle-tail",false,1,18000).first.contains("needle-tail"))
 }
}
