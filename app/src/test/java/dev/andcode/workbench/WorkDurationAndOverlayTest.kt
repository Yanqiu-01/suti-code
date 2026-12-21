package dev.andcode.workbench

import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class WorkDurationAndOverlayTest {
  private fun event(
    id: String,
    kind: String,
    detail: String = "",
    status: String = "COMPLETED",
    created: Long = 0L,
    title: String = "$kind · item",
  ) =
    Rows.Event().apply {
      this.id = id
      this.kind = kind
      this.title = title
      this.detail = detail
      this.status = status
      this.created = created
    }

  @Test
  fun formatWorkDurationUsesConciseChineseUnits() {
    assertEquals("0秒", formatWorkDuration(0L))
    assertEquals("18秒", formatWorkDuration(18_400L))
    assertEquals("1分", formatWorkDuration(60_000L))
    assertEquals("1分24秒", formatWorkDuration(84_000L))
    assertEquals("1小时", formatWorkDuration(3_600_000L))
    assertEquals("1小时5分", formatWorkDuration(3_900_000L))
  }

  @Test
  fun formatClockDurationUsesTabularClockFormat() {
    assertEquals("0:09", formatClockDuration(9_000L))
    assertEquals("1:24", formatClockDuration(84_000L))
    assertEquals("1:05:03", formatClockDuration(3_903_000L))
  }

  @Test
  fun steerMessageDoesNotMarkRunningSubagentsAsInterrupted() {
    val rows =
      listOf(
        event("u1", "user", "分析模块", created = 1_000L),
        event("s1", "subagent", "分析中", status = "RUNNING", created = 2_000L, title = "子智能体 · 模块A"),
        event("s2", "subagent", "等待中", status = "QUEUED", created = 2_100L, title = "子智能体 · 模块B"),
        event("s3", "subagent", "已完成", status = "COMPLETED", created = 2_200L, title = "子智能体 · 模块C"),
        event("u2", "user", "你子组卡了吗？", created = 8_000L),
      )

    val liveView = transcript(rows, "RUNNING")
    val liveGroup = liveView.filterIsInstance<TranscriptItem.Activity>().single()
    assertTrue(liveGroup.closed)
    assertTrue(liveGroup.taskRunning)
    assertEquals("RUNNING", liveGroup.effectiveStatus(rows[1]))
    assertEquals("QUEUED", liveGroup.effectiveStatus(rows[2]))
    assertEquals(0, liveGroup.stopped)
    assertEquals(2, liveGroup.liveSubagents)
    assertEquals("子智能体 1/3", liveGroup.summary)

    val stoppedView = transcript(rows, "CANCELLED")
    val stoppedGroup = stoppedView.filterIsInstance<TranscriptItem.Activity>().single()
    assertFalse(stoppedGroup.taskRunning)
    assertEquals("INTERRUPTED", stoppedGroup.effectiveStatus(rows[1]))
    assertEquals("INTERRUPTED", stoppedGroup.effectiveStatus(rows[2]))
    assertEquals(2, stoppedGroup.stopped)
  }

  @Test
  fun computeTurnDurationsTargetsActivityOrReplyOncePerTurn() {
    val rows =
      listOf(
        event("u1", "user", "查代码", created = 10_000L),
        event("t1", "read_file", "code", created = 14_000L),
        event("a1", "assistant", "看完了", created = 25_000L),
        event("u2", "user", "纯问答", created = 40_000L),
        event("a2", "assistant", "回答完毕", created = 52_000L),
      )
    val items = transcript(rows, "COMPLETED")
    val targets =
      computeTurnDurations(
        items = items,
        savedDurations = mapOf("u1" to 19_000L, "u2" to 12_500L),
        liveTurnId = null,
      )
    val actKey = items.filterIsInstance<TranscriptItem.Activity>().single().key
    assertEquals(19_000L, targets.activityDurations[actKey])
    assertNull(targets.replyDurations["a1"])
    assertEquals(12_500L, targets.replyDurations["a2"])
  }

  @Test
  fun steerTurnAssignsTotalDurationToSteeredConclusionOnly() {
    // Steer appends u2 during the same run; WorkbenchModel records the total elapsed under u2.
    val rows =
      listOf(
        event("u1", "user", "分析模块", created = 10_000L),
        event("s1", "subagent", "分析中", status = "COMPLETED", created = 12_000L, title = "子智能体 · 模块A"),
        event("u2", "user", "补看下边界情况", created = 20_000L),
        event("r1", "read_file", "edge.kt", created = 24_000L),
        event("a1", "assistant", "已补充检查", created = 38_000L),
      )
    val items = transcript(rows, "COMPLETED")
    val targets =
      computeTurnDurations(
        items = items,
        savedDurations = mapOf("u2" to 28_000L),
        liveTurnId = null,
      )
    assertNull(targets.activityDurations["activity:s1"])
    assertEquals(28_000L, targets.activityDurations["activity:r1"])
    assertNull(targets.replyDurations["a1"])

    // Steer with direct final reply (no extra tools after steer) shows duration on the reply.
    val directRows =
      listOf(
        event("u1", "user", "分析模块", created = 10_000L),
        event("s1", "subagent", "分析完成", status = "COMPLETED", created = 12_000L, title = "子智能体 · 模块A"),
        event("u2", "user", "直接给结论吧", created = 20_000L),
        event("a1", "assistant", "结论如下", created = 26_000L),
      )
    val directItems = transcript(directRows, "COMPLETED")
    val directTargets =
      computeTurnDurations(
        items = directItems,
        savedDurations = mapOf("u2" to 16_000L),
        liveTurnId = null,
      )
    assertNull(directTargets.activityDurations["activity:s1"])
    assertEquals(16_000L, directTargets.replyDurations["a1"])
  }

  @Test
  fun overlayStatusUsesAllowlistAndNeverLeaksPhaseDetails() {
    val base = 2_000_000L
    val customPhase =
      overlayStatus(
        RuntimeStatus(active = true, phase = "正在请求 https://private.corp.internal/v1", startedElapsedMs = base),
        base + 5_000L,
        base + 5_000L,
      )
    assertEquals(OverlayMode.RUNNING, customPhase.mode)
    assertEquals("工作中", customPhase.title)
    assertEquals("", customPhase.detail)
    assertFalse(customPhase.title.contains("private"))
    assertFalse(customPhase.detail.contains("private"))
  }

  @Test
  fun overlayStatusShowsConcisePhaseAndTabularElapsedTime() {
    val base = 1_000_000L
    val running = overlayStatus(RuntimeStatus(active = true, phase = "运行中", startedElapsedMs = base), base + 900_000L, base + 84_000L)
    assertEquals(OverlayMode.RUNNING, running.mode)
    assertEquals("工作中", running.title)
    assertEquals("1:24", running.elapsed)

    val retry =
      overlayStatus(
        RuntimeStatus(active = true, phase = "等待重试 2/4", retryAt = base + 5_000L, startedElapsedMs = base - 10_000L),
        base + 1_200L, base + 1_200L,
      )
    assertEquals(OverlayMode.RETRY, retry.mode)
    assertEquals("待重试", retry.title)
    assertEquals("4 秒后自动重试", retry.detail)
    assertEquals("0:11", retry.elapsed)

    val review =
      overlayStatus(
        RuntimeStatus(
          active = true,
          phase = "等待命令审批",
          startedElapsedMs = base,
          approval = CommandApproval("id", "secret-cmd", "/secret/dir", 1, 10, 0),
        ),
        base - 1_000L, base + 30_000L,
      )
    assertEquals(OverlayMode.REVIEW, review.mode)
    assertEquals("等待审批", review.title)
    assertFalse(review.detail.contains("secret"))
    assertEquals("0:30", review.elapsed)
  }
}
