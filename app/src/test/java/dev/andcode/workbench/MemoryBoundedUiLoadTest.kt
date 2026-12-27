package dev.andcode.workbench

import dev.andcode.workbench.data.Rows
import dev.andcode.workbench.data.Store
import dev.andcode.workbench.data.UI_INLINE_EVENT_BYTES
import dev.andcode.workbench.data.lightweightEventFromHeader
import dev.andcode.workbench.data.lightweightPatchFromMeta
import dev.andcode.workbench.data.needsEagerEventDetail
import dev.andcode.workbench.data.needsEagerPatchBody
import org.junit.Assert.*
import org.junit.Test

class MemoryBoundedUiLoadTest {
  @Test
  fun historicalPatchesUseLightweightMetaWhilePendingKeepsFullBody() {
    assertTrue(needsEagerPatchBody("PENDING"))
    assertTrue(needsEagerPatchBody("APPLYING"))
    assertTrue(needsEagerPatchBody("UNDOING"))
    assertFalse(needsEagerPatchBody("APPLIED"))
    assertFalse(needsEagerPatchBody("REJECTED"))
    assertFalse(needsEagerPatchBody("UNDONE"))

    val metas =
      (1..400).map { i ->
        Store.PatchMeta().apply {
          id = "p-$i"
          projectId = "proj-1"
          taskId = "task-1"
          path = "src/File$i.kt"
          baseHash = "hash-$i"
          status = "APPLIED"
          created = i.toLong()
          beforeBytes = 256_000
          afterBytes = 256_000
          undoBytes = 256_000
        }
      }
    val patches = metas.map(::lightweightPatchFromMeta)
    assertEquals(400, patches.size)
    assertTrue(patches.all { !it.bodyLoaded && it.before == null && it.after.isEmpty() && it.undoContent == null })

    val groups = patchFileGroups(patches)
    assertEquals(400, groups.size)
    assertTrue(groups.all { !it.bodiesLoaded })
  }

  @Test
  fun largeCompletedToolEventsStayLightweightWhileInteractiveMessagesStayEager() {
    assertTrue(needsEagerEventDetail("user", "COMPLETED", 64_000))
    assertTrue(needsEagerEventDetail("assistant", "COMPLETED", 64_000))
    assertTrue(needsEagerEventDetail("assistant_step", "COMPLETED", 16_000))
    assertTrue(needsEagerEventDetail("update_plan", "COMPLETED", 16_000))
    assertTrue(needsEagerEventDetail("command_job", "FAILED", 32_000))
    assertTrue(needsEagerEventDetail("command_job", "RUNNING", 32_000))
    assertTrue(needsEagerEventDetail("command_job", "COMPLETED", UI_INLINE_EVENT_BYTES))
    assertTrue(needsEagerEventDetail("read_file", "RUNNING", 120_000))
    assertTrue(needsEagerEventDetail("read_file", "COMPLETED", UI_INLINE_EVENT_BYTES))

    assertFalse(needsEagerEventDetail("command_job", "COMPLETED", UI_INLINE_EVENT_BYTES + 1))
    assertFalse(needsEagerEventDetail("read_file", "COMPLETED", UI_INLINE_EVENT_BYTES + 1))
    assertFalse(needsEagerEventDetail("grep", "COMPLETED", 64_000))
    assertFalse(needsEagerEventDetail("subagent", "COMPLETED", 64_000))
    assertFalse(needsEagerEventDetail("propose_patches", "COMPLETED", 64_000))

    val header =
      Store.EventHead().apply {
        event =
          Rows.Event().apply {
            id = "e-big"
            taskId = "t1"
            kind = "read_file"
            title = "读取文件 · src/Big.kt"
            detail = "should-be-cleared"
            status = "COMPLETED"
          }
        detailBytes = 128_000
      }
    val light = lightweightEventFromHeader(header)
    assertFalse(light.detailLoaded)
    assertEquals("", light.detail)
    assertEquals(128_000, light.detailBytes)
  }

  @Test
  fun collapsedReadFileStepsDoNotConcatenateUnloadedDetails() {
    val part1 =
      Rows.Event().apply {
        id = "r1"
        taskId = "t1"
        kind = "read_file"
        title = "读取文件 · app/Big.kt"
        detail = ""
        status = "COMPLETED"
        detailLoaded = false
        detailBytes = 80_000
      }
    val part2 =
      Rows.Event().apply {
        id = "r2"
        taskId = "t1"
        kind = "read_file"
        title = "读取文件 · app/Big.kt"
        detail = ""
        status = "COMPLETED"
        detailLoaded = false
        detailBytes = 90_000
      }
    val collapsed = collapsedToolSteps(listOf(part1, part2))
    assertEquals(1, collapsed.size)
    val merged = collapsed.single()
    assertFalse(merged.detailLoaded)
    assertEquals("", merged.detail)
    assertEquals(170_000, merged.detailBytes)
    assertEquals(listOf("r1", "r2"), merged.mergedIds)
  }

