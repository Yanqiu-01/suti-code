package dev.andcode.workbench

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import dev.andcode.core.DocumentText
import dev.andcode.core.PdfReader
import kotlinx.coroutines.ensureActive
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal fun installPdfReader(app:Context) {
 PDFBoxResourceLoader.init(app.applicationContext)
 DocumentText.pdfReader=PdfReader{file,ctx,emit->
  val scratch=MemoryUsageSetting.setupMixed(8L*1024*1024).setTempDir(app.cacheDir)
  try {
   Files.newInputStream(file.toPath(),NOFOLLOW_LINKS).use{input->
    PDDocument.load(input,scratch).use{doc->
     val buffer=StringWriter()
     val total=doc.numberOfPages
     fun tick(i:Int) {
      ctx.ensureActive()
      dev.andcode.core.fileProgress.get()?.invoke("PDF 第 $i / $total 页")
     }
     var last=0
     fun blankUntil(n:Int){
      while(last<n){
       tick(++last)
       emit("【PDF 第 $last 页】未提取到文字，可能是空白页或扫描图像。\n")
      }
     }
     val stripper=object:PDFTextStripper(){
      override fun processPage(page:PDPage){
       blankUntil(currentPageNo-1)
       tick(currentPageNo)
       buffer.buffer.setLength(0)
       super.processPage(page)
       val text=buffer.toString().trimEnd()
       if(text.isBlank())blankUntil(currentPageNo) else {
        last=currentPageNo
        for(line in text.lineSequence())if(line.isNotBlank())emit("【PDF 第 $last 页】$line\n")
       }
      }
     }
     stripper.writeText(doc,buffer)
     blankUntil(doc.numberOfPages)
    }
   }
  }catch(e:InvalidPasswordException){throw IllegalArgumentException("此 PDF 需要密码，请选择解密后的副本",e)}
 }
}
