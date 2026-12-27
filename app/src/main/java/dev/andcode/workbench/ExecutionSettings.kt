package dev.andcode.workbench

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.andcode.core.LocalEnvironmentSpec
import dev.andcode.core.RunnerClient
import kotlinx.coroutines.*
import androidx.lifecycle.repeatOnLifecycle
import dev.andcode.workbench.data.Rows

@Composable internal fun CommandApprovalDialog(value:CommandApproval,pendingCount:Int=1,answer:(String,Boolean)->Unit){
 val local=value.endpoint==LocalEnvironmentSpec.LOCAL_ENDPOINT
 AlertDialog(onDismissRequest={answer(value.id,false)},title={Text(if(local)"批准在手机上运行？" else "批准运行命令？")},text={
  Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
   if(value.taskLabel.isNotBlank() || pendingCount>1){
    val header=listOfNotNull(
     value.taskLabel.takeIf{it.isNotBlank()}?.let{"会话：$it"},
     if(pendingCount>1)"还有 ${pendingCount-1} 项待审批" else null,
    ).joinToString(" · ")
    Text(header,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
   }
   Text(if(local)"执行位置：这台手机 · 应用内编程环境" else "运行端：${value.endpoint}")
   SelectionContainer{Text(value.command,style=MaterialTheme.typography.bodyMedium)}
   Text("目录：${value.directory}\n${if(local)"复制" else "上传"} ${value.files} 个文件 · ${value.bytes/1024} KiB · ${value.patches} 个候选补丁")
   if(value.saveOutputs.isNotEmpty())Text("成功后直接写回工作目录：${value.saveOutputs.joinToString("、")}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
   Text("快照 ${value.snapshot.take(16)}\n" + if (local)
    "在本机副本运行，不上传外部运行端。副本不隔离应用权限，只运行可信代码。待审补丁需另行批准。"
    else "以运行端账户权限在副本运行，输出返回会话。请核对命令和源码上传范围。",
    style=MaterialTheme.typography.bodySmall)
  }
 },confirmButton={TextButton(onClick={answer(value.id,true)}){Text("批准本次")}},dismissButton={TextButton(onClick={answer(value.id,false)}){Text("拒绝本轮命令")}})
}

@Composable internal fun LocalEnvironmentPanel(state:LocalEnvironmentState,locked:Boolean,onPrepare:(Boolean)->Unit,onCheck:()->Unit,onReset:()->Unit,onStop:()->Unit){
 var detailsExpanded by remember(state.busy){mutableStateOf(false)}
 Text("本机运行环境",style=MaterialTheme.typography.titleMedium)
 if(state.supported && state.phase.isNotBlank() && state.phase !in setOf("本机运行环境已就绪", "首次使用请安装运行环境", "安装完成，可在手机上运行命令")) Text(state.phase)
 if(!state.supported)Text("本机运行仅支持 ARM64 手机，请改用外部运行端。")
 if(state.busy){
  LinearProgressIndicator(Modifier.fillMaxWidth())
  if(state.downloaded>0)Text("已下载 ${state.downloaded/1024/1024} MiB"+if(state.total>0)" / ${state.total/1024/1024} MiB" else "")
  OutlinedButton(onClick=onStop){Text("停止准备")}
 }else{
  if(!state.installed)Button(enabled=state.supported&&!locked,onClick={onPrepare(true)}){Text("安装运行环境")}
  if(state.installed){
   Text(listOfNotNull("Shell、Python 3", if(state.goReady) "Go" else null,
    if(state.androidReady) "Android 编译工具" else null).joinToString("、") + " 已就绪")
   Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
    OutlinedButton(enabled=!locked,onClick=onCheck){Text("检查环境")}
    OutlinedButton(enabled=!locked,onClick={onPrepare(true)}){Text("添加可选工具")}
   }
  }
  TextButton(enabled=!locked&&state.supported,onClick=onReset){Text("重置本机环境")}
 }
 if(state.error.isNotBlank())SelectionContainer{Text(state.error,color=MaterialTheme.colorScheme.error)}
 if(state.log.isNotBlank()){
  TextButton(onClick={detailsExpanded=!detailsExpanded},modifier=Modifier.testTag("environment-log-toggle").semantics{stateDescription=if(detailsExpanded)"已展开" else "已收起"}){
   Text(if(detailsExpanded)"收起明细" else "查看明细")
  }
  if(detailsExpanded){
   val preview=remember(state.log){environmentLogPreview(state.log)}
   Surface(shape=MaterialTheme.shapes.small,tonalElevation=1.dp,modifier=Modifier.fillMaxWidth()){
    SelectionContainer(Modifier.fillMaxWidth().heightIn(max=200.dp).verticalScroll(rememberScrollState()).padding(10.dp).testTag("environment-log-details")){
     Text(preview,style=MaterialTheme.typography.bodySmall)
    }
   }
  }
 }
}

