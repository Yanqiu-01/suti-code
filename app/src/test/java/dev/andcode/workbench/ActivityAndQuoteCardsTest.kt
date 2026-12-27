package dev.andcode.workbench

import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class ActivityAndQuoteCardsTest {
 private fun event(id: String, kind: String, title: String, detail: String = "", status: String = "COMPLETED") =
  Rows.Event().apply {
   this.id = id
   this.taskId = "t1"
   this.kind = kind
   this.title = title
   this.detail = detail
   this.status = status
  }

 @Test
 fun sameFileReadStepsCollapseIntoOneRowAndOneSummaryCount() {
  val steps = listOf(
   event("r1", "read_file", "读取文件 · app/Main.kt", "part 1"),
   event("r2", "read_file", "读取文件 · app/Main.kt", "part 2"),
   event("g1", "grep", "搜索代码 · foo", "hit"),
   event("r3", "read_file", "读取文件 · app/Main.kt", "part 3"),
   event("r4", "read_file", "读取文件 · core/Api.kt", "api"),
  )
  val collapsed = collapsedToolSteps(steps)
  assertEquals(3, collapsed.size)
  assertEquals("读取文件 · app/Main.kt", collapsed[0].title)
  assertTrue(collapsed[0].detail.contains("part 1"))
  assertTrue(collapsed[0].detail.contains("part 2"))
  assertTrue(collapsed[0].detail.contains("part 3"))
  assertEquals("搜索代码 · foo", collapsed[1].title)
  assertEquals("读取文件 · core/Api.kt", collapsed[2].title)

  val activity = TranscriptItem.Activity(steps = steps, closed = true)
  assertTrue(activity.summary.contains("读取 2 个文件"))
 }

 @Test
 fun consecutiveSearchAndGenerationCallsCollapseWithoutCrossingOtherTools() {
   val searchA=event("search-a","web_search","网页搜索 A","A 结果").apply{detailLoaded=false;detailBytes=12}
   val searchB=event("search-b","web_search","网页搜索 B","B 结果").apply{detailLoaded=false;detailBytes=12}
   val read=event("read","read_file","读取文件 · src/Main.kt","源码")
   val searchC=event("search-c","web_search","网页搜索 C","C 结果")
   val searchD=event("search-d","web_search","网页搜索 D","D 结果")
   val imageA=event("image-a","generate_image","生成图片 A","A 图片")
   val imageB=event("image-b","generate_image","生成图片 B","B 图片")
   imageB.status="RUNNING"
   val collapsed=toolRows(listOf(searchA,searchB,read,searchC,searchD,imageA,imageB))
   assertEquals(listOf("网页搜索 · 2 次","读取文件 · src/Main.kt","网页搜索 · 2 次","生成图片 · 2 次"),collapsed.map{it.title})
   assertEquals(listOf(searchA,searchB),collapsed[0].members)
   assertTrue(collapsed[0].members.none { it.detailLoaded })
   assertEquals(listOf(imageA,imageB),collapsed[3].members)
   assertEquals("RUNNING",collapsed[3].members.last().status)
  }

  @Test
  fun consecutiveDifferentFileReadsAlsoCollapseForActivityDisplay() {
   val steps=listOf(
    event("read-a","read_file","读取文件 · src/A.kt","A 源码"),
    event("read-b","read_file","读取文件 · src/B.kt","B 源码"),
   )
   val collapsed=toolRows(steps).single()
   assertEquals("读取 2 个文件",collapsed.title)
   assertEquals(steps,collapsed.members)
  }

  @Test fun hiddenReadPageStillSeparatesSearchesAndKeepsEveryDetailId(){
   val steps=listOf(
    event("a","read_file","读取文件 · A").apply{detailLoaded=false;mergedIds=listOf("a","aa")},
    event("b","read_file","读取文件 · B"),event("s1","grep","搜索 1"),
    event("a2","read_file","读取文件 · A").apply{detailLoaded=false},event("s2","grep","搜索 2"),
    event("p1","propose_patch","补丁 1"),event("p2","propose_patches","补丁 2",status="FAILED"))
   val rows=toolRows(steps)
   assertEquals(listOf("读取 2 个文件","搜索 1","搜索 2","生成补丁 · 2 次"),rows.map{it.title})
   assertEquals(listOf("a","aa","a2"), rows.first().first.mergedIds)
   assertEquals("FAILED",rows.last().members.last().status)
  }

  @Test
  fun multipleQuoteEntriesFormatAndParseBackToPersistentCards() {
  val entries = listOf(
   QuoteEntry(id = "q1", text = "第一段原文\n第二行", feedback = "这条要改"),
   QuoteEntry(id = "q2", text = "第二段原文", feedback = "另一条批注"),
   QuoteEntry(id = "q3", text = "第三段纯引用", feedback = ""),
  )
  val formatted = quotedMessageBody(entries, "总说明")
  val parsed = parseQuotedUserMessage(formatted)
  assertEquals(3, parsed.quotes.size)
  assertEquals("第一段原文\n第二行", parsed.quotes[0].text)
  assertEquals("这条要改", parsed.quotes[0].feedback)
  assertEquals("第二段原文", parsed.quotes[1].text)
  assertEquals("另一条批注", parsed.quotes[1].feedback)
  assertEquals("第三段纯引用", parsed.quotes[2].text)
  assertEquals("", parsed.quotes[2].feedback)
  assertEquals("总说明", parsed.body)
 }

 @Test
 fun plainUserMessageStaysPlainTextWithoutQuoteCards() {
  val parsed = parseQuotedUserMessage("直接问一个普通问题\n不要拆成卡片")
  assertTrue(parsed.quotes.isEmpty())
  assertEquals("直接问一个普通问题\n不要拆成卡片", parsed.body)
 }
}
