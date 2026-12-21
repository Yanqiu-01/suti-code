package dev.andcode.core

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/** A single HTTP transfer. Never interpret model text as shell, cURL options or local filenames. */
class BackgroundCurl private constructor(val url:HttpUrl,val method:String,private val headers:Headers,
 private val body:String?,val timeout:Int){
 companion object {
  private const val MAX=64000
  private val client by lazy {
   controlledTransport(OkHttpClient.Builder().build())
    .newBuilder()
    .retryOnConnectionFailure(true)
    .build()
  }
  private val managed=setOf("host","content-length","connection","transfer-encoding","proxy-authorization","cookie","authorization","x-api-key","accept-encoding")
  fun parse(args:JsonObject):BackgroundCurl {
   require(args.keys.all{it in PhoneSchema.curl}){"未知 curl 参数"}
   val url=requireNotNull(args.text("url").toHttpUrlOrNull()){"请提供完整 HTTP(S) 地址"}
   require(url.username.isEmpty() && url.password.isEmpty()){"地址中不能带账号或密码"}
   val body=if("body" in args)requireNotNull((args["body"] as? JsonPrimitive)?.takeIf{it.isString}?.content){"body 应为文本"} else null
   val method=args.text("method",if(body==null)"GET" else "POST").uppercase()
   require(method in setOf("GET","HEAD","POST","PUT","PATCH","DELETE","OPTIONS")){"不支持该 HTTP 方法"}
   require(body==null || method !in setOf("GET","HEAD")){"请将查询条件放在 URL 中"}
   val timeout=if("timeout_seconds" in args)args["timeout_seconds"]?.jsonPrimitive?.intOrNull?:0 else 60
   require(timeout>0){"timeout_seconds 应为正整数"}
   val h=Headers.Builder()
   require("headers" !in args || args["headers"] is JsonArray){"headers 应为字符串数组"}
   for(raw in args.array("headers")){
    val line=raw.jsonPrimitive.content;val name=line.substringBefore(':').trim();val value=line.substringAfter(':',"").trim()
    require(':' in line && name.matches(Regex("[A-Za-z0-9_-]+")) && name.lowercase() !in managed && line.none{it=='\r'||it=='\n'||it=='\u0000'}){"请求头无效，连接与凭据头不从对话传入"}
    h.add(name,value)
   }
   if(body!=null && h["Content-Type"]==null)h.add("Content-Type","application/x-www-form-urlencoded")
   return BackgroundCurl(url,method,h.build(),body,timeout)
  }
 }
 private fun report(engine:String,status:Int,contentType:String,bytes:ByteArray,extra:Boolean,location:String=""):String {
  val mime=contentType.substringBefore(';').lowercase()
  val text=if(mime.startsWith("image/")||mime.startsWith("audio/")||mime.startsWith("video/")||mime in setOf("application/octet-stream","application/pdf","application/zip"))"[二进制响应]" else String(bytes,contentType.toMediaTypeOrNull()?.charset()?:Charsets.UTF_8)
  val redirect=if(status in 300..399 && location.isNotBlank())"Location: ${location.take(500)}\n" else ""
  return "HTTP $status · $engine · $method ${url.host}\n${contentType.take(180)}\n$redirect"+(if(extra||text.length>17500)"[响应已截取开头]\n" else "")+text.wholePrefix(17500)
 }
 private fun read(input:InputStream):Pair<ByteArray,Boolean>{
  val b=ByteArrayOutputStream();val part=ByteArray(8192)
  while(b.size()<=MAX){val n=input.read(part);if(n<0)break;b.write(part,0,n)}
  return b.toByteArray().let{if(it.size>MAX)it.copyOf(MAX) to true else it to false}
 }
 /** Direct Android/JVM HTTP transfer via system DNS, proxy, and TLS trust store. */
 suspend fun http():String=withContext(Dispatchers.IO){
  val content=body?.toRequestBody()?:if(method in setOf("PUT","POST","PATCH"))ByteArray(0).toRequestBody() else null
  val request=Request.Builder().url(url).headers(headers).method(method,content).build()
  val call=client.newBuilder().readTimeout(0,TimeUnit.SECONDS).writeTimeout(0,TimeUnit.SECONDS).build().newCall(request)
  call.timeout().timeout(timeout.toLong(),TimeUnit.SECONDS)
  val watcher=launch(start=CoroutineStart.UNDISPATCHED){try{awaitCancellation()}finally{call.cancel()}}
  try{ensureActive();call.execute().use{res->
   val (bytes,more)=res.body?.byteStream()?.let(::read)?: (byteArrayOf() to false)
   report("HTTP",res.code,res.header("Content-Type").orEmpty(),bytes,more,res.header("Location").orEmpty())
  }}catch(e:java.net.UnknownHostException){
   ensureActive()
   throw java.io.IOException("DNS 解析失败（${url.host}）：${e.message ?: "无法解析主机名"}",e)
  }catch(e:java.io.IOException){ensureActive();throw e}finally{watcher.cancel()}
 }
 /** Start /usr/bin/curl via an argv vector. Body is sent on stdin, including leading '@'. */
 suspend fun native(start:(List<String>)->Process):String=withContext(Dispatchers.IO){
  val marker="\nAndCode-${newId()}:"
  val args=mutableListOf("/usr/bin/curl","--disable","--globoff","--silent","--show-error","--compressed","--proto","=http,https","--max-time",timeout.toString())
  if(method=="HEAD")args+=listOf("--head","--output","/dev/null") else args+=listOf("--request",method)
  for((name,value) in headers)args+=listOf("--header","$name: $value")
  if(body!=null)args+=listOf("--data-binary","@-")
  args+=listOf("--write-out",marker+"%{http_code}:%{content_type}","--url",url.toString())
  ensureActive();val process=start(args)
  val writer=async(Dispatchers.IO){try{process.outputStream.use{if(body!=null)it.write(body.toByteArray())}}catch(e:java.io.IOException){ensureActive();throw e}}
  val reader=async(Dispatchers.IO){
   val head=ByteArrayOutputStream();val tail=ByteArray(2048);var total=0L
   try{process.inputStream.use{input->val buf=ByteArray(8192);while(true){val n=input.read(buf);if(n<0)break
    if(head.size()<MAX)head.write(buf,0,minOf(n,MAX-head.size()))
    val len=minOf(n,tail.size);tail.copyInto(tail,0,len);buf.copyInto(tail,tail.size-len,n-len,n);total+=n
   }}}catch(e:java.io.IOException){ensureActive();throw e}
   ensureActive()
   val suffix=String(tail,Charsets.UTF_8);val pos=suffix.lastIndexOf(marker)
   require(pos>=0){"curl 未返回状态信息"}
   val trailer=suffix.substring(pos);val meta=trailer.drop(marker.length);val size=total-trailer.toByteArray().size
   require(size>=0){"curl 响应不完整"}
   report("curl",meta.substringBefore(':').toInt(),meta.substringAfter(':',""),head.toByteArray().copyOf(minOf(MAX.toLong(),size).toInt()),size>MAX)
  }
  try{
   while(process.isAlive)delay(50)
   val code=process.exitValue()
   check(code==0){
    if(code==6)"curl DNS 解析失败（${url.host}），请检查网络与 DNS 设置"
    else "curl 退出码 $code，请检查地址、网络和证书"
   }
   writer.await();reader.await()
  }finally{
   if(process.isAlive)process.destroy()
   withContext(NonCancellable){withTimeoutOrNull(1200){while(process.isAlive)delay(30)};if(process.isAlive)process.destroyForcibly()}
   runCatching{process.outputStream.close()};runCatching{process.inputStream.close()};runCatching{process.errorStream.close()}
  }
 }
}
