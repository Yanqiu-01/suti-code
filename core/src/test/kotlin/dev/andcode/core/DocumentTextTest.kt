package dev.andcode.core

import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DocumentTextTest {
 @get:Rule val temp=TemporaryFolder()
 private fun Workspace.make(path:String,vararg parts:Pair<String,String>){
  ZipOutputStream(resolve(path).outputStream()).use{zip->for((key,content) in parts){
   zip.putNextEntry(ZipEntry(key));zip.write(content.toByteArray());zip.closeEntry()
  }}
 }
 private fun doc(body:String)="word/document.xml" to """<w:document xmlns:w="urn:word"><w:body>$body</w:body></w:document>"""
 @Test fun docxPhoneAndWorkspaceShareParagraphsAndSearch():Unit=runBlocking{
  val w=Workspace(temp.newFolder());val path="论文.DOCX"
  w.make(path,doc("""<w:p><w:r><w:t>组织</w:t></w:r><w:r><w:t>与性能 &amp; 机理</w:t></w:r></w:p><w:tbl><w:tr><w:tc><w:p><w:t>孔隙率</w:t></w:p></w:tc><w:tc><w:p><w:t>20%</w:t></w:p></w:tc></w:tr></w:tbl>"""))
  val lib=DeviceLibrary({true}){listOf(DeviceVolume("primary","手机",w.root))}
  val key=DeviceRef("primary",path).key
  val bundle=ReferenceBundle.read(w,listOf(key),lib,false)
  val sample=bundle.forRequest(w,listOf(key));assertTrue(sample,sample.contains("组织与性能 & 机理"))
  assertTrue(sample,sample.contains("孔隙率\t20%"))
  assertEquals(w.readPage(path),bundle.phonePage(key,1,160,1))
  assertTrue(bundle.phoneGrep("孔隙率",key,false,5).contains(":2:1:"))
  val result=w.codeResults("20%").hits.single();assertEquals(2,result.line);assertEquals(5,result.column)
 }
 @Test fun longDocxPageContinuesAcrossRunsAndLines():Unit=runBlocking{
  val w=Workspace(temp.newFolder());w.make("study.docx",doc("<w:p><w:t>${"a".repeat(720)}</w:t><w:t>tail</w:t></w:p><w:p><w:t>second</w:t></w:p>"))
  val a=w.readPage("study.docx",maxChars=500);assertTrue(a.hasMore)
  val b=w.readPage("study.docx",a.nextLine,1,a.nextColumn);assertTrue(b.text.endsWith("tail\n"));assertEquals(2,b.nextLine)
  assertEquals("2: second\n",w.readPage("study.docx",b.nextLine).text)
 }
 @Test fun xlsxSheetOrderSparseAddressesRichStringsAndFormulaCache():Unit=runBlocking{
  val w=Workspace(temp.newFolder());w.make("data.xlsx",
   "xl/workbook.xml" to """<workbook xmlns:r="urn:rel"><sheets><sheet name="铜" r:id="b"/><sheet name="对照" r:id="a"/></sheets></workbook>""",
   "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="a" Target="worksheets/sheet1.xml"/><Relationship Id="b" Target="/xl/worksheets/sheet2.xml"/></Relationships>""",
   "xl/sharedStrings.xml" to "<sst><si><r><t>密</t></r><r><t>度</t></r><rPh><t>du</t></rPh></si></sst>",
   "xl/worksheets/sheet2.xml" to """<worksheet><sheetData><row r="7"><c r="A7" t="s"><v>0</v></c><c r="C7"><v>8.9</v></c><c r="D7"><f>C7*2</f><v>17.8</v></c></row></sheetData></worksheet>""",
   "xl/worksheets/sheet1.xml" to """<worksheet><sheetData><row><c t="inlineStr"><is><t>样品</t></is></c><c t="b"><v>1</v></c></row></sheetData></worksheet>""")
  val text=w.readPage("data.xlsx").text
  assertTrue(text,text.startsWith("1: 【工作表：铜】"));assertTrue(text,text.contains("A7: 密度\tC7: 8.9\tD7: =C7*2（缓存值：17.8）"))
  assertTrue(text,text.contains("A1: 样品\tB1: TRUE"));assertTrue(w.grep("密度").contains("data.xlsx:2:"))
 }
 @Test fun slidesFollowPresentationOrderRatherThanZipFilenames():Unit=runBlocking{
  val w=Workspace(temp.newFolder());w.make("demo.pptx",
   "ppt/presentation.xml" to """<p:presentation xmlns:r="urn:r" xmlns:p="urn:p"><p:sldIdLst><p:sldId id="256" r:id="b"/><p:sldId id="257" r:id="a"/></p:sldIdLst></p:presentation>""",
   "ppt/_rels/presentation.xml.rels" to """<Relationships><Relationship Id="a" Target="slides/slide1.xml"/><Relationship Id="b" Target="slides/slide9.xml"/></Relationships>""",
   "ppt/slides/slide1.xml" to "<sld><p><t>结论</t></p></sld>","ppt/slides/slide9.xml" to "<sld><p><t>研究</t><t>背景</t></p></sld>")
  assertEquals("1: 【幻灯片 1】\n2: 研究背景\n3: 【幻灯片 2】\n4: 结论\n",w.readPage("demo.pptx").text)
 }
 @Test fun textWithDocumentSuffixRemainsReadable():Unit=runBlocking{
  val w=Workspace(temp.newFolder());w.write("demo.docx","plain text");assertEquals("1: plain text",w.readPage("demo.docx").text)
 }
 @Test fun oversizedCompressedDocxBombIsRejectedBeforeOom():Unit=runBlocking{
  val w=Workspace(temp.newFolder())
  val bomb=w.resolve("bomb.docx")
  ZipOutputStream(bomb.outputStream()).use{zip->
   zip.putNextEntry(ZipEntry("word/document.xml"))
   zip.write("""<w:document xmlns:w="urn:word"><w:body><w:p><w:t>""".toByteArray())
   val block="A".repeat(1024*1024).toByteArray()
   repeat(34){ zip.write(block) }
   zip.write("""</w:t></w:p></w:body></w:document>""".toByteArray())
   zip.closeEntry()
  }
  val err=runCatching{ w.readPage("bomb.docx") }.exceptionOrNull()
  assertNotNull("expected bomb rejection",err)
  assertTrue("unexpected error: ${err?.message}",err!!.message.orEmpty().contains("上限"))
 }
 @Test fun oversizedSharedStringsInXlsxIsRejected():Unit=runBlocking{
  val w=Workspace(temp.newFolder())
  val huge=w.resolve("huge.xlsx")
  ZipOutputStream(huge.outputStream()).use{zip->
   zip.putNextEntry(ZipEntry("xl/workbook.xml"));zip.write("""<workbook xmlns:r="urn:rel"><sheets><sheet name="S1" r:id="a"/></sheets></workbook>""".toByteArray());zip.closeEntry()
   zip.putNextEntry(ZipEntry("xl/_rels/workbook.xml.rels"));zip.write("""<Relationships><Relationship Id="a" Target="worksheets/sheet1.xml"/></Relationships>""".toByteArray());zip.closeEntry()
   zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
   zip.write("<sst>".toByteArray())
   val chunk="<si><t>${"x".repeat(1000)}</t></si>".toByteArray()
   repeat(17_000){ zip.write(chunk) }
   zip.write("</sst>".toByteArray())
   zip.closeEntry()
   zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"));zip.write("<worksheet><sheetData/></worksheet>".toByteArray());zip.closeEntry()
  }
  val err=runCatching{ w.readPage("huge.xlsx") }.exceptionOrNull()
  assertNotNull("expected sharedStrings cap rejection",err)
  assertTrue("unexpected error: ${err?.message}",err!!.message.orEmpty().contains("上限"))
 }
}
