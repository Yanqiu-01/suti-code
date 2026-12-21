package dev.andcode.workbench

import android.app.Application
import javax.imageio.ImageIO
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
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
class InkButtonsGuiTest {
 @get:Rule val ui=createComposeRule()
 @Test fun appThemeChangesKeepFourPngActionsVisibleAt22dp(){
  val theme=mutableStateOf(0 to false)
  val actions=mapOf("回退本轮" to "message_rewind","从此处分支" to "message_fork","复制消息" to "message_copy","编辑消息" to "message_edit")
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.scheme(theme.value.first,theme.value.second)){
   val resources=LocalContext.current.resources
   Row{actions.forEach{(label,kind)->
    remember(kind,theme.value.second){resources.openRawResource(if (theme.value.second) darkGlyphAssets.getValue(kind) else lightGlyphAssets.getValue(kind)).use{stream->
     val image=ImageIO.read(stream);assertTrue(image.colorModel.hasAlpha());assertEquals(256,image.width)
    }}
    MessageInkImage(kind,label,Modifier.size(22.dp))
   }}
  }}
  for(index in MacaronPalette.presets.indices)for(dark in listOf(false,true)){
   ui.runOnIdle{theme.value=index to dark};ui.waitForIdle()
   actions.keys.forEach{ui.onNodeWithContentDescription(it).assertIsDisplayed().assertWidthIsEqualTo(22.dp).assertHeightIsEqualTo(22.dp)}
  }
 }
 @Test fun all47GlyphsStayVisibleWhenLightAndDarkThemeAssetsSwitch(){
  val theme=mutableStateOf(false)
  val keys=lightGlyphAssets.keys.toList()
  assertEquals(47,keys.distinct().size)
  ui.setContent{MaterialTheme(colorScheme=MacaronPalette.scheme(0,theme.value)){
   Column{keys.chunked(7).forEach{line->Row{line.forEach{kind->InkAsset(kind,Modifier.size(22.dp),description="icon-$kind")}}}}
  }}
  for(dark in listOf(false,true,false)){
   ui.runOnIdle{theme.value=dark};ui.waitForIdle()
   keys.forEach{ui.onNodeWithContentDescription("icon-$it").assertIsDisplayed().assertWidthIsEqualTo(22.dp).assertHeightIsEqualTo(22.dp)}
  }
 }

 @Test fun disabledMessageActionsStayDisabledWithInkArtwork(){
  val calls=mutableListOf<String>()
  val actions=MessageActions(false,false,{calls+="rewind"},{calls+="fork"},{calls+="copy"},{calls+="edit"})
  val event=dev.andcode.workbench.data.Rows.Event().apply{id="disabled";kind="user";detail="正文";status="COMPLETED"}
  ui.setContent{MaterialTheme{androidx.compose.foundation.lazy.LazyColumn{item{MessageRow(event,true,actions=actions)}}}}
  for(name in listOf("rewind","fork","edit"))ui.onNodeWithTag("message-action-$name-disabled").assertIsNotEnabled()
  ui.onNodeWithTag("message-action-copy-disabled").assertIsEnabled().performClick()
  ui.runOnIdle{assertEquals(listOf("copy"),calls)}
 }

}
