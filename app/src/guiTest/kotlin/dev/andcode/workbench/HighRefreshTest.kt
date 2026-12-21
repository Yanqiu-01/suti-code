package dev.andcode.workbench

import android.app.Activity
import android.os.Build
import android.os.Looper
import android.view.Display
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28,35],application=android.app.Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class HighRefreshTest {
 private fun mode(id:Int,w:Int,h:Int,hz:Float):Display.Mode=ReflectionHelpers.callConstructor(Display.Mode::class.java,ClassParameter.from(Int::class.javaPrimitiveType,id),ClassParameter.from(Int::class.javaPrimitiveType,w),ClassParameter.from(Int::class.javaPrimitiveType,h),ClassParameter.from(Float::class.javaPrimitiveType,hz))
 @Test fun visibleNativeWindowRequests120AndBackgroundReleasesItsVote(){
  val controller=Robolectric.buildActivity(Activity::class.java).setup().visible();val a=controller.get();val d=a.windowManager.defaultDisplay
  val w=d.mode.physicalWidth;val h=d.mode.physicalHeight
  ShadowDisplayManager.setSupportedModes(d.displayId,mode(0,w,h,60f),mode(2,w,h,120f),mode(3,w*2,h*2,120f))
  var snapshot=DisplaySnapshot();val errors=mutableListOf<Throwable>();val refresh=HighRefreshController(a,report={snapshot=it},onFailure={errors+=it})
  try{
   refresh.start();assertTrue(errors.joinToString(),errors.isEmpty());assertEquals(2,a.window.attributes.preferredDisplayModeId);assertEquals(120f,a.window.attributes.preferredRefreshRate,0f);assertEquals(120f,snapshot.requestedHz,0f)
   if(Build.VERSION.SDK_INT>=35)assertEquals(120f,a.window.decorView.requestedFrameRate,0f)
   refresh.stop();assertEquals(0,a.window.attributes.preferredDisplayModeId);assertEquals(0f,a.window.attributes.preferredRefreshRate,0f)
   if(Build.VERSION.SDK_INT>=35)assertEquals(0f,a.window.decorView.requestedFrameRate,0f)
   refresh.start();refresh.focus();assertEquals(120f,a.window.attributes.preferredRefreshRate,0f)
  }finally{refresh.stop();controller.pause().stop().destroy()}
 }
 @Test fun displayCapabilityChangeChoosesANewSupportedRateWithoutChangingResolution(){
  val controller=Robolectric.buildActivity(Activity::class.java).setup().visible();val a=controller.get();val d=a.windowManager.defaultDisplay;val w=d.mode.physicalWidth;val h=d.mode.physicalHeight
  val refresh=HighRefreshController(a)
  try{
   ShadowDisplayManager.setSupportedModes(d.displayId,mode(0,w,h,60f),mode(2,w,h,120f));refresh.start();assertEquals(120f,a.window.attributes.preferredRefreshRate,0f)
   ShadowDisplayManager.setSupportedModes(d.displayId,mode(0,w,h,60f),mode(4,w,h,90f));Shadows.shadowOf(Looper.getMainLooper()).idle();refresh.focus();assertEquals(90f,a.window.attributes.preferredRefreshRate,0f)
  }finally{refresh.stop();controller.pause().stop().destroy()}
 }
}
