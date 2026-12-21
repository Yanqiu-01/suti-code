package dev.andcode.workbench

import dev.andcode.core.Message
import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class PatchStatePromptTest {
 private fun patch(id: String, taskId: String, path: String, status: String) =
  Rows.Patch().apply {
   this.id = id
   this.taskId = taskId
   this.path = path
   this.status = status
  }

 @Test fun oldSessionAppliedPatchesAreOmittedFromNewTurns() {
  val approvals = listOf(
   patch("old-1", "other-task", "src/A.kt", "APPLIED"),
   patch("old-2", "other-task", "src/B.kt", "REJECTED"),
  )
  assertEquals("", formatRelevantPatchState(approvals, "current-task", emptyList()))
 }

 @Test fun pendingAndNewlyChangedCurrentTaskPatchesAreIncludedOnce() {
  val pPending = patch("p-1", "other-task", "src/Pending.kt", "PENDING")
  val pApplied = patch("p-2", "current-task", "src/Done.kt", "APPLIED")

  val turn1 = formatRelevantPatchState(listOf(pPending, pApplied), "current-task", emptyList())
  assertTrue(turn1.contains("p-1 · src/Pending.kt · PENDING"))
  assertTrue(turn1.contains("p-2 · src/Done.kt · APPLIED"))

  // Next turn: p-1 is now applied (other task), p-2 already reported as APPLIED -> nothing redundant injected.
  val history = listOf(Message("user", "第一轮$turn1"))
  val turn2 = formatRelevantPatchState(
   listOf(patch("p-1", "other-task", "src/Pending.kt", "APPLIED"), pApplied),
   "current-task",
   history,
  )
  assertEquals("", turn2)

  // External manual revert changes p-2 status -> reported again with new status.
  val turn3 = formatRelevantPatchState(
   listOf(patch("p-2", "current-task", "src/Done.kt", "REVERTED")),
   "current-task",
   history,
  )
  assertTrue(turn3.contains("p-2 · src/Done.kt · REVERTED"))
 }
}
