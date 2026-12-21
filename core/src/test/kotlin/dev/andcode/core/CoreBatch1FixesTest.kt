package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class CoreBatch1FixesTest {

  private class MockSseServer(val handler: (Int, JsonObject) -> Pair<Int, String>) : AutoCloseable {
    val requests = Collections.synchronizedList(mutableListOf<JsonObject>())
    private val count = AtomicInteger(0)
    private val pool = Executors.newFixedThreadPool(8)
    val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    init {
      server.executor = pool
      server.createContext("/") { ex ->
        val idx = count.incrementAndGet()
        val body = ex.requestBody.use { it.readBytes().toString(Charsets.UTF_8) }
        val json = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrDefault(buildJsonObject {})
        requests += json
        val (status, payload) = handler(idx, json)
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val contentType = if (payload.startsWith("data:") || payload.startsWith("event:")) "text/event-stream" else "application/json"
        ex.responseHeaders.add("Content-Type", contentType)
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
      }
      server.start()
    }

    fun url() = "http://127.0.0.1:${server.address.port}/v1"
    override fun close() {
      server.stop(0)
      pool.shutdownNow()
      pool.awaitTermination(5, TimeUnit.SECONDS)
    }
  }

  private fun chatOk(text: String) =
    200 to """{"choices":[{"message":{"role":"assistant","content":"$text"}}],"usage":{"prompt_tokens":10,"completion_tokens":5}}"""

  private fun responsesOk(text: String) =
    200 to """{"output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"$text"}]}],"usage":{"input_tokens":10,"output_tokens":5}}"""

  @Test
  fun partialStreamDisconnectCoolsFailedNodeSoNextRetryFailsOver() = runBlocking {
    val now = AtomicLong(1_000_000L)
    val registry = RouteHealthRegistry(clock = now::get)
    // Node 1 emits partial SSE text then closes without [DONE] / finish_reason.
    val partialBrokenSse = "data: {\"choices\":[{\"delta\":{\"content\":\"半截输出\"}}]}\n\n"
    MockSseServer { _, _ -> 200 to partialBrokenSse }.use { brokenPrimary ->
      MockSseServer { _, _ -> chatOk("来自备节点的完整回答") }.use { healthyBackup ->
        val n1 = ApiConfig("p1", "主节点", brokenPrimary.url(), "m1", Protocol.CHAT, "k1")
        val n2 = ApiConfig("p2", "备节点", healthyBackup.url(), "m2", Protocol.CHAT, "k2")
        val plan = RoutePlan("g-partial", "主备池", RouteStrategy.PRIORITY, stickySession = true, cooldownSeconds = 60, targets = listOf(n1, n2), stickyKey = "conv-partial")
        val routed = ApiConfig("route:g-partial", "主备池", n1.baseUrl, n1.model, n1.protocol, n1.key, route = plan)

        val client = ApiClient(retryPolicy = RetryPolicy(maxAttempts = 2, baseDelayMillis = 1L, maxDelayMillis = 5L), routeHealth = registry)
        val firstErr = runCatching {
          client.replyWithRetry(routed, listOf(Message("user", "hi")), "sys", JsonArray(emptyList()), {}, {})
        }.exceptionOrNull()
        assertNotNull("部分正文后断流应抛错交由上层续答，避免直接重复拼字", firstErr)
        assertTrue("故障主节点应立即进入冷却", registry.status("g-partial", "p1", "m1", Protocol.CHAT).coolingDown(now.get()))

        // Next continuation attempt should skip cooled primary and hit backup immediately.
        val reply = client.replyWithRetry(routed, listOf(Message("user", "continue")), "sys", JsonArray(emptyList()), {}, {})
        assertEquals("来自备节点的完整回答", reply.text)
        assertEquals(1, brokenPrimary.requests.size)
        assertEquals(1, healthyBackup.requests.size)
      }
    }
  }

  @Test
  fun allNodesCoolingOnFirstRequestWaitsOrFailsWithoutHittingCoolingNodes() = runBlocking {
    val now = AtomicLong(2_000_000L)
    val registry = RouteHealthRegistry(clock = now::get)
    MockSseServer { _, _ -> chatOk("n1-ok") }.use { s1 ->
      MockSseServer { _, _ -> chatOk("n2-ok") }.use { s2 ->
        val n1 = ApiConfig("p1", "节点1", s1.url(), "m1", Protocol.CHAT, "k1")
        val n2 = ApiConfig("p2", "节点2", s2.url(), "m2", Protocol.CHAT, "k2")
        val plan = RoutePlan("g-cool", "冷却池", RouteStrategy.PRIORITY, stickySession = false, cooldownSeconds = 30, targets = listOf(n1, n2))
        val routed = ApiConfig("route:g-cool", "冷却池", n1.baseUrl, n1.model, n1.protocol, n1.key, route = plan)

        // Cool both nodes down from an earlier session.
        registry.recordFailure(plan, n1, ApiFailure(FailureKind.RATE_LIMIT, "429", retryable = true))
        registry.recordFailure(plan, n2, ApiFailure(FailureKind.RATE_LIMIT, "429", retryable = true))

        // Case 1: maxAttempts = 1 cannot wait, must fail fast without hitting either cooling node.
        val noWaitClient = ApiClient(retryPolicy = RetryPolicy(maxAttempts = 1), routeHealth = registry)
        val err = runCatching {
          noWaitClient.replyWithRetry(routed, listOf(Message("user", "first")), "sys", JsonArray(emptyList()), {}, {})
        }.exceptionOrNull()
        assertNotNull(err)
        assertEquals("不应绕过冷却请求节点1", 0, s1.requests.size)
        assertEquals("不应绕过冷却请求节点2", 0, s2.requests.size)

        // Case 2: retryable client waits for earliest cooldown to finish, then calls recovered node.
        val notices = mutableListOf<RetryNotice>()
        val waitingClient = ApiClient(
          retryPolicy = RetryPolicy(maxAttempts = 3, baseDelayMillis = 1L, maxDelayMillis = 10L),
          routeHealth = registry,
        )
        val reply = waitingClient.replyWithRetry(
          routed,
          listOf(Message("user", "wait")),
          "sys",
          JsonArray(emptyList()),
          { notice ->
            notices += notice
            now.addAndGet(35_000L) // Advance virtual clock while waiting.
          },
          {},
        )
        assertEquals("n1-ok", reply.text)
        assertTrue("应先触发冷却等待提示", notices.any { it.reason.contains("全部节点冷却中") })
        assertEquals(1, s1.requests.size)
      }
    }
  }

  @Test
  fun stickyBackupResponsesNodePreservesReasoningItemsAcrossSubsequentTurns() = runBlocking {
    val now = AtomicLong(3_000_000L)
    val registry = RouteHealthRegistry(clock = now::get)
    val failPrimary = AtomicInteger(1)
    val failBackup = AtomicInteger(0)
    MockSseServer { _, _ ->
      if (failPrimary.get() > 0) 503 to """{"error":{"message":"primary down"}}"""
      else responsesOk("primary-recovered")
    }.use { primary ->
      MockSseServer { _, _ ->
        if (failBackup.get() > 0) 503 to """{"error":{"message":"backup down"}}"""
        else responsesOk("backup-responses")
      }.use { backup ->
        val n1 = ApiConfig("p1", "主Responses", primary.url(), "gpt-5", Protocol.RESPONSES, "k1")
        val n2 = ApiConfig("p2", "备Responses", backup.url(), "gpt-5", Protocol.RESPONSES, "k2")
        val plan = RoutePlan("g-resp", "Responses池", RouteStrategy.PRIORITY, stickySession = true, cooldownSeconds = 60, targets = listOf(n1, n2), stickyKey = "conv-resp")
        val routed = ApiConfig("route:g-resp", "Responses池", n1.baseUrl, n1.model, n1.protocol, n1.key, route = plan)
        val client = ApiClient(retryPolicy = RetryPolicy(maxAttempts = 2, baseDelayMillis = 1L, maxDelayMillis = 5L), routeHealth = registry)

        // Turn 1: primary fails, fails over to backup, binding sticky session to n2.
        val r1 = client.replyWithRetry(routed, listOf(Message("user", "turn1")), "sys", JsonArray(emptyList()), {}, {})
        assertEquals("backup-responses", r1.text)
        assertEquals(1, backup.requests.size)

        // Turn 2: history contains a Responses reasoning item produced by n2. Sticky n2 must preserve it.
        val reasoningItem = buildJsonObject {
          put("type", "reasoning")
          put("id", "rs_keep_1")
          put("encrypted_content", "enc_payload_xyz")
          put("summary", buildJsonArray {})
        }
        val msgItem = buildJsonObject {
          put("type", "message")
          put("role", "assistant")
          put("content", buildJsonArray {
            add(buildJsonObject { put("type", "output_text"); put("text", "backup-responses") })
          })
        }
        val historyWithReasoning = listOf(
          Message("user", "turn1"),
          Message("assistant", "backup-responses", items = listOf(reasoningItem, msgItem)),
          Message("user", "turn2"),
        )
        val r2 = client.replyWithRetry(routed, historyWithReasoning, "sys", JsonArray(emptyList()), {}, {})
        assertEquals("backup-responses", r2.text)
        assertEquals(2, backup.requests.size)
        val turn2Input = backup.requests[1].array("input").toString()
        assertTrue("同节点粘性续答必须保留 reasoning item", turn2Input.contains("enc_payload_xyz"))

        // Turn 3: backup goes down, primary recovers -> true node switch must strip foreign reasoning item.
        now.addAndGet(120_000L)
        failPrimary.set(0)
        failBackup.set(1)
        val r3 = client.replyWithRetry(routed, historyWithReasoning, "sys", JsonArray(emptyList()), {}, {})
        assertEquals("primary-recovered", r3.text)
        val turn3Input = primary.requests.last().array("input").toString()
        assertFalse("真正切换节点时应转为便携历史并剥离原节点加密 reasoning", turn3Input.contains("enc_payload_xyz"))
        assertTrue("便携历史仍应保留文字回答", turn3Input.contains("backup-responses"))
      }
    }
  }

  @Test
  fun subagentWaitModeAllDoesNotMixPreviousBatchCompletedResults() = runBlocking {
    val root = Files.createTempDirectory("andcode-subagent-batch-").toFile()
    try {
      Files.writeString(root.toPath().resolve("a.txt"), "hello")
      val workspace = Workspace(root)
      val step = AtomicInteger(0)
      val seenToolResults = Collections.synchronizedList(mutableListOf<String>())
      MockSseServer { _, json ->
        val msgs = json["messages"]?.jsonArray.orEmpty()
        val isSubagent = msgs.firstOrNull()?.jsonObject?.text("content").orEmpty().contains("<subagent_execution>")
        if (isSubagent) {
          val prompt = msgs.lastOrNull()?.jsonObject?.text("content").orEmpty()
          chatOk("sub-done:$prompt")
        } else {
          msgs.lastOrNull()?.jsonObject?.takeIf { it.text("role") == "tool" }?.text("content")?.let {
            seenToolResults += it
          }
          when (step.incrementAndGet()) {
            1 -> {
              // Batch 1 dispatched with wait_mode=none
              val args = buildJsonObject {
                put("wait_mode", "none")
                put("tasks", buildJsonArray {
                  add(buildJsonObject { put("title", "旧批次任务"); put("task", "OLD_TASK") })
                })
              }.toString()
              200 to """{"choices":[{"message":{"role":"assistant","content":"","tool_calls":[{"id":"c1","type":"function","function":{"name":"dispatch_subagents","arguments":${JsonPrimitive(args)}}}]}}]}"""
            }
            2 -> {
              // Give old subagent time to finish into completedQueue before batch 2 dispatches with wait_mode=all.
              Thread.sleep(250)
              val args = buildJsonObject {
                put("wait_mode", "all")
                put("tasks", buildJsonArray {
                  add(buildJsonObject { put("title", "新批次任务"); put("task", "NEW_TASK") })
                })
              }.toString()
              200 to """{"choices":[{"message":{"role":"assistant","content":"","tool_calls":[{"id":"c2","type":"function","function":{"name":"dispatch_subagents","arguments":${JsonPrimitive(args)}}}]}}]}"""
            }
            3 -> {
              // Now drain any remaining earlier results via wait_subagents.
              val args = buildJsonObject { put("wait_mode", "any") }.toString()
              200 to """{"choices":[{"message":{"role":"assistant","content":"","tool_calls":[{"id":"c3","type":"function","function":{"name":"wait_subagents","arguments":${JsonPrimitive(args)}}}]}}]}"""
            }
            else -> chatOk("全部整理完毕")
          }
        }
      }.use { mock ->
        val cfg = ApiConfig("p1", "测试", mock.url(), "m1", Protocol.CHAT, "k1")
        val sink = object : AgentSink {
          override suspend fun state(state: TaskState, detail: String) {}
          override suspend fun event(kind: String, title: String, detail: String, status: String, patchId: String) = newId()
          override suspend fun updateEvent(id: String, detail: String, status: String) {}
          override fun delta(eventId: String, text: String) {}
          override suspend fun history(messages: List<Message>) {}
          override suspend fun patch(draft: PatchDraft) {}
        }
        val agent = Agent(api = ApiClient(retryPolicy = RetryPolicy(maxAttempts = 1)))
        agent.run(cfg, workspace, "测试分批子智能体", emptyList(), sink)

        assertTrue("应收到3个工具结果", seenToolResults.size >= 3)
        val batch2Result = Json.parseToJsonElement(seenToolResults[1]).jsonObject
        val batch2Titles = batch2Result.array("results").map { it.jsonObject.text("title") }
        assertEquals("wait_mode=all 只应返回当前批次任务", listOf("新批次任务"), batch2Titles)
        assertEquals(1, batch2Result["completed_count"]!!.jsonPrimitive.int)

        val drainedOld = Json.parseToJsonElement(seenToolResults[2]).jsonObject
        val drainedTitles = drainedOld.array("results").map { it.jsonObject.text("title") }
        assertEquals("旧批次结果仍保留在队列中可被后续 wait_subagents 取回", listOf("旧批次任务"), drainedTitles)
      }
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun exhaustedToolBatchBudgetReturnsStructuredReceiptInsteadOfEmptyString() {
    // 1. Direct zero-token budget call must return valid non-empty JSON receipt.
    val zeroOk = ToolOutput.forModel("read_file", "很多文件内容".repeat(200), null, tokens = 0)
    assertTrue("预算耗尽绝不能返回空字符串", zeroOk.isNotBlank())
    val okJson = Json.parseToJsonElement(zeroOk).jsonObject
    assertTrue(okJson["truncated"]!!.jsonPrimitive.boolean)
    assertTrue(okJson.text("note").isNotBlank())

    val zeroErr = ToolOutput.forModel("run_command", "工具失败：超时退出", null, tokens = 0)
    val errJson = Json.parseToJsonElement(zeroErr).jsonObject
    assertTrue(errJson["truncated"]!!.jsonPrimitive.boolean)
    assertTrue(errJson["error"]!!.jsonPrimitive.boolean)

    // 2. Multi-call batch reserves minimum receipt budget for tail calls and still yields structured receipt even after image charges exhaust quota.
    val calls = List(4) { i -> ToolCall("call_$i", "read_file", "{}") }
    val budget = ToolBatchBudget(ContextPolicy(windowTokens = 8192), used = 7000, calls = calls)
    val firstAllowance = budget.allowance
    assertTrue("首个调用应为剩余3个调用预留最小收据预算", firstAllowance >= ToolOutput.MIN_RECEIPT_TOKENS)
    // Simulate two calls with images draining remaining budget to 0.
    budget.charge("ok", image = true)
    budget.charge("ok", image = true)
    assertEquals(0, budget.allowance)
    val tailOut = ToolOutput.forModel("read_file", "尾部工具结果", null, budget.allowance)
    assertEquals(ToolOutput.MIN_TRUNCATED_RECEIPT, tailOut)
  }
}
