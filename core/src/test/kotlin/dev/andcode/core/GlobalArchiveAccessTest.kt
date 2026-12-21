package dev.andcode.core

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GlobalArchiveAccessTest {
 @get:Rule val temp=TemporaryFolder()

 private fun archive():File {
  val file=temp.newFile("AndCode-1.2.1-source.zip")
  ZipOutputStream(file.outputStream()).use { zip ->
   val entries=linkedMapOf(
    "AndCode-1.2.1/settings.gradle.kts" to """rootProject.name = "AndCode"
include(":app", ":core")
""",
    "AndCode-1.2.1/app/build.gradle.kts" to """versionCode = 72
versionName = "1.2.1"
""",
    "AndCode-1.2.1/app/src/main/java/dev/andcode/workbench/MainActivity.kt" to "class MainActivity : ComponentActivity()\n",
    "AndCode-1.2.1/core/src/main/kotlin/dev/andcode/core/Agent.kt" to "package dev.andcode.core\nclass Agent\n",
   )
   entries.forEach{(name,body)->zip.putNextEntry(ZipEntry(name));zip.write(body.toByteArray());zip.closeEntry()}
  }
  return file
 }

 @Test fun listsAndReadsGlobalZipMembersUsingBangSlashNotation()=runBlocking {
  val zip=archive()
  val root=GlobalFileAccess.listDirectory(zip.absolutePath)
  assertTrue(root,root.contains("AndCode-1.2.1"))
  val projectRoot=GlobalFileAccess.listDirectory("${zip.absolutePath}!/AndCode-1.2.1/")
  assertTrue(projectRoot,projectRoot.contains("settings.gradle.kts"))
  assertTrue(projectRoot,projectRoot.contains("app"))
  val page=GlobalFileAccess.readPage("${zip.absolutePath}!/AndCode-1.2.1/app/build.gradle.kts",1,30,1,4000)
  assertTrue(page.toolText(),page.toolText().contains("versionName = \"1.2.1\""))
  val main=GlobalFileAccess.readPage("${zip.absolutePath}!/AndCode-1.2.1/app/src/main/java/dev/andcode/workbench/MainActivity.kt",1,10,1,4000)
  assertTrue(main.toolText(),main.toolText().contains("class MainActivity"))
  val matches=GlobalFileAccess.grepPath(zip.absolutePath,"include(",false,10)
  assertTrue(matches,matches.contains("include("))
  assertTrue(matches,matches.contains("settings.gradle.kts"))
 }

 @Test fun readsThePreviouslyReportedPhoneDeliveryArchiveInPlaceWhenMounted()=runBlocking {
  val zip=File("/storage/emulated/0/.Rikka/AndCode").listFiles()?.filter{it.name.matches(Regex("""AndCode-[0-9.]+-source\.zip"""))}?.maxByOrNull{it.lastModified()}
  org.junit.Assume.assumeNotNull(zip)
  requireNotNull(zip)
  val release=zip.name.removePrefix("AndCode-").removeSuffix("-source.zip")
  org.junit.Assume.assumeTrue("未挂载交付目录",zip.isFile)
  val prefix=java.util.zip.ZipFile(zip).use { z -> if(z.getEntry("settings.gradle.kts")!=null) "" else "AndCode/" }
  val root="${zip.path}!/$prefix"
  val version=GlobalFileAccess.readPage(root+"app/build.gradle.kts",1,60,1,6000).text
  assertTrue(version,version.contains("versionCode = ") && version.contains("versionName = \"$release\""))
  val hits=GlobalFileAccess.grepPath(root+"app/src/main/**/*.kt","class MainActivity",true,8)
  assertTrue(hits,hits.contains("MainActivity.kt:"))
  val gradle=GlobalFileAccess.readPage(root+"settings.gradle.kts",1,20,1,4000).toolText()
  assertTrue(gradle,gradle.contains("rootProject.name"))
  val modules=GlobalFileAccess.listDirectory(root)
  assertTrue(modules,modules.contains("app"));assertTrue(modules,modules.contains("core"))
  assertTrue(GlobalFileAccess.listDirectory(root+"./").contains("settings.gradle.kts"))
  assertTrue(runCatching{GlobalFileAccess.listDirectory(root+"../")}.isFailure)
  val entry=GlobalFileAccess.readPage(root+"app/src/main/java/dev/andcode/workbench/MainActivity.kt",1,20,1,4000).toolText()
  assertTrue(entry,entry.contains("class MainActivity"))
 }

 @Test fun selectedZipCanBePreviewedListedResumedAndRevoked()=runBlocking {
  val file=archive();val w=Workspace(temp.newFolder());var allowed=true
  val lib=DeviceLibrary({allowed}){listOf(DeviceVolume("primary","手机",file.parentFile))}
  val id=DeviceRef("primary",file.name).key
  val b=ReferenceBundle.read(w,listOf(id),lib,false)
  assertTrue(b.forRequest(w,listOf(id)).contains("$id!/"))
  val rootListing=b.phoneList("$id!/",null,10,0)
  assertTrue(rootListing,rootListing.contains("$id!/AndCode-1.2.1"))
  assertFalse(rootListing,rootListing.contains(file.path))
  val resumed=ReferenceBundle.read(w,emptyList(),lib,false,inheritedPhoneKeys=listOf(id))
  val member="$id!/AndCode-1.2.1/app/build.gradle.kts"
  assertTrue(resumed.phonePage(member,2,1,1).text.contains("versionName"))
  val grepHit=resumed.phoneGrep("versionCode",id,true,3)
  assertTrue(grepHit,grepHit.contains("$id!/AndCode-1.2.1/app/build.gradle.kts"))
  assertFalse(grepHit,grepHit.contains(file.path))
  allowed=false
  assertThrows(IllegalArgumentException::class.java){runBlocking{resumed.phonePage(member,1,1,1)}}
  Unit
 }

 @Test fun implicitCoreAndWildcardsWorkForGlobalAndInheritedArchives():Unit=runBlocking {
  val file=temp.newFile("source.zip")
  ZipOutputStream(file.outputStream()).use { zip ->
   for(name in listOf("Root.kt","core/build.gradle.kts","core/src/F.kt","app/src/A.kt")) {
    zip.putNextEntry(ZipEntry(name));zip.write("sample".toByteArray());zip.closeEntry()
   }
  }
  val root="${file.path}!/"
  assertTrue(GlobalFileAccess.listDirectory(root+"core").contains("build.gradle.kts"))
  val page=GlobalFileAccess.listDirectory(root+"**",1,0)
  assertTrue(page,page.contains("\"next_offset\":1"))
  assertTrue(GlobalFileAccess.listDirectory(root+"core/**/*.kt").contains("F.kt"))
  val rootOnlyGlob=GlobalFileAccess.globPath(root+"*.kt",10,0)
  assertTrue(rootOnlyGlob,rootOnlyGlob.contains("Root.kt") && !rootOnlyGlob.contains("F.kt"))
  val rootOnlyGrep=GlobalFileAccess.grepPath(root+"*.kt","sample",true,10)
  assertTrue(rootOnlyGrep,rootOnlyGrep.contains("Root.kt") && !rootOnlyGrep.contains("F.kt"))
  assertFalse(GlobalFileAccess.grepPath(root+"core","sample",true,10).contains("A.kt"))
  val failure=runCatching { GlobalFileAccess.readPage(root+"core",1,5,1,1000) }.exceptionOrNull()
  assertTrue(failure?.message.orEmpty().contains("list_files"))
  val id=DeviceRef("primary",file.name).key;var permitted=true
  val reader=DeviceLibrary({permitted}) { listOf(DeviceVolume("primary","手机",file.parentFile)) }
  val bundle=ReferenceBundle.read(Workspace(temp.newFolder()),emptyList(),reader,true,inheritedPhoneKeys=listOf(id))
  val phoneGlob=bundle.phoneList(".","$id!/core/**/*.kt",10,0)
  assertTrue(phoneGlob,phoneGlob.contains("$id!/core/src/F.kt"))
  assertFalse(phoneGlob,phoneGlob.contains(file.path))
  assertTrue(bundle.phonePage("$id!/core/src/F.kt",1,5,1).text.contains("sample"))
  val phoneGrepDirect=bundle.phoneGrep("sample","$id!/core",true,10)
  assertTrue(phoneGrepDirect,phoneGrepDirect.contains("$id!/core/src/F.kt") && !phoneGrepDirect.contains(file.path))
  val phoneGrepWildcard=bundle.phoneGrep("sample","/@device/primary/*.zip",true,10)
  assertTrue(phoneGrepWildcard,phoneGrepWildcard.contains("$id!/core/src/F.kt") && !phoneGrepWildcard.contains(file.path))
  assertTrue(runCatching { bundle.phoneList(".","$id!/../**",10,0) }.isFailure)
  assertTrue(runCatching { bundle.phoneList(".","/@device/primary/other.zip!/**",10,0) }.isFailure)
  permitted=false
  assertTrue(runCatching { bundle.phoneList(".","$id!/**",10,0) }.isFailure)
  assertTrue(runCatching { bundle.phonePage("$id!/core/src/F.kt",1,5,1) }.isFailure)
 }

 @Test fun givesSpecificErrorsForMissingMemberAndArchiveRootRead()=runBlocking {
  val zip=archive()
  val missing=runCatching{GlobalFileAccess.readPage("${zip.absolutePath}!/missing.txt",1,10,1,1000)}.exceptionOrNull()
  assertTrue(missing?.message.orEmpty(),missing?.message.orEmpty().contains("归档内文件不存在"))
  val root=runCatching{GlobalFileAccess.readPage("${zip.absolutePath}!/",1,10,1,1000)}.exceptionOrNull()
  assertTrue(root?.message.orEmpty(),root?.message.orEmpty().contains("归档根目录"))
 }
}
