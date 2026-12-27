package dev.andcode.workbench

import android.app.ActivityManager
import android.app.Application
import android.os.Build
import android.os.Process
import kotlinx.coroutines.*
import java.io.File
import java.io.InputStream
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

internal fun nativeExitDetails(description:String?,trace:InputStream?):String = buildString {
 val category=description?.let(DiagnosticText::nativeCategory)
 val tombstone=trace?.let{runCatching{TombstoneSummary.read(it)}.getOrNull()}
 category?.let{append("abortCategory=").append(it).append('\n')}
 if(!description.isNullOrBlank())NativeCrashText.append(this,"systemDescription",description)
 append(tombstone?:"tombstone=unavailable")
}

internal class AppDiagnostics(private val app:Application) {
 private val store=DiagnosticsStore(File(app.filesDir,"diagnostics"))
 private val worker=CoroutineScope(SupervisorJob()+Dispatchers.IO.limitedParallelism(1))
 private val started=System.currentTimeMillis()
 private val lifecycle=ArrayDeque<String>()
 private var display=DisplaySnapshot()
 private var networkSnapshot=""
 private var taskActive=false
 private var taskPhase="idle"
 private val installed=AtomicBoolean()
 fun install(){
  if(!installed.compareAndSet(false,true))return
  val current=Thread.getDefaultUncaughtExceptionHandler()
  val original=if(current is RecordingHandler)current.original else current
  Thread.setDefaultUncaughtExceptionHandler(RecordingHandler(original){error->
   runCatching{store.write("last-crash.txt",header()+"\ntime="+System.currentTimeMillis()+"\n"+contextSnapshot()+"\n"+DiagnosticText.throwable(error))}
  })
  worker.launch{runCatching{val old=store.read("lifecycle.txt");if(old.isNotBlank())store.write("previous-session.txt",old);store.write("lifecycle.txt",header()+"\n"+contextSnapshot())}}
 }
 private fun header()="Suti-Code ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\nstarted=$started\nandroid=${Build.VERSION.SDK_INT}\ndevice=${DiagnosticText.label(Build.MANUFACTURER)} ${DiagnosticText.label(Build.MODEL)}"
 @Synchronized private fun contextSnapshot()=buildString {
  append("taskActive=").append(taskActive).append("\ntaskPhase=").append(taskPhase)
  val rt=Runtime.getRuntime()
  val heapUsedMiB=((rt.totalMemory()-rt.freeMemory())/(1024L*1024L)).coerceAtLeast(0L)
  val heapMaxMiB=(rt.maxMemory()/(1024L*1024L)).coerceAtLeast(0L)
  append("\njavaHeapMiB=").append(heapUsedMiB).append('/').append(heapMaxMiB)
  append("\nrequestedHz=").append(display.requestedHz).append("\nobservedHz=").append(display.observedHz)
  append("\nmode=").append(display.modeId).append(' ').append(display.width).append('x').append(display.height)
  append("\nsupportedHz=").append(display.availableHz.joinToString(","))
  if(networkSnapshot.isNotEmpty())append("\nnetwork=").append(networkSnapshot)
  lifecycle.forEach{append('\n').append(it)}
 }
 fun lifecycle(event:String){
  synchronized(this){lifecycle.addLast("${System.currentTimeMillis()} ${DiagnosticText.label(event)}");while(lifecycle.size>24)lifecycle.removeFirst()}
  val data=header()+"\n"+contextSnapshot();worker.launch{runCatching{store.write("lifecycle.txt",data)}}
 }
 @Synchronized fun network(value:String){if(networkSnapshot!=value){networkSnapshot=value.take(600);lifecycle("network.change")}}
 @Synchronized fun task(active:Boolean,phase:String){taskActive=active;taskPhase=DiagnosticText.label(phase)}
 @Synchronized fun display(value:DisplaySnapshot){display=value}
 fun recordFailure(stage:String,error:Throwable){
  val data=header()+"\ntime=${System.currentTimeMillis()}\nstage=${DiagnosticText.label(stage)}\n"+contextSnapshot()+"\n"+DiagnosticText.throwable(error)
  worker.launch{runCatching{store.write("last-recovered.txt",data)}}
 }
 suspend fun report():String=withContext(Dispatchers.IO){buildString {
  append(header()).append("\n\n当前会话\n").append(contextSnapshot())
  append("\n\n网络与后台限制\n").append(backgroundNetworkState(app).diagnostic())
  append("\n\n系统退出记录\n")
  if(Build.VERSION.SDK_INT>=30){
   val exits=runCatching{app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(app.packageName,0,12).filter{it.processName==app.packageName}.take(5)}.getOrNull()
   if(exits.isNullOrEmpty())append("暂无系统退出记录\n") else exits.forEach{e->
    append("time=").append(e.timestamp).append(" reason=").append(e.reason).append(' ').append(DiagnosticText.exitReason(e.reason)).append(" status=").append(e.status).append(" importance=").append(e.importance).append(" pssKiB=").append(e.pss).append(" rssKiB=").append(e.rss).append('\n')
    if(e.reason==android.app.ApplicationExitInfo.REASON_CRASH_NATIVE){
     val description=runCatching{e.description}.getOrNull()
     val trace=if(Build.VERSION.SDK_INT>=31)runCatching{e.traceInputStream}.getOrNull() else null
     append(nativeExitDetails(description,trace)).append('\n')
    }
   }
  }else append("当前 Android 版本不提供进程退出历史\n")
  for((name,title) in listOf("last-crash.txt" to "上次未捕获异常","last-recovered.txt" to "最近可恢复异常","previous-session.txt" to "上个进程生命周期")){
   val text=runCatching{store.read(name)}.getOrDefault("")
   if(text.isNotBlank())append("\n").append(title).append('\n').append(text).append('\n')
  }
 }.let{if(it.length<=384000)it else it.take(383970).substringBeforeLast('\n')+"\nreportTruncated=true\n"}}
 suspend fun clear(){val done=CompletableDeferred<Unit>();worker.launch{try{store.clear();done.complete(Unit)}catch(e:Exception){done.completeExceptionally(e)}};done.await()}
 private class RecordingHandler(val original:Thread.UncaughtExceptionHandler?,private val record:(Throwable)->Unit):Thread.UncaughtExceptionHandler {
  override fun uncaughtException(thread:Thread,error:Throwable){
   runCatching{record(error)}
   if(original!=null)original.uncaughtException(thread,error) else {Process.killProcess(Process.myPid());kotlin.system.exitProcess(10)}
  }
 }
}
