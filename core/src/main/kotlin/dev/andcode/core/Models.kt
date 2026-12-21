package dev.andcode.core

import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID

enum class Protocol {
 CHAT, RESPONSES, CLAUDE, GEMINI;
 fun title(): String = when (this) {
  CHAT -> "Chat Completions"
  RESPONSES -> "Responses"
  CLAUDE -> "Claude Messages"
  GEMINI -> "Gemini"
 }
 fun shortTitle(): String = when (this) {
  CHAT -> "Chat"
  RESPONSES -> "Responses"
  CLAUDE -> "Claude"
  GEMINI -> "Gemini"
 }
 fun next(): Protocol = values()[(ordinal + 1) % values().size]
}
enum class TaskState { RUNNING, WAITING_APPROVAL, COMPLETED, FAILED, CANCELLED, INTERRUPTED }
class ApiConfig(
 val id: String,
 val name: String,
 val baseUrl: String,
 val model: String,
 val protocol: Protocol,
 val key: String,
 val protectedSecrets:List<String> = emptyList(),
 val reasoningEffort:String = "",
 val identity:ApiIdentity = ApiIdentity.CLAUDE,
 val route:RoutePlan? = null,
) {
 init { ReasoningEffort.validate(reasoningEffort) }
 override fun toString() = if(route!=null) "ApiConfig(route=${route.groupName}, targets=${route.targets.size}, key=hidden)" else "ApiConfig($name, $model, $protocol, key=hidden)"
 private val rawSecrets:List<String> = buildList {
  add(key)
  addAll(protectedSecrets)
  route?.targets?.forEach { target ->
   add(target.key)
   addAll(target.protectedSecrets)
  }
 }
 private val secrets=rawSecrets.filter{it.length>=MIN_REDACT_LENGTH}.flatMap{listOf(it,JsonPrimitive(it).toString().drop(1).dropLast(1))}.distinct().sortedByDescending{it.length}
 fun redact(text:String):String=secrets.fold(text){clean,secret->clean.replace(secret,"[密钥已隐藏]")}
 fun withStickyKey(stickyKey:String):ApiConfig =
  if(route==null) this
  else ApiConfig(id,name,baseUrl,model,protocol,key,protectedSecrets,reasoningEffort,identity,route.copy(stickyKey=stickyKey))
 fun withExtraSecrets(extra:List<String>):ApiConfig {
  if(extra.isEmpty()) return this
  val merged=(protectedSecrets+extra).distinct()
  val updatedRoute=route?.copy(targets=route.targets.map{it.withExtraSecrets(merged)})
  return ApiConfig(id,name,baseUrl,model,protocol,key,merged,reasoningEffort,identity,updatedRoute)
 }
 fun displayLabel():String = if(route!=null) "路由组 · ${route.groupName}" else "$name · $model"
 companion object { const val MIN_REDACT_LENGTH = 6 }
}
object Urls {
 private val geminiAction = Regex("/models/[^/]+:(?:streamGenerateContent|generateContent)$", RegexOption.IGNORE_CASE)
 fun base(raw: String, protocol: Protocol = Protocol.CHAT): HttpUrl {
  val u = raw.trim().toHttpUrlOrNull() ?: throw ApiFailure(FailureKind.ADDRESS, "地址无效，请输入完整 HTTPS 地址")
  require(u.username.isEmpty() && u.password.isEmpty() && u.query == null && u.fragment == null) { "地址不能包含账号、密码、查询参数或锚点" }
  require(u.isHttps || u.host in setOf("127.0.0.1", "localhost", "::1")) { "非本机地址必须使用 HTTPS" }
  var path = u.encodedPath.trimEnd('/')
  path = path.replace(geminiAction, "")
  for (ending in listOf("/chat/completions", "/responses", "/messages", "/models", "/images/generations", "/images/edits")) if (path.endsWith(ending)) path = path.removeSuffix(ending)
  if (path.isEmpty()) path = if (protocol == Protocol.GEMINI) "/v1beta" else "/v1"
  return u.newBuilder().encodedPath(path).build()
 }
 fun imageGenerations(raw: String): HttpUrl = base(raw, Protocol.CHAT).newBuilder().addPathSegments("images/generations").build()
 fun imageEdits(raw: String): HttpUrl = base(raw, Protocol.CHAT).newBuilder().addPathSegments("images/edits").build()
 fun endpoint(raw: String, protocol: Protocol, model: String = ""): HttpUrl = when (protocol) {
  Protocol.CHAT -> base(raw, protocol).newBuilder().addPathSegments("chat/completions").build()
  Protocol.RESPONSES -> base(raw, protocol).newBuilder().addPathSegments("responses").build()
  Protocol.CLAUDE -> base(raw, protocol).newBuilder().addPathSegment("messages").build()
  Protocol.GEMINI -> {
   val clean = model.trim().removePrefix("models/")
   require(clean.isNotBlank()) { "Gemini 接口需要填写模型 ID" }
   base(raw, protocol).newBuilder()
    .addPathSegment("models")
    .addPathSegment("$clean:streamGenerateContent")
    .addQueryParameter("alt", "sse")
    .build()
  }
 }
 fun models(raw: String, protocol: Protocol = Protocol.CHAT): HttpUrl = base(raw, protocol).newBuilder().addPathSegment("models").build()
}
enum class FailureKind { ADDRESS, AUTH, MODEL, PROTOCOL, NETWORK, RATE_LIMIT }
class ApiFailure(val kind: FailureKind, message: String, val statusCode:Int?=null, val retryAfterMillis:Long?=null, val retryable:Boolean=false, val retryForbidden:Boolean=false, val sizeLimit:Boolean=false, val contextLimit:Boolean=false, val toolConflict:Boolean=false): Exception(message)
fun classifyFailure(code: Int, body: String): FailureKind = when {
 code == 401 || code == 403 -> FailureKind.AUTH
 code == 429 -> FailureKind.RATE_LIMIT
 body.contains("model", true) && code in listOf(400,404,422) -> FailureKind.MODEL
 code == 404 || code == 405 -> FailureKind.ADDRESS
 code in listOf(400,415,422) -> FailureKind.PROTOCOL
 else -> FailureKind.NETWORK
}
data class ToolCall(val id: String, val name: String, val arguments: String)
data class Message(val role: String, val content: String = "", val calls: List<ToolCall> = emptyList(), val callId: String = "", val items: List<JsonObject> = emptyList(), val turnId:String = "", val contextSample:ContextSample? = null, val userTextLength:Int? = null)
data class ModelReply(val text: String, val calls: List<ToolCall>, val items: List<JsonObject> = emptyList(), val inputTokens:Int?=null, val outputTokens:Int?=null, val servedBy:String = "")
fun JsonObject.text(key: String, default: String = "") = (get(key) as? JsonPrimitive)?.contentOrNull ?: default
fun JsonObject.array(key: String) = get(key) as? JsonArray ?: JsonArray(emptyList())
fun JsonObject.obj(key: String) = get(key) as? JsonObject ?: buildJsonObject {}
fun newId(): String = UUID.randomUUID().toString()
fun messagesJson(messages: List<Message>): String = buildJsonArray {
 messages.forEach { m -> add(buildJsonObject {
  put("role",m.role); put("content",m.content);put("call_id",m.callId)
  put("calls",buildJsonArray { m.calls.forEach { c -> add(buildJsonObject { put("id",c.id);put("name",c.name);put("arguments",c.arguments) }) } })
  put("items",JsonArray(m.items));if(m.turnId.isNotBlank())put("turn_id",m.turnId)
  // Only the boundary of the display event, never part of either API payload.
  m.userTextLength?.let{put("user_text_length",it)}
  m.contextSample?.let{sample->put("context_sample",buildJsonObject{put("scope",sample.scope);put("local",sample.localTokens);put("reported",sample.reportedTokens)})}
 }) }
}.toString()
fun parseMessages(raw: String): List<Message> = if (raw.isBlank()) emptyList() else Json.parseToJsonElement(raw).jsonArray.map {
 val m=it.jsonObject;Message(m.text("role"),m.text("content"),m.array("calls").map { e -> e.jsonObject.let { c -> ToolCall(c.text("id"),c.text("name"),c.text("arguments")) } },m.text("call_id"),m.array("items").map { e->e.jsonObject },m.text("turn_id"),ContextSample.read(m.obj("context_sample")),(m["user_text_length"] as? JsonPrimitive)?.intOrNull)
}
interface ExecutionBackend {
 val available: Boolean
 suspend fun execute(command: String, directory: String, onOutput: (String) -> Unit): Int
 fun stop()
}
class UnavailableExecutionBackend: ExecutionBackend {
 override val available = false
 override suspend fun execute(command: String,directory: String,onOutput:(String)->Unit): Int = error("首版未接入命令执行环境")
 override fun stop() {}
}

private val PROTOCOL_ITEM_KEYS = setOf("type", "role", "id", "call_id", "name", "status")

/** Redact persisted protocol snapshots without mutating protocol fields, keys, or live tool-call identifiers. */
fun redactedMessages(messages:List<Message>,config:ApiConfig):List<Message> {
 fun clean(element:JsonElement):JsonElement=when(element){
  is JsonObject->JsonObject(element.mapValues{(k,v)->if(k in PROTOCOL_ITEM_KEYS) v else clean(v)})
  is JsonArray->JsonArray(element.map(::clean))
  is JsonPrimitive->if(element.isString)JsonPrimitive(config.redact(element.content)) else element
 }
 return messages.map { m->m.copy(content=config.redact(m.content),
  calls=m.calls.map{c->c.copy(arguments=config.redact(c.arguments))},items=m.items.map{clean(it).jsonObject}) }
}
