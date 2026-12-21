package dev.andcode.workbench

import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import androidx.room.Room
import com.sun.net.httpserver.HttpServer
import dev.andcode.core.*
import dev.andcode.workbench.data.*
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.android.controller.ActivityController
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.*
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Real MainActivity + app-owned Agent + HTTP text stream; only credentials and the host SQLite bridge are injected. */
class ReturningApplication:WorkbenchApplication(){
 override fun createDatabase():WorkbenchDatabase=Room.inMemoryDatabaseBuilder(this,WorkbenchDatabase::class.java).openHelperFactory(JdbcOpenHelperFactory()).allowMainThreadQueries().build()
 override fun createEngine()=WorkbenchModel(this){id,model->ApiConfig(id,"fixture",endpoint,model.ifBlank{"plain-model"},protocol,"fixture-key",reasoningEffort="high")}
 companion object {@Volatile var endpoint="http://127.0.0.1:1/v1";@Volatile var protocol=Protocol.CHAT}
}

class FontFixtureProvider:android.content.ContentProvider(){
 override fun onCreate()=true
 override fun getType(uri:android.net.Uri)="font/ttf"
 override fun query(uri:android.net.Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):android.database.Cursor=android.database.MatrixCursor(arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)).apply{addRow(arrayOf("Fixture.ttf"))}
 override fun openFile(uri:android.net.Uri,mode:String)=android.os.ParcelFileDescriptor.open(java.io.File(requireNotNull(context).cacheDir,"fixture-font.ttf"),android.os.ParcelFileDescriptor.MODE_READ_ONLY)
 override fun insert(uri:android.net.Uri,values:android.content.ContentValues?):android.net.Uri?=null
 override fun delete(uri:android.net.Uri,selection:String?,selectionArgs:Array<out String>?)=0
 override fun update(uri:android.net.Uri,values:android.content.ContentValues?,selection:String?,selectionArgs:Array<out String>?)=0
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=ReturningApplication::class,qualifiers="zh-rCN-w393dp-h810dp")
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class TaskLifecycleTest {
 private lateinit var app:ReturningApplication
 private var activity:ActivityController<MainActivity>?=null
 private var service:ServiceController<TaskService>?=null
 private var previousHandler:Thread.UncaughtExceptionHandler?=null
 @Before fun setup(){app=RuntimeEnvironment.getApplication() as ReturningApplication;previousHandler=Thread.getDefaultUncaughtExceptionHandler();ReturningApplication.protocol=Protocol.CHAT}
 @After fun close(){
  runCatching{app.engine.cancelTask();pump()};runCatching{app.runtime.finish();service?.destroy()};runCatching{activity?.pause()?.stop()?.destroy()};app.runtime.scope.cancel();app.engine.viewModelScopeForTestCancel();runCatching{app.database.close()};Thread.setDefaultUncaughtExceptionHandler(previousHandler)
 }
 private fun WorkbenchModel.viewModelScopeForTestCancel(){androidx.lifecycle.ViewModelStore().apply{put("engine",this@viewModelScopeForTestCancel);clear()}}
 private fun pump(){Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))}
 private fun await(message:String,test:()->Boolean){val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);while(!test()&&System.nanoTime()<end){pump();Thread.sleep(15)};assertTrue(message,test())}
 private fun launch(saved:Bundle?=null){activity=Robolectric.buildActivity(MainActivity::class.java).create(saved).start().resume().visible();await("主目录应完成加载"){app.engine.ui.value.project!=null&&!app.engine.ui.value.projectLoading}}
 private fun profile(){app.database.store().putProfile(Rows.Profile().apply{id="api";name="fixture";model="plain-model";modelsJson="[\"plain-model\"]";baseUrl=ReturningApplication.endpoint;protocol="CHAT";encryptedKey="unused-fixture"})}
 @Test fun reviewFeedbackReturnsToPatchOwnerPreservingBothDrafts(){
  launch()
  val model=app.engine;val project=model.ui.value.project!!.id;val dao=app.database.store()
  fun thread(name:String)=Rows.Task().apply{id=name;projectId=project;prompt=name;state="COMPLETED"}.also{dao.putTask(it)}
  val owner=thread("owner");val second=thread("other")
  val patch=Rows.Patch().apply{id="proposal";projectId=project;taskId=owner.id;path="src/main.kt";before="1";after="2"}
  dao.putPatch(patch);dao.saveComposer(project,owner.id,"原有意见","[\"guide.md\"]")
  model.openTask(second);await("切换到其他会话"){model.ui.value.task?.id==second.id && !model.ui.value.projectLoading}
  model.setDraft("独立草稿")
  model.reviews.edit(patch,ReviewLine(null,1),"保持行为兼容")
  model.prepareReview(model.reviews.batch(patch))
  await("回到补丁原会话"){model.ui.value.task?.id==owner.id && !model.ui.value.busy && !model.ui.value.projectLoading}
  val ui=model.ui.value
  assertEquals(0,ui.tab);assertTrue(ui.draft.startsWith("原有意见\n\n"));assertTrue(ui.draft.contains("保持行为兼容"))
  assertEquals(listOf("guide.md"),ui.references);assertEquals(ui.draft,dao.readComposer(project,owner.id).body)
  assertEquals("独立草稿",dao.readComposer(project,second.id).body)
  assertTrue(model.reviews.batch(patch).isNotEmpty());assertTrue(model.reviews.openBatch(patch).isEmpty());assertTrue(dao.taskEvents(owner.id).isEmpty());assertEquals("PENDING",dao.patch(patch.id).status)
 }
 @Test fun manualApprovalIsOffByDefaultAndCanBePersisted(){
  launch();val model=app.engine
  assertFalse(model.ui.value.manualApproval)
  assertFalse(app.getSharedPreferences("ui",0).getBoolean("manual.approval",false))
  model.setManualApproval(true)
  assertTrue(model.ui.value.manualApproval)
  assertTrue(app.getSharedPreferences("ui",0).getBoolean("manual.approval",false))
  model.setManualApproval(false)
  assertFalse(model.ui.value.manualApproval)
 }
 @Test fun newConversationFromProjectUsesLocalHomeAndPreservesDrafts(){
  launch();val model=app.engine;val home=model.ui.value.project!!.id;val dao=app.database.store()
  val other=runBlocking{model.repo.createProject("独立项目")}
  dao.putTask(Rows.Task().apply{id="existing-home";projectId=home;state="COMPLETED";prompt="历史记录"})
  dao.saveComposer(home,"","主目录草稿","[]")
  model.openProject(other);await("独立项目"){model.ui.value.project?.id==other&&!model.ui.value.projectLoading}
  model.setDraft("外部工作区草稿");model.newConversation()
  await("新会话使用主目录"){model.ui.value.homeDirectory && !model.ui.value.projectLoading && model.ui.value.freshConversation}
  assertNull(model.ui.value.task);assertEquals("主目录草稿",model.ui.value.draft);assertEquals(0,model.ui.value.tab)
  assertEquals("外部工作区草稿",dao.readComposer(other,"").body);assertEquals(2,dao.projects().size)
  model.home();model.newConversation();await("历史列表新建继续使用主目录"){model.ui.value.homeDirectory && !model.ui.value.projectLoading && model.ui.value.freshConversation}
  assertNull(model.ui.value.task);assertEquals("主目录草稿",model.ui.value.draft)
 }
 @Test fun freshConversationRemainsFreshWhenSwitchingToProjectWithExistingHistory(){
  launch();val model=app.engine;val home=model.ui.value.project!!.id
  val targetId=runBlocking{model.repo.createProject("已有会话项目")}
  val previous=Rows.Task().apply{id="target-previous";projectId=targetId;prompt="旧会话";history="[]";state="COMPLETED";created=1;updated=1}
  app.database.store().putTask(previous)
  model.openProject(targetId);await("目标项目旧会话应加载"){!model.ui.value.projectLoading&&model.ui.value.task?.id==previous.id}
  model.openProject(home);await("返回主目录"){!model.ui.value.projectLoading&&model.ui.value.project?.id==home}
  model.newConversation();await("主目录新会话应为空"){!model.ui.value.projectLoading&&model.ui.value.task==null&&model.ui.value.freshConversation}
  model.openProject(targetId);await("切换工作区后应保留空白会话"){!model.ui.value.projectLoading&&model.ui.value.project?.id==targetId}
  assertNull(model.ui.value.task);assertTrue(model.ui.value.freshConversation)
 }
 @Test fun rewindBranchCopiesOnlyTheChosenPrefixAndPreservesTheSource(){
  val repo=Repository(app,app.database);val project=runBlocking{repo.homeProject()}
  val history=listOf(Message("user","first"),Message("assistant","answer 1"),Message("user","second"),Message("assistant","answer 2"))
  val source=Rows.Task().apply{id="rewind-source";projectId=project;prompt="first";this.history=messagesJson(history);state="COMPLETED"}
  app.database.store().putTask(source)
  val events=listOf("first","answer 1","second","answer 2").mapIndexed{i,text->Rows.Event().apply{id="event-$i";taskId=source.id;kind=if(i%2==0)"user" else "assistant";detail=text;created=i.toLong()}}
  events.forEach(app.database.store()::putEvent)
  val branch=runBlocking{repo.createConversationBranch(source.id,history.take(2),events.take(2),"second")}
  assertNotEquals(source.id,branch.id);assertTrue(branch.prompt.startsWith("分支 ·"));assertEquals(messagesJson(history.take(2)),branch.history)
  val branchEvents=runBlocking{repo.events(branch.id)}
  assertEquals(listOf("first","answer 1"),branchEvents.take(2).map{it.detail})
  assertEquals("分支已创建",branchEvents.last().title)
  assertEquals("second",runBlocking{repo.draft(DraftKey(project,branch.id))}.body)
  assertEquals(messagesJson(history),runBlocking{repo.task(source.id)!!}.history)
  assertEquals(events.map{it.detail},runBlocking{repo.events(source.id)}.map{it.detail})
 }
 @Test fun forkKeepsSelectedReplyAndRewindRestoresCurrentDraft(){
  launch();val model=app.engine;val project=model.ui.value.project!!.id;val dao=app.database.store()
  val history=listOf(Message("user","first",turnId="branch-user-1"),Message("assistant","answer 1"),Message("user","second",turnId="branch-user-2"),Message("assistant","answer 2"))
  val source=Rows.Task().apply{id="branch-source";projectId=project;prompt="first";references="/@device/primary/Documents/old.txt";this.history=messagesJson(history);state="COMPLETED"}
  dao.putTask(source)
  val events=listOf("first","answer 1","second","answer 2").mapIndexed{i,text->Rows.Event().apply{id=when(i){0->"branch-user-1";2->"branch-user-2";else->"branch-answer-$i"};taskId=source.id;kind=if(i%2==0)"user" else "assistant";detail=text;created=i.toLong()}}
  events.forEach(dao::putEvent)
  val prefs=app.getSharedPreferences("ui",0)
  prefs.edit().putString("target.$project.${source.id}","实现目标").putString("targetplan.$project.${source.id}",GoalPlan.json(listOf(GoalStep("已验证","completed","测试通过"))).toString()).commit()
  model.openTask(source);await("源会话应打开"){model.ui.value.task?.id==source.id&&!model.ui.value.projectLoading}
  assertEquals("实现目标",model.ui.value.targetGoal);assertEquals(1,model.ui.value.goalPlan.size)
  model.forkConversation();await("应进入新分支"){model.ui.value.task?.id!=source.id&&!model.ui.value.projectLoading&&!model.ui.value.busy}
  val fork=model.ui.value.task!!
  assertEquals("实现目标",model.ui.value.targetGoal);assertEquals(1,model.ui.value.goalPlan.size)
  assertEquals(history.map{it.content},parseMessages(fork.history).map{it.content})
  assertEquals(2,rewindableUserEvents(model.ui.value).size)
  assertNotEquals("branch-user-1",parseMessages(fork.history).first().turnId)
  model.openTask(source);await("应返回源会话"){model.ui.value.task?.id==source.id&&!model.ui.value.projectLoading}
  model.forkConversationFrom("branch-answer-1");await("从回复 fork 应保留回复上下文"){model.ui.value.task?.id!=source.id&&!model.ui.value.projectLoading&&!model.ui.value.busy}
  assertEquals(history.take(2).map{it.content},parseMessages(model.ui.value.task!!.history).map{it.content})
  assertEquals("",model.ui.value.draft)
  model.openTask(source);await("应再次返回源会话"){model.ui.value.task?.id==source.id&&!model.ui.value.projectLoading}
  model.setChatQuote("回退后应移除的引用")
  model.consumeNotice()
  model.rewindConversation("branch-user-2");await("当前会话应原位回退"){model.ui.value.task?.id==source.id&&!model.ui.value.projectLoading&&!model.ui.value.busy}
  assertEquals(listOf("first","answer 1"),parseMessages(model.ui.value.task!!.history).map{it.content})
  assertEquals("No success snackbar after rewind","",model.ui.value.notice)
  assertEquals("second",model.ui.value.draft);assertEquals("实现目标",model.ui.value.targetGoal);assertTrue(model.ui.value.goalPlan.isEmpty())
  assertNull("quote for a removed checkpoint must not survive rewind",model.ui.value.activeChatQuote)
  assertEquals(messagesJson(history.take(2)),runBlocking{model.repo.task(source.id)!!}.history)
  assertEquals("[]",runBlocking{model.repo.task(source.id)!!}.references)
  assertEquals(listOf("first","answer 1"),runBlocking{model.repo.events(source.id)}.map{it.detail})
  assertEquals("second",dao.readComposer(project,source.id).body)
  assertEquals(4,parseMessages(dao.task(fork.id).history).size)
  model.openTask(source);await("重新打开后草稿保留"){!model.ui.value.projectLoading && model.ui.value.draft=="second"}
 }
 @Test fun fontImportSwitchRestoreAndFailedReplacementUseRealModelState(){
  launch();val model=app.engine
  val original=java.io.File(app.cacheDir,"fixture-font.ttf")
  app.resources.openRawResource(R.font.anthropic_serif_sc_regular).use{input->original.outputStream().use{input.copyTo(it)}}
  val provider=FontFixtureProvider().apply{attachInfo(app,android.content.pm.ProviderInfo().apply{authority="font-fixture"})}
  org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("font-fixture",provider)
  val uri=android.net.Uri.parse("content://font-fixture/fixture")
  model.installFont(uri);await("字体应完成安装"){!model.ui.value.busy&&model.ui.value.fontPath.isNotBlank()}
  val installed=model.ui.value.fontPath
  assertNotEquals(original.absolutePath,installed);assertEquals("Fixture",model.ui.value.fontName)
  assertEquals(1,model.ui.value.installedFonts.size);assertArrayEquals(original.readBytes(),java.io.File(installed).readBytes())
  model.resetFont();assertEquals("",model.ui.value.fontPath);assertEquals(1,model.ui.value.installedFonts.size)
  model.selectFont(installed);assertEquals(installed,model.ui.value.fontPath)
  original.writeText("broken font")
  model.installFont(uri);await("错误字体应结束处理"){!model.ui.value.busy}
  assertEquals(installed,model.ui.value.fontPath);assertTrue(java.io.File(installed).isFile)
  model.removeFont(installed);await("应移除自定义字体"){!model.ui.value.busy&&model.ui.value.installedFonts.isEmpty()}
  assertEquals("",model.ui.value.fontPath);assertTrue(original.isFile);assertFalse(java.io.File(installed).exists())
 }
 @Test fun rewindingFirstCheckpointAndSendingAgainCreatesOneNewTurn(){StreamFixture().use{server->
  ReturningApplication.endpoint=server.url;profile();launch();val model=app.engine;val project=model.ui.value.project!!;val dao=app.database.store()
  val history=listOf(Message("user","first",turnId="rewind-first-user"),Message("assistant","answer 1"),Message("user","second",turnId="rewind-second-user"),Message("assistant","answer 2"))
  val source=Rows.Task().apply{id="rewind-first-send";projectId=project.id;prompt="first";profileId="api";providerName="fixture";baseUrl=server.url;this.model="plain-model";protocol="CHAT";this.history=messagesJson(history);state="COMPLETED"}
  dao.putTask(source)
  listOf("first","answer 1","second","answer 2").forEachIndexed{i,text->dao.putEvent(Rows.Event().apply{id=when(i){0->"rewind-first-user";2->"rewind-second-user";else->"rewind-answer-$i"};taskId=source.id;kind=if(i%2==0)"user" else "assistant";detail=text;created=i.toLong()+1})}
  model.openTask(source);await("首节点测试会话应打开"){model.ui.value.task?.id==source.id&&!model.ui.value.projectLoading}
  model.rewindConversation("rewind-first-user");await("首节点回退应完成"){model.ui.value.task?.id==source.id&&!model.ui.value.projectLoading&&!model.ui.value.busy}
  assertTrue(parseMessages(model.ui.value.task!!.history).isEmpty());assertEquals("first",model.ui.value.draft)
  model.submitTask();service=Robolectric.buildService(TaskService::class.java).create()
  await("空历史回退后首发应收到请求"){if(app.runtime.status.value.active)app.runtime.serviceReady();server.lastRequest.isNotEmpty()}
  finish(server)
  assertEquals(1,model.ui.value.events.count{it.kind=="user"});assertEquals("first",model.ui.value.events.single{it.kind=="user"}.detail)
 }}
 private fun begin(server:StreamFixture){ReturningApplication.endpoint=server.url;profile();launch();val model=app.engine;model.setDraft("只回复文字，不调用工具");model.submitTask();pump();service=Robolectric.buildService(TaskService::class.java).create();pump();await("应收到首段普通回复"){model.ui.value.events.any{it.kind=="assistant"&&it.detail.contains("FIRST_TEXT")}};assertTrue(app.runtime.status.value.active)}
 private fun finish(server:StreamFixture){server.release.countDown();await("普通回复应完成"){!app.runtime.status.value.active&&app.engine.ui.value.task?.state=="COMPLETED"};assertTrue(app.engine.ui.value.events.any{it.kind=="assistant"&&it.detail.contains("FINAL_TEXT")});assertEquals(1,server.requests.get())}
 @Test fun newConversationAndDraftAreAvailableDuringAnotherRunningTask(){StreamFixture().use{server->
  begin(server);val model=app.engine;val active=model.ui.value.runningId
  model.newConversation();await("新会话应打开并加载独立草稿"){!model.ui.value.projectLoading&&model.ui.value.task==null&&model.ui.value.freshConversation}
  assertEquals(active,model.ui.value.runningId)
  model.setDraft("切换后写的新会话草稿");assertEquals("切换后写的新会话草稿",model.ui.value.draft)
  server.release.countDown();await("原任务应结束，当前草稿仍属于新会话"){!app.runtime.status.value.active && runBlocking{model.repo.task(active)?.state=="COMPLETED"}}
  assertEquals("切换后写的新会话草稿",model.ui.value.draft);assertNull(model.ui.value.task)
 }}
 @Test fun repeatedStopAndStaleNotificationCannotCancelTheNextTurn(){StreamFixture().use{server->
  begin(server);val model=app.engine;val old=service!!;val oldRun=app.runtime.runId
  repeat(5){model.cancelTask()}
  await("停止应保留会话并清空运行状态"){model.ui.value.runningId.isBlank() && model.ui.value.task?.state=="CANCELLED" && !app.runtime.status.value.active}
  assertTrue(model.ui.value.events.any{it.status=="CANCELLED" && it.detail.contains("FIRST_TEXT")})
  model.setDraft("继续第二轮");model.submitTask();pump()
  service=Robolectric.buildService(TaskService::class.java).create();pump()
  await("第二轮应开始"){server.requests.get()==2 && model.ui.value.events.any{it.status=="RUNNING" && it.detail.contains("FIRST_TEXT")}}
  assertNotEquals(oldRun,app.runtime.runId)
  old.destroy()
  service!!.get().onStartCommand(android.content.Intent().setAction(TaskService.STOP).putExtra(TaskService.RUN,oldRun),0,2)
  server.release.countDown()
  await("前一轮停止操作不能影响新任务"){model.ui.value.runningId.isBlank() && model.ui.value.task?.state=="COMPLETED"}
  assertTrue(model.ui.value.events.any{it.status=="COMPLETED" && it.detail.contains("FINAL_TEXT")})
 }}
 @Test fun backgroundCurlCanFinishWhileUiIsStopped(){backgroundTransfer(false)}
 @Test fun notificationStopsInFlightCurl(){backgroundTransfer(true)}
 private fun backgroundTransfer(cancel:Boolean){
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  val url="http://127.0.0.1:${server.address.port}"
  val release=CountDownLatch(1);val awaiting=CountDownLatch(1);val calls=AtomicInteger();val sent=AtomicInteger()
  val received=java.util.Collections.synchronizedList(mutableListOf<String>())
  server.createContext("/v1"){e->
   received+=e.requestBody.bufferedReader().readText()
   val args=JsonPrimitive("""{"url":"$url/data"}""")
   val result=if(calls.incrementAndGet()==1)"""{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":"","tool_calls":[{"id":"transfer","type":"function","function":{"name":"curl","arguments":$args}}]}}]}""" else """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"处理完成"}}]}"""
   val bytes=result.toByteArray();e.responseHeaders.add("Content-Type","application/json");e.sendResponseHeaders(200,bytes.size.toLong());e.responseBody.use{it.write(bytes)}
  }
  server.createContext("/data"){e->
   sent.incrementAndGet();e.requestBody.close();awaiting.countDown();release.await(25,TimeUnit.SECONDS)
   runCatching{val bytes="BACKGROUND_HTTP_RESULT".toByteArray();e.sendResponseHeaders(200,bytes.size.toLong());e.responseBody.use{it.write(bytes)}};e.close()
  };server.start()
  try{
   ReturningApplication.endpoint="$url/v1";profile();launch();val model=app.engine
   model.selectPhoneAccess(PhoneAccess(curl=true));assertTrue(model.ui.value.phoneAccess.curl)
   // Robolectric records startForegroundService but does not deliver it. Prepare the
   // controller before the real task's startup deadline, then deliver onCreate immediately.
   val host=Robolectric.buildService(TaskService::class.java)
   model.setDraft("后台读取测试数据");model.submitTask()
   if(!app.runtime.status.value.active)pump()
   assertTrue(app.runtime.status.value.active);service=host.create();pump()
   await("请求应到达本地测试接口"){awaiting.count==0L || !app.runtime.status.value.active}
   if(awaiting.count!=0L)fail("请求未送达；模型请求 ${calls.get()} 次，${model.ui.value.notice}，${runBlocking{app.diagnostics.report()}.take(2800)}")
   activity!!.pause().stop();pump();assertFalse(app.runtime.appVisible)
   if(cancel){
    val intent=android.content.Intent().setAction(TaskService.STOP).putExtra(TaskService.RUN,app.runtime.runId)
    service!!.get().onStartCommand(intent,0,1)
   }else release.countDown()
   await("后台传输应结束、撤销本轮开关"){!app.runtime.status.value.active && model.ui.value.runningId.isBlank() && !model.ui.value.phoneAccess.any}
   assertEquals(if(cancel)"CANCELLED" else "COMPLETED",model.ui.value.task?.state)
   assertEquals(1,sent.get());assertEquals(if(cancel)1 else 2,calls.get())
   assertTrue("\"curl\"" in received.first());assertFalse("phone_use\"" in received.first())
   if(!cancel){assertTrue("BACKGROUND_HTTP_RESULT" in received.last());assertTrue(model.ui.value.events.any{it.kind=="curl" && it.status=="COMPLETED"})}
   activity!!.restart().start().resume().visible();pump()
  }finally{release.countDown();server.stop(0)}
 }
 @Test fun currentNotificationStopsBackgroundStream(){StreamFixture(Protocol.RESPONSES).use{server->
  ReturningApplication.protocol=Protocol.RESPONSES;begin(server);activity!!.pause().stop()
  val intent=android.content.Intent().setAction(TaskService.STOP).putExtra(TaskService.RUN,app.runtime.runId)
  service!!.get().onStartCommand(intent,0,1)
  await("通知停止应在后台结束请求"){!app.runtime.status.value.active && app.engine.ui.value.runningId.isEmpty()}
  activity!!.restart().start().resume().visible();pump()
  assertEquals("CANCELLED",app.engine.ui.value.task?.state);assertEquals(1,server.requests.get())
 }}
 @Test fun filesResumeOnlyOnDemandAndExplicitCloseClearsSelection(){
  launch()
  val m=app.engine
  val p=m.ui.value.project!!
  val dao=app.database.store()
  val w=m.repo.workspace(p)
  w.write("lab/run.txt","saved")
  dao.navigation(p.id,1,"lab/run.txt")
  m.openProject(p.id)
  await("remember path, no file read on startup"){m.ui.value.resumeFile=="lab/run.txt"&&!m.ui.value.projectLoading}
  assertTrue(m.ui.value.files.isEmpty());assertEquals("",m.ui.value.editorPath)
  m.setTab(1)
  await("restore nested file"){m.ui.value.editorText=="saved"}
  assertEquals("lab",m.ui.value.directoryPath)
  m.closeFile();m.setTab(0)
  await("close and tab change persisted") { dao.project(p.id).let { it.tab == 0 && it.lastFile.isEmpty() } }
  var reopened = false
  m.openProject(p.id, onReady = { reopened = true })
  await("reopen the same workspace") { reopened }
  assertEquals("", m.ui.value.resumeFile)
  m.setTab(1);pump();assertEquals("",m.ui.value.editorPath)
 }
 @Test fun missingResumeFileReturnsToRootAndClearsSavedPath(){
  launch()
  val m = app.engine
  val p = m.ui.value.project!!
  val dao = app.database.store()
  m.repo.workspace(p).write("lab/run.txt", "saved")
  dao.navigation(p.id,1,"gone/no.txt");m.openProject(p.id)
  await("missing resume path"){m.ui.value.resumeFile=="gone/no.txt"&&!m.ui.value.projectLoading}
  m.setTab(1)
  fun atRoot() = m.ui.value.let { !it.editorLoading && it.editorPath.isBlank() && "lab/" in it.files }
  try {
   await("missing file falls back to root") { atRoot() }
   await("invalid persisted path cleared") { dao.project(p.id).lastFile.isBlank() }
   pump()
   assertTrue(atRoot())
  } catch (e: AssertionError) {
   val u = m.ui.value
   throw AssertionError("${e.message}: tab=${u.tab}, dir=${u.directoryPath}, file=${u.editorPath}, rows=${u.files}, summary=${u.workspaceSummary}, notice=${u.notice}", e)
  }
  assertEquals("", m.ui.value.directoryPath)
  assertFalse(m.ui.value.editorDirty)
 }
 @Test fun scopedFileSearchAndHistoryRespectTheirOwners(){
  launch()
  val m=app.engine;val p=m.ui.value.project!!;val w=m.repo.workspace(p)
  w.write("lab/测量/run.txt","foo");w.write("lab-old/run.txt","foo")
  val names=runBlocking{w.browserMatches("lab","run.txt","",listOf("lab/测量/"))}
  assertEquals(listOf("lab/测量/run.txt"),names.map{it.path})
  m.setTab(1);m.listWorkspaceDirectory("lab")
  await("lab directory"){"lab/测量/" in m.ui.value.files}
  m.setQuery("foo");m.search()
  await("scoped results"){m.ui.value.searchResult!=null}
  assertEquals(names.map{it.path},m.ui.value.searchResult!!.hits.map{it.path})
  val other=runBlocking{m.repo.createProject("archive")}
  val dao=app.database.store()
  repeat(24){i->dao.putTask(Rows.Task().apply{id="row$i";projectId=if(i==0)other else p.id;updated=i.toLong();prompt="row$i";state="COMPLETED"})}
  assertEquals(20,dao.tasks().size)
  val all=runBlocking{m.repo.historyPreviews()}
  assertEquals(24,all.size);assertEquals(other,all.last().projectId)
  assertFalse(dao.projectTasks(p.id).any{it.projectId==other})
  m.openTask(all.last());await("open original project"){m.ui.value.task?.id=="row0"&&!m.ui.value.projectLoading}
  assertEquals(other,m.ui.value.project?.id);assertNull(m.ui.value.searchResult)
 }
 @Test fun pickerLoadsFilesWithoutOpeningFileTabAndLargePreviewCanReopenFullText(){
  launch();val model=app.engine;val project=model.ui.value.project!!;val w=model.repo.workspace(project)
  w.write("paper/large.txt","a".repeat(30000));w.write("data/b.csv","a,b")
  assertTrue(model.ui.value.files.isEmpty())
  val hits=runBlocking{model.referenceFiles("","")};assertTrue(hits.any{it.directory && it.path=="paper"})
  val found=runBlocking{model.referenceFiles("","large")}.single().path
  model.applyPickedReferences(listOf(found,"data/b.csv"));assertEquals(2,model.ui.value.references.size)
  model.openFile(found);assertFalse(model.ui.value.editorDirty)
  await("大文件应先分页"){!model.ui.value.editorLoading && model.ui.value.editorHasMore}
  assertTrue(model.ui.value.editorFullAvailable);model.openFile(found,fullFile=true)
  await("仍可打开原文编辑"){!model.ui.value.editorLoading && !model.ui.value.editorPaged}
  assertEquals(30000,model.ui.value.editorText.length);assertFalse(model.ui.value.editorDirty)
 }
 @Test fun pressingHomeAndReturningDoesNotRestartThePlainTextRequest(){StreamFixture().use{server->
  begin(server);val engine=app.engine;val task=engine.ui.value.task!!.id
  repeat(3){activity!!.pause().stop();assertFalse(app.runtime.appVisible);assertTrue(app.runtime.status.value.active);activity!!.restart().start().newIntent(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)).resume().visible();pump();assertTrue(app.runtime.appVisible);assertSame(engine,app.engine);assertEquals(task,engine.ui.value.task!!.id)}
  finish(server)
 }}
 @Test fun destroyingAndRecreatingActualActivityKeepsTheRunningAgent(){StreamFixture().use{server->
  begin(server);val engine=app.engine;val id=engine.ui.value.task!!.id;val saved=Bundle()
  activity!!.pause().saveInstanceState(saved).stop().destroy();activity=null
  val bytes=Parcel.obtain().let{p->try{p.writeBundle(saved);p.dataSize()}finally{p.recycle()}};assertTrue("状态 Bundle 不应包含对话正文: $bytes",bytes<128*1024)
  launch(saved);assertSame(engine,app.engine);assertEquals(id,engine.ui.value.task!!.id);finish(server)
 }}
 @Test fun plainReplyCanCompleteWhileActivityIsStoppedThenRenderOnReturn(){StreamFixture().use{server->
  begin(server);activity!!.pause().stop();finish(server);activity!!.restart().start().resume().visible();pump();assertEquals("COMPLETED",app.engine.ui.value.task!!.state);assertEquals(1,server.requests.get())
 }}
 @Test fun coldStartPreservesInterruptedTextAndNeverAutoReplaysTheRequest(){
  val repo=Repository(app,app.database);val home=runBlocking{repo.homeProject()};profile()
  app.database.store().putTask(Rows.Task().apply{id="old-task";projectId=home;profileId="api";prompt="previous";history="[]";state="RUNNING"})
  app.database.store().putEvent(Rows.Event().apply{id="old-reply";taskId="old-task";kind="assistant";detail="PARTIAL_ANSWER";status="RUNNING"})
  launch();await("上次进程中断应标记 INTERRUPTED"){app.engine.ui.value.task?.state=="INTERRUPTED"}
  assertEquals("PARTIAL_ANSWER",app.engine.ui.value.events.single().detail);assertEquals("INTERRUPTED",app.engine.ui.value.events.single().status);assertFalse(app.runtime.status.value.active)
 }
 @Test fun storageFailureDuringBackgroundReplyDoesNotEscapeAndKillTheActivity(){StreamFixture().use{server->
  begin(server);activity!!.pause().stop();app.database.close();server.release.countDown()
  await("任务服务应在存储异常后结束"){!app.runtime.status.value.active&&app.engine.ui.value.runningId.isEmpty()}
  activity!!.restart().start().resume().visible();pump();assertFalse(activity!!.get().isFinishing)
  await("存储异常应有诊断记录"){runBlocking{app.diagnostics.report()}.contains("task-coroutine")||runBlocking{app.diagnostics.report()}.contains("task-final-refresh")}
  assertEquals(1,server.requests.get())
 }}
 @Test fun responsesPlainTextAlsoSurvivesReturningFromDesktop(){
  ReturningApplication.protocol=Protocol.RESPONSES
  StreamFixture(Protocol.RESPONSES).use{server->begin(server);activity!!.pause().stop();activity!!.restart().start().resume().visible();pump();finish(server)}
 }
 @Test fun notificationReentryPreservesTheInMemoryPartialAnswer(){StreamFixture().use{server->
  begin(server);val id=app.engine.ui.value.task!!.id;app.engine.setTab(1);activity!!.pause().stop()
  activity!!.restart().start().newIntent(android.content.Intent(activity!!.get(),MainActivity::class.java).putExtra("show_running",true)).resume().visible();pump()
  assertEquals(id,app.engine.ui.value.task!!.id);assertEquals(0,app.engine.ui.value.tab);assertTrue(app.engine.ui.value.events.any{it.kind=="assistant"&&it.detail.contains("FIRST_TEXT")});finish(server)
 }}
 @Test fun checkpointNeverOverwritesCompletedReplyOrAnotherTask():Unit=runBlocking {
  val repo=Repository(app,app.database);val home=repo.homeProject()
  app.database.store().putTask(Rows.Task().apply{id="checkpoint-task";projectId=home;prompt="fixture";state="RUNNING"})
  val id=repo.createEvent("checkpoint-task","assistant","AI 回复","","RUNNING","")
  assertEquals(0,repo.checkpointEvent("different-task",id,"wrong"))
  assertEquals(1,repo.checkpointEvent("checkpoint-task",id,"partial"))
  assertEquals("partial",repo.events("checkpoint-task").single().detail)
  repo.updateEvent(id,"FINAL_TEXT","COMPLETED")
  assertEquals(0,repo.checkpointEvent("checkpoint-task",id,"late checkpoint"))
  assertEquals("FINAL_TEXT",repo.events("checkpoint-task").single().detail)
 }
 @Test fun targetGoalMovesFromDraftToThreadAndNeverLeaksToANewConversation(){StreamFixture().use{server->
  ReturningApplication.endpoint=server.url;profile();launch();val model=app.engine
  val base=model.ui.value.contextOverhead;model.setTargetGoal("TARGET_PERSISTENCE_FIXTURE")
  assertTrue(model.ui.value.contextOverhead>base);assertEquals("TARGET_PERSISTENCE_FIXTURE",model.ui.value.targetGoal)
  model.setDraft("按目标推进");model.submitTask()
  service=Robolectric.buildService(TaskService::class.java).create()
  await("目标请求应开始"){if(app.runtime.status.value.active)app.runtime.serviceReady();model.ui.value.events.any{it.kind=="assistant"&&it.detail.contains("FIRST_TEXT")}}
  val task=model.ui.value.task!!;assertTrue(server.lastRequest.contains("TARGET_PERSISTENCE_FIXTURE"));assertTrue(server.lastRequest.contains("update_goal_plan"))
  model.setTargetGoal("should-not-change");assertEquals("TARGET_PERSISTENCE_FIXTURE",model.ui.value.targetGoal)
  finish(server)
  await("任务收尾应完成"){model.ui.value.runningId.isEmpty()&&!model.ui.value.projectLoading};pump()
  model.newConversation();await("新会话应加载"){!model.ui.value.projectLoading&&model.ui.value.task==null}
  assertEquals("",model.ui.value.targetGoal);assertTrue(model.ui.value.goalPlan.isEmpty())
  model.openTask(task);await("应恢复目标会话"){!model.ui.value.projectLoading&&model.ui.value.task?.id==task.id}
  assertEquals("TARGET_PERSISTENCE_FIXTURE",model.ui.value.targetGoal)
  model.setTargetGoal("");assertEquals("",model.ui.value.targetGoal)
 }}
 @Test fun targetAndPersistedPlanHaveSeparateKeysForEachConversation(){
  launch();val model=app.engine;val project=model.ui.value.project!!
  val first=Rows.Task().apply{id="goal-first";projectId=project.id;prompt="first";state="COMPLETED"}
  val second=Rows.Task().apply{id="goal-second";projectId=project.id;prompt="second";state="COMPLETED"}
  app.database.store().putTask(first);app.database.store().putTask(second)
  val plan=listOf(GoalStep("读取入口","completed","文件已读取"),GoalStep("检查测试","in_progress"))
  app.getSharedPreferences("ui",0).edit().putString("target.${project.id}.${first.id}","FIRST_GOAL").putString("targetplan.${project.id}.${first.id}",GoalPlan.json(plan).toString()).putString("target.${project.id}.${second.id}","SECOND_GOAL").apply()
  model.openTask(first);await("第一会话目标应加载"){!model.ui.value.projectLoading&&model.ui.value.task?.id==first.id}
  assertEquals("FIRST_GOAL",model.ui.value.targetGoal);assertEquals(plan,model.ui.value.goalPlan)
  model.openTask(second);await("第二会话目标应加载"){!model.ui.value.projectLoading&&model.ui.value.task?.id==second.id}
  assertEquals("SECOND_GOAL",model.ui.value.targetGoal);assertTrue(model.ui.value.goalPlan.isEmpty())
  model.deleteConversation(first);await("已删会话不再保留目标"){model.ui.value.deletingId.isEmpty()&&!app.getSharedPreferences("ui",0).contains("target.${project.id}.${first.id}")}
  assertFalse(app.getSharedPreferences("ui",0).contains("targetplan.${project.id}.${first.id}"));assertEquals("SECOND_GOAL",model.ui.value.targetGoal)
 }
 @Test fun macaronPaletteSelectionPersistsWithoutChangingTheChosenLightDarkMode(){
  launch();val model=app.engine;model.setTheme(2);model.setPalette(3)
  assertEquals(2,model.ui.value.theme);assertEquals(3,model.ui.value.palette)
  assertEquals(3,app.getSharedPreferences("ui",0).getInt("palette",-1));assertEquals(2,app.getSharedPreferences("ui",0).getInt("theme",-1))
 }

 @Test fun auditLongUserMessageSurvivesStorageAndRewind(){
  profile();launch();val model=app.engine;val p=model.ui.value.project!!;val repo=model.repo
  val prompt="0".repeat(31000)+"🧪"+"x".repeat(31000)+"END"
  val cfg=ApiConfig("api","Fixture",ReturningApplication.endpoint,"plain-model",Protocol.CHAT,"fixture-key")
  val turn=runBlocking{repo.beginTurn(p,null,cfg,prompt,listOf("paper.docx"))}
  runBlocking{repo.history(turn.task.id,listOf(Message("user",prompt+"\n引用文件 paper.docx\nDATA",turnId=turn.userEventId)));repo.state(turn.task.id,TaskState.COMPLETED)}
  model.openTask(turn.task);await("source"){model.ui.value.task?.id==turn.task.id && !model.ui.value.projectLoading}
  val stored=model.ui.value.events.single().detail
  model.rewindConversation(turn.userEventId);await("rewound"){model.ui.value.task?.id==turn.task.id && !model.ui.value.projectLoading && !model.ui.value.busy}
  assertEquals("rewind draft truncated",prompt.length,model.ui.value.draft.length);assertEquals(prompt,model.ui.value.draft)
  assertEquals(prompt+"\n\n引用文件：\npaper.docx",stored);assertTrue(model.ui.value.references.isEmpty())
 }
 @Test fun auditLongFinalResponseSurvivesCheckpointAndBranch():Unit=runBlocking {
  val repo=Repository(app,app.database);val home=repo.homeProject();val dao=app.database.store()
  dao.putTask(Rows.Task().apply{id="long";projectId=home;prompt="fixture";state="RUNNING"})
  val id=repo.createEvent("long","assistant","AI 回复","","RUNNING","")
  val text="x".repeat(29999)+"🧪正文尾部";repo.checkpointEvent("long",id,text)
  repo.updateEvent(id,text,"COMPLETED");repo.state("long",TaskState.COMPLETED)
  val stored=repo.events("long");assertEquals(text.length,stored.single().detail.length)
  val branch=repo.createConversationBranch("long",listOf(Message("assistant",text)),stored)
  assertEquals(text,repo.events(branch.id).first().detail)
 }
 @Test fun auditLiveContextBreakdownIncludesTheCurrentRequest(){StreamFixture().use{server->
  ReturningApplication.endpoint=server.url;profile();launch();val model=app.engine
  model.setDraft("本轮输入应可见");model.submitTask()
  service=Robolectric.buildService(TaskService::class.java).create()
  await("本轮应发出请求"){if(app.runtime.status.value.active)app.runtime.serviceReady();server.requests.get()==1 && model.ui.value.lastContextBudget!=null}
  val s=model.ui.value
  assertTrue(s.runningId==s.task!!.id && s.lastContextBudget!=null)
  val parts=contextParts(s.task!!.history,s.projectSystem,s.contextOverhead)
  assertTrue("missing current prompt from context legend: $parts",parts.any{it.index==2})
  finish(server)
 }}
 @Test fun auditSystemChangeDoesNotResurrectOutdatedServerUsage(){
  profile();launch();val model=app.engine;val home=model.ui.value.project!!.id
  val t=Rows.Task().apply{id="saved-report";projectId=home;profileId="api";this.model="plain-model";prompt="旧消息";state="COMPLETED";history=messagesJson(listOf(Message("user",prompt),Message("assistant","ANSWER")))}
  app.database.store().putTask(t);app.getSharedPreferences("ui",0).edit().putInt("context.usage.${t.id}",12221).commit()
  model.openTask(t);await("saved report"){model.ui.value.task?.id==t.id && !model.ui.value.projectLoading}
  assertTrue(model.ui.value.contextTokensExact)
  model.saveCustomPrompt("按文件顺序引用"){};val local=model.ui.value.contextTokens
  model.openTask(t);await("reopen"){!model.ui.value.projectLoading};pump()
  val s=model.ui.value;assertFalse("old usage was restored after changing system",s.contextTokensExact)
  val expected=ContextTokens.withOverhead(parseMessages(t.history),s.contextOverhead)
  assertEquals(expected,local);assertEquals(expected,s.contextTokens)
 }
 @Test fun auditPlanModeRoundTripUsesCurrentToolDefinitions(){
  profile();launch();val model=app.engine;val first=model.ui.value
  model.setPlanMode(true);val plan=model.ui.value
  assertNotEquals(first.projectSystem,plan.projectSystem)
  assertEquals(ContextTokens.text(plan.projectSystem)+ContextTokens.text(Agent.tools(planMode=true).toString())+256,plan.contextOverhead)
  model.setPlanMode(false);assertEquals(first.contextOverhead,model.ui.value.contextOverhead)
 }
 @Test fun auditSwitchingEffortDoesNotUndoModelSelection(){
  profile();val dao=app.database.store();dao.putProfile(dao.profile("api").apply{modelsJson="[\"plain-model\",\"other-model\"]"});launch()
  val model=app.engine;val home=model.ui.value.project!!.id
  val t=Rows.Task().apply{id="saved-model";projectId=home;profileId="api";this.model="plain-model";state="COMPLETED";prompt="旧模型"};dao.putTask(t)
  model.openTask(t);await("select"){model.ui.value.task?.id==t.id&&!model.ui.value.projectLoading}
  model.selectProfile("api","other-model");assertEquals("other-model",model.ui.value.modelId)
  model.selectEffort("ultra");await("effort"){model.ui.value.profiles.first().reasoningEffort=="ultra"}
  model.refresh();await("refresh finishes"){model.ui.value.project?.selectedModel=="other-model"}
  assertEquals("other-model",model.ui.value.modelId)
 }
 @Test fun auditWorkspaceJumpToLongLineOpensCorrectPreview(){
  launch();val model=app.engine;val w=model.repo.workspace(model.ui.value.project!!)
  val raw="a".repeat(21000)+"🧪"+"b".repeat(79)+"TAIL";w.write("note.txt",raw)
  model.setQuery("TAIL");model.search();await("hit"){!model.ui.value.busy && model.ui.value.searchResult!=null}
  val h=model.ui.value.searchResult!!.hits.single();model.clearSearch()
  model.openFile(h.path,startLine=h.line,startColumn=(h.column-80).coerceAtLeast(1),previewHit=true)
  await("preview"){!model.ui.value.editorLoading}
  val ui=model.ui.value;assertTrue(ui.editorPaged);assertFalse(ui.editorDirty);assertTrue(ui.editorText.contains("TAIL"));assertTrue("split UTF-16 hit",ui.editorText.contains("🧪"))
  assertEquals(raw,w.read("note.txt"))
 }

 @Test fun auditLargeHistoryAndEventReadThroughUtf8Slices():Unit=runBlocking {
  val repo=Repository(app,app.database);val home=repo.homeProject();val dao=app.database.store()
  val id="wide-body";val n=Store.BODY_BYTES
  dao.putTask(Rows.Task().apply{this.id=id;projectId=home;prompt="wide";state="COMPLETED"})
  val body="x".repeat(n-1)+"🧪"+"研𠀀".repeat(300000)+"\r\nEND"
  assertTrue(body.toByteArray().size>2*1024*1024)
  val list=listOf(Message("user","问",turnId="turn"),Message("assistant",body))
  repo.history(id,list);val event=repo.createEvent(id,"assistant","AI 回复",body,"COMPLETED","")
  assertTrue(dao.taskHead(id).overflow);assertTrue(dao.eventHeads(id).single().overflow)
  assertEquals(n,dao.detailSlice(event,1).size);assertEquals(n,dao.historySlice(id,1).size)
  assertEquals(list,parseMessages(repo.task(id)!!.history));assertEquals(body,repo.events(id).single().detail)
  val exact="x".repeat(n-1)+"🧪"+"z".repeat(n-3)
  assertEquals(2*n,exact.toByteArray().size);repo.updateEvent(event,exact,"COMPLETED")
  assertEquals(exact,repo.events(id).single().detail)
  assertEquals("[]",repo.tasks(home).single{it.id==id}.history)
 }
 @Test fun auditRewindKeepsLiteralReferenceHeadingInPastedText(){
  profile();launch();val model=app.engine;val p=model.ui.value.project!!;val repo=model.repo
  val cfg=ApiConfig("api","fixture",ReturningApplication.endpoint,"plain-model",Protocol.CHAT,"fixture-key")
  val text="资料正文\n\n引用文件：\n这是用户手写的内容\n结论不得丢失。"
  for(refs in listOf(emptyList(),listOf("真实附件.docx"))){
   val turn=runBlocking{repo.beginTurn(p,null,cfg,text,refs)}
   val body=TargetMode.turnPrompt("核对正文",emptyList(),text)+if(refs.isEmpty())"" else "\n引用文件 真实附件.docx（当前工作副本）：\n数据"
   runBlocking{repo.history(turn.task.id,listOf(Message("user",body,turnId=turn.userEventId)));repo.state(turn.task.id,TaskState.COMPLETED)}
   model.openTask(turn.task);await("打开用户原文"){model.ui.value.task?.id==turn.task.id && !model.ui.value.projectLoading}
   model.rewindConversation(turn.userEventId);await("回退完成"){model.ui.value.task?.id==turn.task.id && !model.ui.value.projectLoading && !model.ui.value.busy}
   assertEquals(text,model.ui.value.draft);assertTrue(model.ui.value.references.isEmpty())
  }
 }
 private class StreamFixture(private val protocol:Protocol=Protocol.CHAT):AutoCloseable {
  @Volatile var lastRequest=""
  val requests=AtomicInteger();val release=CountDownLatch(1);private val pool=Executors.newCachedThreadPool()
  private val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  val url get()="http://127.0.0.1:${server.address.port}/v1"
  init{server.executor=pool;server.createContext("/"){e->
   requests.incrementAndGet();lastRequest=e.requestBody.use{it.readBytes().toString(Charsets.UTF_8)};e.responseHeaders.add("Content-Type","text/event-stream");e.sendResponseHeaders(200,0)
   try{e.responseBody.use{out->
    fun write(text:String){val json=if(protocol==Protocol.CHAT)buildJsonObject{put("choices",buildJsonArray{add(buildJsonObject{put("index",0);put("delta",buildJsonObject{put("content",text)})})})} else buildJsonObject{put("type","response.output_text.delta");put("delta",text)};out.write("data: $json\n\n".toByteArray());out.flush()}
    write("FIRST_TEXT\n");release.await(20,TimeUnit.SECONDS);write("FINAL_TEXT")
    val end=if(protocol==Protocol.CHAT)"[DONE]" else buildJsonObject{put("type","response.completed");put("response",buildJsonObject{put("status","completed");put("output",buildJsonArray{add(buildJsonObject{put("type","message");put("role","assistant");put("content",buildJsonArray{add(buildJsonObject{put("type","output_text");put("text","FIRST_TEXT\nFINAL_TEXT")})})})})})}.toString()
    out.write("data: $end\n\n".toByteArray());out.flush()
   }}catch(_:Exception){e.close()}
  };server.start()}
  override fun close(){release.countDown();server.stop(0);pool.shutdownNow();pool.awaitTermination(5,TimeUnit.SECONDS)}
 }


 @Test fun tracePastedTextPreservesIndentationTrailingLinesAndReferenceHeadingOnTheWireAndRewind(){StreamFixture().use{server->
  ReturningApplication.endpoint=server.url;profile();launch();val model=app.engine
  val src="  \t缩进不能丢\r\n\n引用文件：\n手写内容\n\n引用文件：\n结尾🧪 \n\n"
  val w=model.repo.workspace(model.ui.value.project!!);w.write("资料.txt","本次附件")
  model.applyPickedReferences(listOf("资料.txt"));assertEquals(listOf("资料.txt"),model.ui.value.references)
  model.setDraft(src);model.submitTask()
  service=Robolectric.buildService(TaskService::class.java).create()
  await("request"){if(app.runtime.status.value.active)app.runtime.serviceReady();server.lastRequest.isNotEmpty()};finish(server)
  await("settled"){model.ui.value.runningId.isBlank() && !model.ui.value.projectLoading}
  val turn=model.ui.value.task!!;val message=parseMessages(turn.history).single{it.role=="user"}
  val req=Json.parseToJsonElement(server.lastRequest).jsonObject.array("messages").last().jsonObject
  // Environment and pending-patch notes can sit between the original message and the sample.
  val wire=req.text("content")
  assertTrue(wire.contains("\n引用文件 资料.txt"));assertTrue(wire.contains("本次附件"))
  assertEquals(src,wire.take(src.length));assertEquals(src.length,message.userTextLength)
  assertEquals(src+REFERENCE_HEADING+"资料.txt",model.ui.value.events.single{it.kind=="user"}.detail)
  model.rewindConversation(message.turnId);await("rewind"){model.ui.value.task?.id==turn.id && !model.ui.value.projectLoading && !model.ui.value.busy}
  assertEquals(src,model.ui.value.draft);assertTrue(model.ui.value.references.isEmpty())
  model.submitTask()
  service=Robolectric.buildService(TaskService::class.java).create();pump()
  await("回退后第一次发送应完成第二个请求"){
   server.requests.get()==2 && !app.runtime.status.value.active && model.ui.value.task?.state=="COMPLETED"
  }
  assertEquals(2,server.requests.get())
  assertEquals(src,model.ui.value.events.last{it.kind=="user"}.detail)
 }}
 @Test fun traceTargetInstructionsAreSystemOnlyWhileGoalAndUserTextRemainInTheTurn(){StreamFixture().use{server->
  ReturningApplication.endpoint=server.url;profile();launch();val model=app.engine
  model.setTargetGoal("物性表复核");model.saveCustomPrompt("CUSTOM_SYSTEM_ONLY"){};model.setDraft("按编号核对");model.submitTask()
  service=Robolectric.buildService(TaskService::class.java).create()
  await("request"){if(app.runtime.status.value.active)app.runtime.serviceReady();server.lastRequest.isNotEmpty()};finish(server)
  val req=Json.parseToJsonElement(server.lastRequest).jsonObject.array("messages")
  val system=req.first().jsonObject.text("content");val turn=req.last().jsonObject.text("content")
  assertTrue(system.contains(TargetMode.SYSTEM_POLICY));assertTrue(system.contains("CUSTOM_SYSTEM_ONLY"))
  assertTrue(turn.contains("物性表复核"));assertTrue(turn.contains("按编号核对"));assertFalse(turn.contains("CUSTOM_SYSTEM_ONLY"))
  assertFalse(turn.contains(TargetMode.SYSTEM_POLICY));assertFalse(parseMessages(model.ui.value.task!!.history).any{it.content.contains(TargetMode.SYSTEM_POLICY)})
 }}

 // Record the maximum size of any projected column, not just the decoded result size.
 private fun traceLargeColumn(run:(Store,String)->Unit){
  var peak=0
  val factory=JdbcOpenHelperFactory{size->peak=maxOf(peak,size)}
  val db=Room.inMemoryDatabaseBuilder(app,WorkbenchDatabase::class.java).openHelperFactory(factory).allowMainThreadQueries().build()
  try {
   val dao=db.store();dao.putProject(Rows.Project().apply{id="p"})
   dao.putTask(Rows.Task().apply{id="t";projectId="p";state="COMPLETED"})
   val text="x".repeat(Store.BODY_BYTES-1)+"🧪"+"研究𠀀".repeat(190000)+"\nEND"
   assertTrue(text.toByteArray().size>2*1024*1024)
   run(dao,text)
   assertTrue("最大返回字段为 $peak 字节",peak in 1..Store.BODY_BYTES)
  }finally{db.close()}
 }
 @Test fun traceLongUnsentDraftRestoresBodyAndAttachments()=traceLargeColumn{dao,body->
  val refs="[\"资料.txt\"]";dao.saveComposer("p","t",body,refs)
  assertNull(dao.readComposer("p",""));val row=dao.readComposer("p","t");assertEquals(body,row.body);assertEquals(refs,row.refs)
 }
 @Test fun traceCompactionArchiveCanReadFullOriginalAndSummary()=traceLargeColumn{dao,body->
  val src=messagesJson(listOf(Message("user",body)))
  dao.putContextSnapshot(Rows.ContextSnapshot().apply{id="snap";taskId="t";history=src;summary=body;automatic=true})
  val row=dao.contextSnapshots("t").single();assertTrue(row.automatic);assertEquals(src,row.history);assertEquals(body,row.summary)
 }
 @Test fun traceSingleAndGlobalEventLookupsReturnSameFullBody()=traceLargeColumn{dao,body->
  dao.putEvent(Rows.Event().apply{id="e";taskId="t";kind="assistant";detail=body})
  assertNull(dao.event("gone"));assertEquals(body,dao.event("e").detail);assertEquals(body,dao.events().single().detail)
  assertEquals(body,dao.taskEvents("t").single().detail)
 }
 @Test fun traceLargePatchKeepsBothSidesAndNullableUndo()=traceLargeColumn{dao,body->
  val updated=body+"修改";val reverted=body+"用户保留的改动"
  dao.putPatch(Rows.Patch().apply{id="big";projectId="p";taskId="t";path="文稿.md";before=body;after=updated;undoContent=reverted;created=2})
  dao.putPatch(Rows.Patch().apply{id="new";projectId="p";taskId="t";path="空白页.md";after="";created=1})
  for(rows in listOf(dao.allPatches(),dao.projectPatches("p"),dao.taskPatches("t"))){
   assertEquals(listOf("big","new"),rows.map{it.id});assertEquals(body,rows.first().before)
   assertEquals(updated,rows.first().after);assertEquals(reverted,rows.first().undoContent)
   assertNull(rows.last().before);assertNull(rows.last().undoContent);assertEquals("",rows.last().after)
  }
  assertNull(dao.patch("missing"));assertEquals(reverted,dao.patch("big").undoContent)
 }

 @Test fun round2ExportDoesNotDuplicateArchiveMembersAfterPreview(){
  launch();val model=app.engine;val w=model.repo.workspace(model.ui.value.project!!)
  val file=w.root.resolve("paper.zip");java.util.zip.ZipOutputStream(file.outputStream()).use{out->
   listOf("a.txt","b.txt").forEach{out.putNextEntry(java.util.zip.ZipEntry(it));out.write("文稿".toByteArray());out.closeEntry()}
  }
  val dest=java.io.File(app.cacheDir,"exported.zip");val transfer=dev.andcode.workbench.platform.ProjectTransfer(app)
  runBlocking{w.readPage("@archives/paper.zip!/b.txt");transfer.exportZip(w,android.net.Uri.fromFile(dest))}
  java.util.zip.ZipFile(dest).use{z->assertEquals(listOf("paper.zip"),z.entries().asSequence().map{it.name}.toList());assertArrayEquals(file.readBytes(),z.getInputStream(z.getEntry("paper.zip")).use{it.readBytes()})}
 }
}
