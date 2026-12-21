package dev.andcode.core

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class RunnerConfig(val url:String,val token:String) {
 init {val u=url.toHttpUrlOrNull()?:error("运行端地址无效");require(u.isHttps || u.host in setOf("127.0.0.1","localhost","::1")){"运行端只允许 HTTPS 或本机回环 HTTP"};require(u.username.isEmpty()&&u.password.isEmpty()&&u.query==null&&u.fragment==null){"运行端地址不能带账号或查询参数"};require(token.length in 32..512 && token.all{it.code in 33..126}){"运行端配对令牌至少 32 个 ASCII 字符"}}
 fun endpoint(path:String)=url.toHttpUrlOrNull()!!.newBuilder().addPathSegments(path).build()
 override fun toString()="RunnerConfig(url=$url, token=hidden)"
 fun redact(text:String)=text.replace(token,"[运行端令牌已隐藏]")
}
/** A successful encoder line cannot override the final command receipt. */
fun JsonObject.commandState():String {
 val state=text("state")
 if(state=="COMPLETED" && (get("exit_code") as? JsonPrimitive)?.intOrNull!=0)return "FAILED"
 return state.ifBlank{"FAILED"}
}

private val assertionLine=Regex("""(?i)\b(?:AssertionError|IndexError|Assertion failed|assertion .*failed|panic:|fatal error:)|断言失败|索引越界""")
private val errorLine=Regex("""(?i)\b(?:[a-z]*Error:|exception:|failed:|no such file|not found)|错误：""")
fun firstCommandError(output:String):String {
 val lines=output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
 val index=lines.indexOfFirst{assertionLine.containsMatchIn(it)}.takeIf{it>=0}
  ?:lines.indexOfFirst{errorLine.containsMatchIn(it)}.takeIf{it>=0}
  ?:return lines.lastOrNull().orEmpty().wholePrefix(360)
 val location=lines.take(index).lastOrNull{it.startsWith("File \"") && ", line " in it}
  ?:lines.drop(index+1).take(6).firstOrNull{".go:" in it}
 return listOfNotNull(location?.wholePrefix(180),lines[index].wholePrefix(360)).joinToString(" · ")
}

/** A repeatable POST; no full-project Base64/JSON buffer, even on legacy servers. */
internal class SnapshotUpload(command:CommandRequest,private val snapshot:CandidateSnapshot,private val binary:Boolean):RequestBody() {
 private val metadata=buildJsonObject {
  put("command",command.command);put("directory",command.directory)
  put("timeout_seconds",command.timeoutSeconds);put("snapshot_sha256",snapshot.digest)
  if(command.saveOutputs.isNotEmpty())put("save_outputs",JsonArray(command.saveOutputs.map(::JsonPrimitive)))
 }.toString()
 private val prefix=(if(binary) metadata else metadata.dropLast(1)+",\"snapshot_zip\":\"").toByteArray()
 init { require(prefix.size<=4*1024*1024){"命令元数据超过 4 MiB"} }
 override fun contentType()=(if(binary) "application/vnd.andcode.snapshot" else "application/json").toMediaType()
 override fun contentLength():Long = if(binary) 4L+prefix.size+snapshot.compressedBytes
  else prefix.size+4L*((snapshot.compressedBytes+2)/3)+2L
 override fun writeTo(sink:BufferedSink) {
  if(binary) sink.writeInt(prefix.size)
  sink.write(prefix)
  snapshot.openZip().use { input ->
   val output=sink.outputStream()
   if(binary) input.copyTo(output,65536)
   else {
    // Finalize Base64 padding without closing the HTTP sink.
    val keepOpen=object:java.io.FilterOutputStream(output) {
     override fun write(b:ByteArray,off:Int,len:Int)=out.write(b,off,len)
     override fun close()=Unit
    }
    Base64.getEncoder().wrap(keepOpen).use { input.copyTo(it,65536) }
    sink.writeUtf8("\"}")
   }
  }
 }
}

