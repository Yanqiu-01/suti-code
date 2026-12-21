package dev.andcode.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import kotlin.coroutines.coroutineContext

/** A turn capability: exact user-selected phone IDs, a bounded initial sample and an optional read-only reader. */
class ReferenceBundle private constructor(
 private val owner:Workspace,
 private val paths:List<String>,
 private val body:String,
 private val device:SelectedDeviceReader?,
 internal val pictures:List<TurnPicture>,
 val inheritedPhoneKeys:List<String> = emptyList()
) {
 internal val selectedPaths get()=paths
 internal fun checkAddition(other:ReferenceBundle) {
  require(owner===other.owner){"会话工作区已变化"}
  val count = pictures.size + other.pictures.size
  val bytes = pictures.sumOf{it.sizeBytes.toLong()} + other.pictures.sumOf{it.sizeBytes.toLong()}
  require(count<=MAX_PICTURES && bytes<=MAX_MEDIA_BYTES){"本轮最多 $MAX_PICTURES 张图片或视频帧、${MAX_MEDIA_BYTES/1024/1024} MiB，请分轮发送"}
 }
 internal fun including(other:ReferenceBundle):ReferenceBundle {
  checkAddition(other)
  val all=pictures+other.pictures
  val combined=(paths+other.paths).distinct()
  return ReferenceBundle(owner,combined,body+other.body,device?:other.device,all,
   (inheritedPhoneKeys+other.inheritedPhoneKeys).distinct().filterNot{it in combined})
 }
 val phoneKeys=(paths+inheritedPhoneKeys).distinct().filter{DeviceRef.isDevice(it) && !ImageReference.media(it)}
 fun inheritedSummary():String {
  if(inheritedPhoneKeys.isEmpty())return ""
  return "\n\n[本轮延续上一轮只读手机附件句柄，可直接用 list_files / read_file / glob / grep 访问：\n"+
   inheritedPhoneKeys.joinToString("\n"){"- $it"}+"]"
 }
 fun forRequest(workspace:Workspace,references:List<String>):String {
  require(workspace===owner && references.distinct()==paths){"引用范围已经改变，请重新选择文件"};return body
 }
 private suspend fun <T> archive(key:String,base:String,block:suspend (String)->T):T {
  require(base in phoneKeys){"手机文件未在本轮被引用：$base，请使用已引用的附件或指定手机绝对路径"}
  val library=device as? DeviceLibrary?:error("手机归档读取不可用")
  return library.withArchive(DeviceRef.parse(base)){path->block(path+key.removePrefix(base))}
 }
 suspend fun phonePage(key:String,line:Int,lines:Int,column:Int,maxChars:Int=32000):FilePage {
  val base=GlobalFileAccess.archiveBase(key)
  if(base!=null && key!=base)return archive(key,base){GlobalFileAccess.readPage(it,line,lines,column,maxChars,displayArchive=base)}
  require(key in phoneKeys){"手机文件未在本轮被引用：$key，请使用已引用的附件或指定手机绝对路径"}
  return requireNotNull(device){"手机文件读取不可用"}.page(DeviceRef.parse(key),line,lines,column,maxChars)
  return requireNotNull(device){"手机文件读取不可用"}.page(DeviceRef.parse(key),line,lines,column,maxChars)
 }
 internal suspend fun inspectPhoneBinaryPage(key:String,line:Int,lines:Int,column:Int,maxChars:Int=32000):FilePage {
  val base=GlobalFileAccess.archiveBase(key)
  if(base!=null && key!=base)return archive(key,base){GlobalFileAccess.inspectBinaryPage(it,line,lines,column,maxChars,displayArchive=base)}
  require(key in phoneKeys){"手机文件未在本轮被引用：$key，请使用已引用的附件或指定手机绝对路径"}
  val library=device as? DeviceLibrary ?: error("手机文件二进制检查不可用")
  val ref=DeviceRef.parse(key)
  val abs=library.resolveFilePath(ref) ?: error("无法访问手机文件：$key")
  return BinaryInspector.inspectFile(java.io.File(abs),key,line,lines,column,maxChars)
 }
 suspend fun phoneList(directory:String,pattern:String?,limit:Int,offset:Int):String {
  require(limit>0 && offset>=0);val dir=directory.trimEnd('/');require(dir in setOf("",".") || (dir.startsWith(DeviceRef.PREFIX) && dir.split('/').none{it==".."})){"请选择有效的手机文件目录"}
  if(pattern==null)GlobalFileAccess.archiveBase(dir)?.let{base->
   return archive(dir,base){GlobalFileAccess.listDirectory(it,limit,offset,displayArchive=base)}
  }
  validatePattern(pattern)
  if(pattern!=null && DeviceRef.isDevice(pattern) && GlobalFileAccess.isArchivePath(pattern)) {
   val base=requireNotNull(GlobalFileAccess.archiveBase(pattern))
   require(dir in setOf("",".") || base.startsWith("$dir/")){"归档不在指定目录内"}
   // Validate the exact selected/inherited outer ID and mounted volume before globbing members.
   return archive(pattern,base){GlobalFileAccess.globPath(it,limit,offset,displayArchive=base)}
  }
  val selected=phoneKeys.filter{(dir in setOf("",".") || it.startsWith("$dir/")) && matches(pattern,it)}
  val page=mutableListOf<String>();var used=0
  for(path in selected.drop(offset).take(limit)){val cost=JsonPrimitive(path).toString().length;if(page.isNotEmpty() && used+cost>24000)break;used+=cost;page+=path}
  return buildJsonObject{put("scope","selected_phone_files_only");put("status",if(selected.isEmpty())"NO_MATCH" else "READY");put("paths",JsonArray(page.map(::JsonPrimitive)));put("returned_count",page.size);put("has_more",offset.toLong()+page.size<selected.size);if(offset.toLong()+page.size<selected.size)put("next_offset",offset+page.size)}.toString()
 }
 private fun validatePattern(pattern:String?){require(pattern==null || pattern in phoneKeys || (pattern.isNotEmpty() && pattern.split('/').none{it==".."})){"文件匹配模式无效"}}
 private fun matches(pattern:String?,id:String)=when{
  pattern==null->true
  pattern in phoneKeys->pattern==id
  else->globMatches(pattern,when{pattern.startsWith(DeviceRef.PREFIX)->id;'/' in pattern->DeviceRef.parse(id).path;else->id.substringAfterLast('/')})
 }
 suspend fun phoneGrep(pattern:String,glob:String,caseSensitive:Boolean,limit:Int):String {
  require(limit>0 && pattern.isNotEmpty() && '\n' !in pattern && '\r' !in pattern){"搜索参数无效"}
  val filter=glob.ifBlank{null}
  validatePattern(filter)
  if(filter!=null && DeviceRef.isDevice(filter) && GlobalFileAccess.isArchivePath(filter)) {
   val base=requireNotNull(GlobalFileAccess.archiveBase(filter))
   return archive(filter,base){GlobalFileAccess.grepPath(it,pattern,caseSensitive,limit,displayArchive=base)}
  }
  val targets=phoneKeys.filter{matches(filter,it)}
  val out=StringBuilder();var count=0
  for(key in targets){
   coroutineContext.ensureActive()
   val (text,n)=if(GlobalFileAccess.isArchiveName(key)){
    val result=archive(key,key){GlobalFileAccess.grepPath(it,pattern,caseSensitive,limit-count,36000-out.length,displayArchive=key)}
    if(result.startsWith("未找到匹配："))continue
    (result+"\n") to result.lineSequence().count{it.isNotBlank()}
   }else requireNotNull(device).grep(DeviceRef.parse(key),pattern,caseSensitive,limit-count,36000-out.length)
   out.append(text);count+=n
   if(count>=limit || out.length>=36000){out.append("\n[达到本次结果预算]");break}
  }
  return out.toString().ifBlank{"已引用文件中未找到匹配文本"}
 }
 companion object {
  const val MAX_PICTURES=24
  const val MAX_MEDIA_BYTES=20*1024*1024
  suspend fun read(workspace:Workspace,references:List<String>,device:SelectedDeviceReader?=null,workDirectory:Boolean=true,
   videoReader:(suspend (String)->List<TurnPicture>)?=null,
   imageReader:(suspend (String)->TurnPicture)?=null,
   inheritedPhoneKeys:List<String> = emptyList(),
   editScope:EditScope = EditScope.EMPTY,
   phonePathResolver:((DeviceRef)->String?)? = null):ReferenceBundle {
   val paths=references.distinct()
   val inherited=inheritedPhoneKeys.distinct().filter{DeviceRef.isDevice(it) && !ImageReference.media(it) && it !in paths}
   val pictures=mutableListOf<TurnPicture>()
   var pictureBytes=0L
   fun addPictures(items:List<TurnPicture>) {
    require(pictures.size+items.size<=MAX_PICTURES){"本轮图片/视频抽帧过多（最多 $MAX_PICTURES 张），请分批发送"}
    val extra=items.sumOf{it.sizeBytes.toLong()}
    require(pictureBytes+extra<=MAX_MEDIA_BYTES){"本轮图片/视频总大小超过 ${MAX_MEDIA_BYTES/1024/1024} MiB 限制，请减少数量或分批发送"}
    pictureBytes+=extra
    pictures+=items
   }
   val text=buildString {for(path in paths){
    coroutineContext.ensureActive();val phone=DeviceRef.isDevice(path)
    if(ImageReference.video(path)){
     require(phone || ImageReference.isStored(path) || workDirectory){"请先指定工作目录"}
     val frames=try{requireNotNull(videoReader)(path).also{require(it.isNotEmpty())}}
      catch(e:CancellationException){throw e}catch(e:Exception){throw IllegalArgumentException("无法读取视频，请检查文件或更换格式",e)}
     val first=pictures.size+1
     addPictures(frames)
     append("\n[视频：附图 $first–${pictures.size} 为按时间排序的抽帧，不含音轨]")
     continue
    }
    if(ImageReference.matches(path)){
     require(phone || ImageReference.isPhoto(path) || workDirectory){"请先指定工作目录"}
     val pic=try {
      requireNotNull(imageReader){"当前入口无法读取图片"}(path)
     }catch(e:CancellationException){throw e}catch(e:Exception){
      throw IllegalArgumentException("无法读取图片 ${DeviceRef.label(path)}，请重新选择或换用 PNG、JPEG",e)
     }
     addPictures(listOf(pic))
     append("\n[附图 ").append(pictures.size).append("]")
     continue
    }
    val page=try{if(phone)requireNotNull(device){"手机文件读取不可用"}.page(DeviceRef.parse(path),1,120,1,12000) else {require(workDirectory){"请先指定工作目录"};workspace.readPage(path,maxLines=120,maxChars=12000)}}catch(e:CancellationException){throw e}catch(e:Exception){throw IllegalArgumentException("无法引用 ${DeviceRef.label(path)}：${e.message?:"无法读取文件内容"}",e)}
    val resolvedEditable=if(phone && editScope.hasAny) phonePathResolver?.invoke(DeviceRef.parse(path))?.takeIf{editScope.isAuthorized(it)} else null
    if(resolvedEditable!=null) {
     append("\n引用文件 ").append(resolvedEditable).append("（已授权可编辑，引用句柄 ").append(path).append("）：\n").append(page.toolText())
    } else {
     append("\n引用文件 ").append(path).append(if(phone)"（手机原文件，只读）：\n" else "（当前工作副本）：\n").append(page.toolText())
    }
   }}
   return ReferenceBundle(workspace,paths,text,device,pictures.toList(),inherited)
  }
 }
}
