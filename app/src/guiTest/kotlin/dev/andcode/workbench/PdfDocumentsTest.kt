package dev.andcode.workbench

import com.tom_roush.pdfbox.pdmodel.*
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import dev.andcode.core.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=ReturningApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class PdfDocumentsTest {
 @get:Rule val temp=TemporaryFolder()
 @Test fun pdfPageLabelsBlankPageAndAttachmentSearch():Unit=runBlocking{
  val w=Workspace(temp.newFolder());val path="Results.pdf"
  PDDocument().use{doc->
   for(title in listOf("Abstract","","Copper specimen")){
    val page=PDPage();doc.addPage(page)
    if(title.isNotEmpty())PDPageContentStream(doc,page).use{out->
     out.beginText();out.setFont(PDType1Font.HELVETICA,12f);out.newLineAtOffset(70f,600f);out.showText(title);out.endText()
    }
   }
   doc.save(w.resolve(path))
  }
  val page=w.readPage(path,maxLines=1);assertTrue(page.hasMore);assertTrue(page.text,page.text.contains("【PDF 第 1 页】Abstract"))
  val tail=w.readPage(path,page.nextLine,160,page.nextColumn).text
  assertTrue(tail,tail.contains("第 2 页】未提取到文字"));assertTrue(tail,tail.contains("第 3 页】Copper specimen"))
  val device=DeviceLibrary({true}){listOf(DeviceVolume("primary","手机",w.root))}
  val key=DeviceRef("primary",path).key
  val bundle=ReferenceBundle.read(w,listOf(key),device,false)
  assertTrue(bundle.forRequest(w,listOf(key)).contains("Abstract"))
  assertTrue(bundle.phoneGrep("copper",key,false,2).contains("第 3 页】Copper"))
 }
 @Test fun androidXmlPullParserReadsWordDocument():Unit=runBlocking{
  val w=Workspace(temp.newFolder());val path="paper.docx"
  ZipOutputStream(w.resolve(path).outputStream()).use{zip->
   zip.putNextEntry(ZipEntry("word/document.xml"));zip.write("""<w:document xmlns:w="urn:word"><w:p><w:t>实验 &amp; 样本</w:t></w:p></w:document>""".toByteArray());zip.closeEntry()
  }
  assertEquals("1: 实验 & 样本\n",w.readPage(path).text)
 }
}
