package dev.andcode.core

import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/** Commands get a bounded, filtered copy, never a writable Android storage path. */
class CandidateSnapshot private constructor(
 private val memory:ByteArray?, private val archive:File?, val files:Int,
 val bytes:Long, val patchIds:List<String>, val digest:String,
):Closeable {
 constructor(zip:ByteArray,files:Int,bytes:Long,patchIds:List<String>):this(
  zip,null,files,bytes,patchIds,MessageDigest.getInstance("SHA-256").digest(zip).hexDigest())
 internal constructor(archive:File,files:Int,bytes:Long,patchIds:List<String>,digest:String):this(
  null,archive,files,bytes,patchIds,digest)
 val compressedBytes=memory?.size?.toLong() ?: requireNotNull(archive).length()
 fun openZip():InputStream=memory?.inputStream() ?: requireNotNull(archive).inputStream()
 // Kept for small in-memory fixtures. Uploads always use openZip().
 internal val zip:ByteArray get()=requireNotNull(memory) { "大型快照请使用 openZip()" }
 override fun close(){ archive?.delete() }
}
private fun ByteArray.hexDigest()=joinToString(""){"%02x".format(it)}

object CandidateArchive {
 const val MAX_BYTES=512*1024*1024
 const val MAX_ZIP_BYTES=MAX_BYTES+16*1024*1024
 internal const val MEMORY_BYTES=4*1024*1024
 private const val BLOCK=64*1024
 private const val MAX_FILES=100_000
 internal fun isKeystoreName(name:String):Boolean {
  val n=name.lowercase()
  return n.endsWith(".keystore") || n.endsWith(".jks") || ".keystore." in n || ".jks." in n
 }
 private fun uploadDenied(path:String,externalRunner:Boolean=false)=path.split('/').any{
  val n=it.lowercase()
  n in setOf("local.properties","credentials") || n.endsWith(".pfx") || (externalRunner && isKeystoreName(n))
 }
 suspend fun create(workspace:Workspace,patches:List<PatchDraft>,forbidden:List<String> = emptyList(),externalRunner:Boolean=false):CandidateSnapshot {
  val rootPath=workspace.root.canonicalFile.toPath()
  val workspacePatches=patches.mapNotNull{p->
   if(!java.io.File(p.path).isAbsolute) p
   else {
    val file=runCatching{workspace.resolve(p.path)}.getOrNull() ?: return@mapNotNull null
    val resolved=runCatching{file.canonicalFile.toPath()}.getOrElse{file.toPath().normalize()}
    if(resolved.startsWith(rootPath) && resolved!=rootPath) p.copy(path=rootPath.relativize(resolved).toString().replace('\\','/'))
    else null
   }
  }
  require(workspacePatches.map{it.path}.distinct().size==workspacePatches.size){"候选补丁存在同路径冲突，请先修订或处理重复补丁"}
  require(workspacePatches.none{uploadDenied(it.path,externalRunner)}){
   if(externalRunner && workspacePatches.any{p->p.path.split('/').any(::isKeystoreName)})"外部运行端不上传签名密钥文件（.keystore/.jks）"
   else "运行端不上传本机配置或凭据补丁"
  }
  val changes=workspacePatches.associateBy { it.path }
  val seen=mutableSetOf<String>()
  val secrets=forbidden.filter { it.length>=8 }.distinct().map { it.toByteArray() }
  val overlap=(secrets.maxOfOrNull { it.size } ?: 1)-1
  val buffer=ByteArray(BLOCK+overlap)
  val hash=MessageDigest.getInstance("SHA-256")
  var total=0L
  // java.io.tmpdir is the app's private cache on Android, not the selected project.
  val tmp=Files.createTempFile("andcode-candidate-",".zip").toFile()
  var transferred=false
  try {
   val raw=tmp.outputStream().buffered(BLOCK)
   val bounded=object:OutputStream() {
    var written=0L
    override fun write(b:Int){ checkRoom(1);raw.write(b) }
    override fun write(b:ByteArray,off:Int,len:Int){ checkRoom(len);raw.write(b,off,len) }
    private fun checkRoom(n:Int){
     written+=n
     require(written<=MAX_ZIP_BYTES){"压缩候选副本超过 ${MAX_ZIP_BYTES/1024/1024} MiB"}
    }
    override fun close()=raw.close()
   }
   ZipOutputStream(DigestOutputStream(bounded,hash)).use { zip ->
    zip.setLevel(java.util.zip.Deflater.BEST_SPEED)
    suspend fun add(path:String,input:InputStream) {
     require(seen.add(path) && seen.size<=MAX_FILES){"快照包含重复路径或超过 $MAX_FILES 个文件"}
     require(path.length<=2048 && path.none { it.code<32 }){"候选路径无效"}
     require(forbidden.none { it.length>=8 && path.contains(it) }){"候选路径包含连接密钥"}
     zip.putNextEntry(ZipEntry(path).apply { time=0 })
     var carry=0
     while(true) {
      coroutineContext.ensureActive()
      val n=input.read(buffer,carry,BLOCK)
      if(n<0) break
      total+=n
      require(total<=MAX_BYTES){"命令候选副本超过 ${MAX_BYTES/1024/1024} MiB，请选择更小的工作目录"}
      // Include the previous suffix when scanning, but never write those bytes twice.
      val end=carry+n
      require(secrets.none { buffer.containsSlice(it,end) }){"候选副本包含连接密钥，已拒绝上传"}
      zip.write(buffer,carry,n)
      carry=minOf(overlap,end)
      if(carry>0) buffer.copyInto(buffer,0,end-carry,end)
     }
     zip.closeEntry()
    }
    val traversal=workspace.visitProjectFiles(changes.keys) { path ->
     coroutineContext.ensureActive()
     if(uploadDenied(path,externalRunner))return@visitProjectFiles true
     val patch=changes[path]
     if(patch!=null) {
      require(sha(workspace.snapshot(path))==patch.baseHash){"候选补丁基线已变化：$path"}
      patch.after.byteInputStream().use { add(path,it) }
     } else {
      val f=workspace.resolve(path)
      require(f.length()<=MAX_BYTES-total){"命令候选副本超过 ${MAX_BYTES/1024/1024} MiB，请缩小工作目录"}
      Files.newInputStream(f.toPath(),LinkOption.NOFOLLOW_LINKS).use { add(path,it) }
     }
     true
    }
    require(traversal.complete){"目录枚举不完整，未提交执行：${traversal.description()}"}
    for(p in workspacePatches.filter { it.path !in seen }) {
     require(workspace.snapshot(p.path)==null && p.before==null){"候选新增文件基线已变化：${p.path}"}
     p.after.byteInputStream().use { add(p.path,it) }
    }
   }
   coroutineContext.ensureActive()
   val ids=workspacePatches.map { it.id }
   if(tmp.length()<=MEMORY_BYTES) return CandidateSnapshot(tmp.readBytes(),seen.size,total,ids)
   val result=CandidateSnapshot(tmp,seen.size,total,ids,hash.digest().hexDigest())
   transferred=true
   return result
  } finally { if(!transferred) tmp.delete() }
 }
 private fun ByteArray.containsSlice(needle:ByteArray,end:Int):Boolean {
  outer@for(i in 0..end-needle.size) {
   if(this[i]!=needle[0])continue
   for(j in 1 until needle.size)if(this[i+j]!=needle[j])continue@outer
   return true
  }
  return false
 }
}

