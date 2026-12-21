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
  assertTrue("Expected deduplicated read count '读取 2 次', got: ${activity.summary}", activity.summary.contains("读取 2 次"))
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
