package dev.andcode.workbench

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import dev.andcode.core.*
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

/** Uses an isolated host Activity; does not connect to adb or touch the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "zh-rCN-w393dp-h810dp")
@ConscryptMode(
  ConscryptMode.Mode.OFF
) // No TLS in these UI tests; the JDK provider suffices on Linux ARM64.
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class WorkbenchLayoutTest {
  @get:Rule val ui = createComposeRule()
  private val project =
    Rows.Project().apply {
      id = "project"
      name = "长项目名 · 学术文档及程序工作目录"
    }

  @Test
  fun phonePagesShowOneHeadingAndRetainReturnAction() {
    var back = 0
    val history = mutableStateOf(true)
    val state =
      WorkbenchUi(
        project = project,
        tab = 2,
        patches =
          listOf(
            Rows.Patch().apply {
              path = "src/movie.go"
              id = "clip"
              after = "a"
            }
          ),
      )
    val notes = ReviewNotes()
    ui.setContent {
      MaterialTheme(
        colorScheme = MacaronPalette.scheme(2, false),
        typography = WorkbenchTypography,
      ) {
        Column(Modifier.width(320.dp)) {
          WorkbenchTopBar(state, RuntimeStatus(), false, false, history.value, {}, { back++ }, {})
          if (history.value) ConversationHistoryView(state, {}, {}, {})
          else ChangesView(state, notes, {}, {}, {}, {}, {}, {})
        }
      }
    }
    ui.onAllNodesWithText("会话历史").assertCountEquals(1)
    ui.onNodeWithTag("history-query").assertIsDisplayed()
    ui.onNodeWithTag("back-to-chat").performClick()
    ui.runOnIdle {
      assertEquals(1, back)
      history.value = false
    }
    ui.onAllNodesWithText("变更审查").assertCountEquals(1)
    ui.onNodeWithText(project.name).assertIsDisplayed()
    ui.onNodeWithTag("review-file-clip").assertHasClickAction()
    ui.onNodeWithText("movie.go", useUnmergedTree = true).assertIsDisplayed()
    ui.onNodeWithTag("back-to-chat").performClick()
    assertEquals(2, back)
  }

  @Test
  fun compactBrowserKeepsBothQueriesAndAllActionsReachable() {
    val content = mutableStateOf(false)
    val file = mutableStateOf("")
    val query = mutableStateOf("")
    var action = ""
    ui.setContent {
      MaterialTheme(
        colorScheme = MacaronPalette.scheme(3, true),
        typography = workbenchTypography("", 1.35f),
      ) {
        Box(Modifier.width(308.dp)) {
          FileBrowserHeader(
            WorkbenchUi(project = project, query = query.value),
            "论文/绘图/实验数据",
            14,
            content.value,
            file.value,
            { action = it },
            { file.value = it },
            { content.value = it },
            { query.value = it },
            { action = "search" },
            { action = "phone" },
            { action = "diagnose" },
            { action = "create" },
          )
        }
      }
    }
    ui.onNodeWithText("绘图").performScrollTo().performClick()
    ui.runOnIdle { assertEquals("论文/绘图", action) }
    ui.onNodeWithContentDescription("根目录").performScrollTo().performClick()
    ui.runOnIdle { assertEquals("", action) }
    ui.onNodeWithTag("file-filter").performTextReplacement("report")
    ui.onNodeWithTag("file-search-mode").performClick()
    ui.onNodeWithText("文件内容").performClick()
    ui.onNodeWithTag("file-query").performTextReplacement("run")
    ui.onNodeWithTag("file-search").assertIsDisplayed().performClick()
    ui.runOnIdle {
      assertEquals("search", action)
      assertEquals("run", query.value)
    }
    ui.onNodeWithTag("file-search-mode").performClick()
    ui.onNodeWithText("文件名").performClick()
    ui.onNodeWithTag("file-filter").assertTextContains("report")
    ui.onNodeWithTag("file-create").performClick()
    ui.runOnIdle { assertEquals("create", action) }
    ui.onNodeWithTag("file-more").performClick()
    ui.onNodeWithText("工作区诊断").performClick()
    ui.runOnIdle { assertEquals("diagnose", action) }
    ui.onNodeWithTag("file-more").performClick()
    ui.onNodeWithText("手机文件").performClick()
    ui.runOnIdle { assertEquals("phone", action) }
  }

  @Test
  @Config(qualifiers = "zh-rCN-w1050dp-h800dp")
  fun tabletUsesOneBrandWithActiveRailAndBoundedReadingColumn() {
    val state = WorkbenchUi(project = project, tab = 1)
    ui.setContent {
      MaterialTheme(colorScheme = MacaronPalette.dark, typography = WorkbenchTypography) {
        Column(Modifier.fillMaxSize()) {
          WorkbenchTopBar(state, RuntimeStatus(), true, false, false, {}, {}, {})
          Row(Modifier.fillMaxSize()) {
            WorkbenchSidebar(
              state,
              Modifier.width(InkLayout.railWidth),
              {},
              {},
              {},
              {},
              {},
              {},
              rail = true,
            )
            Box(Modifier.weight(1f)) { ConversationHistoryView(state, {}, {}, {}) }
          }
        }
      }
    }
    ui.onAllNodesWithText("AndCode").assertCountEquals(1)
    ui.onNodeWithTag("sidebar-workspace-files").assertIsSelected()
    ui.onNodeWithTag("sidebar-changes").assertIsNotSelected()
    ui.onNodeWithTag("workbench-sidebar").assertWidthIsEqualTo(288.dp)
    val rail = ui.onNodeWithTag("workbench-sidebar").fetchSemanticsNode().boundsInRoot
    val input = ui.onNodeWithTag("history-query").fetchSemanticsNode().boundsInRoot
    assertTrue(rail.right < input.left)
  }

  @Test
  fun globalNavigationSeparatesBrandAndPageTitleAndEnlargesSidebarRows() {
    val state = WorkbenchUi(project = project, tab = 1)
    ui.setContent {
      MaterialTheme(typography = WorkbenchTypography) {
        Column {
          WorkbenchTopBar(state, RuntimeStatus(), false, false, false, {}, {}, {})
          WorkbenchSidebar(state, Modifier.weight(1f), {}, {}, {}, {}, {}, {}, rail = false)
        }
      }
    }
    val page = ui.onNode(hasText("工作区文件") and hasAnyAncestor(hasTestTag("app-toolbar")))
      .fetchSemanticsNode().boundsInRoot
    val brand = ui.onNodeWithText("AndCode").fetchSemanticsNode().boundsInRoot
    assertTrue(brand.height > page.height)
    val row = ui.onNodeWithTag("sidebar-current-workspace").fetchSemanticsNode().boundsInRoot
    assertTrue(row.height >= with(ui.density) { 48.dp.toPx() })
    assertEquals(18f, WorkbenchTypography.bodyLarge.fontSize.value, 0.01f)
  }

  private fun layoutOf(text: String): androidx.compose.ui.text.TextLayoutResult {
    val result = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
    ui.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
      .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) {
        it(result)
      }
    return result.single()
  }

  @Test
  fun compactReplyKeepsBodySizeAndEmphasisAfterStreamingEnds() {
    val sample = "重复测量后，样本均值为 12.4，结果见下表。"
    val running = mutableStateOf(true)
    val scheme = MacaronPalette.scheme(0, false)
    ui.setContent {
      MaterialTheme(typography = workbenchTypography("", 1.35f), colorScheme = scheme) {
        Column(Modifier.width(320.dp).padding(horizontal = 16.dp)) {
          val event = Rows.Event().apply {
            id = "scale"
            kind = "assistant"
            status = if (running.value) "RUNNING" else "COMPLETED"
            detail = if (running.value) sample else "### 实验结果\n重复测量后，**样本均值**为 12.4，结果见下表。"
          }
          MessageRow(event, user = false)
        }
      }
    }
    ui.onNodeWithTag("live-reply-scale").assertIsDisplayed()
    ui.runOnIdle { running.value = false }
    ui.waitUntil(6000) { ui.onAllNodesWithTag("markdown-reply-scale").fetchSemanticsNodes().isNotEmpty() }
    val final = layoutOf(sample)
    assertEquals(18f * 1.35f, final.layoutInput.style.fontSize.value, .01f)
    assertFalse(final.hasVisualOverflow)
    assertTrue(final.layoutInput.text.spanStyles.any { it.item.color == scheme.emphasisInk })
    assertTrue(layoutOf("实验结果").layoutInput.style.fontSize > final.layoutInput.style.fontSize)
  }

  @Test
  fun expandedPlanOpensAtCurrentStepAndKeepsTheHeaderInPlace() {
    val current = "复算治疗组与对照组的标准差并核对补充表格中的各列数据"
    val earlier = (1..5).map { GoalStep("步骤 $it", "completed", "第 $it 项已校验，明细见附录。".repeat(3)) }
    val steps = mutableStateOf(earlier + GoalStep(current, "in_progress") + GoalStep("导出报告"))
    ui.setContent {
      MaterialTheme(typography = workbenchTypography("", 1.35f), colorScheme = MacaronPalette.dark) {
        Box(Modifier.width(320.dp).padding(horizontal = 12.dp)) {
          TargetGoalCard("复核报告", {}, steps = steps.value, live = true, detailHeight = 170.dp)
        }
      }
    }
    fun tag(name: String) = ui.onNodeWithTag(name, useUnmergedTree = true)
    fun barTop() = tag("plan-progress").fetchSemanticsNode().boundsInRoot.top
    val y = barTop()
    val card = ui.onNodeWithTag("target-goal-card")
    card.performClick()
    assertEquals("展开后进度条纵坐标", y, barTop(), 1f)
    tag("plan-focus").assertIsDisplayed().assertTextEquals("正在做 · $current")
    val line = ui.onNodeWithText(current, useUnmergedTree = true)
    line.assertIsDisplayed()
    assertFalse(layoutOf(current).hasVisualOverflow)
    val anchor = line.fetchSemanticsNode().boundsInRoot.top
    ui.runOnIdle {
      steps.value = earlier + GoalStep(current, "completed", "复算通过") + GoalStep("导出报告", "in_progress")
    }
    tag("plan-focus").assertTextEquals("正在做 · 导出报告")
    assertEquals(anchor, line.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
    card.performClick()
    assertEquals(y, barTop(), 1f)
    card.performClick()
    tag("plan-step-6").assertIsDisplayed()
  }

  @Test
  fun longChangeListKeepsPendingFirstAndCollapseReachable() {
    val files = (1..12).map { n ->
      Rows.Patch().apply {
        id = "file$n"; path = "数据/样本$n.csv"; status = if (n == 1) "PENDING" else "APPLIED"
      }
    }
    val events = files.map { file -> Rows.Event().apply { id = file.id; patchId = file.id } }
    var selected = ""
    ui.setContent {
      MaterialTheme(typography = workbenchTypography("", 1.35f)) {
        Box(Modifier.width(320.dp).height(344.dp).padding(horizontal = InkLayout.gutter),
          contentAlignment = androidx.compose.ui.Alignment.BottomCenter) {
          TurnResults(TranscriptItem.Results("batch", emptyList(), events), files.associateBy { it.id }) {
            selected = it
          }
        }
      }
    }
    val toggle = ui.onNodeWithTag("turn-changes-batch")
    val anchor = toggle.fetchSemanticsNode().boundsInRoot.top
    toggle.assertTextContains("1 待审查").performClick()
    val list = ui.onNodeWithTag("change-list-batch")
    val pending = ui.onNodeWithTag("thread-change-file1").assertIsDisplayed()
    assertEquals(list.fetchSemanticsNode().boundsInRoot.top, pending.fetchSemanticsNode().boundsInRoot.top, 1f)
    list.performScrollToNode(hasTestTag("thread-change-file2"))
    ui.onNodeWithTag("thread-change-file2").assertIsDisplayed().performClick()
    assertEquals("file2", selected)
    assertEquals(anchor, toggle.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
    toggle.performClick()
    list.assertDoesNotExist()
    ui.onNodeWithTag("thread-change-file2").assertDoesNotExist()
    assertEquals(anchor, toggle.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
  }

  @Test
  fun compactChangesShowBothFilenameAndParentDirectory() {
    val patch = Rows.Patch().apply { id = "result"; path = "数据/结果.md" }
    ui.setContent {
      MaterialTheme(typography = workbenchTypography("", 1.35f)) {
        Box(Modifier.width(320.dp).padding(horizontal = InkLayout.gutter)) {
          ChangeShortcut(patch) {}
        }
      }
    }
    for (name in listOf("结果.md", "数据")) {
      val layout = layoutOf(name)
      assertFalse("$name 被截断：${layout.size}", layout.hasVisualOverflow || layout.isLineEllipsized(0))
    }
  }

  @Test
  fun threadIndexPatchesKeepPendingFirstAndScrollable() {
    // Store DAO returns patches newest-first (created DESC, rowid DESC).
    val files = (12 downTo 1).map { n ->
      Rows.Patch().apply {
        id = "file$n"; taskId = "t"; path = "数据/样本$n.csv"; created = n.toLong()
        status = if (n == 9 || n == 2) "PENDING" else "APPLIED"
      }
    }
    var selected = ""
    ui.setContent {
      MaterialTheme(typography = workbenchTypography("", 1.35f)) {
        ThreadIndexDialog(
          turns = emptyList(),
          patches = files,
          onJumpTurn = {},
          onReviewPatch = { selected = it },
          onDismiss = {},
        )
      }
    }
    val list = ui.onNodeWithTag("thread-index-patches").assertIsDisplayed()
    val newerPending = ui.onNodeWithTag("thread-change-file9").assertIsDisplayed()
    val olderPending = ui.onNodeWithTag("thread-change-file2").assertIsDisplayed()
    assertEquals(list.fetchSemanticsNode().boundsInRoot.top, newerPending.fetchSemanticsNode().boundsInRoot.top, 1f)
    assertTrue(newerPending.fetchSemanticsNode().boundsInRoot.top < olderPending.fetchSemanticsNode().boundsInRoot.top)
    list.performScrollToNode(hasTestTag("thread-change-file1"))
    ui.onNodeWithTag("thread-change-file1").assertIsDisplayed().performClick()
    assertEquals("file1", selected)
  }

  @Test
  fun compactSidebarDistinguishesRunningAndPendingAcrossProjects() {
    val other = Rows.Project().apply { id = "lab"; name = "实验室" }
    val live = Rows.Task().apply { id = "run"; projectId = other.id; prompt = "复算样本"; updated = 42 }
    val review = Rows.Task().apply {
      id = "review"; projectId = project.id; prompt = "核对文件"; updated = 42; state = "WAITING_APPROVAL"
    }
    val snapshot = WorkbenchUi(projects = listOf(project, other), project = project, task = review,
      runningId = live.id, recentTasks = listOf(live, review))
    ui.setContent {
      MaterialTheme(typography = workbenchTypography("", 1.35f)) {
        WorkbenchSidebar(snapshot, Modifier.width(300.dp), {}, {}, {}, {}, {}, {})
      }
    }
    for ((task, prefix) in listOf(live to "运行中 · 实验室", review to "待审查")) {
      ui.onNodeWithTag("sidebar-list").performScrollToNode(hasTestTag("open-thread-${task.id}"))
      val meta = layoutOf("$prefix · ${formatTime(task.updated)}")
      assertTrue("$prefix 可见字符不足：${meta.getLineEnd(0, true)}", meta.getLineEnd(0, true) >= prefix.length)
      assertFalse(layoutOf(task.prompt).hasVisualOverflow)
    }
  }

  @Test
  fun compactTargetHeaderKeepsTheCompleteProgressCount() {
    ui.setContent {
      MaterialTheme(typography = workbenchTypography("", 1.35f)) {
        Box(Modifier.width(320.dp).padding(horizontal = 12.dp)) {
          TargetGoalCard("整理材料", {}, steps = (1..7).map { GoalStep("步骤 $it") })
        }
      }
    }
    val title = layoutOf("目标步骤 0 / 7")
    assertFalse("进度计数被截断：${title.size}", title.hasVisualOverflow || title.isLineEllipsized(0))
    ui.onNodeWithTag("target-edit").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
  }

  @Test
  fun disclosureMovesThroughAnIntermediateHeightAndSettles() {
    ui.setContent {
      MaterialTheme(typography = WorkbenchTypography) {
        TargetGoalCard("验证结果", {}, steps = listOf(GoalStep("检查表格"), GoalStep("复算样本均值")))
      }
    }
    val card = ui.onNodeWithTag("target-goal-card")
    fun height() = card.fetchSemanticsNode().boundsInRoot.height
    val closed = height()
    ui.mainClock.autoAdvance = false
    try {
      card.performClick()
      ui.mainClock.advanceTimeBy(96)
      val expanding = height()
      ui.mainClock.advanceTimeBy(180)
      val opened = height()
      assertTrue("$closed < $expanding < $opened", closed < expanding && expanding < opened)
      card.performClick()
      ui.mainClock.advanceTimeBy(80)
      val folding = height()
      assertTrue("$opened > $folding > $closed", opened > folding && folding > closed)
      ui.mainClock.advanceTimeBy(150)
      assertEquals(closed, height(), 1f)
      ui.onNodeWithTag("target-milestones").assertDoesNotExist()
    } finally {
      ui.mainClock.autoAdvance = true
    }
  }

  @Test
  fun updatingWallpaperAtSamePathRefreshesItsBitmap() {
    val app = org.robolectric.RuntimeEnvironment.getApplication()
    val file = java.io.File(app.cacheDir, "paper.png")
    fun write(w: Int) {
      javax.imageio.ImageIO.write(
        java.awt.image.BufferedImage(w, 21, java.awt.image.BufferedImage.TYPE_INT_RGB),
        "png",
        file,
      )
    }
    val revision = mutableStateOf(0L)
    write(44)
    ui.setContent {
      val image = rememberBackdrop(file.absolutePath, revision.value)
      androidx.compose.material3.Text("width:${image?.width}")
    }
    ui.waitUntil(6000) { ui.onAllNodesWithText("width:44").fetchSemanticsNodes().isNotEmpty() }
    write(66)
    ui.runOnIdle { revision.value++ }
    ui.waitUntil(6000) { ui.onAllNodesWithText("width:66").fetchSemanticsNodes().isNotEmpty() }
  }
}
