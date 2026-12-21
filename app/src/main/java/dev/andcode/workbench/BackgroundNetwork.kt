package dev.andcode.workbench

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

internal data class BackgroundNetworkState(
 val connected:Boolean=false,val validated:Boolean=false,val metered:Boolean=false,
 val dataRestricted:Boolean=false,val batteryExempt:Boolean=false,val deviceIdle:Boolean=false,
 val powerSave:Boolean=false,val backgroundRestricted:Boolean=false,val lowPowerStandby:Boolean=false
){
 fun diagnostic()="connected=$connected validated=$validated metered=$metered dataRestricted=$dataRestricted batteryExempt=$batteryExempt deviceIdle=$deviceIdle powerSave=$powerSave backgroundRestricted=$backgroundRestricted lowPowerStandby=$lowPowerStandby"
 fun warning(blocked:Boolean)=when{
  blocked->"系统已限制本应用联网，请允许后台数据并检查电池设置"
  !connected->"当前网络不可用；已接收的回复保留"
  !validated->"当前网络已连接但未通过互联网验证，请检查网络或代理设置"
  metered&&dataRestricted->"流量节省已启用，后台数据未豁免；请允许后台联网"
  backgroundRestricted->"系统限制了后台活动，请检查应用电池设置"
  deviceIdle&&!batteryExempt->"设备处于 Doze，后台网络可能暂停，请解除电池优化"
  else->""
 }
}

internal fun backgroundNetworkState(context:Context):BackgroundNetworkState=runCatching{
 val connectivity=context.getSystemService(ConnectivityManager::class.java)
 val power=context.getSystemService(PowerManager::class.java)
 val network=connectivity.activeNetwork;val capabilities=network?.let(connectivity::getNetworkCapabilities)
 BackgroundNetworkState(
  connected=network!=null,validated=capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true,
  metered=connectivity.isActiveNetworkMetered,
  dataRestricted=connectivity.restrictBackgroundStatus==ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
  batteryExempt=power.isIgnoringBatteryOptimizations(context.packageName),deviceIdle=power.isDeviceIdleMode,
  powerSave=power.isPowerSaveMode,
  backgroundRestricted=Build.VERSION.SDK_INT>=28&&context.getSystemService(ActivityManager::class.java).isBackgroundRestricted,
  lowPowerStandby=Build.VERSION.SDK_INT>=33&&power.isLowPowerStandbyEnabled
 )
}.getOrDefault(BackgroundNetworkState())

/** Task-scoped network-policy observation; never binds or replaces the user's VPN.
 * Android 14+ maps HIGH_PERF to a foreground/screen-on-only low-latency lock.
 * A held lock is not evidence of effective background access; system authorization is separate. */
internal class TaskNetworkLease(private val context:Context,private val changed:(String)->Unit,private val failed:(Throwable)->Unit,private val snapshot:(String)->Unit={}){
 private var wifi:WifiManager.WifiLock?=null;private var registered=false
 @Volatile private var started=false
 @Volatile private var blocked=false
 private val connectivity get()=context.getSystemService(ConnectivityManager::class.java)
 private val callback=object:ConnectivityManager.NetworkCallback(){
  override fun onAvailable(network:Network){blocked=false;refresh()}
  override fun onLost(network:Network){refresh()}
  override fun onCapabilitiesChanged(network:Network,capabilities:NetworkCapabilities){refresh()}
  override fun onBlockedStatusChanged(network:Network,isBlocked:Boolean){blocked=isBlocked;refresh()}
 }
 @Synchronized fun start(){
  if(started)return;started=true
  runCatching{
   wifi=context.applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF,"AndCode:TaskNetwork").apply{setReferenceCounted(false);acquire()}
  }.onFailure(failed)
  runCatching{connectivity.registerDefaultNetworkCallback(callback);registered=true}.onFailure(failed)
 }
 fun refresh(){
  if(!started)return
  val state=backgroundNetworkState(context)
  synchronized(this){
   if(!started)return
   val isBlocked=blocked
   changed(state.warning(isBlocked))
   snapshot(state.diagnostic()+" blocked=$isBlocked wifiLockHeld=${wifiHeld()}")
  }
 }
 @Synchronized fun stop(){
  started=false
  if(registered){runCatching{connectivity.unregisterNetworkCallback(callback)}.onFailure(failed);registered=false}
  wifi?.let{lock->runCatching{if(lock.isHeld)lock.release()}.onFailure(failed)};wifi=null;blocked=false;changed("")
 }
 internal fun wifiHeld()=wifi?.isHeld==true
}

@Composable internal fun BackgroundNetworkPanel(){
 val context=LocalContext.current
 val owner=LocalLifecycleOwner.current
 val state by produceState<BackgroundNetworkState?>(null,context,owner){
  owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
   while(true){
    value=withContext(Dispatchers.IO){backgroundNetworkState(context)}
    delay(2000)
   }
  }
 }
 var message by remember{mutableStateOf("")}
 fun open(action:String){runCatching{context.startActivity(Intent(action,Uri.parse("package:${context.packageName}")))}.onFailure{message="无法打开此系统页面，请在应用详情中允许后台活动和后台数据"}}
 Text("后台联网",style=MaterialTheme.typography.titleMedium)
 Text(
  state?.let{"电池优化：${if(it.batteryExempt)"已豁免" else "未豁免"} · 流量节省：${if(it.dataRestricted)"受限" else "未限制"}"} ?: "正在检查后台联网状态…",
  modifier=Modifier.testTag("background-network-status")
 )
 Text("任务使用前台服务和 CPU 唤醒锁，并监测后台联网限制。Wi-Fi 锁不能替代系统授权。",style=MaterialTheme.typography.bodySmall)
  Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
   OutlinedButton(onClick={open(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)}){Text("解除电池优化")}
   OutlinedButton(onClick={open(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS)}){Text("允许后台联网")}
   TextButton(onClick={open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)}){Text("应用电池与后台设置")}
  }
 if(message.isNotBlank())Text(message,color=MaterialTheme.colorScheme.error)
}
