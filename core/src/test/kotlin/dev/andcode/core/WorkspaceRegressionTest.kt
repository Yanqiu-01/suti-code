package dev.andcode.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream

class WorkspaceRegressionTest {
 @get:Rule val temp=TemporaryFolder()
 @Test fun importPreservesBinaryAssetsButAiTextReadRejectsThem():Unit=runBlocking{
  val w=Workspace(temp.newFolder());val bytes=byteArrayOf(-119,80,78,71,0,1,2,3)
  w.writeFileBytes("assets/image.png",bytes);assertArrayEquals(bytes,w.readFileBytes("assets/image.png"));assertTrue(w.list().contains("assets/image.png"));assertThrows(IllegalArgumentException::class.java){w.read("assets/image.png")}
 }
 @Test fun streamReadDoesNotExceedBound(){val bytes=ByteArray(1000){42};assertEquals(80,ByteArrayInputStream(bytes).readBytesLimited(80).size);assertEquals(1000,ByteArrayInputStream(bytes).readBytesLimited(2000).size)}
 @Test fun assetsCannotBypassPathSecurity(){val w=Workspace(temp.newFolder());assertThrows(IllegalArgumentException::class.java){w.writeFileBytes("../escape",byteArrayOf(1))};assertThrows(IllegalArgumentException::class.java){w.writeFileBytes(".env",byteArrayOf(1))}}
 @Test fun lineDiffIncludesUnchangedContextAndCompleteModifiedLines(){val diff=diffPreview("fun main() {\n println(\"old\")\n}\n","fun main() {\n println(\"new\")\n}\n");assertTrue(diff.contains('-' to " println(\"old\")"));assertTrue(diff.contains('+' to " println(\"new\")"));assertTrue(diff.contains(' ' to "fun main() {"));assertTrue(diff.first().second.startsWith("@@"))}
 @Test fun globMatchesBasenamesRecursivePathsAndQuestionMarks():Unit=runBlocking{
  val w=Workspace(temp.newFolder());w.write("Main.kt","a");w.write("src/Main.kt","b");w.write("src/ui/View.kt","c");w.write("README.md","d")
  assertEquals(setOf("Main.kt","src/Main.kt","src/ui/View.kt"),w.glob("*.kt").toSet())
  assertEquals(setOf("Main.kt","src/Main.kt","src/ui/View.kt"),w.glob("**/*.kt").toSet())
  assertEquals(listOf("src/ui/View.kt"),w.glob("src/?i*/View.kt"))
  assertThrows(IllegalArgumentException::class.java){runBlocking{w.glob("../**/*")}};assertThrows(IllegalArgumentException::class.java){runBlocking{w.glob("**/.env")}}
 }
 @Test fun grepSearchesFilesLargerThanEditorReadLimit():Unit=runBlocking{
  val w=Workspace(temp.newFolder());val file=buildString{repeat(540){append("ordinary line ").append(it).append('x'.toString().repeat(1000)).append('\n')};append("needle-at-end\n")}
  assertTrue(file.toByteArray().size>512*1024);w.writeFileBytes("large.gradle.kts",file.toByteArray())
  assertTrue(w.read("large.gradle.kts").contains("needle-at-end"))
  assertTrue(w.readPage("large.gradle.kts",541,1).text.contains("needle-at-end"))
  assertTrue(w.grep("needle-at-end",pathPattern="**/*.kts").contains("large.gradle.kts:541"))
 }
 @Test fun longSeparatedChangesKeepUnrelatedUserEdits(){val before=(1..100).joinToString("\n"){"line-$it"}+"\n";val after=before.replace("line-10\n","AI-10\n").replace("line-90\n","AI-90\n");val manual=after.replace("line-50\n","user-50\n");assertEquals(before.replace("line-50\n","user-50\n"),ThreeWayUndo.revert(before,after,manual))}
 @Test fun veryLargeDiffUsesBoundedExactSpanFallback(){val before=(1..1200).joinToString("\n"){"line-$it"};val after=before.replace("line-700\n","edited-700\n");assertTrue(diffPreview(before,after).any{it.first=='+'});assertTrue(diffPreview(before,after).size<20)}
 @Test fun replacementMatchesMustBeUniqueEvenWhenOccurrencesOverlap(){val w=Workspace(temp.newFolder());w.write("f","aaaa");assertThrows(IllegalArgumentException::class.java){Patches.propose(w,"f","aa","b")}}
 @Test fun unicodeAndCrlfArePreservedByAtomicWrites(){val w=Workspace(temp.newFolder());val original="第一行\r\n第二行😀\r\n";w.write("中文.txt",original);assertEquals(original,w.read("中文.txt"));val p=Patches.propose(w,"中文.txt","第二行","更新行");w.write(p.path,Patches.checkApply(w,p));assertEquals("第一行\r\n更新行😀\r\n",w.read(p.path))}
}
