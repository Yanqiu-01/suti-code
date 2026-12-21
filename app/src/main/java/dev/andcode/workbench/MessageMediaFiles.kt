package dev.andcode.workbench

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import dev.andcode.core.ImageReference
import dev.andcode.core.Workspace
import dev.andcode.core.isPublicWebAddress
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class ChatMedia(val source:String,val stored:Boolean=false,val artifactPath:String?=null,val implicit:Boolean=false,
 val commandImage:Boolean=false){
 val path=source.substringBefore('?').substringBefore('#')
 val video=ImageReference.video(path)
 val extension=path.substringAfterLast('.',"").lowercase().takeIf{ImageReference.media("a.$it")}?:"jpg"
 val remote=source.startsWith("https://",true)
 val mime:String get()=MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?:if(video)"video/mp4" else "image/jpeg"
 val name:String get()=artifactPath?.substringAfterLast('/')?.takeIf{it.isNotBlank() && '\\' !in it && it.none(Char::isISOControl)}?:"AndCode-${System.currentTimeMillis()}.$extension"
}

/** Resolve explicit media links in a finished answer; never interpret arbitrary local paths as phone files. */
internal data class MediaReply(val text:String,val items:List<ChatMedia>)
private val linkPattern=Regex("""(!?)\[([^\]]*)\]\(([^()\n]+)\)""")
internal fun mediaReply(text:String):MediaReply {
 val items=linkedMapOf<String,ChatMedia>();var fence=false
 fun accept(raw:String,explicitImage:Boolean):Boolean {
  val rawPath=raw.trim().removeSurrounding("<",">")
  val remote=rawPath.startsWith("https://",true)
  val local=rawPath.removePrefix("sandbox:/mnt/data/").removePrefix("sandbox:/workspace/").removePrefix("sandbox:/").removePrefix("/workspace/").removePrefix("./")
  val address=if(remote)rawPath else if('%' in local) Uri.decode(local) else local
  if(!remote && (address.startsWith('/') || ':' in address || '\\' in address || ".." in address.split('/')))return false
  val item=ChatMedia(address,artifactPath=if(remote)null else address)
  if(!ImageReference.media(item.path) && !(remote && explicitImage))return false
  if(items[item.source]?.implicit!=false)items[item.source]=item
  return true
 }
 val out=text.lineSequence().joinToString("\n"){line->
  val trim=line.trim()
  when {
   trim.startsWith("```") || trim.startsWith("~~~")->{fence=!fence;line}
   fence->line
   trim.startsWith("https://",true) && trim.none{it.isWhitespace()} && accept(trim,false)->""
   else->{
    val replaced=if('`' in line) line else linkPattern.replace(line){match->
     val (image,label,url)=match.destructured
     if(!accept(url,image.isNotEmpty()))match.value else if(image.isEmpty() && label.isNotBlank() && label!=url)label else ""
    }
    for(span in replySpans(replaced)){
     val media=span.link?.media() ?: continue
     if(!media.remote) items.putIfAbsent(media.source,media.copy(implicit=true))
    }
    replaced
   }
  }
 }
 return if(items.isEmpty())MediaReply(text,emptyList()) else MediaReply(out.trim(),items.values.toList())
}

