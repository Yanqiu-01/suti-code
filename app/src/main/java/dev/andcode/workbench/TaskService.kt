package dev.andcode.workbench

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.*
import android.provider.Settings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect

/** Foreground service owns process importance; the optional overlay only controls visible tasks. */
class TaskService:Service() {
 private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate+CoroutineExceptionHandler { _, error ->
  runCatching { app.diagnostics.recordFailure("task-service-scope",error) }
 })
 private val app get()=application as WorkbenchApplication
 private val runtime get()=app.runtime
 private var runId=""
 private var foreground=false
 private var wake:PowerManager.WakeLock?=null
 private val network by lazy{TaskNetworkLease(this,{runtime.network(it,this@TaskService,runId)},{app.diagnostics.recordFailure("task-network",it)},{app.diagnostics.network(it)})}
 private var overlay:TaskOverlayController?=null
 private var savedPosition:OverlayPosition?=null
 private var hiddenRun: String? = null
 override fun onBind(intent:Intent?)=null
 override fun onCreate(){
  super.onCreate()
  runId=runtime.runId
  val manager=getSystemService(NotificationManager::class.java)
  try {
  manager.createNotificationChannel(NotificationChannel(CHANNEL,"编程任务",NotificationManager.IMPORTANCE_LOW))
   promote("正在运行编程任务")
  }catch(e:Exception){runtime.serviceFailed(e);stopSelf();return}
  runCatching {wake=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"AndCode:Task").apply{setReferenceCounted(false);acquire(LEASE_MS)}}.onFailure{app.diagnostics.recordFailure("task-wakelock",it)}
  network.start()
  foreground=true;runtime.serviceReady(this,runId)
  scope.launch {
   combine(runtime.status,runtime.visibility) { status,visible -> status to visible }
    .collect { updateOverlay() }
  }
  scope.launch{
   var renewedAt=SystemClock.elapsedRealtime()
   while(isActive){if(!runtime.ownsService(this@TaskService,runId)){hideOverlay();delay(250);continue}
   val state=runtime.status.value;val seconds=((state.retryAt-System.currentTimeMillis()+999)/1000).coerceAtLeast(0)
   val text=when {
    state.activeRunCount>1 && state.approval!=null -> "等待命令审批 · ${state.activeRunCount} 个任务运行中"
    state.activeRunCount>1 && state.retryAt>0 -> "${state.activeRunCount} 个任务等待重试 · ${seconds}秒"
    state.activeRunCount>1 && state.retryingCount>0 -> "${state.activeRunCount} 个任务运行中（${state.retryingCount} 个待重试）"
    state.activeRunCount>1 -> "${state.activeRunCount} 个任务运行中"
    else -> state.phase+(if(state.retryAt>0)" · ${seconds}秒" else "")
   }
   val stopLabel=if(state.activeRunCount>1)"全部停止" else "停止主任务"
   if(state.active && SystemClock.elapsedRealtime()-renewedAt>=LEASE_MS/2){
    renewedAt=SystemClock.elapsedRealtime()
    runCatching{wake?.acquire(LEASE_MS)}.onFailure{app.diagnostics.recordFailure("task-wakelock",it)}
   }
   kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){network.refresh()}
   if(Build.VERSION.SDK_INT<33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)runCatching{manager.notify(NOTIFICATION,notification(text,stopLabel))}.onFailure{app.diagnostics.recordFailure("task-notification",it)}
   // Retry clock and permission changes do not emit status updates.
   updateOverlay();delay(1000)
  }}
 }
 override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
  val id=intent?.getStringExtra(RUN)
  if(intent?.action==STOP){
   if(foreground && id==runId && runtime.ownsService(this,runId)){
    app.engine.cancelAllTasks()
    hideOverlay()
   }
   if(!runtime.status.value.active)stopSelfResult(startId)
   return START_NOT_STICKY
  }
  // Android can deliver a new foreground start to the existing Service instance.
  val active=runtime.status.value.active
  if(id!=null && id==runtime.runId && active)runId=id
  try {
   promote("正在运行编程任务")
  } catch(e:Exception){
   if(id==runtime.runId)runtime.serviceFailed(e)
   else app.diagnostics.recordFailure("foreground-service-restart",e)
   stopSelfResult(startId)
   return START_NOT_STICKY
  }
  if(!runtime.status.value.active){stopSelfResult(startId);return START_NOT_STICKY}
  if(foreground && id!=null && id==runtime.runId)runtime.serviceReady(this,runId)
  return START_NOT_STICKY
 }
 private fun promote(text:String){
  val note=notification(text)
  if(Build.VERSION.SDK_INT>=34)startForeground(NOTIFICATION,note,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
  else startForeground(NOTIFICATION,note)
 }
 private fun activityIntent()=Intent(this,MainActivity::class.java).putExtra("show_running",true)
  .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
 private fun openIntent()=PendingIntent.getActivity(this,0,activityIntent(),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
 private fun notification(text:String,stopLabel:String="停止主任务"):Notification = Notification.Builder(this,CHANNEL).setSmallIcon(dev.andcode.workbench.R.drawable.ic_task).setContentTitle("AndCode 编程任务").setContentText(text).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(openIntent()).addAction(Notification.Action.Builder(null,stopLabel,PendingIntent.getService(this,1,Intent(this,TaskService::class.java).setAction(STOP).putExtra(RUN,runId).setData(android.net.Uri.parse("andcode:stop/$runId")),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build()).build()
 private fun updateOverlay() {
  val id=runId
  fun current()=runtime.ownsService(this@TaskService,id)
  try {
   if(!current() || hiddenRun==id || !app.runnerSettings.overlay || !Settings.canDrawOverlays(this)) {
    hideOverlay();return
   }
   if(overlay!=null && overlay?.owner!=id) hideOverlay()
   if(savedPosition?.owner!=id) savedPosition=null
   if(runtime.appVisible) { overlay?.dismiss();return }
   val controller=overlay ?: TaskOverlayController(taskOverlayWindowContext(this) ?: return,id,
    open={ if(current())runCatching { startActivity(activityIntent()) }.onFailure { app.diagnostics.recordFailure("overlay-open",it) } },
    stop={ if(current())app.engine.cancelAllTasks(force=true) },
    hide={ if(current()){hiddenRun=id;overlay?.dismiss()} },
    failure={ error->if(current())runtime.overlayError("悬浮窗更新失败：${error.javaClass.simpleName}") },
    savedPosition=savedPosition,
   ).also { overlay=it }
   controller.show(runtime.status.value)
   if(runtime.status.value.overlayError.isNotEmpty())runtime.overlayError("")
  } catch(e:Exception) {
   hideOverlay();runtime.overlayError("悬浮窗无法显示，请检查系统权限：${e.javaClass.simpleName}")
  }
 }
  internal fun showCompletion(completion: TaskOverlayCompletion) {
   val id = completion.runId
   if (runId != id || hiddenRun == id) return
   hideOverlay()
   app.completionOverlay.show(completion, savedPosition?.takeIf { it.owner == id })
  }

  private fun hideOverlay(){
  overlay?.let { savedPosition=it.position;it.dispose() }
  overlay=null
 }
 override fun onConfigurationChanged(newConfig:Configuration){
  super.onConfigurationChanged(newConfig)
  if(foreground){hideOverlay();updateOverlay()}
 }
 override fun onDestroy(){network.stop();hideOverlay();scope.cancel();wake?.let{runCatching{if(it.isHeld)it.release()}.onFailure{e->app.diagnostics.recordFailure("task-wakelock-release",e)}};wake=null;runtime.serviceDestroyed(this,runId);super.onDestroy()}
 companion object {private const val LEASE_MS=10*60*1000L;const val RUN="dev.andcode.workbench.RUN_ID";const val CHANNEL="andcode_tasks";const val NOTIFICATION=601;const val STOP="dev.andcode.workbench.STOP_TASK"}
}
