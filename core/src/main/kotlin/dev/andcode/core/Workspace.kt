package dev.andcode.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

class Workspace(val root: File, private val source:WorkspaceSource?=null, val editScope:EditScope=EditScope.EMPTY) {
 init { require(root.isDirectory) { "工作区目录不存在" } }
 private val base = root.canonicalFile.toPath()
 private val archiveSource=WorkspaceArchives(root,source,::materialize)
 private fun safeResolve(path:String):File {
  require(path.isNotBlank()) { "仅允许项目内的相对路径" }
  if(File(path).isAbsolute) {
   if(editScope.hasAny) return editScope.resolveAuthorized(path)
   throw IllegalArgumentException("仅允许项目内的相对路径")
  }
  require(path.none { it.code < 32 || it.code in 127..159 || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }) { "路径包含控制字符" }
  val components=path.replace('\\','/').split('/')
  require(components.none { it == ".." || sensitive(it) }) { "禁止路径穿越或访问凭据文件" }
  val p=base.resolve(components.joinToString("/")).normalize()
  require(p.startsWith(base) && p != base) { "不能访问工作区外路径" }
  var current=base
  for (part in base.relativize(p)) {
   current=current.resolve(part)
   require(!Files.isSymbolicLink(current)) { "不允许符号链接，防止访问工作区外文件" }
  }
  require(p.toFile().canonicalFile.toPath().startsWith(base)) { "文件越界" }
  return p.toFile()
 }
 @Synchronized private fun materialize(path:String):File {
  val target=safeResolve(path)
  if(target.exists() || File(path).isAbsolute)return target
  val input=archiveSource.open(path) ?: return target
  target.parentFile?.mkdirs();safeResolve(path)
  val temp=File.createTempFile(".source-",".tmp",target.parentFile)
  try {
   input.use { stream -> temp.outputStream().use { out ->
    val buffer=ByteArray(64*1024);var total=0L
    while(true){val n=stream.read(buffer);if(n<0)break;total+=n
     require(total>=0 && root.usableSpace>n.toLong()+64L*1024*1024){"工作副本可用空间不足，未复制文件：$path"}
     out.write(buffer,0,n)
    };out.fd.sync()
   } }
   require(!Files.isSymbolicLink(target.toPath())){"不允许覆盖符号链接"}
   try{Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)}
   catch(_:java.nio.file.AtomicMoveNotSupportedException){Files.move(temp.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING)}
  }finally{temp.delete()}
  return safeResolve(path)
 }
 fun resolve(path:String):File=materialize(path)
 // The browser needs an entry point before we know which SAF subfolders contain
 // ZIPs. Keep directoryListing itself a faithful single-directory metadata query.
 suspend fun browseDirectory(directory:String="."):WorkspaceDirectory {
  val page=directoryListing(directory)
  if(source==null || directory !in setOf("",".","./") || page.entries.none{it.directory} || page.entries.any{it.path=="@archives"})return page
  return page.copy(entries=listOf(WorkspaceEntry("@archives",true))+page.entries)
 }
 suspend fun directoryListing(directory:String="."):WorkspaceDirectory {
  val normalized=if(directory in setOf("",".","./"))"" else directory.trimEnd('/')
  val local=if(normalized.isEmpty())root else safeResolve(normalized)
  val remote=archiveSource.entries(normalized,includeSourceZips=true)
  require(normalized.isEmpty() || ((local.isDirectory && !Files.isSymbolicLink(local.toPath())) || remote!=null)){"目录不存在或不是普通目录：$directory"}
  val all=linkedMapOf<String,Pair<Boolean,Boolean>>()
  remote.orEmpty().forEach { node -> validateNode(node.name);all[node.name]=node.directory to false }
  val localChildren=if(local.isDirectory)try{local.listFiles()?.toList()?:throw java.io.IOException("私有工作副本无法枚举：$directory")}catch(e:SecurityException){throw java.io.IOException("私有工作副本访问失败：$directory",e)} else emptyList()
  localChildren.forEach { f -> all[f.name]=f.isDirectory to Files.isSymbolicLink(f.toPath()) }
  val merged=all.filter { (name,pair) -> !pair.second && !sensitive(name) && !internalTemporary(name) && !(pair.first&&generatedDirectory(name)) }
  val entries=merged.toSortedMap().map{(name,pair)->WorkspaceEntry(if(normalized.isEmpty())name else "$normalized/$name",pair.first)}
  val credentials=all.keys.count(::sensitive)
  val generated=all.count{(name,pair)->pair.first&&generatedDirectory(name)}
  val links=all.count{it.value.second}
  val traversal=WorkspaceTraversal("READABLE",1,all.size,entries.count{!it.directory},credentials,generated,links,emptyList(),0,false)
  return WorkspaceDirectory(entries,traversal)
 }
 fun read(path: String): String {
  val f=resolve(path);require(f.isFile && f.length() <= EDITABLE_BYTES) { "完整编辑上限为 8 MiB；更大的文件使用分页预览及流式检索" }
  val bytes=Files.newInputStream(f.toPath(),LinkOption.NOFOLLOW_LINKS).use { it.readBytesLimited(EDITABLE_BYTES+1) }
  require(bytes.size <= EDITABLE_BYTES && !bytes.contains(0.toByte())) { "文件过大或为二进制" }
  val decoder=Charsets.UTF_8.newDecoder();return try{decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()}
  catch(e:java.nio.charset.CharacterCodingException){throw IllegalArgumentException("无法编辑：$path 是二进制文件或不是 UTF-8 文本",e)}
 }
 suspend fun visitFiles(directory:String=".",visit:suspend (String)->Boolean):WorkspaceTraversal =
  walkFiles(directory,null,visit)

 // A project copy contains its physical ZIP, not another expanded tree. Keep
 // real @archives files, private edits and paths targeted by pending patches.
 suspend fun visitProjectFiles(pending:Set<String> = emptySet(),visit:suspend (String)->Boolean):WorkspaceTraversal =
  walkFiles(".",null,visit,packing=pending)

 private suspend fun walkFiles(directory:String,archiveScope:String?,visit:suspend (String)->Boolean,packing:Set<String>?=null,pattern:String?=null):WorkspaceTraversal {
  val normalized=if(directory in setOf("",".","./"))"" else directory.trimEnd('/')
  val explicitTree=normalized=="@archives" || normalized.startsWith("@archives/")
  // Collect both cached and uncached archives in the SAME physical traversal.
  // A preview between offset pages must not move a member to the front of a page.
  val deferred=linkedSetOf<String>()
  var stopped=false;var directories=0;var entries=0;var visible=0;var credentials=0;var generated=0;var links=0
  var rootState="READABLE";var issueCount=0;val issues=mutableListOf<String>()
  fun issue(path:String,detail:String){issueCount++;if(issues.size<10)issues+=("${path.ifBlank{"."}}: $detail").wholePrefix(240)}
  suspend fun walk(relative:String,depth:Int,localOverride:File?=null,virtual:Boolean=explicitTree,sourceDirectory:Boolean=true) {
   coroutineContext.ensureActive();if(stopped)return
   if(depth>64){issue(relative,"超过 64 层遍历深度，枚举不完整");return}
   val local=localOverride ?: if(relative.isEmpty())root else safeResolve(relative)
   val remoteResult=try{
    when {
     virtual->archiveSource.entries(relative,includeSourceZips=true)
     sourceDirectory->source?.entries(relative)
     else->null
    }
   }catch(e:CancellationException){throw e}catch(e:Exception){
    if(relative==normalized)rootState="UNREADABLE"
    issue(relative,"手机目录读取失败：${e.message?:e.javaClass.simpleName}");return
   }
   if(!local.isDirectory && remoteResult==null){if(relative==normalized)rootState=if(local.exists())"NOT_DIRECTORY" else "MISSING";issue(relative,"目录不存在或来源中不是目录");return}
   val remote=remoteResult.orEmpty()
   val fromSource=remote.associateBy{it.name}
   val allNames=fromSource.keys.toMutableSet()
   val merged=linkedMapOf<String,Pair<Boolean,File?>>()
   for(node in remote){
    try{validateNode(node.name)}catch(e:Exception){issue(relative,e.message?:"源目录名称无效");continue}
    if(sensitive(node.name)||internalTemporary(node.name)){credentials++;continue}
    if(node.directory&&generatedDirectory(node.name)){generated++;continue}
    merged[node.name]=node.directory to null
   }
   val localChildren=if(local.isDirectory)try{local.listFiles()?.toList()}catch(_:SecurityException){null}else emptyList()
   if(localChildren==null){if(relative==normalized)rootState="UNREADABLE";issue(relative,"目录枚举失败：私有工作副本无法枚举");return}
   for(file in localChildren){
    allNames+=file.name
    if(Files.isSymbolicLink(file.toPath())){links++;merged.remove(file.name);continue}
    if(sensitive(file.name)||internalTemporary(file.name)){credentials++;merged.remove(file.name);continue}
    if(file.isDirectory&&generatedDirectory(file.name)){generated++;merged.remove(file.name);continue}
    merged[file.name]=file.isDirectory to file
   }
   directories++;entries+=allNames.size
   for((name,pair) in merged.toSortedMap()){
    coroutineContext.ensureActive();if(stopped)return
    val path=if(relative.isEmpty())name else "$relative/$name";val (isDir,file)=pair
    val node=fromSource[name]
    if(isDir){
     if(WorkspaceArchives.archiveMarker(path)==path.lastIndex){
      if(archiveScope!=null && !WorkspaceArchives.inSearchScope(path,archiveScope))continue
      // Local previews live under a virtual directory. Enumerate it only when
      // visiting the archive, never first via the cache as well.
      if(!virtual && packing==null && node==null && hasBackingZip(path))continue
     }
     walk(path,depth+1,file,virtual,node?.directory==true)
    }else if(file!=null&&file.isFile || file==null){
     if(packing!=null){
      if(file!=null && node==null && path !in packing && hasBackingZip(path) && archiveSource.unchangedMember(path,file))continue
     }else if(!virtual && normalized.isEmpty() && !path.startsWith("@archives/") && path.endsWith(".zip",true)){
      val zipRoot="@archives/$path!"
      // Generic source listings fetch metadata only, even if a previous search
      // happened to cache a ZIP. Local ZIPs retain their normal browsable paths.
      val inspect=node==null || archiveScope!=null
      if(inspect && WorkspaceArchives.inSearchScope(zipRoot,archiveScope?:pattern.orEmpty()))deferred+=zipRoot
     }
     visible++;if(!visit(path))stopped=true
    }
    else issue(path,"无法识别为普通文件或目录，枚举不完整")
   }
  }
  walk(normalized,0)
  for(archive in deferred){
   if(stopped)break
   walk(archive,0,virtual=true)
  }
  return WorkspaceTraversal(rootState,directories,entries,visible,credentials,generated,links,issues.toList(),issueCount,stopped)
 }
 private fun hasBackingZip(path:String):Boolean {
  val marker=WorkspaceArchives.archiveMarker(path)?:return false
  val zip=path.substring("@archives/".length,marker)
  return safeResolve(zip).isFile
 }
 suspend fun listing(directory:String=".",maxResults:Int=300,offset:Int=0,pattern:String?=null,maxPathChars:Int=8000):WorkspaceListing {
  require(maxResults>0 && offset>=0){"结果数量须为正数，offset 不能为负数"}
  val normalized=pattern?.replace('\\','/');if(normalized!=null)validateGlob(normalized)
  return collectListing(directory,maxResults,offset,normalized,maxPathChars,normalized?.takeIf{it.startsWith("@archives/")})
 }
 internal suspend fun contentListing(scope:String="",directory:String="."):WorkspaceListing =
  collectListing(directory,50000,0,scope.takeIf{it.isNotBlank()},Int.MAX_VALUE,scope)

 private suspend fun collectListing(directory:String,maxResults:Int,offset:Int,normalized:String?,maxPathChars:Int,archiveScope:String?):WorkspaceListing {
  val paths=mutableListOf<String>();var seen=0;var more=false;var pathChars=0
  val scan=walkFiles(directory,archiveScope,pattern=normalized,visit={path->
   if(normalized==null || globMatches(normalized,if('/' !in normalized)path.substringAfterLast('/') else path)) {
    if(seen++>=offset){if(paths.size>=maxResults || (paths.isNotEmpty() && pathChars+JsonPrimitive(path).toString().length>maxPathChars)){more=true;false}else{paths+=path;pathChars+=JsonPrimitive(path).toString().length;true}}else true
   }else true
  })
  return WorkspaceListing(paths,scan,offset,more,directory,normalized)
 }
 suspend fun list():List<String> {
  val result=listing(maxResults=50000,maxPathChars=Int.MAX_VALUE);result.traversal.requireReadable()
  require(result.traversal.issueCount==0){result.traversal.description()};return result.paths
 }
 suspend fun glob(pattern:String,maxResults:Int=500):List<String> {
  require(maxResults in 1..500){"glob 返回数量须为 1–500"}
  val result=listing(maxResults=maxResults,pattern=pattern,maxPathChars=Int.MAX_VALUE);result.traversal.requireReadable()
  require(result.traversal.issueCount==0){result.traversal.description()};return result.paths
 }
 fun info(context:WorkspaceContext=WorkspaceContext(),includeEntries:Boolean=true):String {
  val children=try{
   val external=archiveSource.entries("").orEmpty().associateBy{it.name}.toMutableMap()
   val local=root.listFiles() ?: throw java.io.IOException("工作副本无法枚举")
   local.forEach{f->if(sensitive(f.name)||internalTemporary(f.name)||Files.isSymbolicLink(f.toPath()))external.remove(f.name) else external[f.name]=WorkspaceNode(f.name,f.isDirectory)}
   external.values.toTypedArray()
  }catch(_:Exception){null}
  val state=when{!root.exists()->"MISSING";!root.isDirectory->"NOT_DIRECTORY";children==null->"UNREADABLE";children.isEmpty()->"EMPTY";else->"READABLE"}
  return buildJsonObject {
   put("project_name",context.projectName.wholePrefix(80));put("project_id",context.projectId.wholePrefix(80));put("copy_status",context.copyStatus.wholePrefix(200));put("imported_project",context.imported)
   put("root_path",root.absolutePath);put("root_state",state);put("root_entry_count",children?.size?:-1)
   put("tool_paths","relative_to_root");put("device_read_access",context.deviceReadAccess);put("device_storage_root","/storage/emulated/0")
   val activeScope=if(context.editScope.hasAny) context.editScope else editScope
   if(activeScope.hasAny){
    put("write_allowed",true)
    for((k,v) in activeScope.toMetadataJson()) put(k,v)
   }
   put("scope",when {
    activeScope.workDir.isNotBlank() -> "当前会话工作目录已绑定至手机真实目录 ${activeScope.workDir}（原地可读写）；并可通过 session_env / editable_directories / editable_files 修改全部已授权手机路径。"
    activeScope.hasAny -> "当前会话已通过环境变量授权可编辑手机路径（见 session_env / editable_directories / editable_files），可直接通过 propose_patch / propose_patches 原地修改。"
    context.deviceReadAccess -> "工作区相对路径指向当前选中项目的私有工作副本；同时默认具备全机只读权限，可直接用绝对路径（如 /storage/emulated/0/... 或 path.zip!/...）读取、浏览、搜索手机存储文件"
    else -> "工作区相对路径指向当前选中项目的私有工作副本；如需全机只读，请先授予「所有文件访问权限」"
   })
   if(includeEntries && children!=null){
    val safe=children.filter{!sensitive(it.name) && !internalTemporary(it.name) && !(it.directory && generatedDirectory(it.name))}.sortedBy{it.name}
    put("visible_root_entries",JsonArray(safe.take(20).map{JsonPrimitive(it.name.wholePrefix(120)+(if(it.directory)"/" else ""))}))
    put("root_entries_omitted",children.size-safe.take(20).size)
   }
   if(state=="EMPTY")put("action",if(context.imported)"这是空的已导入副本；请使用文件页的‘重试导入空副本’，或重新选择源码目录。若仅需只读查看手机上的文件或源码，可直接访问 /storage/emulated/0/... 绝对路径。" else "这是尚无文件的新建项目（或默认主目录）；仅用于工作区相对路径编辑。如需只读查看、分析手机上的任意源码、目录或归档，请直接使用 /storage/emulated/0/... 绝对路径，无需切换工作区。")
   if(state in setOf("MISSING","NOT_DIRECTORY","UNREADABLE"))put("error","工作副本不可用；应报告这个具体状态，不能把工具失败解释为空目录。")
  }.toString()
 }
 // Search streams unmodified text directly. Do not fill the private copy with every
 // member of an archive or every source file just because it was searched.
 internal suspend fun grepPath(path:String,pattern:String,caseSensitive:Boolean,maxMatches:Int,maxChars:Int,onHit:(CodeHit)->Unit={}):Pair<String,Int> {
  val local=safeResolve(path)
  if(local.exists())return grepFile(local,path,pattern,caseSensitive,maxMatches,maxChars,onHit)
  val stream=requireNotNull(archiveSource.open(path)){"无法读取：$path"}
  return stream.use{input->
   if(!DocumentText.supported(path))return@use grepStream(input,path,pattern,caseSensitive,maxMatches,maxChars,onHit)
   // PDF and Office parsers require a seekable file. Its lifetime is one scan.
   val tmp=File.createTempFile(".source-","."+path.substringAfterLast('.'),root)
   try {
    tmp.outputStream().use{out->
     val buffer=ByteArray(64*1024)
     while(true){
      coroutineContext.ensureActive();val n=input.read(buffer);if(n<0)break
      require(root.usableSpace>n+64L*1024*1024){"工作副本可用空间不足"}
      out.write(buffer,0,n)
     }
    }
    grepFile(tmp,path,pattern,caseSensitive,maxMatches,maxChars,onHit)
   }finally{tmp.delete()}
  }
 }
 suspend fun grep(pattern:String,pathPattern:String="",caseSensitive:Boolean=false,maxMatches:Int=120):String {
  require(pattern.isNotEmpty() && '\n' !in pattern && '\r' !in pattern){"grep 文本须为非空单行"}
  require(maxMatches>0){"grep 返回数量须为正数"}
  if(pathPattern.isNotBlank())validateGlob(pathPattern)
  val normalizedPattern=pathPattern.replace('\\','/')
  val output=StringBuilder();var matches=0;var skipped=0;var bounded=false
  val listing=contentListing(normalizedPattern);val traversal=listing.traversal
  for(hit in FileRelevance.project(listing.paths,"")){val path=hit.path
   coroutineContext.ensureActive()
   try {val (text,count)=grepPath(path,pattern,caseSensitive,maxMatches-matches,36000-output.length);output.append(text);matches+=count}
   catch(e:CancellationException){throw e}catch(_:Exception){skipped++}
   if(matches>=maxMatches || output.length>=36000){bounded=true;break}
  }
  if(listing.hasMore)output.append("[达到 50000 个候选文件，请缩小工作目录]\n")
  if(traversal.rootState!="READABLE")return "工具失败：${traversal.description()}；不能据此判断没有匹配文件"
  if(traversal.issueCount>0)output.append("[搜索范围不完整：${traversal.description()}]\n")
  if(traversal.visibleFiles==0)output.append("[${traversal.description()}]\n")
  if(bounded)output.append("[达到本次结果预算；请缩小 path_glob 或细化搜索文本]\n")
  if(skipped>0)output.append("[跳过 $skipped 个二进制、非 UTF-8 或不可读文件；没有按文件大小跳过]\n")
  return output.toString().ifBlank{"未找到匹配文本"}
 }
 private fun validateNode(name:String){require(name.isNotBlank() && name !in setOf(".","..") && '/' !in name && '\\' !in name && name.none{it.code<32}){"源目录包含无效文件名"}}
 private fun validateGlob(pattern:String) {
  require(pattern.isNotBlank() && (pattern.length<=200 || ('*' !in pattern && '?' !in pattern))){"glob 模式须为 1–200 个字符"}
  val normalized=pattern.replace('\\','/')
  require(!File(normalized).isAbsolute && normalized.split('/').none{it==".." || sensitive(it)}){"glob 只允许项目内普通路径，不能匹配凭据文件"}
 }
 suspend fun search(query:String):String=grep(query,maxMatches=80)
 fun snapshot(path:String):String? {
  val f=resolve(path);if(!f.exists())return null
  require(f.isFile && f.length()<=EDITABLE_BYTES) { "完整补丁快照上限为 8 MiB；当前文件 ${f.length()} 字节。可用流式检索和分页读取。" }
  return read(path)
 }
 fun write(path:String,text:String) {
  val bytes=text.toByteArray(Charsets.UTF_8)
  require(bytes.size<=EDITABLE_BYTES && !text.contains('\u0000')) { "写入内容过大或包含 NUL" }
  writeFileBytes(path,bytes)
 }
 /** Bounded whole-buffer helpers; project import/export use copyFrom/copyTo instead. */
 fun readFileBytes(path:String):ByteArray {
  val file=resolve(path);require(file.isFile && file.length()<=EDITABLE_BYTES){"完整字节快照超过 8 MiB 或不是普通文件"}
  return Files.newInputStream(file.toPath(),LinkOption.NOFOLLOW_LINKS).use{it.readBytesLimited(EDITABLE_BYTES+1)}.also{require(it.size<=EDITABLE_BYTES)}
 }
 fun writeFileBytes(path:String,bytes:ByteArray) {
  require(bytes.size<=EDITABLE_BYTES){"完整字节快照超过 8 MiB"}
  val file=resolve(path)
  val parent=requireNotNull(file.parentFile)
  require(parent.isDirectory || parent.mkdirs() || parent.isDirectory){"不能创建父目录，请检查存储权限：$parent"}
  fun checkTarget(){
   require(safeResolve(path)==file && !Files.isSymbolicLink(file.toPath())){"文件目标发生变化，请重新打开：$path"}
   require(!file.exists() || file.isFile){"写入目标不是普通文件：$path"}
  }
  checkTarget()
  val temporary=File.createTempFile(".patch-",".tmp",parent)
  try {
   temporary.outputStream().use { it.write(bytes);it.fd.sync() }
   checkTarget()
   try { Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING) }
   catch(e:java.io.IOException) {
    // Some external providers use FileSystemException instead of AtomicMoveNotSupportedException.
    // Do not truncate an existing file or retry genuine permission/space failures.
    val reason=(e as? java.nio.file.FileSystemException)?.reason.orEmpty().lowercase()
    if(e !is java.nio.file.AtomicMoveNotSupportedException &&
     (e is java.nio.file.AccessDeniedException || listOf("not supported","eopnotsupp","enotsup").none { it in reason }))throw e
    checkTarget()
    Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING)
   }
  } finally { temporary.delete() }
 }
 /** Streams imported assets and source files without a per-file size ceiling. */
 suspend fun copyFrom(path:String,input:java.io.InputStream,onBytes:(Long)->Unit={}) {
  val file=resolve(path);file.parentFile!!.mkdirs();resolve(path)
  val temporary=File.createTempFile(".import-",".tmp",file.parentFile)
  try {
   temporary.outputStream().use{output->val buffer=ByteArray(64*1024);while(true){
    coroutineContext.ensureActive();val n=input.read(buffer);if(n<0)break
    require(root.usableSpace>64L*1024*1024){"可用空间不足 64 MiB，已停止导入"}
    output.write(buffer,0,n);onBytes(n.toLong())
   };output.fd.sync()}
    try{Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)}
    catch(e:java.io.IOException){
     val reason=(e as? java.nio.file.FileSystemException)?.reason.orEmpty().lowercase()
     if(e !is java.nio.file.AtomicMoveNotSupportedException &&
      (e is java.nio.file.AccessDeniedException || listOf("not supported","eopnotsupp","enotsup").none { it in reason }))throw e
     Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING)
    }
  }finally{temporary.delete()}
 }
 suspend fun copyTo(path:String,output:java.io.OutputStream) {
  Files.newInputStream(resolve(path).toPath(),LinkOption.NOFOLLOW_LINKS).use{input->val buffer=ByteArray(64*1024);while(true){coroutineContext.ensureActive();val n=input.read(buffer);if(n<0)break;output.write(buffer,0,n)}}
 }
 fun delete(path:String) { require(resolve(path).delete()) { "删除文件失败" } }
 companion object {
  const val EDITABLE_BYTES=8*1024*1024
  fun generatedDirectory(name:String)=name in setOf("node_modules",".gradle","build",".venv",".idea")
  private fun internalTemporary(name:String)=name.startsWith(".source-")||name.startsWith(".import-")||name.startsWith(".patch-")
  fun sensitive(name:String):Boolean {
   val n=name.lowercase()
   return n in setOf(".git",".ssh",".aws",".gnupg",".config",".local",".npmrc",".netrc","credentials.json","id_rsa","id_ed25519") ||
    ((n==".env" || n.startsWith(".env.")) && n !in setOf(".env.example",".env.sample",".env.template")) ||
    listOf(".pem",".key",".p12").any { n.endsWith(it) }
  }
 }
}

