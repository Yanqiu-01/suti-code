package dev.andcode.core

import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class FileRelevanceTest {
 @get:Rule val temp=TemporaryFolder()
 @Test fun exactFilenameAndExactStemWinOverPrefixAndDirectoryOnlyHits():Unit=runBlocking {
  val files=listOf("notes/Main-notes.md","Main.kt/guide.txt","src/Main.kt","src/MainView.kt")
  assertEquals("src/Main.kt",FileRelevance.project(files,"Main.kt").first().path);assertEquals("src/Main.kt",FileRelevance.project(files,"Main").first().path)
 }
 @Test fun pathFragmentsCaseAndMultiWordSearchAreDeterministic():Unit=runBlocking {
  val files=listOf("tests/Main.kt","src/Main.kt","src/UI/ColorTheme.kt")
  assertEquals(listOf("tests/Main.kt"),FileRelevance.project(files,"TESTS/Main").map{it.path});assertEquals("src/UI/ColorTheme.kt",FileRelevance.project(files,"ui theme").single().path)
 }
 @Test fun currentFileOnlyWinsWithinItsMatchClass():Unit=runBlocking {
  val files=listOf("src/Main.kt","tests/Main.kt","docs/ExplainMain.kt")
  assertEquals("tests/Main.kt",FileRelevance.project(files,"Main.kt","tests/Main.kt").first().path);assertEquals("src/Main.kt",FileRelevance.project(files,"Main.kt","docs/ExplainMain.kt").first().path)
 }
 @Test fun sourcePathsBeatBackupsWithDuplicateNames():Unit=runBlocking {
  val files=listOf("backup/Main.kt","Download/Main.kt","app/src/main/Main.kt")
  assertEquals(listOf("app/src/main/Main.kt","Download/Main.kt","backup/Main.kt"),FileRelevance.project(files,"Main.kt").map{it.path})
 }
 @Test fun noQueryPrioritizesProjectMarkersThenSourceFiles():Unit=runBlocking {
  assertEquals(listOf("settings.gradle.kts","src/Main.kt","todo.txt"),FileRelevance.project(listOf("todo.txt","src/Main.kt","settings.gradle.kts"),"").map{it.path})
 }
 @Test fun unicodeFilenamesAndNoMatchStayExact():Unit=runBlocking {assertEquals("src/主界面.kt",FileRelevance.project(listOf("docs/记录.txt","src/主界面.kt"),"主界面").single().path);assertTrue(FileRelevance.project(listOf("foo"),"bar").isEmpty())}
 @Test fun filenameToolReturnsRankedStructuredPages():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("cache/Main.kt","cache");w.write("src/Main.kt","source");w.write("docs/Other.txt","other")
  val a=kotlinx.serialization.json.Json.parseToJsonElement(w.findFiles("Main",0,1)).toString();assertTrue(a.contains("src/Main.kt"));assertFalse(a.contains("cache/Main.kt"));assertTrue(a.contains("next_offset"));assertTrue(w.findFiles("Main",1,1).contains("cache/Main.kt"))
 }
 @Test fun structuredCodeHitsHavePathsLinesColumnsAndLimitedPerFile():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("cache/debug.log",(1..100).joinToString("\n"){"needle"});w.write("src/A.kt","head\nval needle = 1\n");w.write("src/B.kt","needle");w.writeFileBytes("x.bin",byteArrayOf(0,1))
  val r=w.codeResults("needle");assertEquals("src/A.kt",r.hits.first().path);assertEquals(2,r.hits.first().line);assertEquals(5,r.hits.first().column);assertEquals(4,r.hits.count{it.path=="cache/debug.log"});assertEquals(1,r.skipped)
 }
 @Test fun codeHitIsNotLostWhenOnlyPartOfABinaryFileWasScanned():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("src/A.kt","needle\n");w.writeFileBytes("bad.bin","needle\n\u0000".toByteArray());val r=w.codeResults("needle");assertEquals(listOf("src/A.kt"),r.hits.map{it.path});assertEquals(1,r.skipped)
 }
 @Test fun codeSearchPrioritizesSourcesBeforeLargeGeneratedLogs():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.write("cache/a.log",(1..100).joinToString("\n"){"needle"});w.write("src/Actual.kt","needle");assertTrue(w.grep("needle",maxMatches=1).startsWith("src/Actual.kt:"))
 }
 @Test fun scopedContentUsesLiteralFolderAndKeepsRootSearchAvailable():Unit=runBlocking {
  val w=Workspace(temp.newFolder())
  w.write("数据[1]/nested/a.txt","needle")
  w.write("数据[1]-old/a.txt","needle")
  w.write("b.txt","needle")
  assertEquals(listOf("数据[1]/nested/a.txt"),w.codeResults("needle",directory="数据[1]").hits.map{it.path})
  assertEquals(3,w.codeResults("needle").hits.size)
 }
}
