package dev.andcode.core

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

class StreamingWorkspaceTest {
 @get:Rule val temp=TemporaryFolder()
 private fun large(w:Workspace,name:String="large.log",lines:Int=9000) {
  w.resolve(name).bufferedWriter().use{out->repeat(lines){out.append("row-$it ").append("x".repeat(1000)).append('\n')};out.append("NEEDLE-END\n")}
 }
 @Test fun grepAndPagingReachPastFiveMiB():Unit=runBlocking {
  val w=Workspace(temp.newFolder());large(w)
  assertTrue(w.resolve("large.log").length()>8L*1024*1024)
  val grep=w.grep("needle-end");assertTrue(grep,grep.contains("large.log:9001:1: NEEDLE-END"));assertFalse(grep.contains("跳过"))
  val page=w.readPage("large.log",9000,2);assertTrue(page.text.contains("9001: NEEDLE-END"));assertFalse(page.hasMore)
 }
 @Test fun giantSingleLineSearchFindsTailWithoutAllocatingWholeLine():Unit=runBlocking {
  val w=Workspace(temp.newFolder());val f=w.resolve("giant.json");f.outputStream().use{out->val block=ByteArray(8192){'a'.code.toByte()};repeat(1100){out.write(block)};out.write("needle-at-very-end".toByteArray())}
  val result=w.grep("needle-at-very-end",maxMatches=1)
  assertTrue(result,result.contains("needle-at-very-end"));assertTrue(result.length<2000)
 }
 @Test fun giantLinesCanBeReadWithColumnContinuation():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("line.txt","abc".repeat(10000)+"tail")
  val first=w.readPage("line.txt",maxChars=1000);assertTrue(first.hasMore);assertEquals(1,first.nextLine);assertTrue(first.nextColumn>900)
  val second=w.readPage("line.txt",first.nextLine,160,first.nextColumn,1000);assertTrue(second.text.startsWith("1:${first.nextColumn}: "));assertTrue(second.hasMore)
  val end=w.readPage("line.txt",1,160,30001,1000);assertTrue(end.text.endsWith("tail"));assertFalse(end.hasMore)
 }
 @Test fun pageBoundaryPreservesSurrogatePairs():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("paper.txt","x".repeat(496)+"🧪实验")
  val first=w.readPage("paper.txt",maxChars=500)
  assertTrue(first.hasMore);assertFalse(first.text.last().isHighSurrogate())
  assertEquals("1:497: 🧪实验",w.readPage("paper.txt",first.nextLine,160,first.nextColumn).text)
 }
 @Test fun ordinaryPageContinuationDoesNotLoseLines():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("f",(1..10).joinToString("\n"){"content-$it"})
  val first=w.readPage("f",maxLines=3);assertEquals(4,first.nextLine);assertEquals(1,first.nextColumn);assertTrue(first.hasMore)
  val next=w.readPage("f",first.nextLine,3,first.nextColumn);assertTrue(next.text.startsWith("4: content-4"));assertFalse(first.text.contains("content-4"))
 }
 @Test fun grepHasBoundedOutputAndExplicitContinuationAdvice():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("f",(1..200).joinToString("\n"){"needle $it"})
  val result=w.grep("needle",maxMatches=2);assertTrue(result.contains("f:1:1:"));assertTrue(result.contains("f:2:1:"));assertFalse(result.contains("f:3:1:"));assertTrue(result.contains("结果预算"))
 }
 @Test fun binaryFilesAreReportedRatherThanPretendingNoMatches():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.writeFileBytes("binary.bin",byteArrayOf(0,1,2));val result=w.grep("x");assertTrue(result.contains("跳过 1"));assertThrows(IllegalArgumentException::class.java){runBlocking{w.readPage("binary.bin")}}
 }
 @Test fun pathsAndUtf8ValidationStillApplyToStreamingReads():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.resolve("invalid.txt").writeBytes(byteArrayOf(-1,-2))
  assertThrows(IllegalArgumentException::class.java){runBlocking{w.readPage("../escape")}};assertThrows(IllegalArgumentException::class.java){runBlocking{w.readPage(".env")}}
  assertTrue(w.grep("needle").contains("跳过 1"))
 }
 @Test fun globSearchAlsoHandlesFilesOverTheOldImportCeiling():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.resolve("src").mkdir();large(w,"src/Main.kt")
  assertEquals(listOf("src/Main.kt"),w.glob("**/*.kt"));assertTrue(w.grep("NEEDLE-END","**/*.kt",true).contains("src/Main.kt"));assertEquals("未找到匹配文本",w.grep("needle-end","**/*.kt",true))
 }
 @Test fun streamedImportExportPreserveAFileLargerThanTwentyMiB():Unit=runBlocking {
  val w=Workspace(temp.newFolder());var left=25L*1024*1024;var copied=0L
  val input=object:InputStream(){override fun read():Int=if(left-- >0)42 else -1;override fun read(b:ByteArray,off:Int,len:Int):Int{if(left<=0)return -1;val n=minOf(left,len.toLong()).toInt();b.fill(42,off,off+n);left-=n;return n}}
  input.use{w.copyFrom("asset.bin",it){n->copied+=n}}
  assertEquals(25L*1024*1024,copied);assertEquals(copied,w.resolve("asset.bin").length())
  var exported=0L;w.copyTo("asset.bin",object:OutputStream(){override fun write(b:Int){assertEquals(42,b);exported++};override fun write(b:ByteArray,off:Int,len:Int){for(i in off until off+len)assertEquals(42,b[i].toInt());exported+=len}})
  assertEquals(copied,exported)
 }
 @Test fun cancellationDoesNotLeavePartiallyImportedFiles():Unit=runBlocking {
  val w=Workspace(temp.newFolder());val input=object:InputStream(){override fun read()=42;override fun read(b:ByteArray,off:Int,len:Int):Int{b.fill(42,off,off+len);return len}}
  val job=launch(Dispatchers.Default){w.copyFrom("cancelled.bin",input)};delay(10);job.cancelAndJoin()
  assertFalse(w.resolve("cancelled.bin").exists());assertTrue(w.root.listFiles().orEmpty().none{it.name.startsWith(".import-")})
 }
 @Test fun streamingReadCanBeCancelledBeforeScanningAnEntireFile():Unit=runBlocking {
  val w=Workspace(temp.newFolder());large(w)
  val job=launch(Dispatchers.Default){while(true)w.grep("absent")};delay(10);withTimeout(5000){job.cancelAndJoin()};assertTrue(job.isCancelled)
 }
 @Test fun editableSnapshotBudgetDoesNotBlockReadingTheSameFile():Unit=runBlocking {
  val w=Workspace(temp.newFolder());large(w)
  assertThrows(IllegalArgumentException::class.java){w.snapshot("large.log")};assertTrue(w.readPage("large.log",9001,1).text.contains("NEEDLE-END"))
 }
}
