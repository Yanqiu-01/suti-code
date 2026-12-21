package dev.andcode.workbench

import android.app.Application
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.andcode.workbench.data.Rows
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*

/** Real production text/layout at the event cap. LEGACY rendering does not reproduce a device GPU. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,qualifiers="zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class RenderingStressTest {
 @get:Rule val ui=createComposeRule()
 private fun event(text:String,status:String="RUNNING")=Rows.Event().apply{id="reply";kind="assistant";detail=text;this.status=status}
 @Test fun filePreviewSupportsGiantLinesAndDeepDocuments(){
  val wrap=mutableStateOf(false)
  ui.setContent{MaterialTheme{FilePreview(if(wrap.value)"word\n".repeat(12000) else "x".repeat(30000),wrap.value)}}
  assertTrue(ui.onAllNodesWithText("x".repeat(1800)).fetchSemanticsNodes().isNotEmpty())
  ui.runOnIdle{wrap.value=true};ui.waitForIdle();assertTrue(ui.onAllNodesWithText("word",substring=true).fetchSemanticsNodes().isNotEmpty())
 }
 @Test fun thirtyThousandCharacterCodeLineRendersWithoutConstraintOverflow(){
  ui.setContent{MaterialTheme{LazyColumn{item{MessageRow(event("```kotlin\n"+"x".repeat(29960)+"\n```"),false)}}}}
  ui.onNodeWithTag("live-reply-reply").assertExists();ui.onNodeWithTag("message-page-reply").assertDoesNotExist()
 }
 @Test fun fifteenThousandHardLineBreaksRenderWithoutConstraintOverflow(){
  ui.setContent{MaterialTheme{LazyColumn{item{MessageRow(event("x\n".repeat(15000)),false)}}}}
  ui.onNodeWithTag("message-page-reply").assertDoesNotExist()
 }
 @Test fun manyMarkdownListItemsRenderContinuouslyWithoutReplyPagination(){
  ui.setContent{MaterialTheme{LazyColumn{item{MessageRow(event("- x\n".repeat(7000)),false)}}}}
  ui.onNodeWithTag("live-reply-reply").assertExists();ui.onNodeWithTag("message-page-reply").assertDoesNotExist()
 }
 @Test fun streamingReplyAllowsSelectionWithoutMarkdown(){
  val state=mutableStateOf(event("**bold**"))
  ui.setContent{MaterialTheme{MessageRow(state.value,false)}}
  ui.waitUntil(5000){ui.onAllNodesWithText("**bold**",substring=true).fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("message-selection-reply").assertExists()
;ui.onNodeWithTag("markdown-reply-reply").assertDoesNotExist()
  ui.runOnIdle{state.value=event("**bold**","COMPLETED")}
  ui.waitUntil(5000){ui.onAllNodesWithTag("markdown-reply-reply").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithTag("live-reply-reply").assertDoesNotExist();ui.onNodeWithTag("message-selection-reply").assertExists();ui.onNodeWithText("bold").assertExists()
 }
 @Test fun completedLongCodeReplyShowsTailContinuouslyWithoutPageControls(){
  val source="```kotlin\n"+"x".repeat(3000)+"\nTAIL_MARKER\n```"
  ui.setContent{MaterialTheme{LazyColumn{item{MessageRow(event(source,"COMPLETED"),false)}}}}
  ui.waitUntil(5000){ui.onAllNodesWithTag("markdown-reply-reply").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithText("TAIL_MARKER",substring=true).assertExists()
  ui.onNodeWithTag("message-page-reply").assertDoesNotExist()
 }
 @Test fun completedHugeMarkdownListMountsOnlyVisibleSectionsAndCanScrollAcrossOneReply(){
  val source = "HEAD_MARKER\n\n" + "- item\n".repeat(4000) + "\nTAIL_MARKER"
  val reply = TranscriptItem.Reply(event(source, "COMPLETED"))
  val content = LaidOutReply(source, emptySet(), markdownSections(source), emptyList())
  val layout = chatListLayout(listOf(reply), mapOf(reply.key to content))
  ui.setContent{MaterialTheme{
   LazyColumn(Modifier.testTag("long-reply-list"), reverseLayout = true) {
    items(layout.rows, key = { it.key }) { row ->
     MessageRow(reply.e, false, replyMount = row.reply)
    }
   }
  }}
  ui.onNodeWithText("TAIL_MARKER").assertIsDisplayed()
  assertTrue(ui.onAllNodesWithText("item", useUnmergedTree = true).fetchSemanticsNodes().size < 120)
  ui.onNodeWithTag("long-reply-list").performScrollToIndex(layout.rows.lastIndex)
  ui.onNodeWithTag("long-reply-list").performScrollToNode(hasText("HEAD_MARKER"))
  ui.onNodeWithText("HEAD_MARKER").assertIsDisplayed()
  assertTrue(ui.onAllNodesWithText("item", useUnmergedTree = true).fetchSemanticsNodes().size < 120)
  ui.onNodeWithText("下一段").assertDoesNotExist()
 }
 @Test fun longReplyRestoresTheSameSectionWithAColdLayoutCache(){
  val source = "开头\n\n" + "- 正文\n".repeat(900) + "\n结尾"
  val reply = TranscriptItem.Reply(event(source, "COMPLETED"))
  val content = LaidOutReply(source, emptySet(), markdownSections(source), emptyList())
  val items = listOf(reply)
  val full = chatListLayout(items, mapOf(reply.key to content))
  val target = full.rows.size / 2
  val section = (full.rows[target].reply as ReplyMount.Section).index
  val tag = "reply-chunk-reply-$section"
  var cold = false
  val restoration = StateRestorationTester(ui)
  restoration.setContent { MaterialTheme {
   var ready by remember { mutableStateOf(!cold) }
   val layout = if (ready) full else chatListLayout(items, emptyMap())
   val state = rememberLazyListState()
   LazyColumn(Modifier.testTag("restore-reply-list"), state = state, reverseLayout = true) {
    items(layout.rows, key = { it.key }) { row -> MessageRow(reply.e, false, replyMount = row.reply) }
   }
   PreserveTranscriptAnchor(state, layout) { ready = true }
  }}
  ui.onNodeWithTag("restore-reply-list").performScrollToIndex(target)
  ui.onNodeWithTag(tag).assertIsDisplayed()
  ui.runOnIdle { cold = true }
  restoration.emulateSavedInstanceStateRestore()
  ui.onNodeWithTag(tag).assertIsDisplayed()
 }
 @Test fun streamingHugeReplyMountsBoundedChunksAndPreservesHeadToTail(){
  val body = mutableStateOf("LIVE_HEAD\n" + "流式行内容\n".repeat(4500) + "LIVE_MID")
  ui.setContent { MaterialTheme {
   val reply = TranscriptItem.Reply(event("初始", "RUNNING"))
   val layout = chatListLayout(listOf(reply), emptyMap(), mapOf(reply.e.id to body.value))
   LazyColumn(Modifier.testTag("live-lazy-list"), reverseLayout = true) {
    items(layout.rows, key = { it.key }) { row ->
     MessageRow(reply.e, false, replyMount = row.reply)
    }
   }
  }}
  ui.onNodeWithText("LIVE_MID", substring = true).assertIsDisplayed()
  assertTrue(ui.onAllNodes(hasTestTag("live-lazy-list")).fetchSemanticsNodes().size == 1)
  val mountedBefore = ui.onAllNodesWithText("流式行内容", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size
  assertTrue("Expected bounded live chunks, got $mountedBefore", mountedBefore in 1..20)
  ui.runOnIdle { body.value = body.value + "\n" + "流式行内容\n".repeat(1500) + "LIVE_TAIL" }
  ui.waitForIdle()
  ui.onNodeWithText("LIVE_TAIL", substring = true).assertIsDisplayed()
  val mountedAfter = ui.onAllNodesWithText("流式行内容", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size
  assertTrue("Expected bounded live chunks after append, got $mountedAfter", mountedAfter in 1..20)
 }
 @Test fun messageActionButtonsInvokeRewindForkCopyAndEdit(){
  val called=mutableListOf<String>()
  val actions=MessageActions(true,true,{called+="rewind"},{called+="fork"},{called+="copy"},{called+="edit"})
  val event=Rows.Event().apply{id="action-user";kind="user";detail="原始输入";status="COMPLETED"}
  ui.setContent{MaterialTheme{LazyColumn{item{MessageRow(event,true,actions=actions)}}}}
  var previousRight:Float?=null
  for((name,label) in listOf("rewind" to "回退本轮","fork" to "从此处分支","copy" to "复制消息","edit" to "编辑消息")){
   val node=ui.onNodeWithTag("message-action-$name-action-user")
   node.assert(hasContentDescription(label))
   val target=with(ui.density){40.dp.toPx()};val glyph=with(ui.density){22.dp.toPx()}
   val bounds=node.fetchSemanticsNode().boundsInRoot
   assertEquals(target,bounds.width,.6f)
   assertEquals(with(ui.density){48.dp.toPx()},bounds.height,.6f)
   if(previousRight!=null)assertEquals("Button hit areas should touch without a gap",0f,bounds.left-previousRight!!,.6f)
   previousRight=bounds.right
   assertEquals(glyph,ui.onNodeWithTag("message-action-glyph-$name-action-user",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot.width,.6f)
   node.performClick();ui.onNodeWithText(name).assertDoesNotExist()
  }
  assertEquals(listOf("rewind","fork","copy","edit"),called)
 }
 @Test fun imeFramesKeepToolbarAndComposerSizesStableWithOneInset(){
  val inset=mutableIntStateOf(0)
  val actions=ThreadActions(newConversation={},openTask={},setDraft={},toggleReference={},selectProfile={},submitTask={},cancelTask={},reviewPatch={},compactContext={},deleteConversation={},setReferences={})
  ui.setContent{MaterialTheme{ThreadView(WorkbenchUi(),actions,{},imeInsets=WindowInsets(0,0,0,inset.intValue))}}
  val toolbar=ui.onNodeWithTag("thread-view").fetchSemanticsNode().boundsInRoot
  val composer=ui.onNodeWithTag("composer-shell").fetchSemanticsNode().boundsInRoot
  for(pixels in listOf(32,64,96,128,160,200,240,280,320,280,160,64,0)){
   ui.runOnIdle{inset.intValue=pixels}
   val top=ui.onNodeWithTag("thread-view").fetchSemanticsNode().boundsInRoot
   val bottom=ui.onNodeWithTag("composer-shell").fetchSemanticsNode().boundsInRoot
   assertEquals(toolbar.top,top.top,.6f)
   assertEquals(composer.height,bottom.height,.6f)
   assertEquals("IME=$pixels must be applied once",composer.bottom-pixels,bottom.bottom,1f)
  }
 }
 @Test fun completedToolTableHasRealCellsInsteadOfPipeParagraphs(){
  val source="| 工具名称 | 用途 |\n|---|---|\n| `workspace_info` | 查看当前项目 |\n| `dispatch_subagents` | 分发调查任务 |"
  ui.setContent{MaterialTheme{MessageRow(event(source,"COMPLETED"),false)}}
  ui.waitUntil(5000){ui.onAllNodesWithTag("markdown-table").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithText("工具名称").assertExists();ui.onNodeWithText("用途").assertExists()
  ui.onNodeWithText("workspace_info").assertExists();ui.onNodeWithText("查看当前项目").assertExists()
  ui.onNodeWithText("|---|---|").assertDoesNotExist()
  val first=ui.onNodeWithText("工具名称").fetchSemanticsNode().boundsInRoot
  val second=ui.onNodeWithText("用途").fetchSemanticsNode().boundsInRoot
  assertEquals(first.top,second.top,.5f);assertTrue(second.left>first.left)
 }
 @Test fun expandedNativeDiagnosticReportUsesBoundedTextChunksAndCanReachTheTail(){
  val source="native_tombstone arch=arm64 signal=SIGABRT\n"+
   (1..3500).joinToString("\n"){" #$it art::ArtMethod::GetOatQuickMethodHeader relPc=0x4d54b8 [libart.so]"}+"\nDIAGNOSTIC_TAIL"
  val chunks=messagePages(source)
  assertEquals(source,chunks.joinToString(""));assertTrue(chunks.size>100)
  assertTrue(chunks.all{it.length<=1800})
  ui.setContent{MaterialTheme{DiagnosticReportText(source)}}
  ui.onNodeWithTag("diagnostic-chunk-0").assertExists()
  ui.onNodeWithTag("diagnostic-report").performScrollToNode(hasTestTag("diagnostic-chunk-${chunks.lastIndex}"))
  ui.onNodeWithText("DIAGNOSTIC_TAIL",substring=true).assertExists()
  assertTrue(ui.onAllNodes(hasTestTag("diagnostic-report")).fetchSemanticsNodes().size==1)
 }
 @Test fun longTableCellRendersWithoutReplyPageControls(){
  val source="| name | content |\n|---|---|\n| tool | "+"中文😀".repeat(3000)+" |"
  ui.setContent{MaterialTheme{LazyColumn{item{MessageRow(event(source,"COMPLETED"),false)}}}}
  ui.waitUntil(5000){ui.onAllNodesWithTag("markdown-table").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithTag("message-page-reply").assertDoesNotExist()
  ui.onNodeWithTag("markdown-table").assertExists()
 }

}
