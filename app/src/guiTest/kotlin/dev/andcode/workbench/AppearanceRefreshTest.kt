package dev.andcode.workbench

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.andcode.workbench.data.Rows
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class,qualifiers="zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class AppearanceRefreshTest {
 @get:Rule val ui=createComposeRule()
 @Test fun sidebarBaseIsOpaqueAcrossEveryPaletteAndTheme(){
  for(index in MacaronPalette.presets.indices)for(dark in listOf(false,true)){
   val colors=MacaronPalette.scheme(index,dark)
   val base=sidebarContainerColor(colors)
   assertEquals("palette=$index dark=$dark",1f,base.alpha,0f)
   // Background colors under the panel must have no influence on its rendered layers.
   val wallpaper=Color(0xff417ce0).copy(alpha=if(dark).45f else .78f)
   val wash=colors.surfaceContainerLow.copy(alpha=if(dark).78f else .63f)
   val overBlack=wash.compositeOver(wallpaper.compositeOver(base.compositeOver(Color.Black)))
   val overWhite=wash.compositeOver(wallpaper.compositeOver(base.compositeOver(Color.White)))
   assertEquals(overBlack,overWhite);assertEquals(1f,overBlack.alpha,0f)
  }
 }
 @Test fun phonePanelKeepsOnlyControlsAndShortStates(){
  val state=mutableStateOf(WorkbenchUi());var stopped=0
  ui.setContent{MaterialTheme{PhoneToolsPanel(state.value,{state.value=state.value.copy(phoneAccess=it)},{stopped++})}}
  val visible=ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),useUnmergedTree=true).fetchSemanticsNodes()
   .flatMap{it.config[SemanticsProperties.Text].map{value->value.text}}.toSet()
  assertEquals(setOf("后台 curl","手机操作","未连接","允许截图","Android 11+","无障碍设置"),visible)
  ui.onNodeWithTag("access-curl").performClick();assertTrue(state.value.phoneAccess.curl)
  ui.onNodeWithTag("access-phone").assertIsNotEnabled();ui.onNodeWithTag("access-screenshot").assertIsNotEnabled()
  ui.runOnIdle{state.value=state.value.copy(runningId="running")}
  ui.onNodeWithText("运行中").assertExists();ui.onNodeWithTag("access-curl").assertIsNotEnabled()
  ui.onNodeWithTag("phone-stop").performClick();assertEquals(1,stopped)
  ui.runOnIdle{state.value=state.value.copy(runningId="",planMode=true)}
  ui.onNodeWithText("计划模式").assertExists();ui.onNodeWithTag("access-curl").assertIsNotEnabled()
 }

 @Test fun scalePercentageRemainsOneLineAtLargeFontSize(){
  ui.setContent{CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,1.3f)){
   MaterialTheme(typography=workbenchTypography("",1.6f)){Box(Modifier.width(280.dp)){FontScaleSettings(1.6f){}}}
  }}
  ui.onNodeWithText("拖动调整全应用文字大小").assertDoesNotExist()
  val layouts=mutableListOf<TextLayoutResult>()
  ui.onNodeWithTag("font-scale-value").performSemanticsAction(SemanticsActions.GetTextLayoutResult){it(layouts)}
  assertEquals(1,layouts.single().lineCount)
  val label=ui.onNodeWithText("文字大小").fetchSemanticsNode().boundsInRoot
  val percent=ui.onNodeWithTag("font-scale-value").fetchSemanticsNode().boundsInRoot
  assertTrue(percent.left>=label.right);assertTrue(kotlin.math.abs(percent.center.y-label.center.y)<1f)
 }
 @OptIn(ExperimentalMaterial3Api::class)
 @Test fun expandedSidebarKeepsImageAndDeleteRequiresConfirmation(){
  val dark=mutableStateOf(false);val image=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888).apply{eraseColor(android.graphics.Color.BLUE)}.asImageBitmap()
  val task=Rows.Task().apply{id="side";prompt="侧栏测试";state="COMPLETED"};var deleted=0
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.scheme(0,dark.value)){
   WorkbenchSidebar(WorkbenchUi(recentTasks=listOf(task)),Modifier.width(300.dp).fillMaxHeight(),{},{},{},{},{},{deleted++},background=image)
  }}
  ui.onNodeWithTag("sidebar-background-image").assertIsDisplayed()
  ui.onNodeWithTag("delete-thread-side").assertIsEnabled().assertIsDisplayed().performClick();assertEquals(0,deleted)
  ui.onNodeWithTag("cancel-delete-side").performClick();assertEquals(0,deleted)
  ui.runOnIdle{dark.value=true};ui.onNodeWithTag("sidebar-background-image").assertIsDisplayed()
  ui.onNodeWithTag("delete-thread-side").performClick();ui.onNodeWithTag("confirm-delete-side").performClick();assertEquals(1,deleted)
 }
 @Test fun catalogOnlyDownloadsOnRequestAndShowsProgressRetryAndInstalledSelection(){
  val state=mutableStateOf(WorkbenchUi());var downloads=0;var selected=""
  ui.setContent{MaterialTheme{FontCatalogPane(state.value,{assertEquals("notosanssc",it);downloads++},{selected=it})}}
  ui.onNodeWithText("30 款开源字体 · 点按下载并使用").assertDoesNotExist()
  ui.onNodeWithText("预览可离线浏览；西文字体的中文由系统回退显示。").assertDoesNotExist()
  ui.onNodeWithText("按需下载").assertDoesNotExist()
  ui.onNodeWithTag("font-specimen-notosanssc").assertIsDisplayed();assertEquals(0,downloads)
  ui.onNodeWithTag("font-download-notosanssc").performClick();assertEquals(1,downloads)
  ui.runOnIdle{state.value=state.value.copy(fontDownloads=mapOf("notosanssc" to FontDownloadState(42)))}
  ui.onNodeWithTag("font-download-notosanssc").assertIsNotEnabled().assertTextContains("42%")
  ui.runOnIdle{state.value=state.value.copy(fontDownloads=mapOf("notosanssc" to FontDownloadState(error="连接中断")))}
  ui.onNodeWithTag("font-error-notosanssc").assertTextEquals("连接中断")
  ui.onNodeWithTag("font-download-notosanssc").assertIsEnabled().assertTextContains("重试").performClick();assertEquals(2,downloads)
  ui.runOnIdle{state.value=state.value.copy(fontDownloads=emptyMap(),installedFonts=listOf(InstalledInterfaceFont("/font.ttf","思源黑体 · 简体","notosanssc")),fontPath="/font.ttf")}
  ui.onNodeWithTag("font-download-notosanssc").assertTextContains("使用中").performClick();assertEquals("/font.ttf",selected);assertEquals(2,downloads)
  ui.onNodeWithTag("font-license-notosanssc").performClick();ui.onNodeWithText("SIL OPEN FONT LICENSE",substring=true).assertExists();ui.onNodeWithText("关闭").performClick()
  ui.onNodeWithTag("font-catalog-query").performTextReplacement("Fira")
  ui.onNodeWithTag("font-specimen-firacode").assertIsDisplayed();ui.onNodeWithTag("font-card-notosanssc").assertDoesNotExist()
 }
 @Test fun connectionListShowsFiveCompactRowsAndHidesDeleteUnderMore(){
  val profiles=List(8){n->Rows.Profile().apply{id="p$n";name="连接 $n";model="model-$n";modelsJson="[]";baseUrl="https://api$n.example.com/v1";protocol="CHAT"}}
  var chosen="";var edited="";var deleted=""
  ui.setContent{MaterialTheme{ConnectionList(WorkbenchUi(profiles=profiles,profileId="p1",modelId="model-1"),"",{},rememberLazyListState(),{},{edited=it?.id.orEmpty()},{id,m->chosen=id;assertEquals("model-0",m)},{deleted=it.id})}}
  ui.onNodeWithTag("connection-current").assertExists()
  for(n in 0..4)ui.onNodeWithTag("connection-card-p$n").assertIsDisplayed()
  val height=ui.onNodeWithTag("connection-card-p0").fetchSemanticsNode().boundsInRoot.height
  val body=ui.onNodeWithTag("connection-select-p0").fetchSemanticsNode().boundsInRoot
  val edit=ui.onNodeWithTag("connection-edit-p0").fetchSemanticsNode().boundsInRoot
  assertEquals("actions occupy the same row, without another button row",body.height,height,.5f)
  assertTrue(edit.left>=body.right);assertEquals(body.center.y,edit.center.y,.5f)
  ui.onNodeWithTag("connection-select-p0").performClick();assertEquals("p0",chosen)
  ui.onNodeWithTag("connection-edit-p0").performClick();assertEquals("p0",edited)
  ui.onNodeWithTag("connection-delete-p0").assertDoesNotExist()
  ui.onNodeWithTag("connection-more-p0").performClick();assertEquals("",deleted)
  ui.onNodeWithTag("connection-delete-p0").performClick();assertEquals("p0",deleted)
 }
}