class RunnerClient(private val config:RunnerConfig,client:OkHttpClient=defaultHttp) {
 companion object {
  const val RUNNER_VERSION="1.4.6"
  private val defaultHttp:OkHttpClient by lazy {
   OkHttpClient.Builder().retryOnConnectionFailure(false).connectTimeout(10,TimeUnit.SECONDS)
    .readTimeout(15,TimeUnit.SECONDS).writeTimeout(45,TimeUnit.SECONDS)
    .followRedirects(false).followSslRedirects(false).build()
  }
 }
 private val http=controlledTransport(client)
 private val uploads=http.newBuilder().writeTimeout(120,TimeUnit.SECONDS)
  .readTimeout(180,TimeUnit.SECONDS).callTimeout(600,TimeUnit.SECONDS).build()
 private suspend fun request(method:String,path:String,body:RequestBody?=null):JsonObject {
  val req=Request.Builder().url(config.endpoint(path)).header("Authorization","Bearer ${config.token}").header("Connection","close").method(method,body).build()
  val transport=if(body==null) http else uploads
  return suspendCancellableCoroutine{cont->val call=transport.newCall(req);cont.invokeOnCancellation{call.cancel()};call.enqueue(object:Callback{
   override fun onFailure(call:Call,e:IOException){if(cont.isActive)cont.resumeWithException(IOException("运行端网络错误："+config.redact(e.message.orEmpty())))}
   override fun onResponse(call:Call,response:Response){response.use{try{val text=it.body?.charStream()?.readTextLimited(1024_000).orEmpty();require(it.isSuccessful){"运行端 HTTP ${it.code}：${config.redact(text.wholePrefix(500))}"};val obj=Json.parseToJsonElement(text).jsonObject;if(cont.isActive)cont.resume(obj)}catch(e:Exception){if(cont.isActive)cont.resumeWithException(e)}}}
  })}
 }
 private suspend fun healthObject():JsonObject {
  var last:IOException?=null
  for(attempt in 1..2) {
   try { return request("GET","v1/health") }
   catch(e:IOException) {
    currentCoroutineContext().ensureActive()
    last=e
    if(attempt==2)throw e
    delay(350L)
   }
  }
  throw last!!
 }
 suspend fun health(expectedVersion:String?=null):String {
  val r=healthObject()
  require(r.text("service")=="andcode-runner" && r["protocol"]?.jsonPrimitive?.intOrNull==1){"运行端协议不兼容"}
  val rawVersion=r["runner_version"]
  val version=(rawVersion as? JsonPrimitive)?.takeIf{it.isString}?.content
  if(rawVersion!=null && rawVersion!=JsonNull) {
   require(version!=null && version.matches(Regex("""1\.\d+(\.\d+)*"""))){"运行端版本不兼容：${version ?: rawVersion}"}
  }
  if(expectedVersion!=null) {
   require(version==expectedVersion){"本机运行端版本不匹配（期望 $expectedVersion，实际 ${version ?: "未知"}）"}
  }
  return "运行端已连接 · "+r.array("tools").joinToString{it.jsonPrimitive.content}.wholePrefix(240)
 }
 suspend fun execute(command:CommandRequest,snapshot:CandidateSnapshot,onOutput:suspend(String)->Unit):String {
  var terminal=false
  val large=snapshot.bytes>64L*1024*1024 || snapshot.compressedBytes>CandidateArchive.MEMORY_BYTES
  val binary=large && healthObject()["stream_snapshot"]?.jsonPrimitive?.booleanOrNull==true
  require(binary || (snapshot.bytes<=64L*1024*1024 && snapshot.compressedBytes<=65L*1024*1024)) {
   "当前运行端不支持大快照，请更新并重启 andcode-runner.py"
  }
  val data=SnapshotUpload(command,snapshot,binary)
  val path="v1/jobs/${command.id}"
  try {
   // Stable request ID makes an ambiguous POST safe to reconnect, never a new command.
   var started:JsonObject?=null
   for(attempt in 1..3) {
    try { started=request("POST",path,data);break }
    catch(e:IOException) {
     currentCoroutineContext().ensureActive()
     // A response can be lost after acceptance. Poll this exact job before sending the ZIP again.
     started=try { request("GET",path) } catch(c:CancellationException){throw c} catch(_:Exception){null}
     if(started!=null)break
     if(attempt==3)throw e
     onOutput("运行端连接恢复 $attempt/2；同一命令 ID，不重复执行")
     delay(attempt*2000L)
    }
   }
   var result=requireNotNull(started);var last="";var failures=0
   suspend fun monitor(){
    while(true){
     currentCoroutineContext().ensureActive()
     require(result.text("job_id")==command.id && result.text("snapshot_sha256")==snapshot.digest){"运行端返回了不匹配的命令 ID 或候选快照，不能作为验证证据"}
     val state=result.text("state");val output=config.redact(result.text("output"))
     val summary="运行端 · ${result.commandState()}\n"+output.wholeSuffix(32000)
     if(summary!=last){onOutput(summary);last=summary}
     if(state in setOf("COMPLETED","FAILED","CANCELLED","TIMED_OUT","INTERRUPTED")){terminal=true;break}
     delay(750)
     try{result=request("GET",path);failures=0}catch(e:IOException){if(++failures>3)throw e;onOutput("运行端暂时断开，${failures*2} 秒后接管同一命令；不重放命令");delay(failures*2000L)}
    }
   }
   withTimeout((command.timeoutSeconds+90L)*1000L){monitor()}
   val state=result.commandState()
   val output=config.redact(result.text("output"))
   return buildJsonObject{
    put("job_id",command.id);put("state",state);put("exit_code",result["exit_code"]?:JsonNull)
    if(state=="FAILED" || state=="TIMED_OUT")put("first_error",firstCommandError(output))
    put("output",output.wholeSuffix(32000));put("artifacts",result["artifacts"]?:JsonArray(emptyList()))
    result["output_bytes"]?.takeIf{it!=JsonNull}?.let{put("output_bytes",it)}
    result["output_truncated"]?.takeIf{it!=JsonNull}?.let{put("output_truncated",it)}
    if(output.length>32000)put("client_output_truncated",true)
    put("tested_pending_patch_ids",JsonArray(snapshot.patchIds.map(::JsonPrimitive)));put("snapshot_sha256",snapshot.digest)
    put("note","每次命令使用新候选副本；需要直接落回工作目录的产物请通过 save_outputs 声明。生成与检查请在同一命令完成。检查通过须同时满足 COMPLETED 和退出码 0。")
   }.toString()
  }finally{if(!terminal)withContext(NonCancellable){withTimeoutOrNull(12_000){runCatching{request("DELETE",path)}}}}
 }
 suspend fun status(id:String):JsonObject {require(id.matches(Regex("[a-f0-9-]{36}")));return request("GET","v1/jobs/$id")}
 suspend fun downloadArtifact(id:String,path:String,sink:OutputStream){
  require(id.matches(Regex("[a-f0-9-]{36}")))
  require(path.isNotBlank() && !path.startsWith('/') && '\\' !in path && path.split('/').none{it in setOf("",".","..")}){"运行端产物路径无效"}
  val url=config.endpoint("v1/jobs/$id/artifacts").newBuilder().apply{path.split('/').forEach{addPathSegment(it)}}.build()
  suspendCancellableCoroutine<Unit>{cont->
   val req=Request.Builder().url(url).header("Authorization","Bearer ${config.token}").get().build()
   val call=http.newCall(req);cont.invokeOnCancellation{call.cancel()}
   call.enqueue(object:Callback{
    override fun onFailure(call:Call,e:IOException){if(cont.isActive)cont.resumeWithException(IOException("运行端产物下载失败："+config.redact(e.message.orEmpty())))}
    override fun onResponse(call:Call,response:Response){response.use{try{
     require(it.code==200){"运行端产物下载 HTTP ${it.code}"}
     val body=requireNotNull(it.body);require(body.contentLength()<=128L*1024*1024 || body.contentLength()<0){"运行端产物超过 128 MiB"}
     body.byteStream().use{input->val buffer=ByteArray(65536);var total=0L;while(cont.isActive){val n=input.read(buffer);if(n<0)break;total+=n;require(total<=128L*1024*1024){"运行端产物超过 128 MiB"};sink.write(buffer,0,n)}}
     sink.flush();if(cont.isActive)cont.resume(Unit)
    }catch(e:Exception){if(cont.isActive)cont.resumeWithException(e)}}}
   })
  }
 }
 suspend fun cancel(id:String){require(id.matches(Regex("[a-f0-9-]{36}")));request("DELETE","v1/jobs/$id")}
}
