package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ModelRoutingAndCompactionTest {

  private class MockHttp(val respond: (Int, JsonObject) -> Pair<Int, String>) : AutoCloseable {
    val requests = Collections.synchronizedList(mutableListOf<JsonObject>())
    private val count = AtomicInteger(0)
    val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    init {
      server.createContext("/") { ex ->
        val idx = count.incrementAndGet()
        val body = ex.requestBody.use { it.readBytes().toString(Charsets.UTF_8) }
        val json = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrDefault(buildJsonObject {})
        requests += json
        val (status, payload) = respond(idx, json)
        val bytes = payload.toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
      }
      server.start()
    }

    fun url() = "http://127.0.0.1:${server.address.port}/v1"
    override fun close() = server.stop(0)
  }

  private fun chatOk(text: String) =
    200 to """{"choices":[{"message":{"role":"assistant","content":"$text"}}],"usage":{"prompt_tokens":12,"completion_tokens":8}}"""

  @Test
  fun codecRoundTripsRouteGroupsAndRoleModels() {
    val groups = listOf(
      RouteGroupSpec(
        id = "g1",
        name = "主力池",
        strategy = RouteStrategy.ROUND_ROBIN,
        stickySession = false,
        cooldownSeconds = 90,
        targets = listOf(
          RouteTargetSpec("p1", "gpt-5", "high", true),
          RouteTargetSpec("p2", "claude-sonnet-4", "medium", false),
        ),
      )
    )
    val decoded = RouteGroupCodec.decode(RouteGroupCodec.encode(groups))
    assertEquals(groups, decoded)

    val role = RoleModelConfig("route:g1", "", "low")
    assertTrue(role.isRouteGroup)
    assertFalse(role.isFollowCurrent)
    assertEquals(role, RoleModelCodec.decode(RoleModelCodec.encode(role)))
  }

  @Test
  fun priorityFailoverCoolsFailedNodeAndSticksToHealthyNode() = runBlocking {
    val now = AtomicLong(1_000_000L)
    val registry = RouteHealthRegistry(clock = now::get)
    MockHttp { _, _ -> 429 to """{"error":{"message":"rate limited"}}""" }.use { bad ->
      MockHttp { _, _ -> chatOk("backup-ok") }.use { good ->
        val node1 = ApiConfig("p1", "主节点", bad.url(), "m1", Protocol.CHAT, "k1", reasoningEffort = "high")
        val node2 = ApiConfig("p2", "备节点", good.url(), "m2", Protocol.CHAT, "k2", reasoningEffort = "high")
        val plan = RoutePlan("g-pri", "主备池", RouteStrategy.PRIORITY, stickySession = true, cooldownSeconds = 60, targets = listOf(node1, node2), stickyKey = "conv-1")
        val routed = ApiConfig("route:g-pri", "主备池", node1.baseUrl, node1.model, node1.protocol, node1.key, route = plan)

        val client = ApiClient(retryPolicy = RetryPolicy(maxAttempts = 1), routeHealth = registry)
        val notices = mutableListOf<RetryNotice>()
        val reply = client.replyWithRetry(routed, listOf(Message("user", "hi")), "sys", JsonArray(emptyList()), { notices += it }, {})
        assertEquals("backup-ok", reply.text)
        assertTrue(reply.servedBy.contains("备节点"))
        assertEquals(1, bad.requests.size)
        assertEquals(1, good.requests.size)
        assertTrue(notices.any { it.delayMillis == 0L })

        // Even after node1 cooldown expires, sticky session keeps using healthy node2.
        now.addAndGet(120_000L)
        val reply2 = client.reply(routed, listOf(Message("user", "hi2")), "sys", JsonArray(emptyList())) {}
        assertEquals("backup-ok", reply2.text)
        assertEquals(1, bad.requests.size)
        assertEquals(2, good.requests.size)
      }
    }
  }

  @Test
  fun roundRobinDistributesAcrossHealthyNodesWhenNotSticky() {
    val now = AtomicLong(1_000_000L)
    val registry = RouteHealthRegistry(clock = now::get)
    val n1 = ApiConfig("p1", "A", "https://a.test/v1", "m1", Protocol.CHAT, "k1")
    val n2 = ApiConfig("p2", "B", "https://b.test/v1", "m2", Protocol.CHAT, "k2")
    val plan = RoutePlan("g-rr", "轮询池", RouteStrategy.ROUND_ROBIN, stickySession = false, cooldownSeconds = 30, targets = listOf(n1, n2))

    val w1 = registry.pickWave(plan)
    val w2 = registry.pickWave(plan)
    assertEquals(listOf("p1", "p2"), w1.candidates.map { it.id })
    assertEquals(listOf("p2", "p1"), w2.candidates.map { it.id })

    // Cooldown both nodes and verify earliestReadyInMillis
    registry.recordFailure(plan, n1, ApiFailure(FailureKind.NETWORK, "fail1", retryable = true))
    now.addAndGet(5_000L)
    registry.recordFailure(plan, n2, ApiFailure(FailureKind.NETWORK, "fail2", retryable = true))
    val coolingWave = registry.pickWave(plan)
    assertTrue(coolingWave.allCoolingDown)
    assertEquals("p1", coolingWave.candidates.first().id)
    assertTrue(coolingWave.earliestReadyInMillis in 20_000L..25_000L)
  }

  @Test
  fun compactionUsesTheFixedMaximumOutputBudgetAcrossProtocols() {
    val messages=listOf(Message("user","summary"))
    val chat=ApiClient.payload(ApiConfig("c","c","https://example.test/v1","gpt-4o",Protocol.CHAT,"k"),messages,"sys",JsonArray(emptyList()),summaryTarget=ContextCompactor.SUMMARY_MAX_OUTPUT_TOKENS)
    assertEquals(131_072,chat["max_tokens"]!!.jsonPrimitive.int)
    val responses=ApiClient.payload(ApiConfig("r","r","https://example.test/v1","gpt-5.4",Protocol.RESPONSES,"k"),messages,"sys",JsonArray(emptyList()),summaryTarget=ContextCompactor.SUMMARY_MAX_OUTPUT_TOKENS)
    assertEquals(131_072,responses["max_output_tokens"]!!.jsonPrimitive.int)
    val claude=ApiClient.payload(ApiConfig("a","a","https://example.test/v1","claude-sonnet-4",Protocol.CLAUDE,"k"),messages,"sys",JsonArray(emptyList()),summaryTarget=ContextCompactor.SUMMARY_MAX_OUTPUT_TOKENS)
    assertEquals(131_072,claude["max_tokens"]!!.jsonPrimitive.int)
    val gemini=ApiClient.payload(ApiConfig("g","g","https://example.test/v1","gemini-2.5-pro",Protocol.GEMINI,"k"),messages,"sys",JsonArray(emptyList()),summaryTarget=ContextCompactor.SUMMARY_MAX_OUTPUT_TOKENS)
    assertEquals(131_072,gemini.obj("generationConfig")["maxOutputTokens"]!!.jsonPrimitive.int)
  }

  @Test
  fun streamRetryDoesNotDuplicateACompleteAnswer() {
    val answer = "结论：" + "这是一段足够长的完整回答。".repeat(30)
    assertEquals(answer, Agent.mergeStreamContinuation(answer, answer))
    assertEquals(answer, Agent.mergeStreamContinuation(answer.take(180), answer))
    assertEquals(answer, Agent.mergeStreamContinuation(answer, answer.take(180)))
    val continued = answer + "\n补充内容"
    assertEquals(continued, Agent.mergeStreamContinuation(answer, "\n补充内容"))
  }

  @Test
  fun responsesHistoryDropsMalformedContentBlocksBeforeReplay() {
    val malformed = buildJsonObject {
      put("type", "message")
      put("role", "assistant")
      put("content", buildJsonArray {
        add(buildJsonObject { put("type", "output_text") })
      })
    }
    val fallback = Message("assistant", "保留的正文", items = listOf(malformed))
    val payload = ApiClient.payload(
      ApiConfig("p", "p", "https://example.test/v1", "gpt-5", Protocol.RESPONSES, "key"),
      listOf(Message("user", "问题"), fallback), "sys", JsonArray(emptyList()),
    )
    val input = payload.array("input")
    assertTrue(input.any { it.jsonObject.text("content") == "保留的正文" })
    assertFalse(input.toString().contains("output_text"))
    assertFalse(input.toString().contains("content[0].text"))
  }

  @Test
  fun manualCompactionStrictModeThrowsWithoutLocalFallbackAndHonorsExplicitEffort() = runBlocking {
    MockHttp { _, _ -> 500 to """{"error":{"message":"upstream down"}}""" }.use { broken ->
      val cfg = ApiConfig("p-bad", "故障节点", broken.url(), "m-bad", Protocol.CHAT, "k-bad", reasoningEffort = "medium")
      val client = ApiClient(retryPolicy = RetryPolicy(maxAttempts = 1))
      val compactor = ContextCompactor(client)
      val history = List(8) { i -> Message(if (i % 2 == 0) "user" else "assistant", "消息 $i " + "内容".repeat(40)) }
      val policy = ContextPolicy(windowTokens = 20_000, keepRecentTurns = 1)

      val error = runCatching {
        compactor.compact(
          config = cfg,
          system = "sys",
          source = history,
          policy = policy,
          allowLocalFallback = false,
          deadlineMillis = 0L,
          explicitEffort = true,
        )
      }.exceptionOrNull()
      assertNotNull("手动压缩在严格模式下不应静默降级", error)
      // Verify explicit effort was sent in the Chat payload
      assertTrue(broken.requests.isNotEmpty())
      assertEquals("medium", broken.requests.first()["reasoning_effort"]?.jsonPrimitive?.contentOrNull)
    }

    // Verify SummaryWindow timeout constants and unbounded behavior
    assertEquals(480_000L, SummaryWindow.AUTO_COMPACTION_TIMEOUT_MILLIS)
    assertEquals(300_000L, SummaryWindow.NO_PROGRESS_MILLIS)
  assertEquals(131_072, ContextCompactor.SUMMARY_MAX_OUTPUT_TOKENS)
    val unbounded = SummaryWindow(Protocol.CHAT, RetryPolicy(), timeoutMillis = 0L)
    assertEquals(Long.MAX_VALUE, unbounded.remaining())
  }
}