internal object MessageMediaFiles {
 internal const val MAX_REMOTE_IMAGE_BYTES = 20L * 1024 * 1024
 internal const val MAX_REMOTE_VIDEO_BYTES = 100L * 1024 * 1024
 internal const val MAX_CACHE_BYTES = 200L * 1024 * 1024
 private val locks=Array(16){Mutex()}
 private val client by lazy{OkHttpClient.Builder()
  .connectTimeout(15,TimeUnit.SECONDS)
  .readTimeout(30,TimeUnit.SECONDS)
  .callTimeout(120,TimeUnit.SECONDS)
  .followRedirects(false).followSslRedirects(false).dns(object:Dns{
  override fun lookup(hostname:String):List<InetAddress>{
   val list=InetAddress.getAllByName(hostname).toList()
   if(list.isEmpty()||!list.all(::isPublicWebAddress))throw UnknownHostException("媒体地址不可用")
   return list
  }
 }).build()}
 internal fun maxBytesFor(video:Boolean):Long = if(video) MAX_REMOTE_VIDEO_BYTES else MAX_REMOTE_IMAGE_BYTES
 internal fun copyBounded(stream:java.io.InputStream,out:OutputStream,maxBytes:Long,onChunk:()->Unit={}):Long {
  val buf=ByteArray(65536)
  var total=0L
  while(true){
   onChunk()
   val n=stream.read(buf)
   if(n<0)break
   total+=n
   require(total<=maxBytes){"远程媒体超过大小上限（${maxBytes/(1024*1024)} MiB）"}
   out.write(buf,0,n)
  }
  return total
 }
 internal fun trimCache(folder:File,maxBytes:Long=MAX_CACHE_BYTES,keep:File?=null) {
  val files=folder.listFiles()?.filter{it.isFile && !it.name.endsWith(".part")}?:return
  var total=files.sumOf{it.length()}
  if(total<=maxBytes)return
  for(candidate in files.sortedBy{it.lastModified()}){
   if(total<=maxBytes)break
   if(keep!=null && candidate.canonicalPath==keep.canonicalPath)continue
   val size=candidate.length()
   if(candidate.delete()) total-=size
  }
 }
 suspend fun resolve(ctx:Context,media:ChatMedia,workspace:(()->Workspace)?):File {
  if(media.stored)return PhotoAttachments(ctx).file(media.source).also{require(it.isFile)}
  if(!media.remote)return requireNotNull(workspace).invoke().resolve(media.source).also{require(it.isFile)}
  val folder=File(ctx.cacheDir,"reply-media").apply{mkdirs()}
  val file=File(folder,UUID.nameUUIDFromBytes(media.source.toByteArray()).toString()+"."+media.extension)
  val maxBytes=maxBytesFor(media.video)
  return locks[file.name.hashCode() and 15].withLock{
   if(file.isFile){file.setLastModified(System.currentTimeMillis());return@withLock file}
   val tmp=File.createTempFile("fetch-",".part",folder)
   try {
    var url=requireNotNull(media.source.toHttpUrlOrNull())
    repeat(5){
     currentCoroutineContext().ensureActive()
     require(url.isHttps && url.username.isEmpty() && url.password.isEmpty())
     val call=client.newCall(Request.Builder().url(url).build())
     call.execute().use{res->
      if(res.isRedirect){url=requireNotNull(url.resolve(res.header("Location").orEmpty()));return@repeat}
      check(res.isSuccessful)
      val body=requireNotNull(res.body);val type=body.contentType()?.type
      require(type==null || type=="application" || type==if(media.video)"video" else "image")
      val declared=body.contentLength()
      require(declared<=maxBytes){"远程媒体超过大小上限（${maxBytes/(1024*1024)} MiB）"}
      val coroutineCtx=currentCoroutineContext()
      val written=tmp.outputStream().use{out->
       copyBounded(body.byteStream(),out,maxBytes){coroutineCtx.ensureActive()}
      }
      require(written>0);check(tmp.renameTo(file))
      file.setLastModified(System.currentTimeMillis())
      trimCache(folder,MAX_CACHE_BYTES,keep=file)
      return@withLock file
     }
    };error("媒体地址跳转过多")
   }finally{tmp.delete()}
  }
 }
 fun copy(file:File,out:OutputStream){file.inputStream().use{it.copyTo(out,65536)}}
 @RequiresApi(29)
 fun download(context:Context,media:ChatMedia,file:File)=writeDownload(context,media,file,MediaStore.Downloads.EXTERNAL_CONTENT_URI)
 internal fun writeDownload(context:Context,media:ChatMedia,file:File,collection:Uri){
  val resolver=context.contentResolver
  val values=ContentValues().apply{
   put(MediaStore.MediaColumns.DISPLAY_NAME,media.name);put(MediaStore.MediaColumns.MIME_TYPE,media.mime)
   put("relative_path",Environment.DIRECTORY_DOWNLOADS+"/AndCode")
   put("is_pending",1)
  }
  val uri=requireNotNull(resolver.insert(collection,values))
  try {
   requireNotNull(resolver.openOutputStream(uri,"w")).use{copy(file,it)}
   check(resolver.update(uri,ContentValues().apply{put("is_pending",0)},null,null)>0)
  }catch(e:Exception){resolver.delete(uri,null,null);throw e}
 }
}
