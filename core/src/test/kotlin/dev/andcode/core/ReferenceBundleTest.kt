package dev.andcode.core

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class ReferenceBundleTest {
 @get:Rule val temp=TemporaryFolder()
 @Test fun duplicateNamesRetainDistinctProjectPathsAndSelectionsAreExact():Unit=runBlocking{val w=Workspace(temp.newFolder());w.write("src/Main.kt","alpha");w.write("tests/Main.kt","bravo");w.write("private.txt","not selected");val refs=listOf("tests/Main.kt","src/Main.kt","src/Main.kt");val text=ReferenceBundle.read(w,refs).forRequest(w,refs);assertTrue(text.indexOf("bravo")<text.indexOf("alpha"));assertTrue(text.contains("tests/Main.kt"));assertFalse(text.contains("not selected"));assertEquals(2,Regex("引用文件").findAll(text).count())}
 @Test fun readingFileHappensOnlyOnceForPreparedSend():Unit=runBlocking{val w=Workspace(temp.newFolder());w.write("f","message when sent");val r=ReferenceBundle.read(w,listOf("f"));w.write("f","later edit");assertTrue(r.forRequest(w,listOf("f")).contains("message when sent"));assertFalse(r.forRequest(w,listOf("f")).contains("later edit"))}
 @Test fun sampleIsBoundToTheWorkspaceAndExactReferences():Unit=runBlocking{val w=Workspace(temp.newFolder());w.write("f","a");val r=ReferenceBundle.read(w,listOf("f"));assertThrows(IllegalArgumentException::class.java){r.forRequest(Workspace(temp.newFolder()),listOf("f"))};assertThrows(IllegalArgumentException::class.java){r.forRequest(w,listOf("other"))}}
 @Test fun manyReferencesRetainEverySelection():Unit=runBlocking{
  val w=Workspace(temp.newFolder());val paths=(1..25).map{"$it.kt"};paths.forEach{w.write(it,"x".repeat(8000))}
  val text=ReferenceBundle.read(w,paths).forRequest(w,paths);assertTrue(text.length>160000);assertTrue(paths.all{it in text})
 }
 @Test fun missingBinaryCredentialsAndSymlinksAreRejectedWithPath():Unit=runBlocking{val w=Workspace(temp.newFolder());File(w.root,"image.png").writeBytes(byteArrayOf(0,1,2));File(w.root,".env").writeText("SECRET");Files.createSymbolicLink(File(w.root,"link").toPath(),temp.newFile().toPath());for(path in listOf("gone.kt","image.png",".env","link","../outside")){try{ReferenceBundle.read(w,listOf(path));fail(path)}catch(e:IllegalArgumentException){assertTrue(e.message!!.contains(path));assertFalse(e.message!!.contains("SECRET"))}}}
 @Test fun largeFilesContributeOnlyFirstPage():Unit=runBlocking{val w=Workspace(temp.newFolder());File(w.root,"huge").bufferedWriter().use{out->repeat(120000){out.write("a".repeat(72)+"\n")};out.write("END_OF_HUGE_FILE")};val text=ReferenceBundle.read(w,listOf("huge")).forRequest(w,listOf("huge"));assertTrue(text.length<12500);assertTrue(text.contains("后续内容"));assertFalse(text.contains("END_OF_HUGE_FILE"))}
}
