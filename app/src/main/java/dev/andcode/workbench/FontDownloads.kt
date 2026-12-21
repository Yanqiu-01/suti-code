package dev.andcode.workbench

import java.io.File
import java.io.FilterInputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Per-font progress lives independently of workspace task/busy state. */
data class FontDownloadState(val progress:Int?=null,val error:String="") {
 val downloading:Boolean get()=error.isEmpty()
}

internal class FontDownloads(
 private val fonts:InterfaceFonts,
 private val http:OkHttpClient=OkHttpClient.Builder().connectTimeout(20,TimeUnit.SECONDS).readTimeout(45,TimeUnit.SECONDS).callTimeout(5,TimeUnit.MINUTES).build()
){
 suspend fun install(entry:CatalogFont,checkTypeface:(File)->Unit,onProgress:(Int?)->Unit):InstalledInterfaceFont =
  install(entry.downloadUrl,entry.name+".ttf",entry.id,checkTypeface,onProgress)

 internal suspend fun install(url:String,name:String,catalogId:String,checkTypeface:(File)->Unit,onProgress:(Int?)->Unit):InstalledInterfaceFont=withContext(Dispatchers.IO){
  val context=currentCoroutineContext()
  context.ensureActive()
  http.newCall(Request.Builder().url(url).build()).execute().use{response->
   check(response.isSuccessful){"下载失败（HTTP ${response.code}），点击重试"}
   val body=response.body?:error("字体下载内容为空，点击重试")
   val total=body.contentLength()
   require(total<=InterfaceFonts.MAX_BYTES){"字体文件不能超过 32 MiB"}
   var received=0L;var reported=-1
   onProgress(if(total>0)0 else null)
   val source=object:FilterInputStream(body.byteStream()){
    override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
     context.ensureActive()
     val count=super.read(buffer,offset,length)
     if(count>0){
      received+=count
      val percent=if(total>0)(received*100/total).coerceAtMost(99).toInt() else -1
      if(percent!=reported){reported=percent;onProgress(percent.takeIf{it>=0})}
     }
     return count
    }
   }
   source.use{fonts.install(name,it,catalogId){file->context.ensureActive();checkTypeface(file)}}
  }
 }
}
