package dev.andcode.workbench

import android.app.Activity
import android.net.Uri
import android.provider.DocumentsContract.Document
import android.app.Application
import androidx.room.Room
import dev.andcode.core.*
import dev.andcode.workbench.data.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.*

/** Host-only lifecycle and approval checks. No phone UI or adb. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundTaskTest {
 private val dispatcher=StandardTestDispatcher()
 private lateinit var runtime:TaskRuntime
 @Before fun setup(){Dispatchers.setMain(dispatcher);runtime=TaskRuntime(RuntimeEnvironment.getApplication())}
 @After fun close(){runtime.finish();runtime.scope.cancel();Dispatchers.resetMain()}
 @Test fun startTimeoutIsNotUserCancellation()=runTest(dispatcher){
  val request=async{runtime.begin()};runCurrent();advanceTimeBy(6001);runCurrent()
  assertFalse(request.await());assertFalse(runtime.status.value.active);assertEquals("任务服务启动失败",runtime.status.value.phase)
 }
 @Test @Config(application=WorkbenchApplication::class) fun reusedServiceAcknowledgesSecondStart()=runTest(dispatcher){
  val active=(RuntimeEnvironment.getApplication() as WorkbenchApplication).runtime
  val first=async{active.begin()};runCurrent();val controller=Robolectric.buildService(TaskService::class.java).create();runCurrent()
  try{
   assertTrue(first.await());val old=active.runId;active.finish()
   val second=async{active.begin()};runCurrent();assertFalse(second.isCompleted)
   controller.get().onStartCommand(android.content.Intent().putExtra(TaskService.RUN,old),0,1);runCurrent();assertFalse(second.isCompleted)
   controller.get().onStartCommand(android.content.Intent().putExtra(TaskService.RUN,active.runId),0,2);runCurrent()
   assertTrue(second.await());assertTrue(active.ownsService(controller.get(),active.runId))
  }finally{active.finish();controller.destroy();active.scope.cancel()}
 }
 @Test fun bypassSkipsCommandGateAndManualModeWaitsForAnswer()=runTest(dispatcher){
  val command=CommandApproval("task","true",".",1,20,0)
  assertTrue(runtime.authorize(false,command));assertNull(runtime.status.value.approval)
  val result=async{runtime.authorize(true,command)};runCurrent()
  assertEquals(command,runtime.status.value.approval);runtime.answer(command.id,false);runCurrent()
  assertFalse(result.await());assertNull(runtime.status.value.approval)
 }
 @Test fun approvalRequiresExactCurrentIdAndCancellationClearsIt()=runTest(dispatcher) {
  val approval=CommandApproval("job","make test",".",1,20,1);val gate=async{runtime.approve(approval)};runCurrent()
  runtime.answer("old-job",true);runCurrent();assertFalse(gate.isCompleted)
  runtime.answer("job",true);runCurrent();assertTrue(gate.await());assertNull(runtime.status.value.approval)
  val cancelled=async{runtime.approve(approval)};runCurrent();cancelled.cancelAndJoin();assertNull(runtime.status.value.approval)
 }
 @Test fun approvalDoesNotTurnElapsedTimeIntoAUserDenial()=runTest(dispatcher) {
  val command=CommandApproval("job","true",".",0,0,0)
  val gate=async{runtime.approve(command)};runCurrent();advanceTimeBy(900_000);runCurrent()
  assertFalse(gate.isCompleted);assertEquals(command,runtime.status.value.approval)
  runtime.answer(command.id,true);runCurrent();assertTrue(gate.await());assertNull(runtime.status.value.approval)
 }
 @Test fun applicationTaskScopeSurvivesUnrelatedActivityDestruction()=runTest(dispatcher) {
  val activity=Robolectric.buildActivity(Activity::class.java).setup();val completed=CompletableDeferred<Unit>()
  val task=runtime.scope.launch{delay(1000);completed.complete(Unit)};runCurrent();activity.pause().stop().destroy();assertTrue(task.isActive);advanceTimeBy(1001);runCurrent();assertTrue(completed.isCompleted)
 }
 @Test fun finishRejectsPendingCommandAndClearsRetryDeadline()=runTest(dispatcher) {
  val gate=async{runtime.approve(CommandApproval("job","true",".",0,0,0))};runCurrent();runtime.retry(RetryNotice(1,4,2000,"temporary"));assertTrue(runtime.status.value.retryAt>0);runtime.finish();runCurrent();assertFalse(gate.await());assertFalse(runtime.status.value.active);assertEquals(0L,runtime.status.value.retryAt)
 }
 @Test @Config(application=WorkbenchApplication::class) fun missingOverlayPermissionDoesNotBlockTheForegroundTask()=runTest(dispatcher) {
  val app=RuntimeEnvironment.getApplication() as WorkbenchApplication
  org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);app.runnerSettings.overlay=true
  val active=app.runtime;val start=async{active.begin()};runCurrent()
  val service=Robolectric.buildService(TaskService::class.java).create()
  try{runCurrent();assertTrue(start.await());assertTrue(active.status.value.active);assertNotNull(org.robolectric.Shadows.shadowOf(service.get()).lastForegroundNotification)}
  finally{active.finish();service.destroy();active.scope.cancel()}
 }
 @Test @Config(application=WorkbenchApplication::class) fun staleStopActionShutsDownWithoutStartingAnotherTask(){
  val app=RuntimeEnvironment.getApplication() as WorkbenchApplication
  val controller=Robolectric.buildService(TaskService::class.java).create();val service=controller.get()
  service.onStartCommand(android.content.Intent().setAction(TaskService.STOP),0,1)
  assertFalse(app.runtime.status.value.active);assertTrue(org.robolectric.Shadows.shadowOf(service).isStoppedBySelf)
  controller.destroy();app.runtime.scope.cancel()
 }

 @Test @Config(application=WorkbenchApplication::class) fun localExecutionIsDefaultAndModePersistsWithoutPairing(){
  val app=RuntimeEnvironment.getApplication() as WorkbenchApplication
  val first=RunnerSettings(app);assertTrue(first.localMode);assertFalse(first.configured);first.localMode=false;assertFalse(RunnerSettings(app).localMode);first.localMode=true;assertTrue(RunnerSettings(app).localMode)
 }
 @Test @Config(application=WorkbenchApplication::class) fun environmentReadyRequiresExactVersionMarker(){
  val app=RuntimeEnvironment.getApplication() as WorkbenchApplication;val root=File(app.filesDir,"local-environment/rootfs");root.mkdirs();val marker=File(root,".andcode-ready")
  marker.writeText("incomplete");assertFalse(LocalEnvironmentManager(app).state.value.installed)
  marker.writeText(LocalEnvironmentSpec.VERSION);assertTrue(LocalEnvironmentManager(app).state.value.installed)
  File(root,".andcode-android-ready").writeText("ready");assertTrue(LocalEnvironmentManager(app).state.value.androidReady)
 }
 @Test @Config(application=WorkbenchApplication::class) fun resettingEnvironmentPreservesProjectsAndDoesNotFollowLinks()=runTest(dispatcher){
  val app=RuntimeEnvironment.getApplication() as WorkbenchApplication;val outside=File(app.filesDir,"projects/keep");outside.mkdirs();File(outside,"source.kt").writeText("keep")
  val home=File(app.filesDir,"local-environment");home.mkdirs();File(home,"cache").writeText("delete");java.nio.file.Files.createSymbolicLink(File(home,"outside").toPath(),outside.toPath())
  val manager=LocalEnvironmentManager(app);manager.reset();assertFalse(home.exists());assertEquals("keep",File(outside,"source.kt").readText());app.runtime.scope.cancel()
 }
 private fun artifactFixture():Triple<WorkbenchApplication,String,File>{
  val app=RuntimeEnvironment.getApplication() as WorkbenchApplication;val id="11111111-1111-1111-1111-111111111111";val folder=File(app.filesDir,"local-environment/data/state/jobs/$id");File(folder,"work").mkdirs();val apk=File(folder,"work/output.apk");apk.writeText("sample apk");val digest=java.security.MessageDigest.getInstance("SHA-256").digest(apk.readBytes()).joinToString(""){"%02x".format(it)}
  File(folder,"job.json").writeText("{\"artifacts\":[{\"path\":\"output.apk\",\"sha256\":\"$digest\"}]}")
  return Triple(app,id,apk)
 }
 @Test @Config(application=WorkbenchApplication::class) fun localArtifactMustMatchRecordedDigest(){
  val(app,id,apk)=artifactFixture();val manager=LocalEnvironmentManager(app);assertEquals(listOf(apk),manager.artifactFiles(id));apk.writeText("changed");assertTrue(manager.artifactFiles(id).isEmpty())
 }
 @Test @Config(application=WorkbenchApplication::class) fun localArtifactRefusesSymlink(){
  val(app,id,apk)=artifactFixture();val outside=File(app.filesDir,"private.bin");outside.writeBytes(apk.readBytes());apk.delete();java.nio.file.Files.createSymbolicLink(apk.toPath(),outside.toPath());assertTrue(LocalEnvironmentManager(app).artifactFiles(id).isEmpty())
 }
 @Test @Config(application=WorkbenchApplication::class) fun localArtifactRefusesTraversal(){
  val(app,id,apk)=artifactFixture();File(apk.parentFile.parentFile,"job.json").writeText("{\"artifacts\":[{\"path\":\"../token\",\"sha256\":\"bad\"}]}");assertTrue(LocalEnvironmentManager(app).artifactFiles(id).isEmpty());assertTrue(LocalEnvironmentManager(app).artifactFiles("../token").isEmpty())
 }

 @Test fun oldActivityStoppingCannotHideANewerVisibleActivity(){
  val old=Any();val replacement=Any();runtime.activityVisibility(old,true);runtime.activityVisibility(replacement,true);runtime.activityVisibility(old,false);assertTrue(runtime.appVisible);runtime.activityVisibility(replacement,false);assertFalse(runtime.appVisible)
 }
 private suspend fun <T> withRepository(block:suspend(Repository,WorkbenchDatabase)->T):T {
  val context=RuntimeEnvironment.getApplication()
  val database=Room.inMemoryDatabaseBuilder(context,WorkbenchDatabase::class.java).openHelperFactory(JdbcOpenHelperFactory()).allowMainThreadQueries().build()
  return try{block(Repository(context,database),database)}finally{database.close()}
 }
 @Test fun mergedBatchStoredOnceAndRevertedOnCommitFailure():Unit=runBlocking {withRepository{repo,db->
  val project=repo.project(repo.homeProject())!!
  val config=ApiConfig("api","local","http://127.0.0.1/v1","m",Protocol.CHAT,"fixture")
  val task=repo.beginTurn(project,null,config,"edit",emptyList()).task
  val w=repo.workspace(project,task.id)
  w.write("batch-first.txt","left and right")
  val changes=kotlinx.serialization.json.Json.parseToJsonElement("""[
   {"path":"batch-first.txt","old_text":"left","new_text":"L"},
   {"path":"batch-second.txt","old_text":"","new_text":"created","create":true},
   {"path":"batch-first.txt","old_text":"right","new_text":"R"}
  ]""") as kotlinx.serialization.json.JsonArray
  val drafts=PatchBatch.propose(w,changes)
  val sql=db.openHelper.writableDatabase
  sql.execSQL("CREATE TRIGGER reject_batch BEFORE UPDATE OF status ON patches WHEN NEW.path='batch-second.txt' AND NEW.status='APPLIED' BEGIN SELECT RAISE(ABORT, 'injected'); END")
  val failure=runCatching { repo.applyBatch(task.id,project.id,drafts){} }.exceptionOrNull()
  assertNotNull(failure);assertEquals("left and right",w.read("batch-first.txt"));assertNull(w.snapshot("batch-second.txt"))
  assertEquals(listOf("UNDONE","UNDONE"),drafts.map{db.store().patch(it.id).status})
  sql.execSQL("DROP TRIGGER reject_batch")
  val retry=PatchBatch.propose(w,changes)
  repo.applyBatch(task.id,project.id,retry){}
  assertEquals(2,retry.size);assertEquals("L and R",w.read("batch-first.txt"));assertEquals("created",w.read("batch-second.txt"))
  assertEquals(listOf("APPLIED","APPLIED"),retry.map{db.store().patch(it.id).status})
  repo.undoPatch(retry.first().id);assertEquals("left and right",w.read("batch-first.txt"))
  repo.undoPatch(retry.last().id);assertNull(w.snapshot("batch-second.txt"))
 }}
 @Test fun importOnePhoneFileToHomePreservesOriginalAndDuplicate():Unit=runBlocking {withRepository{repo,db->
  val source=File(RuntimeEnvironment.getApplication().cacheDir,"fixture-phone").apply{mkdirs()}
  val original=File(source,"sample.pdf").apply{writeBytes(byteArrayOf(0,10,15,-1))}
  val lib=DeviceLibrary({true}){listOf(DeviceVolume("primary","phone",source))}
  val ref=DeviceRef("primary",original.name);val file=repo.importHomeFile(lib,ref)
  val home=repo.project(DirectoryScope.HOME_ID)!!;val dest=File(home.rootPath,file)
  assertArrayEquals(original.readBytes(),dest.readBytes());original.writeText("changed")
  assertTrue(runCatching{repo.importHomeFile(lib,ref)}.isFailure)
  assertArrayEquals(byteArrayOf(0,10,15,-1),dest.readBytes());assertEquals("changed",original.readText());assertEquals(1,repo.projects().size)
 }}
 @Test fun homeDirectoryRecreatedWithoutReplacingProjectRecord():Unit=runBlocking {withRepository{repo,db->
  val id=repo.homeProject();val home=repo.project(id)!!;val root=File(home.rootPath);assertTrue(root.delete())
  home.profileId="configured";db.store().putProject(home)
  assertEquals(id,repo.homeProject());assertTrue(root.isDirectory);assertEquals("configured",repo.project(id)!!.profileId)
 }}
 @Test fun defaultHomeIsReusedAndNewConversationsDoNotCreateMoreProjects():Unit=runBlocking {withRepository{repo,db->
  val first=repo.homeProject();assertEquals(DirectoryScope.HOME_ID,first);assertEquals(first,repo.homeProject());assertEquals(first,repo.browsingProject())
  val home=repo.project(first)!!;assertTrue(DirectoryScope.selected(home));assertTrue(File(home.rootPath).isDirectory)
  val config=ApiConfig("api","test","http://127.0.0.1/v1","m",Protocol.CHAT,"fixture")
  val a=repo.beginTurn(home,null,config,"first",emptyList());repo.state(a.task.id,TaskState.COMPLETED)
  val b=repo.beginTurn(home,null,config,"second",emptyList());repo.state(b.task.id,TaskState.COMPLETED)
  assertNotEquals(a.task.id,b.task.id);assertEquals(1,repo.projects().size);assertEquals(2,repo.tasks(first).size)
  assertThrows(IllegalArgumentException::class.java){runBlocking{repo.deleteProject(first)}}
 }}
 @Test fun removingWorkspaceDeletesOnlyPrivateCopyAndNeverFollowsCachedLinks():Unit=runBlocking {withRepository{repo,db->
  repo.homeProject();val id=repo.createProject("old project");val p=repo.project(id)!!
  val context=RuntimeEnvironment.getApplication();val original=File(context.filesDir,"phone-original").apply{mkdirs()};val source=File(original,"main.kt").apply{writeText("PHONE_ORIGINAL")}
  val cache=File(p.rootPath,"main.kt").apply{writeText("PRIVATE_EDIT")};java.nio.file.Files.createSymbolicLink(File(p.rootPath,"outside").toPath(),original.toPath())
  val config=ApiConfig("api","test","http://127.0.0.1/v1","m",Protocol.CHAT,"fixture")
  val t=repo.beginTurn(p,null,config,"old",emptyList()).task;repo.createEvent(t.id,"subagent","child","finding","COMPLETED","");repo.state(t.id,TaskState.COMPLETED)
  assertTrue(repo.deleteProject(id));assertNull(repo.project(id));assertNull(repo.task(t.id));assertTrue(repo.events(t.id).isEmpty());assertFalse(cache.exists());assertFalse(File(p.rootPath).exists());assertEquals("PHONE_ORIGINAL",source.readText());assertNotNull(repo.project(DirectoryScope.HOME_ID))
 }}
 @Test fun missingWorkspaceFilesDoNotPreventRemovingStaleProject():Unit=runBlocking {withRepository{repo,db->
  val id=repo.createProject("lost");val p=repo.project(id)!!;File(p.rootPath).deleteRecursively();assertTrue(repo.deleteProject(id));assertNull(repo.project(id))
 }}
 @Test fun failedWorkspaceTransactionKeepsPrivateFilesAndHistory():Unit=runBlocking {withRepository{repo,db->
  val id=repo.createProject("keep");val p=repo.project(id)!!;val keep=File(p.rootPath,"keep.kt").apply{writeText("KEEP")}
  val writable=db.openHelper.writableDatabase
  writable.execSQL("CREATE TRIGGER reject_delete BEFORE DELETE ON projects BEGIN SELECT RAISE(ABORT, 'injected'); END")
  assertThrows(Exception::class.java){runBlocking{repo.deleteProject(id)}};assertNotNull(repo.project(id));assertEquals("KEEP",keep.readText())
 }}
 @Test fun deletedWorkspaceCannotAcceptANewTurnFromAStaleScreen():Unit=runBlocking {withRepository{repo,db->
  val id=repo.createProject("old");val p=repo.project(id)!!;repo.deleteProject(id)
  val config=ApiConfig("api","test","http://127.0.0.1/v1","m",Protocol.CHAT,"fixture")
  assertThrows(IllegalArgumentException::class.java){runBlocking{repo.beginTurn(p,null,config,"late",emptyList())}}
  assertTrue(repo.recentTasks().isEmpty())
 }}

 @Test fun selectingTheSameSafTreeReusesOneWorkspaceAndKeepsPrivateEdits():Unit=runBlocking {withRepository{repo,db->
  val context=RuntimeEnvironment.getApplication();val authority="andcode.host.documents"
  val provider=MetadataProvider()
  provider.attachInfo(context,android.content.pm.ProviderInfo().apply{this.authority=authority;exported=true;grantUriPermissions=true})
  org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(authority,provider)
  val uri=Uri.parse("content://$authority/tree/root")
  repo.homeProject();val first=repo.importProject(uri,allowEmpty=true);val p=repo.project(first)!!
  File(p.rootPath,"main.kt").writeText("PRIVATE_EDIT")
  val second=repo.importProject(uri,allowEmpty=true)
  assertEquals(first,second);assertEquals(2,repo.projects().size);assertEquals("PRIVATE_EDIT",File(repo.project(second)!!.rootPath,"main.kt").readText());assertEquals(0,provider.opened)
 }}
 private class MetadataProvider:android.content.ContentProvider(){
  var opened=0
  override fun onCreate()=true
  override fun getType(uri:Uri)="text/plain"
  override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):android.database.Cursor {
   val child=uri.lastPathSegment=="children"
   val values=mapOf<String,Any>(Document.COLUMN_DOCUMENT_ID to if(child)"main" else "root",Document.COLUMN_DISPLAY_NAME to if(child)"main.kt" else "Sample",Document.COLUMN_MIME_TYPE to if(child)"text/plain" else Document.MIME_TYPE_DIR,Document.COLUMN_FLAGS to 0,Document.COLUMN_SIZE to 0L,Document.COLUMN_LAST_MODIFIED to 0L)
   val columns=projection?.map{it}?.toTypedArray()?:values.keys.toTypedArray()
   return android.database.MatrixCursor(columns).apply{addRow(columns.map{values[it]}.toTypedArray())}
  }
  override fun openFile(uri:Uri,mode:String):android.os.ParcelFileDescriptor {opened++;throw java.io.FileNotFoundException("metadata only")}
  override fun insert(uri:Uri,values:android.content.ContentValues?):Uri?=null
  override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=0
  override fun update(uri:Uri,values:android.content.ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=0
 }

 @Test fun taskNetworkLeaseAcquiresAndReleasesWifiLockWithoutChangingProcessNetwork(){
  val context=RuntimeEnvironment.getApplication() as Application
  val failures=mutableListOf<Throwable>();val messages=mutableListOf<String>()
  val lease=TaskNetworkLease(context,{messages+=it},{failures+=it})
  lease.start();assertTrue("Wi-Fi lease missing: $failures",lease.wifiHeld())
  lease.start();lease.refresh();assertTrue(lease.wifiHeld())
  lease.stop();assertFalse(lease.wifiHeld());lease.stop();assertEquals("",messages.last())
 }
 @Test fun networkWarningDoesNotReplaceTaskPhaseOrCancelApproval()=runTest(dispatcher){
  runtime.phase("模型思考中");val gate=async{runtime.approve(CommandApproval("network-test","true",".",0,0,0))};runCurrent()
  runtime.network("后台数据受限");assertEquals("等待命令审批",runtime.status.value.phase)
  assertEquals("后台数据受限",runtime.status.value.networkWarning);assertFalse(gate.isCompleted)
  runtime.answer("network-test",true);runCurrent();assertTrue(gate.await())
 }

}
