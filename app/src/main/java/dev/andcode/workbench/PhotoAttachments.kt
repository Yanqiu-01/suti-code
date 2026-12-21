package dev.andcode.workbench

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.media.ExifInterface
import dev.andcode.core.*
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import android.content.ClipData
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

/** Drafts and sent events own opaque local media IDs. Only the model copy is normalized. */
internal class PhotoAttachments(private val app:Context) {
 private val folder get()=File(app.noBackupFilesDir,"draft-pictures")
 internal fun file(key:String):File {
  require(ImageReference.isStored(key))
  return File(folder,key.substringAfterLast('/'))
 }
 fun discard(keys:List<String>){keys.filter(ImageReference::isStored).forEach{file(it).delete()}}
 suspend fun saveBytes(extension:String,bytes:ByteArray):String=withContext(Dispatchers.IO){
  require(bytes.isNotEmpty()){"图片内容为空"}
  val cleanExt=extension.trim().lowercase().takeIf{it in setOf("png","jpg","jpeg","webp","gif")}?:"png"
  val key=ImageReference.newPhoto(cleanExt);folder.mkdirs()
  val temp=File.createTempFile("generated-",".part",folder)
  try {
   temp.writeBytes(bytes)
   currentCoroutineContext().ensureActive()
   java.nio.file.Files.move(temp.toPath(),file(key).toPath())
   key
  }finally{temp.delete()}
 }
 // Command artifacts use the same private opaque store as gallery media. The writer is
 // suspendable so local files and authenticated remote runner downloads share one atomic path.
 suspend fun importArtifact(path:String,size:Long,digest:String,writer:suspend(java.io.OutputStream)->Unit):String {
  require(size in 1..128L*1024*1024 && digest.matches(Regex("[0-9a-f]{64}")))
  val key=ImageReference.newPhoto(path.substringAfterLast('.'));folder.mkdirs()
  val temp=File.createTempFile("artifact-",".part",folder)
  try {
   val hash=java.security.MessageDigest.getInstance("SHA-256")
   var count=0L
   temp.outputStream().use{out->
    val context=currentCoroutineContext()
    val checked=object:java.io.OutputStream(){
     override fun write(value:Int)=write(byteArrayOf(value.toByte()),0,1)
     override fun write(bytes:ByteArray,offset:Int,length:Int){
      context.ensureActive();require(count+length<=size)
      out.write(bytes,offset,length);hash.update(bytes,offset,length);count+=length
     }
    }
    writer(checked)
   }
   require(count==size && hash.digest().joinToString(""){"%02x".format(it)}==digest){"产物内容与登记不符"}
   currentCoroutineContext().ensureActive()
   java.nio.file.Files.move(temp.toPath(),file(key).toPath())
   return key
  }finally{temp.delete()}
 }
 fun cleanUnused(active:Set<String>){
  folder.listFiles()?.forEach{f->
   val key="/@photo/${f.name}"
   if(ImageReference.isStored(key) && key !in active)f.delete()
  }
 }
 private suspend fun <T> temporary(block:suspend (File)->T):T {
  val tmp=File.createTempFile("picture-",".tmp",app.cacheDir)
  return try{block(tmp)}finally{tmp.delete()}
 }
 suspend fun importPhoto(uri:Uri):String = ingest(uri, {
  require(uri.scheme=="content")
  requireNotNull(app.contentResolver.openInputStream(uri))
 }, ::storeImage)

 suspend fun importImage(src:File):String = ingest(null, { src.inputStream() }, ::storeImage)

 suspend fun imageClip(src:File):ClipData = ingest(null, { src.inputStream() }) { tmp, ext ->
  val dir=File(app.cacheDir,"chat-clip").apply { mkdirs() }
  val dest=File(dir,"${UUID.randomUUID()}.$ext")
  java.nio.file.Files.move(tmp.toPath(),dest.toPath())
  try {
   val uri=FileProvider.getUriForFile(app,"${app.packageName}.chatclip",dest)
   val clip=ClipData.newUri(app.contentResolver,"图片",uri)
   MessageMediaFiles.trimCache(dir,keep=dest)
   clip
  } catch(t:Throwable){dest.delete();throw t}
 }

