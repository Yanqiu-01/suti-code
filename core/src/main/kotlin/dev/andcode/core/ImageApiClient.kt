package dev.andcode.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.TimeUnit

data class SavedImageResult(
 val photoKey: String,
 val displayPath: String,
 val writtenPath: String? = null,
 val bytes: Int = 0,
)

interface ImageApiRuntime {
 suspend fun readInputImage(path: String): Pair<String, ByteArray>
 suspend fun readInputImage(path: String, maxBytes: Int): Pair<String, ByteArray> =
  readInputImage(path).also { require(it.second.size in 1..maxBytes) { "源图片为空或超过本次剩余大小上限" } }
 suspend fun saveGeneratedImages(
  eventId: String,
  images: List<Pair<String, ByteArray>>,
  outputPath: String? = null,
 ): List<SavedImageResult>
}

data class ImageGenerateRequest(
 val prompt: String,
 val model: String = "gpt-image-1",
 val n: Int = 1,
 val size: String = "",
 val quality: String = "",
 val background: String = "",
 val outputFormat: String = "",
 val responseFormat: String = "",
)

data class ImageEditRequest(
 val prompt: String,
 val images: List<Pair<String, ByteArray>>,
 val mask: Pair<String, ByteArray>? = null,
 val model: String = "gpt-image-1",
 val n: Int = 1,
 val size: String = "",
 val quality: String = "",
 val background: String = "",
 val outputFormat: String = "",
 val responseFormat: String = "",
)

data class GeneratedImage(
 val bytes: ByteArray,
 val extension: String,
 val revisedPrompt: String = "",
)

