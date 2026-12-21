package dev.andcode.core

import java.io.File
import java.io.DataInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.ZipFile

/** Read-only virtual view of ZIP files anywhere inside the selected workspace. */
internal class WorkspaceArchives(
 private val root:File,
 private val delegate:WorkspaceSource?,
 private val resolveZip:(String)->File
) {
 // Normal directory listing reads metadata only. Entering the virtual tree may list
 // the corresponding source directory. Only entering a particular ZIP needs its bytes.
 fun entries(directory:String,includeSourceZips:Boolean=false):List<WorkspaceNode>? {
  if(directory=="@archives" || directory.startsWith("@archives/")) {
   val archive=parse(directory)
   if(archive==null)return archiveDirectoryEntries(directory,includeSourceZips)
   val zip=ZipFile(archive.file)
   return try {
    val prefix=archive.inner.trim('/').let{if(it.isEmpty())"" else "$it/"}
    val children=linkedMapOf<String,Boolean>();val seen=hashSetOf<String>();val all=zip.entries()
    var scanned=0;var nameBytes=0L
    while(all.hasMoreElements()) {
     val name=all.nextElement().name
     scanned++;nameBytes+=name.length.toLong()*2L
     require(scanned<=MAX_ARCHIVE_ENTRIES && nameBytes<=MAX_ARCHIVE_NAME_BYTES){"归档目录条目过多或路径总长超出上限，已中止枚举"}
     if(!safeName(name) || !seen.add(name) || !name.startsWith(prefix) || name==prefix)continue
     val rest=name.removePrefix(prefix).trimEnd('/')
     if(rest.isEmpty())continue
     val child=rest.substringBefore('/')
     val isDir='/' in rest || name.endsWith('/')
     if(child !in children) {
      require(children.size<MAX_DIR_CHILDREN){"归档单层目录子项超过上限，已中止枚举"}
      children[child]=isDir
     } else if(isDir) {
      children[child]=true
     }
    }
    children.map{WorkspaceNode(it.key,it.value)}
   } finally {zip.close()}
  }
  if(directory.isEmpty()) {
   val base=delegate?.entries(directory)
   val local=root.listFiles() ?: return null
   val zipFiles=local.filter{it.isFile && it.extension.equals("zip",true) && !Workspace.sensitive(it.name)}
   val sourceZip=includeSourceZips && base.orEmpty().any{!it.directory && it.name.endsWith(".zip",true) && !Workspace.sensitive(it.name)}
   if(!sourceZip && zipFiles.isEmpty() && archiveFiles().isEmpty())return base
   return (base.orEmpty()+WorkspaceNode("@archives",true)).distinctBy{it.name}
  }
  return delegate?.entries(directory)
 }

 private fun archiveDirectoryEntries(directory:String,includeSourceZips:Boolean):List<WorkspaceNode> {
  val suffix=if(directory=="@archives")"" else directory.removePrefix("@archives/").trimEnd('/')
  if(suffix.isNotEmpty() && suffix.split('/').any{it.isBlank() || it=="." || it==".." || Workspace.sensitive(it)})return emptyList()
  val prefix=if(suffix.isEmpty())"" else "$suffix/"
  val children=linkedMapOf<String,Boolean>()
  if(includeSourceZips && delegate!=null && suffix.substringBefore('/')!="@archives"){
   val local=File(root,suffix)
   for(node in delegate.entries(suffix).orEmpty()){
    val name=node.name
    if(!safeName(name) || '/' in name || internalTemporary(name) || Workspace.generatedDirectory(name))continue
    if(suffix.isEmpty() && name=="@archives")continue
    val overlay=File(local,name)
    if(Files.isSymbolicLink(overlay.toPath()) || (overlay.exists() && overlay.isDirectory!=node.directory))continue
    if(node.directory)children[name]=true else if(name.endsWith(".zip",true))children["$name!"]=true
   }
  }
  for(file in archiveFiles()) {
   val relative=root.toPath().relativize(file.toPath()).toString().replace('\\','/')
   if(!relative.startsWith(prefix))continue
   val rest=relative.removePrefix(prefix)
   if(rest.isEmpty())continue
   val hasMore='/' in rest
   val child=rest.substringBefore('/')
   val isArchive=!hasMore && child.equals(rest,true)
   val name=if(isArchive)"$child!" else child
   children[name]=true
  }
  return children.toSortedMap().map{WorkspaceNode(it.key,it.value)}
 }

 private fun archiveFiles():List<java.io.File> {
  val found=mutableListOf<java.io.File>();val queue=ArrayDeque<Pair<java.io.File,Int>>();queue.add(root to 0)
  while(queue.isNotEmpty() && found.size<MAX_ARCHIVES) {
   val (directory,depth)=queue.removeFirst();if(depth>MAX_DEPTH || Files.isSymbolicLink(directory.toPath()))continue
   val children=directory.listFiles()?.sortedBy{it.name}?:continue
   for(file in children) {
    if(depth==0 && file.name=="@archives")continue
    if(Files.isSymbolicLink(file.toPath()) || Workspace.sensitive(file.name) || Workspace.generatedDirectory(file.name) || WorkspaceArchives.internalTemporary(file.name))continue
    if(file.isFile && file.extension.equals("zip",true))found+=file
    else if(file.isDirectory && found.size<MAX_ARCHIVES)queue.add(file to depth+1)
   }
  }
  return found
 }

 fun open(path:String):InputStream? {
  val archive=parse(path) ?: return delegate?.open(path)
  if(archive.inner.isBlank() || archive.inner.endsWith('/'))return null
  val zip=ZipFile(archive.file)
  val entry=zip.getEntry(archive.inner) ?: run{zip.close();return null}
  if(entry.isDirectory || entry.size<0 || entry.size>MAX_ENTRY_BYTES){zip.close();return null}
  val stream=try{zip.getInputStream(entry)}catch(error:Exception){zip.close();throw error}
  return object:FilterInputStream(stream) {
   private var bytes=0L
   override fun read():Int {val value=super.read();if(value>=0)count(1);return value}
   override fun read(buffer:ByteArray,offset:Int,length:Int):Int {val n=super.read(buffer,offset,length);if(n>0)count(n);return n}
   private fun count(n:Int){bytes+=n;require(bytes<=MAX_ENTRY_BYTES){"ZIP 内文件超过 512 MiB 读取上限"}}
   override fun close(){try{super.close()}finally{zip.close()}}
  }
 }
 // Older workspaces also contain materialized previews. A name alone cannot
 // establish that a private file is a cache: compare bytes, including EOF.
 suspend fun unchangedMember(path:String,local:File):Boolean {
  return try {
   val archive=parse(path)?:return false
   if(archive.inner.isEmpty())return false
   ZipFile(archive.file).use{zip->
    val entry=zip.getEntry(archive.inner)?:return false
    if(entry.isDirectory || entry.size!=local.length() || entry.size>MAX_ENTRY_BYTES)return false
    DataInputStream(Files.newInputStream(local.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)).use{copy->
     zip.getInputStream(entry).use{source->
      val a=ByteArray(32*1024);val b=ByteArray(a.size)
      while(true){
       coroutineContext.ensureActive()
       val n=source.read(a);if(n<0)break
       copy.readFully(b,0,n)
       for(i in 0 until n)if(a[i]!=b[i])return false
      }
      copy.read()==-1
     }
    }
   }
  }catch(e:CancellationException){throw e}catch(_:java.io.IOException){false}
 }
 private data class ArchivePath(val file:java.io.File,val inner:String)
 private fun parse(path:String):ArchivePath? {
  if(!path.startsWith("@archives/"))return null
  val marker=archiveMarker(path)?:return null
  val relative=path.substring("@archives/".length,marker)
  if(relative.substringBefore('/')=="@archives" || !safeName(relative) || relative.split('/').any{it.isBlank()})return null
  val inner=if(path.length==marker+1)"" else path.substring(marker+2)
  if(inner.isNotEmpty() && (!safeName(inner) || inner.split('/').any{it.isBlank()}))return null
  // Workspace resolves the physical ZIP through the same private-overlay / SAF path
  // as any other file. This also serializes concurrent first reads of a single ZIP.
  val file=resolveZip(relative)
  require(file.isFile){"归档文件不存在或不可读：$relative"}
  return ArchivePath(file,inner)
 }
 private fun safeName(name:String)=name.isNotBlank() && !name.startsWith('/') && '\\' !in name && name.split('/').none{it in setOf(".","..") || Workspace.sensitive(it)} && name.none{it.code<32}
 companion object {
  private const val MAX_ENTRY_BYTES=512L*1024*1024
  private const val MAX_ARCHIVES=10000
  private const val MAX_ARCHIVE_ENTRIES=100_000
  private const val MAX_ARCHIVE_NAME_BYTES=16L*1024*1024
  private const val MAX_DIR_CHILDREN=20_000
  private val zipEnd=Regex("""\.zip!(?=/|$)""",RegexOption.IGNORE_CASE)
  fun archiveMarker(path:String):Int?=if(path.startsWith("@archives/"))zipEnd.find(path)?.range?.last else null

  // A literal prefix that cannot reach this virtual root must not open its ZIP.
  fun inSearchScope(archiveRoot:String,scope:String):Boolean {
   if(scope.isBlank())return true
   if('/' !in scope)return '*' in scope || '?' in scope
   val prefix=scope.takeWhile{it!='*' && it!='?'}
   val directory="$archiveRoot/"
   if(!prefix.startsWith(directory) && !directory.startsWith(prefix))return false
   val marker=archiveMarker(scope)?:return true
   return globMatches(scope.take(marker+1),archiveRoot)
  }
  private const val MAX_DEPTH=64
  private fun internalTemporary(name:String)=name.startsWith(".source-")||name.startsWith(".import-")||name.startsWith(".patch-")
 }
}