  @Test
  fun runCommandAndPairedCommandJobMergeIntoSingleStepAndCount() {
    val runCmd =
      Rows.Event().apply {
        id = "cmd-1"
        taskId = "t1"
        kind = "run_command"
        title = "执行检查"
        detail = ""
        status = "COMPLETED"
        detailLoaded = false
        detailBytes = 12_000
      }
    val localJob =
      Rows.Event().apply {
        id = "job-1"
        taskId = "t1"
        kind = "command_job"
        title = "手机本地命令"
        detail = ""
        status = "COMPLETED"
        detailLoaded = false
        detailBytes = 48_000
      }
    val readStep =
      Rows.Event().apply {
        id = "r-1"
        taskId = "t1"
        kind = "read_file"
        title = "读取文件 · a.kt"
        detail = "ok"
        status = "COMPLETED"
      }

    // Even when interleaved by another tool step, run_command + command_job merge into one step.
    val collapsed = collapsedToolSteps(listOf(runCmd, readStep, localJob))
    assertEquals(2, collapsed.size)
    assertEquals("cmd-1", collapsed[0].id)
    assertEquals("执行检查", collapsed[0].title)
    assertEquals("run_command", collapsed[0].kind)
    assertFalse(collapsed[0].detailLoaded)
    assertEquals(48_000, collapsed[0].detailBytes)
    assertEquals(listOf("job-1"), collapsed[0].mergedIds)
    assertEquals("r-1", collapsed[1].id)

    val failedJob =
      Rows.Event().apply {
        id = "job-2"
        taskId = "t1"
        kind = "command_job"
        title = "手机本地命令"
        detail = "{}\n{\"state\":\"FAILED\",\"exit_code\":1}"
        status = "FAILED"
        detailLoaded = true
      }
    val activity = TranscriptItem.Activity(listOf(runCmd, failedJob), closed = true)
    assertEquals(1, activity.count)
    assertEquals(1, activity.failed)
    assertEquals("执行 1 次", activity.summary)

    val liveRun =
      Rows.Event().apply {
        id = "cmd-live"
        taskId = "t1"
        kind = "run_command"
        title = "执行检查"
        status = "RUNNING"
      }
    val liveJob =
      Rows.Event().apply {
        id = "job-live"
        taskId = "t1"
        kind = "command_job"
        title = "手机本地命令"
        status = "RUNNING"
      }
    val liveActivity = TranscriptItem.Activity(listOf(liveRun, liveJob), closed = false)
    assertEquals(1, liveActivity.count)
    assertEquals("正在执行检查", liveActivity.summary)
  }

  @Test
  fun commandJobsMatchStableParentIdsAndPreferLiveOutput() {
    fun command(id: String, status: String, detail: String = "") =
      Rows.Event().apply { this.id=id; taskId="t1"; kind="run_command"; title="执行检查"; this.status=status; this.detail=detail }
    fun job(id: String, parent: String, status: String, detail: String) =
      Rows.Event().apply { this.id=id; taskId="t1"; kind="command_job"; title="手机本地命令"; patchId=parent; this.status=status; this.detail=detail }

    val failedWithoutJob = command("failed", "FAILED")
    val successful = command("successful", "COMPLETED", "stdout")
    val attached = job("job-success", "successful", "COMPLETED", "metadata\n{\"state\":\"COMPLETED\"}")
    val afterFailure = mergeCommandSteps(listOf(failedWithoutJob, successful, attached))
    assertEquals(2, afterFailure.size)
    assertEquals("failed", afterFailure[0].id)
    assertEquals("successful", afterFailure[1].id)
    assertEquals(attached.detail, afterFailure[1].detail)
    val orphan = job("orphan", "missing", "COMPLETED", "orphan receipt")
    assertEquals(listOf("successful", "orphan"), mergeCommandSteps(listOf(successful, orphan)).map { it.id })
    val duplicate = job("duplicate", "successful", "COMPLETED", "duplicate receipt")
    assertEquals(listOf(attached.detail, duplicate.detail), mergeCommandSteps(listOf(successful, attached, duplicate)).map { it.detail })
    val archived = job("archived", "successful", "COMPLETED", "").apply { detailLoaded=false; detailBytes=50000 }
    assertEquals(listOf("archived"), mergeCommandSteps(listOf(successful, archived)).single().mergedIds)

    val first = command("first", "COMPLETED", "first stdout")
    val second = command("second", "COMPLETED", "second stdout")
    val reordered = mergeCommandSteps(listOf(first, second, job("job-second", "second", "COMPLETED", "m2\nreceipt2"), job("job-first", "first", "COMPLETED", "m1\nreceipt1")))
    assertEquals(listOf("first", "second"), reordered.map { it.id })
    assertEquals("m1\nreceipt1", reordered[0].detail)
    assertEquals("m2\nreceipt2", reordered[1].detail)

    val live = command("live", "RUNNING", "实时 stdout")
    val runningJob = job("job-live", "live", "RUNNING", "metadata JSON")
    assertEquals("实时 stdout", mergeCommandSteps(listOf(live, runningJob)).single().detail)
  }
}
