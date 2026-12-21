package dev.andcode.workbench

import android.app.Application
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.sun.net.httpserver.HttpServer
import dev.andcode.core.Protocol
import dev.andcode.workbench.data.Rows
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.android.controller.ActivityController
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.*
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ReturningApplication::class, qualifiers = "zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class ParallelConversationsGuiTest {
  @get:Rule val ui = createComposeRule()

  private lateinit var app: ReturningApplication
  private var activity: ActivityController<MainActivity>? = null
  private var service: ServiceController<TaskService>? = null

  @Before
  fun setup() {
    app = RuntimeEnvironment.getApplication() as ReturningApplication
    ReturningApplication.protocol = Protocol.CHAT
  }

  @After
  fun tearDown() {
    runCatching { app.engine.cancelAllTasks(force = true); pump() }
    runCatching { app.runtime.finish(); service?.destroy() }
    runCatching { activity?.pause()?.stop()?.destroy() }
    app.runtime.scope.cancel()
    androidx.lifecycle.ViewModelStore().apply { put("engine", app.engine); clear() }
    runCatching { app.database.close() }
  }

  private fun pump() {
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
  }

  private fun await(message: String, test: () -> Boolean) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
    while (!test() && System.nanoTime() < end) {
      pump()
      Thread.sleep(15)
    }
    assertTrue(message, test())
  }

  private fun launchAndProfile(endpoint: String) {
    ReturningApplication.endpoint = endpoint
    app.database.store().putProfile(
      Rows.Profile().apply {
        id = "api"
        name = "fixture"
        model = "plain-model"
        modelsJson = """["plain-model"]"""
        baseUrl = endpoint
        protocol = "CHAT"
        encryptedKey = "unused-fixture"
      }
    )
    activity = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
    await("主目录应完成加载") { app.engine.ui.value.project != null && !app.engine.ui.value.projectLoading }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun taskRuntimeKeepsServiceAliveUntilLastLeaseFinishesAndQueuesApprovals() {
    val dispatcher = StandardTestDispatcher()
    Dispatchers.setMain(dispatcher)
    val rt = TaskRuntime(app)
    try {
      runTest(dispatcher) {
        val l1 = async { rt.beginLease("lease-1", taskId = "t1") }
        runCurrent()
        assertTrue(rt.status.value.active)
        val owner = Any()
        rt.serviceReady(owner, rt.runId)
        runCurrent()
        assertEquals("lease-1", l1.await())

        // Second lease joins immediately without restarting service.
        val l2 = rt.beginLease("lease-2", taskId = "t2")
        assertEquals("lease-2", l2)
        assertEquals(2, rt.status.value.activeRunCount)
        assertTrue(rt.isTaskActive("t1"))
        assertTrue(rt.isTaskActive("t2"))

        // Concurrent approvals queue in FIFO order; cancelling the second does not affect the first.
        val a1 = CommandApproval("cmd-1", "echo 1", ".", 1, 10, 0, taskId = "t1", taskLabel = "会话1")
        val a2 = CommandApproval("cmd-2", "echo 2", ".", 1, 10, 0, taskId = "t2", taskLabel = "会话2")
        val g1 = async { rt.approve("lease-1", a1) }
        runCurrent()
        val g2 = async { rt.approve("lease-2", a2) }
        runCurrent()
        assertEquals(a1, rt.status.value.approval)
        assertEquals(2, rt.status.value.pendingApprovals)

        rt.stopApproval("lease-2")
        runCurrent()
        assertFalse(g2.await())
        assertEquals(a1, rt.status.value.approval)
        assertEquals(1, rt.status.value.pendingApprovals)

        val a3 = CommandApproval("cmd-3", "echo 3", ".", 1, 10, 0, taskId = "t2", taskLabel = "会话2")
        val g3 = async { rt.approve("lease-2", a3) }
        runCurrent()
        assertEquals(a1, rt.status.value.approval)
        assertEquals(2, rt.status.value.pendingApprovals)

        rt.answer("cmd-1", true)
        runCurrent()
        assertTrue(g1.await())
        assertEquals(a3, rt.status.value.approval)
        assertEquals(1, rt.status.value.pendingApprovals)

        rt.answer("cmd-3", false)
        runCurrent()
        assertFalse(g3.await())
        assertNull(rt.status.value.approval)

        // Finishing lease 1 keeps service alive for lease 2.
        rt.finishLease("lease-1")
        assertTrue(rt.status.value.active)
        assertEquals(1, rt.status.value.activeRunCount)
        assertFalse(rt.isTaskActive("t1"))
        assertTrue(rt.isTaskActive("t2"))

        // Finishing lease 2 stops service.
        val oldRunId = rt.runId
        rt.finishLease("lease-2")
        assertFalse(rt.status.value.active)
        assertEquals(0, rt.status.value.activeRunCount)

        // Two leases racing on startup: cancelling the first still lets the second become ready,
        // and a late onDestroy from the previous service owner is ignored.
        val r1 = async { rt.beginLease("lease-3", taskId = "t3") }
        runCurrent()
        val r2 = async { rt.beginLease("lease-4", taskId = "t4") }
        runCurrent()
        r1.cancel()
        runCurrent()
        rt.serviceDestroyed(owner, oldRunId)
        assertTrue(rt.isLeaseActive("lease-4"))
        val newOwner = Any()
        rt.serviceReady(newOwner, rt.runId)
        runCurrent()
        assertEquals("lease-4", r2.await())
        assertFalse(rt.isLeaseActive("lease-3"))
        assertTrue(rt.isLeaseActive("lease-4"))
        rt.finishLease("lease-4")
        assertFalse(rt.status.value.active)
      }
    } finally {
      rt.finish()
      rt.scope.cancel()
      Dispatchers.resetMain()
    }
  }

  @Test
  fun twoConversationsRunInParallelAndStoppingOneLeavesOtherRunning() {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val pool = Executors.newCachedThreadPool()
    val latches = ConcurrentHashMap<String, CountDownLatch>()
    val started = ConcurrentHashMap<String, CountDownLatch>()
    val count = AtomicInteger(0)
    server.executor = pool
    server.createContext("/v1/chat/completions") { exchange ->
      val body = exchange.requestBody.bufferedReader().readText()
      val tag = if (body.contains("PROMPT_ONE")) "ONE" else "TWO"
      count.incrementAndGet()
      val release = latches.computeIfAbsent(tag) { CountDownLatch(1) }
      started.computeIfAbsent(tag) { CountDownLatch(1) }.countDown()
      exchange.responseHeaders.add("Content-Type", "text/event-stream")
      exchange.sendResponseHeaders(200, 0)
      try {
        exchange.responseBody.write(
          "data: {\"choices\":[{\"delta\":{\"content\":\"FIRST_$tag \"}}]}\n\n".toByteArray()
        )
        exchange.responseBody.flush()
        release.await(20, TimeUnit.SECONDS)
        exchange.responseBody.write(
          "data: {\"choices\":[{\"delta\":{\"content\":\"FINAL_$tag\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".toByteArray()
        )
        exchange.responseBody.flush()
      } catch (_: Exception) {
      } finally {
        runCatching { exchange.close() }
      }
    }
    server.start()
    try {
      launchAndProfile("http://127.0.0.1:${server.address.port}/v1")
      val model = app.engine

      // Start conversation 1.
      model.setDraft("PROMPT_ONE")
      model.submitTask()
      pump()
      service = Robolectric.buildService(TaskService::class.java).create()
      pump()
      await("会话1应开始并收到首段") {
        model.ui.value.events.any { it.kind == "assistant" && it.detail.contains("FIRST_ONE") }
      }
      val task1 = requireNotNull(model.ui.value.task)
      assertTrue(model.ui.value.isTaskRunning(task1.id))

      // Open a brand new conversation and start conversation 2 in parallel!
      model.newConversation()
      await("新会话应就绪") { !model.ui.value.projectLoading && model.ui.value.task == null && model.ui.value.freshConversation }
      model.setDraft("PROMPT_TWO")
      model.submitTask()
      pump()
      await("会话2应与会话1并行开始并收到首段") {
        model.ui.value.events.any { it.kind == "assistant" && it.detail.contains("FIRST_TWO") }
      }
      val task2 = requireNotNull(model.ui.value.task)
      assertNotEquals(task1.id, task2.id)
      assertEquals(setOf(task1.id, task2.id), model.ui.value.activeRunningIds)
      assertEquals(2, app.runtime.status.value.activeRunCount)
      assertEquals(2, count.get())

      // Switch back to conversation 1 and stop ONLY conversation 1.
      model.openTask(task1)
      await("切回会话1") { model.ui.value.task?.id == task1.id && !model.ui.value.projectLoading }
      model.cancelTask()
      await("仅会话1应停止，会话2保持运行") {
        !model.ui.value.isTaskRunning(task1.id) &&
          model.ui.value.task?.state == "CANCELLED" &&
          model.ui.value.isTaskRunning(task2.id) &&
          app.runtime.status.value.active
      }

      // Switch to conversation 2 and let it complete.
      model.openTask(task2)
      await("切回会话2") { model.ui.value.task?.id == task2.id && !model.ui.value.projectLoading }
      latches.computeIfAbsent("TWO") { CountDownLatch(1) }.countDown()
      await("会话2应顺利完成并释放服务") {
        !app.runtime.status.value.active &&
          model.ui.value.activeRunningIds.isEmpty() &&
          model.ui.value.task?.state == "COMPLETED"
      }
      assertTrue(model.ui.value.events.any { it.kind == "assistant" && it.detail.contains("FINAL_TWO") })
    } finally {
      latches.values.forEach { it.countDown() }
      server.stop(0)
      pool.shutdownNow()
    }
  }

  @Test
  fun composerAllowsSendingDuringAnotherRunAndTopBarSwitchesBetweenRunningSessions() {
    val project = Rows.Project().apply { id = "p1"; name = "工作区" }
    val t1 = Rows.Task().apply { id = "run-1"; projectId = "p1"; prompt = "分析登录模块"; state = "RUNNING" }
    val t2 = Rows.Task().apply { id = "run-2"; projectId = "p1"; prompt = "重构缓存层"; state = "RUNNING" }
    val t3 = Rows.Task().apply { id = "idle-3"; projectId = "p1"; prompt = "新任务"; state = "COMPLETED" }
    var sent = 0
    var picked = ""

    val actions =
      ThreadActions(
        newConversation = {},
        openTask = {},
        setDraft = {},
        toggleReference = {},
        selectProfile = {},
        submitTask = { sent++ },
        cancelTask = {},
        reviewPatch = {},
        compactContext = {},
        deleteConversation = {},
        setReferences = {},
      )

    val state =
      WorkbenchUi(
        projects = listOf(project),
        project = project,
        task = t3,
        tasks = listOf(t1, t2, t3),
        recentTasks = listOf(t1, t2, t3),
        draft = "并行启动第三条对话",
      ).withRunState(runningIds = linkedSetOf("run-1", "run-2"))

    val runtime =
      RuntimeStatus(
        active = true,
        phase = "运行中",
        activeRunCount = 2,
        runs = mapOf(
          "run-1" to TaskRunStatus("l1", "run-1", "运行中", 0L, null, 1_000L),
          "run-2" to TaskRunStatus("l2", "run-2", "等待重试 1/3", 99_999L, null, 2_000L),
        ),
      )

    ui.setContent {
      MaterialTheme {
        androidx.compose.foundation.layout.Column {
          WorkbenchTopBar(
            s = state,
            runtime = runtime,
            wide = false,
            library = false,
            history = false,
            onMenu = {},
            onBack = {},
            onRunning = {},
            onSelectRunningTask = { picked = it },
          )
          ThreadView(s = state, actions = actions, onManageConnections = {}, runtime = runtime)
        }
      }
    }

    // Composer has no blocking warning and Send is enabled even with 2 running sessions.
    ui.onNodeWithTag("other-session-running").assertDoesNotExist()
    ui.onNodeWithContentDescription("发送").assertIsEnabled().performClick()
    ui.runOnIdle { assertEquals(1, sent) }

    // Top bar pill shows count and opens a clean running-session switcher menu.
    ui.onNodeWithTag("return-to-run").assertIsDisplayed().assertTextContains("运行中 · 2").performClick()
    ui.onNodeWithTag("running-tasks-menu").assertExists()
    ui.onNodeWithTag("running-task-item-run-2").performClick()
    ui.runOnIdle { assertEquals("run-2", picked) }
  }
}