@Composable internal fun PrepareEnvironmentDialog(installed:Boolean,onDismiss:()->Unit,onPrepare:(Boolean,Boolean,Boolean)->Unit){
 val context=LocalContext.current
 var android by remember{mutableStateOf(false)}
 var go by remember{mutableStateOf(false)}
 var accepted by remember{mutableStateOf(false)}
  var licenseError by remember{mutableStateOf(false)}
 AlertDialog(onDismissRequest=onDismiss,title={Text(if(installed)"安装可选工具" else "安装本机运行环境")},text={
  Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
   if(!installed) Text("首次安装需要联网下载 Shell、Python 3、Git、常用文件工具和 Python 包管理工具。")
   Text("基础环境需预留 768 MiB；选装工具按所选项目中占用最大的一项计算。数字包含下载和临时文件。",style=MaterialTheme.typography.bodySmall)
   Row(verticalAlignment=Alignment.CenterVertically){Checkbox(checked=go,onCheckedChange={go=it},modifier=Modifier.semantics{contentDescription="安装 Go 工具链"});Text("Go 工具链 · 1.25 GiB")}
   Row(verticalAlignment=Alignment.CenterVertically){Checkbox(checked=android,onCheckedChange={android=it});Text("Android 编译工具 · 4 GiB")}
   if(android){
    Text("API 35 · Build Tools 36.1.0 · ARM64",style=MaterialTheme.typography.bodySmall)
    TextButton(onClick={
     licenseError=runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://developer.android.com/studio/terms")))}.isFailure
    }){Text("阅读 Android SDK 许可")}
    if(licenseError)Text("无法打开浏览器，可手动访问 developer.android.com/studio/terms",color=MaterialTheme.colorScheme.error)
    Row(verticalAlignment=Alignment.CenterVertically){Checkbox(checked=accepted,onCheckedChange={accepted=it});Text("我已阅读并同意 Android SDK 许可")}
   }
   Text("命令和项目代码使用应用权限，默认免审批。仅运行可信项目。",style=MaterialTheme.typography.bodySmall)
  }
 },confirmButton={TextButton(enabled=!android||accepted,onClick={onPrepare(android,accepted,go)}){Text("开始安装")}},dismissButton={TextButton(onClick=onDismiss){Text("取消")}})
}

