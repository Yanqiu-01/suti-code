package dev.andcode.workbench

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
class AuditAccessibilityGuiTest {
  @get:Rule val ui = createComposeRule()

  @Test
  fun markdownHeadingsExposeHeadingSemantics() {
    ui.setContent {
      MaterialTheme {
        MarkdownContent("# 一级标题\n\n普通正文\n\n## 二级标题")
      }
    }
    ui.onNodeWithText("一级标题").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    ui.onNodeWithText("二级标题").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    ui.onNodeWithText("普通正文").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
  }

  @Test
  fun threadMinimapExposesAccessibilityDescriptionAndCustomActions() {
    val turns =
      listOf(
        ThreadTurn(1, "e1", "第一轮问题", 6, 0.5f, false, false, false),
        ThreadTurn(2, "e2", "第二轮问题", 4, 0.6f, true, false, false),
        ThreadTurn(3, "e3", "第三轮问题", 2, 0.7f, false, false, false),
        ThreadTurn(4, "e4", "第四轮问题", 0, 0.8f, false, false, false),
      )
    var jumpedTo = -1
    ui.setContent {
      MaterialTheme {
        ThreadMinimapRail(
          turns = turns,
          activeTurnNumber = 2,
          onJump = { jumpedTo = it.number },
        )
      }
    }
    val node = ui.onNodeWithTag("thread-minimap").fetchSemanticsNode()
    val desc = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty()
    assertTrue(desc.contains("共 4 轮"))
    assertTrue(desc.contains("第 2 轮"))
    val actions = node.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
    val prev = actions.firstOrNull { it.label == "上一轮" }
    assertNotNull(prev)
    ui.runOnIdle { prev!!.action.invoke() }
    assertEquals(1, jumpedTo)
  }

  @Test
  fun reviewDetailShowsRetryRecoveryButtonForStuckApplyingPatch() {
    val stuck =
      Rows.Patch().apply {
        id = "p-stuck"
        projectId = "proj"
        taskId = "t1"
        path = "App.kt"
        before = "a"
        after = "b"
        status = "APPLYING"
        error = "补丁恢复失败：磁盘繁忙"
      }
    var retried = false
    ui.setContent {
      MaterialTheme {
        ReviewDetail(
          group = PatchFileGroup("App.kt", listOf(stuck)),
          s = WorkbenchUi(reviewPatchId = stuck.id, patches = listOf(stuck)),
          book = ReviewNotes(),
          close = {},
          prepare = {},
          applyPatch = {},
          reject = {},
          undo = {},
          retryRecovery = { retried = true },
        )
      }
    }
    ui.onNodeWithText("补丁恢复失败：磁盘繁忙").assertIsDisplayed()
    ui.onNodeWithTag("review-retry-recovery").assertIsDisplayed().performClick()
    assertTrue(retried)
  }

  @Test
  fun contextSettingsDisplaysAndSavesSummaryTargetSlider() {
    var savedSummary = -1
    val initial = WorkbenchUi(defaultPolicy = dev.andcode.core.ContextPolicy(summaryTokens = 24_576))
    ui.setContent {
      MaterialTheme {
        ContextSettings(initial) { _, _, _, _, summary -> savedSummary = summary }
      }
    }
    ui.onNodeWithTag("context-summary-slider").assertIsDisplayed()
    ui.onNodeWithText("24.6K（24576 tokens）").assertIsDisplayed()
    ui.onNodeWithTag("save-global-context-policy").performClick()
    assertEquals(24_576, savedSummary)
  }
}
