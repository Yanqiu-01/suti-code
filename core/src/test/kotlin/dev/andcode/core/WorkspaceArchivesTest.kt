package dev.andcode.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WorkspaceArchivesTest {
 @get:Rule val temp=TemporaryFolder()
 private fun archive(file:File,entries:Map<String,String>) {ZipOutputStream(file.outputStream()).use{zip->entries.forEach{(name,text)->zip.putNextEntry(ZipEntry(name));zip.write(text.toByteArray());zip.closeEntry()}}}
 @Test fun physicalZipAttachmentShowsSafeIndexAndMembersRemainReadable():Unit=runBlocking {
  val root=temp.newFolder();val w=Workspace(root);val path="资料/样品.ZIP"
  val file=File(root,path);file.parentFile.mkdirs()
  archive(file, linkedMapOf("src/中文.txt" to "只在成员内", ".env" to "private", "../bad" to "hidden", "readme" to "hello"))
  val refs=listOf(path);val text=ReferenceBundle.read(w,refs).forRequest(w,refs)
  assertTrue(text.contains("@archives/$path!/"));assertTrue(text.contains("src/"));assertTrue(text.contains("readme"))
  assertFalse(text.contains(".env")||text.contains("bad")||text.contains("只在成员内"));assertFalse(File(root,"@archives").exists())
  val member="@archives/$path!/src/中文.txt"
  assertTrue(ReferenceBundle.read(w,listOf(member)).forRequest(w,listOf(member)).contains("只在成员内"))
 }
 @Test fun brokenArchiveAndMalformedUtf8HaveActionableErrors():Unit=runBlocking {
  val w=Workspace(temp.newFolder())
  for(path in listOf("bad.zip","bad.dat")){
   w.writeFileBytes(path,byteArrayOf(0xc3.toByte(),0x28))
   val error=runCatching{ReferenceBundle.read(w,listOf(path))}.exceptionOrNull()!!.message!!
   assertTrue(error.contains(path));assertFalse(error.contains("input length",true));assertTrue(error.contains(if(path.endsWith("zip"))"ZIP" else "UTF-8"))
  }
 }
 @Test fun zipSourcesCanBeBrowsedAndReadWithoutExtractingWholeArchive():Unit=runBlocking {
  val root=temp.newFolder();archive(File(root,"project.zip"),linkedMapOf("src/" to "","src/Main.kt" to "package app\nval answer = 42\n","README.md" to "read me"))
  val workspace=Workspace(root)
  assertEquals(setOf("project.zip","@archives/project.zip!/README.md","@archives/project.zip!/src/Main.kt"),workspace.list().toSet())
  assertEquals(listOf("@archives/project.zip!"),workspace.directoryListing("@archives").entries.map{it.path})
  assertEquals(setOf("@archives/project.zip!/README.md","@archives/project.zip!/src/Main.kt"),workspace.listing("@archives/project.zip!").paths.toSet())
  val sourceDir=workspace.listing("@archives/project.zip!/src")
  assertEquals(listOf("@archives/project.zip!/src/Main.kt"),sourceDir.paths)
  assertTrue(workspace.readPage("@archives/project.zip!/src/Main.kt").text.contains("answer = 42"))
  assertTrue(workspace.grep("answer","@archives/**/*.kt").contains("project.zip!/src/Main.kt"))
  assertTrue(File(root,"project.zip").isFile)
 }
 @Test fun unsafeAndCredentialEntriesAreNeverExposed():Unit=runBlocking {
  val root=temp.newFolder();archive(File(root,"untrusted.zip"),linkedMapOf("../escape.kt" to "escape",".env" to "secret","safe/Main.kt" to "ok"))
  val workspace=Workspace(root)
  assertEquals(setOf("untrusted.zip","@archives/untrusted.zip!/safe/Main.kt"),workspace.list().toSet())
  assertEquals(listOf("@archives/untrusted.zip!"),workspace.directoryListing("@archives").entries.map{it.path})
  assertEquals(listOf("@archives/untrusted.zip!/safe/Main.kt"),workspace.listing("@archives/untrusted.zip!/safe").paths)
  assertFalse(workspace.grep("escape").contains("escape.kt"))
  assertFalse(workspace.grep("secret").contains("secret"))
 }
 @Test fun archivesInsideWorkspaceSubdirectoriesAreDiscoverableAndReadable():Unit=runBlocking {
  val root=temp.newFolder();val folder=File(root,"AndCode").apply{mkdirs()};archive(File(folder,"AndCode-source.zip"),linkedMapOf("app/src/Main.kt" to "package dev.andcode\nfun main() = 42\n"))
  val workspace=Workspace(root)
  assertEquals(listOf("@archives/AndCode"),workspace.directoryListing("@archives").entries.map{it.path})
  assertEquals(listOf("@archives/AndCode/AndCode-source.zip!"),workspace.directoryListing("@archives/AndCode").entries.map{it.path})
  assertEquals(listOf("@archives/AndCode/AndCode-source.zip!/app"),workspace.directoryListing("@archives/AndCode/AndCode-source.zip!").entries.map{it.path})
  assertTrue(workspace.readPage("@archives/AndCode/AndCode-source.zip!/app/src/Main.kt").text.contains("fun main()"))
  assertTrue(workspace.grep("andcode","@archives/**/*.kt").contains("AndCode-source.zip!/app/src/Main.kt"))
 }
 @Test fun nestedArchiveTraversalIsRejected():Unit=runBlocking {
  val root=temp.newFolder();archive(File(root,"bad.zip"),linkedMapOf("safe/../../secret.kt" to "secret","/absolute.kt" to "absolute","safe.kt" to "ok"))
  val workspace=Workspace(root);assertEquals(setOf("bad.zip","@archives/bad.zip!/safe.kt"),workspace.list().toSet());assertEquals(listOf("@archives/bad.zip!"),workspace.directoryListing("@archives").entries.map{it.path})
  assertEquals(listOf("@archives/bad.zip!/safe.kt"),workspace.listing("@archives/bad.zip!").paths)
 }
}
