package dev.andcode.workbench

import dev.andcode.core.ContextBudget
import dev.andcode.core.StepUsage
import dev.andcode.workbench.data.Rows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test

class ParallelConversationsUnitTest {
  @Test
  fun overlayStatusShowsParallelCountAndStopAllLabelWithoutLeakingDetails() {
    val base = 2_000_000L
    val multi =
      overlayStatus(
        RuntimeStatus(
          active = true,
          phase = "正在请求 https://secret.internal/v1",
          startedElapsedMs = base,
          activeRunCount = 2,
          retryingCount = 1,
        ),
        base + 42_000L,
        base + 42_000L,
      )
    assertEquals(OverlayMode.RUNNING, multi.mode)
    assertEquals("2 个任务", multi.title)
    assertEquals("其中 1 个待重试", multi.detail)
    assertEquals("0:42", multi.elapsed)
    assertEquals("全部停止", multi.stopLabel)
    assertFalse(multi.title.contains("secret"))
    assertFalse(multi.detail.contains("secret"))

    val queuedApproval =
      overlayStatus(
        RuntimeStatus(
          active = true,
          phase = "等待命令审批",
          startedElapsedMs = base,
          approval = CommandApproval("a1", "rm -rf /secret", "/private", 1, 10, 0, taskId = "t1", taskLabel = "私密会话"),
          activeRunCount = 2,
          pendingApprovals = 2,
        ),
        base + 15_000L,
        base + 15_000L,
      )
    assertEquals(OverlayMode.REVIEW, queuedApproval.mode)
    assertEquals("等待审批", queuedApproval.title)
    assertEquals("回到会话确认 2 项命令", queuedApproval.detail)
    assertEquals("全部停止", queuedApproval.stopLabel)
    assertFalse(queuedApproval.detail.contains("私密"))
    assertFalse(queuedApproval.detail.contains("secret"))
  }

  @Test
  fun replyStreamsClearTaskPreservesOtherRunningTasks() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    try {
      val streams = ReplyStreams(scope, intervalMillis = 10L)
      streams.open("task-a", "evt-a")
      streams.open("task-b", "evt-b")
      streams.offer("task-a", "evt-a", "hello a")
      streams.offer("task-b", "evt-b", "hello b")
      streams.offerUsage("task-a", "evt-a", StepUsage(tokens = 100, estimated = true, phase = StepUsage.Phase.TEXT))
      streams.offerUsage("task-b", "evt-b", StepUsage(tokens = 250, estimated = true, phase = StepUsage.Phase.THINK))

      streams.clearTask("task-a")
      assertNull(streams.latest("evt-a"))
      assertNull(streams.latestUsage("task-a", "evt-a"))
      assertEquals("hello b", streams.latest("evt-b"))
      assertEquals(250, streams.latestUsage("task-b", "evt-b")?.tokens)
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun workbenchUiProjectsPerConversationRunStateAcrossSwitches() {
    val taskA = Rows.Task().apply { id = "t-a"; projectId = "p1"; state = "RUNNING" }
    val taskB = Rows.Task().apply { id = "t-b"; projectId = "p2"; state = "RUNNING" }
    val taskC = Rows.Task().apply { id = "t-c"; projectId = "p1"; state = "COMPLETED" }
    val budgetA = ContextBudget(10_000, 9_500, 8_000)
    val budgetB = ContextBudget(20_000, 19_000, 15_000)

    val onA =
      WorkbenchUi(task = taskA).withRunState(
        runningIds = linkedSetOf("t-a", "t-b"),
        runningProjects = mapOf("t-a" to "p1", "t-b" to "p2"),
        queuedMessageCounts = mapOf("t-a" to 2, "t-b" to 0),
        queuedInputOpenIds = setOf("t-a", "t-b"),
        liveContextBudgets = mapOf("t-a" to budgetA, "t-b" to budgetB),
      )
    assertTrue(onA.currentTaskRunning)
    assertEquals(setOf("t-b"), onA.otherRunningIds)
    assertEquals("t-a", onA.runningId)
    assertEquals(2, onA.currentQueuedMessageCount)
    assertEquals(budgetA, onA.currentLastContextBudget)
    assertFalse(onA.canDelete(taskA))
    assertFalse(onA.canDelete(taskB))
    assertTrue(onA.canDelete(taskC))
    val launchingC = onA.withRunState(launchingKeys = setOf(launchKeyToken("p1", "t-c")))
    assertFalse(launchingC.canDelete(taskC))
    assertTrue(onA.hasRunningTaskInProject("p1"))
    assertTrue(onA.hasRunningTaskInProject("p2"))
    assertFalse(onA.hasRunningTaskInProject("p3"))

    val onB = onA.copy(task = taskB).projectVisibleRunState()
    assertTrue(onB.currentTaskRunning)
    assertEquals("t-b", onB.runningId)
    assertEquals(0, onB.currentQueuedMessageCount)
    assertEquals(budgetB, onB.currentLastContextBudget)

    val onC = onB.copy(task = taskC).projectVisibleRunState()
    assertFalse(onC.currentTaskRunning)
    assertTrue(onC.anotherTaskRunning)
    assertEquals(setOf("t-a", "t-b"), onC.otherRunningIds)
    assertNull(onC.currentLastContextBudget)

    val afterAFinished =
      onC.withRunState(
        runningIds = linkedSetOf("t-b"),
        runningProjects = mapOf("t-b" to "p2"),
        queuedMessageCounts = mapOf("t-b" to 0),
        queuedInputOpenIds = setOf("t-b"),
        liveContextBudgets = mapOf("t-b" to budgetB),
      )
    assertEquals("t-b", afterAFinished.runningId)
    assertFalse(afterAFinished.isTaskRunning("t-a"))
    assertTrue(afterAFinished.isTaskRunning("t-b"))
    assertFalse(afterAFinished.hasRunningTaskInProject("p1"))
    assertTrue(afterAFinished.hasRunningTaskInProject("p2"))
  }
}