 private suspend fun writeBounded(dest:File,writer:suspend (java.io.OutputStream)->Unit) {
  val context=currentCoroutineContext()
  var total=0L
  dest.outputStream().use{raw->
   val bounded=object:java.io.OutputStream(){
    override fun write(value:Int)=write(byteArrayOf(value.toByte()),0,1)
    override fun write(bytes:ByteArray,offset:Int,length:Int){
     if(length<=0)return
     context.ensureActive()
     total+=length
     require(total<=MAX_IMPORT_MEDIA_BYTES){"单个图片或视频不能超过 ${MAX_IMPORT_MEDIA_BYTES/1024/1024} MiB"}
     raw.write(bytes,offset,length)
    }
    override fun flush()=raw.flush()
   }
   writer(bounded)
   bounded.flush()
  }
 }
 private suspend fun copyBounded(input:java.io.InputStream,output:java.io.OutputStream) {
  val buf=ByteArray(65536)
  while(true){
   currentCoroutineContext().ensureActive()
   val n=input.read(buf);if(n<0)break
   output.write(buf,0,n)
  }
 }
 private suspend fun <T> ingest(uri:Uri?,open:()->java.io.InputStream,commit:(File,String)->T):T=temporary{tmp->
  open().use{input->
   writeBounded(tmp){out->copyBounded(input,out)}
  }
  val type=if(uri==null)"" else runCatching{app.contentResolver.getType(uri)}.getOrNull().orEmpty()
  val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
  if(!type.startsWith("video/"))BitmapFactory.decodeFile(tmp.path,opts)
  require(uri!=null || (opts.outWidth>0 && opts.outHeight>0)){"图片已损坏或格式不支持"}
  val extension=if(opts.outWidth>0 && opts.outHeight>0){
   when(opts.outMimeType?:type){"image/png"->"png";"image/webp"->"webp";"image/gif"->"gif";"image/heic"->"heic";"image/heif"->"heif";"image/avif"->"avif";"image/bmp"->"bmp";else->"jpg"}
  }else{
   VideoFrames.cover(tmp,192).bitmap.recycle()
   when(type){"video/quicktime"->"mov";"video/x-matroska"->"mkv";"video/webm"->"webm";"video/3gpp"->"3gp";"video/x-msvideo"->"avi";"video/mpeg"->"mpeg";else->"mp4"}
  }
  currentCoroutineContext().ensureActive()
  commit(tmp,extension)
 }
 private fun storeImage(tmp:File,extension:String):String {
  val key=ImageReference.newPhoto(extension);folder.mkdirs()
  java.nio.file.Files.move(tmp.toPath(),file(key).toPath())
  return key
 }
 suspend fun <T> fromDevice(device:DeviceLibrary,ref:DeviceRef,read:(File)->T):T=temporary{tmp->
  writeBounded(tmp){out->device.copyTo(ref,out)};read(tmp)
 }
 suspend fun read(path:String,workspace:Workspace,device:DeviceLibrary):TurnPicture {
  val bytes=when {
   ImageReference.isPhoto(path)->encode(file(path))
   DeviceRef.isDevice(path)->fromDevice(device,DeviceRef.parse(path),::encode)
   else->encode(workspace.resolve(path))
  }
  return TurnPicture(bytes)
 }
 fun thumbnail(key:String)=if(ImageReference.video(key))VideoFrames.cover(file(key),192).bitmap else decode(file(key),192)
 // Use the same immutable bytes for the model, transcript, and later downloads.
 suspend fun snapshot(path:String,workspace:Workspace,device:DeviceLibrary):String {
  if(ImageReference.isStored(path))return path
  require(ImageReference.media(path));folder.mkdirs()
  val key=ImageReference.newPhoto(path.substringAfterLast('.'));val dest=file(key)
  val temp=File.createTempFile("snapshot-",".part",folder)
  try {
   writeBounded(temp){out->
    if(DeviceRef.isDevice(path))device.copyTo(DeviceRef.parse(path),out) else workspace.copyTo(path,out)
   }
   currentCoroutineContext().ensureActive()
   java.nio.file.Files.move(temp.toPath(),dest.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING)
   return key
  }catch(t:Throwable){dest.delete();throw t}
  finally{temp.delete()}
 }
 companion object {
  internal fun previewSampleSize(width:Int,height:Int,longEdge:Int):Int {
   require(width>0 && height>0)
   val target=longEdge.coerceIn(1,2048)
   val edge=maxOf(width,height).toLong()
   var sample=1
   fun dimension(value:Int)=(value.toLong()+sample-1)/sample
   while(edge>=target.toLong()*sample*2L || dimension(width)*dimension(height)>6_000_000L)sample*=2
   return sample
  }

  // Downsample before decoding pixels. Flatten into a second bitmap only when necessary.
  fun decode(file:File,longEdge:Int=2048):Bitmap {
   val target=longEdge.coerceIn(1,2048)
   val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
   BitmapFactory.decodeFile(file.path,opts)
   require(opts.outWidth>0 && opts.outHeight>0){"图片格式不支持或文件已损坏"}
   opts.inSampleSize=previewSampleSize(opts.outWidth,opts.outHeight,target)
   opts.inJustDecodeBounds=false
   opts.inPreferredConfig=Bitmap.Config.ARGB_8888
   val orientation=runCatching{ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION,1)}.getOrDefault(1)
   var source:Bitmap?=null
   for (attempt in 0..2) {
    try {
     source=BitmapFactory.decodeFile(file.path,opts)
     break
    } catch (oom:OutOfMemoryError) {
     if (attempt == 2) throw IllegalStateException("内存不足，无法解码图片", oom)
     opts.inSampleSize*=2
    }
   }
   val decoded=requireNotNull(source){"图片无法解码"}
   val scale=minOf(1f,target.toFloat()/maxOf(decoded.width,decoded.height))
   val flipped=orientation in setOf(2,4,5,7)
   val degrees=when(orientation){3,4->180;6,7->90;5,8->270;else->0}
   if(scale==1f && !flipped && degrees==0 && !decoded.hasAlpha())return decoded
   try {
    val w=maxOf(1,Math.round(decoded.width*scale));val h=maxOf(1,Math.round(decoded.height*scale))
    val dest=try {
     if(degrees%180==0)Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888) else Bitmap.createBitmap(h,w,Bitmap.Config.ARGB_8888)
    } catch (oom:OutOfMemoryError) {
     throw IllegalStateException("内存不足，无法缩放图片", oom)
    }
    try {
     val transform=Matrix().apply{
      postTranslate(-decoded.width/2f,-decoded.height/2f)
      postScale(if(flipped)-scale else scale,scale)
      postRotate(degrees.toFloat());postTranslate(dest.width/2f,dest.height/2f)
     }
     Canvas(dest).apply{drawColor(Color.WHITE);drawBitmap(decoded,transform,Paint(Paint.FILTER_BITMAP_FLAG))}
     return dest
    }catch(t:Throwable){dest.recycle();throw t}
   }finally{decoded.recycle()}
  }
  private const val MAX_IMPORT_MEDIA_BYTES=256L*1024*1024
  private const val TARGET_ENCODED_IMAGE_BYTES=3*1024*1024
  fun encode(file:File):ByteArray {
   fun compressAt(longEdge:Int,quality:Int):ByteArray {
    val bitmap=decode(file,longEdge)
    return try {
     val out=ByteArrayOutputStream();check(bitmap.compress(Bitmap.CompressFormat.JPEG,quality,out)){"图片编码失败"};out.toByteArray()
    }finally{bitmap.recycle()}
   }
   val high=compressAt(2048,92)
   return if(high.size<=TARGET_ENCODED_IMAGE_BYTES)high else compressAt(1536,80)
  }
 }
}
