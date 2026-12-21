package dev.andcode.core

import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlin.coroutines.coroutineContext

/** Clip a display or tool prefix without leaving half a supplementary character. */
internal fun String.wholePrefix(limit:Int):String {
 val end=minOf(length,limit)
 return substring(0,if(end>0 && this[end-1].isHighSurrogate())end-1 else end)
}

internal fun String.wholeSuffix(limit:Int):String {
 val start=maxOf(0,length-limit)
 return substring(if(start<length && this[start].isLowSurrogate())start+1 else start)
}

/** Only the selected page and a fixed decoder buffer are retained in memory. */
data class FilePage(val text:String,val bytes:Long,val nextLine:Int,val nextColumn:Int,val hasMore:Boolean,val partial:Boolean=hasMore) {
 fun toolText()=buildString {
  append("文件 ").append(bytes).append(if(partial)" 字节；以下为分段读取结果。\n" else " 字节。\n").append(text)
  if(hasMore)append("\n[后续内容：start_line=").append(nextLine).append(", start_column=").append(nextColumn).append("]")
 }
}

/** Installed by the UI for one IO operation, including dispatcher changes. */
val fileProgress = ThreadLocal<((String) -> Unit)?>()

internal suspend fun scanUtf8(file:File,consume:(Char)->Boolean) {
 require(file.isFile){"不是普通文件"}
 val (charset,skip)=probeFileCharset(file)
 openTracked(file,skip).use{scanDecoded(it,charset,consume)}
}
private fun readUpTo(input:InputStream,buffer:ByteArray):Pair<Int,Boolean> {
 var total=0
 while(total<buffer.size){
  val n=input.read(buffer,total,buffer.size-total)
  if(n<0)return total to true
  total+=n
 }
 return total to false
}
private fun probeFileCharset(file:File):Pair<java.nio.charset.Charset,Int> {
 Files.newInputStream(file.toPath(),LinkOption.NOFOLLOW_LINKS).use { input ->
  val buf=ByteArray(16384)
  val (n0,eof0)=readUpTo(input,buf)
  if(n0==0)return Charsets.UTF_8 to 0
  val head=if(n0==buf.size) buf else buf.copyOf(n0)
  detectBom(head)?.let{return it}
  if(head.any{it==0.toByte() || it<0})return chooseCharset(head,eof0,atStart=true)
  if(eof0)return Charsets.UTF_8 to 0
  var scanned=n0
  while(scanned<256*1024){
   val (n,eof)=readUpTo(input,buf)
   if(n==0)return Charsets.UTF_8 to 0
   scanned+=n
   var hasNonAscii=false
   for(i in 0 until n){val b=buf[i];if(b==0.toByte() || b<0){hasNonAscii=true;break}}
   if(hasNonAscii){
    val chunk=if(n==buf.size) buf else buf.copyOf(n)
    return chooseCharset(chunk,eof,atStart=false)
   }
   if(eof)return Charsets.UTF_8 to 0
  }
  return Charsets.UTF_8 to 0
 }
}
private fun openTracked(file:File,skipBytes:Int):InputStream {
 val report = fileProgress.get()
 val raw = Files.newInputStream(file.toPath(),LinkOption.NOFOLLOW_LINKS)
 if(skipBytes>0)raw.skip(skipBytes.toLong())
 if(report == null) return raw
 val size = file.length()
 return object : java.io.FilterInputStream(raw) {
  var count = skipBytes.toLong()
  var next = 0L
  fun advance(n:Int) {
   if (n <= 0) return
   count += n
   if (count >= next || count == size) {
    next = count + 262144L
    report("已读取 $count / $size 字节")
   }
  }
  override fun read() = super.read().also { if (it >= 0) advance(1) }
  override fun read(b:ByteArray,off:Int,len:Int) = super.read(b,off,len).also { advance(it) }
 }
}
private fun detectBom(probe:ByteArray):Pair<java.nio.charset.Charset,Int>? = when {
 probe.size>=3 && (probe[0].toInt() and 0xFF)==0xEF && (probe[1].toInt() and 0xFF)==0xBB && (probe[2].toInt() and 0xFF)==0xBF -> Charsets.UTF_8 to 3
 probe.size>=4 && (probe[0].toInt() and 0xFF)==0xFF && (probe[1].toInt() and 0xFF)==0xFE -> Charsets.UTF_16LE to 2
 probe.size>=4 && (probe[0].toInt() and 0xFF)==0xFE && (probe[1].toInt() and 0xFF)==0xFF -> Charsets.UTF_16BE to 2
 else -> null
}
private fun canTryGb18030(probe:ByteArray,atStart:Boolean):Boolean {
 if(probe.isEmpty() || probe.any{it==0.toByte()})return false
 if(!atStart)return true
 fun starts(vararg bs:Int)=probe.size>=bs.size && bs.indices.all{(probe[it].toInt() and 0xFF)==bs[it]}
 if(starts(0x89,0x50,0x4E,0x47)||starts(0xFF,0xD8,0xFF)||starts(0x47,0x49,0x46,0x38)||starts(0x50,0x4B,0x03,0x04)||starts(0x25,0x50,0x44,0x46)||starts(0x7F,0x45,0x4C,0x46)||starts(0xD0,0xCF,0x11,0xE0)||starts(0xFE,0xED,0xFE,0xED))return false
 return true
}
private fun decodeValid(bytes:ByteArray,len:Int,charset:java.nio.charset.Charset):Boolean = try {
 charset.newDecoder()
  .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
  .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
  .decode(java.nio.ByteBuffer.wrap(bytes,0,len))
 true
} catch(_:java.nio.charset.CharacterCodingException) { false }
private fun chooseCharset(sample:ByteArray,eof:Boolean,atStart:Boolean):Pair<java.nio.charset.Charset,Int> {
 if(atStart)detectBom(sample)?.let{return it}
 if(sample.isEmpty())return Charsets.UTF_8 to 0
 val maxTrim=if(eof) 0 else minOf(3,sample.size-1)
 for(trim in 0..maxTrim){
  if(decodeValid(sample,sample.size-trim,Charsets.UTF_8))return Charsets.UTF_8 to 0
 }
 if(!canTryGb18030(sample,atStart))return Charsets.UTF_8 to 0
 val gb=runCatching{java.nio.charset.Charset.forName("GB18030")}.getOrNull() ?: return Charsets.UTF_8 to 0
 for(trim in 0..maxTrim){
  if(decodeValid(sample,sample.size-trim,gb))return gb to 0
 }
 return Charsets.UTF_8 to 0
}
private suspend fun scanUtf8(input:InputStream,consume:(Char)->Boolean) {
 val buffered=java.io.BufferedInputStream(input,65536)
 buffered.mark(65536)
 val probe=ByteArray(16384)
 val (pn,eof)=readUpTo(buffered,probe)
 val sample=if(pn>0) probe.copyOf(pn) else ByteArray(0)
 buffered.reset()
 val (charset,skip)=chooseCharset(sample,eof,atStart=true)
 if(skip>0)buffered.skip(skip.toLong())
 scanDecoded(buffered,charset,consume)
}
private suspend fun scanDecoded(input:InputStream,charset:java.nio.charset.Charset,consume:(Char)->Boolean) {
 java.io.InputStreamReader(input,charset.newDecoder()).use { reader ->
  val buffer=CharArray(8192)
  while(true) {
   coroutineContext.ensureActive()
   val n=reader.read(buffer);if(n<0)break
   for(i in 0 until n) {
    require(buffer[i]!='\u0000'){"包含 NUL：不是普通 UTF-8 文本"}
    if(!consume(buffer[i]))return
   }
  }
 }
}

