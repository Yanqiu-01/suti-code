package dev.andcode.workbench

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.*
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.andcode.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/** No event logging or always-on capture. Only the app's in-process, user-started task calls this service. */
class PhoneUseService:AccessibilityService(){
 companion object {
  private val connected=MutableStateFlow<PhoneUseService?>(null)
  internal val current=connected.asStateFlow()
 }
 override fun onServiceConnected(){super.onServiceConnected();connected.value=this}
 override fun onInterrupt(){}
 override fun onAccessibilityEvent(event:AccessibilityEvent?){}
 override fun onUnbind(intent:Intent?):Boolean {connected.compareAndSet(this,null);return super.onUnbind(intent)}
 override fun onDestroy(){connected.compareAndSet(this,null);super.onDestroy()}
 @Suppress("DEPRECATION")
 internal fun screenSize():Point {
  val display = checkNotNull(getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)) { "主屏幕暂不可用，请稍后重试" }
  if (Build.VERSION.SDK_INT >= 30) {
   val bounds = runCatching {
    createDisplayContext(display).createWindowContext(android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,null)
     .getSystemService(android.view.WindowManager::class.java)?.maximumWindowMetrics?.bounds
   }.getOrNull()
   if (bounds != null && !bounds.isEmpty) return Point(bounds.width(), bounds.height())
  }
  return Point().also { display.getRealSize(it); check(it.x > 0 && it.y > 0) { "无法获取屏幕尺寸" } }
 }
 internal fun foreground():Node {
  check(connected.value===this){"无障碍服务已断开"}
  check(!getSystemService(KeyguardManager::class.java).isKeyguardLocked){"请先解锁手机"}
  val root=checkNotNull(rootInActiveWindow){"没有可读取的前台窗口，请稍后观察"}
  val pkg=root.packageName?.toString().orEmpty()
  check(pkg.isNotBlank() && pkg!=packageName){"请先用 open_app 或 press home 离开 AndCode"}
  check(pkg !in setOf("com.android.permissioncontroller","com.google.android.permissioncontroller","com.android.packageinstaller","com.android.settings")){"请用户亲自处理系统授权或设置"}
  return root
 }
 internal suspend fun gesture(x:Float,y:Float,tx:Float,ty:Float,duration:Long){
  val path=Path().apply{moveTo(x,y);if(x!=tx||y!=ty)lineTo(tx,ty)}
  val g=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,duration)).build()
  val ok=withTimeoutOrNull(duration+3000){suspendCancellableCoroutine<Boolean>{c->
   val dispatched=dispatchGesture(g,object:GestureResultCallback(){
    override fun onCompleted(gestureDescription:GestureDescription?){if(c.isActive)c.resume(true)}
    override fun onCancelled(gestureDescription:GestureDescription?){if(c.isActive)c.resume(false)}
   },null)
   if(!dispatched && c.isActive)c.resume(false)
  }}
  check(ok==true){"手势未完成，请重新观察"}
 }
 @androidx.annotation.RequiresApi(30)
 internal suspend fun frame():String {
  val data=withTimeoutOrNull(5000){suspendCancellableCoroutine<Bitmap>{c->
   takeScreenshot(Display.DEFAULT_DISPLAY,mainExecutor,object:TakeScreenshotCallback{
    override fun onFailure(errorCode:Int){if(c.isActive)c.resumeWithException(IllegalStateException("系统截图失败（$errorCode），可改用 observe"))}
    override fun onSuccess(screenshot:ScreenshotResult){
     screenshot.hardwareBuffer.use{buffer->
      if(!c.isActive)return
      val bmp=runCatching{Bitmap.wrapHardwareBuffer(buffer,screenshot.colorSpace)}.getOrNull()
      if(bmp==null)c.resumeWithException(IllegalStateException("无法转换屏幕图像")) else c.resume(bmp){_,image,_->image.recycle()}
     }
    }
   })
  }}?:error("截图超时")
  return try{withContext(Dispatchers.Default){
   val full=checkNotNull(data.copy(Bitmap.Config.ARGB_8888,false))
   try{
    val ratio=minOf(1f,1440f/maxOf(full.width,full.height))
    val scaled=if(ratio==1f)full else Bitmap.createScaledBitmap(full,(full.width*ratio).roundToInt(),(full.height*ratio).roundToInt(),true)
    try{val bytes=java.io.ByteArrayOutputStream();check(scaled.compress(Bitmap.CompressFormat.JPEG,82,bytes));android.util.Base64.encodeToString(bytes.toByteArray(),android.util.Base64.NO_WRAP)}
    finally{if(scaled!==full)scaled.recycle()}
   }finally{full.recycle()}
  }}finally{data.recycle()}
 }
}

