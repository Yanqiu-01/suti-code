package dev.andcode.core

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.zip.ZipFile
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** Platform-specific PDF decoding, shared stream for preview, references and search. */
fun interface PdfReader {
 fun read(file:File, context:CoroutineContext, emit:(String)->Unit)
}

object DocumentText {
 @Volatile var pdfReader:PdfReader?=null
 private val extensions=setOf("pdf","docx","xlsx","pptx","odt","ods","odp","epub","rtf")
 fun supported(path:String)=path.substringAfterLast('.',"").lowercase() in extensions
 fun isDocument(file:File):Boolean {
  if(!supported(file.name) || !Files.isRegularFile(file.toPath(),NOFOLLOW_LINKS))return false
  val header=Files.newInputStream(file.toPath(),NOFOLLOW_LINKS).use{it.readBytesLimited(1024)}.toString(Charsets.ISO_8859_1)
  return when(file.extension.lowercase()){
   "pdf"->"%PDF-" in header
   "rtf"->header.trimStart().startsWith("{\\rtf")
   else->header.startsWith("PK\u0003\u0004")
  }
 }
 private class PageComplete:RuntimeException()
 internal suspend fun scan(file:File, consume:(Char)->Boolean) {
  if(!isDocument(file))return scanUtf8(file,consume)
  val ctx=coroutineContext
  val emit:(String)->Unit={text->
   ctx.ensureActive()
   for(c in text)if(c!='\u0000' && !consume(c))throw PageComplete()
  }
  try {
   when(file.extension.lowercase()){
    "pdf"->requireNotNull(pdfReader){"PDF 读取组件未初始化"}.read(file,ctx,emit)
    "rtf"->readRtf(file,ctx,emit)
    else->ZipFile(file).use{OfficeText(it,ctx,emit).read(file.extension.lowercase())}
   }
  }catch(_:PageComplete){ /* the caller already has the continuation cursor */ }
  catch(e:java.util.zip.ZipException){throw IllegalArgumentException("无法打开文档压缩包，请检查文件是否已加密或损坏",e)}
 }
 private fun readRtf(file:File,ctx:CoroutineContext,emit:(String)->Unit) {
  val raw=Files.newInputStream(file.toPath(),NOFOLLOW_LINKS).use{it.readBytesLimited(32*1024*1024+1)}
  require(raw.size<=32*1024*1024){"RTF 文档超过 32 MiB 读取上限"}
  val skipGroups=setOf("fonttbl","colortbl","stylesheet","info","pict","object","header","footer","fldinst")
  val skipStack=ArrayDeque<Boolean>()
  val bytes=java.io.ByteArrayOutputStream()
  val charset=runCatching{java.nio.charset.Charset.forName("GB18030")}.getOrDefault(Charsets.UTF_8)
  fun flushBytes(){
   if(bytes.size()>0){emit(bytes.toByteArray().toString(charset));bytes.reset()}
  }
  var i=0;var skipCount=0
  while(i<raw.size){
   if(i%4096==0)ctx.ensureActive()
   val b=raw[i].toInt() and 0xFF
   val skipping=skipStack.any{it}
   when{
    b=='{'.code->{flushBytes();skipStack.addLast(skipping);i++}
    b=='}'.code->{flushBytes();if(skipStack.isNotEmpty())skipStack.removeLast();i++}
    b=='\\'.code && i+1<raw.size->{
     val next=raw[i+1].toInt() and 0xFF
     when{
      next=='*'.code->{if(skipStack.isNotEmpty()){skipStack.removeLast();skipStack.addLast(true)};i+=2}
      next=='\''.code && i+3<raw.size->{
       val hex=String(raw,i+2,2,Charsets.ISO_8859_1).toIntOrNull(16)
       if(!skipping && hex!=null){if(skipCount>0)skipCount-- else bytes.write(hex)}
       i+=4
      }
      next in setOf('\\'.code,'{'.code,'}'.code)->{flushBytes();if(!skipping)emit(next.toChar().toString());i+=2}
      next=='~'.code->{flushBytes();if(!skipping)emit(" ");i+=2}
      next=='\r'.code || next=='\n'.code->{flushBytes();if(!skipping)emit("\n");i+=2}
      next.toChar().isLetter()->{
       flushBytes()
       var j=i+1;while(j<raw.size && (raw[j].toInt() and 0xFF).toChar().isLetter())j++
       val word=String(raw,i+1,j-(i+1),Charsets.ISO_8859_1)
       var k=j;if(k<raw.size && raw[k].toInt()=='-'.code)k++
       while(k<raw.size && (raw[k].toInt() and 0xFF).toChar().isDigit())k++
       val param=if(k>j)String(raw,j,k-j,Charsets.ISO_8859_1).toIntOrNull() else null
       if(k<raw.size && raw[k].toInt()==' '.code)k++
       if(word in skipGroups && skipStack.isNotEmpty()){skipStack.removeLast();skipStack.addLast(true)}
       else if(!skipping){
        when(word){
         "par","line"->emit("\n")
         "tab"->emit("\t")
         "u"->if(param!=null){
          val cp=if(param<0) param+65536 else param
          emit(cp.toChar().toString());skipCount=1
         }
        }
       }
       i=k
      }
      else->{i+=2}
     }
    }
    b=='\r'.code || b=='\n'.code->{i++}
    else->{
     if(!skipping){
      if(skipCount>0)skipCount--
      else if(b>=0x20){flushBytes();emit(b.toChar().toString())}
     }
     i++
    }
   }
  }
  flushBytes()
 }
}

