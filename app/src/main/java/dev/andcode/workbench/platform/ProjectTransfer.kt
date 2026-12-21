package dev.andcode.workbench.platform

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dev.andcode.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

class ProjectTransfer(private val context:Context) {
 fun workspace(uri:Uri,root:File,editScope:EditScope=EditScope.EMPTY):Workspace=Workspace(root,SafTree(uri),editScope)
 fun validateTree(uri:Uri):String {
  require(DocumentsContract.isTreeUri(uri)){"请选择系统目录"}
  val name=androidx.documentfile.provider.DocumentFile.fromTreeUri(context,uri)?.name?.take(80).orEmpty()
  SafTree(uri).entries("")
  return name.ifBlank{"工作目录"}
 }
 private inner class SafTree(private val tree:Uri):WorkspaceSource {
  val rootId=DocumentsContract.getTreeDocumentId(tree)
  private val ids=ConcurrentHashMap<String,String>().apply{put("",rootId)}
  private val directories=ConcurrentHashMap<String,Boolean>().apply{put("",true)}
  private fun query(id:String):List<ImportEntry>{
   val childrenUri=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id)
   val columns=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE)
   val cursor=try{context.contentResolver.query(childrenUri,columns,null,null,null)}catch(e:SecurityException){throw IOException("手机目录授权已失效，请重新选择目录",e)}catch(e:Exception){throw IOException("手机目录读取失败：${e.message?:e.javaClass.simpleName}",e)}
    ?:throw IOException("文件提供方没有返回目录内容：$id")
   val result=cursor.use{c->
    val idCol=c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
    val nameCol=c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
    val typeCol=c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
    buildList{while(c.moveToNext()){
     val documentId=c.getString(idCol)?:throw IOException("文件提供方返回无标识条目")
     val name=c.getString(nameCol)?:throw IOException("文件提供方返回无名称条目")
     val type=c.getString(typeCol)?:throw IOException("文件提供方返回无类型条目：$name")
     add(ImportEntry(documentId,name,type==DocumentsContract.Document.MIME_TYPE_DIR))
    }}
   }
   if(result.map{it.name}.distinct().size!=result.size)throw IOException("手机目录包含重名条目，拒绝产生歧义路径")
   return result
  }
  private fun idFor(path:String):String? {
   if(path.isEmpty())return rootId
   ids[path]?.let{return it}
   var parent="";var id=rootId
   for(component in path.split('/')){
    val current=if(parent.isEmpty())component else "$parent/$component"
    val cached=ids[current]
    if(cached!=null){id=cached;parent=current;continue}
    val found=query(id).firstOrNull{it.name==component}?:return null
    id=found.id;ids[current]=id;directories[current]=found.directory;parent=current
   }
   return id
  }
  fun childrenById(directoryId:String):List<ImportEntry> = query(directoryId)
  fun openById(fileId:String):InputStream=context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree,fileId))?:throw IOException("文件提供方无法打开条目")
  override fun entries(directory:String):List<WorkspaceNode>?{
   val id=idFor(directory)?:return null
   if(directories[directory]==false)return null
   return query(id).map{WorkspaceNode(it.name,it.directory)}
  }
  override fun open(path:String):InputStream? {
   val id=idFor(path)?:return null
   return try{context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree,id))}catch(e:SecurityException){throw IOException("无法读取手机文件：$path；请检查目录授权",e)}
  }
 }
 suspend fun importTree(uri:Uri,destination:File,allowEmptyDirectory:Boolean=false):ImportReport {
  require(DocumentsContract.isTreeUri(uri)){"请选择一个系统目录，而不是单个文件"}
  val tree=SafTree(uri)
  val source=object:ImportTreeSource {
   override val rootId=tree.rootId
   override suspend fun children(directoryId:String)=tree.childrenById(directoryId)
   override suspend fun open(fileId:String)=tree.openById(fileId)
  }
  return ProjectImporter(source).importTo(Workspace(destination),allowEmptyDirectory)
 }
 suspend fun exportZip(root:File,destination:Uri) = exportZip(Workspace(root),destination)
 suspend fun exportZip(workspace:Workspace,destination:Uri) {
  val temp=File.createTempFile("export-",".zip",context.cacheDir)
  try {
   ZipOutputStream(temp.outputStream().buffered()).use{zip->
    val scan=workspace.visitProjectFiles{path->coroutineContext.ensureActive();zip.putNextEntry(ZipEntry(path));workspace.copyTo(path,zip);zip.closeEntry();true}
    scan.requireReadable();require(scan.issueCount==0){"导出未完成：${scan.description()}"}
   }
   val stream=context.contentResolver.openOutputStream(destination,"w")?:error("无法写入导出位置")
   stream.use{out->temp.inputStream().use{it.copyTo(out,65536)}}
  } finally {
   temp.delete()
  }
 }
}