suspend fun Workspace.readPage(path:String,startLine:Int=1,maxLines:Int=4000,startColumn:Int=1,maxChars:Int=160000):FilePage {
 val target=if(!path.startsWith("@archives/") && !java.io.File(path).isAbsolute && Regex("""\.zip!/""",RegexOption.IGNORE_CASE).containsMatchIn(path))"@archives/$path" else path
 val f=resolve(target)
 if(path.endsWith(".zip",true) && !path.startsWith("@archives/")) {
  require(pageRangeError(startLine,maxLines,startColumn,maxChars)==null){"读取行列范围无效"}
  val dir="@archives/$path!"
  val nodes=try{directoryListing(dir).entries}catch(e:java.util.zip.ZipException){
   throw IllegalArgumentException("无法打开 ZIP：$path，请检查压缩包完整性及文件名编码",e)
  }
  val preview=buildString {
   append("只读 ZIP 目录 · 用 list_files 浏览 $dir/，用 read_file 或 grep 读取内部文本。\n")
   for(node in nodes.take(minOf(maxLines,32))){
    if(length>=maxChars)break
    append(node.path.substringAfterLast('/'));if(node.directory)append('/');append('\n')
   }
   if(nodes.isEmpty())append("没有可见成员")
   if(nodes.size>minOf(maxLines,32))append("… 更多成员请用 list_files 查看")
  }
  return FilePage(preview.wholePrefix(maxChars),f.length(),1,1,false)
 }
 return readContentPage(f,startLine,maxLines,startColumn,maxChars)
}

internal fun pageRangeError(startLine:Int,maxLines:Int,startColumn:Int,maxChars:Int):String? =
 if(startLine<1 || startColumn<1 || maxLines<1 || maxChars !in 500..200000)
  "读取行列范围无效：start_line、start_column 须至少为 1；max_lines 须为正数" else null

internal suspend fun readContentPage(file:File,startLine:Int,maxLines:Int,startColumn:Int,maxChars:Int):FilePage =
 textPage(file.length(),startLine,maxLines,startColumn,maxChars){consume->DocumentText.scan(file,consume)}

internal suspend fun readStreamPage(input:InputStream,bytes:Long,startLine:Int,maxLines:Int,startColumn:Int,maxChars:Int):FilePage =
 textPage(bytes,startLine,maxLines,startColumn,maxChars){consume->scanUtf8(input,consume)}

