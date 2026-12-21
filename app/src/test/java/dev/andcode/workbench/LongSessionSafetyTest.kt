package dev.andcode.workbench

import dev.andcode.core.Message
import dev.andcode.workbench.data.Rows
import dev.andcode.workbench.data.Store
import org.junit.Assert.*
import org.junit.Test

class LongSessionSafetyTest {
  private fun summary(id: String, taskId: String, path: String, status: String, created: Long = 1L) =
    Store.PatchSummary().apply {
      this.id = id
      this.projectId = "p1"
      this.taskId = taskId
      this.path = path
      this.status = status
      this.created = created
    }

  private fun full(id: String, taskId: String, path: String, status: String, created: Long = 1L) =
    Rows.Patch().apply {
      this.id = id
      this.projectId = "p1"
      this.taskId = taskId
      this.path = path
      this.status = status
      this.created = created
      this.before = "a".repeat(8192)
      this.after = "b".repeat(8192)
    }

  @Test fun patchSummaryPromptMatchesFullPatchPromptExactly() {
    val fullList = listOf(
      full("p-1", "other", "src/Pending.kt", "PENDING", 10L),
      full("p-2", "current", "src/Done.kt", "APPLIED", 20L),
      full("p-3", "other", "src/Old.kt", "APPLIED", 5L),
    )
    val summaryList = listOf(
      summary("p-1", "other", "src/Pending.kt", "PENDING", 10L),
      summary("p-2", "current", "src/Done.kt", "APPLIED", 20L),
      summary("p-3", "other", "src/Old.kt", "APPLIED", 5L),
    )
    val fromFull = formatRelevantPatchState(fullList, "current", emptyList())
    val fromSummary = formatRelevantPatchSummaryState(summaryList, "current", emptyList())
    assertEquals(fromFull, fromSummary)
    assertTrue(fromSummary.contains("p-1 · src/Pending.kt · PENDING（其他会话，仅提示）"))
    assertTrue(fromSummary.contains("p-2 · src/Done.kt · APPLIED"))
    assertFalse(fromSummary.contains("p-3"))

    val history = listOf(Message("user", "上轮$fromSummary"))
    assertEquals(
      "",
      formatRelevantPatchSummaryState(
        listOf(summary("p-1", "other", "src/Pending.kt", "APPLIED", 10L), summary("p-2", "current", "src/Done.kt", "APPLIED", 20L)),
        "current",
        history,
      ),
    )
    assertTrue(
      formatRelevantPatchSummaryState(
        listOf(summary("p-2", "current", "src/Done.kt", "REVERTED", 20L)),
        "current",
        history,
      ).contains("p-2 · src/Done.kt · REVERTED"),
    )
  }
}
