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
class PhotoComposerTest {
 @get:Rule val ui=createComposeRule()
 private val actions=ThreadActions(newConversation={},openTask={},setDraft={},toggleReference={},selectProfile={},submitTask={},cancelTask={},reviewPatch={},compactContext={},deleteConversation={},setReferences={})
 @Test fun galleryShortcutAndMenuDoNotOpenFileBrowserOrSend(){
  var picked=0
  ui.setContent{MaterialTheme{ThreadView(WorkbenchUi(draft="保留原文"),actions.copy(pickPhotos={picked++},submitTask={fail()}),{})}}
  ui.onNodeWithTag("composer-photos").assertDoesNotExist()
  ui.onNodeWithTag("composer-tools").performClick();ui.onNodeWithTag("photo-menu").assertIsDisplayed().performClick()
  ui.runOnIdle{assertEquals(1,picked)};ui.onNodeWithText("保留原文").assertExists();ui.onNodeWithTag("reference-search").assertDoesNotExist()
 }
 @Test fun pickerRequestsImagesAndVideosAndSupportsMultipleSelection(){
  val contract=androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia()
  val request=galleryRequest()
  assertSame(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageAndVideo,request.mediaType)
  val intent=contract.createIntent(org.robolectric.RuntimeEnvironment.getApplication(),request)
  if(intent.action==android.content.Intent.ACTION_OPEN_DOCUMENT)assertEquals(setOf("image/*","video/*"),intent.getStringArrayExtra(android.content.Intent.EXTRA_MIME_TYPES)?.toSet())
  if(intent.action==android.content.Intent.ACTION_OPEN_DOCUMENT)assertTrue(intent.getBooleanExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE,false))
  val one=android.net.Uri.parse("content://gallery/first");val two=android.net.Uri.parse("content://gallery/second")
  val clip=android.content.ClipData.newRawUri("images",one);clip.addItem(android.content.ClipData.Item(two))
  assertEquals(listOf(one,two),contract.parseResult(android.app.Activity.RESULT_OK,android.content.Intent().apply{clipData=clip}))
  assertTrue(contract.parseResult(android.app.Activity.RESULT_CANCELED,null).isEmpty())
 }
 @Test fun imageAloneCanSendAndRemovingItDisablesBlankSend(){
  val photo=ImageReference.newPhoto();val draft=ComposerDraft(files=listOf(photo));var sent=0
  val state=mutableStateOf(WorkbenchUi(references=ComposerDraft.decode("",draft.encodedFiles()).files))
  ui.setContent{MaterialTheme{Box(Modifier.width(320.dp)){ThreadView(state.value,actions.copy(submitTask={sent++},toggleReference={state.value=state.value.copy(references=state.value.references-it)}),{})}}}
  ui.onNodeWithContentDescription("发送").assertIsDisplayed().assertIsEnabled().performClick();ui.runOnIdle{assertEquals(1,sent)}
  ui.onNodeWithContentDescription("移除相册图片").performClick();ui.onNodeWithContentDescription("发送").assertIsNotEnabled()
 }
 @Test fun phonePictureSkipsTextAndKeepsAttachAction(){
  var attached="";var textRead=false
  ui.setContent{MaterialTheme{PhoneBrowser(true,"",listOf(VolumeTab("primary","手机存储")),0,{},
   {_,_,_,_->DeviceListing(listOf(FileHit("test.PNG")),1,1,0,false,false)},
   {_,_,_->textRead=true;error("Unexpected UTF-8 read")},emptyList(),null,emptyList(),{attached=it},{},{},true,{},
   readPicture={android.graphics.Bitmap.createBitmap(20,30,android.graphics.Bitmap.Config.ARGB_8888)})}}
  ui.waitUntil(5000){ui.onAllNodesWithTag("phone:test.PNG").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithTag("phone:test.PNG").performClick();ui.onNodeWithTag("phone-attach").assertIsEnabled().performClick()
  ui.runOnIdle{assertFalse(textRead);assertEquals(DeviceRef("primary","test.PNG").key,attached)}
 }
 @Test fun contentUriIsNormalizedAndOnlyDraftPhotosAreKept():Unit=kotlinx.coroutines.runBlocking {
  val app=org.robolectric.RuntimeEnvironment.getApplication();val store=PhotoAttachments(app)
  val source=java.awt.image.BufferedImage(120,80,java.awt.image.BufferedImage.TYPE_INT_RGB)
  val bytes=java.io.ByteArrayOutputStream().also{javax.imageio.ImageIO.write(source,"png",it)}.toByteArray()
  val uri=android.net.Uri.parse("content://gallery/photo-one")
  org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStream(uri,bytes.inputStream())
  val id=store.importPhoto(uri);assertTrue(ImageReference.isPhoto(id));store.cleanUnused(setOf(id))
  val image=store.thumbnail(id);assertEquals(120,image.width);assertEquals(80,image.height)
  val device=DeviceLibrary({false},{emptyList()});val workspace=Workspace(java.io.File(app.cacheDir,"test-ws").apply{mkdirs()})
  store.read(id,workspace,device);store.discard(listOf(id));assertFalse(java.io.File(app.noBackupFilesDir,"draft-pictures/"+id.substringAfterLast('/')).exists())
 }
}
