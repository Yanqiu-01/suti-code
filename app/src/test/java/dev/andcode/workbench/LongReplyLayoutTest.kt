package dev.andcode.workbench

import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class LongReplyLayoutTest {
  private fun reply(body: String, state: String = "COMPLETED") = TranscriptItem.Reply(
    Rows.Event().apply { id = "big"; kind = "assistant"; detail = body; status = state }
  )
  private fun user(idValue: String) = TranscriptItem.User(
    Rows.Event().apply { id = idValue; kind = "user"; detail = idValue }
  )

  @Test fun thousandsOfBlocksAreBoundedWithoutDroppingText() {
    val input = "头\n\n" + "- abc\n".repeat(4000) + "\n尾"
    val sections = markdownSections(input)
    assertTrue(needsLazyReply(input))
    assertTrue(needsLazyReply("x\n".repeat(100)))
    assertFalse(needsLazyReply("简短回复"))
    assertTrue(sections.size > 100)
    assertTrue(sections.all { it.blocks.size <= 26 })
    val blocks = sections.flatMap { it.blocks }
    assertEquals(4000, blocks.filterIsInstance<MarkdownBlock.ListItem>().size)
    assertEquals("头", (blocks.first() as MarkdownBlock.Paragraph).text)
    assertEquals("尾", (blocks.last() as MarkdownBlock.Paragraph).text)
  }

  @Test fun tableSlicesKeepOneHeaderAndAllRowsWithoutMergingTables() {
    val table = "| A | B |\n|---|---|\n" + (1..135).joinToString("\n") { "| $it | 示例 |" }
    val sections = markdownSections("$table\n\n$table")
    val groups = sections.groupBy { it.tableGroup }
    assertEquals(setOf(0, 1), groups.keys)
    for (group in groups.values) {
      assertTrue(group.size > 1)
      assertTrue(group.first().tableHeader)
      assertEquals(1, group.count { it.tableHeader })
      val tables = group.map { it.blocks.single() as MarkdownBlock.Table }
      assertTrue(tables.all { (it.rows.size + 1) * it.headers.size <= 26 })
      assertEquals((1..135).map(Int::toString), tables.flatMap { it.rows }.map { it.first() })
    }
  }

  @Test fun liveSlicesPreserveNewlinesAndSurrogatePairs() {
    val source = "字".repeat(1599) + "🙂\n\n" + "短行\r\n".repeat(110) + "末尾"
    val sections = liveLiteralLayout(source).sections.map { requireNotNull(it.literal) }
    assertTrue(sections.size > 3)
    assertTrue(sections.all { it.length <= 1600 && it.count { c -> c == '\n' } <= 32 })
    assertTrue(sections.none { it.first().isLowSurrogate() || it.last().isHighSurrogate() })
    assertEquals(source, sections.joinToString(""))
  }

  @Test fun reversedRowsKeepTheMessageKeyAndTranslateTurnIndices() {
    val source = "长".repeat(4800)
    val reply = reply(source)
    val older = user("old")
    val newer = user("new")
    val items = listOf(older, reply, newer)
    val pending = chatListLayout(items, emptyMap())
    assertSame(ReplyMount.Pending, pending.rows[1].reply)
    val content = LaidOutReply(source, reply.shownMedia, markdownSections(source), emptyList())
    val loaded = chatListLayout(items, mapOf(reply.key to content))
    assertEquals(listOf(0, 1, 2 + content.sections.size), loaded.itemOffsets)
    assertEquals(older.key, loaded.rows.last().key)
    assertEquals(reply.key, loaded.rows[1].key)
    assertTrue(loaded.rows[1].reply is ReplyMount.End)
    val sections = loaded.rows.mapNotNull { it.reply as? ReplyMount.Section }
    assertEquals(content.sections.indices.reversed().toList(), sections.map { it.index })
    for (turn in buildThreadTurns(items, emptySet()))
      assertEquals("user:${turn.userEventId}", loaded.rows[loaded.itemOffsets[turn.reversedIndex]].key)
    assertEquals(loaded.rows.size, loaded.rows.map { it.key }.toSet().size)
    assertNull(chatListLayout(listOf(reply("正在短回复", "RUNNING")), emptyMap()).rows.single().reply)
    val streaming = chatListLayout(listOf(reply("初始", "RUNNING")), emptyMap(), mapOf("big" to source))
    assertTrue(streaming.rows.first().reply is ReplyMount.End)
    val liveSections = streaming.rows.mapNotNull { it.reply as? ReplyMount.Section }
    assertTrue(liveSections.size >= 2)
    assertEquals(source, liveSections.sortedBy { it.index }.joinToString("") { it.content.sections[it.index].literal.orEmpty() })
  }
}
