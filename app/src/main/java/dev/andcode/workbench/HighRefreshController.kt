package dev.andcode.workbench

import android.app.Activity
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Window
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Only a visible window requests high refresh. The compositor/Choreographer still schedules frames. */
internal class HighRefreshController(private val activity:Activity,private val window:Window=activity.window,private val report:(DisplaySnapshot)->Unit={},private val onFailure:(Throwable)->Unit={}) {
 private val displays=activity.getSystemService(DisplayManager::class.java)
 private var active=false
 private val handler=Handler(Looper.getMainLooper())
 private val listener=object:DisplayManager.DisplayListener {
  override fun onDisplayAdded(id:Int){}
  override fun onDisplayRemoved(id:Int){}
  override fun onDisplayChanged(id:Int){if(active&&display()?.displayId==id)apply()}
 }
 private fun display():Display?=window.decorView.display?:if(Build.VERSION.SDK_INT>=30)activity.display else activity.windowManager.defaultDisplay
 fun start(){if(active)return;active=true;runCatching{displays.registerDisplayListener(listener,handler)}.onFailure(onFailure);apply()}
 fun focus(){if(active)apply()}
 fun stop(){
  val wasActive=active
  active=false
  if(wasActive)runCatching{displays.unregisterDisplayListener(listener)}.onFailure(onFailure)
  clearVote()
 }
 private fun clearVote(){runCatching{
  val attrs=window.attributes
  if(attrs.preferredDisplayModeId!=0||attrs.preferredRefreshRate!=0f){attrs.preferredDisplayModeId=0;attrs.preferredRefreshRate=0f;window.attributes=attrs}
  if(Build.VERSION.SDK_INT>=35)Api35.clear(window)
  val d=display()
  if(d==null)report(DisplaySnapshot()) else {
   val mode=d.mode
   report(DisplaySnapshot(0f,d.refreshRate,0,mode.physicalWidth,mode.physicalHeight,d.supportedModes.map{it.refreshRate}.filter{it.isFinite()}.distinct().sorted()))
  }
 }.onFailure(onFailure)}
 private fun apply(){runCatching{
  val display=display()?:run{clearVote();return@runCatching}
  fun Display.Mode.snapshot()=ScreenMode(modeId,physicalWidth,physicalHeight,refreshRate)
  val current=display.mode.snapshot();val modes=display.supportedModes.map{it.snapshot()}
  val chosen=RefreshRatePolicy.choose(current,modes)?:run{clearVote();return@runCatching}
  val attrs=window.attributes
  if(attrs.preferredDisplayModeId!=chosen.id||attrs.preferredRefreshRate!=chosen.hz){attrs.preferredDisplayModeId=chosen.id;attrs.preferredRefreshRate=chosen.hz;window.attributes=attrs}
  if(Build.VERSION.SDK_INT>=35)Api35.request(window,chosen.hz)
  report(DisplaySnapshot(chosen.hz,display.refreshRate,chosen.id,chosen.width,chosen.height,modes.filter{it.width==current.width&&it.height==current.height}.map{it.hz}.distinct().sorted()))
 }.onFailure(onFailure)}
 @RequiresApi(35) private object Api35 {
  fun request(window:Window,hz:Float){if(!window.frameRateBoostOnTouchEnabled)window.setFrameRateBoostOnTouchEnabled(true);if(window.decorView.requestedFrameRate!=hz)window.decorView.setRequestedFrameRate(hz)}
  fun clear(window:Window){window.decorView.setRequestedFrameRate(0f)}
 }
}

/** Full-screen settings and workspace dialogs use their own Android window. */
@Composable internal fun HighRefreshDialogWindow(){
 val activity=LocalActivity.current?:return
 val window=(LocalView.current.parent as? DialogWindowProvider)?.window?:return
 val owner=LocalLifecycleOwner.current
 DisposableEffect(activity,window,owner){
  val diagnostics=(activity.application as? WorkbenchApplication)?.diagnostics
  val controller=HighRefreshController(activity,window,onFailure={diagnostics?.recordFailure("display-dialog",it)})
  val observer=LifecycleEventObserver{_,event->when(event){Lifecycle.Event.ON_START->controller.start();Lifecycle.Event.ON_STOP,Lifecycle.Event.ON_DESTROY->controller.stop();else->Unit}}
  owner.lifecycle.addObserver(observer)
  if(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))controller.start()
  onDispose{owner.lifecycle.removeObserver(observer);controller.stop()}
 }
}
