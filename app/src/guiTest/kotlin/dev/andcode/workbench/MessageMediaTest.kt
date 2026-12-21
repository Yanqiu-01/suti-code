package dev.andcode.workbench

import android.app.Application
import dev.andcode.workbench.data.*
import android.graphics.Bitmap
import java.io.File
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource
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
class MessageMediaTest {
 @get:Rule val ui=createComposeRule()
 private val app get()=RuntimeEnvironment.getApplication()
 private fun png()=ByteArrayOutputStream().also{javax.imageio.ImageIO.write(java.awt.image.BufferedImage(150,100,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",it)}.toByteArray()
 private fun put(key:String,bytes:ByteArray)=PhotoAttachments(app).file(key).apply{parentFile!!.mkdirs();writeBytes(bytes)}
 @Test fun commandFailureSavesOnlyVerifiedLocalMediaAndSurvivesBranch():Unit=runBlocking {
  val db=androidx.room.Room.inMemoryDatabaseBuilder(app,WorkbenchDatabase::class.java).openHelperFactory(JdbcOpenHelperFactory()).allowMainThreadQueries().build()
  try {
   val repo=Repository(app,db);val project=repo.project(repo.homeProject())!!
   val config=ApiConfig("p","test","http://127.0.0.1/v1","m",Protocol.CHAT,"fixture-key")
   val turn=repo.beginTurn(project,null,config,"检查",emptyList());val task=turn.task.id
   val job=newId();val store=PhotoAttachments(app);val env=LocalEnvironmentManager(app)
   val root=File(app.filesDir,"local-environment/data/state/jobs/$job");val work=File(root,"work").apply{mkdirs()}
   val png=png();val movie=byteArrayOf(0,0,1,2,3,4,5)
   val items=listOf("灯下.png" to png,"灯下.mp4" to movie,"坏图.png" to png,"data.zip" to movie)
   val artifacts=items.joinToString(","){(name,data)->
    File(work,name).writeBytes(data)
    val digest=java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString(""){"%02x".format(it)}
    """{"path":"$name","bytes":${data.size},"sha256":"$digest"}"""
   }
   val result="""{"job_id":"$job","state":"FAILED","exit_code":1,"output":"frame data\nFile \"check.py\", line 7\nAssertionError: index 5","artifacts":[$artifacts]}"""
   File(root,"job.json").writeText(result)
   val event=repo.createEvent(task,"command_job","手机本地命令","{}","RUNNING","")
   val detail=saveCommandResult(repo,store,task,event,job,"{}",result){path,out->
    val file=requireNotNull(env.artifactFile(job,path))
    if(path=="坏图.png")out.write(ByteArray(png.size)) else file.inputStream().use{it.copyTo(out)}
   }
   assertFalse("/@photo/" in detail);assertTrue("\"unsaved_media\":[\"坏图.png\"]" in detail)
   repo.createEvent(task,"assistant","答复","[视频](灯下.mp4)","COMPLETED","")
   repo.state(task,TaskState.COMPLETED)
   val events=repo.events(task);val view=transcript(events,"COMPLETED")
   val group=view.filterIsInstance<TranscriptItem.Activity>().single()
   assertEquals("FAILED",group.steps.single().status);assertEquals(listOf("灯下.png","灯下.mp4"),group.media.map{it.name})
   assertEquals(setOf("灯下.png","灯下.mp4"),(view.last() as TranscriptItem.Reply).shownMedia)
   val branch=repo.createConversationBranch(task,emptyList(),events);repo.deleteConversation(project.id,task)
   val kept=transcript(repo.events(branch.id),"COMPLETED").filterIsInstance<TranscriptItem.Activity>().first()
   assertEquals(group.media,kept.media);assertNotEquals(group.steps.first().id,kept.steps.first().id)
   File(work,"灯下.png").writeText("changed")
   kept.media.forEachIndexed{i,item->assertArrayEquals(items[i].second,MessageMediaFiles.resolve(app,item,null).readBytes())}
   ui.setContent{MaterialTheme{ActivityRow(group)}}
   ui.waitUntil(8000){ui.onAllNodesWithText("AssertionError: index 5",substring=true).fetchSemanticsNodes().isNotEmpty()}
   ui.onNodeWithText("退出码 1 · File \"check.py\", line 7",substring=true).assertExists()
   ui.onNodeWithTag("tool-output").assertDoesNotExist()
   ui.waitUntil(8000){ui.onAllNodesWithContentDescription("下载视频").fetchSemanticsNodes().isNotEmpty()}
   ui.onNodeWithContentDescription("下载图片").assertHasClickAction()
   ui.waitUntil(8000){ui.onAllNodesWithTag("media-cover-${group.key}-0",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
   ui.onNodeWithTag("media-view-${group.key}-0").performClick();ui.onNodeWithContentDescription("图片预览").assertIsDisplayed()
   ui.onNodeWithContentDescription("关闭预览").performClick()
  }finally{db.close()}
 }
 @Test fun commandCancelledImportDiscardsPartialFile():Unit=runBlocking{
  val store=PhotoAttachments(app);val dir=File(app.noBackupFilesDir,"draft-pictures")
  val before=dir.list().orEmpty().toSet()
  val failure=runCatching{store.importArtifact("video.mp4",16,"0".repeat(64)){it.write(42);throw kotlinx.coroutines.CancellationException("stop")}}.exceptionOrNull()
  assertTrue(failure is kotlinx.coroutines.CancellationException);assertEquals(before,dir.list().orEmpty().toSet())
 }
 @Test fun galleryOriginalSurvivesCommitReloadBranchAndDownload():Unit=runBlocking {
  val db=androidx.room.Room.inMemoryDatabaseBuilder(app,WorkbenchDatabase::class.java).openHelperFactory(JdbcOpenHelperFactory()).allowMainThreadQueries().build()
  try {
   val repo=Repository(app,db);val p=repo.project(repo.homeProject())!!
   val config=ApiConfig("id","test","http://127.0.0.1/v1","model",Protocol.CHAT,"fixture-key")
   val bytes=png();val uri=android.net.Uri.parse("content://gallery/original")
   org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStream(uri,bytes.inputStream())
   val store=PhotoAttachments(app);val photo=store.importPhoto(uri);val movie=ImageReference.newPhoto("mp4")
   val movieBytes=byteArrayOf(0,1,2,3,4);put(movie,movieBytes)
   val keys=listOf(photo,movie);val turn=repo.beginTurn(p,null,config,"检查",keys+"sample.csv",keys)
   val history=listOf(Message("user","检查",turnId=turn.userEventId,userTextLength=2));repo.history(turn.task.id,history);repo.state(turn.task.id,TaskState.COMPLETED)
   val events=Repository(app,db).events(turn.task.id);val user=transcript(events,"COMPLETED").single() as TranscriptItem.User
   assertEquals("检查\n\n引用文件：\nsample.csv",user.e.detail);assertEquals(keys,user.media!!.keys)
   assertFalse(user.e.detail.contains("相册"));assertFalse(repo.task(turn.task.id)!!.history.contains("/@photo/"))
   val branch=repo.createConversationBranch(turn.task.id,history,events)
   val next=transcript(repo.events(branch.id),"COMPLETED").first() as TranscriptItem.User
   assertNotEquals(user.e.id,next.e.id);assertEquals(keys,next.media!!.keys)
   repo.deleteConversation(p.id,turn.task.id)
   fun prune(){store.cleanUnused(repo.dao.messageMedia().flatMap{EventMedia.decode(it)!!.keys}.toSet())}
   prune()
   for((id,raw) in listOf(photo to bytes,movie to movieBytes)){
    val output=ByteArrayOutputStream();MessageMediaFiles.copy(MessageMediaFiles.resolve(app,ChatMedia(id,true),null),output)
    assertArrayEquals(raw,output.toByteArray())
   }
   repo.rewindConversation(p.id,branch.id,next.e.id);prune()
   assertFalse(store.file(photo).exists());assertFalse(store.file(movie).exists())
  }finally{db.close()}
 }
 @Test fun workspaceMediaUsesSnapshotNotLaterFileContents():Unit=runBlocking{
  val path=File(app.cacheDir,"origin").apply{mkdirs()};val workspace=Workspace(path);val store=PhotoAttachments(app)
  val data=png();val f=File(path,"report.png");f.writeBytes(data)
  val saved=store.snapshot(f.name,workspace,DeviceLibrary({false},{emptyList()}));f.writeText("changed")
  assertArrayEquals(data,store.file(saved).readBytes());assertEquals("changed",f.readText());store.discard(listOf(saved))
 }
 @Test fun imageBubbleOpensFullscreenAndProvidesDownloadWithoutPlaceholder(){
  val photo=ImageReference.newPhoto("png");put(photo,png());val event=Rows.Event().apply{id="single";kind="user";detail="请查看图片。"}
  ui.setContent{MaterialTheme{androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize()){item{MessageRow(event,true,media=EventMedia(listOf(photo),true))}}}}
  ui.onNodeWithText("请查看图片。").assertDoesNotExist();ui.onNodeWithText("引用文件：",substring=true).assertDoesNotExist()
  ui.waitUntil(6000){ui.onAllNodesWithTag("media-download-single-0").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithTag("media-download-single-0").assertIsDisplayed().assertHasClickAction()
  ui.waitUntil(6000){ui.onAllNodesWithTag("media-cover-single-0",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
  ui.waitForIdle()
  ui.onNodeWithTag("media-view-single-0").assertIsDisplayed().performClick()
  ui.waitUntil(6000){ui.onAllNodesWithContentDescription("图片预览").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithTag("media-full-single-0").assertIsDisplayed()
  ui.onNodeWithContentDescription("图片预览").assertIsDisplayed()
  ui.onNodeWithContentDescription("关闭预览").performClick();ui.onNodeWithTag("media-full-single-0").assertDoesNotExist()
 }
 @Test fun videoCoverDurationPlaybackEntryAndFrameSampling():Unit=runBlocking{
  val id=ImageReference.newPhoto("mp4");val f=put(id,byteArrayOf(1,2));val src=DataSource.toDataSource(f.absolutePath)
  ShadowMediaMetadataRetriever.addMetadata(src,android.media.MediaMetadataRetriever.METADATA_KEY_DURATION,"8000")
  fun frame(ms:Long,edge:Int){ShadowMediaMetadataRetriever.addScaledFrame(src,ms*1000,edge,edge,Bitmap.createBitmap(64,40,Bitmap.Config.ARGB_8888))}
  frame(800,840);for(ms in listOf(1000L,3000L,5000L,7000L))frame(ms,768)
  assertEquals(4,VideoFrames.sample(f).size)
  ui.setContent{MaterialTheme{MediaStrip(listOf(ChatMedia(id,true)),"movie")}}
  ui.waitUntil(6000){ui.onAllNodesWithText("0:08").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithContentDescription("下载视频").assertHasClickAction()
  ui.onNodeWithTag("media-inline-play-movie-0").performClick()
  ui.onNodeWithTag("media-inline-video-movie-0").assertIsDisplayed()
  ui.onNodeWithTag("media-expand-movie-0").performClick()
  ui.onNodeWithTag("media-inline-video-movie-0").assertDoesNotExist()
  ui.onNodeWithTag("media-video-player").assertIsDisplayed()
  var native:android.widget.VideoView?=null
  ui.runOnIdle{
   fun find(v:android.view.View){
    if(v is android.widget.VideoView)native=v
    if(v is android.view.ViewGroup)for(i in 0 until v.childCount)find(v.getChildAt(i))
   }
   find(requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog().window).decorView)
   val player=requireNotNull(native)
   assertEquals(f.path,org.robolectric.Shadows.shadowOf(player).videoPath)
   assertTrue(player.isPlaying);player.seekTo(3000);assertEquals(3000,player.currentPosition)
  }
  ui.onNodeWithContentDescription("关闭预览").performClick()
  ui.runOnIdle{assertFalse(native!!.isPlaying)}
 }
 @Test fun downloadedOriginalIsPublishedOnlyAfterSuccessfulWrite(){
  val provider=org.robolectric.Robolectric.buildContentProvider(MediaDownloadProvider::class.java).create("media-fixture").get()
  org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("media-fixture",provider)
  val collection=android.net.Uri.parse("content://media-fixture/downloads")
  val photo=ImageReference.newPhoto("png");val raw=png();val source=put(photo,raw)
  MessageMediaFiles.writeDownload(app,ChatMedia(photo,true),source,collection)
  assertEquals("Download/AndCode",provider.inserted!!.getAsString("relative_path"))
  assertEquals(1,provider.inserted!!.getAsInteger("is_pending").toInt());assertTrue(provider.published);assertFalse(provider.removed)
  assertArrayEquals(raw,provider.target.readBytes())
  provider.failOpen=true;provider.published=false
  assertThrows(java.io.FileNotFoundException::class.java){MessageMediaFiles.writeDownload(app,ChatMedia(photo,true),source,collection)}
  assertTrue(provider.removed);assertFalse(provider.published)
 }
 @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
 @Test fun fileLinksPreviewAndWebIntent(){
  val w=Workspace(File(app.filesDir,"links").apply{mkdirs()})
  val html="Cu-Ag-Sn三元相图.html"
  w.resolve(html).writeText("<h1>图表</h1>");w.resolve("note.kt").writeText("// note")
  val opened=mutableListOf<String>();val errors=mutableListOf<String>()
  ui.setContent{MaterialTheme{ReplyDestinations({w},{opened+=it},{errors+=it}){
   Column {MarkdownContent("`$html`"); MarkdownContent("[源码](note.kt)"); MarkdownContent("[网站](https://example.org/demo)")}
  }}}
  ui.onNodeWithText("源码").performFirstLinkClick()
  ui.waitUntil(6000){opened.isNotEmpty()};assertEquals(listOf("note.kt"),opened)
  ui.onNodeWithText("网站").performFirstLinkClick()
  val intent=org.robolectric.Shadows.shadowOf(app).nextStartedActivity
  assertEquals(android.content.Intent.ACTION_VIEW,intent.action);assertEquals("https://example.org/demo",intent.dataString)
  ui.onNodeWithText(html).performFirstLinkClick()
  ui.waitUntil(6000){ui.onAllNodesWithTag("html-preview-webview").fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithTag("html-preview-dialog").assertIsDisplayed()
  ui.onNodeWithContentDescription("关闭网页预览").performClick();assertTrue(errors.isEmpty())
 }
 @Test fun inlineWorkspaceImagesRequireRealFiles(){
  val w=Workspace(File(app.filesDir,"media-reply").apply{mkdirs()})
  w.resolve("chart.png").writeBytes(png())
  val row=Rows.Event().apply{id="files";kind="assistant";detail="导出 `chart.png`，示例 `missing.mp4`";status="COMPLETED"}
  ui.setContent{MaterialTheme{ReplyDestinations({w},{},{}){ReplyText(row,false,null)}}}
  ui.waitUntil(6000){ui.onAllNodesWithTag("media-cover-files-0",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
  ui.onNodeWithTag("media-files-1").assertDoesNotExist()
 }
 @Test fun assistantMediaKeepsCodeBlocksAndOrdinaryLinks(){
  val result=mediaReply("图表\n![预览](exports/chart.png)\n[视频](sandbox:/mnt/data/demo.mp4)\n[文档](note.pdf)\n```\n![示例](skip.png)\n```\nhttps://example.org/test.webm?a=1\n![无效](../escape.jpg)")
  assertEquals(listOf("exports/chart.png","demo.mp4","https://example.org/test.webm?a=1"),result.items.map{it.source})
  assertEquals(listOf(false,true,true),result.items.map{it.video});assertTrue("note.pdf" in result.text && "skip.png" in result.text)
  val literal="请查看图片。\n\n引用文件：\n相册图片";assertEquals(literal,mediaReply(literal).text)
 }
 @Test fun completedTurnShowsOneDownloadAfterTheLongAnswer() {
  val photo = ImageReference.newPhoto("png")
  put(photo, png())
  fun row(key: String, type: String, body: String) = Rows.Event().apply {
   id = key; taskId = "media-thread"; kind = type; detail = body
  }
  val task = Rows.Task().apply { id = "media-thread"; state = "COMPLETED" }
  val events = listOf(
    row("ask", "user", "生成图片"), row("command", "command_job", "{}"),
    row("attachment", EventMedia.KIND, EventMedia(listOf(photo), paths = listOf("灯下.png")).encode()).apply { title = "command" },
    row("answer", "assistant", "预览说明。\n\n".repeat(60) + "[图片](灯下.png)"),
  )
  val actions = ThreadActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
  ui.setContent { MaterialTheme { ThreadView(WorkbenchUi(task = task, events = events), actions, {}) } }
  ui.waitUntil(8000) { ui.onAllNodesWithTag("media-download-results:ask-0").fetchSemanticsNodes().isNotEmpty() }
  ui.onNodeWithTag("turn-results-ask").assertIsDisplayed()
  ui.onAllNodesWithContentDescription("下载图片").assertCountEquals(1)
  ui.onNodeWithTag("media-view-results:ask-0").performClick()
  ui.waitUntil(8000) { ui.onAllNodesWithContentDescription("图片预览").fetchSemanticsNodes().isNotEmpty() }
  ui.onNodeWithContentDescription("关闭预览").performClick()
  ui.onNodeWithTag("turn-results-ask").assertIsDisplayed()
 }

}

class MediaDownloadProvider:android.content.ContentProvider(){
 var inserted:android.content.ContentValues?=null
 var published=false;var removed=false;var failOpen=false
 val target get()=File(requireNotNull(context).cacheDir,"download-fixture.png")
 override fun onCreate()=true
 override fun getType(uri:android.net.Uri)="image/png"
 override fun query(uri:android.net.Uri,p:Array<out String>?,s:String?,a:Array<out String>?,sort:String?):android.database.Cursor?=null
 override fun insert(uri:android.net.Uri,values:android.content.ContentValues?):android.net.Uri{
  inserted=android.content.ContentValues(values);return uri.buildUpon().appendPath("1").build()
 }
 override fun update(uri:android.net.Uri,values:android.content.ContentValues?,s:String?,a:Array<out String>?):Int{
  published=values?.getAsInteger("is_pending")==0;return 1
 }
 override fun delete(uri:android.net.Uri,s:String?,a:Array<out String>?):Int{removed=true;target.delete();return 1}
 override fun openFile(uri:android.net.Uri,mode:String):android.os.ParcelFileDescriptor{
  if(failOpen)throw java.io.FileNotFoundException("fixture")
  return android.os.ParcelFileDescriptor.open(target,android.os.ParcelFileDescriptor.MODE_CREATE or android.os.ParcelFileDescriptor.MODE_TRUNCATE or android.os.ParcelFileDescriptor.MODE_WRITE_ONLY)
 }
}