class ImageApiClient(
 private val http: OkHttpClient = defaultHttp(),
) {
 suspend fun generate(
  baseUrl: String,
  apiKey: String,
  identity: ApiIdentity,
  request: ImageGenerateRequest,
 ): List<GeneratedImage> = withContext(Dispatchers.IO) {
  require(request.prompt.isNotBlank()) { "prompt 不能为空" }
  require(request.n in 1..4) { "n 必须在 1 到 4 之间" }
  validateKey(apiKey)
  val url = Urls.imageGenerations(baseUrl)
  val payload = buildJsonObject {
   put("model", request.model.ifBlank { "gpt-image-1" })
   put("prompt", request.prompt)
   if (request.n > 1) put("n", request.n)
   if (request.size.isNotBlank()) put("size", request.size)
   if (request.quality.isNotBlank()) put("quality", request.quality)
   if (request.background.isNotBlank()) put("background", request.background)
   if (request.outputFormat.isNotBlank()) put("output_format", request.outputFormat)
   if (request.responseFormat.isNotBlank()) put("response_format", request.responseFormat)
  }
  val httpReq = authenticatedBuilder(url.toString(), apiKey, identity)
   .header("Accept", "application/json")
   .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
   .build()
  executeAndParse(httpReq, apiKey, request.outputFormat)
 }

 suspend fun edit(
  baseUrl: String,
  apiKey: String,
  identity: ApiIdentity,
  request: ImageEditRequest,
 ): List<GeneratedImage> = withContext(Dispatchers.IO) {
  require(request.prompt.isNotBlank()) { "prompt 不能为空" }
  require(request.images.size in 1..MAX_EDIT_IMAGES) { "单次编辑需提供 1 到 $MAX_EDIT_IMAGES 张源图片" }
  var inputBytes = 0L
  for ((_, bytes) in request.images + listOfNotNull(request.mask)) {
   require(bytes.size in 1..MAX_INPUT_IMAGE_BYTES) { "源图片或遮罩为空，或超过单张 16 MiB 上限" }
   inputBytes += bytes.size
   require(inputBytes <= MAX_EDIT_TOTAL_BYTES) { "源图片和遮罩总大小超过 32 MiB" }
  }
  require(request.n in 1..4) { "n 必须在 1 到 4 之间" }
  validateKey(apiKey)
  val url = Urls.imageEdits(baseUrl)
  val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
   .addFormDataPart("model", request.model.ifBlank { "gpt-image-1" })
   .addFormDataPart("prompt", request.prompt)
  if (request.n > 1) multipart.addFormDataPart("n", request.n.toString())
  if (request.size.isNotBlank()) multipart.addFormDataPart("size", request.size)
  if (request.quality.isNotBlank()) multipart.addFormDataPart("quality", request.quality)
  if (request.background.isNotBlank()) multipart.addFormDataPart("background", request.background)
  if (request.outputFormat.isNotBlank()) multipart.addFormDataPart("output_format", request.outputFormat)
  if (request.responseFormat.isNotBlank()) multipart.addFormDataPart("response_format", request.responseFormat)

  val fieldName = if (request.images.size == 1) "image" else "image[]"
  request.images.forEachIndexed { idx, (rawName, bytes) ->
   val safeName = rawName.substringAfterLast('/').ifBlank { "image_${idx + 1}.png" }
   val mime = detectMime(bytes, safeName)
   multipart.addFormDataPart(fieldName, safeName, bytes.toRequestBody(mime.toMediaType()))
  }
  request.mask?.let { (rawName, bytes) ->
   val safeName = rawName.substringAfterLast('/').ifBlank { "mask.png" }
   val mime = detectMime(bytes, safeName)
   multipart.addFormDataPart("mask", safeName, bytes.toRequestBody(mime.toMediaType()))
  }

  val httpReq = authenticatedBuilder(url.toString(), apiKey, identity)
   .header("Accept", "application/json")
   .post(multipart.build())
   .build()
  executeAndParse(httpReq, apiKey, request.outputFormat)
 }

 private suspend fun executeAndParse(
  httpReq: Request,
  apiKey: String,
  requestedFormat: String,
 ): List<GeneratedImage> {
  val root = consume(httpReq) { res ->
   val body = res.body
   if (!res.isSuccessful) {
    val text = body?.charStream()?.use { it.readPrefix(64 * 1024) }.orEmpty()
    val errMsg = runCatching {
     val error = Json.parseToJsonElement(text).jsonObject
     error.obj("error").text("message").ifBlank { error.text("message") }
    }.getOrDefault("").ifBlank { text.trim().take(500) }.ifBlank { res.message }.take(500)
    throw ApiFailure(classifyFailure(res.code, text), "HTTP ${res.code} · ${redactKey(errMsg, apiKey)}", res.code)
   }
   try {
    if (body == null) throw ApiFailure(FailureKind.PROTOCOL, "图片接口响应体为空")
    if (body.contentLength() > MAX_RESPONSE_BYTES) throw ImageResponseLimit()
    readImageJson(body.byteStream(), MAX_RESPONSE_BYTES)
   } catch (_: ImageResponseLimit) {
    throw ApiFailure(FailureKind.PROTOCOL, "图片接口响应超过 24 MiB", res.code)
   } catch (_: kotlinx.serialization.SerializationException) {
    throw ApiFailure(FailureKind.PROTOCOL, "图片接口未返回有效 JSON", res.code)
   }
  }
  val items = root.array("data")
  require(items.size in 1..4) { "图片接口应返回 1 到 4 张图片" }
  val output = mutableListOf<GeneratedImage>()
  var remaining = MAX_TOTAL_OUTPUT_BYTES
  for (el in items) {
   currentCoroutineContext().ensureActive()
   val obj = el as? JsonObject ?: continue
   val revised = obj.text("revised_prompt")
   val b64 = obj.text("b64_json")
   val url = obj.text("url")
   val allowedLoopbackHost = loopbackHostOrNull(httpReq.url)
   val bytes = when {
    b64.isNotBlank() -> decodeImageBase64(b64, remaining)
    url.isNotBlank() -> downloadImage(url, remaining, allowedLoopbackHost)
    else -> continue
   }
   require(bytes.isNotEmpty()) { "返回的图片内容为空" }
   remaining -= bytes.size
   output += GeneratedImage(bytes, detectExtension(bytes, requestedFormat), revised)
  }
  require(output.isNotEmpty()) { "图片接口响应中未包含可解码的图片数据" }
  return output
 }

 private suspend fun downloadImage(url: String, limit: Int, allowedLoopbackHost: String? = null): ByteArray {
  require(limit > 0) { "生成图片总大小超过 32 MiB" }
  val client = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
  var current = validateDownloadUrl(url, allowedLoopbackHost)
  for (hop in 0..MAX_DOWNLOAD_REDIRECTS) {
   currentCoroutineContext().ensureActive()
   val req = Request.Builder().url(current).get().build()
   val outcome = consumeWith(client, req) { res ->
    if (res.code in setOf(301, 302, 303, 307, 308)) {
     val location = res.header("Location")?.trim().orEmpty()
     require(location.isNotBlank()) { "图片下载重定向缺少目标地址" }
     val next = current.resolve(location) ?: throw IllegalArgumentException("图片下载重定向地址无效")
     Pair<HttpUrl?, ByteArray?>(validateDownloadUrl(next.toString(), allowedLoopbackHost), null)
    } else {
     require(res.isSuccessful) { "下载生成图片失败（HTTP ${res.code}）" }
     val body = requireNotNull(res.body) { "图片下载响应体为空" }
     require(body.contentLength() <= limit) { "生成图片超出剩余大小上限" }
     val bytes = body.byteStream().use { it.readBytesLimited(limit + 1) }.also {
      require(it.size <= limit) { "生成图片超出剩余大小上限" }
     }
     Pair<HttpUrl?, ByteArray?>(null, bytes)
    }
   }
   val bytes = outcome.second
   if (bytes != null) return bytes
   current = requireNotNull(outcome.first)
  }
  throw IllegalArgumentException("图片下载重定向次数过多")
 }

 private suspend fun <T> consume(request: Request, read: (Response) -> T): T =
  consumeWith(http, request, read)

 private suspend fun <T> consumeWith(client: OkHttpClient, request: Request, read: (Response) -> T): T =
  suspendCancellableCoroutine { continuation ->
   val call = client.newCall(request)
   continuation.invokeOnCancellation { call.cancel() }
   call.enqueue(object : Callback {
    override fun onFailure(call: Call, e: IOException) {
     if (continuation.isActive) continuation.resumeWithException(e)
    }
    override fun onResponse(call: Call, response: Response) {
     try {
      val result = response.use {
       if (!continuation.isActive) return
       read(it)
      }
      if (continuation.isActive) continuation.resume(result)
     } catch (e: Exception) {
      if (continuation.isActive) continuation.resumeWithException(e)
     }
    }
   })
  }

 private fun java.io.Reader.readPrefix(max: Int): String {
  val buffer = CharArray(4096)
  return buildString {
   while (length < max) {
    val n = this@readPrefix.read(buffer, 0, minOf(buffer.size, max - length))
    if (n < 0) break
    append(buffer, 0, n)
   }
  }
 }

 private fun authenticatedBuilder(url: String, apiKey: String, identity: ApiIdentity): Request.Builder =
  Request.Builder().url(url).apply {
   identity.headers().forEach { (k, v) -> header(k, v) }
   header("Authorization", "Bearer $apiKey")
  }

 private fun validateKey(apiKey: String) {
  require(apiKey.isNotBlank() && apiKey.all { it.code in 33..126 }) {
   "API Key 不能为空或包含空白、控制字符和非 ASCII 字符"
  }
 }

 private fun redactKey(text: String, apiKey: String): String =
  if (apiKey.length >= ApiConfig.MIN_REDACT_LENGTH) text.replace(apiKey, "[密钥已隐藏]") else text

 companion object {
  const val MAX_EDIT_IMAGES = 8
  const val MAX_INPUT_IMAGE_BYTES = 16 * 1024 * 1024
  const val MAX_EDIT_TOTAL_BYTES = 32 * 1024 * 1024
  private const val MAX_TOTAL_OUTPUT_BYTES = 32 * 1024 * 1024
  private const val MAX_RESPONSE_BYTES = 24 * 1024 * 1024
  private const val MAX_DOWNLOAD_REDIRECTS = 5

  internal fun loopbackHostOrNull(url: HttpUrl): String? {
   val addrs = runCatching { InetAddress.getAllByName(url.host) }.getOrNull().orEmpty()
   return if (addrs.isNotEmpty() && addrs.all { it.isLoopbackAddress }) url.host else null
  }

  internal fun isBlockedAddress(addr: InetAddress, allowLoopback: Boolean): Boolean {
   if (addr.isLoopbackAddress) return !allowLoopback
   if (addr.isAnyLocalAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress || addr.isMulticastAddress) return true
   val raw = addr.address
   if (addr is Inet4Address && raw.size == 4) {
    val b0 = raw[0].toInt() and 0xFF
    val b1 = raw[1].toInt() and 0xFF
    if (b0 == 0 || b0 == 127 || b0 == 10) return true
    if (b0 == 100 && b1 in 64..127) return true
    if (b0 == 169 && b1 == 254) return true
    if (b0 == 172 && b1 in 16..31) return true
    if (b0 == 192 && b1 == 168) return true
   }
   if (addr is Inet6Address && raw.size == 16) {
    val b0 = raw[0].toInt() and 0xFF
    if ((b0 and 0xFE) == 0xFC) return true // fc00::/7 ULA
    // IPv4-mapped IPv6 ::ffff:a.b.c.d
    val mapped = (0 until 10).all { raw[it] == 0.toByte() } && raw[10] == 0xFF.toByte() && raw[11] == 0xFF.toByte()
    if (mapped) {
     val v4 = InetAddress.getByAddress(raw.copyOfRange(12, 16))
     return isBlockedAddress(v4, allowLoopback)
    }
   }
   return false
  }

  internal fun validateDownloadUrl(rawUrl: String, allowedLoopbackHost: String? = null): HttpUrl {
   val parsed = rawUrl.trim().toHttpUrlOrNull() ?: throw IllegalArgumentException("图片下载链接无效，仅支持 http/https")
   require(parsed.scheme == "http" || parsed.scheme == "https") { "图片下载链接仅支持 http/https" }
   require(parsed.username.isEmpty() && parsed.password.isEmpty()) { "图片下载链接不允许包含凭据" }
   val host = parsed.host
   val allowLoopback = allowedLoopbackHost != null && host.equals(allowedLoopbackHost, ignoreCase = true)
   val addresses = try { InetAddress.getAllByName(host) } catch (_: Exception) {
    throw IllegalArgumentException("无法解析图片下载主机：$host")
   }
   require(addresses.isNotEmpty()) { "无法解析图片下载主机：$host" }
   for (addr in addresses) {
    require(!isBlockedAddress(addr, allowLoopback)) { "已拦截不安全的图片下载目标地址：$host" }
   }
   return parsed
  }

  private val sharedHttp by lazy {
   OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(240, TimeUnit.SECONDS)
    .writeTimeout(120, TimeUnit.SECONDS)
    .build()
  }

  fun defaultHttp(): OkHttpClient = sharedHttp

  private class ImageResponseLimit : IOException("图片接口响应超出大小上限")

  // Decode from a bounded stream so a second full JSON String is not kept alongside its tree.
  @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
  internal fun readImageJson(input: InputStream, maxBytes: Int): JsonObject {
   return Json.decodeFromStream<JsonObject>(object : InputStream() {
    private var remaining = maxBytes
    override fun read(): Int {
     val b = input.read()
     if (b >= 0 && remaining-- == 0) throw ImageResponseLimit()
     return b
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
     if (length == 0) return 0
     if (remaining == 0) return read()
     val n = input.read(buffer, offset, minOf(length, remaining))
     if (n > 0) remaining -= n
     return n
    }
   })
  }

  internal fun decodeImageBase64(raw: String, limit: Int): ByteArray {
   require(limit > 0) { "生成图片总大小超过 32 MiB" }
   var encoded = 0L
   val maxEncoded = ((limit + 2L) / 3L) * 4L
   for (ch in raw) when (ch) {
    in 'A'..'Z', in 'a'..'z', in '0'..'9', '+', '/', '=' -> {
     require(++encoded <= maxEncoded) { "生成图片超出剩余大小上限" }
    }
    ' ', '\t', '\r', '\n', '\u000B', '\u000C' -> Unit
    else -> throw IllegalArgumentException("图片接口返回了无效 Base64")
   }
   return Base64.getMimeDecoder().decode(raw).also {
    require(it.size <= limit) { "生成图片超出剩余大小上限" }
   }
  }

  internal fun detectExtension(bytes: ByteArray, fallbackFormat: String = ""): String {
   if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) return "png"
   if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return "jpg"
   if (bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
    bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() && bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()) return "webp"
   if (bytes.size >= 6 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) return "gif"
   return when (fallbackFormat.trim().lowercase()) {
    "jpeg", "jpg" -> "jpg"
    "webp" -> "webp"
    "gif" -> "gif"
    else -> "png"
   }
  }

  internal fun detectMime(bytes: ByteArray, fileName: String = ""): String =
   when (detectExtension(bytes, fileName.substringAfterLast('.', ""))) {
    "jpg" -> "image/jpeg"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    else -> "image/png"
   }
 }
}
