package dev.andcode.workbench

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
@Config(sdk = [28], application = ReturningApplication::class, qualifiers = "zh-rCN-w393dp-h810dp")
@ConscryptMode(
  ConscryptMode.Mode.OFF
) // No TLS in these UI tests; the JDK provider suffices on Linux ARM64.
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class NavigationFixTest {
  @get:Rule val ui = createAndroidComposeRule<MainActivity>()

  private fun readyModel(): WorkbenchModel {
    val model = (ui.activity.application as ReturningApplication).engine
    ui.waitUntil(15000) {
      ui.onAllNodesWithTag("composer-tools").fetchSemanticsNodes().isNotEmpty() &&
        model.ui.value.project != null && !model.ui.value.projectLoading
    }
    return model
  }

  private fun back() {
    ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
    ui.waitForIdle()
  }

  @Test
  fun newFileUsesSelectedDirectoryAndPlacesCursorAfterPrefix() {
    val model = readyModel()
    model.repo.workspace(requireNotNull(model.ui.value.project)).write("实验/run.txt", "a")
    ui.runOnIdle { model.setTab(1) }
    ui.onNodeWithTag("file-create").assertIsDisplayed()
    ui.runOnIdle { model.listWorkspaceDirectory("实验") }
    ui.waitUntil(5000) {
      ui.onAllNodesWithText("run.txt", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    ui.onNodeWithTag("file-filter").performTextReplacement("run")
    ui.onNodeWithTag("file-create").performClick()
    ui.onNodeWithTag("file-new-path").assertIsDisplayed().assertTextContains("实验/")
    ui.onNodeWithText("创建").assertIsNotEnabled()
    ui.onNodeWithContentDescription("取消新建").performClick()
    ui.onNodeWithTag("file-filter").assertTextContains("run")
    ui.onNodeWithTag("file-create").performClick()
    ui.onNodeWithTag("file-new-path").performTextInput("a.txt")
    ui.onNodeWithText("创建").assertIsEnabled().performClick()
    ui.waitUntil(5000) {
      ui.onAllNodesWithText("UTF-8 编辑器").fetchSemanticsNodes().isNotEmpty() && model.ui.value.editorDirty
    }
    assertEquals("实验/a.txt", model.ui.value.editorPath)
  }

  @Test
  fun drawerAndActiveQueryWinBackBeforeFolderAndChat() {
    val model = readyModel()
    val root = model.repo.workspace(requireNotNull(model.ui.value.project))
    root.write("报告[1]/run.txt", "foo")
    ui.onNodeWithTag("open-navigation-drawer").performClick()
    ui.onNodeWithTag("sidebar-workspace-files").assertIsDisplayed().performClick()
    ui.onNodeWithTag("file-filter").assertIsDisplayed()
    ui.runOnIdle { model.listWorkspaceDirectory("报告[1]") }
    ui.waitUntil(5000) { ui.onAllNodesWithText("run.txt", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    ui.onNodeWithTag("file-filter").performTextReplacement("run")
    ui.onNodeWithTag("file-search-mode").performClick()
    ui.onNodeWithText("文件内容").performClick()
    ui.onNodeWithTag("file-query").performTextReplacement("foo")
    ui.onNodeWithTag("open-navigation-drawer").performClick()
    ui.onNodeWithTag("sidebar-workspace-files").assertIsDisplayed().assertIsSelected()
    back()
    ui.onNodeWithTag("sidebar-workspace-files").assertIsNotDisplayed()
    ui.onNodeWithTag("file-query").assertTextContains("foo")
    back()
    ui.onNodeWithTag("file-query").assertTextContains("")
    ui.onNodeWithTag("file-search-mode").performClick()
    ui.onNodeWithText("文件名").performClick()
    ui.onNodeWithTag("file-filter").assertTextContains("run")
    back()
    ui.onNodeWithTag("file-filter").assertTextContains("")
    assertEquals("报告[1]", model.ui.value.directoryPath)
    back()
    assertEquals("", model.ui.value.directoryPath)
    back()
    ui.onNodeWithTag("composer-tools").assertIsDisplayed()
  }

  @Test
  fun historyToolbarClearsSearchBeforeLeavingLikeSystemBack() {
    val model = readyModel()
    ui.runOnIdle { model.setDraft("回到这里") }
    ui.onNodeWithTag("open-navigation-drawer").performClick()
    ui.onNodeWithTag("sidebar-history").performClick()
    val search = ui.onNodeWithTag("history-query")
    val up = ui.onNodeWithTag("back-to-chat")
    search.performTextReplacement("报告")
    up.performClick()
    search.assertIsDisplayed().assertTextContains("")
    up.performClick()
    search.assertDoesNotExist()
    ui.onNodeWithTag("composer-tools").assertIsDisplayed()
    assertEquals("回到这里", model.ui.value.draft)
  }

  @Test
  fun historyFindsOlderConversationByProjectAndOpensItsOwner() {
    val model = readyModel()
    val current = requireNotNull(model.ui.value.project).id
    val other = kotlinx.coroutines.runBlocking { model.repo.createProject("归档资料") }
    val dao = model.repo.dao
    repeat(22) { i ->
      dao.putTask(dev.andcode.workbench.data.Rows.Task().apply {
        id = "history-$i"
        projectId = if (i == 0) other else current
        prompt = "测量 $i"
        state = "COMPLETED"
        updated = i.toLong()
      })
    }
    ui.runOnIdle { model.refresh() }
    ui.waitUntil(8000) {
      ui.onAllNodesWithTag("open-navigation-drawer").fetchSemanticsNodes().isNotEmpty() &&
        model.ui.value.recentTasks.size == 20 && model.ui.value.tasks.size == 21
    }
    assertFalse(model.ui.value.recentTasks.any { it.projectId == other })
    ui.onNodeWithTag("open-navigation-drawer").performClick()
    ui.onNodeWithTag("sidebar-history").performClick()
    ui.onNodeWithTag("history-list").performScrollToIndex(15)
    ui.onNodeWithTag("history-query").performTextReplacement("测量")
    ui.onNode(hasTestTag("open-thread-history-21") and hasAnyAncestor(hasTestTag("history-list")))
      .assertIsDisplayed()
    back()
    ui.onNodeWithTag("history-query").assertTextContains("")
    ui.onNodeWithTag("history-query").performTextReplacement("归档资料")
    ui.waitUntil(8000) { ui.onAllNodesWithTag("open-thread-history-0").fetchSemanticsNodes().isNotEmpty() }
    ui.onNodeWithTag("open-thread-history-0").assertIsDisplayed().performClick()
    ui.waitUntil(8000) {
      ui.onAllNodesWithTag("composer-tools").fetchSemanticsNodes().isNotEmpty() &&
        model.ui.value.task?.id == "history-0" && !model.ui.value.projectLoading
    }
    assertEquals(other, model.ui.value.project?.id)
    assertEquals(listOf("history-0"), model.ui.value.tasks.map { it.id })
  }

  @Test
  fun cancellingKeepsTextAndConfirmingDiscardsOnce() {
    val model = readyModel()
    ui.runOnIdle { model.setTab(1) }
    ui.onNodeWithTag("file-create").assertIsDisplayed()
    ui.runOnIdle { model.createFile("draft.txt") }
    ui.waitUntil(8000) {
      ui.onAllNodesWithTag("back-to-chat").fetchSemanticsNodes().isNotEmpty() &&
        model.ui.value.editorDirty && !model.ui.value.busy
    }
    ui.runOnIdle { model.setEditorText("unsaved") }
    ui.onNodeWithTag("back-to-chat").performClick()
    ui.onNodeWithText("返回编辑").performClick()
    ui.runOnIdle { assertEquals("unsaved", model.ui.value.editorText) }
    ui.onNodeWithTag("back-to-chat").performClick()
    ui.onNodeWithTag("discard-edit").performClick()
    ui.onNodeWithTag("composer-tools").assertIsDisplayed()
    ui.runOnIdle {
      assertFalse(model.ui.value.editorDirty)
      assertEquals("", model.ui.value.editorPath)
      assertEquals("", model.ui.value.editorText)
    }
    ui.onNodeWithTag("discard-edit").assertDoesNotExist()
  }

  @Test
  fun composerManagesConnectionsDirectlyAndReturnsToDraft() {
    val model = readyModel()
    val dao = model.repo.dao
    val project = requireNotNull(model.ui.value.project).id
    fun tag(name: String) = ui.onNodeWithTag(name)
    fun checkConnections() {
      tag("connection-add").assertIsDisplayed()
      tag("connection-import").assertIsDisplayed()
      tag("settings-connections").assertDoesNotExist()
      tag("settings-back").performClick()
      tag("connection-add").assertDoesNotExist()
      tag("settings-connections").assertDoesNotExist()
      tag("composer-model").assertIsDisplayed()
      assertEquals("还没发送", model.ui.value.draft)
    }
    ui.runOnIdle { model.setDraft("还没发送") }
    tag("composer-model").performClick()
    checkConnections()
    listOf("a", "b").forEach { key ->
      dao.putProfile(dev.andcode.workbench.data.Rows.Profile().apply {
        id = key
        name = "服务 $key"
        this.model = "default"
        modelsJson = "[\"default\",\"other\"]"
      })
    }
    ui.runOnIdle { model.refresh() }
    ui.waitUntil(8000) {
      ui.onAllNodes(hasTestTag("composer-model") and hasText("default")).fetchSemanticsNodes().isNotEmpty()
    }
    assertEquals(2, model.ui.value.profiles.size)
    tag("composer-model").performClick()
    tag("model-provider-b").performClick()
    assertEquals("a", model.ui.value.profileId)
    tag("manage-model-connections").performClick()
    checkConnections()
    tag("composer-model").performClick()
    tag("model-provider-b").performClick()
    tag("model-option-b-other").performClick()
    ui.waitUntil(5000) { dao.project(project).selectedModel == "other" }
    assertEquals("b", dao.project(project).profileId)
    assertEquals("还没发送", model.ui.value.draft)
    tag("open-navigation-drawer").performClick()
    tag("sidebar-settings").performClick()
    tag("settings-connections").assertIsDisplayed().performClick()
    tag("connection-select-a").performClick()
    assertEquals("b", model.ui.value.profileId)
    tag("connection-model-a-other").performClick()
    ui.waitUntil(5000) { dao.project(project).profileId == "a" }
    assertEquals("other", dao.project(project).selectedModel)
    tag("settings-back").performClick()
    tag("settings-connections").assertIsDisplayed()
  }

  @Test
  fun savedPlanAndExactReviewReturnToSameDraftAndPosition() {
    val model = readyModel()
    val project = requireNotNull(model.ui.value.project).id
    val dao = model.repo.dao
    val task = dev.andcode.workbench.data.Rows.Task().apply {
      id = "progress"
      projectId = project
      prompt = "复核论文"
      state = "WAITING_APPROVAL"
    }
    dao.putTask(task)
    fun patch(key: String, pathName: String, text: String, time: Long) {
      dao.putPatch(dev.andcode.workbench.data.Rows.Patch().apply {
        id = key; projectId = project; taskId = task.id; path = pathName
        before = "旧稿"; after = text; created = time
      })
    }
    patch("this-turn", "论文/结果.md", "本轮修改", 2)
    patch("other-revision", "论文/结果.md", "其他修改", 3)
    patch("notes", "论文/注释.md", "注释", 4)
    fun event(key: String, type: String, body: String, revision: String = "") {
      dao.putEvent(dev.andcode.workbench.data.Rows.Event().apply {
        id = key; taskId = task.id; kind = type; detail = body; patchId = revision
      })
    }
    event("question", "user", "复核论文")
    event("plan", "update_plan", """{"status":"SAVED","steps":[{"title":"查阅材料","status":"completed","evidence":"已查看一份报告"},{"title":"审阅结果","status":"blocked","evidence":"需要确认"}]}""")
    event("edit1", "patch", "", "this-turn")
    event("edit2", "patch", "", "notes")
    event("reply", "assistant", "这是一份长回复。\n\n".repeat(42))
    ui.runOnIdle { model.openProject(project, task.id) }
    ui.waitUntil(15000) {
      ui.onAllNodesWithTag("session-artifacts-pill").fetchSemanticsNodes().isNotEmpty() &&
        !model.ui.value.projectLoading
    }
    ui.runOnIdle { model.setDraft("保留这些建议") }
    fun tag(key: String) = ui.onNodeWithTag(key)
    tag("work-plan").assertIsDisplayed().performClick()
    ui.onNodeWithTag("plan-steps", useUnmergedTree = true).assertIsDisplayed()
    back()
    ui.onNodeWithTag("plan-steps", useUnmergedTree = true).assertDoesNotExist()
    tag("thread-change-this-turn").assertDoesNotExist()
    val anchorBefore = tag("work-plan").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
    val pill = tag("session-artifacts-pill").assertIsDisplayed()
    pill.performClick()
    tag("thread-index-dialog").assertIsDisplayed()
    tag("thread-change-this-turn").assertIsDisplayed().performClick()
    ui.waitUntil(8000) { ui.onAllNodesWithText("本轮修改",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
    ui.onNodeWithText("其他修改",useUnmergedTree=true).assertDoesNotExist()
    assertEquals("this-turn", model.ui.value.reviewPatchId)
    assertEquals(0, model.ui.value.tab)
    tag("review-back").performClick()
    tag("review-back").assertDoesNotExist()
    tag("thread-index-dialog").assertDoesNotExist()
    assertEquals("保留这些建议", model.ui.value.draft)
    assertEquals("PENDING", dao.patch("this-turn").status)
    assertEquals("", model.ui.value.reviewPatchId)
    val anchorAfter = tag("work-plan").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
    assertEquals(anchorBefore, anchorAfter, 1f)
    tag("session-artifacts-pill").assertIsDisplayed()
  }
}
