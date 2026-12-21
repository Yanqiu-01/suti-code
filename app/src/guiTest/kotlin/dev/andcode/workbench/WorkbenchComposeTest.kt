package dev.andcode.workbench

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.andcode.workbench.data.Rows
import dev.andcode.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** Uses an isolated host Activity; does not connect to adb or touch the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,qualifiers="zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF) // No TLS in these UI tests; the JDK provider suffices on Linux ARM64.
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class WorkbenchComposeTest {
 @Test fun adjustableFontScaleControlIsVisible(){
  var scale=1f
  ui.setContent{MaterialTheme(typography=WorkbenchTypography){FontScaleSettings(scale){scale=it}}}
  ui.onNodeWithTag("font-scale-slider").assertExists()
  ui.onNodeWithText("100%").assertExists()
 }

 @get:Rule val ui=createComposeRule()
 private fun step(status:String)=Rows.Event().apply{id="read-1";kind="read_file";title="读取文件 · Main.kt";this.status=status;detail="result: Main.kt"}
 @Test fun inspectingLiveOutputThenFinishingCollapsesTheActualComposables(){
  val state=mutableStateOf(TranscriptItem.Activity(listOf(step("RUNNING")),false))
  ui.setContent{MaterialTheme{ActivityRow(state.value)}}
  ui.onNodeWithTag("tool-output").assertDoesNotExist()
  ui.onNodeWithText("正在读取文件 · Main.kt").performClick()
  ui.onNodeWithText("读取文件 · Main.kt").performClick();ui.onNodeWithTag("tool-output").assertExists()
  ui.runOnIdle{state.value=TranscriptItem.Activity(listOf(step("COMPLETED")),true)}
  ui.onNodeWithTag("tool-output").assertDoesNotExist();ui.onNodeWithText("读取文件 · Main.kt").assertDoesNotExist()
  ui.onNodeWithText("读取 1 次").performClick();ui.onNodeWithText("读取文件 · Main.kt").performClick();ui.onNodeWithText("result: Main.kt").assertExists()
 }
 private fun actions(review:(String)->Unit={},delete:(Rows.Task)->Unit={},refs:(List<String>)->Unit={}):ThreadActions=
  ThreadActions(newConversation={},openTask={},setDraft={},toggleReference={},selectProfile={},submitTask={},cancelTask={},reviewPatch=review,compactContext={},deleteConversation=delete,setReferences=refs)
 @Test fun transcriptButtonsUseSelectedBodyAndOriginalTurn(){
  val task=thread("t").apply{history=messagesJson(listOf(Message("user","原文",turnId="q",userTextLength=2),Message("assistant","**正文**")))}
  val events=listOf(Rows.Event().apply{id="q";kind="user";detail="原文"+REFERENCE_HEADING+"file.txt"},Rows.Event().apply{id="a";kind="assistant";detail="**正文**"})
  val state=mutableStateOf(WorkbenchUi(task=task,events=events));val calls=mutableListOf<String>()
  val actions=actions().copy(copyMessage={calls+="copy:$it"},forkFrom={calls+="fork:$it"},rewindConversation={id,files->calls+="rewind:$id:$files"},setDraft={state.value=state.value.copy(draft=it)})
  ui.setContent{MaterialTheme{ThreadView(state.value,actions,{})}}
  ui.waitUntil(5000){ui.onAllNodes(hasTestTag("message-action-rewind-a") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
  var previousRight:Float?=null
  for((action,label) in listOf("rewind" to "回退本轮","fork" to "从此处分支","copy" to "复制消息","edit" to "编辑消息")){
   val actionNode=ui.onNodeWithTag("message-action-$action-a")
   actionNode.assert(hasContentDescription(label))
   val target=with(ui.density){40.dp.toPx()};val glyph=with(ui.density){22.dp.toPx()}
   val bounds=actionNode.fetchSemanticsNode().boundsInRoot
   assertEquals(target,bounds.width,.6f)
   assertEquals(with(ui.density){48.dp.toPx()},bounds.height,.6f)
   if(previousRight!=null)assertEquals("Button hit areas should touch without a gap",0f,bounds.left-previousRight!!,.6f)
   previousRight=bounds.right
   assertEquals(glyph,ui.onNodeWithTag("message-action-glyph-$action-a",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot.width,.6f)
   ui.onNodeWithText(action).assertDoesNotExist()
  }
  fun click(action:String){ui.onNodeWithTag("message-action-$action").performClick()}
  click("edit-q");assertEquals("原文",state.value.draft);click("edit-a");assertEquals("**正文**",state.value.draft)
  click("copy-a");click("fork-a");click("rewind-a")
  ui.onNodeWithTag("rewind-confirmation").assertExists()
  assertEquals(listOf("copy:**正文**","fork:a"),calls)
  ui.onNodeWithTag("cancel-rewind").performClick();click("rewind-a")
  ui.onNodeWithTag("confirm-rewind").performClick()
  assertEquals(listOf("copy:**正文**","fork:a","rewind:q:false"),calls)
 }
 @Test fun composerSwitchesBetweenModelsAndOnlyOffersFourReasoningEfforts(){
  val profile=Rows.Profile().apply{id="p";name="API";model="model-a";modelsJson="[\"model-a\",\"model-b\"]";reasoningEffort="high"}
  val state=WorkbenchUi(profiles=listOf(profile),profileId="p",modelId="model-a")
  var selectedModel="";var selectedEffort=""
  val act=actions().copy(selectModel={_,m->selectedModel=m},selectEffort={selectedEffort=it})
  ui.setContent{MaterialTheme{ThreadView(state,act,{})}}
  ui.onNodeWithText("model-a").performClick()
  ui.onNodeWithText("model-b").assertDoesNotExist()
  ui.onNodeWithTag("model-provider-p").assertIsSelected().performClick()
  ui.onNodeWithTag("model-option-p-model-a").assertIsSelected()
  ui.onNodeWithText("model-b").performClick()
  ui.runOnIdle{assertEquals("model-b",selectedModel)}
  ui.onNodeWithTag("reasoning-effort-button").performClick()
  for(value in listOf("high","xhigh","max","ultra"))ui.onNodeWithTag("reasoning-effort-option-$value").assertExists()
  ui.onNodeWithTag("reasoning-effort-option-ultra").performClick()
  ui.runOnIdle{assertEquals("ultra",selectedEffort)}
 }
 @Test fun reviewLinkRemainsActionableWhileLongToolOutputIsFolded(){
  val task=Rows.Task().apply{id="t";state="WAITING_APPROVAL";prompt="查看修改"};val patch=Rows.Patch().apply{id="only-patch";taskId="t";path="src/Main.kt";status="PENDING"}
  val review=Rows.Event().apply{id="review";kind="patch";patchId=patch.id;status="WAITING_APPROVAL"};val reply=Rows.Event().apply{id="final";kind="assistant";detail="请审查补丁"}
  val state=WorkbenchUi(task=task,events=listOf(step("COMPLETED"),review,reply),patches=listOf(patch));var selected=""
  ui.setContent{MaterialTheme{ThreadView(state,actions(review={selected=it}),{})}}
  ui.onNodeWithTag("tool-output").assertDoesNotExist();ui.onNodeWithText("请审查补丁").assertExists()
  ui.onNodeWithTag("thread-change-only-patch").assertDoesNotExist()
  ui.onNodeWithTag("session-artifacts-pill").assertTextContains("1 文件变更 · 1 待审",substring=true).performClick()
  ui.onNodeWithTag("thread-change-only-patch").assertIsDisplayed().performClick()
  ui.runOnIdle{assertEquals("only-patch",selected)}
 }

 private fun thread(id:String)=Rows.Task().apply{this.id=id;projectId="p";prompt="会话 $id";state="COMPLETED"}
 @Test fun historyDeleteCanBeCancelledThenConfirmedOnExactlyOneRow(){
  val a=thread("a");val b=thread("b");val s=mutableStateOf(WorkbenchUi(tasks=listOf(a,b),task=a));val deleted=mutableListOf<String>()
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.light){ConversationHistoryView(s.value,{},{t->deleted+=t.id;s.value=s.value.copy(tasks=s.value.tasks.filterNot{it.id==t.id},task=b)},{})}}
  ui.onNodeWithTag("delete-thread-a").performClick();ui.onNodeWithTag("delete-confirmation-a").assertExists();assertTrue(deleted.isEmpty());ui.onNodeWithTag("cancel-delete-a").performClick();ui.onNodeWithTag("open-thread-a").assertExists()
  ui.onNodeWithTag("delete-thread-a").performClick();ui.onNodeWithTag("confirm-delete-a").performClick();ui.onNodeWithTag("open-thread-a").assertDoesNotExist();ui.onNodeWithTag("open-thread-b").assertExists();ui.runOnIdle{assertEquals(listOf("a"),deleted)}
 }
 @Test fun runningConversationCannotBeDeletedFromHistory(){val a=thread("live");ui.setContent{MaterialTheme(colorScheme=MacaronPalette.dark){ConversationHistoryView(WorkbenchUi(tasks=listOf(a),runningId=a.id),{},{fail("running thread deleted")},{})}};ui.onNodeWithTag("delete-thread-live").assertIsNotEnabled();ui.onNodeWithText("确认删除").assertDoesNotExist()}
 @Test fun targetModeDialogSavesAndClearsAValidatedGoal(){
  val saved=mutableStateOf("");val visible=mutableStateOf(true)
  ui.setContent{MaterialTheme(typography=WorkbenchTypography){if(visible.value)TargetModePane(saved.value,false,{saved.value=it},{saved.value=""},{visible.value=false})}}
  ui.onNodeWithTag("target-goal-input").performTextReplacement("实现离线目标模式并验证")
  ui.onNodeWithTag("target-save").performClick();ui.runOnIdle{assertEquals("实现离线目标模式并验证",saved.value);assertFalse(visible.value)}
  ui.runOnIdle{visible.value=true}
  ui.onNodeWithTag("target-clear").performClick();ui.runOnIdle{assertEquals("",saved.value);assertFalse(visible.value)}
 }
 @Test fun targetGoalCardKeepsTheObjectiveVisibleAndEditable(){
  var clicked=false
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.scheme(0,false),typography=WorkbenchTypography){TargetGoalCard("实现离线目标模式并验证",{clicked=true})}}
  ui.onNodeWithText("目标推进中").assertExists();ui.onNodeWithText("实现离线目标模式并验证").assertExists();ui.onNodeWithTag("target-edit").performClick();ui.runOnIdle{assertTrue(clicked)}
 }
 @Test fun targetModeShowsAGoalFirstEmptyStateAndSidebarOwnsNewConversation(){
  var chat=false;var goal=""
  val project=Rows.Project().apply{id="home";name="主目录"}
  val state=mutableStateOf(WorkbenchUi(project=project,profiles=listOf(Rows.Profile().apply{id="api";model="fixture"})))
  val act=actions().copy(newConversation={chat=true},setDraft={state.value=state.value.copy(draft=it)},setTargetGoal={goal=it;state.value=state.value.copy(targetGoal=it)})
  ui.setContent{MaterialTheme(typography=WorkbenchTypography){ThreadView(state.value,act,{})}}
  ui.onNodeWithText("从一个目标开始").assertDoesNotExist();ui.onNodeWithText("了解项目").assertDoesNotExist();ui.onNodeWithTag("thread-actions-menu").assertDoesNotExist()
  ui.onNodeWithTag("composer-tools").performClick();ui.onNodeWithTag("target-entry-toggle").performClick();ui.onNodeWithTag("target-entry-hint").assertExists()
  ui.onNodeWithContentDescription("会话输入").performTextInput("实现离线同步")
  ui.onNodeWithContentDescription("开始推进目标").performClick()
  ui.runOnIdle{assertEquals("实现离线同步",goal);assertEquals("实现离线同步",state.value.draft);assertFalse(chat)}
 }
 @Test fun sidebarPromotesActiveWorkspaceAndHidesUnrelatedProjects(){
  val home=Rows.Project().apply{id=dev.andcode.workbench.data.DirectoryScope.HOME_ID;name="主目录"}
  val active=Rows.Project().apply{id="repo";name="AndCode"}
  val task=thread("recent").apply{projectId="repo"}
  var opened="";var started=false;var picker=0
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.scheme(1,false),typography=WorkbenchTypography){WorkbenchSidebar(
   WorkbenchUi(projects=listOf(home,active),project=active,recentTasks=listOf(task),task=task),Modifier.fillMaxHeight(),{started=true},
   {opened=it.id},{picker++},{},{},{},onFiles={opened="files"})}}
  ui.onNodeWithTag("sidebar-new-chat").assertExists().performClick()
  ui.onNodeWithTag("sidebar-current-workspace").assertTextContains("AndCode")
  ui.onNodeWithText("主目录").assertDoesNotExist();ui.onNodeWithText("管理工作区").assertDoesNotExist()
  ui.onNodeWithTag("sidebar-current-workspace").performClick()
  ui.runOnIdle{assertTrue(started);assertEquals(1,picker)}
  ui.onNodeWithTag("sidebar-workspace-files").performClick();ui.runOnIdle{assertEquals("files",opened)}
  ui.onNodeWithText("项目").assertDoesNotExist();ui.onNodeWithText("最近会话").assertExists()
  ui.onNodeWithTag("sidebar-phone-files").assertExists();ui.onNodeWithTag("sidebar-settings").assertExists()
 }
 @Test fun sidebarCanReachPickerWithoutProjectAndScrollPastFiveChats(){
  val recent=(1..10).map{thread("r$it")};var opened="";var requests=0
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.dark){WorkbenchSidebar(
   WorkbenchUi(recentTasks=recent),Modifier.width(300.dp).fillMaxHeight(),{},{opened=it.id},{requests++},{},{},{})}}
  ui.onNodeWithTag("sidebar-current-workspace").assertTextContains("切换工作区").performClick()
  ui.onNodeWithTag("sidebar-list").performScrollToNode(hasTestTag("open-thread-r10"))
  ui.onNodeWithTag("open-thread-r10").performClick()
  ui.onNodeWithTag("sidebar-phone-files").assertIsDisplayed();ui.onNodeWithTag("sidebar-settings").assertIsDisplayed()
  ui.runOnIdle{assertEquals(1,requests);assertEquals("r10",opened)}
 }
 @Test fun goalMilestonesRemainFoldedUntilRequestedAndExposeEvidence(){
  val steps=listOf(GoalStep("读取入口","completed","已检查 Main.kt"),GoalStep("修改实现","in_progress"),GoalStep("运行测试"))
  ui.setContent{MaterialTheme(typography=WorkbenchTypography){TargetGoalCard("实现登录目标",{},steps=steps)}}
  ui.onNodeWithText("目标步骤 1 / 3").assertExists();ui.onNodeWithTag("target-milestones").assertDoesNotExist()
  ui.onNodeWithTag("target-goal-card").performClick();ui.onNodeWithText("读取入口").assertExists();ui.onNodeWithText("已检查 Main.kt").assertExists()
  ui.onNodeWithTag("target-goal-card").performClick();ui.onNodeWithTag("target-milestones").assertDoesNotExist()
 }
 @Test fun goalEditorKeepsRunningTargetsReadOnly(){
  ui.setContent{MaterialTheme(typography=WorkbenchTypography){TargetModePane("保持当前目标",true,{fail("running goal changed")},{fail("running goal cleared")},{})}}
  ui.onNodeWithTag("target-goal-input").assertIsNotEnabled();ui.onNodeWithTag("target-save").assertIsNotEnabled();ui.onNodeWithTag("target-clear").assertIsNotEnabled()
 }
 @Test fun paletteCardsPreviewColorsAndSelectOnePreset(){
  var selected=-1
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.scheme(0,false),typography=WorkbenchTypography){PalettePresetCard(MacaronPalette.presets[3],3,false,{selected=it})}}
  ui.onNodeWithText("浅橙 · 浅粉").performClick();ui.runOnIdle{assertEquals(3,selected)}
 }
 @Test fun interfaceTypographyUsesHeavierWeightsForReadability(){
  assertEquals(FontWeight.SemiBold,WorkbenchTypography.bodyLarge.fontWeight)
  assertEquals(FontWeight.SemiBold,WorkbenchTypography.bodyMedium.fontWeight)
  assertEquals(FontWeight.Bold,WorkbenchTypography.titleLarge.fontWeight)
  assertEquals(FontWeight.SemiBold,WorkbenchTypography.headlineSmall.fontWeight)
 }
 @Test fun slashSuggestionsContainOneShortLineAndNoSubtitles(){
  val state=mutableStateOf(WorkbenchUi(draft="/compact"))
  ui.setContent{
   val density=LocalDensity.current
   androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides androidx.compose.ui.unit.Density(density.density,1.3f)){
    MaterialTheme(typography=WorkbenchTypography){Box(Modifier.width(320.dp).height(360.dp)){ThreadView(state.value,actions(),{},imeInsets=WindowInsets(0,0,0,0))}}
   }
  }
  for(command in WorkbenchCommands.all){
   ui.runOnIdle{state.value=state.value.copy(draft=command.name)}
   val row=ui.onNodeWithTag("slash-command-${command.name.removePrefix("/")}",useUnmergedTree=true)
   row.onChildren().assertCountEquals(1)
   row.assertHeightIsAtLeast(48.dp)
   val layouts=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
   ui.onNodeWithText(command.name+" · "+command.title,useUnmergedTree=true)
    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult){it(layouts)}
   assertEquals(1,layouts.single().lineCount)
   assertFalse(layouts.single().hasVisualOverflow)
  }
 }
 @Test fun sendingFromOlderHistoryReturnsToTheLatestMessage(){
  fun message(id:String,kind:String,text:String)=Rows.Event().apply{this.id=id;this.kind=kind;detail=text;status="COMPLETED"}
  val events=(0 until 16).flatMap{listOf(message("u$it","user","older user $it"),message("a$it","assistant","older reply $it"))}
  val state=mutableStateOf(WorkbenchUi(task=thread("scroll"),events=events))
  ui.setContent{MaterialTheme{ThreadView(state.value,actions(),{})}}
  ui.onNodeWithTag("chat-transcript").performScrollToIndex(31)
  ui.runOnIdle{state.value=state.value.copy(events=events+message("latest-user","user","latest sent message"))}
  ui.waitForIdle()
  ui.onNodeWithText("latest sent message").assertIsDisplayed()
 }
 @Test fun singleLineCommandListRemainsScrollableAboveTheKeyboard(){
  val state=mutableStateOf(WorkbenchUi(draft="/"));val inset=mutableStateOf(0);val changes=mutableListOf<String>()
  val act=actions().copy(setDraft={changes+=it;state.value=state.value.copy(draft=it)},submitTask={fail("command sent as a message")})
  ui.setContent{MaterialTheme{Box(Modifier.width(320.dp).height(420.dp)){ThreadView(state.value,act,{},imeInsets=WindowInsets(0,0,0,inset.value))}}}
  for(pixels in listOf(0,80,160)){
   ui.runOnIdle{inset.value=pixels}
   for(command in WorkbenchCommands.all){
    val tag="slash-command-${command.name.removePrefix("/")}"
    ui.onNodeWithTag("slash-command-options").performScrollToNode(hasTestTag(tag))
    ui.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
   }
   val list=ui.onNodeWithTag("slash-command-list").fetchSemanticsNode().boundsInRoot
   val composer=ui.onNodeWithTag("composer-shell").fetchSemanticsNode().boundsInRoot
   assertTrue(list.top>=composer.top&&list.bottom<=composer.bottom)
  }
  ui.runOnIdle{inset.value=320}
  ui.onNodeWithTag("slash-command-list").assertDoesNotExist()
  ui.onNodeWithContentDescription("会话输入").assertTextContains("/")
  ui.runOnIdle{inset.value=160}
  ui.onNodeWithTag("slash-command-options").performScrollToNode(hasTestTag("slash-command-help"))
  ui.onNodeWithTag("slash-command-help").performClick()
  ui.runOnIdle{assertEquals(listOf("","/"),changes)}
 }
 @Test fun slashCompactAndForkAreLocalActionsAndNeverSentAsChatMessages(){
  val task=thread("commands");val state=mutableStateOf(WorkbenchUi(task=task,draft="/compact"));var compact=0;var fork=0;var sent=0
  val act=actions().copy(setDraft={state.value=state.value.copy(draft=it)},compactContext={compact++},forkConversation={fork++},submitTask={sent++})
  ui.setContent{MaterialTheme{ThreadView(state.value,act,{})}}
  ui.onNodeWithTag("slash-command-compact").performClick();ui.runOnIdle{assertEquals(1,compact);assertEquals("",state.value.draft);state.value=state.value.copy(draft="/fork")}
  ui.onNodeWithContentDescription("运行命令").performClick();ui.runOnIdle{assertEquals(1,fork);assertEquals(0,sent)}
 }
 @Test fun slashGoalEntersComposerModeAndPlainTextBecomesTheGoalPrompt(){
  val state=mutableStateOf(WorkbenchUi(draft="/goal"));var goal="";var submitted=0
  val act=actions().copy(setDraft={state.value=state.value.copy(draft=it)},setTargetGoal={goal=it},submitTask={submitted++})
  ui.setContent{MaterialTheme{ThreadView(state.value,act,{})}}
  ui.onNodeWithTag("slash-command-goal").performClick()
  ui.onNodeWithTag("target-entry-hint").assertExists()
  state.value=state.value.copy(draft="修复离线同步")
  ui.runOnIdle{}
  ui.onNodeWithContentDescription("开始推进目标").performClick()
  ui.runOnIdle{assertEquals("修复离线同步",goal);assertEquals("修复离线同步",state.value.draft);assertEquals(1,submitted)}
 }
 @Test fun enteringGoalFromNormalComposerSendsSameTextAndEnablesGoalMode(){
  val state=mutableStateOf(WorkbenchUi(draft="修复离线同步"));var goal="";var prompt=""
  val act=actions().copy(setTargetGoal={goal=it},submitTask={prompt=state.value.draft})
  ui.setContent{MaterialTheme{ThreadView(state.value,act,{})}}
  ui.onNodeWithTag("composer-tools").performClick();ui.onNodeWithTag("target-entry-toggle").performClick()
  ui.onNodeWithContentDescription("开始推进目标").performClick()
  ui.runOnIdle{assertEquals("修复离线同步",goal);assertEquals(goal,prompt)}
 }
 @Test fun installedFontsCanBeSelectedRemovedAndRestoredWithoutDescriptionClutter(){
  var selected="";var removed="";var installs=0;var defaults=0
  val state=WorkbenchUi(installedFonts=listOf(InstalledInterfaceFont("/private/font.ttf","我的字体")),fontPath="/private/font.ttf",fontName="我的字体")
  ui.setContent{MaterialTheme(typography=WorkbenchTypography){Column{InterfaceFontSettings(state,{selected=it},{defaults++},{removed=it},{installs++})}}}
  ui.onNodeWithText("我的字体").performClick();ui.onNodeWithText("移除").performClick();assertEquals("",removed);ui.onNodeWithTag("cancel-remove-font").performClick();ui.onNodeWithText("移除").performClick();ui.onNodeWithTag("confirm-remove-font").performClick();ui.onNodeWithTag("font-default").performClick();ui.onNodeWithTag("install-font").performClick()
  ui.onNodeWithText("全局界面字体",substring=true).assertDoesNotExist();ui.runOnIdle{assertEquals("/private/font.ttf",selected);assertEquals(selected,removed);assertEquals(1,defaults);assertEquals(1,installs)}
 }
 @Test fun rewindPaneOffersOnlyCurrentContextUserTurns(){
  val task=thread("rewind").apply{history=messagesJson(listOf(Message("user","first"),Message("assistant","reply"),Message("user","second"),Message("assistant","reply2")))}
  val first=Rows.Event().apply{id="first";kind="user";detail="first"};val second=Rows.Event().apply{id="second";kind="user";detail="second"};var selected=""
  ui.setContent{MaterialTheme{RewindPane(WorkbenchUi(task=task,events=listOf(first,second)),{id,_->selected=id},{})}}
  ui.onNodeWithTag("rewind-event-second").performClick();ui.runOnIdle{assertEquals("",selected)};ui.onNodeWithTag("cancel-rewind").performClick();ui.onNodeWithTag("rewind-event-second").performClick();ui.onNodeWithTag("confirm-rewind").performClick();ui.runOnIdle{assertEquals("second",selected)}
 }
 @Test fun recentConversationsHaveTheSameTwoStepDeletionAndNoMarketingCopy(){val a=thread("recent");val p=Rows.Project().apply{id="p";name="样例";copyStatus="私有工作副本"};var clicked=""
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.light){Column{WorkbenchTitle(null);HomeScreen(WorkbenchUi(projects=listOf(p),recentTasks=listOf(a)),false,{fail("unexpected conversation open")},{clicked=it.id},{})}}}
  for(text in listOf("项目与会话","私有工作副本","你的移动编程工作台"))ui.onNodeWithText(text).assertDoesNotExist();ui.onNodeWithTag("delete-thread-recent").performScrollTo().performClick();ui.onNodeWithTag("confirm-delete-recent").performClick();ui.runOnIdle{assertEquals(a.id,clicked)}
 }
 @Test fun pickerNavigatesWithoutAttachingDirectoriesAndRetainsBothFiles(){
  var result=listOf<String>()
  val loader:ReferenceLoader={folder,_->if(folder.isEmpty())listOf(FileHit("data",true),FileHit("p.pdf")) else listOf(FileHit("data/a.xlsx"))}
  ui.setContent{MaterialTheme{ReferencePicker(WorkbenchUi(),{result=it},{},load=loader)}}
  ui.onNodeWithTag("reference:p.pdf").performClick();ui.onNodeWithTag("reference-dir:data").performClick()
  ui.onNodeWithTag("reference:data/a.xlsx").performClick();ui.onNodeWithTag("reference-up").performClick()
  ui.onNodeWithTag("apply-references").performClick();assertEquals(listOf("p.pdf","data/a.xlsx"),result)
 }
 @Test fun filePickerFiltersFullPathsAndAddsChipsWithoutSending(){val s=mutableStateOf(WorkbenchUi(files=listOf("src/Main.kt","tests/Main.kt","docs/guide.md"),draft="解释入口"));val act=actions(refs={r->s.value=s.value.copy(references=r)})
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.light){ThreadView(s.value,act,{})}}
  ui.onNodeWithTag("composer-tools").performClick();ui.onNodeWithTag("reference-button").performClick();ui.onNodeWithTag("reference-search").performTextReplacement("tests/");ui.waitUntil(5000){ui.onAllNodesWithTag("reference:src/Main.kt").fetchSemanticsNodes().isEmpty()};ui.onNodeWithTag("reference:tests/Main.kt").performClick();ui.onNodeWithTag("apply-references").performClick();ui.onNodeWithContentDescription("移除引用：tests/Main.kt").assertExists();ui.onNodeWithContentDescription("会话输入").assertTextContains("解释入口");ui.runOnIdle{assertEquals(listOf("tests/Main.kt"),s.value.references)}
 }
 @Test fun cancellingFilePickerLeavesPriorSelectionAndDraftAlone(){val s=WorkbenchUi(files=listOf("a.kt","b.kt"),references=listOf("a.kt"),draft="保留");ui.setContent{MaterialTheme(colorScheme=MacaronPalette.dark){ThreadView(s,actions(refs={fail("cancel changed references")}),{})}};ui.onNodeWithTag("composer-tools").performClick();ui.onNodeWithTag("reference-button").performClick();ui.onNodeWithTag("reference:b.kt").performClick();ui.onNodeWithText("取消").performClick();ui.onNodeWithContentDescription("移除引用：a.kt").assertExists();ui.onNodeWithContentDescription("移除引用：b.kt").assertDoesNotExist()}
 @Test fun searchHistoryFiltersRowsWithoutOpeningOrDeleting(){val a=thread("apple");val b=thread("plum");ui.setContent{MaterialTheme(colorScheme=MacaronPalette.light){ConversationHistoryView(WorkbenchUi(tasks=listOf(a,b)),{fail()},{fail()},{})}};ui.onNodeWithTag("history-query").performTextReplacement("PLUM");ui.onNodeWithTag("open-thread-apple").assertDoesNotExist();ui.onNodeWithTag("open-thread-plum").assertExists()}

 @Test fun absolutePhoneZipPathIsAUserMessageNotASlashCommand(){
  val snapshot=WorkbenchUi(draft="/storage/emulated/0/Documents/资料.zip")
  var submitted=0;var notice=""
  val act=actions().copy(submitTask={submitted++},notify={notice=it})
  ui.setContent{MaterialTheme{ThreadView(snapshot,act,{})}}
  ui.onNodeWithTag("slash-command-list").assertDoesNotExist()
  ui.onNodeWithContentDescription("会话输入").assertExists()
  ui.onNodeWithContentDescription("发送").performClick()
  ui.runOnIdle{assertEquals(1,submitted);assertTrue(notice.isEmpty())}
 }
 @Test fun promptConfigurationDoesNotBecomeASlashCommand(){
  val state=mutableStateOf(WorkbenchUi(draft="/prompt"));var notice=""
  val act=actions().copy(setDraft={state.value=state.value.copy(draft=it)},notify={notice=it})
  ui.setContent{MaterialTheme{ThreadView(state.value,act,{})}}
  ui.onNodeWithTag("slash-command-list").assertDoesNotExist()
  ui.onNodeWithTag("context-usage").assertHasClickAction()
  ui.onNodeWithTag("window-field").assertDoesNotExist()
  ui.onNodeWithContentDescription("运行命令").performClick()
  ui.runOnIdle{assertTrue(notice.contains("未知命令"))}
  ui.onNodeWithTag("system-prompt-input").assertDoesNotExist()
  ui.onNodeWithTag("settings-system-prompt-entry").assertDoesNotExist()
 }
 @Test fun diffReviewGroupsByFileAndKeepsActionsOnExactRevision(){
  fun patch(key:String,at:Long,old:String,new:String,phase:String)=Rows.Patch().apply{
   id=key;created=at;path="movie.go";projectId="proj";taskId="original";before=old;after=new;status=phase
  }
  val first=patch("first",1,"start\n","middle\n","APPLIED")
  val last=patch("last",2,"middle\n","finish\n","PENDING")
  val state=mutableStateOf(WorkbenchUi(project=Rows.Project().apply{id="proj"},patches=listOf(last,first)))
  val book=ReviewNotes();var applied="";var undone=""
  fun show(id:String){state.value=state.value.copy(reviewPatchId=id)}
  ui.setContent{MaterialTheme{ChangesView(state.value,book,::show,{show("")},{},{applied=it},{fail()},{undone=it})}}
  ui.onAllNodesWithText("movie.go",useUnmergedTree=true).assertCountEquals(1)
  ui.onNodeWithText("2 次修改",useUnmergedTree=true).assertExists()
  ui.onNodeWithText("待审查 1").performClick();ui.onNodeWithTag("review-file-last").performClick()
  fun waitText(text:String){ui.waitUntil(8000){ui.onAllNodesWithText(text,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}}
  waitText("start");waitText("finish");ui.onNodeWithText("middle",useUnmergedTree=true).assertDoesNotExist()
  ui.onNodeWithTag("review-line-0-1").assertHasNoClickAction();ui.onNodeWithText("应用").assertDoesNotExist()
  ui.onNodeWithTag("review-history").performClick();ui.onNodeWithTag("review-history-first").performClick();waitText("middle")
  ui.onNodeWithText("撤销 AI 修改").performClick();ui.runOnIdle{assertEquals("",undone)}
  ui.onNodeWithText("取消").performClick();ui.onNodeWithText("累计改动").performClick()
  ui.onNodeWithTag("review-current").performClick();waitText("finish");waitText("middle")
  ui.onNodeWithTag("review-line-0-1").performClick();ui.onNodeWithTag("review-note").performTextReplacement("保留格式")
  ui.onNodeWithText("保存评语").performClick();ui.runOnIdle{assertNotNull(book.get(last));assertNull(book.get(first))}
  ui.onNodeWithText("应用").performClick();ui.runOnIdle{assertEquals("",applied)}
  ui.onAllNodesWithText("应用").onLast().performClick();ui.runOnIdle{assertEquals("last",applied)}
 }
 @Test fun diffReviewCollectsEditsAcrossFilesAndPreviewsBeforeHandoff(){
  val project=Rows.Project().apply{id="proj"}
  fun patch(name:String)=Rows.Patch().apply{id=name;projectId="proj";taskId="original";path="$name.kt";before="a\nb\nc\n";after="a\nB\nc\n"}
  val state=mutableStateOf(WorkbenchUi(project=project,task=thread("unrelated"),patches=listOf(patch("A"),patch("B")),reviewPatchId="A"))
  val book=ReviewNotes();var submitted=""
  fun show(id:String){state.value=state.value.copy(reviewPatchId=id)}
  ui.setContent{MaterialTheme{ChangesView(state.value,book,::show,{show("")},{submitted=reviewPrompt(it.first().owner,it,state.value.patches)},{fail("不应应用")},{fail("不应拒绝")},{fail("不应撤销")})}}
  fun clickRow(id:String){
   val tag="review-line-$id"
   ui.waitUntil(8000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
   ui.onNodeWithTag(tag).performClick()
  }
  fun comment(id:String,body:String){clickRow(id);ui.onNodeWithTag("review-note").performTextReplacement(body);ui.onNodeWithText("保存评语").performClick()}
  comment("2-0","请保留这里")
  comment("0-2","先检查空值")
  comment("0-2","再加边界条件")
  clickRow("2-0");ui.onNodeWithText("删除评语").performClick()
  ui.onNodeWithTag("review-back").performClick();ui.onNodeWithText("1 条评语待整理").assertExists()
  ui.onNodeWithTag("review-file-B").performClick();comment("2-0","旧逻辑要保留")
  ui.onNodeWithTag("review-summary").performClick();ui.onNodeWithText("审查意见 · 2 条待处理").assertExists();ui.runOnIdle{assertEquals("",submitted)}
  ui.onNodeWithTag("review-prepare").performClick()
  ui.runOnIdle{assertTrue(submitted.contains("A.kt") && submitted.contains("B.kt"));assertTrue(submitted.contains("再加边界条件"));assertTrue(submitted.contains("旧逻辑要保留"));assertFalse(submitted.contains("先检查空值"))}
 }
 @Test fun diffReviewRefreshesWhenSamePatchIdIsRevised(){
  fun patch(text:String)=Rows.Patch().apply{id="1";projectId="proj";taskId="t";path="f";after=text}
  val project=Rows.Project().apply{id="proj"};val book=ReviewNotes();val p=patch("v1")
  val s=mutableStateOf(WorkbenchUi(project=project,patches=listOf(p),reviewPatchId=p.id))
  book.edit(p,ReviewLine(null,1),"旧评语")
  ui.setContent{MaterialTheme{ChangesView(s.value,book,{},{},{},{},{},{})}}
  ui.onNodeWithTag("review-summary").assertExists()
  ui.runOnIdle{s.value=s.value.copy(patches=listOf(patch("v2")))}
  ui.waitUntil(8000){ui.onAllNodesWithText("v2",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithTag("review-summary").assertDoesNotExist();ui.onNodeWithText("v1",useUnmergedTree=true).assertDoesNotExist()
  ui.runOnIdle{s.value=s.value.copy(runningId="t")};ui.onNodeWithTag("review-line-0-1").assertHasNoClickAction()
 }
 @Test fun persistentModeIsOptInAndCanBeClosedFromComposer(){
  val state=mutableStateOf(WorkbenchUi(project=Rows.Project()))
  val act=actions().copy(setPersistentMode={state.value=state.value.copy(persistentMode=it)})
  ui.setContent{MaterialTheme{ThreadView(state.value,act,{})}}
  ui.onNodeWithTag("composer-tools").performClick();ui.onNodeWithTag("persistent-mode-toggle").performClick()
  ui.onNodeWithTag("persistent-mode-hint").assertIsDisplayed().performClick()
  ui.onNodeWithTag("persistent-mode-hint").assertDoesNotExist()
 }
 @Test fun persistentModeCanBeClosedWhileTaskRuns(){
  val task=thread("persistent-running").apply{state="RUNNING"}
  val state=mutableStateOf(WorkbenchUi(project=Rows.Project(),task=task,persistentMode=true,runningId=task.id))
  val act=actions().copy(setPersistentMode={state.value=state.value.copy(persistentMode=it)})
  ui.setContent{MaterialTheme{ThreadView(state.value,act,{})}}
  ui.onNodeWithTag("composer-tools").performClick()
  ui.onNodeWithTag("persistent-mode-toggle").assertIsEnabled().performClick()
  ui.runOnIdle{assertFalse(state.value.persistentMode)}
 }
 @Test fun planModeIsExplicitAndDisplaysItsReadOnlyBoundary(){
  val state=mutableStateOf(WorkbenchUi(project=Rows.Project(),draft="检查认证模块"));var mode=false
  val act=actions().copy(setPlanMode={mode=it;state.value=state.value.copy(planMode=it)})
  ui.setContent{MaterialTheme{ThreadView(state.value,act,{})}}
  ui.onNodeWithTag("composer-tools").performClick();ui.onNodeWithTag("plan-mode-toggle").performClick()
  ui.onNodeWithTag("plan-mode-hint").assertExists()
  ui.onNodeWithText("计划 · 只读  ×").assertExists()
  ui.onNodeWithContentDescription("发送计划请求").assertExists()
  ui.onNodeWithTag("composer-tools").performClick();ui.onNodeWithTag("plan-mode-toggle").performClick()
  ui.onNodeWithTag("plan-mode-hint").assertDoesNotExist()
  ui.runOnIdle{assertFalse(mode)}
 }
 @Test fun composerShowsModelWithLargeFontAndKeepsModesInsidePlus(){
  val model="gpt-5.6"
  val profile=Rows.Profile().apply{id="p";this.model=model;reasoningEffort="ultra"}
  val state=WorkbenchUi(profiles=listOf(profile),modelId=model,profileId="p",fontScale=1.35f)
  ui.setContent{MaterialTheme(typography=workbenchTypography("",1.35f)){Box(Modifier.width(320.dp)){ThreadView(state,actions(),{})}}}
  ui.onNodeWithTag("plan-mode-toggle").assertDoesNotExist();ui.onNodeWithTag("target-entry-toggle").assertDoesNotExist()
  val layouts=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
  ui.onNodeWithText(model,useUnmergedTree=true).assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult){it(layouts)}
  val layout=layouts.single()
  assertFalse("model width=${layout.size.width}, text=${layout.multiParagraph.width}, overflowWidth=${layout.didOverflowWidth}, overflowHeight=${layout.didOverflowHeight}, lineEnd=${layout.getLineEnd(0,true)}",layout.hasVisualOverflow)
  ui.onNodeWithText("ultra").assertIsDisplayed();ui.onNodeWithTag("context-usage").assertIsDisplayed()
  ui.onNodeWithTag("composer-tools").performClick()
  listOf("引用文件","计划模式","设置目标").forEach{ui.onNodeWithText(it).assertIsDisplayed()}
 }
 @Test fun contextGridCanFocusCategoriesAndCombinesMatchingThresholds(){
  val state=WorkbenchUi(defaultPolicy=ContextPolicy(272000,true,95,2),usageTokens=5969,draft="保留草稿")
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.dark){ThreadView(state,actions(),{})}}
  ui.onNodeWithTag("context-usage").performClick();ui.onNodeWithTag("context-grid").assertIsDisplayed()
  ui.onNodeWithTag("context-percent").assertTextEquals("2%")
  ui.onNodeWithText("工具结果").assertDoesNotExist()
  ui.waitUntil(5000){ui.onAllNodesWithTag("context-part-0").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithTag("context-part-0").performClick();ui.onNodeWithTag("context-focus").assertIsDisplayed()
  ui.onNodeWithTag("context-part-0").performClick();ui.onNodeWithTag("context-focus").assertDoesNotExist()
  ui.onNodeWithTag("context-more").performClick();ui.onAllNodesWithText("258,400 · 95%").assertCountEquals(1)
  ui.onNodeWithTag("context-more").performClick();ui.onNodeWithText("258,400 · 95%").assertDoesNotExist()
 }
 @Test fun contextDetailsOpensLocallyAndShowsThresholdAndProviderUsage(){
  val t=thread("context").apply{model="m";profileId="p"}
  val state=mutableStateOf(WorkbenchUi(task=t,modelId="m",profileId="p",draft="/context",usageTokens=194000,contextTokensExact=true))
  val act=actions().copy(setDraft={state.value=state.value.copy(draft=it)},submitTask={fail("详情命令不应发送")})
  ui.setContent{MaterialTheme{ThreadView(state.value,act,{})}}
  ui.onNodeWithTag("slash-command-context").performClick()
  ui.onNodeWithTag("context-details").assertExists()
  ui.onNodeWithTag("context-grid").assertIsDisplayed()
  ui.onNodeWithText("194K / 272K tokens").assertExists()
  ui.onNodeWithText("上次请求 · 服务端").assertExists()
  ui.onNodeWithText("217,600 · 80%").assertDoesNotExist()
  ui.onNodeWithTag("context-more").performClick()
  ui.onNodeWithText("217,600 · 80%").assertExists()
  ui.onNodeWithText("258,400 · 95%").assertExists()
  ui.onNodeWithText("压缩上下文").performClick()
  ui.onNodeWithTag("context-details").assertDoesNotExist()
  ui.onNodeWithTag("context-usage").performClick()
  ui.onNodeWithTag("context-details").assertExists()
  ui.runOnIdle{assertEquals("",state.value.draft)}
 }
 @Test fun compactCommandPassesTheFocusWithoutSubmittingAChatTurn(){
  val state=mutableStateOf(WorkbenchUi(task=thread("context"),draft="/compact 保留接口决策"));var focus=""
  val act=actions().copy(setDraft={state.value=state.value.copy(draft=it)},submitTask={fail("压缩命令不应发送")},compactContext={focus=it})
  ui.setContent{MaterialTheme{ThreadView(state.value,act,{})}}
  ui.onNodeWithTag("slash-command-compact").performClick()
  ui.runOnIdle{assertEquals("保留接口决策",focus);assertEquals("",state.value.draft)}
 }
 @Test fun inkSettingsCompactAtLargeFontAndOpenAllSections(){
  val pages=mutableListOf<String>()
  val profiles=List(16){index->Rows.Profile().apply{id="p$index";name="Provider $index"}}
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.dark,typography=workbenchTypography("",1.4f)){
   Box(Modifier.width(320.dp)){SettingsIndex(WorkbenchUi(profiles=profiles,profileId="p7")){pages.add(it)}}
  }}
  ui.onNodeWithText("16 个连接 · 当前 Provider 7").assertExists()
  ui.onNodeWithText("Provider 12").assertDoesNotExist()
  for(text in listOf("主题、字体与背景","手机操作、截图、后台 curl","本机环境与命令运行端"))ui.onNodeWithText(text).assertDoesNotExist()
  val expected=listOf("模型连接","系统提示词","上下文","外观","编程环境","运行诊断 / 刷新率")
  expected.forEach{ui.onNodeWithText(it).performScrollTo().performClick()}
  ui.runOnIdle{assertEquals(expected,pages)}
 }
 @Test fun inkConnectionsFindByModelOrAddressAndKeepActions(){
  val profiles=List(16){i->Rows.Profile().apply{id="p$i";name="Node $i";model="m$i";baseUrl="https://host$i.test";modelsJson="[\"m$i\",\"alias$i\"]"}}
  val q=mutableStateOf("");var action=""
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.light){ConnectionList(WorkbenchUi(profiles=profiles),q.value,{q.value=it},androidx.compose.foundation.lazy.rememberLazyListState(),{action="import"},{action=it?.id?:"new"},{id,m->action="$id:$m"},{action="remove"})}}
  ui.onNodeWithTag("connection-query").performTextReplacement("ALIAS15")
  ui.onNodeWithText("Node 15").assertIsDisplayed();ui.onNodeWithText("Node 0").assertDoesNotExist()
  ui.onNodeWithTag("connection-select-p15").performClick()
  ui.onNodeWithTag("connection-model-p15-m15").assertDoesNotExist()
  ui.runOnIdle{assertEquals("",action)}
  ui.onNodeWithTag("connection-model-p15-alias15").assertIsDisplayed().performClick()
  ui.runOnIdle{assertEquals("p15:alias15",action)}
  ui.onNodeWithTag("connection-edit-p15").performClick();ui.runOnIdle{assertEquals("p15",action)}
  ui.onNodeWithTag("connection-query").performTextReplacement("host12.test")
  ui.onNodeWithTag("connection-select-p12").performClick();ui.runOnIdle{assertEquals("p15",action)}
  ui.onNodeWithTag("connection-model-p12-alias12").assertIsDisplayed()
  ui.onNodeWithTag("connection-model-p12-m12").performClick();ui.runOnIdle{assertEquals("p12:m12",action)}
  ui.onNodeWithContentDescription("清除搜索").performClick();ui.onNodeWithText("Node 0").assertExists()
  ui.onNodeWithTag("connection-import").performClick();ui.runOnIdle{assertEquals("import",action)}
  ui.onNodeWithTag("connection-add").performClick();ui.runOnIdle{assertEquals("new",action)}
 }
 @Test fun inkEveryGlyphRendersAndSidebarActionsStayDistinct(){
  var opened=""
  ui.setContent{MaterialTheme{Column{
   lightGlyphAssets.keys.chunked(10).forEach{line->Row{line.forEach{Glyph(it)}}}
   WorkbenchSidebar(WorkbenchUi(),Modifier.weight(1f),{},{},{},{opened="files"},{opened="settings"},{})
  }}}
  ui.onNodeWithTag("sidebar-phone-files").assertIsDisplayed().performClick();ui.runOnIdle{assertEquals("files",opened)}
  ui.onNodeWithTag("sidebar-settings").assertIsDisplayed().performClick();ui.runOnIdle{assertEquals("settings",opened)}
 }
 @Test fun settingsContainsOnePromptAndOneContextEditor(){
  var opens=0
  val state=WorkbenchUi()
  ui.setContent{MaterialTheme{Column{SystemPromptSettingsEntry("",{opens++});ContextSettings(state){_,_,_,_->}}}}
  ui.onAllNodesWithTag("settings-system-prompt-entry").assertCountEquals(1)
  ui.onAllNodesWithTag("window-field").assertCountEquals(1)
  ui.onNodeWithTag("settings-system-prompt-entry").performClick();ui.runOnIdle{assertEquals(1,opens)}
 }
 @Test fun globalContextSettingsIsTheOnlyContextWindowEditor(){
  val state=WorkbenchUi(profiles=listOf(Rows.Profile().apply{id="legacy";windowTokens=64000}),profileId="legacy",task=thread("legacy").apply{windowTokens=41000},defaultPolicy=ContextPolicy(272000,false,80,2))
  var saved=emptyList<Any>()
  ui.setContent{MaterialTheme{ContextSettings(state){window,auto,percent,recent->saved=listOf(window,auto,percent,recent)}}}
  ui.onNodeWithTag("window-field").assertTextContains("272000",substring=true)
  ui.onNodeWithTag("window-field").performTextReplacement("96k")
  ui.onNodeWithTag("save-global-context-policy").assertIsEnabled().performClick()
  ui.runOnIdle{assertEquals(listOf(96000,false,80,2),saved)}
 }
 @Test fun invalidContextConfigurationCannotBeSaved(){
  ui.setContent{MaterialTheme{ContextSettings(WorkbenchUi()){_,_,_,_->fail("invalid context saved")}}}
  ui.onNodeWithTag("window-field").performTextReplacement("bad")
  ui.onNodeWithTag("save-global-context-policy").assertIsNotEnabled()
  ui.onNodeWithTag("window-field").performTextReplacement("98304")
  ui.onNodeWithTag("save-global-context-policy").assertIsEnabled()
  ui.onNodeWithTag("context-threshold").performTextReplacement("96")
  ui.onNodeWithTag("save-global-context-policy").assertIsNotEnabled()
 }
 @Test fun contextConfigurationIsReadOnlyWhileARequestRuns(){
  ui.setContent{MaterialTheme{ContextSettings(WorkbenchUi(runningId="running")){_,_,_,_->fail("running context changed")}}}
  ui.onNodeWithTag("window-field").assertIsNotEnabled()
  ui.onNodeWithTag("context-threshold").assertIsNotEnabled()
  ui.onNodeWithTag("context-recent-turns").assertIsNotEnabled()
  ui.onNodeWithTag("save-global-context-policy").assertIsNotEnabled()
 }
 @Test fun sidebarOwnsHistoryAndChangesNavigation(){
  val project=Rows.Project().apply{id="p";name="项目";rootPath="/private/project"}
  var history=0;var changes=0
  ui.setContent{MaterialTheme{WorkbenchSidebar(WorkbenchUi(project=project),Modifier.fillMaxHeight(),{},{},{},{},{},{},onHistory={history++},onChanges={changes++})}}
  ui.onNodeWithTag("sidebar-history").performScrollTo().performClick()
  ui.onNodeWithTag("sidebar-changes").performScrollTo().performClick()
  ui.runOnIdle{assertEquals(1,history);assertEquals(1,changes)}
 }
 @Test fun promptCancelLeavesTheSavedInstructionAlone(){var saved=false;var closed=false
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.dark){SystemPromptPane("原约定",false,{_,_->saved=true},{closed=true})}}
  ui.onNodeWithTag("system-prompt-input").performTextReplacement("未保存修改");ui.onNodeWithText("取消").performClick();ui.runOnIdle{assertFalse(saved);assertTrue(closed)}
 }
 @Test fun promptIsReadOnlyWhileTheTurnIsRunning(){ui.setContent{MaterialTheme{SystemPromptPane("正在使用",true,{_,_->fail()},{})}};ui.onNodeWithTag("system-prompt-input").assertIsNotEnabled();ui.onNodeWithTag("save-system-prompt").assertIsNotEnabled()}
 @Test fun clearingPromptIsAnExplicitSaveWithEmptyValue(){var value="old";ui.setContent{MaterialTheme{SystemPromptPane("旧约定",false,{v,_->value=v},{})}};ui.onNodeWithText("清空").performClick();ui.runOnIdle{assertEquals("old",value)};ui.onNodeWithTag("save-system-prompt").performClick();ui.runOnIdle{assertEquals("",value)}}
 @Test fun legacyReadOnlyConversationHasNoDirectoryPrompt(){val p=Rows.Project().apply{id="browse-only";name="手机文件"};ui.setContent{MaterialTheme{ThreadView(WorkbenchUi(project=p),actions(),{})}};ui.onNodeWithText("只读会话").assertExists();ui.onNodeWithText("指定工作目录").assertDoesNotExist();ui.onNodeWithText("保存").assertDoesNotExist()}
 private fun listing(vararg hits:FileHit)=DeviceListing(hits.toList(),hits.size,hits.size,0,false,false)
 private fun browser(granted:Boolean=true,note:String="",list:suspend(String,String,String,Int)->DeviceListing={_,_,_,_->listing(FileHit("Code",true),FileHit("Download/note.kt"))},read:suspend(DeviceRef,Int,Int)->FilePage={_,_,_->FilePage("1: sample",10,1,1,false)},authorize:()->Unit={},attach:(String)->Unit={},importFile:(String)->Unit={},importProject:()->Unit={},selected:List<String> = emptyList(),copyPrefix:String?=null,copyFiles:List<String> = emptyList(),copy:(String)->Unit={}){
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.light){PhoneBrowser(granted,note,listOf(VolumeTab("primary","手机存储")),0,authorize,list,read,selected,copyPrefix,copyFiles,attach,copy,importFile,true,{},importProject=importProject)}}
 }
 @Test fun phoneBrowserRequestsPermissionBeforeEnumeratingAnything(){var request=0;browser(granted=false,list={_,_,_,_->fail("must not scan without permission");listing()},authorize={request++});ui.onNodeWithTag("phone-authorize").performClick();ui.runOnIdle{assertEquals(1,request)};ui.onNodeWithTag("phone-query").assertDoesNotExist()}
 @Test fun deniedPermissionOffersExplicitProjectImport(){var chosen=false;browser(granted=false,note="已拒绝",importProject={chosen=true});ui.onNodeWithText("已拒绝").assertExists();ui.onNodeWithText("仅选择工作目录").assertDoesNotExist();ui.onNodeWithText("导入外部项目").performClick();ui.runOnIdle{assertTrue(chosen)}}
 @Test fun phoneFilePreviewIsReadOnlyAndCanBeReferenced(){var attached="";browser(attach={attached=it});ui.waitUntil(5000){ui.onAllNodesWithTag("phone:Download/note.kt").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("phone:Download/note.kt").performClick();ui.waitUntil(5000){ui.onAllNodesWithText("1: sample").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithText("编辑").assertDoesNotExist();ui.onNodeWithText("保存").assertDoesNotExist();ui.onNodeWithTag("phone-attach").performClick();ui.runOnIdle{assertEquals(DeviceRef("primary","Download/note.kt").key,attached)}}
 @Test fun phonePreviewImportsOneFileWithoutSelectingDirectory(){
  var copied="";browser(importFile={copied=it},importProject={fail("unexpected project picker")})
  ui.waitUntil(5000){ui.onAllNodesWithTag("phone:Download/note.kt").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithText("指定工作目录").assertDoesNotExist();ui.onNodeWithTag("phone:Download/note.kt").performClick()
  ui.onNodeWithText("导入主目录").performClick();ui.runOnIdle{assertEquals(DeviceRef("primary","Download/note.kt").key,copied)}
 }
 @Test fun phoneDirectoryNavigationAndQueryStayWithinCurrentScope(){val calls=java.util.Collections.synchronizedList(mutableListOf<Pair<String,String>>());browser(list={_,path,q,_->calls+=path to q;if(path.isEmpty())listing(FileHit("Code",true)) else listing(FileHit("Code/Main.kt"))});ui.waitUntil(5000){ui.onAllNodesWithTag("phone:Code").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("phone:Code").performClick();ui.waitUntil(5000){ui.onAllNodesWithTag("phone:Code/Main.kt").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("phone-query").performTextReplacement("Main");ui.waitUntil(5000){calls.any{it==("Code" to "Main")}};ui.runOnIdle{assertTrue(calls.none{it.second=="Main"&&it.first!="Code"})}}
 @Test fun phonePreviewCanOpenAnAlreadyChosenWorkingCopy(){var path="";browser(copyPrefix=DeviceRef.PREFIX+"primary/Download/",copyFiles=listOf("note.kt"),copy={path=it});ui.waitUntil(5000){ui.onAllNodesWithTag("phone:Download/note.kt").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("phone:Download/note.kt").performClick();ui.onNodeWithText("打开工作副本").performClick();ui.runOnIdle{assertEquals("note.kt",path)}}
 @Test fun unreadablePhoneDirectoryShowsFailureRatherThanAnEmptyList(){browser(list={_,_,_,_->throw java.io.IOException("目录授权失效")});ui.waitUntil(5000){ui.onAllNodesWithText("无法列出文件").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithText("目录授权失效").assertExists();ui.onNodeWithText("没有可浏览的文件").assertDoesNotExist()}
 @Test fun phonePreviewFailureDisablesReference(){browser(read={_,_,_->throw IllegalArgumentException("不是 UTF-8 文本")});ui.waitUntil(5000){ui.onAllNodesWithTag("phone:Download/note.kt").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("phone:Download/note.kt").performClick();ui.waitUntil(5000){ui.onAllNodesWithText("无法预览").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("phone-attach").assertIsNotEnabled()}
 @Test fun contentSearchRendersGroupedClickableLineMatches(){val hit=CodeHit("src/Main.kt",21,5,"val needle = true");var clicked:CodeHit?=null;ui.setContent{MaterialTheme(colorScheme=MacaronPalette.dark){CodeResultsSheet(CodeResults("needle",listOf(hit),0,false,false),{clicked=it},{})}};ui.onNodeWithText("src/Main.kt").assertExists();ui.onNodeWithText("第 21 行 · 第 5 列").performClick();ui.runOnIdle{assertEquals(hit,clicked)}}

 @Test fun commandApprovalShowsExactCommandAndUploadsBeforeApproval(){
  var approved=false;var id=""
  ui.setContent{MaterialTheme{CommandApprovalDialog(CommandApproval("job","python3 -m unittest -v","src",3,2048,2,"http://127.0.0.1:8765","a".repeat(64))){value,allow->id=value;approved=allow}}}
  ui.onNodeWithText("python3 -m unittest -v").assertExists();ui.onNodeWithText("目录：src\n上传 3 个文件 · 2 KiB · 2 个候选补丁").assertExists();ui.onNodeWithText("批准本次").performClick();ui.runOnIdle{assertTrue(approved);assertEquals("job",id)}
 }
 @Test fun commandApprovalCanDenyWithoutExecution(){
  var result:Boolean?=null
  ui.setContent{MaterialTheme{CommandApprovalDialog(CommandApproval("job","make test",".",1,10,0)){_,allow->result=allow}}}
  ui.onNodeWithText("拒绝本轮命令").performClick();ui.runOnIdle{assertEquals(false,result)}
 }

 @Test fun retryBannerShowsFiniteAttemptAndRemainingWait(){ui.setContent{MaterialTheme{RuntimeBanner(RuntimeStatus(active=true,phase="等待重试 2/4",retryAt=System.currentTimeMillis()+4000))}};ui.onNodeWithText("等待重试 2/4",substring=true).assertExists();ui.onNodeWithText("秒后重试",substring=true).assertExists()}

 @Test fun localSetupOffersOnePreparationActionWithoutPairing(){
  var prepared=false
  ui.setContent{MaterialTheme{Column{LocalEnvironmentPanel(LocalEnvironmentState(supported=true),false,{prepared=true},{},{},{})}}}
  ui.onNodeWithText("准备编程环境").performClick();ui.runOnIdle{assertTrue(prepared)};ui.onNodeWithText("配对令牌").assertDoesNotExist()
 }
 @Test fun localSetupShowsInstalledToolsAndSelfCheck(){
  var checked=false
  ui.setContent{MaterialTheme{Column{LocalEnvironmentPanel(LocalEnvironmentState(supported=true,installed=true,androidReady=true,phase="就绪"),false,{}, {checked=true},{},{})}}}
  ui.onNodeWithText("Android 编译工具",substring=true).assertExists();ui.onNodeWithText("环境自检").performClick();ui.runOnIdle{assertTrue(checked)};ui.onNodeWithText("准备编程环境").assertDoesNotExist()
 }
 @Test fun sdkPreparationRequiresExplicitLicenseAcceptance(){
  var started=false
  ui.setContent{MaterialTheme{PrepareEnvironmentDialog(false,{}){android,accepted,_->started=android&&accepted}}}
  ui.onNodeWithText("开始准备").assertIsEnabled()
  ui.onAllNodes(isToggleable())[1].performClick();ui.onNodeWithText("开始准备").assertIsNotEnabled()
  ui.onAllNodes(isToggleable())[2].performClick();ui.onNodeWithText("开始准备").assertIsEnabled().performClick();ui.runOnIdle{assertTrue(started)}
 }
 @Test fun localCommandApprovalClearlyStaysOnThisPhone(){
  ui.setContent{MaterialTheme{CommandApprovalDialog(CommandApproval("job","python3 -m unittest",".",2,1024,1,LocalEnvironmentSpec.LOCAL_ENDPOINT,"a".repeat(64))){_,_->}}}
  ui.onNodeWithText("批准在手机上运行？").assertExists();ui.onNodeWithText("执行位置：这台手机 · 应用内编程环境").assertExists();ui.onNodeWithText("目录：.\n复制 2 个文件 · 1 KiB · 1 个候选补丁").assertExists()
 }
 @Test fun environmentDownloadCanBeStoppedFromSetupPanel(){
  var stopped=false
  ui.setContent{MaterialTheme{Column{LocalEnvironmentPanel(LocalEnvironmentState(supported=true,busy=true,phase="下载中",downloaded=1048576,total=2097152),true,{}, {},{},{stopped=true})}}}
  ui.onNodeWithText("已下载 1 MiB / 2 MiB").assertExists();ui.onNodeWithText("停止准备").performClick();ui.runOnIdle{assertTrue(stopped)}
 }

 @Test fun environmentPackageListIsCollapsedByDefaultAndLaterLinesDoNotOpenIt(){
  val state=mutableStateOf(LocalEnvironmentState(supported=true,busy=true,phase="安装基础工具",log="package-one"))
  ui.setContent{MaterialTheme{Column{LocalEnvironmentPanel(state.value,true,{}, {},{},{})}}}
  ui.onNodeWithText("安装基础工具").assertExists();ui.onNodeWithTag("environment-log-toggle").assertExists()
  ui.onNodeWithTag("environment-log-details").assertDoesNotExist();ui.onNodeWithText("package-one").assertDoesNotExist()
  ui.runOnIdle{state.value=state.value.copy(log="package-one\npackage-two")}
  ui.onNodeWithTag("environment-log-details").assertDoesNotExist()
 }
 @Test fun environmentLogCanBeInspectedWithinABoundedViewportAndManuallyCollapsed(){
  val source=(1..600).joinToString("\n"){"PACKAGE_$it"};var density=1f
  ui.setContent{MaterialTheme{density=LocalDensity.current.density;Column{LocalEnvironmentPanel(LocalEnvironmentState(supported=true,busy=true,log=source),true,{}, {},{},{})}}}
  ui.onNodeWithTag("environment-log-toggle").performClick()
  val details=ui.onNodeWithTag("environment-log-details").assertExists().fetchSemanticsNode().boundsInRoot
  assertTrue("Log viewport grew beyond 200dp",details.height<=200*density+1)
  ui.onNodeWithText("PACKAGE_600",substring=true).assertExists();ui.onNodeWithText("PACKAGE_1\n",substring=true).assertDoesNotExist()
  ui.onNodeWithTag("environment-log-toggle").performClick();ui.onNodeWithTag("environment-log-details").assertDoesNotExist()
 }
 @Test fun environmentDetailsStayOpenForUpdatesButAutomaticallyCollapseOnSuccess(){
  val state=mutableStateOf(LocalEnvironmentState(supported=true,busy=true,phase="下载中",log="first"))
  ui.setContent{MaterialTheme{Column{LocalEnvironmentPanel(state.value,state.value.busy,{}, {},{},{})}}}
  ui.onNodeWithTag("environment-log-toggle").performClick();ui.onNodeWithText("first").assertExists()
  ui.runOnIdle{state.value=state.value.copy(log="first\nsecond",phase="安装中")}
  ui.onNodeWithTag("environment-log-details").assertExists();ui.onNodeWithText("first\nsecond").assertExists()
  ui.runOnIdle{state.value=state.value.copy(busy=false,installed=true,phase="准备完成")}
  ui.onNodeWithText("准备完成").assertExists();ui.onNodeWithTag("environment-log-details").assertDoesNotExist()
  ui.onNodeWithTag("environment-log-toggle").performClick();ui.onNodeWithText("first\nsecond").assertExists()
 }
 @Test fun environmentFailureAndStopCollapseDetailsWhileTheErrorRemainsVisible(){
  val state=mutableStateOf(LocalEnvironmentState(supported=true,busy=true,log="PACKAGE_LOG"))
  ui.setContent{MaterialTheme{Column{LocalEnvironmentPanel(state.value,state.value.busy,{}, {},{},{})}}}
  ui.onNodeWithTag("environment-log-toggle").performClick()
  ui.runOnIdle{state.value=state.value.copy(busy=false,error="下载失败，请重试",phase="准备失败")}
  ui.onNodeWithTag("environment-log-details").assertDoesNotExist();ui.onNodeWithText("下载失败，请重试").assertExists()
  ui.onNodeWithTag("environment-log-toggle").performClick();ui.onNodeWithTag("environment-log-details").assertExists()
  ui.runOnIdle{state.value=state.value.copy(busy=true,error="",phase="重新准备")}
  ui.onNodeWithTag("environment-log-details").assertDoesNotExist()
  ui.onNodeWithTag("environment-log-toggle").performClick()
  ui.runOnIdle{state.value=state.value.copy(busy=false,phase="安装已停止，可重新准备")}
  ui.onNodeWithTag("environment-log-details").assertDoesNotExist();ui.onNodeWithText("安装已停止，可重新准备").assertExists()
 }

 @Test fun homePrioritizesConversationAndHidesTheProjectGrid(){
  var chats=0;var workspaces=0
  val projects=(1..18).map{n->Rows.Project().apply{id="p$n";name="旧项目$n"}}
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.dark){HomeScreen(WorkbenchUi(projects=projects),false,{},{},{})}}
  ui.onNodeWithText("会话").assertExists();ui.onNodeWithText("继续你的工作").assertDoesNotExist();ui.onNodeWithTag("home-new-chat").assertDoesNotExist()
  for(t in listOf("项目","新建项目","导入目录","旧项目1","旧项目18"))ui.onNodeWithText(t).assertDoesNotExist()
  ui.runOnIdle{assertTrue(true)}
 }
 @Test fun workspacePickerOffersOneHomeAndConfirmedWorkspaceDeletion(){
  val home=Rows.Project().apply{id=dev.andcode.workbench.data.DirectoryScope.HOME_ID;name="主目录"}
  val project=Rows.Project().apply{id="p";name="旧项目"};val state=mutableStateOf(WorkbenchUi(projects=listOf(home,project),project=home))
  val deleted=mutableListOf<String>();var homes=0;var chooses=0
  ui.setContent{MaterialTheme{WorkspacePicker(state.value,{}, {},{homes++},{chooses++},{p->deleted+=p.id;state.value=state.value.copy(projects=listOf(home))})}}
  ui.onAllNodesWithText("主目录").assertCountEquals(1)
  ui.onNodeWithTag("delete-workspace-${home.id}").assertDoesNotExist()
  ui.onNodeWithTag("delete-workspace-p").performClick();ui.onNodeWithTag("cancel-workspace-delete").performClick()
  ui.onNodeWithTag("open-workspace-p").assertExists()
  ui.runOnIdle{assertTrue(deleted.isEmpty())}
  ui.onNodeWithTag("delete-workspace-p").performClick();ui.onNodeWithText("手机原目录保留。",substring=true).assertExists()
  ui.onNodeWithTag("confirm-workspace-delete").performClick();ui.onNodeWithTag("open-workspace-p").assertDoesNotExist()
  ui.onNodeWithTag("default-workspace").performClick();ui.onNodeWithTag("choose-workspace").performClick()
  ui.runOnIdle{assertEquals(listOf("p"),deleted);assertEquals(1,homes);assertEquals(1,chooses)}
 }
 @Test fun sidebarOwnsWorkspaceFilesAndPendingCount(){
  val project=Rows.Project().apply{id="p";name="项目"}
  val state=mutableStateOf(WorkbenchUi(project=project));var tab=0
  ui.setContent{MaterialTheme{WorkbenchSidebar(state.value,Modifier.fillMaxHeight(),{},{},{},{},{},{},onFiles={tab=1},onChanges={tab=2})}}
  ui.onNodeWithTag("pending-changes",useUnmergedTree=true).assertDoesNotExist()
  ui.onNodeWithTag("sidebar-workspace-files").performScrollTo().performClick()
  ui.runOnIdle{assertEquals(1,tab);state.value=state.value.copy(patches=listOf(Rows.Patch().apply{path="a.kt"},Rows.Patch().apply{path="b.kt"},Rows.Patch().apply{path="a.kt"}))}
  ui.onNodeWithTag("pending-changes",useUnmergedTree=true).assertTextEquals("2")
  ui.onNodeWithTag("sidebar-changes").performScrollTo().performClick();ui.runOnIdle{assertEquals(2,tab)}
 }
 @Test fun subagentProgressAndFailedResultRemainInsideOneActivityGroup(){
  val a=Rows.Event().apply{id="child-a";kind="subagent";title="子智能体 · API";status="COMPLETED";detail="API_FINDING"}
  val b=Rows.Event().apply{id="child-b";kind="subagent";title="子智能体 · 测试";status="RUNNING";detail="正在分析"}
  val state=mutableStateOf(TranscriptItem.Activity(listOf(a,b),false))
  ui.setContent{MaterialTheme{ActivityRow(state.value)}}
  ui.onNodeWithText("子智能体 1/2").performClick();ui.onNodeWithText("子智能体 · API").performClick();ui.onNodeWithText("API_FINDING").assertExists()
  ui.runOnIdle{b.status="FAILED";b.detail="子任务超时";state.value=TranscriptItem.Activity(listOf(a,b),true)}
  ui.onNodeWithTag("tool-output").assertDoesNotExist();ui.onNodeWithText("1 失败").assertExists()
  ui.onNodeWithText("子智能体 2 次").performClick();ui.onNodeWithText("子智能体 · 测试").performClick();ui.onNodeWithText("子任务超时").assertExists()
 }
 @Test @Config(application=WorkbenchApplication::class) fun actualShellOpensDefaultDirectoryWithoutBottomTabs(){
  val app=org.robolectric.RuntimeEnvironment.getApplication() as WorkbenchApplication
  val db=androidx.room.Room.inMemoryDatabaseBuilder(app,dev.andcode.workbench.data.WorkbenchDatabase::class.java).openHelperFactory(JdbcOpenHelperFactory()).allowMainThreadQueries().build()
  WorkbenchApplication::class.java.getDeclaredField("database").apply{isAccessible=true}.set(app,db)
  val background=java.io.File(app.cacheDir,"drawer-background.png")
  app.resources.openRawResource(R.drawable.ink_paper).use{input->background.outputStream().use{input.copyTo(it)}}
  app.getSharedPreferences("ui",0).edit().putString("backgroundPath",background.absolutePath).commit()
  val model=app.engine
  ui.setContent{WorkbenchApp(model)}
  ui.waitUntil(15000){ui.onAllNodesWithTag("open-navigation-drawer").fetchSemanticsNodes().isNotEmpty()&&ui.onAllNodesWithTag("home-art").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithText("任务").assertDoesNotExist();ui.onNodeWithText("文件").assertDoesNotExist()
  ui.onNodeWithTag("workspace-files").assertDoesNotExist();ui.onNodeWithTag("home-art").assertIsDisplayed()
  ui.onNodeWithTag("app-toolbar").onChildren().filter(hasClickAction()).assertCountEquals(2)
  ui.onNodeWithText("指定工作目录").assertDoesNotExist();ui.onNodeWithTag("composer-tools").assertIsDisplayed()
  ui.runOnIdle{assertTrue(model.ui.value.homeDirectory);assertTrue(java.io.File(model.ui.value.project!!.rootPath).isDirectory)}
  val backdrop=ui.onNodeWithContentDescription("自定义工作台背景")
  ui.waitUntil(5000){ui.onAllNodesWithContentDescription("自定义工作台背景").fetchSemanticsNodes().isNotEmpty()}
  backdrop.assertIsDisplayed()
  ui.onNodeWithTag("open-navigation-drawer").performClick()
  ui.waitForIdle()
  backdrop.assertIsDisplayed()
  ui.onNodeWithTag("sidebar-background-image").assertIsDisplayed()
  ui.onNodeWithTag("sidebar-changes").assertIsDisplayed()
  ui.onNodeWithTag("sidebar-current-workspace").assertIsDisplayed().assertTextContains("主目录").performClick()
  ui.waitForIdle()
  ui.onNodeWithTag("workspace-picker").assertIsDisplayed()
  ui.onNodeWithTag("default-workspace").assertIsDisplayed();ui.onNodeWithText("导入外部项目").assertIsDisplayed()
  ui.onNodeWithText("完成").performClick()
  ui.onNodeWithTag("workspace-picker").assertDoesNotExist()
  backdrop.assertIsDisplayed()
  ui.onNodeWithTag("open-navigation-drawer").performClick()
  ui.waitForIdle()
  backdrop.assertIsDisplayed()
  ui.onNodeWithTag("sidebar-background-image").assertIsDisplayed()
  ui.onNodeWithTag("sidebar-settings").assertIsDisplayed().performClick()
  ui.waitForIdle()
  ui.onNodeWithTag("settings-connections").assertIsDisplayed()
  ui.onNodeWithTag("settings-back").performClick()
  ui.onNodeWithTag("settings-connections").assertDoesNotExist()
  backdrop.assertIsDisplayed()
 }

 @Test @Config(application=WorkbenchApplication::class) fun phoneToolsInComposerAndSettingsAreIndependent(){
  val app=org.robolectric.RuntimeEnvironment.getApplication() as WorkbenchApplication
  val db=androidx.room.Room.inMemoryDatabaseBuilder(app,dev.andcode.workbench.data.WorkbenchDatabase::class.java).openHelperFactory(JdbcOpenHelperFactory()).allowMainThreadQueries().build()
  WorkbenchApplication::class.java.getDeclaredField("database").apply{isAccessible=true}.set(app,db)
  val model=app.engine
  ui.setContent{WorkbenchApp(model)}
  ui.waitUntil(15000){ui.onAllNodesWithTag("composer-tools").fetchSemanticsNodes().isNotEmpty() && !model.ui.value.projectLoading}
  val overhead=model.ui.value.contextOverhead
  ui.onNodeWithTag("composer-tools").performClick()
  ui.onNodeWithTag("composer-phone-tools").performClick()
  ui.onNodeWithTag("access-phone").assertIsNotEnabled();ui.onNodeWithTag("access-screenshot").assertIsNotEnabled()
  ui.onNodeWithTag("access-curl").assertIsEnabled().performClick()
  ui.onNodeWithTag("phone-done").performClick()
  ui.onNodeWithTag("phone-active-tools").assertTextContains("后台 curl")
  ui.runOnIdle{assertEquals(PhoneAccess(curl=true),model.ui.value.phoneAccess);assertTrue(model.ui.value.contextOverhead>overhead)}
  ui.onNodeWithTag("open-navigation-drawer").performClick();ui.waitForIdle()
  ui.onNodeWithTag("sidebar-settings").performClick();ui.waitForIdle()
  ui.onNodeWithTag("settings-phone-tools").performScrollTo().performClick()
  ui.onNodeWithTag("phone-accessibility").assertExists();ui.onNodeWithTag("access-curl").performClick()
  ui.runOnIdle{assertFalse(model.ui.value.phoneAccess.any);assertEquals(overhead,model.ui.value.contextOverhead)}
 }
 @Test fun phoneGridAndActivitySummary(){
  assertEquals(1079f,PhoneGrid.pixel(1000,1080),0f);assertEquals(0f,PhoneGrid.pixel(0,1080),0f)
  assertEquals(500,PhoneGrid.normal(540,1080));assertTrue(runCatching{PhoneGrid.pixel(-1,1080)}.isFailure)
  val steps=listOf("phone_use","curl","phone_use").mapIndexed{i,k->Rows.Event().apply{id="e$i";kind=k;status="COMPLETED"}}
  val group=transcript(steps,"COMPLETED").single() as TranscriptItem.Activity
  assertTrue(group.summary.contains("手机操作 2 次"));assertTrue(group.summary.contains("后台 curl 1 次"))
 }
 @Test fun workspaceSwitchingAndDeletionAreDisabledDuringAnOperation(){
  val project=Rows.Project().apply{id="p";name="project"}
  ui.setContent{MaterialTheme{WorkspacePicker(WorkbenchUi(projects=listOf(project),deletingId="deleting"),{},{},{},{},{})}}
  for(tag in listOf("default-workspace","choose-workspace","open-workspace-p","delete-workspace-p"))ui.onNodeWithTag(tag).assertIsNotEnabled()
 }

 @Test @Config(application=WorkbenchApplication::class) fun runtimeDiagnosticsCanRefreshClearAndRequestAnExplicitTextExport(){
  val app=org.robolectric.RuntimeEnvironment.getApplication() as WorkbenchApplication
  var host:android.app.Activity?=null;var closed=0
  ui.setContent{val activity=androidx.activity.compose.LocalActivity.current;androidx.compose.runtime.SideEffect{host=activity};MaterialTheme{DiagnosticsPane(app.diagnostics){closed++}}}
  ui.waitUntil(5000){ui.onAllNodesWithText("requestedHz=",substring=true).fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithTag("reload-diagnostics").performClick();ui.onNodeWithTag("export-diagnostics").performClick()
  ui.runOnIdle{val intent=org.robolectric.Shadows.shadowOf(host!!).nextStartedActivityForResult.intent;assertEquals(android.content.Intent.ACTION_CREATE_DOCUMENT,intent.action);assertEquals("text/plain",intent.type)}
  ui.onNodeWithText("清除本地").performClick()
  ui.waitUntil(5000){ui.onAllNodesWithText("本地记录已清除").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithText("返回").performClick();ui.runOnIdle{assertEquals(1,closed)}
 }

 @Test fun pythonShellSetupDoesNotRequireAndroidLicenseOrInstallToolchains(){
  var result:Triple<Boolean,Boolean,Boolean>?=null
  ui.setContent{MaterialTheme{PrepareEnvironmentDialog(false,{}){a,b,g->result=Triple(a,b,g)}}}
  ui.onAllNodes(isToggleable()).assertCountEquals(2)
  ui.onNodeWithText("开始准备").assertIsEnabled().performClick()
  ui.runOnIdle{assertEquals(Triple(false,false,false),result)}
 }
 @Test fun optionalGoCanBeSelectedWithoutAndroidSdk(){
  var result:Triple<Boolean,Boolean,Boolean>?=null
  ui.setContent{MaterialTheme{PrepareEnvironmentDialog(false,{}){a,b,g->result=Triple(a,b,g)}}}
  ui.onAllNodes(isToggleable())[0].performClick();ui.onNodeWithText("开始准备").assertIsEnabled().performClick()
  ui.runOnIdle{assertEquals(Triple(false,false,true),result)}
 }
 @Test fun backgroundNetworkPanelExposesBatteryDataAndAppSettingsActions(){
  ui.setContent{MaterialTheme{Column{BackgroundNetworkPanel()}}}
  ui.onNodeWithTag("background-network-status").assertExists()
  ui.onNodeWithText("解除电池优化").assertExists();ui.onNodeWithText("允许后台联网").assertExists();ui.onNodeWithText("应用电池与后台设置").assertExists()
 }


 @Test fun auditSearchLabelsShownLinesAndPerFileLimit(){
  val hits=(1..4).map{CodeHit("试验.txt",it,1,"条目 条目")}
  ui.setContent{MaterialTheme{CodeResultsSheet(CodeResults("条目",hits,0,true,false),{},{})}}
  ui.onNodeWithText("显示 4 行",substring=true).assertExists()
  ui.onNodeWithText("每个文件最多 4 行",substring=true).assertExists()
 }

 private class IncomingArchive:WorkspaceSource {
  val files=mutableListOf<String>();val folders=mutableListOf<String>()
  override fun entries(directory:String):List<WorkspaceNode>? {
   folders+=directory
   return when(directory){""->listOf(WorkspaceNode("论文",true));"论文"->listOf(WorkspaceNode("资料.zip",false));else->null}
  }
  override fun open(path:String):java.io.InputStream?{
   files+=path;if(path!="论文/资料.zip")return null
   val data=java.io.ByteArrayOutputStream();java.util.zip.ZipOutputStream(data).use{out->
    out.putNextEntry(java.util.zip.ZipEntry("原文/测量.txt"));out.write("正文".toByteArray());out.closeEntry()
   };return data.toByteArray().inputStream()
  }
 }
 @Test fun round2PickerCanNavigateLazyNestedZipWithoutLoadingUnrelatedFiles(){
  val root=java.nio.file.Files.createTempDirectory("reference-").toFile()
  try{
   val src=IncomingArchive();var selected=listOf<String>()
   val loader:ReferenceLoader={folder,q->Workspace(root,src).referenceHits(folder,q)}
   ui.setContent{MaterialTheme{ReferencePicker(WorkbenchUi(),{selected=it},{},load=loader)}}
   val holder="@archives/论文/资料.zip!";val member="$holder/原文/测量.txt"
   ui.runOnIdle{assertEquals(listOf(""),src.folders);assertTrue(src.files.isEmpty())}
   for(path in listOf("@archives","@archives/论文",holder,"$holder/原文"))ui.onNodeWithTag("reference-dir:$path").performClick()
   ui.onNodeWithTag("reference:$member").performClick();ui.onNodeWithTag("apply-references").performClick()
   assertEquals(listOf(member),selected);assertEquals(listOf("论文/资料.zip"),src.files)
  }finally{root.deleteRecursively()}
 }
 @Test fun round2FileNameFilterNavigatesFoldersRatherThanOpeningThemAsFiles(){
  val hits=kotlinx.coroutines.runBlocking{projectFolder(listOf("@archives/论文/资料.zip!/","@archives/论文/附录.zip!/"),"@archives/论文","资料","")}
  val hit=hits.single();assertEquals("@archives/论文/资料.zip!",hit.path);assertTrue(hit.directory)
 }

  @Test
  fun providersOpenBeforeAnyModelsAndDuplicateIdsOnlyCommitOnModelClick() {
    val shared = "gpt-6.3-astra"
    val profiles = listOf("chat", "fuli").map { key ->
      Rows.Profile().apply {
        id = key
        name = key
        model = shared
        modelsJson = ModelCatalog.encode(listOf(shared, "$key-only"))
      }
    }
    val task = thread("same").apply { profileId = "chat"; model = "historical" }
    val state = mutableStateOf(WorkbenchUi(
      profiles = profiles, profileId = "chat", modelId = shared, task = task, draft = "草稿",
    ))
    val calls = mutableListOf<Pair<String, String>>()
    val act = actions().copy(selectModel = { id, m ->
      calls += id to m
      state.value = state.value.copy(profileId = id, modelId = m)
    })
    ui.setContent { MaterialTheme(typography = WorkbenchTypography) { ThreadView(state.value, act, {}) } }
    fun tag(name: String) = ui.onNodeWithTag(name)
    tag("composer-model").assertTextContains("chat").performClick()
    tag("model-options-list").assertDoesNotExist()
    ui.onNodeWithText("fuli-only").assertDoesNotExist()
    val closed = tag("model-picker").fetchSemanticsNode().boundsInRoot
    // The popup is positioned relative to its bottom edge, just above the composer.
    fun offsetFromButton(name: String) =
      tag("model-picker").fetchSemanticsNode().boundsInRoot.bottom -
        tag(name).fetchSemanticsNode().boundsInRoot.center.y
    val providerY = offsetFromButton("model-provider-chat")
    val manageY = offsetFromButton("manage-model-connections")
    tag("model-provider-chat").assertIsSelected().performClick()
    assertEquals("provider moved when models opened", providerY, offsetFromButton("model-provider-chat"), .5f)
    assertEquals("management moved", manageY, offsetFromButton("manage-model-connections"), .5f)
    tag("model-option-chat-$shared").assertIsSelected()
    ui.onNodeWithText("historical").assertIsDisplayed()
    tag("model-provider-fuli").assertIsNotSelected().performClick()
    assertEquals("provider moved on switch", providerY, offsetFromButton("model-provider-chat"), .5f)
    val left = tag("model-provider-fuli").fetchSemanticsNode().boundsInRoot
    val right = tag("model-option-fuli-$shared").assertIsDisplayed().assertIsNotSelected()
      .fetchSemanticsNode().boundsInRoot
    assertTrue("models open to the right", right.left >= left.right)
    assertTrue("no empty second pane on entry", closed.width < tag("model-picker").fetchSemanticsNode().boundsInRoot.width)
    ui.onNodeWithText("historical").assertDoesNotExist()
    ui.onNodeWithText("chat-only").assertDoesNotExist()
    ui.onNodeWithText("fuli-only").assertIsDisplayed()
    tag("model-provider-fuli").performClick()
    tag("model-options-list").assertDoesNotExist()
    tag("model-provider-chat").performClick()
    tag("model-option-chat-$shared").performClick()
    tag("model-picker").assertDoesNotExist()
    ui.runOnIdle { assertTrue(calls.isEmpty()) }
    tag("composer-model").performClick()
    tag("model-options-list").assertDoesNotExist()
    tag("model-provider-fuli").performClick()
    tag("model-option-fuli-$shared").performClick()
    tag("model-picker").assertDoesNotExist()
    tag("composer-model").assertTextContains("fuli").assertTextContains(shared)
    ui.runOnIdle {
      assertEquals(listOf("fuli" to shared), calls)
      assertEquals("草稿", state.value.draft)
    }
  }

  @Test
  fun longModelListStartsAtCurrentAndSearchStaysInsideItsProvider() {
    val profiles = List(18) { n ->
      Rows.Profile().apply {
        id = "p$n"
        name = "供应商 $n"
        model = "m$n-0"
        modelsJson = ModelCatalog.encode(List(80) { "m$n-$it" })
      }
    }
    val state = mutableStateOf(WorkbenchUi(
      profiles = profiles, profileId = "p16", modelId = "m16-73", fontScale = 1.35f,
    ))
    var selected = ""
    val act = actions().copy(selectModel = { id, m -> selected = "$id:$m" })
    val inset = mutableStateOf(0)
    ui.setContent {
      MaterialTheme(colorScheme = MacaronPalette.dark, typography = workbenchTypography("", 1.35f)) {
        Box(Modifier.width(320.dp).height(500.dp)) {
          ThreadView(state.value, act, {}, imeInsets = WindowInsets(0, 0, 0, inset.value))
        }
      }
    }
    fun tag(name: String) = ui.onNodeWithTag(name)
    tag("composer-model").performClick()
    tag("model-provider-p16").assertIsDisplayed().assertIsSelected().performClick()
    tag("model-option-p16-m16-73").assertIsDisplayed().assertIsSelected()
    val panel = tag("model-picker").fetchSemanticsNode().boundsInRoot
    assertTrue(panel.width <= with(ui.density) { 320.dp.toPx() })
    tag("model-options-list").performScrollToIndex(0)
    tag("model-option-p16-m16-0").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    tag("model-provider-p16").assertIsDisplayed()
    tag("manage-model-connections").assertIsDisplayed()
    ui.runOnIdle { inset.value = with(ui.density) { 170.dp.roundToPx() } }
    tag("model-query").performTextReplacement("M16-79")
    tag("model-option-p16-m16-79").assertIsDisplayed()
    tag("model-option-p16-m16-0").assertDoesNotExist()
    tag("manage-model-connections").assertIsDisplayed()
    tag("model-provider-list").performScrollToIndex(0)
    tag("model-provider-p0").assertIsDisplayed().performClick()
    tag("model-query").assertTextContains("")
    tag("model-option-p0-m0-0").assertIsDisplayed()
    tag("model-query").performTextReplacement("m16-79")
    ui.onNodeWithText("没有匹配的模型").assertIsDisplayed()
    tag("model-query").performTextReplacement("M0-71")
    tag("model-option-p0-m0-71").assertIsDisplayed().performClick()
    ui.runOnIdle { assertEquals("p0:m0-71", selected) }
    tag("composer-model").performClick()
    tag("model-options-list").assertDoesNotExist()
    ui.runOnIdle {
      state.value = state.value.copy(profiles = profiles.take(1), profileId = "p0", modelId = "m0-71")
    }
    tag("model-provider-p0").performClick()
    fun searchY() = tag("model-picker").fetchSemanticsNode().boundsInRoot.bottom -
      tag("model-query").fetchSemanticsNode().boundsInRoot.top
    val searchTop = searchY()
    tag("model-query").performTextReplacement("m0-79")
    tag("model-option-p0-m0-79").assertIsDisplayed()
    assertEquals("search jumped after filtering", searchTop, searchY(), .5f)
    ui.runOnIdle { state.value = state.value.copy(runningId = "job") }
    tag("model-picker").assertDoesNotExist()
    tag("composer-model").assertIsEnabled().performClick()
    tag("model-picker").assertExists()
  }

  @Test
  fun pinnedPlanUpdatesWithoutLosingScrollAndStopsWithItsTurn() {
    val task = thread("plan-live").apply { state = "RUNNING" }
    fun event(key: String, type: String, body: String) = Rows.Event().apply {
      id = key; taskId = task.id; kind = type; detail = body; status = "COMPLETED"
    }
    val first = GoalStep("复核输入", "completed", "已读取 32 行")
    val second = GoalStep("绘制结果图", "in_progress")
    fun receipt(key: String, steps: List<GoalStep>) =
      event(key, "update_plan", """{"status":"SAVED","steps":${GoalPlan.json(steps)}}""")
    val past = (1..10).flatMap { listOf(event("u$it", "user", "旧消息 $it"), event("a$it", "assistant", "旧回复 $it")) }
    val state = mutableStateOf(WorkbenchUi(task = task, runningId = task.id, fontScale = 1.35f,
      events = past + event("now", "user", "整理数据") + receipt("p1", listOf(first,second,GoalStep("导出图片")))))
    val inset = mutableStateOf(0)
    ui.setContent {
      MaterialTheme(typography = workbenchTypography("",1.35f), colorScheme = MacaronPalette.dark) {
        Box(Modifier.width(320.dp).height(570.dp)) {
          ThreadView(state.value, actions(), {}, imeInsets = WindowInsets(0,0,0,inset.value))
        }
      }
    }
    fun tag(key: String) = ui.onNodeWithTag(key, useUnmergedTree = true)
    val header = tag("work-plan").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
    val body = tag("chat-transcript").fetchSemanticsNode().boundsInRoot
    assertTrue(header.bottom <= body.top)
    tag("plan-focus").assertTextEquals("正在做 · 绘制结果图")
    ui.onNodeWithText("工作计划  1 / 3").assertIsDisplayed()
    tag("plan-progress").assertRangeInfoEquals(androidx.compose.ui.semantics.ProgressBarRangeInfo(1f,0f..3f))
    tag("chat-transcript").performScrollToIndex(15)
    val anchor = tag("message-action-copy-a4").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
    val revised = listOf(first,second.copy(status = "completed", evidence = "图像已打开"),GoalStep("导出图片", "blocked", "等待授权"))
    ui.runOnIdle { state.value = state.value.copy(events = state.value.events + receipt("p2",revised)) }
    tag("plan-focus").assertTextEquals("受阻 · 导出图片")
    tag("plan-progress").assertRangeInfoEquals(androidx.compose.ui.semantics.ProgressBarRangeInfo(2f,0f..3f))
    assertEquals(anchor,tag("message-action-copy-a4").fetchSemanticsNode().boundsInRoot.top,1f)
    tag("work-plan").performClick()
    ui.onNodeWithText("已读取 32 行",useUnmergedTree=true).assertExists()
    ui.onNodeWithText("等待授权",useUnmergedTree=true).performScrollTo().assertIsDisplayed()
    ui.runOnIdle { inset.value = with(ui.density) { 215.dp.roundToPx() } }
    tag("composer-model").assertIsDisplayed()
    tag("chat-transcript").assertHeightIsAtLeast(46.dp)
    tag("work-plan").performClick()
    ui.runOnIdle { state.value = state.value.copy(runningId = "", task = thread(task.id).apply { this.state = "CANCELLED" }) }
    tag("plan-focus").assertTextEquals("已停止 · 导出图片")
    ui.runOnIdle { state.value = state.value.copy(task = thread("new"), events = listOf(event("simple", "user", "你好"))) }
    tag("work-plan").assertDoesNotExist()
  }

  @Test
  fun topBarCanCreateChatWhileAnotherTaskRuns() {
    var created=0
    val project=Rows.Project().apply{id="p";name="项目"}
    ui.setContent {
      MaterialTheme {
        WorkbenchTopBar(WorkbenchUi(project=project,task=thread("other"),runningId="live"),
          RuntimeStatus(active=true),false,false,false,{},{},{},{created++})
      }
    }
    ui.onNodeWithTag("top-new-chat").assertIsEnabled().performClick()
    ui.runOnIdle{assertEquals(1,created)}
  }

  @Test
  fun switchBackToLiveSessionFromAnotherConversationWithoutOpeningDrawer() {
    val snapshot = mutableStateOf(WorkbenchUi(task = thread("other"), runningId = "live"))
    var opened = 0
    ui.setContent {
      MaterialTheme {
        WorkbenchTopBar(snapshot.value, RuntimeStatus(active=true,phase="运行中"), false, false, false,
          {}, {}, { opened++; snapshot.value = snapshot.value.copy(task = thread("live")) })
      }
    }
    ui.onNodeWithTag("return-to-run").assertIsDisplayed().performClick()
    ui.onNodeWithTag("return-to-run").assertDoesNotExist()
    ui.runOnIdle { assertEquals(1, opened) }
  }

  @Test
  fun finishedResultsRespectReadingAnchorAndFollowOnlyAtLiveEdge() {
    fun row(key: String, type: String, body: String, phase: String = "COMPLETED") = Rows.Event().apply {
      id = key; kind = type; detail = body; status = phase; taskId = "anchor"
    }
    val past = (1..12).flatMap { listOf(row("u$it", "user", "历史问题 $it"), row("a$it", "assistant", "旧报告 $it")) }
    val patch = Rows.Patch().apply { id = "change"; taskId = "anchor"; path = "result.csv" }
    val turn = past + row("q", "user", "整理报告") + row("edit", "patch", "").apply { patchId = patch.id }
    fun snapshot(live: Boolean) = WorkbenchUi(
      task = thread("anchor").apply { state = if (live) "RUNNING" else "WAITING_APPROVAL" },
      runningId = if (live) "anchor" else "",
      patches = listOf(patch),
      events = turn + row("reply", "assistant", "计算结果。\n\n".repeat(20), if (live) "RUNNING" else "COMPLETED"),
    )
    val state = mutableStateOf(snapshot(true))
    ui.setContent { MaterialTheme(typography = WorkbenchTypography) { ThreadView(state.value, actions(), {}) } }
    val transcript = ui.onNodeWithTag("chat-transcript")
    ui.onNodeWithTag("live-reply-reply").assertIsDisplayed()
    ui.onNodeWithTag("thread-change-change").assertDoesNotExist()
    ui.onNodeWithTag("session-artifacts-pill").assertIsDisplayed().assertTextContains("1 文件变更 · 1 待审", substring = true)
    ui.runOnIdle { state.value = snapshot(false) }
    ui.onNodeWithTag("turn-results-q").assertDoesNotExist()
    ui.onNodeWithTag("thread-change-change").assertDoesNotExist()
    ui.onNodeWithTag("session-artifacts-pill").assertIsDisplayed()
    ui.runOnIdle { state.value = snapshot(true) }
    transcript.performScrollToIndex(14)
    val anchor = ui.onNodeWithTag("message-action-copy-a6").assertIsDisplayed()
    val oldTop = anchor.fetchSemanticsNode().boundsInRoot.top
    ui.runOnIdle { state.value = snapshot(false) }
    assertEquals(oldTop, anchor.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
    ui.onNodeWithContentDescription("回到最新").performClick()
    ui.onNodeWithTag("message-action-copy-reply").assertIsDisplayed()
  }

  @Test
  fun bulkChangesConsolidateIntoBottomLeftPillWithoutFloodingChat() {
    fun row(key: String, type: String, body: String, phase: String = "COMPLETED", patch: String = "") =
      Rows.Event().apply { id = key; kind = type; detail = body; status = phase; taskId = "bulk"; patchId = patch }
    val patches = (1..89).map { n ->
      Rows.Patch().apply {
        id = "p-$n"
        taskId = "bulk"
        path = "app/src/File$n.kt"
        status = if (n == 42) "PENDING" else "APPLIED"
      }
    }
    val foreign = Rows.Patch().apply { id = "other-task-patch"; taskId = "other"; path = "Other.kt"; status = "PENDING" }
    val events = buildList {
      add(row("q1", "user", "批量修改源码"))
      patches.forEach { p -> add(row("ev-${p.id}", "patch", "", patch = p.id)) }
      add(row("a1", "assistant", "正在持续推进改动", "RUNNING"))
    }
    var reviewed = ""
    val state = WorkbenchUi(
      task = thread("bulk").apply { state = "RUNNING" },
      runningId = "bulk",
      events = events,
      patches = patches + foreign,
    )
    ui.setContent { MaterialTheme(typography = WorkbenchTypography) { ThreadView(state, actions(review = { reviewed = it }), {}) } }
    ui.onNodeWithText("批量修改源码").assertIsDisplayed()
    ui.onNodeWithTag("live-reply-a1").assertIsDisplayed()
    ui.onNodeWithTag("thread-change-p-1").assertDoesNotExist()
    ui.onNodeWithTag("thread-change-p-42").assertDoesNotExist()
    ui.onNodeWithTag("session-artifacts-pill").assertTextContains("89 文件变更 · 1 待审", substring = true).performClick()
    ui.onNodeWithTag("thread-index-dialog").assertIsDisplayed()
    ui.onNodeWithTag("thread-change-other-task-patch").assertDoesNotExist()
    ui.onNodeWithTag("thread-change-p-42").assertIsDisplayed().performClick()
    ui.runOnIdle { assertEquals("p-42", reviewed) }
  }
}
