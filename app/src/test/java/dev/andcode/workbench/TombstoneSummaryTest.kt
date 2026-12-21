package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

internal object TombstoneFixture {
 fun varint(value:Long):ByteArray {
  var current=value;val out=ByteArrayOutputStream()
  do{val next=(current and 127).toInt();current=current ushr 7;out.write(next or if(current!=0L)128 else 0)}while(current!=0L)
  return out.toByteArray()
 }
 fun integer(field:Int,value:Long)=varint((field*8).toLong())+varint(value)
 fun bytes(field:Int,value:ByteArray)=varint((field*8+2).toLong())+varint(value.size.toLong())+value
 fun text(field:Int,value:String)=bytes(field,value.toByteArray())
 fun thread(tid:Long,name:String="RenderThread",frames:Int=1):ByteArray {
  val frame=integer(1,4096)+integer(5,32)+text(4,"android::uirenderer::renderthread::CanvasContext::draw()")+text(6,"/system/lib64/libhwui.so")+text(8,"0123456789abcdef0123456789abcdef")
  val thread=integer(1,tid)+text(2,name)+(1..frames).fold(byteArrayOf()){all,_->all+bytes(4,frame)}
  return bytes(16,integer(1,tid)+bytes(2,thread))
 }
 fun framesThread(tid:Long,name:String,symbols:List<String>,image:String="libart.so"):ByteArray {
  val frames=symbols.mapIndexed{index,symbol->bytes(4,integer(1,4096+index.toLong())+text(4,symbol)+text(6,"/apex/runtime/lib64/$image"))}.fold(byteArrayOf()){a,b->a+b}
  return bytes(16,integer(1,tid)+bytes(2,integer(1,tid)+text(2,name)+frames))
 }
 fun tombstone():ByteArray=integer(1,1)+integer(5,100)+integer(6,101)+
  bytes(10,integer(1,6)+text(2,"SIGABRT")+text(4,"SI_TKILL"))+
  text(14,"HWUI assertion PRIVATE_PROMPT Bearer fixture-token /data/user/private")+
  bytes(15,text(1,"Vulkan check failed PRIVATE_PROMPT"))+
  thread(100,"main")+thread(101)+text(2,"SECRET_FINGERPRINT")+
  text(9,"PRIVATE_COMMAND_LINE")+bytes(18,text(1,"PRIVATE_LOGS"))
}