/** Bounded dynamic-programming glob matcher; no shell or regex execution. */
internal fun globMatches(pattern:String,path:String):Boolean {
 if('*' !in pattern && '?' !in pattern)return pattern.replace('\\','/')==path
 val m=pattern.length;val n=path.length
 var current=BooleanArray(n+1);current[0]=true
 var i=0
 while(i<m){
  val next=BooleanArray(n+1)
  when(pattern[i]){
   '*'->{
    val recursive=i+1<m && pattern[i+1]=='*'
    if(recursive){
     val skipSlash=i+2<m && pattern[i+2]=='/'
     if(skipSlash){
      var reachableStart=false
      for(j in 0..n){
       next[j]=current[j] || (j>0 && path[j-1]=='/' && reachableStart)
       if(current[j])reachableStart=true
      }
     }else{
      for(j in 0..n){next[j]=current[j] || (j>0 && next[j-1])}
     }
     i+=if(skipSlash)3 else 2
    }else{
     for(j in 0..n){next[j]=current[j] || (j>0 && path[j-1]!='/' && next[j-1])}
     i++
    }
   }
   '?'->{for(j in 1..n)next[j]=current[j-1] && path[j-1]!='/';i++}
   else->{for(j in 1..n)next[j]=current[j-1] && (pattern[i]==path[j-1] || (pattern[i]=='\\' && path[j-1]=='/'));i++}
  }
  current=next
 }
 return current[n]
}
fun sha(text:String?) = if(text==null) "MISSING" else MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
data class PatchDraft(val id:String, val path:String, val before:String?,val after:String, val baseHash:String=sha(before))
class PatchConflict(message:String):Exception(message)
object Patches {
 fun propose(w:Workspace,path:String,old:String,new:String,create:Boolean=false):PatchDraft {
  val before=w.snapshot(path)
  val after=if(create) { require(before==null) { "文件已经存在，请使用精确替换" };new } else {
   require(before!=null && old.isNotEmpty()) { "读取文件后提供非空 old_text" }
   require(before.indexOf(old).let { it >= 0 && before.indexOf(old,it+1) < 0 }) { "old_text 必须在当前文件中唯一匹配" }
   before.replaceFirst(old,new)
  }
  require(after!=before) { "补丁没有修改内容" }
  require(after.toByteArray(Charsets.UTF_8).size<=Workspace.EDITABLE_BYTES){"修改后的完整文本超过 8 MiB 补丁快照预算"}
  return PatchDraft(newId(),path,before,after)
 }
 fun checkApply(w:Workspace,p:PatchDraft):String {
  if(sha(w.snapshot(p.path))!=p.baseHash)throw PatchConflict("文件已被手动编辑或其他补丁修改。请重新生成补丁；没有覆盖现有文件。")
  return p.after
 }
 fun undoText(w:Workspace,p:PatchDraft):String? {
  val current=w.snapshot(p.path) ?: throw PatchConflict("文件已被删除，保留当前状态")
  if(current==p.after)return p.before
  if(p.before==null)throw PatchConflict("AI 新建的文件后来被编辑，不能直接删除；请手动处理")
  return ThreeWayUndo.revert(p.before,p.after,current)
 }
}
data class Hunk(val start:Int,val end:Int,val replacement:String)
object ThreeWayUndo {
 private fun lines(s:String):List<String> = Regex(".*(?:\\n|$)").findAll(s).map { it.value }.filter { it.isNotEmpty() }.toList()
 fun hunks(a:String,b:String):List<Hunk> {
  if(a==b)return emptyList()
  val x=lines(a);val y=lines(b)
  if(x.size.toLong()*y.size>1_000_000)return listOf(refine(0,a,b))
  val dp=Array(x.size+1){IntArray(y.size+1)}
  for(i in x.indices.reversed())for(j in y.indices.reversed())dp[i][j]=if(x[i]==y[j])dp[i+1][j+1]+1 else maxOf(dp[i+1][j],dp[i][j+1])
  val result=mutableListOf<Hunk>();var i=0;var j=0;var offset=0;var start=-1;val removed=StringBuilder();val added=StringBuilder()
  fun flush(){if(start>=0){result+=refine(start,removed.toString(),added.toString());removed.clear();added.clear();start=-1}}
  while(i<x.size || j<y.size) {
   if(i<x.size && j<y.size && x[i]==y[j]) { flush();offset+=x[i].length;i++;j++ }
   else if(j<y.size && (i==x.size || dp[i][j+1]>=dp[i+1][j])) { if(start<0)start=offset;added.append(y[j++]) }
   else { if(start<0)start=offset;removed.append(x[i]);offset+=x[i++].length }
  }
  flush();return result
 }
 private fun refine(start:Int,a:String,b:String):Hunk {
  var pre=0;while(pre<minOf(a.length,b.length) && a[pre]==b[pre])pre++
  var tail=0;while(tail<a.length-pre && tail<b.length-pre && a[a.lastIndex-tail]==b[b.lastIndex-tail])tail++
  return Hunk(start+pre,start+a.length-tail,b.substring(pre,b.length-tail))
 }
 fun revert(before:String,after:String,current:String):String {
  val ai=hunks(before,after);val user=hunks(after,current);var delta=0
  val inverse=ai.map { h -> val start=h.start+delta;val end=start+h.replacement.length;delta+=h.replacement.length-(h.end-h.start);Hunk(start,end,before.substring(h.start,h.end)) }
  val mapped=inverse.map { h ->
   if(user.any { u -> when {
    h.start==h.end -> u.start<=h.start && u.end>=h.start
    u.start==u.end -> u.start>=h.start && u.start<=h.end
    else -> u.start<h.end && u.end>h.start
   } })throw PatchConflict("用户编辑与 AI 修改重叠，已保留文件；请手动处理冲突")
   val shift=user.filter { it.end<=h.start }.sumOf { it.replacement.length-(it.end-it.start) }
   val start=h.start+shift;val end=h.end+shift
   if(start<0 || end>current.length || current.substring(start,end)!=after.substring(h.start,h.end))throw PatchConflict("无法安全定位撤销区域，已保留用户编辑")
   Hunk(start,end,h.replacement)
  }
  var result=current
  mapped.sortedByDescending { it.start }.forEach { result=result.replaceRange(it.start,it.end,it.replacement) }
  return result
 }
}
fun diffPreview(before:String?,after:String):List<Pair<Char,String>> =
 numberedDiff(before,after).rows.map{it.sign to it.text}

/** Bounded stream read compatible with Android API 26. */
fun java.io.InputStream.readBytesLimited(limit:Int):ByteArray {
 val output=java.io.ByteArrayOutputStream(minOf(limit,8192));val buffer=ByteArray(8192)
 while(output.size()<limit){val n=read(buffer,0,minOf(buffer.size,limit-output.size()));if(n<0)break;if(n>0)output.write(buffer,0,n)}
 return output.toByteArray()
}
