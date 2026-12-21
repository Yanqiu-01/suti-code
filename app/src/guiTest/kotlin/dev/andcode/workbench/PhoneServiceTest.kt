package dev.andcode.workbench

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo as Node
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import org.robolectric.shadows.ShadowAccessibilityService

@Implements(AccessibilityService::class)
class ActivePhoneWindow:ShadowAccessibilityService(){
 lateinit var node:Node
 @Implementation fun getRootInActiveWindow():Node=node
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=android.app.Application::class,shadows=[ActivePhoneWindow::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneServiceTest {
 @Suppress("DEPRECATION")
 @Test fun serviceObservesClicksTypesAndDisconnects():Unit=runBlocking {
  val controller=Robolectric.buildService(PhoneUseService::class.java).create()
  val service=controller.get()
  val shadow=shadowOf(service) as ActivePhoneWindow
  try{
   PhoneUseService::class.java.getDeclaredMethod("onServiceConnected").apply{isAccessible=true}.invoke(service)
   assertSame(service,PhoneUseService.current.value)
   val root=Node.obtain().apply{packageName="test.notes"}
   val field=Node.obtain().apply{packageName="test.notes";text="标题";isVisibleToUser=true;isEnabled=true;isClickable=true;isEditable=true;setBoundsInScreen(Rect(10,20,300,100))}
   val hidden=Node.obtain().apply{text="HIDDEN_PASSWORD";isVisibleToUser=true;isPassword=true;setBoundsInScreen(Rect(10,120,300,180))}
   shadowOf(root).addChild(field);shadowOf(root).addChild(hidden);shadow.node=root
   shadowOf(field).setRefreshReturnValue(true)
   val actions=mutableListOf<Int>();var entered=""
   shadowOf(field).setOnPerformActionListener{action,bundle->actions+=action;if(action==Node.ACTION_SET_TEXT)entered=bundle.getCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString();true}
   val phone=PhoneSession(service,false)
   suspend fun invoke(args:String)=phone.run(Json.parseToJsonElement(args).jsonObject)
   val initial=invoke("""{"action":"observe"}""")
   assertTrue(initial.text,initial.text.contains("[0]"));assertTrue("标题" in initial.text);assertFalse("HIDDEN_PASSWORD" in initial.text)
   invoke("""{"action":"tap","element":0}""")
   invoke("""{"action":"type","element":0,"text":"实验记录"}""")
   assertEquals(listOf(Node.ACTION_CLICK,Node.ACTION_SET_TEXT),actions);assertEquals("实验记录",entered)
   assertTrue(runCatching{invoke("""{"action":"tap","element":99}""")}.isFailure)
   assertTrue(runCatching{invoke("""{"action":"screenshot"}""")}.isFailure)
   invoke("""{"action":"press","key":"home"}""");assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_HOME),shadow.globalActionsPerformed)
  }finally{controller.destroy()}
  assertNull(PhoneUseService.current.value)
 }
}
