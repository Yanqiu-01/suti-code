package dev.andcode.workbench

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.room.Room
import dev.andcode.core.*
import dev.andcode.workbench.data.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=ReturningApplication::class,qualifiers="zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class ApiIdentityGuiTest {
 @get:Rule val ui=createComposeRule()
 private val app get()=RuntimeEnvironment.getApplication() as ReturningApplication
 private fun choose(name:String){
  ui.onNodeWithTag("ua-select").performScrollTo().performClick()
  ui.onNodeWithTag("ua-option-$name").assertIsDisplayed().performClick()
 }
 @Test fun globalPresetPreviewPersistsAndNewConnectionInherits(){
  val model=app.engine
  ui.setContent{MaterialTheme{SettingsScreen(model.ui.collectAsState().value,model,{},{},{})}}
  ui.onNodeWithTag("settings-ua").assertTextContains("Claude CLI 2.1.346").performClick()
  choose("CODEX")
  ui.onNodeWithTag("ua-preview").assertTextContains("codex_cli_rs/0.171.0",substring=true).assertTextContains("originator: codex_cli_rs",substring=true)
  ui.onNodeWithTag("ua-save").performScrollTo().performClick()
  ui.onNodeWithTag("settings-ua").assertTextContains("Codex CLI RS 0.171.0")
  assertEquals(ApiIdentity.CODEX,ApiIdentityStore(app).resolve("any-imported-id"))
  ui.onNodeWithTag("settings-connections").performClick()
  ui.onNodeWithTag("connection-add").performClick()
  ui.onNodeWithTag("ua-select").performScrollTo().assertTextContains("跟随全局 · Codex CLI RS 0.171.0")
  choose("CLAUDE")
  ui.onNodeWithTag("ua-preview").assertTextContains("x-app: cli",substring=true)
  choose("DEFAULT")
  ui.onNodeWithTag("ua-preview").assertTextContains("version: 0.171.0",substring=true)
 }
 @Test fun customUaCanBeEditedValidatedAndSaved(){
  var selected:ApiIdentity?=null
  ui.setContent{MaterialTheme{DefaultUaPane(ApiIdentity.CLAUDE){selected=it}}}
  choose("CUSTOM");ui.onNodeWithTag("ua-save").assertIsNotEnabled()
  ui.onNodeWithTag("ua-custom").performTextReplacement("Client/9.0 (Android)")
  ui.onNodeWithTag("ua-preview").assertTextEquals("User-Agent: Client/9.0 (Android)")
  ui.onNodeWithTag("ua-save").performScrollTo().assertIsEnabled().performClick()
  ui.runOnIdle{assertEquals("Client/9.0 (Android)",selected?.userAgent)}
 }
 @Test fun connectionOverridePersistsAndUnsavedProbeDoesNotOverwriteIt():Unit=runBlocking {
  val repo=Repository(app,app.database)
  val store=repo.identities
  val custom=ApiIdentity(ApiIdentity.Kind.CUSTOM,"CustomClient/4")
  assertEquals(ApiIdentity.CLAUDE,store.resolve("a"))
  store.save(null,ApiIdentity.CODEX);store.save("a",custom)
  val other=Repository(app,app.database)
  assertEquals(custom,other.identities.resolve("a"));assertEquals(ApiIdentity.CODEX,other.identities.resolve("b"))
  assertEquals(custom,other.testConfig("a","test","https://example.org","m",Protocol.CHAT,"fixture").identity)
  assertEquals(ApiIdentity.CODEX,other.testConfig("a","test","https://example.org","m",Protocol.CHAT,"fixture",identity=null).identity)
  assertEquals(ApiIdentity.CLAUDE,other.testConfig("a","test","https://example.org","m",Protocol.RESPONSES,"fixture",identity=ApiIdentity.CLAUDE).identity)
  assertEquals(custom,store.load("a"));store.save(null,ApiIdentity.CLAUDE)
  assertEquals(ApiIdentity.CLAUDE,other.identities.resolve("b"));assertEquals(custom,other.identities.resolve("a"))
  repo.deleteProfile("a");assertNull(store.load("a"));assertEquals(ApiIdentity.CLAUDE,store.resolve("a"))
 }
}
