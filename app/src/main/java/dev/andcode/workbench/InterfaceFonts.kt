package dev.andcode.workbench

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class InstalledInterfaceFont(val path:String,val name:String,val catalogId:String="")

/** App-private, content-addressed fonts: a replacement never reuses a loaded font cache key. */
internal class InterfaceFonts(private val directory:File){
 fun entries():List<InstalledInterfaceFont> = directory.listFiles().orEmpty()
  .filter{it.isFile&&it.extension.lowercase() in setOf("ttf","otf")}
  .mapNotNull{file->val name=runCatching{File(directory,file.name+".name").takeIf{it.isFile&&it.length()<=1024}?.readText()?.take(80)}.getOrNull()?:return@mapNotNull null;InstalledInterfaceFont(file.absolutePath,name,runCatching{File(directory,file.name+".catalog").takeIf{it.isFile&&it.length()<100}?.readText().orEmpty()}.getOrDefault(""))}
  .sortedBy{it.name.lowercase()}

 fun install(name:String,input:InputStream,catalogId:String="",checkTypeface:(File)->Unit):InstalledInterfaceFont {
  val extension=name.substringAfterLast('.',"").lowercase()
  require(extension in setOf("ttf","otf")){"请选择 TTF 或 OTF 字体文件"}
  check(directory.isDirectory||directory.mkdirs()){"无法创建字体目录"}
  val temporary=File.createTempFile("font-",".tmp",directory)
  try {
   val digest=MessageDigest.getInstance("SHA-256")
   input.use{source->temporary.outputStream().use{target->
    var bytes=0L;val buffer=ByteArray(32*1024)
    while(true){val count=source.read(buffer);if(count<0)break;bytes+=count;require(bytes<=MAX_BYTES){"字体文件不能超过 32 MiB"};digest.update(buffer,0,count);target.write(buffer,0,count)}
    target.fd.sync()
   }}
   validate(temporary);checkTypeface(temporary)
   val hash=digest.digest().joinToString(""){"%02x".format(it)}
   val destination=File(directory,"$hash.$extension")
   val label=name.substringBeforeLast('.',name).trim().take(80).ifBlank{"自定义字体"}
   if(!destination.exists()){
    try{Files.move(temporary.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE)}
    catch(_:java.nio.file.AtomicMoveNotSupportedException){Files.move(temporary.toPath(),destination.toPath())}
   }
   File(directory,"$hash.$extension.name").writeText(label)
   if(catalogId.isNotBlank())File(directory,destination.name+".catalog").writeText(catalogId)
   return InstalledInterfaceFont(destination.absolutePath,label,catalogId)
  }finally{temporary.delete()}
 }

 fun remove(path:String){
  val font=entries().firstOrNull{it.path==path}?:return
  val file=File(font.path)
  check(file.delete()||!file.exists()){"字体删除失败，请重试"}
  File(directory,file.name+".name").delete()
  File(directory,file.name+".catalog").delete()
 }

 companion object {
  const val MAX_BYTES=32L*1024*1024
  /** Reject malformed SFNT directories before passing an imported font to the platform parser. */
  fun validate(file:File){
   require(file.length() in 28..MAX_BYTES){"字体文件内容无效"}
   RandomAccessFile(file,"r").use{source->
    val signature=source.readInt()
    require(signature==0x00010000||signature==0x4f54544f){"文件不是有效的 TTF 或 OTF 字体"}
    val count=source.readUnsignedShort();source.skipBytes(6)
    require(count in 1..256&&12L+16L*count<=file.length()){"字体目录已损坏"}
    val tags=mutableSetOf<Int>()
    repeat(count){
     val tag=source.readInt();source.readInt()
     val offset=source.readInt().toLong() and 0xffffffffL;val size=source.readInt().toLong() and 0xffffffffL
     require(tags.add(tag)&&offset>=12L+16L*count&&offset<=file.length()&&size<=file.length()-offset){"字体数据不完整"}
    }
    require(tags.containsAll(setOf(0x636d6170,0x68656164,0x6e616d65))){"字体缺少字符或名称信息"}
   }
  }
 }
}
