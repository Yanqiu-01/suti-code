package dev.andcode.workbench

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import dev.andcode.core.TurnPicture
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File

internal data class MediaCover(val bitmap:Bitmap,val durationMs:Long=0)

internal object VideoFrames {
 private inline fun <T> using(file:File,block:(MediaMetadataRetriever,Long)->T):T {
  val reader=MediaMetadataRetriever()
  try{
   reader.setDataSource(file.absolutePath)
   val duration=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0L
   return block(reader,duration)
  }finally{runCatching{reader.release()}}
 }
 private fun frame(reader:MediaMetadataRetriever,ms:Long,size:Int):Bitmap {
  val time=ms.coerceAtLeast(0L)*1000L
  val option=MediaMetadataRetriever.OPTION_CLOSEST
  val raw=if(Build.VERSION.SDK_INT>=27)reader.getScaledFrameAtTime(time,option,size,size) else reader.getFrameAtTime(time,option)
  val bitmap=requireNotNull(raw?:reader.frameAtTime){"无法提取视频画面"}
  val scale=size.toFloat()/maxOf(bitmap.width,bitmap.height)
  if(scale>=1f)return bitmap
  return Bitmap.createScaledBitmap(bitmap,maxOf(1,(bitmap.width*scale).toInt()),maxOf(1,(bitmap.height*scale).toInt()),true).also{if(it!==bitmap)bitmap.recycle()}
 }
 fun cover(file:File,size:Int=720)=using(file){reader,ms->MediaCover(frame(reader,ms/10,size),ms)}
 suspend fun sample(file:File):List<TurnPicture> = using(file){reader,ms->
  val count=when{ms<=0->1;ms<1500->2;ms<15000->4;else->6}
  List(count){index->
   currentCoroutineContext().ensureActive()
   val bmp=frame(reader,ms*(2*index+1)/(2*count),768)
   try {
    val bytes=ByteArrayOutputStream();check(bmp.compress(Bitmap.CompressFormat.JPEG,86,bytes))
    TurnPicture(bytes.toByteArray())
   }finally{bmp.recycle()}
  }
 }
}
