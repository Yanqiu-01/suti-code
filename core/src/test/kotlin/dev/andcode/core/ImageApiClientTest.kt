package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64

class ImageApiClientTest {
 private val samplePng = byteArrayOf(
  0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
  0x00, 0x00, 0x00, 0x0D,
 )

 @Test fun urlsNormalizeImageEndpoints() {
  assertEquals("https://api.example.com/v1/images/generations", Urls.imageGenerations("https://api.example.com").toString())
  assertEquals("https://api.example.com/v1/images/generations", Urls.imageGenerations("https://api.example.com/v1/images/generations").toString())
  assertEquals("https://api.example.com/v1/images/edits", Urls.imageEdits("https://api.example.com/v1/chat/completions").toString())
  assertEquals("https://api.example.com/v1/images/edits", Urls.imageEdits("https://api.example.com/v1/images/edits").toString())
 }

 @Test fun generateAndEditCarryCodexHeadersAndParseResponses(): Unit = runBlocking {
  var genHeaders = emptyMap<String, String>()
  var genBody = ""
  var editHeaders = emptyMap<String, String>()
  var editContentType = ""
  var editBody = ""

  val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
  val port = server.address.port
  val b64 = Base64.getEncoder().encodeToString(samplePng)

  server.createContext("/v1/images/generations") { ex ->
   genHeaders = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.firstOrNull().orEmpty() }
   genBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
   val resp = """{"data":[{"b64_json":"$b64","revised_prompt":"a glowing lantern"}]}""".toByteArray()
   ex.responseHeaders.add("Content-Type", "application/json")
   ex.sendResponseHeaders(200, resp.size.toLong())
   ex.responseBody.use { it.write(resp) }
  }
  server.createContext("/v1/images/edits") { ex ->
   editHeaders = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.firstOrNull().orEmpty() }
   editContentType = ex.requestHeaders.getFirst("Content-Type").orEmpty()
   editBody = ex.requestBody.readBytes().toString(Charsets.ISO_8859_1)
   val resp = """{"data":[{"url":"http://127.0.0.1:$port/img/out.png"}]}""".toByteArray()
   ex.responseHeaders.add("Content-Type", "application/json")
   ex.sendResponseHeaders(200, resp.size.toLong())
   ex.responseBody.use { it.write(resp) }
  }
  server.createContext("/img/out.png") { ex ->
   ex.responseHeaders.add("Content-Type", "image/png")
   ex.sendResponseHeaders(200, samplePng.size.toLong())
   ex.responseBody.use { it.write(samplePng) }
  }
  server.start()
  try {
   val client = ImageApiClient()
   val gen = client.generate(
    baseUrl = "http://127.0.0.1:$port/v1",
    apiKey = "sk-test-codex-key",
    identity = ApiIdentity.CODEX,
    request = ImageGenerateRequest(prompt = "draw a lantern", model = "gpt-image-1", size = "1024x1024"),
   )
   assertEquals(1, gen.size)
   assertEquals("png", gen[0].extension)
   assertEquals("a glowing lantern", gen[0].revisedPrompt)
   assertArrayEquals(samplePng, gen[0].bytes)
   assertEquals("Bearer sk-test-codex-key", genHeaders["authorization"])
   assertEquals("codex_cli_rs", genHeaders["originator"])
   assertEquals(ApiIdentity.CODEX_VERSION, genHeaders["version"])
   assertTrue(genHeaders["user-agent"].orEmpty().startsWith("codex_cli_rs/"))
   assertTrue(genHeaders["x-codex-window-id"].orEmpty().isNotBlank())
   assertTrue(genBody.contains("\"model\":\"gpt-image-1\""))

   val edited = client.edit(
    baseUrl = "http://127.0.0.1:$port/v1",
    apiKey = "sk-test-codex-key",
    identity = ApiIdentity.CODEX,
    request = ImageEditRequest(
     prompt = "add soft snow",
     images = listOf("a.png" to samplePng, "b.png" to samplePng),
     mask = "mask.png" to samplePng,
     model = "gpt-image-1",
    ),
   )
   assertEquals(1, edited.size)
   assertEquals("png", edited[0].extension)
   assertArrayEquals(samplePng, edited[0].bytes)
   assertEquals("codex_cli_rs", editHeaders["originator"])
   assertTrue(editContentType.startsWith("multipart/form-data"))
   assertTrue(editBody.contains("name=\"image[]\""))
   assertTrue(editBody.contains("name=\"mask\""))
  } finally {
   server.stop(0)
  }
 }

 @Test fun imageToolsOnlyExposedInActiveMainMode() {
  fun names(arr: JsonArray) = arr.map { it.jsonObject.obj("function").text("name") }.toSet()
  val enabled = names(Agent.tools(imageApi = true))
  assertTrue("generate_image" in enabled)
  assertTrue("edit_image" in enabled)
  assertFalse("generate_image" in names(Agent.tools(imageApi = true, planMode = true)))
  assertFalse("edit_image" in names(Agent.tools(imageApi = true, subagent = true)))
 }
}