internal object PhoneGrid {
 fun pixel(n:Int,size:Int):Float {require(n in 0..1000 && size>0){"坐标应为 0 到 1000"};return n/1000f*(size-1)}
 fun normal(n:Int,size:Int)=((n.coerceIn(0,size)*1000f)/size.coerceAtLeast(1)).roundToInt()
}

/** Keep indices scoped to exactly one observation, one window and one task. */
internal class PhoneSession(private val service:PhoneUseService,private val capture:Boolean){
 private data class Entry(val node:Node,val signature:String)
 private val entries=mutableMapOf<Int,Entry>()
 private var window=-1
 private var observedPackage=""
 private fun Node.bounds()=Rect().also{getBoundsInScreen(it)}
 private fun Node.signature()=listOf(windowId,packageName,viewIdResourceName,className,bounds(),if(isPassword)"" else text?.toString()?.take(256),if(isPassword)"" else contentDescription?.toString()?.take(256)).joinToString("|")
 private fun JsonObject.int(k:String,default:Int?=null):Int=if(k !in this && default!=null)default else this[k]?.jsonPrimitive?.intOrNull?:error("需要整数 $k")
 private fun Node.act(action:Int):Boolean {
  var n:Node?=this
  repeat(12){val current=n?:return false;if(current.isEnabled && current.performAction(action))return true;n=current.parent}
  return false
 }
 private fun index(root:Node,id:Int):Node {
  val item=entries[id]?:error("索引已失效，请重新观察")
  val n=item.node
  check(window==root.windowId && observedPackage==root.packageName?.toString() && n.refresh() && n.isVisibleToUser && n.signature()==item.signature && !n.isPassword){"界面已变化，请重新观察"}
  return n
 }
 private fun observe(start:Int=0,prefix:String="",jpeg:String?=null):PhoneResult {
  entries.clear();val root=service.foreground();val size=service.screenSize();window=root.windowId;observedPackage=root.packageName.toString()
  val queue=java.util.ArrayDeque<Node>();queue.add(root)
  val report=StringBuilder("$prefix\n应用 ${root.packageName} · ${size.x}×${size.y} · 坐标 0..1000\n")
  var i=0;var visited=0
  while(queue.isNotEmpty()){
   if(++visited>6000){report.append("界面层级过多，请滚动后观察");break}
   val n=queue.removeFirst();if(n.isPassword)continue
   for(j in 0 until n.childCount)n.getChild(j)?.let{queue.add(it)}
   if(!n.isVisibleToUser)continue
   val text=listOfNotNull(n.text,n.contentDescription,n.hintText).map{it.toString().take(320).replace(Regex("\\s+")," ")}.distinct().joinToString(" | ")
   if(text.isBlank() && !n.isClickable && !n.isLongClickable && !n.isEditable && !n.isScrollable)continue
   val rect=n.bounds();if(rect.isEmpty)continue
   val id=i++;if(id<start)continue
   if(report.length>16200 || entries.size>=120){report.append("next_offset=$id");break}
   entries[id]=Entry(n,n.signature())
   val x=PhoneGrid.normal(rect.centerX(),size.x);val y=PhoneGrid.normal(rect.centerY(),size.y)
   report.append("[$id] ($x,$y) ${n.className?.toString()?.substringAfterLast('.')} ")
   if(n.isClickable)report.append("点击 ");if(n.isLongClickable)report.append("长按 ");if(n.isEditable)report.append("输入 ")
   if(n.isScrollable)report.append("滚动 ");if(n.isChecked || n.isSelected)report.append("选中 ");if(!n.isEnabled)report.append("禁用 ")
   report.appendLine(text)
  }
  return PhoneResult("${prefix.ifBlank{"观察界面"}} · ${root.packageName} · ${entries.size} 个元素",report.toString(),jpeg)
 }
 private fun apps(filter:String)=service.packageManager.let{pm->
  @Suppress("DEPRECATION")
  pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0).map{it.loadLabel(pm).toString() to it.activityInfo.packageName}
   .filter{(name,pkg)->pkg!=service.packageName && (name.contains(filter,true)||pkg.contains(filter,true))}.distinct().sortedBy{it.first}
 }
 private suspend fun launch(name:String){
  require(name.isNotBlank()){"缺少应用名称"}
  val matches=withContext(Dispatchers.IO){apps(name)}
  val exact=matches.filter{it.first.equals(name,true)||it.second.equals(name,true)}.ifEmpty{matches}
  val pkg=exact.map{it.second}.distinct().singleOrNull()?:error("请用 list_apps 确认唯一包名")
  val intent=service.packageManager.getLaunchIntentForPackage(pkg)?:error("没有可启动的入口")
  currentCoroutineContext().ensureActive();service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
 }
 private fun enter(n:Node){
  check(Build.VERSION.SDK_INT>=30 && n.performAction(Node.AccessibilityAction.ACTION_IME_ENTER.id)){"输入框不支持提交，请观察后点击发送或搜索按钮"}
 }
 suspend fun run(a:JsonObject):PhoneResult {
  check(PhoneUseService.current.value===service){"请在系统无障碍设置中启用 AndCode · 手机操作"}
  val action=a.text("action");val start=a.int("offset",0);require(start>=0)
  when(action){
   "list_apps"->{
    val all=withContext(Dispatchers.IO){apps(a.text("app"))};val page=all.drop(start).take(100)
    return PhoneResult("可启动应用 · ${all.size} 个",page.joinToString("\n"){"${it.first.take(72)} · ${it.second}"}+if(start+page.size<all.size)"\nnext_offset=${start+page.size}" else "")
   }
   "open_app"->launch(a.text("app").trim())
   "observe"->return observe(start)
   "screenshot"->{
    require(capture && Build.VERSION.SDK_INT>=30){"需要 Android 11 及以上并开启截图"}
    val root=service.foreground();check(root.findFocus(Node.FOCUS_INPUT)?.isPassword!=true){"请用户完成密码输入"}
    val frame=service.frame();val after=service.foreground();check(after.windowId==root.windowId && after.packageName==root.packageName){"窗口已变化，请重新截图"}
    return observe(start,"屏幕截图",frame)
   }
   "wait"->{val seconds=a.text("seconds","1").toDouble();require(seconds.isFinite() && seconds>=0);delay((seconds*1000).toLong());return observe(start)}
   "press"->{
    val key=when(a.text("key")){
     "home"->AccessibilityService.GLOBAL_ACTION_HOME
     "back"->AccessibilityService.GLOBAL_ACTION_BACK
     "recents"->AccessibilityService.GLOBAL_ACTION_RECENTS
     "notifications"->AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
     "quick_settings"->AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
     "enter"->null
     else->error("未知按键")
    }
    if(key==null){val input=checkNotNull(service.foreground().findFocus(Node.FOCUS_INPUT));require(!input.isPassword);enter(input)}
    else check(service.performGlobalAction(key)){"系统未执行按键"}
   }
   else->{
    val root=service.foreground();val size=service.screenSize()
    val node=if("element" in a)index(root,a.int("element")) else null
    fun x(k:String)=PhoneGrid.pixel(a.int(k),size.x)
    fun y(k:String)=PhoneGrid.pixel(a.int(k),size.y)
    when(action){
     "tap","long_press"->{
      val long=action=="long_press"
      if(node==null || !node.act(if(long)Node.ACTION_LONG_CLICK else Node.ACTION_CLICK)){
       val px=node?.bounds()?.exactCenterX()?:x("x");val py=node?.bounds()?.exactCenterY()?:y("y")
       service.gesture(px,py,px,py,if(long)a.int("duration_ms",650).toLong() else 70)
      }
     }
     "swipe"->service.gesture(x("x"),y("y"),x("to_x"),y("to_y"),a.int("duration_ms",380).toLong())
     "scroll"->{
      val dir=a.text("direction","down");require(dir in setOf("up","down","left","right"))
      val r=node?.bounds()?:Rect(0,0,size.x,size.y)
      fun px(f:Float)=r.left+r.width()*f
      fun py(f:Float)=r.top+r.height()*f
      val first=if(dir=="up"||dir=="left")0.25f else 0.75f
      if(dir=="up"||dir=="down")service.gesture(px(.5f),py(first),px(.5f),py(1-first),380) else service.gesture(px(first),py(.5f),px(1-first),py(.5f),380)
     }
     "type"->{
      val input=node?:root.findFocus(Node.FOCUS_INPUT)?:error("请选择输入框")
      check(input.isEditable && input.isEnabled && !input.isPassword && "text" in a){"需要可编辑的普通输入框和 text"}
      val arg=Bundle().apply{putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,a.text("text"))}
      check(input.performAction(Node.ACTION_SET_TEXT,arg)){"无法写入输入框"}
      if(a["submit"]?.jsonPrimitive?.booleanOrNull==true)enter(input)
     }
     else->error("未知手机操作")
    }
   }
  }
  entries.clear();delay(if(action=="open_app")650 else 360)
  return try{observe(prefix="已执行 $action")}catch(e:IllegalStateException){PhoneResult("$action 已提交，结果待核实：${e.message}")}
 }
}
