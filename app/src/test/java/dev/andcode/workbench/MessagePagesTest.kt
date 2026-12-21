package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class MessagePagesTest {
 private fun source(block:MarkdownBlock):String=when(block){
  is MarkdownBlock.Paragraph->block.text;is MarkdownBlock.Heading->block.text;is MarkdownBlock.Code->block.source
  is MarkdownBlock.ListItem->block.text;is MarkdownBlock.Quote->block.text;is MarkdownBlock.Table->(block.headers+block.rows.flatten()).joinToString("")
 }
 private fun assertPages(text:String){
  val pages=messagePages(text);assertTrue(pages.isNotEmpty());assertEquals(text,pages.joinToString(""))
  pages.forEach{page->assertTrue("chars=${page.length}",page.length<=1800);assertTrue(page.count{it=='\n'}+1<=26)}
  pages.zipWithNext().forEach{(left,right)->assertFalse(left.lastOrNull()?.isHighSurrogate()==true&&right.firstOrNull()?.isLowSurrogate()==true)}
 }
 @Test fun preservesThirtyThousandCharacterSingleLine(){assertPages("x".repeat(30000));assertEquals(17,messagePages("x".repeat(30000)).size)}
 @Test fun boundsThousandsOfHardLineBreaks(){assertPages("x\n".repeat(15000));assertPages("\n".repeat(30000))}
 @Test fun boundaryBeforeSurrogatePairIsStrictAndLossless(){val text="x".repeat(1799)+"😀"+"y".repeat(1900);assertPages(text);assertEquals(1799,messagePages(text).first().length)}
 @Test fun emptyAndExactLimitsRemainReadable(){assertEquals(listOf(""),messagePages(""));assertPages("x".repeat(1800));assertPages("x\n".repeat(25));assertEquals(1,messagePages("x".repeat(1800)).size)}
 @Test fun mixedUnicodeAndCrLfRoundTripsEveryCharacter(){
  val random=Random(241);val parts=listOf("a","中文","😀","\r\n","\n","`"," ","𝄞")
  repeat(40){assertPages(buildString{repeat(1000){append(parts[random.nextInt(parts.size)])}})}
 }
 @Test fun markdownPagesPreserveParsedTextAndRespectPageBudgets(){
  val samples=listOf("```kotlin\n"+"x".repeat(30000)+"\n```","- item\n".repeat(7000),"# "+"长😀".repeat(3000),"> "+"quote".repeat(1500),"paragraph\n".repeat(500),"")
  samples.forEach{text->
   val expected=parseMarkdownBlocks(text).joinToString(""){source(it)}
   val pages=markdownPages(text);assertEquals(expected,pages.flatten().joinToString(""){source(it)})
   pages.forEach{page->assertTrue(page.size<=26);assertTrue(page.sumOf{source(it).length}<=1800);assertTrue(page.sumOf{source(it).count{c->c=='\n'}+1}<=26)}
  }
 }
 @Test fun splitCodeRetainsLanguageWithoutRepeatingItsBody(){
  val pages=markdownPages("```kotlin\n"+"ab😀".repeat(3000)+"\n```")
  assertTrue(pages.size>1);assertTrue(pages.flatten().all{it is MarkdownBlock.Code&&it.language=="kotlin"})
  assertEquals("ab😀".repeat(3000),pages.flatten().joinToString(""){source(it)})
 }
}
