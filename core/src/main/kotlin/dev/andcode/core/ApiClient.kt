package dev.andcode.core

 import kotlinx.coroutines.suspendCancellableCoroutine
 import kotlinx.coroutines.delay
 import kotlinx.coroutines.launch
 import kotlinx.coroutines.coroutineScope
 import kotlinx.coroutines.async
 import kotlinx.coroutines.cancelAndJoin
 import kotlinx.coroutines.selects.select
 import kotlinx.coroutines.withTimeoutOrNull
 import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.IOException
import java.io.Reader
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

class ApiRequestStopped:Exception("用户停止")
internal class EmptyReplyException(message:String,val retryable:Boolean=true):IllegalArgumentException(message)

class ApiClient private constructor(
 internal val retryPolicy:RetryPolicy,
 internal val retryDelay:suspend(Long)->Unit,
 private val http:OkHttpClient,
 private val streamHttp:OkHttpClient,
 private val networkFailure:(String,Throwable)->Unit,
 internal val routeHealth:RouteHealthRegistry,
) {
 constructor(
  retryPolicy:RetryPolicy=RetryPolicy(),
  retryDelay:suspend(Long)->Unit={delay(it)},
  client:OkHttpClient=OkHttpClient.Builder().retryOnConnectionFailure(false).connectTimeout(20,TimeUnit.SECONDS).readTimeout(180,TimeUnit.SECONDS).callTimeout(200,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build(),
  networkFailure:(String,Throwable)->Unit={_,_->},
  routeHealth:RouteHealthRegistry=RouteHealthRegistry.default,
 ):this(
  retryPolicy,
  retryDelay,
  controlledTransport(client),
  controlledTransport(client).newBuilder().readTimeout(0,TimeUnit.MILLISECONDS).callTimeout(0,TimeUnit.MILLISECONDS).build(),
  networkFailure,
  routeHealth,
 )
 /** Lightweight child client sharing the same OkHttp connection pool and dispatcher, with isolated stop/cancel state. */
 fun child():ApiClient = ApiClient(retryPolicy,retryDelay,http,streamHttp,networkFailure,routeHealth)
 // SSE reasoning may legitimately be silent for minutes. The user can cancel an active stream at any time.
 private val stop=TaskStopSignal()
 // Only model discovery uses the non-streaming transport. Preserve stricter caller limits.
 private val modelHttp by lazy {
  fun timeout(current:Int,cap:Int)=(if(current<=0) cap else minOf(current,cap)).toLong()
  http.newBuilder()
   .connectTimeout(timeout(http.connectTimeoutMillis,12_000),TimeUnit.MILLISECONDS)
   .readTimeout(timeout(http.readTimeoutMillis,20_000),TimeUnit.MILLISECONDS)
   .callTimeout(timeout(http.callTimeoutMillis,25_000),TimeUnit.MILLISECONDS)
   .build()
 }
  private val callLock=Any()
  private val activeCalls=ConcurrentHashMap.newKeySet<Call>()
  private val stopCalls=ConcurrentHashMap.newKeySet<Call>()
  private fun removeActiveCall(call:Call){synchronized(callLock){activeCalls.remove(call)}}
  private fun cancelCallAsync(call:Call) {
   kotlinx.coroutines.Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable {
    try {
     call.cancel()
    } catch(error:Exception) {
     val logger=java.util.logging.Logger.getLogger(ApiClient::class.java.name)
     logger.warning("api-cancel: ${error.javaClass.simpleName}")
     try { networkFailure("api-cancel",error) } catch(reportError:Exception) {
      logger.warning("api-cancel diagnostic: ${reportError.javaClass.simpleName}")
     }
    }
   })
  }
  fun stopActiveRequests():Boolean {
   stop.request()
   val (hadActive,calls)=synchronized(callLock){activeCalls.isNotEmpty() to activeCalls.filter(stopCalls::add)}
   calls.forEach(::cancelCallAsync)
   return hadActive
  }
 constructor(client:OkHttpClient):this(RetryPolicy(),{delay(it)},client)
 private fun requestBuilder(config:ApiConfig)=Request.Builder().apply {
  config.identity.headers().forEach{(name,value)->header(name,value)}
 }
 private fun authenticatedBuilder(config:ApiConfig,url:HttpUrl)=requestBuilder(config).apply {
  val host=url.host.lowercase()
  when(config.protocol) {
   Protocol.CLAUDE -> {
    header("x-api-key",config.key)
    header("anthropic-version",ANTHROPIC_VERSION)
    if(host!="api.anthropic.com") header("Authorization","Bearer ${config.key}")
   }
   Protocol.GEMINI -> {
    header("x-goog-api-key",config.key)
    if(host!="generativelanguage.googleapis.com") header("Authorization","Bearer ${config.key}")
   }
   Protocol.CHAT, Protocol.RESPONSES -> header("Authorization","Bearer ${config.key}")
  }
 }

 suspend fun reply(config:ApiConfig,messages:List<Message>,system:String,tools:JsonArray,onDelta:(String)->Unit):ModelReply = replyWithRetry(config,messages,system,tools,{},onDelta)
 suspend fun replyWithRetry(config:ApiConfig,messages:List<Message>,system:String,tools:JsonArray,onRetry:RetryListener,onDelta:(String)->Unit):ModelReply =
  replyWithScreen(config,messages,system,tools,onRetry,null,onDelta=onDelta)
 internal suspend fun replyWithScreen(config:ApiConfig,messages:List<Message>,system:String,tools:JsonArray,onRetry:RetryListener,jpeg:String?,pictures:List<TurnPicture> = emptyList(),retrySession:RetrySession=RetrySession(retryPolicy),summaryTarget:Int?=null,retryOnPartial:Boolean=false,explicitSummaryEffort:Boolean=false,onUsage:(StepUsage)->Unit={},summaryNoProgressTimeoutMillis:Long?=null,onDelta:(String)->Unit):ModelReply {
  suspend fun ask(onRetry:RetryListener,onUsage:(StepUsage)->Unit):ModelReply {
  val routePlan=config.route?.takeIf{it.targets.isNotEmpty()}
  if(routePlan!=null) {
   return replyWithRoute(config,routePlan,messages,system,tools,onRetry,jpeg,pictures,retrySession,summaryTarget,retryOnPartial,explicitSummaryEffort,onUsage,summaryNoProgressTimeoutMillis,onDelta)
  }
  val request=buildReplyRequest(config,messages,system,tools,jpeg,pictures,summaryTarget,explicitSummaryEffort)
  var streamedAny=false
  val trackingDelta:(String)->Unit={ chunk ->
   if(chunk.isNotBlank())streamedAny=true
   onDelta(chunk)
  }
  return perform(config,request,onRetry,stream=true,hasPartialOutput={streamedAny},retryOnPartial=retryOnPartial,onAttemptStart={streamedAny=false;onUsage(StepUsage())},session=retrySession) { response ->
    parseReplyResponse(config,response,onUsage,trackingDelta)
   }
  }
  // Only an active request is watched for silence. Segment and retry time share a separate deadline.
  return coroutineScope {
   val last = java.util.concurrent.atomic.AtomicLong(0L)
   val noProgressMillis = if (summaryTarget != null) summaryNoProgressTimeoutMillis ?: SummaryWindow.NO_PROGRESS_MILLIS else 180_000L
   val noProgressNanos = noProgressMillis.coerceAtLeast(0L) * 1_000_000L
   val noProgressLabel = if (summaryTarget != null) "摘要连续 ${noProgressMillis/1000} 秒无有效数据" else "连续 180 秒无有效数据"
   val watchdog = if (noProgressNanos > 0L) launch {
    while (true) {
     delay(1000L)
     val mark = last.get()
     if (mark != 0L && System.nanoTime() - mark >= noProgressNanos && last.compareAndSet(mark, 0L))
      throw ApiFailure(FailureKind.NETWORK,"$noProgressLabel，已停止本次请求",retryable=false)
    }
   } else null
   try {
    ask({ notice ->
     last.set(0L)
     if (summaryTarget != null) onUsage(StepUsage(phase=StepUsage.Phase.RETRY,retry=notice.failedAttempt))
     onRetry(notice)
    }) { snapshot ->
     val now = when {
      snapshot.phase == StepUsage.Phase.WAIT && snapshot.tokens == null -> System.nanoTime()
      snapshot.at != 0L -> snapshot.at
      else -> last.get()
     }
     last.set(now)
     onUsage(snapshot.copy(at=now, idleLimitSeconds=noProgressMillis.takeIf { it > 0L }?.div(1000L)))
    }
   } finally { watchdog?.cancel() }
  }
 }
 private fun buildReplyRequest(config:ApiConfig,messages:List<Message>,system:String,tools:JsonArray,jpeg:String?,pictures:List<TurnPicture>,summaryTarget:Int?,explicitSummaryEffort:Boolean):Request {
  require(config.key.isNotBlank() && config.key.all{it.code in 33..126}) { "API Key 不能为空或包含空白、控制字符和非 ASCII 字符" }
  val endpointUrl=Urls.endpoint(config.baseUrl,config.protocol,config.model)
  return authenticatedBuilder(config,endpointUrl)
   .url(endpointUrl)
   .header("Accept","text/event-stream, application/json")
   .post(payload(config,messages,system,tools,jpeg,pictures,summaryTarget,explicitSummaryEffort).toString().toRequestBody("application/json".toMediaType()))
   .build()
 }
 private fun parseReplyResponse(config:ApiConfig,response:Response,onUsage:(StepUsage)->Unit,trackingDelta:(String)->Unit):ModelReply {
  val body=response.body ?: throw EmptyReplyException("HTTP ${response.code} · 接口返回空响应体（协议=${config.protocol.name}）",retryable=true)
  val contentType=body.contentType()?.toString().orEmpty()
  val reader=body.charStream().buffered()
  var c:Int
  do {reader.mark(2);c=reader.read()} while(c!=-1 && c.toChar().isWhitespace())
  reader.reset()
  if(c==-1)throw EmptyReplyException("HTTP ${response.code} · 服务端返回空白响应体（协议=${config.protocol.name}${if(contentType.isNotBlank())"，Content-Type=$contentType" else ""}）",retryable=true)
  if(c=='<'.code){
   val snippet=runCatching{reader.readTextLimited(4096)}.getOrDefault("")
   val lower=snippet.lowercase()
   val transientHtml=listOf("500","502","503","504","520","521","522","523","524","525","526","529","530","bad gateway","service unavailable","gateway timeout","temporarily unavailable","cloudflare","overloaded","internal server error").any{it in lower}
   throw ApiFailure(
    if(transientHtml)FailureKind.NETWORK else FailureKind.PROTOCOL,
    if(transientHtml)"HTTP ${response.code} · 网关返回临时错误页面（HTML），将自动重试" else "返回了 HTML 或 XML，预期为 ${config.protocol.name} 的 JSON 或事件流。请检查中转站和 Base URL。",
    statusCode=response.code,
    retryable=transientHtml,
   )
  }
  return if(c!='{'.code && c!='['.code) SseParser.parseMetered(reader,config.protocol,onUsage,trackingDelta)
  else {
   val raw=try{reader.readTextLimited(4*1024*1024)}catch(e:ResponseSizeExceeded){
    throw ApiFailure(FailureKind.PROTOCOL,"JSON 响应超过大小限制",statusCode=response.code,sizeLimit=true)
   }
   if(raw.isBlank())throw EmptyReplyException("HTTP ${response.code} · 服务端返回空白 JSON 正文（协议=${config.protocol.name}）",retryable=true)
   val parsed=try{Json.parseToJsonElement(raw)}catch(e:Exception){
    throw ApiFailure(FailureKind.PROTOCOL,"HTTP ${response.code} · JSON 响应解析失败（协议=${config.protocol.name}，收到 ${raw.length} 字符，${e.javaClass.simpleName}）",statusCode=response.code,retryable=true)
   }
   val reply=if(parsed is JsonArray && config.protocol==Protocol.GEMINI) SseParser.geminiArrayReply(parsed)
             else SseParser.jsonReply(parsed.jsonObject,config.protocol)
   trackingDelta(reply.text)
   onUsage(reply.outputSnapshot())
   reply
  }
 }
 private fun messagesForRouteTarget(messages:List<Message>,target:ApiConfig,switched:Boolean):List<Message> {
  if(messages.isEmpty()) return messages
  val needsPortable=when(target.protocol) {
   Protocol.RESPONSES -> switched || messages.any { m ->
    m.role=="assistant" && m.items.isNotEmpty() && m.items.any { it.text("type").isBlank() }
   }
   Protocol.GEMINI -> messages.any { m ->
    m.role=="assistant" && m.items.isNotEmpty() && m.items.any {
     !it.containsKey("text") && !it.containsKey("functionCall") && !it.containsKey("thought") && !it.containsKey("thoughtSignature")
    }
   }
   Protocol.CHAT, Protocol.CLAUDE -> false
  }
  return if(needsPortable) ConversationHistory.readyForTurn(messages,portable=true) else messages
 }
 private suspend fun replyWithRoute(
  rootConfig:ApiConfig,
  plan:RoutePlan,
  messages:List<Message>,
  system:String,
  tools:JsonArray,
  onRetry:RetryListener,
  jpeg:String?,
  pictures:List<TurnPicture>,
  retrySession:RetrySession,
  summaryTarget:Int?,
  retryOnPartial:Boolean,
  explicitSummaryEffort:Boolean,
  onUsage:(StepUsage)->Unit,
  summaryNoProgressTimeoutMillis:Long?,
  onDelta:(String)->Unit,
 ):ModelReply {
  var failoverIndex=0
  var lastFailure:ApiFailure?=null
  val previousStickyKey=routeHealth.stickyTargetKey(plan)
  while(true) {
   stop.check()
   val wave=routeHealth.pickWave(plan)
   require(wave.candidates.isNotEmpty()) { "路由组「${plan.groupName}」没有可用节点" }
   if(wave.allCoolingDown && wave.earliestReadyInMillis>0L) {
    val waitProbe=ApiFailure(
     FailureKind.RATE_LIMIT,
     "路由组「${plan.groupName}」全部节点冷却中，等待最早节点恢复",
     retryAfterMillis=wave.earliestReadyInMillis.coerceAtMost(retryPolicy.maxDelayMillis),
     retryable=true,
    )
    if(!waitForRetry(retrySession,waitProbe){notice->onRetry(notice.copy(reason=rootConfig.redact(notice.reason)))}) {
     throw retrySession.exhausted(lastFailure ?: waitProbe)
    }
    continue
   }
   var waveRetryableFailure:ApiFailure?=null
   var waveFailure:ApiFailure?=null
   var allContextLimit=true
   for(i in wave.candidates.indices) {
    stop.check()
    val target=wave.candidates[i].withExtraSecrets(listOf(rootConfig.key)+rootConfig.protectedSecrets)
    val currentKey=routeHealth.nodeKey(plan.groupId,target)
    val switched=when {
     i>0 -> true
     previousStickyKey!=null -> previousStickyKey!=currentKey
     else -> plan.targets.firstOrNull()?.let { it.id!=target.id || it.protocol!=target.protocol }==true
    }
    val effectiveMessages=messagesForRouteTarget(messages,target,switched)
    var streamedAny=false
    val trackingDelta:(String)->Unit={ chunk ->
     if(chunk.isNotBlank()) streamedAny=true
     onDelta(chunk)
    }
    onUsage(StepUsage())
    try {
     val request=buildReplyRequest(target,effectiveMessages,system,tools,jpeg,pictures,summaryTarget,explicitSummaryEffort)
     val reply=performOnce(target,request,stream=true) { response ->
      parseReplyResponse(target,response,onUsage,trackingDelta)
     }
     routeHealth.recordSuccess(plan,target)
     return reply.copy(servedBy="${target.name} · ${target.model}")
    } catch(e:CancellationException) {
     throw e
    } catch(e:ApiRequestStopped) {
     throw e
    } catch(e:ApiFailure) {
     if(e.toolConflict) {
      routeHealth.recordFailure(plan,target,e)
      throw e
     }
     if(streamedAny && !retryOnPartial) {
      if(!e.contextLimit && !e.sizeLimit) routeHealth.recordFailure(plan,target,e)
      throw e
     }
     lastFailure=e
     waveFailure=e
     if(!e.contextLimit) allContextLimit=false
     if(!e.contextLimit && !e.sizeLimit) routeHealth.recordFailure(plan,target,e)
     if(e.retryable || e.kind in setOf(FailureKind.RATE_LIMIT,FailureKind.NETWORK)) {
      if(waveRetryableFailure==null) waveRetryableFailure=e
     }
     val nextTarget=wave.candidates.getOrNull(i+1)
     if(nextTarget!=null) {
      failoverIndex++
      val shortWhy=rootConfig.redact(e.message.orEmpty()).wholePrefix(160)
      onRetry(RetryNotice(
       failedAttempt=failoverIndex,
       maxAttempts=0,
       delayMillis=0L,
       reason="路由「${plan.groupName}」节点 ${target.name}（${target.model}）失败：$shortWhy；自动切换至 ${nextTarget.name}（${nextTarget.model}）",
      ))
     }
    }
   }
   val finalWaveError=waveRetryableFailure ?: waveFailure ?: error("路由组「${plan.groupName}」调用失败")
   if(allContextLimit) throw finalWaveError
   val canRetryWave=waveRetryableFailure!=null || plan.targets.size>1 && finalWaveError.kind in setOf(FailureKind.RATE_LIMIT,FailureKind.NETWORK)
   val retryCandidate=if(canRetryWave && !finalWaveError.retryable) {
    ApiFailure(finalWaveError.kind,finalWaveError.message.orEmpty(),finalWaveError.statusCode,finalWaveError.retryAfterMillis,retryable=true,retryForbidden=finalWaveError.retryForbidden,sizeLimit=finalWaveError.sizeLimit,contextLimit=finalWaveError.contextLimit)
   } else finalWaveError
   if(!waitForRetry(retrySession,retryCandidate){notice->onRetry(notice.copy(reason=rootConfig.redact(notice.reason)))}) {
    throw retrySession.exhausted(finalWaveError)
   }
  }
 }
 suspend fun models(config:ApiConfig,onRetry:RetryListener={}):List<String> {
  require(config.key.isNotBlank() && config.key.all{it.code in 33..126}) { "API Key 不能为空或包含空白、控制字符和非 ASCII 字符" }
  val url=Urls.models(config.baseUrl,config.protocol)
  val request=authenticatedBuilder(config,url).url(url).header("Accept","application/json").build()
  // A settings probe must never inherit an unlimited conversation retry loop.
  val policy=retryPolicy.copy(
   maxAttempts=if(retryPolicy.maxAttempts==1) 1 else 2,
   maxWaitMillis=if(retryPolicy.unlimitedWait) 5_000L else minOf(5_000L,retryPolicy.maxWaitMillis),
   unlimitedWait=false,
  )
  return withTimeoutOrNull(30_000L) {
   perform(config,request,onRetry,session=RetrySession(policy)) { response ->
    val raw=response.body?.charStream()?.readTextLimited(1024*1024)?.trim().orEmpty()
    if(raw.isBlank()) throw ApiFailure(FailureKind.PROTOCOL,"模型列表为空，请检查 Base URL")
    if(raw.startsWith('<')) throw ApiFailure(FailureKind.PROTOCOL,"模型接口返回了网页，请检查 Base URL 是否指向 API")
    val root=try { Json.parseToJsonElement(raw) } catch(_:IllegalArgumentException) {
     throw ApiFailure(FailureKind.PROTOCOL,"模型列表不是有效的 JSON，请检查 Base URL")
    }
    val obj=root as? JsonObject
    val data=(root as? JsonArray) ?: (obj?.get("data") as? JsonArray)
    val gemini=config.protocol==Protocol.GEMINI
    fun ids(entries:JsonArray?):List<String> = entries.orEmpty().mapNotNull { el ->
     val item=el as? JsonObject
     if(gemini && item!=null) {
      val methods=item.array("supportedGenerationMethods").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
      if(methods.isNotEmpty() && "generateContent" !in methods) return@mapNotNull null
     }
     val id=when {
      el is JsonPrimitive && el.isString -> el.content
      item==null -> return@mapNotNull null
      gemini -> item.text("name").ifBlank { item.text("id") }.removePrefix("models/")
      else -> item.text("id")
     }
     id.trim().takeIf { it.isNotEmpty() && it.length<=256 && it.none { c->c.isWhitespace() || c.isISOControl() } }
    }
    val primary=if(gemini) ids(obj?.get("models") as? JsonArray) else emptyList()
    primary.ifEmpty { ids(data) }.distinct().ifEmpty {
     throw ApiFailure(FailureKind.PROTOCOL,"模型列表不是兼容的格式，可手动填写模型 ID")
    }
   }
  } ?: throw ApiFailure(FailureKind.NETWORK,"读取模型列表超过 30 秒，已停止请求，请检查网络或手动填写模型 ID",retryable=false)
 }
 suspend fun test(config:ApiConfig, tip:(String)->Unit={}):String {
  require(config.model.isNotBlank()) { "请填写模型 ID" };require(config.key.isNotBlank()) { "请填写 API Key" }
  val result=withTimeoutOrNull(60_000L){
   replyWithRetry(config,listOf(Message("user","Reply with OK.")),"Connection test. Reply briefly.",JsonArray(emptyList()),{
    tip("第${it.failedAttempt}次重试，${(it.delayMillis+999)/1000} 秒后重试：${config.redact(it.reason).take(96)}")
   }){}
  }
   ?:throw ApiFailure(FailureKind.NETWORK,"连接测试超过 60 秒，请检查网络或稍后重试",retryable=false)
  require(result.text.isNotBlank()){ "连接测试未返回文本，请核对模型与协议" }
  return config.redact("连接成功 · ${config.name} · ${config.model} · ${config.protocol.name}：${result.text.take(100)}")
 }
 internal suspend fun waitForRetry(session:RetrySession,failure:ApiFailure,onRetry:RetryListener):Boolean = stop.operation {
  while(true){
   val notice=session.next(failure,configSafeMessage(failure))?:return@operation false
   onRetry(notice)
   val waitCompleted=coroutineScope {
    val timer=async { retryDelay(notice.delayMillis);true }
    val changed=async { session.awaitPolicyChange();false }
    try { select<Boolean> { timer.onAwait { it }; changed.onAwait { it } } }
    finally { timer.cancelAndJoin();changed.cancelAndJoin() }
   }
   if(waitCompleted)return@operation true
  }
  @Suppress("UNREACHABLE_CODE") false
 }
 private fun configSafeMessage(failure:ApiFailure)=failure.message?.takeIf{it.isNotBlank()}?:failure.javaClass.simpleName
 private suspend fun <T> perform(config:ApiConfig,request:Request,onRetry:RetryListener={},stream:Boolean=false,hasPartialOutput:()->Boolean={false},retryOnPartial:Boolean=false,onAttemptStart:()->Unit={},session:RetrySession=RetrySession(retryPolicy),parse:(Response)->T):T {
  while(true) {
   stop.check()
   onAttemptStart()
   try{return performOnce(config,request,stream,parse)}catch(e:CancellationException){throw e}catch(e:ApiFailure){
    // After text arrives, Agent continues with the saved prefix rather than replaying it.
    // Callers without an outer continuation loop (e.g. ContextCompactor) pass retryOnPartial=true.
    if(e.toolConflict || (stream && !retryOnPartial && hasPartialOutput()))throw e
    if(!waitForRetry(session,e){notice->onRetry(notice.copy(reason=config.redact(notice.reason)))})throw session.exhausted(e)
   }
  }
 }
 // Keep API exceptions out of OkHttp callback frames; unwrap them only on the resumed coroutine.
 private sealed interface CallbackResult<out T> {
  data class Value<T>(val value:T):CallbackResult<T>
  data class Failure(val error:Exception):CallbackResult<Nothing>
 }
 private suspend fun <T> performOnce(config:ApiConfig,request:Request,stream:Boolean,parse:(Response)->T):T {
  val outcome=suspendCancellableCoroutine<CallbackResult<T>> { continuation ->
   val began=System.nanoTime()
   fun record(stage:String,error:Throwable){runCatching{networkFailure("$stage-${(System.nanoTime()-began)/1_000_000_000}s",error)}}
   fun describeError(error:Throwable):String {
    if(error is java.io.EOFException || error.message.orEmpty().contains("unexpected end of stream",true)){
     return "上游连接意外关闭（网络流提前结束）"
    }
    val name=error.javaClass.simpleName.ifBlank{"Error"}
    val msg=error.message?.trim().orEmpty()
    return if(msg.isBlank()) name else "$name: $msg"
   }
   fun extractHttpReason(code:Int,statusMessage:String,body:String,requestId:String?):String {
    val parsed=runCatching {
     val root=Json.parseToJsonElement(body).jsonObject
     val errObj=root["error"] as? JsonObject
     val errCode=errObj?.text("code").orEmpty().ifBlank{errObj?.text("type").orEmpty()}.ifBlank{errObj?.text("status").orEmpty()}.ifBlank{root.text("code").ifBlank{root.text("type")}}
     val errMsg=errObj?.text("message").orEmpty().ifBlank{(root["error"] as? JsonPrimitive)?.contentOrNull.orEmpty()}.ifBlank{root.text("message")}.ifBlank{root.text("detail")}.ifBlank{root.text("msg")}
     val incomplete=root.obj("incomplete_details")
     val nestedIncomplete=root.obj("response").obj("incomplete_details")
     val reason=incomplete.text("reason").ifBlank{incomplete.text("message")}.ifBlank{nestedIncomplete.text("reason")}.ifBlank{nestedIncomplete.text("message")}
     val enriched=if(reason.isNotBlank() && reason !in errMsg)listOf(errMsg,reason).filter(String::isNotBlank).joinToString(" · ") else errMsg
     listOf(errCode.takeIf{it.isNotBlank()}?.let{"[$it]"},enriched.takeIf{it.isNotBlank()}).filterNotNull().joinToString(" ")
    }.getOrNull().orEmpty()
    val core=parsed.ifBlank{body.trim().take(500)}.ifBlank{statusMessage.trim()}.ifBlank{"服务端未返回错误正文"}
    val reqSuffix=requestId?.trim()?.takeIf{it.isNotBlank()}?.let{" · req=${it.take(64)}"}.orEmpty()
    return "HTTP $code${statusMessage.trim().takeIf{it.isNotBlank() && !core.startsWith(it,true)}?.let{" ($it)"}.orEmpty()} · $core$reqSuffix"
   }
   var responseCode:Int?=null
   var requestId:String?=null
   var serverForbidsRetry=false
   var serverDelay:Long?=null
   fun failure(error:Exception):Exception {
    if(error is CancellationException || error is ApiRequestStopped)return error
    val parsed=when(error){
     is ApiFailure->error
     is ToolCallConflict->ApiFailure(FailureKind.PROTOCOL,error.message.orEmpty(),toolConflict=true)
     is EmptyReplyException->ApiFailure(FailureKind.PROTOCOL,error.message?:"接口返回空响应",retryable=error.retryable)
     is IOException->{
      if(continuation.isActive && !stop.requested)record(if(stream)"api-stream" else "api-body",error)
      ApiFailure(FailureKind.NETWORK,"流式连接中断（${describeError(error)}）；已保留收到的内容",retryable=error !is javax.net.ssl.SSLException)
     }
     else->ApiFailure(FailureKind.PROTOCOL,"协议解析失败（${describeError(error)}）")
    }
    var message=parsed.message.orEmpty().removePrefix("HTTP 200 · ")
    responseCode?.let{if(!message.startsWith("HTTP $it"))message="HTTP $it · $message"}
    requestId?.let{if(!message.contains("req=$it"))message+=" · req=${it.take(64)}"}
    return ApiFailure(parsed.kind,config.redact(message).wholePrefix(900),responseCode?:parsed.statusCode,parsed.retryAfterMillis?:serverDelay,parsed.retryable,parsed.retryForbidden||serverForbidsRetry,parsed.sizeLimit,parsed.contextLimit,parsed.toolConflict)
   }
   val call=(if(stream)streamHttp else modelHttp).newCall(request)
   val alreadyStopped=synchronized(callLock){if(stop.requested)true else {activeCalls+=call;false}}
   if(alreadyStopped){continuation.resume(CallbackResult.Failure(ApiRequestStopped()));return@suspendCancellableCoroutine}
     continuation.invokeOnCancellation {
      val cancel=synchronized(callLock){activeCalls.remove(call) && call !in stopCalls}
      if(cancel)cancelCallAsync(call)
     }
   call.enqueue(object:Callback {
    override fun onFailure(call:Call,e:IOException) {
      removeActiveCall(call)
     if(!continuation.isActive){stopCalls.remove(call);return}
     val stopped=stopCalls.remove(call)
      if(stopped || stop.requested)continuation.resume(CallbackResult.Failure(ApiRequestStopped()))
     else {record("api-headers",e);if(continuation.isActive)continuation.resume(CallbackResult.Failure(ApiFailure(FailureKind.NETWORK,config.redact("网络连接失败（${describeError(e)}）"),retryable=e !is javax.net.ssl.SSLException)))}
    }
    override fun onResponse(call:Call,response:Response) {
      if(!continuation.isActive){removeActiveCall(call);stopCalls.remove(call);response.close();return}
     responseCode=response.code
     serverDelay=RetryPolicy.retryAfter(response.header("Retry-After"))
     requestId=response.header("x-request-id")?:response.header("request-id")?:response.header("cf-ray")
     // On HTTP 200 SSE streams or any 5xx server/gateway failure, proxies often forward
     // X-Should-Retry: false; keep retrying those transient failures unless x-andcode-retry forbids it.
     val serverTransient=isRetryableServerError(response.code)
     serverForbidsRetry=response.header("x-andcode-retry").equals("false",true) ||
      (!response.isSuccessful && !serverTransient && response.header("X-Should-Retry").equals("false",true))
     val result=try {
      response.use { received ->
       if(!received.isSuccessful) {
        // Even a large proxy error page must not replace an HTTP status with a parsing failure.
        val body=try{received.peekBody(16_000L).string()}catch(_:IOException){""}
        val kind=classifyFailure(received.code,body)
        val reason=extractHttpReason(received.code,received.message,body,requestId)
        val contextLimit=isContextLengthFailure(received.code,body)
        CallbackResult.Failure(ApiFailure(kind,config.redact(reason).wholePrefix(900),received.code,serverDelay,isRetryableHttpCode(received.code),serverForbidsRetry,received.code==413 || contextLimit,contextLimit))
       } else CallbackResult.Value(parse(received))
      }
    }catch(error:Exception){
       if(!continuation.isActive){removeActiveCall(call);stopCalls.remove(call);return}
      CallbackResult.Failure(if(stopCalls.contains(call))ApiRequestStopped() else failure(error))
      }finally{removeActiveCall(call)}
      if(continuation.isActive){
       val delivered=if(stopCalls.remove(call))CallbackResult.Failure(ApiRequestStopped()) else result
       continuation.resume(delivered)
      }else stopCalls.remove(call)
    }
   })
  }
  stop.check()
  return when(outcome){
   is CallbackResult.Value->outcome.value
   is CallbackResult.Failure->throw outcome.error
  }
 }
 companion object {
  internal fun isRetryableServerError(code:Int):Boolean = code in 500..599
  internal fun isRetryableHttpCode(code:Int):Boolean = code in setOf(408,425,429) || isRetryableServerError(code)
  private val contextLengthPhrases=listOf(
   "context_length_exceeded",
   "context_window_exceeded",
   "maximum context length",
   "exceeds the context window",
   "exceeds the maximum number of tokens",
   "prompt is too long",
   "input is too long",
   "request_too_large",
   "token count exceeds",
   "too many tokens",
   "max_prompt_tokens",
   "input tokens exceed",
   "context length exceeded",
  )
  internal fun isContextLengthFailure(code:Int?,text:String):Boolean {
   val lower=text.lowercase()
   return contextLengthPhrases.any{it in lower}
  }
  const val CLIENT_USER_AGENT="claude-cli/2.1.346 (external, sdk-cli)"
  const val CLIENT_APP="cli"
  const val ANTHROPIC_VERSION="2023-06-01"
  const val STAINLESS_PACKAGE_VERSION="0.128.0"
  const val STAINLESS_RUNTIME_VERSION="v26.12.1"
  private fun parseJsonArgs(raw:String):JsonObject = runCatching {
   val el=Json.parseToJsonElement(raw.ifBlank{"{}"})
   el as? JsonObject ?: buildJsonObject {}
  }.getOrElse { buildJsonObject {} }

  private fun sanitizeGeminiSchema(element:JsonElement):JsonElement = when(element) {
   is JsonObject -> JsonObject(element.filterKeys { it != "additionalProperties" && it != "\$schema" }.mapValues { sanitizeGeminiSchema(it.value) })
   is JsonArray -> JsonArray(element.map(::sanitizeGeminiSchema))
   else -> element
  }

  private val MAX_COMPLETION_TOKEN_MODEL = Regex("""(?:^|/)(?:o1|o3|o4|gpt-5)(?:[-._/]|$)""", RegexOption.IGNORE_CASE)

  internal fun usesMaxCompletionTokens(model:String):Boolean =
   MAX_COMPLETION_TOKEN_MODEL.containsMatchIn(model.trim())

  internal fun reservedOutputTokens(payload:JsonObject,fallback:Int):Int {
   val direct = (payload["max_tokens"] as? JsonPrimitive)?.intOrNull
    ?: (payload["max_completion_tokens"] as? JsonPrimitive)?.intOrNull
    ?: (payload["max_output_tokens"] as? JsonPrimitive)?.intOrNull
    ?: (payload.obj("generationConfig")["maxOutputTokens"] as? JsonPrimitive)?.intOrNull
   return direct?.takeIf { it > 0 } ?: fallback
  }

  private fun claudeThinkingBudget(effort:String):Int = when(ReasoningEffort.apiValue(effort)) {
   "low" -> 1024
   "medium" -> 2048
   "high" -> 4096
   "xhigh" -> 8192
   else -> 16384
  }

  private fun geminiThinkingBudget(effort:String):Int = when(ReasoningEffort.apiValue(effort)) {
   "low" -> 1024
   "medium" -> 4096
   "high" -> 8192
   "xhigh" -> 16384
   else -> 24576
  }

  /** Remove malformed Responses output items before replaying history. Some gateways
   * return a message/content block without `text`; replaying that raw item causes
   * persistent errors such as input[n].content[0].text missing. */
  internal fun cleanResponsesItem(raw:JsonObject):JsonObject? {
   val type=raw.text("type")
   if(type.isBlank())return null
   fun hasString(obj:JsonObject,key:String)=obj[key] is JsonPrimitive && (obj[key] as JsonPrimitive).isString
   return when(type) {
    "message" -> {
     when(val content=raw["content"]) {
      is JsonArray -> {
       val blocks=content.mapNotNull { value ->
        val block=value as? JsonObject ?: return@mapNotNull null
        val blockType=block.text("type")
        when(blockType) {
         "output_text","input_text","text" -> block.takeIf { hasString(it,"text") && it.text("text").isNotEmpty() }
         "refusal" -> block.takeIf { hasString(it,"refusal") && it.text("refusal").isNotBlank() }
         else -> null
        }
       }
       if(blocks.isEmpty()) null else JsonObject(raw + ("content" to JsonArray(blocks)))
      }
      is JsonPrimitive -> if(content.isString && content.content.isNotEmpty()) raw else null
      else -> null
     }
    }
    "function_call" -> raw.takeIf {
     raw.text("call_id").isNotBlank() && raw.text("name").isNotBlank() && hasString(raw,"arguments")
    }
    "function_call_output" -> raw.takeIf {
     raw.text("call_id").isNotBlank() && (hasString(raw,"output") || raw["output"] is JsonObject || raw["output"] is JsonArray)
    }
    // Reasoning items may legitimately contain only encrypted content. Keep them
    // unless they carry an explicitly malformed content array.
    "reasoning" -> {
     val fields = raw.toMutableMap()
     for (key in listOf("summary","content")) {
      if (key !in raw) continue
      val blocks = raw.array(key).filterIsInstance<JsonObject>().filter {
       hasString(it, "text") && it.text("text").isNotEmpty()
      }
      if (blocks.isEmpty() && key=="content") fields.remove(key) else fields[key]=JsonArray(blocks)
     }
     JsonObject(fields).takeIf { it.text("encrypted_content").isNotEmpty() || it.text("id").isNotEmpty() ||
      it.array("summary").isNotEmpty() || it.array("content").isNotEmpty() }
    }
    else -> raw
   }
  }

  fun payload(c:ApiConfig,messages:List<Message>,system:String,tools:JsonArray,jpeg:String?=null,pictures:List<TurnPicture> = emptyList(),summaryTarget:Int?=null,explicitSummaryEffort:Boolean=false):JsonObject=buildJsonObject {
   val target=if(pictures.isEmpty())-1 else messages.indexOfLast{it.role=="user" && !ConversationHistory.isSummary(it)}
   require(pictures.isEmpty() || target>=0){"找不到图片对应的消息"}
   val attached=pictures.groupBy { pic ->
    if(pic.ownerId.isBlank()) target else messages.indexOfLast{it.role=="user" && it.turnId==pic.ownerId}
   }
   require(-1 !in attached) { "图片所属消息已不在上下文" }
   val summarizing=summaryTarget!=null
   val effectiveEffort=ReasoningEffort.apiValue(c.reasoningEffort)
   val actualSystem=if(summarizing) system else ReasoningEffort.system(c.reasoningEffort,system,tools)
   when(c.protocol) {
    Protocol.CHAT -> {
     fun content(index:Int,text:String):JsonElement {
       val images=attached[index]?:return JsonPrimitive(text)
       return buildJsonArray {
        if(text.isNotBlank())add(buildJsonObject{put("type","text");put("text",text)})
        for(image in images)add(buildJsonObject{
        put("type","image_url");put("image_url",buildJsonObject{put("url",image.url)})
       })
      }
     }
     fun screen(data:String)=buildJsonObject {
      put("role","user");put("content",buildJsonArray {
       add(buildJsonObject{put("type","text");put("text","Latest phone_use screenshot.")})
       add(buildJsonObject{put("type","image_url");put("image_url",buildJsonObject{put("url","data:image/jpeg;base64,$data")})})
      })
     }
     put("model",c.model);put("stream",true)
     val chatEffort=when {
      summarizing && explicitSummaryEffort -> effectiveEffort
      summarizing -> if(effectiveEffort.isNotEmpty()) "low" else ""
      else -> effectiveEffort
     }
     if(chatEffort.isNotEmpty()) put("reasoning_effort",chatEffort)
     if(summaryTarget!=null) {
      if(usesMaxCompletionTokens(c.model)) put("max_completion_tokens",summaryTarget)
      else put("max_tokens",summaryTarget)
     }
     put("stream_options",buildJsonObject{put("include_usage",true)})
     put("messages",buildJsonArray {
      add(buildJsonObject { put("role","system");put("content",actualSystem) })
      messages.forEachIndexed { index,m -> add(buildJsonObject {
       put("role",m.role);put("content",content(index,m.content))
       if(m.callId.isNotEmpty())put("tool_call_id",m.callId)
       if(m.calls.isNotEmpty())put("tool_calls",buildJsonArray { m.calls.forEach { tc -> add(buildJsonObject { put("id",tc.id);put("type","function");put("function",buildJsonObject { put("name",tc.name);put("arguments",tc.arguments) }) }) } })
      }) }
      jpeg?.let{add(screen(it))}
     })
     if(tools.isNotEmpty())put("tools",tools)
    }
    Protocol.RESPONSES -> {
     fun content(index:Int,text:String):JsonElement {
       val images=attached[index]?:return JsonPrimitive(text)
       return buildJsonArray {
        if(text.isNotBlank())add(buildJsonObject{put("type","input_text");put("text",text)})
        for(image in images)add(buildJsonObject{put("type","input_image");put("image_url",image.url)})
      }
     }
     fun screen(data:String)=buildJsonObject {
      put("role","user");put("content",buildJsonArray {
       add(buildJsonObject{put("type","input_text");put("text","Latest phone_use screenshot.")})
       add(buildJsonObject{put("type","input_image");put("image_url","data:image/jpeg;base64,$data")})
      })
     }
     put("model",c.model);put("stream",true)
     val responsesEffort=when {
      summarizing && explicitSummaryEffort -> effectiveEffort
      summarizing -> if(effectiveEffort.isNotEmpty()) "low" else ""
      else -> effectiveEffort
     }
     if(responsesEffort.isNotEmpty()) put("reasoning",buildJsonObject{put("effort",responsesEffort)})
     if(summaryTarget!=null) put("max_output_tokens",summaryTarget)
     put("instructions",actualSystem)
     val officialOpenAi=runCatching { Urls.endpoint(c.baseUrl,Protocol.RESPONSES,c.model).host=="api.openai.com" }.getOrDefault(false)
     if(officialOpenAi){put("store",false);put("include",buildJsonArray { add("reasoning.encrypted_content") })}
     put("input",buildJsonArray { messages.forEachIndexed { index,m -> when(m.role) {
      "user" -> add(buildJsonObject { put("role","user");put("content",content(index,m.content)) })
      "assistant" -> {
       val clean=m.items.mapNotNull(::cleanResponsesItem)
       val calls = mutableSetOf<String>()
       val fallback = m.content.isNotEmpty() && clean.none { it.text("type")=="message" }
       var inserted=false
       fun restoreText() {
        if(fallback && !inserted){
         add(buildJsonObject { put("role","assistant");put("content",m.content) })
         inserted=true
        }
       }
       for (item in clean) {
        if (item.text("type")=="function_call") {
         restoreText()
         if (!calls.add(item.text("call_id"))) continue
        }
        add(item)
       }
       restoreText()
       m.calls.filter{ calls.add(it.id) }.forEach { tc -> add(buildJsonObject {
        put("type","function_call");put("call_id",tc.id);put("name",tc.name);put("arguments",tc.arguments)
       }) }
      }
      "tool" -> add(buildJsonObject { put("type","function_call_output");put("call_id",m.callId);put("output",m.content) })
     } };jpeg?.let{add(screen(it))} })
     if(tools.isNotEmpty())put("tools",buildJsonArray { tools.forEach { t -> val f=t.jsonObject.obj("function");add(buildJsonObject { put("type","function");put("name",f["name"]!!);put("description",f["description"]!!);put("parameters",f["parameters"]!!);put("strict",false) }) } })
    }
    Protocol.CLAUDE -> {
     put("model",c.model);put("stream",true)
     if(summarizing) {
      if(explicitSummaryEffort && effectiveEffort.isNotEmpty()) {
       val budget=claudeThinkingBudget(c.reasoningEffort)
       put("max_tokens",maxOf(summaryTarget,budget+4096))
       put("thinking",buildJsonObject{put("type","enabled");put("budget_tokens",budget)})
      } else {
       // Do not attach a heavy thinking budget during default compaction summaries.
       put("max_tokens",summaryTarget)
      }
     } else if(effectiveEffort.isNotEmpty()) {
      val budget=claudeThinkingBudget(c.reasoningEffort)
      put("max_tokens",budget+12288)
      put("thinking",buildJsonObject{put("type","enabled");put("budget_tokens",budget)})
     } else {
      put("max_tokens",8192)
     }
     if(actualSystem.isNotBlank()) put("system",actualSystem)
     val claudeMsgs=mutableListOf<Pair<String,MutableList<JsonObject>>>()
     fun push(role:String,blocks:List<JsonObject>) {
      if(blocks.isEmpty())return
      if(claudeMsgs.isNotEmpty() && claudeMsgs.last().first==role) claudeMsgs.last().second.addAll(blocks)
      else claudeMsgs.add(role to blocks.toMutableList())
     }
     messages.forEachIndexed { index,m -> when(m.role) {
      "user" -> {
       val blocks=mutableListOf<JsonObject>()
       if(m.content.isNotBlank() || index !in attached) blocks+=buildJsonObject{put("type","text");put("text",m.content)}
       for(image in attached[index].orEmpty()) {
        val data=image.url.removePrefix("data:image/jpeg;base64,")
        blocks+=buildJsonObject{put("type","image");put("source",buildJsonObject{put("type","base64");put("media_type","image/jpeg");put("data",data)})}
       }
       push("user",blocks)
      }
      "assistant" -> {
       val preserved=m.items.takeIf { items -> items.isNotEmpty() && items.all { it.text("type") in setOf("text","thinking","redacted_thinking","tool_use") } }
       if(preserved!=null) push("assistant",preserved)
       else {
        val blocks=mutableListOf<JsonObject>()
        if(m.content.isNotEmpty()) blocks+=buildJsonObject{put("type","text");put("text",m.content)}
        m.calls.forEach { tc ->
         blocks+=buildJsonObject{put("type","tool_use");put("id",tc.id);put("name",tc.name);put("input",parseJsonArgs(tc.arguments))}
        }
        push("assistant",blocks)
       }
      }
      "tool" -> push("user",listOf(buildJsonObject{put("type","tool_result");put("tool_use_id",m.callId);put("content",m.content)}))
     } }
     jpeg?.let { data ->
      push("user",listOf(
       buildJsonObject{put("type","text");put("text","Latest phone_use screenshot.")},
       buildJsonObject{put("type","image");put("source",buildJsonObject{put("type","base64");put("media_type","image/jpeg");put("data",data)})}
      ))
     }
     put("messages",buildJsonArray {
      claudeMsgs.forEach { (role,blocks) ->
       add(buildJsonObject {
        put("role",role)
        if(blocks.size==1 && blocks[0].text("type")=="text") put("content",blocks[0].text("text"))
        else put("content",JsonArray(blocks))
       })
      }
     })
     if(tools.isNotEmpty()) put("tools",buildJsonArray {
      tools.forEach { t ->
       val f=t.jsonObject.obj("function")
       add(buildJsonObject { put("name",f["name"]!!);put("description",f["description"]!!);put("input_schema",f["parameters"]!!) })
      }
     })
    }
    Protocol.GEMINI -> {
     if(actualSystem.isNotBlank()) put("systemInstruction",buildJsonObject {
      put("parts",buildJsonArray { add(buildJsonObject { put("text",actualSystem) }) })
     })
     val callNames=mutableMapOf<String,String>()
     val contents=mutableListOf<Pair<String,MutableList<JsonObject>>>()
     fun push(role:String,parts:List<JsonObject>) {
      if(parts.isEmpty())return
      if(contents.isNotEmpty() && contents.last().first==role) contents.last().second.addAll(parts)
      else contents.add(role to parts.toMutableList())
     }
     messages.forEachIndexed { index,m -> when(m.role) {
      "user" -> {
       val parts=mutableListOf<JsonObject>()
       if(m.content.isNotBlank() || index !in attached) parts+=buildJsonObject{put("text",m.content)}
       for(image in attached[index].orEmpty()) {
        val data=image.url.removePrefix("data:image/jpeg;base64,")
        parts+=buildJsonObject{put("inlineData",buildJsonObject{put("mimeType","image/jpeg");put("data",data)})}
       }
       push("user",parts)
      }
      "assistant" -> {
       m.calls.forEach { tc -> if(tc.id.isNotBlank() && tc.name.isNotBlank()) callNames[tc.id]=tc.name }
       val geminiParts=m.items.takeIf { it.isNotEmpty() && it.all { item -> item.containsKey("text") || item.containsKey("functionCall") || item.containsKey("thought") || item.containsKey("thoughtSignature") } }
       if(geminiParts!=null) push("model",geminiParts)
       else {
        val parts=mutableListOf<JsonObject>()
        if(m.content.isNotEmpty()) parts+=buildJsonObject{put("text",m.content)}
        m.calls.forEach { tc ->
         parts+=buildJsonObject{put("functionCall",buildJsonObject{
          if(tc.id.isNotBlank())put("id",tc.id)
          put("name",tc.name);put("args",parseJsonArgs(tc.arguments))
         })}
        }
        push("model",parts)
       }
      }
      "tool" -> {
       val fnName=callNames[m.callId].orEmpty().ifBlank { "tool" }
       push("user",listOf(buildJsonObject{put("functionResponse",buildJsonObject{
        if(m.callId.isNotBlank())put("id",m.callId)
        put("name",fnName)
        put("response",buildJsonObject{put("output",m.content)})
       })}))
      }
     } }
     jpeg?.let { data ->
      push("user",listOf(
       buildJsonObject{put("text","Latest phone_use screenshot.")},
       buildJsonObject{put("inlineData",buildJsonObject{put("mimeType","image/jpeg");put("data",data)})}
      ))
     }
     put("contents",buildJsonArray {
      contents.forEach { (role,parts) -> add(buildJsonObject { put("role",role);put("parts",JsonArray(parts)) }) }
     })
     if(tools.isNotEmpty()) put("tools",buildJsonArray {
      add(buildJsonObject {
       put("functionDeclarations",buildJsonArray {
        tools.forEach { t ->
         val f=t.jsonObject.obj("function")
         add(buildJsonObject {
          put("name",f["name"]!!);put("description",f["description"]!!)
          f["parameters"]?.let { put("parameters",sanitizeGeminiSchema(it)) }
         })
        }
       })
      })
     })
     if(summarizing) put("generationConfig",buildJsonObject {
      put("maxOutputTokens",summaryTarget)
      if(explicitSummaryEffort && effectiveEffort.isNotEmpty()) {
       put("thinkingConfig",buildJsonObject { put("thinkingBudget",geminiThinkingBudget(c.reasoningEffort)) })
      }
     }) else if(effectiveEffort.isNotEmpty()) put("generationConfig",buildJsonObject {
      put("thinkingConfig",buildJsonObject { put("thinkingBudget",geminiThinkingBudget(c.reasoningEffort)) })
     })
    }
   }
  }
 }
}
private class ResponseSizeExceeded:IllegalArgumentException("响应超过大小限制")
fun Reader.readTextLimited(max:Int):String {
 val out=StringBuilder();val chars=CharArray(2048)
 while(true) { val n=read(chars);if(n<0)break;out.append(chars,0,n);if(out.length>max)throw ResponseSizeExceeded() }
 return out.toString()
}
object SseParser {
 private const val MAX_FRAME=2*1024*1024
 private const val MAX_WIRE=64*1024*1024
 private const val MAX_CONTENT=4*1024*1024
 private fun overflow(part:String):Nothing=throw ApiFailure(FailureKind.PROTOCOL,"SSE $part 超出容量限制",statusCode=200,sizeLimit=true)

