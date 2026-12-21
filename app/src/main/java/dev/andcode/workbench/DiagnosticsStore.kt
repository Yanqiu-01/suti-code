package dev.andcode.workbench

import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.IdentityHashMap

/** Persist structure, never exception messages, prompts, paths, headers, keys or provider payloads. */
internal object DiagnosticText {
 fun label(value:String)=value.filter{it.isLetterOrDigit()||it in " ._-$:/()"}.take(100)
 fun throwable(error:Throwable):String=buildString {
  val visited=Collections.newSetFromMap(IdentityHashMap<Throwable,Boolean>())
  var next:Throwable?=error;var causes=0
  while(next!=null&&causes++<6&&visited.add(next)){
   val e=next;append(if(causes==1)"exception=" else "causedBy=").append(label(e.javaClass.name)).append('\n')
   e.stackTrace.take(36).forEach{frame->
    append(" at ").append(label(frame.className)).append('.').append(label(frame.methodName)).append(":").append(frame.lineNumber).append('\n')
   }
   next=e.cause
  }
 }.take(16000)
 fun exitReason(reason:Int)=when(reason){
  1->"应用自行退出";2->"进程收到系统信号";3->"系统内存回收";4->"Java/Kotlin 崩溃";5->"原生崩溃";6->"应用无响应（ANR）";7->"初始化失败";8->"权限变化";9->"资源使用超限";10,11->"用户或系统主动停止";12->"依赖进程退出";14->"进程冻结异常";15->"应用状态变化";16->"应用更新";else->"系统未给出明确原因"
 }
 /** System abort text is untrusted; export only fixed, useful native failure categories. */
 fun nativeCategory(text:String):String? {
  val value=text.lowercase()
  return when {
   "jni detected error" in value || "jni error" in value -> "JNI 检查失败"
   "scudo" in value || "allocator" in value || "malloc" in value || "free()" in value -> "原生内存分配器"
   "libhwui" in value || "hwui" in value || "renderthread" in value || "render thread" in value -> "Android HWUI 渲染"
   "skia" in value -> "Skia 图形渲染"
   "vulkan" in value -> "Vulkan 图形驱动"
   "opengl" in value || "egl" in value || "gles" in value -> "OpenGL/EGL 图形驱动"
   "adreno" in value || "mali" in value || "kgsl" in value || "gpu" in value -> "GPU 图形驱动"
   "bufferqueue" in value || "surfaceflinger" in value || "surface" in value -> "Surface 图形管线"
   "libart.so" in value || "art::" in value || "getoatquickmethodheader" in value || "oatquickmethodheader" in value || "art_method.cc" in value || "thread suspension timed out" in value -> "Android ART 运行时"
   "fortify" in value || "assert" in value || "check failed" in value || "abort" in value -> "原生断言中止"
   "libc" in value || "signal" in value -> "libc 原生信号中止"
   else -> null
  }
 }
}

internal class DiagnosticsStore(private val directory:File) {
 @Synchronized fun write(name:String,text:String){
  require(name in NAMES);check(directory.isDirectory||directory.mkdirs())
  val target=File(directory,name);val temporary=File(directory,"$name.tmp")
  FileOutputStream(temporary).use{out->out.write(text.take(24000).toByteArray(Charsets.UTF_8));out.fd.sync()}
  check(temporary.renameTo(target)){"diagnostic write failed"}
 }
 @Synchronized fun read(name:String):String {
  require(name in NAMES);val file=File(directory,name)
  return if(file.isFile)file.inputStream().use{input->val buffer=ByteArray(24000);var length=0;while(length<buffer.size){val n=input.read(buffer,length,buffer.size-length);if(n<0)break;length+=n};String(buffer,0,length,Charsets.UTF_8)} else ""
 }
 @Synchronized fun clear(){NAMES.forEach{File(directory,it).delete()}}
 companion object {private val NAMES=setOf("lifecycle.txt","previous-session.txt","last-crash.txt","last-recovered.txt")}
}
