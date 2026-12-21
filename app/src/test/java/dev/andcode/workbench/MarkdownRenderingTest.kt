package dev.andcode.workbench

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import org.junit.Assert.*
import org.junit.Test

class MarkdownRenderingTest {
 @Test fun parsesHeadingsParagraphsListsQuotesAndFencedCode(){
  val blocks=parseMarkdownBlocks("""# 标题
普通段落 **加粗**

- 第一项
2. 第二项
> 引用
```kotlin
fun main() {}
```
""")
  assertEquals(MarkdownBlock.Heading(1,"标题"),blocks[0])
  assertEquals(MarkdownBlock.Paragraph("普通段落 **加粗**"),blocks[1])
  assertEquals(MarkdownBlock.ListItem("-","第一项"),blocks[2])
  assertEquals(MarkdownBlock.ListItem("2.","第二项"),blocks[3])
  assertEquals(MarkdownBlock.Quote("引用"),blocks[4])
  assertEquals(MarkdownBlock.Code("kotlin","fun main() {}"),blocks[5])
 }
 @Test fun inlineBoldAndCodeMarkersBecomeAnnotatedStyles(){
  val rich=inlineMarkdown("**bold** and `code`",Color.LightGray,Color.Black)
  assertEquals("bold and code",rich.text)
  assertTrue(rich.spanStyles.any{it.item.fontWeight==FontWeight.Bold})
  assertTrue(rich.spanStyles.any{it.item.fontFamily==AndCodeMonoFont && it.item.background==Color.LightGray})
 }
 @Test fun replyCodeParagraphsDoNotUseJustificationOrAutomaticHyphenation(){
  val prose=androidx.compose.ui.text.TextStyle(textAlign=androidx.compose.ui.text.style.TextAlign.Justify)
  val code=replyParagraphStyle(prose,true)
  assertEquals(androidx.compose.ui.text.style.TextAlign.Start,code.textAlign)
  assertEquals(androidx.compose.ui.text.style.LineBreak.Simple,code.lineBreak)
  assertEquals(androidx.compose.ui.text.style.Hyphens.None,code.hyphens)
  assertEquals(prose,replyParagraphStyle(prose,false))
 }
 @Test fun unclosedCodeFenceStillRendersAsCode(){
  assertEquals(listOf(MarkdownBlock.Code("json","{\"ok\": true}")),parseMarkdownBlocks("```json\n{\"ok\": true}"))
 }
 @Test fun proseAndToolSummaryAreSeparate(){
  val reply=dev.andcode.workbench.data.Rows.Event().apply{id="a";kind="assistant";detail="**正文**"}
  val read=dev.andcode.workbench.data.Rows.Event().apply{id="r";kind="read_file";detail="raw"}
  val view=transcript(listOf(read,reply),"COMPLETED")
  assertTrue(view.first() is TranscriptItem.Activity);assertTrue(view.last() is TranscriptItem.Reply)
  assertFalse(disclosureOpen(null,(view.first() as TranscriptItem.Activity).epoch))
 }
 @Test fun linksInCodeSpansMarkdownAndUrlsAreClickableWithoutTurningBoldIntoLinks(){
  val clicked=mutableListOf<ReplyLink>()
  val rich=inlineMarkdown(
   "交付文件：`Cu-Ag-Sn三元相图.html`、**加粗说明**、[源码](src/Main.kt) 和 https://example.org/demo",
   Color.LightGray,
   Color.Black,
   Color.Blue,
   Color.Magenta,
  ){clicked+=it}
  val links=rich.getLinkAnnotations(0,rich.length)
  assertEquals(listOf("Cu-Ag-Sn三元相图.html","src/Main.kt","https://example.org/demo"),links.map{(it.item as androidx.compose.ui.text.LinkAnnotation.Clickable).tag})
  links.forEach{it.item.linkInteractionListener?.onClick(it.item)}
  assertEquals(3,clicked.size)
  assertTrue(clicked[0].html)
  assertFalse(clicked[1].web)
  assertTrue(clicked[2].web)
  val media=mediaReply("生成了 `out/chart.png` 和 `clip.mp4`")
  assertEquals(listOf("out/chart.png","clip.mp4"),media.items.map{it.source})
  assertTrue(media.items.all{it.implicit})
 }
 @Test fun longAndCustomDestinationsStayIntact(){
  val url="https://example.org/"+"a".repeat(10000)
  assertEquals(url,replySpans("["+"文".repeat(1100)+"]($url)").single().link?.value)
  assertEquals("out/data.parquet",replySpans("`out/data.parquet`").single().link?.value)
  assertNull(replyLink("../private.parquet"));assertNull(replyLink(".env"));assertNull(replyLink("file:///tmp/index.html"))
  assertNull(replyLink("Agent.SYSTEM"));assertNull(replyLink("ContextCompactor.SUMMARY_SYSTEM"))
 }
}