 // Decode in bounded blocks: readLine() could allocate an entire malformed stream before checking size.
 private inline fun lines(reader:BufferedReader,consume:(String)->Boolean){
  val buffer=CharArray(8192);val line=StringBuilder();var cr=false;var wire=0L
  while(true){
   val n=reader.read(buffer)
   if(n<0)break
   wire+=n
   if(wire>MAX_WIRE)overflow("传输总量")
   var start=0
   for(i in 0 until n){
    val c=buffer[i]
    if(c=='\r'||c=='\n'){
     line.append(buffer,start,i-start)
     if(line.length>MAX_FRAME+8)overflow("单行")
     if(!(cr&&c=='\n')&&consume(line.toString()))return
     line.clear();start=i+1
    }
    cr=c=='\r'
   }
   line.append(buffer,start,n-start)
   if(line.length>MAX_FRAME+8)overflow("单行")
  }
  if(line.isNotEmpty())consume(line.toString())
 }

 private val geminiIncompleteReasons=setOf("MAX_TOKENS","SAFETY","RECITATION","PROHIBITED_CONTENT","BLOCKLIST","SPII")
 private val transientErrorKeywords=listOf("overloaded","rate_limit","rate limit","too_many_requests","too many requests","resource_exhausted","unavailable","timeout","timed out","server_error","internal_server_error","service_unavailable","api_error","internal","bad_gateway","bad gateway","gateway","incomplete response","temporarily","try again","capacity","busy","upstream","cloudflare","connection reset","eof","5xx","500","502","503","504","520","521","522","523","524","525","526","529","530","429")
 private val authErrorPattern=Regex("""\b(?:401|403|unauthorized|forbidden|invalid_api_key|authentication_error|permission_error|permission_denied)\b""")
 private fun claudeInputTokens(usage:JsonObject):Int? {
  val base=usage["input_tokens"]?.jsonPrimitive?.intOrNull?.takeIf{it>=0}
  val cacheCreate=usage["cache_creation_input_tokens"]?.jsonPrimitive?.intOrNull?.takeIf{it>=0} ?: 0
  val cacheRead=usage["cache_read_input_tokens"]?.jsonPrimitive?.intOrNull?.takeIf{it>=0} ?: 0
  val total=(base ?: 0)+cacheCreate+cacheRead
  return total.takeIf{it>0}
 }
 private fun sseApiFailure(prefix:String,obj:JsonObject,fallbackReason:String=""):ApiFailure {
  val errObj=(obj["error"] as? JsonObject) ?: ((obj["response"] as? JsonObject)?.get("error") as? JsonObject)
  val incomplete=(obj["incomplete_details"] as? JsonObject) ?: obj.obj("response").obj("incomplete_details")
  val why=incomplete.text("reason").ifBlank{incomplete.text("message")}
  val code=errObj?.text("code").orEmpty()
   .ifBlank{errObj?.text("type").orEmpty()}
   .ifBlank{errObj?.text("status").orEmpty()}
   .ifBlank{why}
   .ifBlank{obj.text("code").ifBlank{obj.text("type")}}
  val message=errObj?.text("message").orEmpty()
   .ifBlank{(obj["error"] as? JsonPrimitive)?.contentOrNull.orEmpty()}
   .ifBlank{obj.text("message")}
   .ifBlank{obj.text("msg")}.ifBlank{obj.text("detail")}
   .ifBlank{fallbackReason}
   .ifBlank{"服务端未提供详细说明"}
  val statusInt=code.toIntOrNull()
  val combined="$code $message".lowercase()
  val server5xx=statusInt!=null && statusInt in 500..599
  val temporary=server5xx || (statusInt!=null && statusInt in setOf(408,425,429)) ||
   transientErrorKeywords.any{it in combined}
  val authError=!server5xx && (statusInt in setOf(401,403) || authErrorPattern.containsMatchIn(combined))
  val contextLimit=ApiClient.isContextLengthFailure(statusInt,combined)
  val permanent=!server5xx && (contextLimit || statusInt in setOf(400,401,402,403,404,405,413,415,422) ||
   listOf("invalid_request","invalid_argument","invalid_api_key","permission_denied","insufficient_quota","model_not_found","context_length_exceeded","max_output_tokens","content_filter","safety","refusal").any{it in combined})
  val retryable=temporary && !authError && !permanent
  val kind=when {
   authError -> FailureKind.AUTH
   "rate" in combined || "429" in combined || "resource_exhausted" in combined -> FailureKind.RATE_LIMIT
   retryable -> FailureKind.NETWORK
   else -> FailureKind.PROTOCOL
  }
  val requestId=obj.text("request_id").ifBlank{obj.text("requestId")}.ifBlank{errObj?.text("request_id").orEmpty()}
  val detail=buildString {
   append(prefix)
   if(code.isNotBlank())append(" [").append(code).append(']')
   if(message.isNotBlank())append(" ").append(message)
   if(why.isNotBlank() && why!=code && why !in message)append(" · ").append(why)
   if(requestId.isNotBlank())append(" · req=").append(requestId.take(64))
  }
  return ApiFailure(kind,detail,statusCode=statusInt?:200,retryable=retryable,sizeLimit=contextLimit || code in setOf("max_output_tokens","context_length_exceeded"),contextLimit=contextLimit)
 }
 fun parse(reader:BufferedReader,protocol:Protocol,onDelta:(String)->Unit={}):ModelReply =
  parseMetered(reader,protocol,{},onDelta)
 internal fun parseMetered(reader:BufferedReader,protocol:Protocol,onUsage:(StepUsage)->Unit,onDelta:(String)->Unit={}):ModelReply {
  val meter=StreamUsage(onUsage)
  fun thought(value:String):Int {meter.delta(value,StepUsage.Phase.THINK);return value.length}
  val text=StringBuilder();val calls=sortedMapOf<Int,Triple<String,StringBuilder,StringBuilder>>()
  val geminiCalls=mutableListOf<ToolCall>();val geminiParts=mutableListOf<JsonObject>()
  val claudeTypes=sortedMapOf<Int,String>()
  val claudeRaw=sortedMapOf<Int,JsonObject>()
  val claudeFields=sortedMapOf<Int,MutableMap<String,StringBuilder>>()
  val claudeItems=sortedMapOf<Int,JsonObject>()
  var done=false;var response:ModelReply?=null;val data=StringBuilder();var retained=0L
  fun charge(n:Int){retained+=n;if(retained>MAX_CONTENT)overflow("正文与工具数据")}
  fun emit(value:String){if(value.isNotEmpty()){charge(value.length);text.append(value);meter.delta(value,StepUsage.Phase.TEXT);onDelta(value)}}
  var frameCount=0;var thinkingChars=0;var finishReason="";var blockReason=""
  var lastClaudeToolIndex=-1
  fun toolIndex(explicit:Int?,id:String,name:String,previous:Int?):Int {
   if(explicit!=null)return explicit
   if(id.isNotBlank()) {
    calls.entries.firstOrNull{ it.value.first==id }?.key?.let { return it }
    if (calls.isNotEmpty() && calls.values.all { it.first.isNotBlank() }) return calls.keys.max()+1
   }
   if(name.isNotBlank()) {
    calls.entries.firstOrNull { (_,v) ->
     val old=v.second.toString()
     old.isNotBlank() && (old.startsWith(name) || name.startsWith(old))
    }?.key?.let{return it}
   }
   return previous?.takeIf{it in calls} ?: ((calls.keys.maxOrNull() ?: -1)+1).coerceAtLeast(0)
  }
  fun appendChunk(target:StringBuilder,part:String,dedupeTiny:Boolean=false) {
   if(part.isEmpty())return
   val old=target.toString()
   if(old.isEmpty()){target.append(part);return}
   if((dedupeTiny || part.length>=4) && (part==old || part.startsWith(old))) {
    target.setLength(0);target.append(part);return
   }
   if(part.length>=12 && old.endsWith(part))return
   target.append(part)
  }
  val responses = ResponsesStream();var inputTokens:Int?=null
  fun frame():Boolean {
   if(data.isEmpty())return false
   val raw=data.toString().trimEnd('\n');data.clear()
   if(raw=="[DONE]") { if(protocol==Protocol.CHAT)done=true;return protocol==Protocol.CHAT }
   frameCount++
   if(raw.isBlank())return false
   val obj=try{Json.parseToJsonElement(raw).jsonObject}catch(e:Exception){
    throw ApiFailure(FailureKind.PROTOCOL,"HTTP 200 · SSE 第 $frameCount 帧解析失败（协议=${protocol.name}，${e.javaClass.simpleName}）",statusCode=200,retryable=true)
   }
   if(obj["error"]!=null && obj["error"]!=JsonNull)throw sseApiFailure("流式 API 错误：",obj)
   try { when(protocol) {
    Protocol.RESPONSES -> {
     val frameUsage=obj.obj("response").obj("usage").takeIf{it.isNotEmpty()} ?: obj.obj("usage")
     (frameUsage["input_tokens"]?:frameUsage["prompt_tokens"])?.jsonPrimitive?.intOrNull?.takeIf{it>0}?.let{inputTokens=it}
     when(obj.text("type")) {
      "response.output_text.delta" -> { val delta=obj.text("delta");emit(delta) }
      "response.reasoning_summary_text.delta","response.reasoning_text.delta" -> { thinkingChars+=thought(obj.text("delta")) }
      "response.output_item.added","response.output_item.done" -> {
       charge(raw.length)
       responses.accept(obj, argumentsFrame=false)
      }
      "response.function_call_arguments.delta","response.function_call_arguments.done" -> {
       charge(raw.length)
       if(obj.text("type").endsWith(".delta"))meter.delta(obj.text("delta"),StepUsage.Phase.ARGUMENTS)
       responses.accept(obj, argumentsFrame=true)
      }
      "response.completed" -> {
       val final=obj.obj("response");finishReason=final.text("status").ifBlank{"completed"}
       val respUsage=final.obj("usage").takeIf{it.isNotEmpty()} ?: obj.obj("usage")
       val completedInput=(respUsage["input_tokens"]?:respUsage["prompt_tokens"])?.jsonPrimitive?.intOrNull?.takeIf{it>0}
       if(completedInput!=null) inputTokens=completedInput
       val output=try { responses.finish(final,::contentText) } catch(conflict:ToolCallConflict) {
        val body=responses.textOnConflict(final,::contentText)
        if(body.length>text.length && body.startsWith(text)) emit(body.substring(text.length))
        throw conflict
       }
       if(output.none{it.text("type")=="message" && contentText(it["content"]).isNotEmpty()} && text.isNotEmpty()) {
        output+=buildJsonObject{put("type","message");put("role","assistant");put("status","completed");put("content",buildJsonArray{add(buildJsonObject{put("type","output_text");put("text",text.toString())})})}
       }
       val mergedUsage=when {
        final.obj("usage").isNotEmpty() && (final.obj("usage")["input_tokens"]?:final.obj("usage")["prompt_tokens"])?.jsonPrimitive?.intOrNull?.let{it>0}==true -> final.obj("usage")
        respUsage.isNotEmpty() && completedInput!=null -> respUsage
        inputTokens!=null -> buildJsonObject{put("input_tokens",inputTokens!!)}
        else -> respUsage
       }
       val mergedFinal=if(mergedUsage.isNotEmpty()) JsonObject(final+("usage" to mergedUsage)+("output" to JsonArray(output))) else JsonObject(final+("output" to JsonArray(output)))
       val completed=jsonReply(mergedFinal,protocol,frameCount=frameCount,thinkingChars=thinkingChars)
       response=completed
       if(text.isEmpty())onDelta(completed.text);done=true;return true
      }
      "response.failed","response.incomplete","error" -> throw sseApiFailure("Responses 响应未完成（${obj.text("type")}）：",obj,"未执行工具")
     }
    }
    Protocol.CLAUDE -> {
     when(obj.text("type")) {
      "message_start" -> {
       val msg=obj.obj("message")
       claudeInputTokens(msg.obj("usage"))?.let { inputTokens=it }
      }
      "content_block_start" -> {
       val block=obj.obj("content_block")
       val explicitIndex=obj["index"]?.jsonPrimitive?.intOrNull
       val index=if(block.text("type")=="tool_use") toolIndex(explicitIndex,block.text("id"),block.text("name"),null)
         else explicitIndex ?: 0
       val type=block.text("type")
       claudeTypes[index]=type;claudeRaw[index]=block
       val fields=mutableMapOf<String,StringBuilder>()
       when(type) {
        "text" -> { val t=block.text("text");fields["text"]=StringBuilder(t);if(t.isNotEmpty())emit(t) }
        "thinking" -> { val t=block.text("thinking");fields["thinking"]=StringBuilder(t);fields["signature"]=StringBuilder(block.text("signature"));thinkingChars+=thought(t) }
        "redacted_thinking" -> fields["data"]=StringBuilder(block.text("data"))
        "tool_use" -> {
         require(index>=0)
         val initialInput=(block["input"] as? JsonObject)?.takeIf { it.isNotEmpty() }?.toString().orEmpty()
         fields["input"]=StringBuilder(initialInput)
         meter.delta(initialInput,StepUsage.Phase.ARGUMENTS)
         charge(raw.length);calls[index]=Triple(block.text("id"),StringBuilder(block.text("name")),StringBuilder(initialInput));lastClaudeToolIndex=index
        }
       }
       claudeFields[index]=fields
      }
      "content_block_delta" -> {
       val index=obj["index"]?.jsonPrimitive?.intOrNull ?: lastClaudeToolIndex.takeIf{it in calls} ?: 0
       val delta=obj.obj("delta")
       when(delta.text("type")) {
        "text_delta" -> { val t=delta.text("text");if(t.isNotEmpty()){emit(t)} }
        "thinking_delta" -> {
         val value=delta.text("thinking");thinkingChars+=thought(value);claudeFields[index]?.get("thinking")?.append(value)
        }
        "signature_delta" -> claudeFields[index]?.get("signature")?.append(delta.text("signature"))
        "input_json_delta" -> {
         val partial=delta.text("partial_json")
         charge(partial.length);meter.delta(partial,StepUsage.Phase.ARGUMENTS);calls[index]?.third?.append(partial);claudeFields[index]?.get("input")?.append(partial)
        }
       }
      }
      "content_block_stop" -> {
       val index=obj["index"]?.jsonPrimitive?.intOrNull ?: lastClaudeToolIndex.takeIf{it in calls} ?: 0
       calls[index]?.let { if(it.third.isEmpty()) it.third.append("{}") }
       claudeTypes[index]?.let { type ->
        val rawBlock=claudeRaw[index]?:buildJsonObject{put("type",type)}
        val fields=claudeFields[index].orEmpty()
        claudeItems[index]=when(type) {
         "text" -> JsonObject(rawBlock+("text" to JsonPrimitive(fields["text"]?.toString().orEmpty())))
         "thinking" -> JsonObject(rawBlock+("thinking" to JsonPrimitive(fields["thinking"]?.toString().orEmpty()))+("signature" to JsonPrimitive(fields["signature"]?.toString().orEmpty())))
         "tool_use" -> {
          val call=calls[index]
          val input=runCatching{Json.parseToJsonElement(call?.third?.toString().orEmpty().ifBlank{"{}"})}.getOrDefault(buildJsonObject{})
          JsonObject(rawBlock+("input" to input))
         }
         "redacted_thinking" -> JsonObject(rawBlock+("data" to JsonPrimitive(fields["data"]?.toString().orEmpty())))
         else -> rawBlock
        }
       }
      }
      "message_delta" -> {
       val delta=obj.obj("delta")
       val stopReason=delta.text("stop_reason")
       if(stopReason.isNotBlank())finishReason=stopReason
       if(stopReason in listOf("max_tokens","refusal")) throw ApiFailure(FailureKind.PROTOCOL,"模型响应不完整（stop_reason=$stopReason），未执行工具",statusCode=200,sizeLimit=stopReason=="max_tokens")
       claudeInputTokens(obj.obj("usage"))?.let { reported ->
        if(inputTokens==null || reported>inputTokens!!) inputTokens=reported
       }
      }
      "message_stop" -> { done=true;return true }
      "error" -> throw sseApiFailure("Claude 流式 API 错误：",obj)
     }
    }
    Protocol.GEMINI -> {
     val usage=obj.obj("usageMetadata")
     usage["promptTokenCount"]?.jsonPrimitive?.intOrNull?.takeIf{it>0}?.let { inputTokens=it }
     val feedbackBlock=obj.obj("promptFeedback").text("blockReason")
     if(feedbackBlock.isNotBlank())blockReason=feedbackBlock
     val candidate=obj.array("candidates").firstOrNull()?.jsonObject ?: return false
     val parts=candidate.obj("content").array("parts")
     parts.forEach { el ->
      val p=el as? JsonObject ?: return@forEach
      val isThought=(p["thought"] as? JsonPrimitive)?.booleanOrNull == true
      if(p["functionCall"] is JsonObject) {
       val fc=p.obj("functionCall")
       val id=fc.text("id").ifBlank { "gemini-call-${geminiCalls.size+1}" }
       val name=fc.text("name")
        val args=geminiArguments(fc)
       geminiCalls+=ToolCall(id,name,args)
       meter.delta(args,StepUsage.Phase.ARGUMENTS)
       charge(p.toString().length);geminiParts+=p
      } else if(!isThought) {
       val chunk=p.text("text")
       if(chunk.isNotEmpty()) { emit(chunk) }
       if(p.containsKey("thoughtSignature")) {charge(p.toString().length);geminiParts+=p}
      } else {
       thinkingChars+=thought(p.text("text"))
       if(p.containsKey("thoughtSignature")) {charge(p.toString().length);geminiParts+=p}
      }
     }
     val reason=candidate.text("finishReason")
     if(reason.isNotBlank())finishReason=reason
     if(reason in geminiIncompleteReasons) throw ApiFailure(FailureKind.PROTOCOL,"模型响应不完整（finishReason=$reason），未执行工具",statusCode=200,sizeLimit=reason=="MAX_TOKENS")
     if(reason.isNotBlank()) done=true
    }
    Protocol.CHAT -> {
     val usage=obj.obj("usage");inputTokens=(usage["prompt_tokens"]?:usage["input_tokens"])?.jsonPrimitive?.intOrNull?.takeIf{it>0}?:inputTokens
     val choice=obj.array("choices").firstOrNull()?.jsonObject ?: return false
     val reason=choice.text("finish_reason")
     if(reason.isNotBlank())finishReason=reason
     if(reason in listOf("length","content_filter"))throw ApiFailure(FailureKind.PROTOCOL,"模型响应不完整（finish_reason=$reason），未执行工具",statusCode=200,sizeLimit=reason=="length")
     if(reason.isNotBlank())done=true
     val delta=(choice["delta"] as? JsonObject)?:choice.obj("message")
     val reasoning=delta.text("reasoning_content").ifEmpty{delta.text("reasoning")}
     if(reasoning.isNotEmpty())thinkingChars+=thought(reasoning)
     val content=contentText(delta["content"]).ifEmpty{delta.text("refusal")};emit(content)
     delta.array("tool_calls").forEach { element ->
      val tc=element.jsonObject;val fn=tc.obj("function")
       val explicit=tc["index"]?.jsonPrimitive?.intOrNull
       require(explicit!=null || tc.text("id").isNotBlank() || calls.size<=1) {"并行工具缺少索引，未执行本轮工具"}
       val index=toolIndex(explicit,tc.text("id"),fn.text("name"),calls.keys.maxOrNull());require(index>=0)
       val old=calls[index] ?: Triple("",StringBuilder(),StringBuilder())
       val id=tc.text("id").ifBlank { old.first }
       require(old.first.isBlank() || old.first==id) {"工具索引与 ID 冲突，未执行本轮工具"}
      charge(tc.text("id").length+fn.text("name").length+fn.text("arguments").length+if(index in calls)0 else 64)
      meter.delta(fn.text("arguments"),StepUsage.Phase.ARGUMENTS)
      appendChunk(old.second,fn.text("name"));appendChunk(old.third,fn.text("arguments"))
      calls[index]=Triple(id,old.second,old.third)
     }
    }
   } } finally { meter.frame(obj.outputCount(protocol)) }
   return false
  }
  lines(reader){line->
   if(line.isEmpty())frame() else {
    if(line.startsWith("data:")){
     val start=if(line.startsWith("data: "))6 else 5
     if(data.length+line.length-start+1>MAX_FRAME)overflow("单帧")
     data.append(line,start,line.length).append('\n')
    }
    false
   }
  }
  if(data.isNotEmpty())frame()
  if(!done){
   responses.checkConflict()
   val partialTool=calls.isNotEmpty() || geminiCalls.isNotEmpty() || responses.sawCall
   val meta=buildList {
    add("协议=${protocol.name}")
    add("已收 ${frameCount} 帧")
    if(thinkingChars>0 && text.isBlank())add("仅收到思考内容 ${thinkingChars} 字")
    if(partialTool)add("工具调用未完成")
    if(finishReason.isNotBlank())add("状态=$finishReason")
    if(blockReason.isNotBlank())add("拦截=$blockReason")
   }.joinToString("，")
   throw ApiFailure(FailureKind.NETWORK,"HTTP 200 · 流在完成前断开（$meta），未执行本轮工具调用",statusCode=200,retryable=blockReason.isBlank())
  }
  if(protocol==Protocol.GEMINI) {
   val preservedItems=if(geminiCalls.isNotEmpty() || geminiParts.any{it.containsKey("thoughtSignature")}) {
    val items=mutableListOf<JsonObject>()
    if(text.isNotEmpty() && geminiParts.none{it.containsKey("text")}) items+=buildJsonObject{put("text",text.toString())}
    items+=geminiParts
    items
   } else emptyList()
   return meter.finish(validate(ModelReply(text.toString(),geminiCalls,items=preservedItems,inputTokens=inputTokens),protocol,frameCount,finishReason,blockReason,thinkingChars))
  }
  return meter.finish(response ?: validate(ModelReply(
   text.toString(),calls.values.map { ToolCall(it.first,it.second.toString(),it.third.toString().ifBlank{"{}"}) },
   items=if(protocol==Protocol.CLAUDE)claudeItems.values.toList() else emptyList(),inputTokens=inputTokens,
  ),protocol,frameCount,finishReason,blockReason,thinkingChars))
 }
 fun geminiArrayReply(array:JsonArray):ModelReply {
  val text=StringBuilder();val calls=mutableListOf<ToolCall>();val partsOut=mutableListOf<JsonObject>();var inputTokens:Int?=null
  var finishReason="";var blockReason="";var thinkingChars=0
  array.forEach { el ->
   val root=el as? JsonObject ?: return@forEach
   if(root["error"]!=null && root["error"]!=JsonNull) throw sseApiFailure("Gemini API 错误：",root)
   root.obj("usageMetadata")["promptTokenCount"]?.jsonPrimitive?.intOrNull?.takeIf{it>0}?.let { inputTokens=it }
   val fb=root.obj("promptFeedback").text("blockReason");if(fb.isNotBlank())blockReason=fb
   val candidate=root.array("candidates").firstOrNull()?.jsonObject ?: return@forEach
   val reason=candidate.text("finishReason")
   if(reason.isNotBlank())finishReason=reason
   if(reason in geminiIncompleteReasons) throw ApiFailure(FailureKind.PROTOCOL,"响应未完成（finishReason=$reason），未执行工具",statusCode=200,sizeLimit=reason=="MAX_TOKENS")
   candidate.obj("content").array("parts").forEach { partEl ->
    val p=partEl as? JsonObject ?: return@forEach
    val isThought=(p["thought"] as? JsonPrimitive)?.booleanOrNull == true
    if(p["functionCall"] is JsonObject) {
     val fc=p.obj("functionCall")
      val args=geminiArguments(fc)
     calls+=ToolCall(fc.text("id").ifBlank{"gemini-call-${calls.size+1}"},fc.text("name"),args)
     partsOut+=p
    } else if(!isThought) {
     text.append(p.text("text"))
     if(p.containsKey("thoughtSignature")) partsOut+=p
    } else {
     thinkingChars+=p.text("text").length
     if(p.containsKey("thoughtSignature")) partsOut+=p
    }
   }
  }
  val preserved=if(calls.isNotEmpty() || partsOut.any{it.containsKey("thoughtSignature")}) partsOut else emptyList()
  val outputTokens=array.maxOfOrNull { (it as? JsonObject)?.outputCount(Protocol.GEMINI) ?: -1 }?.takeIf { it>=0 }
  return validate(ModelReply(text.toString(),calls,items=preserved,inputTokens=inputTokens,outputTokens=outputTokens),Protocol.GEMINI,frameCount=-1,finishReason=finishReason,blockReason=blockReason,thinkingChars=thinkingChars)
 }
 fun jsonReply(root:JsonObject,protocol:Protocol,frameCount:Int=-1,thinkingChars:Int=0):ModelReply {
  if(root["error"]!=null && root["error"]!=JsonNull || root.text("type")=="error" ||
    (root.text("code") !in setOf("","0","200") && ("msg" in root || "message" in root)))
   throw sseApiFailure("${protocol.shortTitle()} API 错误：",root)
  val parsed=when(protocol) {
   Protocol.RESPONSES -> {
    val status=root.text("status")
    if(status !in listOf("","completed"))throw sseApiFailure("Responses 未完成（status=$status）：",root)
    val ids=mutableSetOf<String>()
    val items=root.array("output").mapNotNull { element ->
     val item = element.jsonObject
     require(item.text("status") !in listOf("in_progress","incomplete","failed")){"Responses 输出条目未完成"}
     val clean = ApiClient.cleanResponsesItem(item)
     if (item.text("type")=="function_call") {
      require(clean!=null && ids.add(item.text("call_id")) &&
       runCatching { Json.parseToJsonElement(item.text("arguments")) is JsonObject }.getOrDefault(false)) {
        "工具调用重复或参数不完整，未执行本轮工具"
      }
     }
     clean
    }
    val text=StringBuilder();val calls=mutableListOf<ToolCall>()
    var reasoningLen=thinkingChars
    items.forEach { item ->
     when(item.text("type")) {
      "message" -> text.append(contentText(item["content"]))
      "reasoning" -> reasoningLen+=item.toString().length
      "function_call" -> calls+=ToolCall(item.text("call_id"),item.text("name"),item.text("arguments"))
     }
    }
    val respUsage=root.obj("usage")
    validate(ModelReply(text.toString(),calls,items,(respUsage["input_tokens"]?:respUsage["prompt_tokens"])?.jsonPrimitive?.intOrNull?.takeIf{it>0}),protocol,frameCount,status,thinkingChars=reasoningLen)
   }
   Protocol.CLAUDE -> {
    if(root.text("type")=="error") throw sseApiFailure("Claude API 错误：",root)
    val stopReason=root.text("stop_reason")
    if(stopReason in listOf("max_tokens","refusal")) throw ApiFailure(FailureKind.PROTOCOL,"响应未完成（stop_reason=$stopReason），未执行工具",statusCode=200,sizeLimit=stopReason=="max_tokens")
    val text=StringBuilder();val calls=mutableListOf<ToolCall>();var reasoningLen=thinkingChars
    root.array("content").forEach { el ->
     val block=el as? JsonObject ?: return@forEach
     when(block.text("type")) {
      "text" -> text.append(block.text("text"))
      "thinking" -> reasoningLen+=block.text("thinking").length
      "tool_use" -> calls+=ToolCall(block.text("id"),block.text("name"),requireNotNull(block["input"] as? JsonObject){"工具输入缺失"}.toString())
     }
    }
    validate(ModelReply(text.toString(),calls,items=root.array("content").filterIsInstance<JsonObject>(),inputTokens=claudeInputTokens(root.obj("usage"))),protocol,frameCount,stopReason,thinkingChars=reasoningLen)
   }
   Protocol.GEMINI -> geminiArrayReply(buildJsonArray { add(root) })
   Protocol.CHAT -> {
    val choice=root.array("choices").firstOrNull() as? JsonObject ?: throw EmptyReplyException(
     "接口返回了空响应（协议=CHAT，缺少 choices；请核对协议选择和 Base URL）",retryable=root.isEmpty() || "choices" in root)
    val reason=choice.text("finish_reason")
    if(reason in listOf("length","content_filter"))throw ApiFailure(FailureKind.PROTOCOL,"响应未完成（finish_reason=$reason），未执行工具",statusCode=200,sizeLimit=reason=="length")
    val m=choice.obj("message")
    val reasoningLen=thinkingChars+m.text("reasoning_content").length+m.text("reasoning").length
    val usage=root.obj("usage");val inputTokens=(usage["prompt_tokens"]?:usage["input_tokens"])?.jsonPrimitive?.intOrNull?.takeIf{it>0}
    validate(ModelReply(contentText(m["content"]).ifBlank { m.text("refusal") },m.array("tool_calls").map { it.jsonObject.let { t -> ToolCall(t.text("id"),t.obj("function").text("name"),t.obj("function").text("arguments")) } },inputTokens=inputTokens),protocol,frameCount,reason,thinkingChars=reasoningLen)
   }
  }
  return parsed.copy(outputTokens=root.outputCount(protocol)?:parsed.outputTokens)
 }
 private fun contentText(content:JsonElement?):String=when(content) {
  is JsonPrimitive->if(content.isString)content.content else ""
  is JsonArray->content.joinToString(""){part->
   val p=part as? JsonObject
   when(p?.text("type")) {
    "text","output_text"->p.text("text")
    "refusal"->p.text("refusal")
    else->""
   }
  }
  else->""
 }
 private fun geminiArguments(fc:JsonObject):String=when(val args=fc["args"]) {
  null -> "{}" // Gemini may omit args for a no-argument function.
  is JsonObject -> args.toString()
  is JsonPrimitive -> { require(args.isString); Json.parseToJsonElement(args.content).jsonObject.toString() }
  else -> error("工具参数类型错误，未执行本轮工具")
 }
 private fun validate(
  reply:ModelReply,
  protocol:Protocol=Protocol.CHAT,
  frameCount:Int=-1,
  finishReason:String="",
  blockReason:String="",
  thinkingChars:Int=0,
 ):ModelReply {
  if(reply.text.isBlank() && reply.calls.isEmpty()) {
   val details=buildList {
    add("协议=${protocol.name}")
    if(frameCount>=0)add("已收 ${frameCount} 帧")
    if(finishReason.isNotBlank())add("结束原因=$finishReason")
    if(blockReason.isNotBlank())add("拦截原因=$blockReason")
    if(thinkingChars>0)add("仅收到思考内容 ${thinkingChars} 字但未输出正文")
   }.joinToString("，")
   throw EmptyReplyException("HTTP 200 · 接口返回了空响应（$details）：没有可显示的文字或完整工具调用",retryable=blockReason.isBlank())
  }
  // A completed envelope may contain invalid arguments. Return them to the agent
  // as a recoverable tool error; incomplete streams are rejected before this point.
  val ids=mutableSetOf<String>()
  reply.calls.forEach { require(it.id.isNotBlank() && it.name.isNotBlank() && ids.add(it.id)) {"工具调用 ID 重复或缺少 ID、名称，本轮未执行工具"} }
  return reply
 }
}