data class CommandRequest(
 val id:String=newId(),
 val command:String,
 val directory:String=".",
 val timeoutSeconds:Int=DEFAULT_TIMEOUT_SECONDS,
 val saveOutputs:List<String> = emptyList(),
) {
 init {
  require(id.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))){"命令 ID 无效"}
  require(command.isNotBlank() && command.none{it=='\u0000'}){"命令不能为空或含 NUL"}
  require(timeoutSeconds in 1..MAX_TIMEOUT_SECONDS){"命令超时须为 1–${MAX_TIMEOUT_SECONDS} 秒"}
  require(directory=="." || validRelativePath(directory)){"命令目录须为项目相对路径"}
  require(saveOutputs.size<=MAX_SAVE_OUTPUTS){"单次命令最多写回 $MAX_SAVE_OUTPUTS 个产物"}
  require(saveOutputs.distinct().size==saveOutputs.size){"save_outputs 包含重复路径"}
  require(saveOutputs.all(::validRelativePath)){"save_outputs 须为项目相对路径且不能包含凭据路径"}
 }
 companion object {
  const val DEFAULT_TIMEOUT_SECONDS=900
  const val MAX_TIMEOUT_SECONDS=7200
  const val MAX_SAVE_OUTPUTS=32
  fun validRelativePath(path:String):Boolean {
   if(path.isBlank() || path.length>2048 || path.startsWith('/') || '\\' in path)return false
   if(path.any{c->c.code<32 || c.code in 127..159 || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069'})return false
   return path.split('/').none{it in setOf("..",".","") || Workspace.sensitive(it)}
  }
 }
}
interface CodingRuntime {
 suspend fun run(request:CommandRequest,patches:List<PatchDraft>,output:suspend(String)->Unit):String
}