@Composable internal fun ExecutionSettings(model:WorkbenchModel,onBack:()->Unit){
 val context=LocalContext.current;val settings=model.runnerSettings;val environment=model.localEnvironment
 androidx.compose.runtime.DisposableEffect(model){onDispose{model.refreshCommandContext()}}
 val runtime by model.runtime.status.collectAsStateWithLifecycle()
 val localState by environment.state.collectAsStateWithLifecycle()
 val scope=rememberCoroutineScope()
 var local by remember{mutableStateOf(settings.localMode)}
 var url by remember{mutableStateOf(settings.url.ifBlank{"http://127.0.0.1:8765"})}
 var token by remember{mutableStateOf("")}
 var message by remember{mutableStateOf("")};var busy by remember{mutableStateOf(false)}
 var overlay by remember{mutableStateOf(settings.overlay)}
 var clear by remember{mutableStateOf(false)};var stop by remember{mutableStateOf<Pair<String,String>?>(null)}
 var licenseText by remember{mutableStateOf("")}
 var prepare by remember{mutableStateOf(false)};var reset by remember{mutableStateOf(false)}
 val locked=busy||runtime.active||localState.busy
 val lastLocal=settings.lastJobUrl==LocalEnvironmentSpec.LOCAL_ENDPOINT
 fun <T> runSetting(work:suspend()->T, apply:(T)->Unit){
  if(busy)return
  busy=true
  scope.launch {
   try { apply(withContext(Dispatchers.IO){work()}) }
   catch(e:CancellationException){throw e}
   catch(e:Exception){
    message=withContext(Dispatchers.IO){
     if(settings.configured)runCatching{settings.config().redact(e.message?:"操作失败")}.getOrDefault("操作失败")
     else e.message?:"操作失败"
    }
   }
   finally{busy=false}
  }
 }
 fun runAction(block:suspend()->String)=runSetting(block){message=it}
 val notification=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->message=if(granted)"通知权限已开启" else "通知未授权，任务仍使用前台服务，可在系统任务管理器查看"}
 Column(Modifier.fillMaxSize()){
  Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){IconButton(onClick=onBack){Glyph("back")};Text("运行环境",style=MaterialTheme.typography.titleLarge)}
  HorizontalDivider()
  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("本机运行",Modifier.weight(1f));Switch(checked=local,enabled=!locked,onCheckedChange={settings.localMode=it;local=it;message=""})}


   if(local)LocalEnvironmentPanel(localState,locked,{prepare=true},{environment.checkTools()},{reset=true},{model.cancelTask()})
   else{
    OutlinedTextField(value=url,onValueChange={url=it.take(2000)},enabled=!locked,label={Text("HTTPS 或本机回环地址")},singleLine=true,modifier=Modifier.fillMaxWidth())
    OutlinedTextField(value=token,onValueChange={token=it.take(512)},enabled=!locked,label={Text(if(settings.configured)"配对令牌（留空保留）" else "配对令牌")},visualTransformation=PasswordVisualTransformation(),singleLine=true,modifier=Modifier.fillMaxWidth())
    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
     Button(enabled=!locked,onClick={
       val address=url;val secret=token
       runSetting({settings.save(address,secret)}){token="";message="配对配置已加密保存"}
      }){Text("保存配对")}
     OutlinedButton(enabled=!locked&&settings.configured,onClick={runAction{RunnerClient(settings.config()).health()}}){Text("测试连接")}
     TextButton(enabled=!locked&&settings.configured,onClick={clear=true}){Text("清除")}
    }
    Text("启动外部运行端：见 RUNNER.md",style=MaterialTheme.typography.bodySmall)
   }
   TextButton(enabled=!busy,onClick={runSetting({
    listOf("THIRD_PARTY_NOTICES.txt","licenses/PRoot-GPL-2.txt","licenses/talloc-LGPL-3.txt","licenses/GPL-3.txt","licenses/libandroid-shmem-BSD.txt").joinToString("\n\n"){name->
     context.assets.open("runtime/$name").bufferedReader().use{it.readText()}
    }
   }){licenseText=it;message=""}}){Text("开源组件与许可证")}
   HorizontalDivider()
   Text("后台任务",style=MaterialTheme.typography.titleMedium)
   Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("显示任务悬浮窗",Modifier.weight(1f));Switch(checked=overlay,onCheckedChange={enabled->overlay=enabled;settings.overlay=enabled;if(enabled&&!Settings.canDrawOverlays(context))message="请开启系统悬浮窗权限"})}
   if(overlay)Text("后台显示用时。点按展开，拖动贴边，隐藏仅对本轮有效。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
   OutlinedButton(onClick={runCatching{context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:${context.packageName}")))}.onFailure{message="无法打开悬浮窗设置：${it.javaClass.simpleName}"}}){Text("开启系统悬浮窗权限")}
   if(Build.VERSION.SDK_INT>=33)OutlinedButton(onClick={notification.launch(Manifest.permission.POST_NOTIFICATIONS)}){Text("允许任务通知")}
   if(runtime.overlayError.isNotBlank())Text(runtime.overlayError,color=MaterialTheme.colorScheme.error)
   HorizontalDivider()
   Text("请求自动重试（持续模式除外）",style=MaterialTheme.typography.titleMedium)
   var retryMinutes by remember { mutableIntStateOf(model.retryWindowMinutes) }
   Text(
    if (retryMinutes <= 0) "请求失败即停止。"
    else "网络中断、限流或工具调用冲突时，在 $retryMinutes 分钟内自动重试。保留已显示的内容，跳过有冲突的调用。",
    style = MaterialTheme.typography.bodySmall,
   )
   Row(
    Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
   ) {
    listOf(0 to "关闭", 1 to "1 分钟", 3 to "3 分钟", 5 to "5 分钟", 10 to "10 分钟", 15 to "15 分钟").take(3).forEach { (m, label) ->
     FilterChip(
      selected = retryMinutes == m,
      onClick = { retryMinutes = m; model.retryWindowMinutes = m },
      label = { Text(label) },
     )
    }
   }
   Row(
    Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
   ) {
    listOf(5 to "5 分钟", 10 to "10 分钟", 15 to "15 分钟").forEach { (m, label) ->
     FilterChip(
      selected = retryMinutes == m,
      onClick = { retryMinutes = m; model.retryWindowMinutes = m },
      label = { Text(label) },
     )
    }
   }
   HorizontalDivider()
   BackgroundNetworkPanel()
   HorizontalDivider()
   Text("最近一次任务",style=MaterialTheme.typography.titleMedium)
   if(settings.lastJob.isNotBlank())SelectionContainer{Text("任务 ID：${settings.lastJob}",style=MaterialTheme.typography.bodySmall)}
   val canInspect=!busy&&!localState.busy&&settings.lastJob.isNotBlank()&&
    (if(lastLocal)environment.available else settings.configured)
   Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(10.dp)){
    OutlinedButton(enabled=canInspect,onClick={
     val job=settings.lastJob
     val endpoint=settings.lastJobUrl
     runSetting({
      if(endpoint==LocalEnvironmentSpec.LOCAL_ENDPOINT){
       environment.lastStatus(job).takeLast(16000)
      }else{
       val config=settings.config()
       check(endpoint==config.url){"请先切回执行此任务的运行端"}
       config.redact(RunnerClient(config).status(job).toString()).takeLast(16000)
      }
     }){status-> if(settings.lastJob==job)message=status }
    }){Text("查看运行状态")}
    TextButton(enabled=canInspect,onClick={stop=settings.lastJob to settings.lastJobUrl}){Text("停止任务")}
   }
   if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
   if(message.isNotBlank())SelectionContainer{Text(message,style=MaterialTheme.typography.bodySmall)}
  }
 }
 if(licenseText.isNotBlank())AlertDialog(onDismissRequest={licenseText=""},title={Text("开源组件与许可证")},text={SelectionContainer{Text(licenseText,Modifier.heightIn(max=450.dp).verticalScroll(rememberScrollState()),style=MaterialTheme.typography.bodySmall)}},confirmButton={TextButton(onClick={licenseText=""}){Text("关闭")}})
 if(prepare)PrepareEnvironmentDialog(localState.installed,{prepare=false}){android,accepted,go->prepare=false;runCatching{environment.install(android,accepted,go)}.onFailure{message=it.message?:"无法开始准备"}}
 if(reset)AlertDialog(onDismissRequest={reset=false},title={Text("重置本机运行环境？")},text={Text("请先导出所需产物。删除本机环境及其中的缓存、命令副本和产物；保留工作区、会话和 API 配置。")},confirmButton={TextButton(onClick={reset=false;runSetting({environment.reset()}){message="编程环境已重置"}}){Text("重置")}},dismissButton={TextButton(onClick={reset=false}){Text("取消")}})
 if(clear)AlertDialog(onDismissRequest={clear=false},title={Text("清除外部配对？")},text={Text("清除地址、令牌和最近一次任务记录，切回本机运行并关闭悬浮窗。")},confirmButton={TextButton(onClick={clear=false;runSetting({settings.clear();settings.localMode}){mode->token="";local=mode;overlay=false;message="外部配对已清除"}}){Text("清除")}},dismissButton={TextButton(onClick={clear=false}){Text("取消")}})
 stop?.let{(job,endpoint)->
  AlertDialog(onDismissRequest={stop=null},title={Text("停止这次任务？")},text={Text(job)},confirmButton={
   TextButton(onClick={stop=null;runAction{
    if(endpoint==LocalEnvironmentSpec.LOCAL_ENDPOINT)environment.stopJob(job) else{
     val config=settings.config()
     check(endpoint==config.url){"请先切回原运行端地址"}
     RunnerClient(config).cancel(job)
    }
    "停止请求已处理，请检查状态"
   }}){Text("停止")}
  },dismissButton={TextButton(onClick={stop=null}){Text("取消")}})
 }
}

