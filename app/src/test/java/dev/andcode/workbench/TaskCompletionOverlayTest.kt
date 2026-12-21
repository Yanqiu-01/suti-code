package dev.andcode.workbench

import dev.andcode.core.TaskState
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskCompletionOverlayTest {
  @Test
  fun completionOverlayStatusFormatsTerminalOutcomesWithoutLeakingDetails() {
    val done = completionOverlayStatus(TaskState.COMPLETED, 84_000L)
    assertEquals(OverlayMode.TERMINAL, done.mode)
    assertEquals("已完成", done.title)
    assertEquals("", done.detail)
    assertEquals("1:24", done.elapsed)

    val stopped = completionOverlayStatus(TaskState.CANCELLED, 9_000L)
    assertEquals(OverlayMode.TERMINAL, stopped.mode)
    assertEquals("已停止", stopped.title)
    assertEquals("0:09", stopped.elapsed)

    val failed = completionOverlayStatus(TaskState.FAILED, -500L)
    assertEquals(OverlayMode.TERMINAL, failed.mode)
    assertEquals("任务失败", failed.title)
    assertEquals("0:00", failed.elapsed)

    val waiting = completionOverlayStatus(TaskState.WAITING_APPROVAL, 12_000L)
    assertEquals(OverlayMode.TERMINAL, waiting.mode)
    assertEquals("等候指令", waiting.title)
    assertEquals("0:12", waiting.elapsed)

    val interrupted = completionOverlayStatus(TaskState.INTERRUPTED, 3_600_000L)
    assertEquals(OverlayMode.TERMINAL, interrupted.mode)
    assertEquals("已结束", interrupted.title)
    assertEquals("1:00:00", interrupted.elapsed)
  }
}
