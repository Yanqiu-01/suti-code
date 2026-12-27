package dev.andcode.workbench

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.andcode.core.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject

internal class AndroidPhoneTools(
 override val access:PhoneAccess,
 private val runtime:TaskRuntime,
 private val env:LocalEnvironmentManager,
 private val stop:TaskStopSignal,
 private val leaseId:String="",
):PhoneTools {
 private val runId=runtime.runId
 override fun forWorker(signal:TaskStopSignal):PhoneTools =
  AndroidPhoneTools(PhoneAccess(curl=access.curl),runtime,env,signal,leaseId)
 private val session by lazy {PhoneSession(checkNotNull(PhoneUseService.current.value){"无障碍服务未连接，请在系统设置中启用 AndCode · 手机操作"},access.screenshots)}
 private fun checkRun(){
  stop.check()
  if(leaseId.isNotBlank()) check(runtime.isLeaseActive(leaseId)){"任务已结束"}
  else check(runtime.status.value.active && runtime.runId==runId){"任务已结束"}
 }
 override suspend fun phone(args:JsonObject):PhoneResult=withContext(Dispatchers.Main.immediate){
  checkRun();check(access.screen);runtime.phase(leaseId.ifBlank{null},"正在操作手机")
  try{session.run(args)}finally{runtime.phase(leaseId.ifBlank{null},"运行中")}
 }
 override suspend fun curl(request:BackgroundCurl):String=withContext(Dispatchers.IO){
  checkRun();check(access.curl);runtime.phase(leaseId.ifBlank{null},"后台 curl · ${request.method} ${request.url.host}")
  try{env.transfer(request)}finally{runtime.phase(leaseId.ifBlank{null},"运行中")}
 }
}

@Composable private fun AccessRow(label:String,state:Boolean,enabled:Boolean,tag:String,status:String="",toggle:(Boolean)->Unit){
 Row(Modifier.fillMaxWidth().testTag(tag).clickable(enabled=enabled,role=Role.Switch){toggle(!state)}.heightIn(min=56.dp).padding(horizontal=14.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
  Text(label,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
  if(status.isNotEmpty())Text(status,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
  Switch(checked=state,onCheckedChange=null,enabled=enabled)
 }
}
@Composable internal fun PhoneToolsPanel(s:WorkbenchUi,select:(PhoneAccess)->Unit,stop:()->Unit){
 val context=LocalContext.current
 val service by PhoneUseService.current.collectAsState()
 val ready=service!=null
 val active=s.currentTaskRunning || (s.project==null && s.anyTaskRunning)
 val screenBusyByOther=s.phoneScreenOwnerId.isNotBlank() && s.phoneScreenOwnerId!=s.task?.id
 val editable=!active && !s.currentTaskLaunching && !s.busy && !s.planMode && !s.projectLoading
 val access=s.phoneAccess
 var error by remember{mutableStateOf("")}
 Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp).testTag("phone-tools-panel"),verticalArrangement=Arrangement.spacedBy(12.dp)){
  if(active||s.planMode)Text(if(active)"运行中" else "计划模式",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
  Text("网络工具",style=MaterialTheme.typography.titleSmall,color=MaterialTheme.colorScheme.primary)
  InkGroup{
   AccessRow("后台 curl",access.curl,editable,"access-curl"){select(access.copy(curl=it))}
  }
  Text("设备权限",style=MaterialTheme.typography.titleSmall,color=MaterialTheme.colorScheme.primary)
  InkGroup{
   val phoneStatus=when {
    screenBusyByOther && !access.screen -> "其他会话使用中"
    ready -> ""
    else -> "未连接"
   }
   AccessRow("手机操作",access.screen,editable && !screenBusyByOther && (ready||access.screen),"access-phone",phoneStatus){select(access.copy(screen=it,screenshots=it && access.screenshots))}
   InkRule()
   AccessRow("允许截图",access.screenshots,editable && !screenBusyByOther && access.screen && Build.VERSION.SDK_INT>=30,"access-screenshot",if(Build.VERSION.SDK_INT>=30)"" else "Android 11+"){select(access.copy(screenshots=it))}
  }
  if(active)Button(onClick=stop,modifier=Modifier.fillMaxWidth().testTag("phone-stop")){Text("停止当前任务")}
  OutlinedButton(onClick={runCatching{context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))}.onFailure{error="请打开系统设置 → 无障碍 → 已安装的服务"}},modifier=Modifier.fillMaxWidth().testTag("phone-accessibility")){Text("无障碍设置")}
  if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
 }
}
