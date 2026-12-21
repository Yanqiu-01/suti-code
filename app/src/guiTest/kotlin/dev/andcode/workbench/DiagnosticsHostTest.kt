package dev.andcode.workbench

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=WorkbenchApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class DiagnosticsHostTest {
 private val app get()=RuntimeEnvironment.getApplication() as WorkbenchApplication
 @Test fun systemExitReportDistinguishesMainProcessCrashesAndMemoryPressure():Unit=runBlocking {
  val manager=Shadows.shadowOf(app.getSystemService(ActivityManager::class.java))
  manager.addApplicationExitInfo(app.packageName,100,ApplicationExitInfo.REASON_LOW_MEMORY,0)
  manager.addApplicationExitInfo(app.packageName,101,ApplicationExitInfo.REASON_CRASH,1)
  manager.addApplicationExitInfo(app.packageName+":guest",102,ApplicationExitInfo.REASON_CRASH_NATIVE,11)
  val result=app.diagnostics.report();assertTrue(result.contains("系统内存回收"));assertTrue(result.contains("Java/Kotlin 崩溃"));assertFalse(result.contains("原生崩溃"))
 }
 @Test fun systemDescriptionIsNeverExportedWithSecrets():Unit=runBlocking {
  val exit=ApplicationExitInfoBuilder.newBuilder().setProcessName(app.packageName).setPid(1).setReason(ApplicationExitInfo.REASON_ANR).setDescription("Bearer fixture-token PRIVATE_PROMPT").build()
  Shadows.shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(exit)
  val result=app.diagnostics.report();assertTrue(result.contains("应用无响应"));assertFalse(result.contains("fixture-token"));assertFalse(result.contains("PRIVATE_PROMPT"))
 }
 @Test fun nativeExitIncludesFilteredSystemDescriptionAndTraceAvailability():Unit=runBlocking {
  val exit=ApplicationExitInfoBuilder.newBuilder().setProcessName(app.packageName).setPid(1).setReason(ApplicationExitInfo.REASON_CRASH_NATIVE).setDescription("HWUI abort PRIVATE_PROMPT Bearer fixture-token").build()
  Shadows.shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(exit)
  val report=app.diagnostics.report()
  assertTrue(report.contains("原生崩溃"));assertTrue(report.contains("abortCategory=Android HWUI 渲染"))
  assertTrue(report.contains("tombstone=unavailable"));assertFalse(report.contains("PRIVATE_PROMPT"));assertFalse(report.contains("fixture-token"))
 }
 @Test @Config(sdk=[30]) fun androidElevenReportsNativeCategoryWithoutCallingNativeTraceApi():Unit=runBlocking {
  val exit=ApplicationExitInfoBuilder.newBuilder().setProcessName(app.packageName).setPid(1).setReason(ApplicationExitInfo.REASON_CRASH_NATIVE).setDescription("JNI DETECTED ERROR fixture-secret").build()
  Shadows.shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(exit)
  val report=app.diagnostics.report();assertTrue(report.contains("abortCategory=JNI 检查失败"));assertFalse(report.contains("fixture-secret"))
 }
 @Test fun artAbortRetainsTheFailureConditionInTheActualSystemExitReport():Unit=runBlocking {
  val exit=ApplicationExitInfoBuilder.newBuilder().setProcessName(app.packageName).setPid(1)
   .setReason(ApplicationExitInfo.REASON_CRASH_NATIVE)
   .setDescription("art_method.cc:752 Check failed: header != nullptr art::ArtMethod::GetOatQuickMethodHeader PRIVATE_PROMPT Bearer fixture-token").build()
  Shadows.shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(exit)
  val report=app.diagnostics.report()
  assertTrue(report.contains("abortCategory=Android ART 运行时"))
  assertTrue(report.contains("Check failed: header != nullptr"));assertTrue(report.contains("systemDescriptionSha256="))
  assertFalse(report.contains("PRIVATE_PROMPT"));assertFalse(report.contains("fixture-token"))
 }
 @Test fun lifecycleReportIsBoundedAndContainsRefreshVotesWithoutConversationData():Unit=runBlocking {
  val d=app.diagnostics;d.display(DisplaySnapshot(120f,60f,2,1080,2400,listOf(60f,120f)));d.task(true,"运行中");repeat(50){d.lifecycle("activity.resume")}
  val report=d.report();assertTrue(report.contains("requestedHz=120.0"));assertTrue(report.contains("observedHz=60.0"));assertTrue(report.contains("taskActive=true"));assertTrue(report.length<70001)
 }
 @Test fun recoveredFailureStoresStackTypeButNotProviderPayload():Unit=runBlocking {
  app.diagnostics.recordFailure("fixture",IllegalStateException("api-key PRIVATE_REQUEST"))
  withTimeout(5000){while(!app.diagnostics.report().contains("stage=fixture"))delay(20)}
  val text=app.diagnostics.report();assertTrue(text.contains("IllegalStateException"));assertFalse(text.contains("PRIVATE_REQUEST"));assertFalse(text.contains("api-key"));app.diagnostics.clear();assertFalse(app.diagnostics.report().contains("stage=fixture"))
 }
 @Test fun streamFailureIncludesPolicySnapshotAndStageWithoutProviderSecrets():Unit=runBlocking {
  val diagnostic=BackgroundNetworkState(connected=true,metered=true,dataRestricted=true,batteryExempt=false).diagnostic()
  app.diagnostics.network(diagnostic)
  app.diagnostics.recordFailure("api-stream-181s",java.io.IOException("Bearer fixture-key PRIVATE_REQUEST"))
  withTimeout(5000){while(!app.diagnostics.report().contains("stage=api-stream-181s"))delay(20)}
  val report=app.diagnostics.report()
  assertTrue(report.contains("network="+diagnostic));assertTrue(report.contains("network.change"));assertTrue(report.contains("IOException"))
  assertFalse(report.contains("fixture-key"));assertFalse(report.contains("PRIVATE_REQUEST"))
 }
 @Test @OptIn(ExperimentalCoroutinesApi::class) fun unexpectedTaskChildFailureIsRecordedWithoutCancellingTheTaskSupervisor()=runTest {
  Dispatchers.setMain(StandardTestDispatcher(testScheduler))
  try{
   app.runtime.scope.launch{throw IllegalStateException("fixture-secret")};runCurrent()
   assertTrue(app.runtime.scope.isActive);assertFalse(app.runtime.status.value.active);assertEquals("任务异常，记录已保留",app.runtime.status.value.phase)
  }finally{app.runtime.scope.cancel();Dispatchers.resetMain()}
 }
}
