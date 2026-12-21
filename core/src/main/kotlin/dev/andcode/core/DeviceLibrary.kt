package dev.andcode.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Absolute-looking IDs cannot collide with a valid project-relative path in an existing Room draft. */
data class DeviceRef(val volume:String,val path:String){
 init {require(validVolume(volume));require(safePath(path) && path.isNotEmpty()){"手机文件路径无效或受保护"}}
 val key get()="$PREFIX$volume/$path"
 val label get()=(if(volume=="primary")"手机" else "存储卡 $volume")+" · "+path
 companion object {
  const val PREFIX="/@device/"
  fun isDevice(id:String)=id.startsWith(PREFIX)
  fun validVolume(id:String)=id.matches(Regex("[a-zA-Z0-9_-]{1,80}"))
  fun parse(id:String):DeviceRef {require(isDevice(id)){"不是手机文件引用"};val body=id.removePrefix(PREFIX);require('/' in body);return DeviceRef(body.substringBefore('/'),body.substringAfter('/'))}
  fun label(id:String)=if(ImageReference.isStored(id)) (if(ImageReference.video(id))"相册视频" else "相册图片") else if(isDevice(id))runCatching{parse(id).label}.getOrDefault("无效的手机文件引用") else id
  fun safePath(path:String):Boolean {
   if(path.isEmpty())return true
   if(path.length>4096 || '\\' in path || path.any{it.code<32 || it.code in 127..159 || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069'})return false
   val parts=path.split('/')
   if(parts.any{it.isEmpty() || it=="." || it==".." || Workspace.sensitive(it) || it.equals(".android_secure",true)})return false
   if(parts.dropLast(1).any{Workspace.generatedDirectory(it)})return false
   return !(parts[0].equals("Android",true) && parts.getOrNull(1)?.lowercase() in setOf("data","obb","sandbox"))
  }
 }
}
data class DeviceVolume(val id:String,val label:String,val root:File)
data class DeviceListing(val hits:List<FileHit>,val matched:Int,val examined:Int,val issues:Int,val limited:Boolean,val recursive:Boolean)
interface SelectedDeviceReader {
 suspend fun page(ref:DeviceRef,startLine:Int,maxLines:Int,startColumn:Int,maxChars:Int):FilePage
 suspend fun grep(ref:DeviceRef,pattern:String,caseSensitive:Boolean,maxMatches:Int,maxChars:Int):Pair<String,Int>
}
/** Read-only capability. No public method exposes a resolved file, output stream or mutable Workspace. */
class DeviceLibrary(private val permitted:()->Boolean,private val mounted:()->List<DeviceVolume>):SelectedDeviceReader {
 private fun checkAccess(){require(permitted()){"手机文件读取未授权或已撤销，请重新授权"}}
 private fun root(id:String):File {checkAccess();require(DeviceRef.validVolume(id));val f=mounted().firstOrNull{it.id==id}?.root?:error("存储卷已卸载，请重新选择文件");require(f.isDirectory){"存储卷不可用"};return f.canonicalFile}
 private fun resolve(base:File,path:String):File {
  require(DeviceRef.safePath(path)){"无法访问此路径"};var f=base
  if(path.isNotEmpty())for(part in path.split('/')){f=File(f,part);require(!Files.isSymbolicLink(f.toPath())){"不允许读取符号链接"}}
  require(f.canonicalFile==f && f.toPath().startsWith(base.toPath())){"路径超出存储卷"}
  return f
 }
 /** Resolve a device reference to its canonical absolute path on mounted storage, or null if unavailable. */
 fun resolveFilePath(ref:DeviceRef):String? = runCatching {
  resolve(root(ref.volume),ref.path).canonicalPath
 }.getOrNull()
 /** Resolve a mounted volume and relative directory to its canonical absolute path, or null if unavailable. */
 fun resolveDirPath(volume:String,scope:String):String? = runCatching {
  val base=root(volume)
  val target=resolve(base,scope)
  require(target.isDirectory)
  target.canonicalPath
 }.getOrNull()
 /** Copy a user-selected file without exposing its path or granting write access to the source. */
 suspend fun copyTo(ref:DeviceRef,out:java.io.OutputStream){
  val file=resolve(root(ref.volume),ref.path)
  require(Files.isRegularFile(file.toPath(),NOFOLLOW_LINKS)){"文件不可用"}
  Files.newInputStream(file.toPath(),NOFOLLOW_LINKS).use{input->
   val buffer=ByteArray(65536)
   while(true){
    coroutineContext.ensureActive()
    val count=input.read(buffer);if(count<0)break
    out.write(buffer,0,count)
   }
  }
  checkAccess()
 }
 /** Resolve only the outer file against the mounted volume, never the virtual member. */
 internal suspend fun <T> withArchive(ref:DeviceRef,block:suspend (String)->T):T {
  require(GlobalFileAccess.isArchiveName(ref.path))
  val file=resolve(root(ref.volume),ref.path)
  require(Files.isRegularFile(file.toPath(),NOFOLLOW_LINKS)){"归档不可用：${ref.label}"}
  return block(file.path).also{checkAccess()}
 }
 override suspend fun page(ref:DeviceRef,startLine:Int,maxLines:Int,startColumn:Int,maxChars:Int):FilePage {
  if(GlobalFileAccess.isArchiveName(ref.path))return withArchive(ref){path->
   val listing=GlobalFileAccess.listDirectory(path,16,0)
   val root=kotlinx.serialization.json.Json.parseToJsonElement(listing) as kotlinx.serialization.json.JsonObject
   val preview=buildString {
    append("只读归档 · 用 list_files 浏览 ").append(ref.key).append("!/，用 read_file 或 grep 读取内部文本。\n")
    for(item in root.array("items")){
     val node=item as kotlinx.serialization.json.JsonObject
     append(node.text("name"));if(node.text("type")=="dir")append('/')
     append('\n')
    }
    if(root["next_offset"]!=null)append("… 更多成员请用 list_files 查看")
   }
   FilePage(preview.wholePrefix(maxChars),File(path).length(),1,1,false)
  }
  val file=resolve(root(ref.volume),ref.path);return readContentPage(file,startLine,maxLines,startColumn,maxChars).also{checkAccess()}
 }
 override suspend fun grep(ref:DeviceRef,pattern:String,caseSensitive:Boolean,maxMatches:Int,maxChars:Int):Pair<String,Int> {
  require(pattern.isNotEmpty()&&'\n' !in pattern&&'\r' !in pattern);require(maxMatches>0&&maxChars in 1..45000)
  return grepFile(resolve(root(ref.volume),ref.path),ref.key,pattern,caseSensitive,maxMatches,maxChars).also{checkAccess()}
 }
 /** Directory browsing reads one level. Only an explicit search walks descendants. No index is uploaded or stored. */
 suspend fun list(volume:String,scope:String,query:String,limit:Int=300,budget:Int=120_000):DeviceListing {
  require(limit in 1..2000 && budget in 1..300_000);require(query.length<=240);val base=root(volume);val start=resolve(base,scope);require(start.isDirectory){"该目录已移动或不可用"}
  val recursive=query.isNotBlank();val matches=BestHits(limit,if(recursive)FileRelevance.best else FileRelevance.browse);val matcher=FileRelevance.Query(query)
  var examined=0;var issues=0;var limited=false
  fun project(dir:File)=PROJECT_FILES.any{File(dir,it).let{m->Files.isRegularFile(m.toPath(),NOFOLLOW_LINKS) || (it==".git" && Files.isDirectory(m.toPath(),NOFOLLOW_LINKS))}}
  suspend fun walk(dir:File,prefix:String,depth:Int,inProject:Boolean){
   coroutineContext.ensureActive();checkAccess();if(depth>64){limited=true;return}
   // Recheck directory ancestors on each descent; never follow links in a mounted volume.
   try {resolve(base,prefix);Files.newDirectoryStream(dir.toPath()).use{children->for(entry in children){
    coroutineContext.ensureActive();if(examined>=budget){limited=true;break};examined++;if(examined%256==0)checkAccess()
    val name=entry.fileName.toString();val path=if(prefix.isEmpty())name else "$prefix/$name";if(!DeviceRef.safePath(path))continue
    val attrs=try{Files.readAttributes(entry,BasicFileAttributes::class.java,NOFOLLOW_LINKS)}catch(_:IOException){issues++;continue}
    if(attrs.isSymbolicLink || (!attrs.isDirectory&&!attrs.isRegularFile))continue
    if(attrs.isDirectory && Workspace.generatedDirectory(name))continue
    val isProject=attrs.isDirectory && project(entry.toFile());matcher.hit(path,attrs.isDirectory,inProject||isProject,isProject)?.let(matches::add)
    if(recursive && attrs.isDirectory && examined<budget)walk(entry.toFile(),path,depth+1,inProject||isProject) else if(recursive&&attrs.isDirectory&&examined>=budget)limited=true
   }}}catch(e:CancellationException){throw e}catch(e:Exception){checkAccess();if(depth==0)throw IOException("目录不可读：${prefix.ifEmpty{"存储卷根目录"}}",e);issues++}
  }
  var ancestor=start;var inherited=false;while(ancestor!=base){if(project(ancestor)){inherited=true;break};ancestor=ancestor.parentFile?:break}
  walk(start,scope,0,inherited);checkAccess();return DeviceListing(matches.results(),matches.count,examined,issues,limited,recursive)
 }
 companion object{private val PROJECT_FILES=listOf("settings.gradle.kts","settings.gradle",".git","package.json","Cargo.toml","pyproject.toml","go.mod","pom.xml","CMakeLists.txt","pubspec.yaml","gradlew")}
}