@Composable
internal fun FileStorageSettings(model: WorkbenchModel, events: List<Rows.Event>) {
  val settings = model.runnerSettings
  val environment = model.localEnvironment
  val runtime by model.runtime.status.collectAsStateWithLifecycle()
  val local by environment.state.collectAsStateWithLifecycle()
  val actions = rememberFileSaveActions(model)
  var auto by remember { mutableStateOf(settings.autoSaveArtifacts) }
  var confirm by remember { mutableStateOf(false) }
  var cleaning by remember { mutableStateOf(false) }
  var stats by remember { mutableStateOf<JobHistoryStats?>(null) }
  var message by remember { mutableStateOf("") }
  val scope = rememberCoroutineScope()
  val locked = runtime.active || local.busy || cleaning || actions.busy
  LaunchedEffect(runtime.active, local.busy, cleaning) {
    if (!local.busy && !cleaning) stats = environment.historyJobsStats()
  }
  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
          Text("自动保存生成的文件", style = MaterialTheme.typography.titleMedium)
          Text("完成后自动保存到 Download/AndCode", style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = auto, onCheckedChange = { settings.autoSaveArtifacts = it; auto = it },
            modifier = Modifier.testTag("auto-save-artifacts-switch"))
      }
      HorizontalDivider()
    }
    Text("当前对话生成的文件", style = MaterialTheme.typography.titleMedium)
    val files = conversationFiles(events, model::loadEventDetail)
    if (files.isEmpty()) Text("生成文件后，可直接在聊天里保存。", style = MaterialTheme.typography.bodyMedium)
    else GeneratedFilesRow(files, actions)
    HorizontalDivider()
    Text("本机临时文件", style = MaterialTheme.typography.titleMedium)
    val bytes = stats?.reclaimableBytes ?: 0L
    Text(if (stats == null) "正在统计…" else "可清理 ${formatStorageBytes(bytes)} · ${stats?.reclaimableJobs} 个已结束任务",
        style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("history-jobs-summary"))
    Text("保留聊天、工作目录和已保存的文件。清理后，聊天里的临时副本将无法再下载。",
        style = MaterialTheme.typography.bodySmall)
    OutlinedButton(enabled = !locked && bytes > 0L, onClick = { confirm = true },
        modifier = Modifier.testTag("prune-history-jobs")) { Text("清理临时文件") }
    if (message.isNotBlank()) Text(message)
    if (confirm) {
      Text("未另存的临时文件将丢失。确认清理？", color = MaterialTheme.colorScheme.error)
      Row {
        TextButton(onClick = { confirm = false }) { Text("取消") }
        TextButton(enabled = !locked, modifier = Modifier.testTag("confirm-prune-history-jobs"), onClick = {
          confirm = false
          cleaning = true
          scope.launch {
            try {
              val result = environment.pruneHistoryJobs()
              message = "已释放 ${formatStorageBytes(result.freedBytes)}"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "清理未完成，请在任务结束后重试" }
            finally { cleaning = false }
          }
        }) { Text("确认清理") }
      }
    }
  }
}

@Composable internal fun RuntimeBanner(state:RuntimeStatus){
 var now by remember(state.retryAt){mutableLongStateOf(System.currentTimeMillis())}
 val owner=androidx.lifecycle.compose.LocalLifecycleOwner.current
 LaunchedEffect(state.retryAt,owner){
  owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED){
   now=System.currentTimeMillis()
   while(state.retryAt>now){delay(1000);now=System.currentTimeMillis()}
  }
 }
 val seconds=((state.retryAt-now+999)/1000).coerceAtLeast(0)
 Text(state.phase+(if(state.networkWarning.isNotEmpty())" · ${state.networkWarning}" else "")+(if(state.retryAt>0)" · ${seconds}秒后重试" else ""),Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=4.dp),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
}
