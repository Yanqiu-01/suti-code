package dev.andcode.core

import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/** Provider errors remain distinct from an empty successful directory query. */
data class ImportEntry(val id:String,val name:String,val directory:Boolean)
interface ImportTreeSource {
 val rootId:String
 suspend fun children(directoryId:String):List<ImportEntry>?
 suspend fun open(fileId:String):InputStream
}
data class ImportReport(val files:Int,val bytes:Long,val directories:Int,val skippedCredentials:Int,val skippedGenerated:Int) {
 override fun toString()="已导入 $files 个文件（${bytes/1024} KiB），读取 $directories 个目录；排除凭据 $skippedCredentials 项、依赖/构建目录 $skippedGenerated 项；原目录未修改"
}
class ProjectImporter(private val source:ImportTreeSource) {
 suspend fun importTo(workspace:Workspace,allowEmptyDirectory:Boolean=false):ImportReport {
  var rootEmpty=false;var count=0;var bytes=0L;var directories=0;var credentials=0;var generated=0
  val visited=hashSetOf<String>();val paths=hashSetOf<String>()
  suspend fun copy(id:String,prefix:String,depth:Int) {
   coroutineContext.ensureActive();require(depth<=64){"导入目录嵌套超过 64 层"}
   require(visited.add(id)){"源目录存在重复或循环的目录标识，导入已停止：${prefix.ifBlank{"."}}"}
   val entries=try{source.children(id)}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){throw IOException("源目录读取失败：${prefix.ifBlank{"."}}；${e.message?:e.javaClass.simpleName}",e)}
    ?: throw IOException("源目录查询没有返回结果：${prefix.ifBlank{"."}}；目录授权可能失效或文件提供方读取失败，未将其当作空目录")
   if(depth==0)rootEmpty=entries.isEmpty()
   directories++
   for(child in entries.sortedBy{it.name}) {
    coroutineContext.ensureActive()
    val name=child.name
    require(name.isNotBlank() && '/' !in name && '\\' !in name && name!=".." && name!="."){"导入文件名无效"}
    require(child.id.isNotBlank()){"源文件缺少标识，导入已停止"}
    if(Workspace.sensitive(name)){credentials++;continue}
    if(child.directory && Workspace.generatedDirectory(name)){generated++;continue}
    val path=if(prefix.isEmpty())name else "$prefix/$name"
    require(paths.add(path)){"源目录存在重复相对路径，拒绝覆盖：$path"}
    workspace.resolve(path)
    if(child.directory)copy(child.id,path,depth+1)
    else {
     require(count<50000){"导入超过 50000 个文件，请排除依赖/构建产物"}
     val input=try{source.open(child.id)}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){throw IOException("无法读取源文件 $path：${e.message?:e.javaClass.simpleName}",e)}
     input.use{workspace.copyFrom(path,it){n->bytes+=n}};count++
    }
   }
  }
  copy(source.rootId,"",0)
  require(count>0 || (allowEmptyDirectory && rootEmpty)){"没有导入任何文件：已读取 $directories 个目录，排除凭据 $credentials 项、依赖/构建目录 $generated 项。请选择含源码文件的目录；创建空项目请用‘新建项目’。"}
  return ImportReport(count,bytes,directories,credentials,generated)
 }
}

/** Repair only an empty copy, staging all imported data before switching its metadata. */
object EmptyCopyRecovery {
 fun requireEmpty(root:java.io.File) {
  require(root.isDirectory){"原工作副本目录不存在，不能按空副本修复"}
  val entries=root.listFiles()?:throw IOException("原工作副本无法枚举，不能判定为空；未覆盖文件")
  require(entries.isEmpty()){"工作副本已有目录项；为保留现有文件，拒绝用重新导入覆盖"}
 }
 suspend fun recover(oldRoot:java.io.File,staging:Workspace,importFiles:suspend (Workspace)->ImportReport,allowEmptyDirectory:Boolean=false,commit:suspend (java.io.File,ImportReport)->Unit):ImportReport {
  val old=oldRoot.canonicalFile.toPath();val next=staging.root.canonicalFile.toPath()
  require(!old.startsWith(next) && !next.startsWith(old)){"修复暂存目录必须独立于原工作副本"}
  var committed=false
  try {
   requireEmpty(oldRoot)
   val report=importFiles(staging);require(report.files>0 || (allowEmptyDirectory && report.directories==1 && report.skippedCredentials==0 && report.skippedGenerated==0)){"重新导入没有得到任何文件，原项目未更改"}
   coroutineContext.ensureActive();requireEmpty(oldRoot)
   kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){commit(staging.root,report);committed=true}
   oldRoot.delete() // Delete only an empty directory; never recursively remove the old copy.
   return report
  }finally{if(!committed)staging.root.deleteRecursively()}
 }
}