internal suspend fun textPageFromString(text:String,bytes:Long,startLine:Int,maxLines:Int,startColumn:Int,maxChars:Int):FilePage =
 textPage(bytes,startLine,maxLines,startColumn,maxChars){consume->
  for(c in text)if(!consume(c))break
 }
private suspend fun textPage(bytes:Long,startLine:Int,maxLines:Int,startColumn:Int,maxChars:Int,scan:suspend ((Char)->Boolean)->Unit):FilePage {
 require(startLine>=1 && startColumn>=1 && maxLines>0 && maxChars in 500..200000){"读取行列范围无效"}
 val output=StringBuilder();var line=1;var column=1;var emittedLines=0
 var prefix=true;var more=false;var found=false
 try { scan page@{ c ->
  // A manually requested column (including search context) may point at the second
  // UTF-16 unit of a code point. Start one unit earlier and label the actual column.
  if(line>startLine || line==startLine && (column>=startColumn || column==startColumn-1 && c.isHighSurrogate())) {
   found=true
   val label=if(!prefix)"" else if(column>1)"$line:$column: " else "$line: "
   val width=if(c.isHighSurrogate())2 else 1
   if(emittedLines>=maxLines || output.length+label.length+width>maxChars){more=true;return@page false}
   if(prefix)output.append(label)
   output.append(c);prefix=c=='\n'
   if(prefix)emittedLines++
  }
  if(c=='\n'){line++;column=1}else column++
  true
 }
 }catch(e:java.nio.charset.CharacterCodingException){
  throw IllegalArgumentException("无法按 UTF-8 读取：文件是二进制或使用了其他编码。文本文件请先转换为 UTF-8。",e)
 }
 require(found || (bytes==0L && startLine==1 && startColumn==1)){"起始行列超出文件范围"}
 return FilePage(output.toString(),bytes,line,column,more,partial=more || startLine>1 || startColumn>1)
}

/** Literal KMP search also finds matches far into a single enormous line. */
internal suspend fun grepFile(file:File,path:String,pattern:String,caseSensitive:Boolean,maxMatches:Int,maxChars:Int,onHit:(CodeHit)->Unit={}):Pair<String,Int> {
 return grepText(path,pattern,caseSensitive,maxMatches,maxChars,onHit){consume->DocumentText.scan(file,consume)}
}
internal suspend fun grepStream(input:InputStream,path:String,pattern:String,caseSensitive:Boolean,maxMatches:Int,maxChars:Int,onHit:(CodeHit)->Unit):Pair<String,Int> =
 grepText(path,pattern,caseSensitive,maxMatches,maxChars,onHit){consume->scanUtf8(input,consume)}

private suspend fun grepText(path:String,pattern:String,caseSensitive:Boolean,maxMatches:Int,maxChars:Int,onHit:(CodeHit)->Unit,scan:suspend ((Char)->Boolean)->Unit):Pair<String,Int> {
 val needle=if(caseSensitive)pattern else pattern.map{it.lowercaseChar()}.joinToString("")
 val failure=IntArray(needle.length)
 for(i in 1 until needle.length){var j=failure[i-1];while(j>0 && needle[i]!=needle[j])j=failure[j-1];if(needle[i]==needle[j])j++;failure[i]=j}
 val out=StringBuilder();val recent=java.util.ArrayDeque<Char>();var snippet:StringBuilder?=null
 var matched=false;var line=1L;var position=0L;var matchColumn=0L;var k=0;var suffix=0;var matches=0
 fun flush():Boolean {
  if(matched){
   val header="$path:$line:$matchColumn: "
   val raw=snippet.toString().trimEnd('\r')
   val excerpt=raw.trimStart{it.isLowSurrogate()}.trimEnd{it.isHighSurrogate()}
   onHit(CodeHit(path,line.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),matchColumn.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),excerpt))
   val row=header+excerpt+"\n"
   val space=maxChars-out.length
   if(row.length<=space)out.append(row)
   else if(space>0){
    // Preserve the budget signal for callers even if the last slot splits a pair.
    out.append(row,0,space)
    if(out.last().isHighSurrogate())out[out.lastIndex]='…'
   }
   matches++
  }
  return matches<maxMatches && out.length<maxChars
 }
 scan { c ->
  if(c=='\n') {
   val keep=flush();line++;position=0;k=0;matched=false;snippet=null;suffix=0;recent.clear();keep
  } else {
   position++
   if(matched){if(suffix<120){snippet!!.append(c);suffix++};if(suffix>=120 && matches+1>=maxMatches){flush();false}else true}
   else {
    recent.addLast(c);if(recent.size>380)recent.removeFirst()
    val normalized=if(caseSensitive)c else c.lowercaseChar()
    while(k>0 && normalized!=needle[k])k=failure[k-1]
    if(normalized==needle[k])k++
    if(k==needle.length){matched=true;matchColumn=position-needle.length+1;snippet=StringBuilder().apply{recent.forEach{append(it)}};k=0}
    true
   }
  }
 }
 if(matched && matches<maxMatches && out.length<maxChars)flush()
 return out.toString() to matches
}