class TombstoneSummaryTest {
 @Test fun decodesAndroidMapThreadsAndPrioritizesCrashingThread(){
  val summary=TombstoneSummary.summarize(TombstoneFixture.tombstone())!!
  assertTrue(summary.contains("arch=arm64 signal=SIGABRT code=SI_TKILL crashingTid=101"))
  assertTrue(summary.indexOf("thread tid=101")<summary.indexOf("thread tid=100"))
  assertTrue(summary.contains("relPc=0x1000 offset=32"));assertTrue(summary.contains("libhwui.so"));assertTrue(summary.contains("CanvasContext"))
  assertTrue(summary.contains("buildId=0123456789abcdef0123456789abcdef"))
 }
 @Test fun exportsFilteredAbortAndCauseWithoutRawPayload(){
  val summary=TombstoneSummary.summarize(TombstoneFixture.tombstone())!!
  assertTrue(summary.contains("abort=Android HWUI 渲染"));assertTrue(summary.contains("cause=Vulkan 图形驱动"))
  assertTrue(summary.contains("abortMessage="));assertTrue(summary.contains("causeMessage1="));assertTrue(summary.contains("abortMessageSha256="))
  for(value in listOf("PRIVATE", "fixture-token", "Bearer", "/system/", "/data/", "SECRET_FINGERPRINT"))assertFalse(value,summary.contains(value))
 }
 @Test fun reportReadsNativeDescriptionAndInjectedTrace(){
  val summary=nativeExitDetails("Scudo ERROR fixture-token",ByteArrayInputStream(TombstoneFixture.tombstone()))
  assertTrue(summary.contains("abortCategory=原生内存分配器\n"));assertTrue(summary.contains("native_tombstone"));assertFalse(summary.contains("fixture-token"))
 }
 @Test fun missingUnsupportedOrUnreadableTraceHasUsefulBoundedFallback(){
  val privateOnly=nativeExitDetails("PRIVATE_PROMPT",null)
  assertTrue(privateOnly.contains("tombstone=unavailable"));assertFalse(privateOnly.contains("PRIVATE_PROMPT"))
  val jni=nativeExitDetails("JNI DETECTED ERROR PRIVATE_PROMPT",null)
  assertTrue(jni.startsWith("abortCategory=JNI 检查失败\n"));assertTrue(jni.contains("systemDescription=JNI DETECTED ERROR"));assertTrue(jni.endsWith("tombstone=unavailable"))
  val stream=object:InputStream(){override fun read():Int=throw IOException("secret")}
  assertEquals("tombstone=unavailable",nativeExitDetails(null,stream))
 }
 @Test fun rejectsTruncatedFieldsAndOverlongVarints(){
  for(bytes in listOf(byteArrayOf(),byteArrayOf(0),byteArrayOf(0x82.toByte()),byteArrayOf(0x52,0x7f,1),ByteArray(15){0xff.toByte()},byteArrayOf(0x0b))){
   assertNull(TombstoneSummary.summarize(bytes))
  }
 }
 @Test fun ignoresUnknownValidFieldsWithoutInterpretingTheirPayload(){
  val extra=TombstoneFixture.text(999,"PRIVATE_PROMPT")+TombstoneFixture.integer(998,42)+byteArrayOf(0xa1.toByte(),0x3e)+ByteArray(8)
  assertEquals(TombstoneSummary.summarize(TombstoneFixture.tombstone()),TombstoneSummary.summarize(TombstoneFixture.tombstone()+extra))
 }
 @Test fun outputIsBoundedByThreadAndFrameBudgets(){
  val bytes=TombstoneFixture.integer(1,1)+(1..80).fold(byteArrayOf()){all,id->all+TombstoneFixture.thread(id.toLong(),frames=20)}
  val summary=TombstoneSummary.summarize(bytes)!!
  assertTrue(summary.length<=TombstoneSummary.MAX_SUMMARY_CHARS);assertEquals(8,summary.lineSequence().count{it.startsWith("thread tid=")})
  assertEquals(160,summary.lineSequence().count{it.startsWith(" #")} );assertTrue(summary.contains("threadsOmitted=72"))
 }
 @Test fun preservesTheOriginalArtCallerBeyondTwelveAbortFrames(){
  val symbols=List(16){"art::Runtime::Abort"}+listOf("art::ThreadList::SuspendAllInternal","dev.andcode.workbench.OriginalTrigger")
  val data=TombstoneFixture.integer(1,1)+TombstoneFixture.integer(5,100)+TombstoneFixture.integer(6,101)+
   TombstoneFixture.text(14,"art_method.cc:752 Check failed: header != nullptr art::ArtMethod::GetOatQuickMethodHeader")+
   TombstoneFixture.framesThread(101,"",symbols)+TombstoneFixture.framesThread(100,"main",listOf("dev.andcode.workbench.MainActivity"))
  val report=nativeExitDetails(null,ByteArrayInputStream(data))
  assertTrue(report.contains("Check failed: header != nullptr"));assertTrue(report.contains("abort=Android ART 运行时"))
  assertTrue(report.contains(" #16 art::ThreadList::SuspendAllInternal"));assertTrue(report.contains(" #17 dev.andcode.workbench.OriginalTrigger"))
 }
 @Test fun prioritizesAnotherAbortingThreadOverLowIdIdleThreads(){
  val common=TombstoneFixture.integer(1,1)+TombstoneFixture.integer(5,100)+TombstoneFixture.integer(6,101)
  val idle=(1..20).fold(byteArrayOf()){data,id->data+TombstoneFixture.framesThread(id.toLong(),"",listOf("syscall"),"libc.so")}
  val data=common+idle+TombstoneFixture.framesThread(101,"",listOf("abort"),"libc.so")+
   TombstoneFixture.framesThread(100,"main",listOf("main"),"base.apk")+
   TombstoneFixture.framesThread(30331,"",List(70){"art::Runtime::Abort"}+listOf("art::ThreadList::SuspendAllInternal"))
  val report=TombstoneSummary.summarize(data)!!
  assertTrue(report.indexOf("thread tid=101 ")<report.indexOf("thread tid=100 "))
  assertTrue(report.contains("thread tid=30331"));assertTrue(report.indexOf("thread tid=30331")<report.indexOf("thread tid=1 "))
  assertTrue(report.contains(" #70 art::ThreadList::SuspendAllInternal"))
 }
 @Test fun criticalThreadKeepsNinetySixFramesAndReportsWhatWasOmitted(){
  val data=TombstoneFixture.integer(6,101)+TombstoneFixture.framesThread(101,"",List(120){"art::Frame$it"})
  val report=TombstoneSummary.summarize(data)!!
  assertTrue(report.contains(" #95 art::Frame95"));assertFalse(report.contains(" #96 art::Frame96"));assertTrue(report.contains("framesOmitted=24"))
 }
 @Test fun oversizedSymbolReportEndsAtAWholeFrameWithAnExplicitBudgetMarker(){
  val data=TombstoneFixture.integer(5,100)+TombstoneFixture.integer(6,101)+(100..110).fold(byteArrayOf()){a,id->
   a+TombstoneFixture.framesThread(id.toLong(),if(id==100)"main" else "",List(100){"art::"+"x".repeat(175)},"libart.so")
  }
  val report=TombstoneSummary.summarize(data)!!
  assertTrue(report.length<=TombstoneSummary.MAX_SUMMARY_CHARS)
  assertTrue(report.contains("summaryTruncated=true"));assertTrue(report.endsWith("\n"))
 }
 @Test fun unknownAbortStillProducesADiagnosticStateAndMissingAbortIsExplicit(){
  val privateReport=TombstoneSummary.summarize(TombstoneFixture.text(14,"PRIVATE_PROMPT"))!!
  assertTrue(privateReport.contains("abortMessage="));assertFalse(privateReport.contains("PRIVATE_PROMPT"))
  assertTrue(TombstoneSummary.summarize(TombstoneFixture.thread(1))!!.contains("abortMessage=unavailable"))
 }
 @Test fun inputBudgetRejectsOversizedTraceAndClosesInput(){
  var closed=false
  val input=object:ByteArrayInputStream(ByteArray(4*1024*1024+1)){override fun close(){closed=true;super.close()}}
  assertNull(TombstoneSummary.read(input));assertTrue(closed)
 }
 @Test fun doesNotExportArbitraryThreadNamesOrUnrelatedCategories(){
  val summary=TombstoneSummary.summarize(TombstoneFixture.thread(55,"PRIVATE_PROMPT fixture-token"))!!
  assertFalse(summary.contains("PRIVATE"));assertFalse(summary.contains("fixture-token"))
  assertNull(DiagnosticText.nativeCategory("PRIVATE_PROMPT Bearer fixture-token"))
 }
}
