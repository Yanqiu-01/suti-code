package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test

class MarkdownTableTest {
 @Test fun screenshotStyleToolTableBecomesStructuredHeaderAndRows(){
  val source="我当前实际可调用的工具有：\n\n| 工具名称 | 用途 |\n|---|---|\n| `workspace_info` | 查看项目 |\n| `dispatch_subagents` | 分发子任务 |\n\n最后说明"
  val blocks=parseMarkdownBlocks(source);val table=blocks.filterIsInstance<MarkdownBlock.Table>().single()
  assertEquals(listOf("工具名称","用途"),table.headers);assertEquals(2,table.rows.size)
  assertEquals(listOf("`workspace_info`","查看项目"),table.rows.first())
  assertEquals("最后说明",(blocks.last() as MarkdownBlock.Paragraph).text)
 }
 @Test fun recognizesAlignmentAndOptionalOuterPipes(){
  val table=parseMarkdownBlocks("名称 | 数量 | 备注\n:--- | ---: | :---:\nx | 12 | a").single() as MarkdownBlock.Table
  assertEquals(listOf(TableAlignment.LEFT,TableAlignment.RIGHT,TableAlignment.CENTER),table.alignments)
 }
 @Test fun escapedAndCodeSpanPipesStayInTheirCell(){
  assertEquals(listOf("a|b","`x|y`","``a`|b``"),markdownCells("| a\\|b | `x|y` | ``a`|b`` |"))
 }
 @Test fun fillsMissingCellsAndDoesNotEatFollowingProse(){
  val blocks=parseMarkdownBlocks("| a | b |\n|---|---|\n| one |\nafter")
  val table=blocks.first() as MarkdownBlock.Table;assertEquals(listOf("one",""),table.rows.single());assertEquals("after",(blocks.last() as MarkdownBlock.Paragraph).text)
 }
 @Test fun tableSyntaxInsideFencedCodeStaysLiteral(){
  val blocks=parseMarkdownBlocks("```\n| a | b |\n|---|---|\n|x|y|\n```")
  assertTrue(blocks.single() is MarkdownBlock.Code)
 }
 @Test fun invalidSeparatorAndExcessiveColumnsStayAsLiteralText(){
  assertFalse(parseMarkdownBlocks("| a | b |\n|--|---|\n|x|y|").any{it is MarkdownBlock.Table})
  val header=(1..12).joinToString("|");assertFalse(parseMarkdownBlocks(header+"\n"+List(12){"---"}.joinToString("|")).any{it is MarkdownBlock.Table})
 }
 @Test fun paginatedTablesRepeatHeadersAndBoundRowsAndCharacters(){
  val source="| Key | Value |\n|---|---|\n"+(1..300).joinToString("\n"){"| key-$it | value-$it |"}
  val table=parseMarkdownBlocks(source).single() as MarkdownBlock.Table
  val pages=tablePages(table);assertTrue(pages.size>1)
  assertEquals(table.rows,pages.flatMap{it.rows})
  pages.forEach{assertEquals(table.headers,it.headers);assertTrue(it.rows.size<=12);assertTrue((it.headers+it.rows.flatten()).sumOf{cell->cell.length}<=1800)}
 }
 @Test fun oversizedUnicodeCellIsSplitLosslesslyWithoutSurrogateBreaks(){
  val value="😀中文".repeat(2000);val table=MarkdownBlock.Table(listOf("one","two"),listOf(listOf(value,"tail")),List(2){TableAlignment.LEFT})
  val pages=tablePages(table);assertEquals(value,pages.flatMap{it.rows}.joinToString(""){it[0]})
  assertEquals("tail",pages.flatMap{it.rows}.joinToString(""){it[1]})
  pages.flatMap{it.rows}.flatten().filter{it.isNotEmpty()}.forEach{assertFalse(it.last().isHighSurrogate());assertFalse(it.first().isLowSurrogate())}
 }
 @Test fun markdownPagerKeepsNativeTableBlocksAndSurroundingParagraphs(){
  val pages=markdownPages("before\n\n| a | b |\n|---|---|\n| x | y |\n\nafter")
  assertTrue(pages.flatten().any{it is MarkdownBlock.Table});assertEquals(3,pages.size)
 }

 @Test fun emptyTablesAndMaximalHeadersStayBounded(){
  val empty=parseMarkdownBlocks("| a | b |\n|---|---|").single() as MarkdownBlock.Table
  assertTrue(tablePages(empty).single().rows.isEmpty())
  val headers=List(8){"h".repeat(100)};val value="😀中".repeat(700)
  val table=MarkdownBlock.Table(headers,listOf(List(8){value}),List(8){TableAlignment.LEFT})
  val pages=tablePages(table)
  assertTrue(pages.size>1)
  pages.forEach{assertTrue((it.headers+it.rows.flatten()).sumOf{cell->cell.length}<=1800);assertTrue(it.rows.size<=2)}
  repeat(8){column->assertEquals(value,pages.flatMap{it.rows}.joinToString(""){it[column]})}
  assertFalse(parseMarkdownBlocks("| "+"h".repeat(801)+" |\n|---|").any{it is MarkdownBlock.Table})
 }
}
