package dev.andcode.workbench

import dev.andcode.core.*
import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class CompactionAndRoutingUiTest {

  private fun event(
    id: String,
    kind: String,
    status: String = "COMPLETED",
    outputTokens: Int = 0,
    taskId: String = "t1",
  ) =
    Rows.Event().apply {
      this.id = id
      this.taskId = taskId
      this.kind = kind
      this.title = kind
      this.detail = ""
      this.status = status
      this.patchId = ""
      this.created = 1L
      this.outputTokens = outputTokens
    }

  private fun profile(
    id: String,
    name: String,
    url: String,
    model: String,
    protocol: Protocol,
    effort: String = "high",
  ) =
    Rows.Profile().apply {
      this.id = id
      this.name = name
      this.baseUrl = url
      this.model = model
      this.protocol = protocol.name
      this.modelsJson = ""
      this.reasoningEffort = effort
    }

  @Test
  fun manualCompactionDoesNotLeakPreviousTurnTokens() {
    val events = listOf(
      event("e1", "user", "COMPLETED"),
      event("e2", "assistant", "FAILED", outputTokens = 540),
      event("e3", "context", "RUNNING", outputTokens = 0),
    )
    assertEquals("e3", activeCompaction(events, "t1")?.id)
    val accum = computeTurnAccum(events, "t1")
    assertFalse("压缩期间不应把上一轮失败回复的 540 tokens 泄漏到实时统计", accum.hasAny)
    assertEquals(0, accum.tokens)

    val completedEvents = listOf(
      event("e1", "user", "COMPLETED"),
      event("e2", "assistant", "COMPLETED", outputTokens = 540),
    )
    assertFalse(computeTurnAccum(completedEvents, "t1").hasAny)
  }

  @Test
  fun workbenchUiResolvesRouteGroupAndRoleModelSummaries() {
    val p1 = profile("p1", "主供应商", "https://a.test/v1", "gpt-5", Protocol.CHAT, "high")
    val p2 = profile("p2", "备供应商", "https://b.test/v1", "claude-sonnet-4", Protocol.CLAUDE, "medium")
    val group = RouteGroupSpec(
      id = "g1",
      name = "主力路由",
      strategy = RouteStrategy.PRIORITY,
      targets = listOf(
        RouteTargetSpec("p1", "gpt-5"),
        RouteTargetSpec("p2", "claude-sonnet-4"),
      ),
    )
    val ui = WorkbenchUi(
      profiles = listOf(p1, p2),
      routeGroups = listOf(group),
      profileId = "route:g1",
      routeEfforts = mapOf("g1" to "xhigh"),
      compactionModel = RoleModelConfig("p2", "claude-sonnet-4", "low"),
      subagentModel = RoleModelConfig("route:g1", "", "medium"),
    )

    assertTrue(ui.hasTarget("route:g1"))
    assertEquals("g1", ui.currentRouteGroup?.id)
    assertEquals("xhigh", ui.effectiveReasoningEffort("route:g1"))
    assertTrue(ui.roleTargetSummary(ui.compactionModel).contains("备供应商"))
    assertTrue(ui.roleTargetSummary(ui.compactionModel).contains("claude-sonnet-4"))
    assertTrue(ui.roleTargetSummary(ui.subagentModel, "跟随主对话").contains("主力路由"))
  }
}