/** Read only the XML parts in the package; relationship targets are ZIP entry names. */
private class OfficeText(val zip:ZipFile,val ctx:CoroutineContext,val emit:(String)->Unit) {
 private val factory=XmlPullParserFactory.newInstance().apply{isNamespaceAware=true}
 private var totalExpandedBytes=0L
 private fun XmlPullParser.attr(key:String):String? {
  for(i in 0 until attributeCount)if(getAttributeName(i)==key)return getAttributeValue(i)
  return null
 }
 private fun boundedStream(entry:java.util.zip.ZipEntry):java.io.InputStream {
  val declared=entry.size
  require(declared<=MAX_PART_BYTES){"Office 文档部件超过 ${MAX_PART_BYTES/1024/1024} MiB 解析上限：${entry.name}"}
  val raw=zip.getInputStream(entry)
  return object:java.io.FilterInputStream(raw){
   private var partBytes=0L
   private fun charge(n:Int){
    if(n<=0)return
    partBytes+=n;totalExpandedBytes+=n
    require(partBytes<=MAX_PART_BYTES){"Office 文档部件解压超过 ${MAX_PART_BYTES/1024/1024} MiB 安全上限：${entry.name}"}
    require(totalExpandedBytes<=MAX_TOTAL_BYTES){"Office 文档总解压体积超过 ${MAX_TOTAL_BYTES/1024/1024} MiB 安全上限"}
   }
   override fun read():Int=super.read().also{if(it>=0)charge(1)}
   override fun read(b:ByteArray,off:Int,len:Int):Int=super.read(b,off,len).also{if(it>0)charge(it)}
  }
 }
 private fun parse(path:String, visit:XmlPullParser.(Int)->Unit) {
  val entry=requireNotNull(zip.getEntry(path)){"文档缺少 $path"}
  boundedStream(entry).buffered().use{input->
   val xml=factory.newPullParser();xml.setInput(input,null)
   var events=0
   while(true){
    if(events++%256==0)ctx.ensureActive()
    val event=xml.nextToken()
    when(event){
     XmlPullParser.END_DOCUMENT->return
     XmlPullParser.DOCDECL->error("Office 文档 XML 含有异常的文档类型声明")
     XmlPullParser.ENTITY_REF,XmlPullParser.CDSECT->xml.visit(XmlPullParser.TEXT)
     else->xml.visit(event)
    }
   }
  }
 }
 private fun orderedParts(root:String,main:String,tag:String):List<Pair<String,String>> {
  val links=mutableMapOf<String,String>()
  parse("$root/_rels/$main.xml.rels"){event->
   if(event==XmlPullParser.START_TAG && name=="Relationship" && attr("TargetMode")!="External"){
    val target=attr("Target")?:return@parse
    val path=if(target.startsWith('/'))target.drop(1) else "$root/${target.removePrefix("./")}"
    links[attr("Id")?:return@parse]=path
   }
  }
  val parts=mutableListOf<Pair<String,String>>()
  parse("$root/$main.xml"){event->
   if(event==XmlPullParser.START_TAG && name==tag){
    // p:sldId carries both a numeric id and a namespaced r:id.
    val index=(0 until attributeCount).firstOrNull{getAttributeName(it)=="id" && !getAttributeNamespace(it).isNullOrEmpty()}?:return@parse
    val path=requireNotNull(links[getAttributeValue(index)]){"文档缺少对应的工作表或幻灯片"}
    parts+=path to attr("name").orEmpty()
   }
  }
  return parts
 }
 fun read(format:String){
  when(format){
   "docx"->{
    paragraphs("word/document.xml")
    if(zip.getEntry("word/footnotes.xml")!=null){emit("\n【脚注】\n");paragraphs("word/footnotes.xml")}
    if(zip.getEntry("word/endnotes.xml")!=null){emit("\n【尾注】\n");paragraphs("word/endnotes.xml")}
   }
   "pptx"->orderedParts("ppt","presentation","sldId").forEachIndexed{i,(path,_)->
    emit("【幻灯片 ${i+1}】\n");paragraphs(path)
   }
   "xlsx"->workbook()
   "odt","ods","odp"->openDocument()
   "epub"->epub()
  }
 }
 private fun openDocument(){
  var hasText=false;var inCell=false;var cellBreak=false
  parse("content.xml"){event->when(event){
   XmlPullParser.START_TAG->when(name){
    "table-cell"->{inCell=true;cellBreak=false}
    "tab"->emit("\t")
    "line-break"->emit("\n")
    "s"->emit(" ".repeat((attr("c")?.toIntOrNull()?:1).coerceIn(1,32)))
   }
   XmlPullParser.TEXT->if(!text.isNullOrEmpty()){
    if(inCell && cellBreak){emit(" / ");cellBreak=false}
    emit(text);hasText=true
   }
   XmlPullParser.END_TAG->when(name){
    "p","h"->if(inCell)cellBreak=true else emit("\n")
    "table-cell"->{inCell=false;cellBreak=false;emit("\t")}
    "table-row"->emit("\n")
   }
  }}
  if(!hasText)emit("（未提取到文字）\n")
 }
 private fun epub(){
  var opfPath=""
  parse("META-INF/container.xml"){event->
   if(event==XmlPullParser.START_TAG && name=="rootfile" && opfPath.isEmpty())opfPath=attr("full-path").orEmpty()
  }
  require(opfPath.isNotBlank()){"EPUB 缺少 OPF 清单路径"}
  val baseDir=opfPath.substringBeforeLast('/',"").let{if(it.isEmpty())"" else "$it/"}
  val manifest=mutableMapOf<String,String>()
  val spine=mutableListOf<String>()
  parse(opfPath){event->
   if(event==XmlPullParser.START_TAG){
    when(name){
     "item"->{val id=attr("id");val href=attr("href");if(!id.isNullOrBlank() && !href.isNullOrBlank())manifest[id]=href}
     "itemref"->{attr("idref")?.let(spine::add)}
    }
   }
  }
  val targets=spine.mapNotNull{manifest[it]}.ifEmpty{manifest.values.filter{it.endsWith(".xhtml",true)||it.endsWith(".html",true)||it.endsWith(".htm",true)}}
  var count=0
  for(href in targets){
   val rawTarget=href.substringBefore('#').removePrefix("./")
   val resolved=if(rawTarget.startsWith('/'))rawTarget.drop(1) else baseDir+rawTarget
   val entry=zip.getEntry(resolved) ?: continue
   emit("【章节 ${++count}】\n")
   val html=boundedStream(entry).use{it.readBytes().toString(Charsets.UTF_8)}
   val stripped=html
    .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"),"")
    .replace(Regex("(?i)<(?:br|/p|/div|/li|/tr|/h[1-6])[^>]*>"),"\n")
    .replace(Regex("<[^>]+>"),"")
    .replace("&nbsp;"," ").replace("&amp;","&").replace("&lt;","<").replace("&gt;",">").replace("&quot;","\"").replace("&#39;","'")
   for(line in stripped.lineSequence()){
    val clean=line.trim()
    if(clean.isNotEmpty()){emit(clean);emit("\n")}
   }
  }
  if(count==0)emit("（未提取到章节文字）\n")
 }
 private fun paragraphs(path:String){
  var inText=false;var tableCell=false;var cellBreak=false;var hasText=false;var inTabStops=false
  parse(path){event->when(event){
   XmlPullParser.START_TAG->when(name){
    "t"->inText=true
    "tc"->{tableCell=true;cellBreak=false}
    "tabs"->inTabStops=true
    "tab"->if(!inTabStops)emit("\t")
    "br","cr"->emit("\n")
   }
   XmlPullParser.TEXT->if(inText && !text.isNullOrEmpty()){
    if(cellBreak){emit(" / ");cellBreak=false};emit(text);hasText=true
   }
   XmlPullParser.END_TAG->when(name){
    "t"->inText=false
    "tabs"->inTabStops=false
    "p"->if(tableCell)cellBreak=true else emit("\n")
    "tc"->{tableCell=false;cellBreak=false;emit("\t")}
    "tr"->emit("\n")
   }
  }}
  if(!hasText)emit("（未提取到文字）\n")
 }
 private fun workbook(){
  val shared=mutableListOf<String>()
  if(zip.getEntry("xl/sharedStrings.xml")!=null){
   val value=StringBuilder();var inText=false;var phonetic=false;var sharedChars=0L
   parse("xl/sharedStrings.xml"){event->when(event){
    XmlPullParser.START_TAG->when(name){"si"->value.clear();"rPh"->phonetic=true;"t"->inText=!phonetic}
    XmlPullParser.TEXT->if(inText){
     sharedChars+=text.length
     require(sharedChars<=MAX_SHARED_CHARS){"XLSX 共享字符串表过大，超过安全解析上限"}
     value.append(text)
    }
    XmlPullParser.END_TAG->when(name){
     "si"->{
      require(shared.size<MAX_SHARED_STRINGS){"XLSX 共享字符串条目过多，超过安全解析上限"}
      shared+=value.toString()
     }
     "t"->inText=false
     "rPh"->phonetic=false
    }
   }}
  }
  for((path,title) in orderedParts("xl","workbook","sheet")){
   emit("【工作表：$title】\n")
   var pos="";var type="";var field="";var row=0;var column=0;var first=true;var phonetic=false
   val value=StringBuilder();val formula=StringBuilder()
   parse(path){event->when(event){
    XmlPullParser.START_TAG->when(name){
     "row"->{row=attr("r")?.toIntOrNull()?:row+1;column=0;first=true}
     "c"->{
      pos=attr("r")?:"${columnName(column+1)}$row";type=attr("t").orEmpty()
      column=pos.takeWhile{it in 'A'..'Z'}.fold(0){n,c->n*26+(c-'A'+1)}
      value.clear();formula.clear()
     }
     "rPh"->phonetic=true
     "f","v","t"->if(!phonetic)field=name
    }
    XmlPullParser.TEXT->when(field){"f"->formula.append(text);"v","t"->value.append(text)}
    XmlPullParser.END_TAG->when(name){
     "rPh"->phonetic=false
     "f","v","t"->field=""
     "row"->if(!first)emit("\n")
     "c"->if(value.isNotEmpty() || formula.isNotEmpty()){
      val raw=value.toString()
      val content=when(type){
       "s"->shared.getOrNull(raw.toIntOrNull()?:-1) ?: raw
       "b"->when(raw){"1"->"TRUE";"0"->"FALSE";else->raw}
       else->raw
      }
      val rendered=if(formula.isEmpty())content else "=$formula"+if(content.isEmpty())"" else "（缓存值：$content）"
      emit((if(first)"" else "\t")+"$pos: "+rendered.replace("\n","\\n").replace("\r","\\r"));first=false
     }
    }
   }}
  }
 }
 private fun columnName(n:Int):String=if(n<=0)"" else columnName((n-1)/26)+('A'+(n-1)%26)
 companion object {
  internal const val MAX_PART_BYTES=32L*1024*1024
  internal const val MAX_TOTAL_BYTES=96L*1024*1024
  internal const val MAX_SHARED_STRINGS=200_000
  internal const val MAX_SHARED_CHARS=16_000_000L
 }
}
