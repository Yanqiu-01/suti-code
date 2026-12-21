package dev.andcode.workbench

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.andcode.workbench.data.Rows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class SubagentSteerAndDurationGuiTest {
  @get:Rule val ui = createComposeRule()

  private fun actions() =
    ThreadActions(
      newConversation = {},
      openTask = {},
      setDraft = {},
      toggleReference = {},
      selectProfile = {},
      submitTask = {},
      cancelTask = {},
      reviewPatch = {},
      compactContext = {},
      deleteConversation = {},
      setReferences = {},
    )

  @Test
  fun steerMessageKeepsBackgroundSubagentsRunningInsteadOfInterrupted() {
    val now = System.currentTimeMillis()
    val task = Rows.Task().apply { id = "t-steer"; state = "RUNNING"; prompt = "分析项目" }
    val events =
      listOf(
        Rows.Event().apply { id = "u1"; taskId = task.id; kind = "user"; detail = "分析项目"; created = now - 25_000L },
        Rows.Event().apply {
          id = "sub-1"; taskId = task.id; kind = "subagent"; title = "子智能体 · 检查模块"
          detail = "正在检索…"; status = "RUNNING"; created = now - 20_000L
        },
        Rows.Event().apply {
          id = "sub-2"; taskId = task.id; kind = "subagent"; title = "子智能体 · 等待槽位"
          detail = "排队中"; status = "QUEUED"; created = now - 19_000L
        },
        Rows.Event().apply { id = "u2"; taskId = task.id; kind = "user"; detail = "你子组卡了吗？"; created = now - 5_000L },
      )
    val state = WorkbenchUi(task = task, runningId = task.id, events = events)

    ui.setContent {
      MaterialTheme {
        ThreadView(
          s = state,
          actions = actions(),
          onManageConnections = {},
          runtime = RuntimeStatus(active = true, phase = "运行中", startedElapsedMs = android.os.SystemClock.elapsedRealtime() - 25_000L),
        )
      }
    }

 ui.onNodeWithText("子智能体 0/2").performClick()
 ui.onNodeWithText("运行中").assertIsDisplayed()
 ui.onNodeWithText("排队中").assertIsDisplayed()
 ui.onNodeWithText("已中断").assertDoesNotExist()
 ui.onNodeWithTag("live-work-status").assertIsDisplayed()
 }

 @Test
 fun subagentReportHasDirectPagedFullTextExpansion() {
  val report = "报告开头\n" + "子组检查结果与证据\n".repeat(420) + "完整尾标记"
  val worker = Rows.Event().apply {
   id = "sub-full"; kind = "subagent"; title = "子智能体 · 完整报告"; detail = report; status = "COMPLETED"
  }
  val group = TranscriptItem.Activity(listOf(worker), closed = true, latestTurn = "turn-full", taskRunning = false)
  ui.setContent { MaterialTheme { ToolGroup(group) } }
  ui.onNodeWithText("子智能体 1 次").assertIsDisplayed().performClick()
  ui.onNodeWithTag("subagent-report-toggle-sub-full").assertIsDisplayed().performClick()
  ui.onNodeWithText("收起全文").assertIsDisplayed()
  ui.onNodeWithTag("tool-output-pages-sub-full").performScrollToNode(hasText("完整尾标记", substring = true))
  ui.onAllNodesWithText("完整尾标记", substring = true).onLast().assertIsDisplayed()
 }

 @Test
 fun subagentSidePanelExpandsFullReportWithLazyPages() {
  val report = "侧栏报告开头\n" + "子组侧栏详细检查过程与证据\n".repeat(420) + "侧栏完整尾标记"
  val worker = Rows.Event().apply {
   id = "sub-panel"; kind = "subagent"; title = "子智能体 · 侧栏报告"; detail = report; status = "COMPLETED"
  }
  ui.setContent {
   MaterialTheme {
    SubagentSidePanel(
     visible = true,
     subagents = listOf(worker),
     taskRunning = false,
     durations = emptyMap(),
     streams = null,
     onCopy = {},
     onDismiss = {},
    )
   }
  }
  ui.onNodeWithTag("subagent-panel-toggle-sub-panel").assertIsDisplayed().performClick()
  ui.onNodeWithTag("subagent-panel-pages-sub-panel").performScrollToNode(hasText("侧栏完整尾标记", substring = true))
  ui.onNodeWithText("侧栏完整尾标记", substring = true).assertIsDisplayed()
 }

  @Test
  fun completedTurnDisplaysDurationOnActivityOrReply() {
    val task = Rows.Task().apply { id = "t-dur"; state = "COMPLETED"; prompt = "测试时长" }
    val events =
      listOf(
        Rows.Event().apply { id = "u1"; taskId = task.id; kind = "user"; detail = "查文件"; created = 10_000L },
        Rows.Event().apply { id = "r1"; taskId = task.id; kind = "read_file"; title = "读取文件 · Main.kt"; detail = "ok"; status = "COMPLETED"; created = 14_000L },
        Rows.Event().apply { id = "a1"; taskId = task.id; kind = "assistant"; detail = "已检查完成"; status = "COMPLETED"; created = 28_000L },
        Rows.Event().apply { id = "u2"; taskId = task.id; kind = "user"; detail = "总结一句"; created = 40_000L },
        Rows.Event().apply { id = "a2"; taskId = task.id; kind = "assistant"; detail = "一切正常"; status = "COMPLETED"; created = 55_000L },
      )
    val state =
      WorkbenchUi(
        task = task,
        events = events,
        turnDurations = mapOf("u1" to 22_000L, "u2" to 15_000L),
      )

    ui.setContent {
      MaterialTheme {
        ThreadView(s = state, actions = actions(), onManageConnections = {})
      }
    }

    // The clickable activity row merges the summary, duration and disclosure for TalkBack.
    ui.onNodeWithTag("activity-duration-activity:r1", useUnmergedTree = true)
      .assertIsDisplayed().assertTextEquals("22秒")
    ui.onNodeWithTag("reply-duration-a2").assertIsDisplayed()
    ui.onNodeWithText("已工作 15秒").assertIsDisplayed()
  }
}
