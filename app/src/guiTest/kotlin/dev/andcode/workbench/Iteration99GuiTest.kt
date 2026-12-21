package dev.andcode.workbench

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class Iteration99GuiTest {
  @get:Rule val ui = createComposeRule()

  private fun activity(preface: String, title: String, live: Boolean): TranscriptItem.Activity {
    val lead = Rows.Event().apply {
      id = "pre"; kind = "assistant_step"; status = "COMPLETED"; detail = preface; outputTokens = 42
    }
    val tool = Rows.Event().apply {
      id = "read"; kind = "read_file"; status = if (live) "RUNNING" else "COMPLETED"
      this.title = title; detail = "文件正文"
    }
    return transcript(listOf(lead, tool), if (live) "RUNNING" else "COMPLETED").single() as TranscriptItem.Activity
  }

  @Test fun onlyTheSummaryIsShownUntilOpenedAndRealProseSurvives() {
    val state = mutableStateOf(activity("", "读取文件", false))
    ui.setContent { MaterialTheme { ActivityRow(state.value) } }
    ui.onNodeWithText("读取文件").assertDoesNotExist()
    ui.onNodeWithTag("step-usage-pre").assertDoesNotExist()
    ui.runOnIdle { state.value = activity("读取文件", "读取文件", false) }
    ui.onNodeWithTag("activity-prose").assertDoesNotExist()
    ui.onNodeWithText("读取文件").assertDoesNotExist()
    ui.onNodeWithText("读取 1 次").performClick()
    ui.onNodeWithText("读取文件").assertIsDisplayed()
    ui.onNodeWithTag("step-usage-pre").assertExists()
    ui.onNodeWithText("读取 1 次").performClick()
    ui.onNodeWithText("读取文件").assertDoesNotExist()
    ui.runOnIdle { state.value = activity("我会读取文件来核对版本号。", "读取文件", false) }
    ui.onNodeWithTag("activity-prose", useUnmergedTree = true).assertExists()
  }

  @Test fun livePillWrapsShortTitleAndCapsLongPathsOnNarrowScreens() {
    val state = mutableStateOf(activity("正在读取文件…", "读取文件", true))
    ui.mainClock.autoAdvance = false
    ui.setContent { MaterialTheme { Box(Modifier.width(320.dp)) { ActivityRow(state.value) } } }
    ui.mainClock.advanceTimeBy(32)
    val pill = ui.onNodeWithTag("activity-shimmer-activity:read")
    val short = pill.getUnclippedBoundsInRoot().let { it.right - it.left }
    assertTrue("short pill $short", short < 220.dp)
    ui.onNodeWithTag("activity-prose").assertDoesNotExist()
    state.value = activity("正在读取文件…", "读取文件 · " + "long/".repeat(25) + "README.md", true)
    ui.mainClock.advanceTimeByFrame()
    ui.mainClock.advanceTimeBy(700)
    ui.mainClock.advanceTimeByFrame()
    val long = pill.getUnclippedBoundsInRoot().let { it.right - it.left }
    assertTrue("short $short, long $long", long > short && long <= 249.dp)
  }

  @Test fun quoteOnlyAndAnnotatedSendsNeverOverwriteDraftOrLeakAcrossThreads() {
    val project = Rows.Project().apply { id = "p1"; name = "测试" }
    fun thread(key: String) = Rows.Task().apply { id = key; projectId = "p1"; state = "COMPLETED"; prompt = "测试" }
    val original = thread("t1")
    val selection = "p1\u0000t1" to "选中的回复"
    val state = mutableStateOf(WorkbenchUi(project = project, task = original, quotedSelection = selection))
    val sent = mutableListOf<String>()
    val actions = ThreadActions(
      newConversation = {}, openTask = {}, setDraft = { fail("quote must not overwrite draft") },
      toggleReference = {}, selectProfile = {}, submitTask = { fail("expected quote hook") },
      cancelTask = {}, reviewPatch = {}, compactContext = {}, deleteConversation = {}, setReferences = {},
      setQuoteFeedback = { key, feedback ->
        assertEquals(state.value.composerKey, key)
        state.value = state.value.copy(quotedFeedback = feedback)
      },
      submitQuoted = {
        val s = state.value
        val q = requireNotNull(s.activeChatQuote)
        sent += quotedMessageBody(q.text, q.feedback, s.draft)
        state.value = s.withoutSubmittedQuote(q)
      },
    )
    ui.setContent { MaterialTheme { ThreadView(s = state.value, actions = actions, onManageConnections = {}) } }
    ui.onNodeWithContentDescription("发送引用").assertIsEnabled().performClick()
    ui.onNodeWithTag("composer-quote-chip").assertDoesNotExist()
    ui.runOnIdle { state.value = state.value.copy(quotedSelection = selection) }
    ui.onNodeWithTag("composer-quote-chip").performClick()
    ui.onNodeWithTag("composer-quote-feedback").performTextInput("请展开")
    ui.onNodeWithTag("quote-focus-done").performClick()
    ui.runOnIdle { state.value = state.value.copy(task = thread("t2")) }
    ui.onNodeWithTag("composer-quote-chip").assertDoesNotExist()
    ui.runOnIdle { state.value = state.value.copy(task = original) }
    ui.onNodeWithContentDescription("发送批注").assertIsEnabled().performClick()
    ui.onNodeWithTag("composer-quote-chip").assertDoesNotExist()
    ui.runOnIdle {
      assertEquals(listOf("> 选中的回复", "> 选中的回复\n\n批注：请展开"), sent)
      assertEquals("", state.value.draft)
      assertEquals("", state.value.quotedFeedback)
    }
  }
}
