package dev.andcode.workbench

import dev.andcode.core.GoalPlan
import dev.andcode.core.GoalStep
import dev.andcode.core.ImageReference
import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class TurnWorkTest {
  private fun event(key: String, type: String, text: String = "", phase: String = "COMPLETED") =
    Rows.Event().apply { id = key; taskId = "chat"; kind = type; detail = text; status = phase }

  private val initial = listOf(GoalStep("核对样本", "in_progress"), GoalStep("复算均值"))
  private val later = listOf(GoalStep("核对样本", "completed", "已校验 28 行"), GoalStep("复算均值", "in_progress"))
  private fun plan(id: String, steps: List<GoalStep>) =
    event(id, "update_plan", """{"status":"SAVED","steps":${GoalPlan.json(steps)}}""")
  private fun work(events: List<Rows.Event>, pin: Boolean = true) =
    threadWork(transcript(events, "COMPLETED"), "chat", pin)

  @Test fun snapshotsBelongToOneTurnAndNeverReplaceTargets() {
    val records = listOf(event("q1", "user"), plan("p1", initial), event("read", "read_file"),
      plan("p2", later), event("a", "assistant", "结论"))
    val first = work(records)
    assertEquals(later, first.pinned)
    assertFalse(first.items.any { it is TranscriptItem.Plan })
    val next = work(records + event("q2", "user"))
    assertEquals("q2", next.turnId)
    assertTrue(next.pinned.isEmpty())
    assertEquals(TranscriptItem.Plan("q1", later), next.items[1])
    assertEquals(1, next.items.count { it is TranscriptItem.Plan })
    val withGoal = work(records, false)
    assertTrue(withGoal.pinned.isEmpty())
    assertEquals(TranscriptItem.Plan("q1", later), withGoal.items[1])
    assertEquals(initial, work(records.take(2)).pinned)
    assertTrue(work(records.take(1)).pinned.isEmpty())
  }

  @Test fun ignoresSpoofedCorruptAndFailedPlansEvenIfTheyComeLast() {
    val unrelated = listOf(
      event("broken", "update_plan", "{"),
      plan("fail", initial).apply { status = "FAILED" },
      plan("other", initial).apply { taskId = "other" },
      plan("read", initial).apply { kind = "read_file" },
      plan("goal", initial).apply { kind = "update_goal_plan" },
      plan("bad", listOf(GoalStep("复核", "completed"))),
    )
    assertTrue(work(listOf(event("q", "user")) + unrelated).pinned.isEmpty())
    assertEquals(later, work(listOf(event("q", "user"), plan("plan", later)) + unrelated).pinned)
    assertTrue(work(unrelated).pinned.isEmpty())
  }

  @Test fun completionRequiresEvidenceAndAnEndedTurnIsNotLive() {
    assertEquals("正在做 · 复算均值", planFocus(later, true, "RUNNING").text)
    assertEquals("已停止 · 复算均值", planFocus(later, false, "CANCELLED").text)
    assertEquals("已中断 · 复算均值", planFocus(later, false, "INTERRUPTED").text)
    assertEquals(PlanFocus("失败", later.last()), planFocus(later, false, "FAILED"))
    assertEquals("待继续 · 复算均值", planFocus(later, false, "COMPLETED").text)
    assertEquals("等待审查", planFocus(later, false, "WAITING_APPROVAL").text)
    assertEquals(PlanFocus("下一步", initial.last()), planFocus(initial.takeLast(1), true, "RUNNING"))
    assertEquals("受阻 · 复核", planFocus(listOf(GoalStep("复核", "blocked", "缺少记录")), false, "COMPLETED").text)
    assertEquals("计划已完成", planFocus(later.take(1), false, "COMPLETED").text)
  }

  @Test fun filesAndChangesFollowTheAnswerWithoutDuplicatingMediaOrUserAttachments() {
    val saved = ImageReference.newPhoto("png")
    val input = ImageReference.newPhoto("png")
    val prep = listOf(
      event("q", "user"),
      event("input", EventMedia.KIND, EventMedia(listOf(input)).encode()).apply { title = "q" },
      event("job", "command_job"),
      event("file", EventMedia.KIND, EventMedia(listOf(saved), paths = listOf("灯下.png")).encode()).apply { title = "job" },
      event("patch", "patch").apply { patchId = "exact" },
    )
    val live = work(prep + event("a", "assistant", "回复", "RUNNING"))
    assertEquals(saved, live.items.filterIsInstance<TranscriptItem.Activity>().single().media.single().source)
    val done = work(prep + event("a", "assistant", "[查看](灯下.png)") + event("next", "user"))
    val result = done.items.filterIsInstance<TranscriptItem.Results>().single()
    assertEquals("q", result.turn)
    assertTrue(result.changes.isEmpty())
    assertEquals(saved, result.media.single().source)
    assertEquals("灯下.png", result.media.single().name)
    assertEquals(input, (done.items.first() as TranscriptItem.User).media!!.keys.single())
    assertTrue(done.items.filterIsInstance<TranscriptItem.Activity>().single().media.isEmpty())
    assertEquals(result, done.items[done.items.lastIndex - 1])
    assertEquals(setOf("灯下.png"), done.items.filterIsInstance<TranscriptItem.Reply>().single().shownMedia)
    assertTrue(live.items.none { it is TranscriptItem.Review })
    assertTrue(done.items.none { it is TranscriptItem.Review })
  }

  @Test fun commandIconsStayInActivityButGeneratedImagesRemainVisible() {
    val icon = ImageReference.newPhoto("png")
    val generated = ImageReference.newPhoto("png")
    fun attach(id: String, photo: String, path: String) =
      event("file-$id", EventMedia.KIND, EventMedia(listOf(photo), paths = listOf(path)).encode()).apply { title = id }
    val input = listOf(event("q", "user"), event("job", "command_job"), attach("job", icon, "res/icon.png"))
    val ordinary = work(input + event("a", "assistant", "编译成功"))
    assertTrue(ordinary.items.none { it is TranscriptItem.Results })
    assertTrue(ordinary.items.filterIsInstance<TranscriptItem.Activity>().single().media.single().commandImage)
    val mixed = work(input + event("gen", "generate_image") + attach("gen", generated, "gen.png") +
      event("a", "assistant", "```\n![代码示例](res/icon.png)\n```"))
    assertEquals(icon, mixed.items.filterIsInstance<TranscriptItem.Activity>().single().media.single().source)
    assertEquals(generated, mixed.items.filterIsInstance<TranscriptItem.Results>().single().media.single().source)
  }

  @Test fun bulkFilePatchesStayOutOfChatStreamInAllTurnStates() {
    val patches = (1..89).map { n ->
      event("p$n", "patch").apply { patchId = "patch-$n" }
    }
    val running = threadWork(
      transcript(listOf(event("q1", "user", "批量重构")) + patches, "RUNNING"),
      "chat",
      pinCurrent = true,
      live = true,
    )
    assertEquals(1, running.items.size)
    assertTrue(running.items.single() is TranscriptItem.User)
    assertTrue(running.items.none { it is TranscriptItem.Review || it is TranscriptItem.Results })

    val finished = work(listOf(event("q1", "user", "批量重构")) + patches + event("a1", "assistant", "已完成"))
    assertEquals(2, finished.items.size)
    assertTrue(finished.items.none { it is TranscriptItem.Review || it is TranscriptItem.Results })
    val turns = buildThreadTurns(finished.items, emptySet())
    assertEquals(1, turns.size)
    assertEquals(1, turns.single().reversedIndex)
  }
}
