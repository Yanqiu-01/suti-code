package dev.andcode.workbench

import android.app.Application
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import dev.andcode.core.RouteGroupSpec
import dev.andcode.core.RouteTargetSpec
import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

/** Covers iteration 98 UI additions: sidebar/history long-press copy, Skills, route probes, quote cards, shimmer & narrow-row layout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class Iteration98GuiTest {
  @get:Rule val ui = createComposeRule()

  private fun taskRow(id: String, prompt: String = "会话 $id") = Rows.Task().apply {
    this.id = id
    this.projectId = "proj-1"
    this.prompt = prompt
    this.state = "COMPLETED"
  }

  private fun baseActions(clearQuote: () -> Unit = {}) = ThreadActions(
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
    clearQuote = clearQuote,
  )

  @Test fun sidebarLongPressCopiesConversationIdWithoutOpening() {
    val task = taskRow("conv-sidebar-42", "侧边栏历史对话")
    var opened = ""
    var copied = ""
    ui.setContent {
      MaterialTheme {
        WorkbenchSidebar(
          s = WorkbenchUi(recentTasks = listOf(task)),
          modifier = Modifier.width(300.dp).fillMaxHeight(),
          onNewConversation = {},
          onOpenTask = { opened = it.id },
          onManageProjects = {},
          onBrowse = {},
          onSettings = {},
          onDeleteTask = {},
          onCopyId = { copied = it },
        )
      }
    }
    ui.onNodeWithTag("open-thread-conv-sidebar-42").performTouchInput { longClick() }
    ui.runOnIdle {
      assertEquals("conv-sidebar-42", copied)
      assertEquals("", opened)
    }
    ui.onNodeWithTag("open-thread-conv-sidebar-42").performClick()
    ui.runOnIdle { assertEquals("conv-sidebar-42", opened) }
  }

  @Test fun historyLongPressCopiesIdAndKeepsDeleteSafeguards() {
    val task = taskRow("conv-history-99", "完整历史会话")
    var copied = ""
    var opened = ""
    ui.setContent {
      MaterialTheme {
        ConversationHistoryView(
          s = WorkbenchUi(tasks = listOf(task), runningId = task.id),
          onOpen = { opened = it.id },
          onDelete = { fail("running task should not be deleted") },
          onClose = {},
          onCopyId = { copied = it },
        )
      }
    }
    ui.onNodeWithTag("open-thread-conv-history-99").performTouchInput { longClick() }
    ui.runOnIdle {
      assertEquals("conv-history-99", copied)
      assertEquals("", opened)
    }
    ui.onNodeWithTag("delete-thread-conv-history-99").assertIsNotEnabled()
  }

  @Test fun textSelectionQuoteRendersAsCardAndClearsCleanly() {
    val project = Rows.Project().apply { id = "p1"; name = "项目" }
    val task = taskRow("t1").apply { projectId = "p1" }
    val token = "p1\u0000t1"
    var cleared = 0
    val state = mutableStateOf(
      WorkbenchUi(
        project = project,
        task = task,
        draft = "",
        quotedSelection = token to "这是被选中的一句回复",
      )
    )
    ui.setContent {
      MaterialTheme {
        ThreadView(
          s = state.value,
          actions = baseActions(clearQuote = {
            cleared++
            state.value = state.value.copy(quotedSelection = null)
          }),
          onManageConnections = {},
        )
      }
    }
    ui.onNodeWithTag("composer-quote-chip").assertIsDisplayed()
    ui.onNodeWithText("这是被选中的一句回复").assertExists()
    ui.onNodeWithTag("composer-quote-clear").performClick()
    ui.runOnIdle { assertEquals(1, cleared) }
    ui.onNodeWithTag("composer-quote-chip").assertDoesNotExist()
  }

  @Test fun routeGroupListProbeRunsWithoutChangingActiveSelection() {
    val profile = Rows.Profile().apply { id = "prof-1"; name = "主力接口"; model = "gpt-5"; protocol = "RESPONSES" }
    val group = RouteGroupSpec(
      id = "rg-1",
      name = "默认路由组",
      targets = listOf(RouteTargetSpec(profileId = "prof-1", model = "gpt-5", enabled = true)),
    )
    var selectedCount = 0
    var probedId = ""
    ui.setContent {
      MaterialTheme {
        RouteGroupListPane(
          s = WorkbenchUi(profiles = listOf(profile), routeGroups = listOf(group)),
          onCreate = {},
          onEdit = {},
          onSelect = { selectedCount++ },
          onResetHealth = {},
          onDelete = {},
          onTest = { spec, onProgress, onDone ->
            probedId = spec.id
            onProgress("正在测试第 1/1 个节点…")
            onDone("路由测试完成（1/1 可用 · 180ms）\n✓ #1 主力接口 · gpt-5（180ms）")
          },
        )
      }
    }
    ui.onNodeWithTag("route-group-test-rg-1").assertIsEnabled().performClick()
    ui.runOnIdle {
      assertEquals("rg-1", probedId)
      assertEquals(0, selectedCount)
    }
    ui.onNodeWithTag("route-group-test-result-rg-1").assertIsDisplayed()
    ui.onNodeWithText("路由测试完成（1/1 可用 · 180ms）", substring = true).assertExists()
  }

  @Test fun activityRowDebouncesParallelBurstAndStopsShimmerOnFinish() {
    val step1 = Rows.Event().apply { id = "r1"; kind = "read_file"; title = "读取文件 · A.kt"; status = "RUNNING" }
    val step2 = Rows.Event().apply { id = "r2"; kind = "read_file"; title = "读取文件 · B.kt"; status = "RUNNING" }
    val runtime = RuntimeStatus(active = true, startedElapsedMs = SystemClock.elapsedRealtime() - 5_000L)
    val state = mutableStateOf(TranscriptItem.Activity(listOf(step1), closed = false))
    ui.mainClock.autoAdvance = false
    ui.setContent {
      MaterialTheme {
        ActivityRow(state.value, liveRuntime = runtime)
      }
    }
    ui.mainClock.advanceTimeBy(16)
    ui.onNodeWithTag("activity-shimmer-activity:r1").assertExists()
    ui.onNodeWithText("正在读取文件 · A.kt").assertExists()

    // Parallel tool switches rapidly: inside debounce window (< 480ms), text stays calm without flickering.
    state.value = TranscriptItem.Activity(
      listOf(
        Rows.Event().apply { id = "r1"; kind = "read_file"; title = "读取文件 · A.kt"; status = "COMPLETED" },
        step2,
      ),
      closed = false,
    )
    ui.mainClock.advanceTimeByFrame()
    ui.mainClock.advanceTimeBy(150)
    ui.mainClock.advanceTimeByFrame()
    ui.onNodeWithText("正在读取文件 · A.kt").assertExists()

    // After debounce settles, it refreshes cleanly to the active step.
    ui.mainClock.advanceTimeBy(450)
    ui.mainClock.advanceTimeByFrame()
    ui.onNodeWithText("正在读取文件 · B.kt").assertExists()

    // On completion, summary updates immediately and shimmer stops.
    state.value = TranscriptItem.Activity(
      listOf(
        Rows.Event().apply { id = "r1"; kind = "read_file"; title = "读取文件 · A.kt"; status = "COMPLETED" },
        Rows.Event().apply { id = "r2"; kind = "read_file"; title = "读取文件 · B.kt"; status = "COMPLETED" },
      ),
      closed = true,
    )
    ui.mainClock.advanceTimeBy(32)
    ui.onNodeWithTag("activity-shimmer-activity:r1").assertDoesNotExist()
    ui.onNodeWithText("读取 2 次").assertExists()
  }

  @Test fun liveWorkStatusShowsShimmerOnlyWhileActive() {
    val active = mutableStateOf(true)
    ui.mainClock.autoAdvance = false
    ui.setContent {
      MaterialTheme {
        LiveWorkStatus(
          runtime = RuntimeStatus(active = active.value, startedElapsedMs = SystemClock.elapsedRealtime() - 4_000L),
          label = "工作中",
        )
      }
    }
    ui.mainClock.advanceTimeBy(32)
    ui.onNodeWithTag("live-work-status").assertExists()
    ui.onNodeWithTag("live-work-shimmer").assertExists()

    active.value = false
    ui.mainClock.advanceTimeBy(32)
    ui.onNodeWithTag("live-work-shimmer").assertDoesNotExist()
  }

  @Test fun backgroundNetworkButtonsStayOnOneHorizontalRowOnNarrowScreen() {
    ui.setContent {
      MaterialTheme {
        Box(Modifier.width(320.dp)) {
          BackgroundNetworkPanel()
        }
      }
    }
    val b1 = ui.onNodeWithText("解除电池优化").fetchSemanticsNode().boundsInRoot
    val b2 = ui.onNodeWithText("允许后台联网").fetchSemanticsNode().boundsInRoot
    val b3 = ui.onNodeWithText("应用电池与后台设置").fetchSemanticsNode().boundsInRoot
    assertEquals("Buttons must share a single horizontal row", b1.top, b2.top, 2f)
    assertEquals("Buttons must share a single horizontal row", b1.top, b3.top, 2f)
    assertTrue(b2.left >= b1.right - 2f)
    assertTrue(b3.left >= b2.right - 2f)
  }

  @Test fun skillsSettingsLocksControlsWhileRunningAndTogglesWhenIdle() {
    val skill = SkillDefinition(id = "style-guide", name = "代码规范", description = "简洁", body = "保持克制", enabled = false)
    var toggled: Pair<String, Boolean>? = null
    val locked = mutableStateOf(true)
    ui.setContent {
      MaterialTheme {
        SkillsSettings(
          skills = listOf(skill),
          loading = false,
          locked = locked.value,
          notice = "",
          onRefresh = {},
          onSave = { _, _ -> },
          onToggle = { id, on -> toggled = id to on },
          onDelete = { _, _ -> },
          onBack = {},
        )
      }
    }
    ui.onNodeWithTag("skill-enabled-style-guide").assertIsNotEnabled()
    ui.onNodeWithTag("skill-edit-style-guide").assertIsNotEnabled()
    ui.onNodeWithTag("skill-delete-style-guide").assertIsNotEnabled()

    locked.value = false
    ui.onNodeWithTag("skill-enabled-style-guide").assertIsEnabled().performClick()
    ui.runOnIdle { assertEquals("style-guide" to true, toggled) }
  }
}
