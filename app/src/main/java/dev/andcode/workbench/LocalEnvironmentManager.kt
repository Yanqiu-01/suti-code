package dev.andcode.workbench

import android.app.Application
import android.net.ConnectivityManager
import android.os.Build
import dev.andcode.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

internal fun resolveNameservers(systemServers:List<InetAddress>):List<String> {
 val fallbacks=listOf("223.5.5.5","1.1.1.1","8.8.8.8")
 val usable=systemServers
  .filterNot{it.isAnyLocalAddress || it.isMulticastAddress || it.isLinkLocalAddress || it.isLoopbackAddress}
  .sortedBy{if(it is Inet4Address)0 else 1}
  .mapNotNull{it.hostAddress?.substringBefore('%')?.takeIf(String::isNotBlank)}
  .distinct()
 return (usable.take(2)+fallbacks).distinct().take(3)
}

internal fun formatResolvConf(nameservers:List<String>):String = buildString {
 appendLine("options timeout:2 attempts:2")
 for(ns in nameservers.take(3)) appendLine("nameserver $ns")
}

internal data class LocalEnvironmentState(val supported:Boolean=false,val installed:Boolean=false,val androidReady:Boolean=false,val busy:Boolean=false,val phase:String="尚未准备",val downloaded:Long=0,val total:Long=0,val log:String="",val error:String="",val goReady:Boolean=false)

/** Owns both first-use installation and the loopback runner; no user-entered address or token. */
internal class LocalEnvironmentManager(private val app:Application) {
 private val appRuntime get()=(app as WorkbenchApplication).runtime
 private val home=File(app.filesDir,"local-environment")
 private val root=File(home,"rootfs")
 private val data=File(home,"data")
 private val temp=File(app.cacheDir,"local-proot")
 private val native=File(app.applicationInfo.nativeLibraryDir?:"/missing")
 private val ready=File(root,".andcode-ready")
 private val androidReady=File(root,".andcode-android-ready")
 private val goReady=File(root,".andcode-go-ready")
 private data class ActiveRunner(val jobId:String,val config:RunnerConfig,val client:RunnerClient)
 @Volatile private var activeRunner:ActiveRunner?=null
 private val runnerLock=Mutex()
 private var installation:Job?=null
 private var activeLeaseId:String=""
 private val _state=MutableStateFlow(initialState());val state=_state.asStateFlow()
 val available get()=state.value.supported && state.value.installed && !state.value.busy
 val unavailableReason get()=state.value.let { current -> when {
  !current.supported -> "本机仅支持 ARM64，请使用外部运行端"
  current.busy -> "请等待编程环境操作完成"
  else -> "请在「运行环境」中选择「安装运行环境」"
 } }
 private fun initialState():LocalEnvironmentState {
  val supported="arm64-v8a" in Build.SUPPORTED_ABIS && File(native,"libandcode_proot.so").isFile
  val installed=ready.isFile && runCatching{ready.readText()==LocalEnvironmentSpec.VERSION}.getOrDefault(false)
  return LocalEnvironmentState(supported,installed,installed&&androidReady.isFile,phase=if(installed)"本机运行环境已就绪" else if(supported)"首次使用请安装运行环境" else "本机运行仅支持 ARM64 手机",goReady=installed&&goReady.isFile)
 }
 fun cancelSetup(){installation?.cancel()}
 fun install(includeAndroid:Boolean,acceptedSdkLicense:Boolean=false,includeGo:Boolean=false){
  check(!appRuntime.status.value.active && installation?.isActive!=true){"请先停止当前任务"}
  check(state.value.supported){"本机运行仅支持 ARM64 手机"}
  require(!includeAndroid || acceptedSdkLicense){"请先阅读并同意 Android SDK 许可"}
  installation=appRuntime.scope.launch {
   _state.update{it.copy(busy=true,error="",log="",downloaded=0,total=0,phase="启动安装")}
   var lease=""
   try {
    lease=requireNotNull(appRuntime.beginLease(isEnvironment=true)){"无法启动环境安装前台服务，请回到应用重试"}
    activeLeaseId=lease
    withTimeout(30*60*1000L){withContext(Dispatchers.IO){
     home.mkdirs();data.mkdirs();temp.mkdirs();verifyNative();copyAssets()
     val needed=LocalEnvironmentSpec.requiredFreeBytes(includeAndroid,includeGo)
     check(home.usableSpace>=needed){"本次所选工具安装需预留 ${needed/1024/1024} MiB 磁盘空间（含下载与临时文件）"}
     if(!initialState().installed)installBase()
     if(includeGo && !initialState().goReady){
      phase("安装可选 Go 工具链")
      val output=runGuest(root,listOf("/bin/bash","/andcode/go-tools.sh"))
      check("ANDCODE_GO_READY" in output){"Go 工具未完成自检"};goReady.writeText("ubuntu-golang-go\n")
     }
     if(includeAndroid && !androidReady.isFile){
      phase("安装 Android 编译工具（已确认 SDK 许可）")
      data.resolve("sdk-license-accepted.txt").writeText("https://developer.android.com/studio/terms\nacceptedAt="+System.currentTimeMillis())
      val output=runGuest(root,listOf("/bin/bash","/andcode/android-sdk.sh"))
      check("ANDCODE_ANDROID_READY" in output){"Android 工具未完成自检"}
      androidReady.writeText("api35-buildtools36.1.0\n")
     }
    }}
    _state.update{initialState().copy(busy=false,log=it.log,phase="准备完成，可以直接在手机里运行命令")}
   }catch(e:CancellationException){_state.update{initialState().copy(log=it.log,phase="安装已停止，可重新准备",error="")};throw e
   }catch(e:Exception){_state.update{initialState().copy(log=it.log,phase="准备失败，可重试",error=e.message?:"环境安装失败")}
   }finally{withContext(NonCancellable){if(lease.isNotBlank())appRuntime.finishLease(lease);activeLeaseId="";_state.update{it.copy(busy=false)}}}
  }
 }
 private suspend fun installBase(){
  check(!Files.exists(root.toPath(),LinkOption.NOFOLLOW_LINKS)){"发现不完整旧环境，请在设置中重置环境后重试"}
  val stage=File(home,"installing");val archive=File(home,"ubuntu-base.tar.gz")
  RootfsArchive.removeTree(stage);stage.mkdirs()
  try {
   phase("下载本机运行环境")
   var last=0L
   RuntimeDownloader().fetch(LocalEnvironmentSpec.IMAGE,archive){n,total->val now=System.currentTimeMillis();if(now-last>=300 || n==total){last=now;_state.update{it.copy(downloaded=n,total=total)};appRuntime.phase(activeLeaseId.ifBlank{null},"下载运行环境 ${n/1024/1024} MiB")}}
   phase("校验通过，正在解压环境")
   archive.inputStream().use{input->RootfsArchive.extract(input,stage){n,_->if(n%200==0)phase("正在解压环境 · $n 个文件")}}
   syncResolvConf(stage)
   copyAssets()
   phase("安装轻量 Shell、Python3 与基础文件工具")
   val output=runGuest(stage,listOf("/bin/bash","/andcode/bootstrap.sh"))
   check("ANDCODE_BASE_READY" in output){"基础环境安装未通过检查"}
   File(stage,".andcode-ready").writeText(LocalEnvironmentSpec.VERSION)
   check(!root.exists()){"发现不完整旧环境，请在设置中重置环境后重试"}
   check(stage.renameTo(root)){"无法保存本机运行环境"}
   _state.update{it.copy(installed=true)}
  }finally{archive.delete();if(stage.exists())RootfsArchive.removeTree(stage)}
 }
 private fun verifyNative(){
  val hashes=Json.parseToJsonElement(app.assets.open("runtime/native-sha256.json").bufferedReader().use{it.readText()}).jsonObject
  hashes.forEach{(name,digest)->val f=File(native,name);check(f.isFile && sha(f)==digest.jsonPrimitive.content){"内置执行组件缺失或校验失败：$name"}}
 }
 private fun copyAssets(){
  data.mkdirs()
  for(name in listOf("bootstrap.sh","go-tools.sh","android-sdk.sh","android-check.sh","andcode-runner.py"))app.assets.open("runtime/$name").use{input->File(data,name).outputStream().use{input.copyTo(it)}}
 }
 private fun phase(text:String){_state.update{it.copy(phase=text)};appRuntime.phase(activeLeaseId.ifBlank{null},text)}
 private fun append(text:String){_state.update{it.copy(log=(it.log+text).takeLast(16000))}}
 private fun activeSystemDns():List<InetAddress> = runCatching {
  val cm=app.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
  val active=cm.activeNetwork ?: return emptyList()
  cm.getLinkProperties(active)?.dnsServers.orEmpty()
 }.getOrDefault(emptyList())
 private fun syncResolvConf(rootfs:File) {
  runCatching {
   val etcDir=File(rootfs,"etc")
   if(!etcDir.isDirectory || Files.isSymbolicLink(etcDir.toPath())) return
   val resolv=File(etcDir,"resolv.conf")
   val content=formatResolvConf(resolveNameservers(activeSystemDns()))
   if(!Files.isSymbolicLink(resolv.toPath()) && resolv.isFile && runCatching{resolv.readText()==content}.getOrDefault(false)) return
   // Remove inherited DNS symlinks before writing; never write through a rootfs link into Android.
   Files.deleteIfExists(resolv.toPath())
   resolv.writeText(content)
  }
 }
 private fun start(rootfs:File,args:List<String>):Process {
  data.mkdirs();temp.mkdirs();syncResolvConf(rootfs)
  return ProcessBuilder(LocalEnvironmentSpec.command(native,rootfs,data,temp,args)).directory(data).redirectErrorStream(true).apply{environment().clear();environment().putAll(LocalEnvironmentSpec.environment(native,temp))}.start()
 }
 private suspend fun terminate(process:Process){withContext(NonCancellable+Dispatchers.IO){
  runCatching{process.destroy()}
  if(!runCatching{process.waitFor(2500,java.util.concurrent.TimeUnit.MILLISECONDS)}.getOrDefault(false) && process.isAlive){
   runCatching{process.destroyForcibly()}
   if(!runCatching{process.waitFor(3000,java.util.concurrent.TimeUnit.MILLISECONDS)}.getOrDefault(false) && process.isAlive){
    (app as WorkbenchApplication).diagnostics.recordFailure("local-runner-terminate", IllegalStateException("本机进程未在规定时间内退出"))
   }
  }
  runCatching{process.inputStream.close()};runCatching{process.outputStream.close()};runCatching{process.errorStream.close()}
 }}
 private suspend fun runGuest(rootfs:File,args:List<String>):String=coroutineScope {
  val p=start(rootfs,args);val output=StringBuilder()
  val drain=async(Dispatchers.IO){p.inputStream.bufferedReader().use{reader->val b=CharArray(2048);while(true){val n=reader.read(b);if(n<0)break;val text=String(b,0,n);output.append(text);if(output.length>32000)output.delete(0,output.length-32000);append(text)}}}
  try{while(p.isAlive){delay(200)};withTimeout(3000){drain.await()};check(p.exitValue()==0){"环境命令退出 ${p.exitValue()}，请点「查看明细」"};output.toString()}
  finally{terminate(p);drain.cancel()}
 }
 suspend fun transfer(request:BackgroundCurl):String = request.http()
 suspend fun <T> withRunner(jobId:String,block:suspend(RunnerConfig,RunnerClient)->T):T=runnerLock.withLock {
  withContext(Dispatchers.IO){
   check(available){unavailableReason};verifyNative();copyAssets()
   val pairing=File(data,"internal-pairing.json");pairing.delete()
   coroutineScope {
    val process=start(root,listOf("/usr/bin/python3","/andcode/andcode-runner.py","--root","/andcode/state","--host","127.0.0.1","--port","0","--pairing-file","/andcode/internal-pairing.json"))
    val drain=launch(Dispatchers.IO){runCatching{process.inputStream.bufferedReader().use{r->val b=CharArray(2048);while(r.read(b)>=0){/* Do not expose internal pairing paths or server diagnostics to the model. */}}}}
    try {
     val config=withTimeout(30_000){
      while(!pairing.isFile){check(process.isAlive){"本机执行服务未能启动；请运行环境自检"};delay(100)}
      var value:RunnerConfig?=null
      while(value==null){currentCoroutineContext().ensureActive();value=runCatching{val j=Json.parseToJsonElement(pairing.readText()).jsonObject;RunnerConfig(j.getValue("url").jsonPrimitive.content,j.getValue("token").jsonPrimitive.content)}.getOrNull();if(value==null)delay(100)}
      check(value.url.startsWith("http://127.0.0.1:")){"内置服务地址异常"};value
     }
     val client=RunnerClient(config);client.health(RunnerClient.RUNNER_VERSION)
     activeRunner=ActiveRunner(jobId,config,client)
     try{block(config,client)}finally{activeRunner=null}
    }finally{terminate(process);drain.cancel();pairing.delete()}
   }
  }
 }
 fun checkTools(){
  check(!appRuntime.status.value.active){"请先停止当前任务"}
  installation=appRuntime.scope.launch {
   _state.update{it.copy(busy=true,error="",log="",phase="正在自检")}
   var lease=""
   try{lease=requireNotNull(appRuntime.beginLease(isEnvironment=true)){"任务服务启动失败"};activeLeaseId=lease;withTimeout(90_000){withContext(Dispatchers.IO){check(initialState().installed){"请先安装本机运行环境"};verifyNative();copyAssets();val output=runGuest(root,listOf("/bin/bash","-c","set -e; /bin/sh -c 'printf Shell_OK'; python3 --version; git --version; for tool in go node javac; do if command -v \"${'$'}tool\" >/dev/null; then \"${'$'}tool\" -version 2>/dev/null || \"${'$'}tool\" version 2>/dev/null || \"${'$'}tool\" --version; fi; done; printf ANDCODE_CHECK_OK"));check("ANDCODE_CHECK_OK" in output)}};_state.update{it.copy(phase="环境自检通过")}}
   catch(e:CancellationException){_state.update{it.copy(phase="自检已停止")};throw e}
   catch(e:Exception){_state.update{it.copy(phase="自检失败",error=e.message?:"自检失败")}}
   finally{withContext(NonCancellable){if(lease.isNotBlank())appRuntime.finishLease(lease);activeLeaseId="";_state.update{it.copy(busy=false)}}}
  }
 }
 private fun readJobReceipt(id:String):JsonObject {
  require(id.matches(Regex("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}"))){"命令 ID 无效"}
  val jobs=File(data,"state/jobs")
  val folder=File(jobs,id)
  val meta=File(folder,"job.json")
  require(sequenceOf(home,data,File(data,"state"),jobs,folder).none{Files.isSymbolicLink(it.toPath())} &&
   Files.isRegularFile(meta.toPath(),LinkOption.NOFOLLOW_LINKS)){"尚无该命令的本机记录，可在会话中查看实时进度"}
  val bytes=Files.newInputStream(meta.toPath(),LinkOption.NOFOLLOW_LINKS).use{it.readBytesLimited(512*1024+1)}
  require(bytes.size<=512*1024){"命令记录过大"}
  return Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
 }
 private val terminalJobStates=setOf("COMPLETED","FAILED","CANCELLED","TIMED_OUT","INTERRUPTED")
 suspend fun lastStatus(id:String):String=withContext(Dispatchers.IO){
  val live=activeRunner
  if(live?.jobId==id)try{
   return@withContext live.config.redact(live.client.status(id).toString())
  }catch(e:CancellationException){throw e}catch(e:Exception){
   if(activeRunner===live)throw e
  }
  val receipt=readJobReceipt(id)
  if(receipt.text("state") in terminalJobStates)receipt.toString()
  else buildJsonObject{
   receipt.forEach{(key,value)->put(key,value)}
   put("state","INTERRUPTED")
   put("output",(receipt.text("output")+"\n本机运行端已退出，命令结果未知；没有重放。").takeLast(128000))
  }.toString()
 }
 suspend fun stopJob(id:String) {
  val live=activeRunner
  if(live?.jobId==id){live.client.cancel(id);return}
  val state=withContext(Dispatchers.IO){readJobReceipt(id).text("state")}
  check(state in terminalJobStates){"该命令没有正在运行的本机实例；如仍在等待启动，请在会话内停止"}
 }
 /** Inspect finished local command job payloads without starting the PRoot runner. */
 suspend fun historyJobsStats():JobHistoryStats=withContext(Dispatchers.IO){LocalJobHistory.inspect(File(data,"state/jobs"))}
 /** Reclaim finished local command payloads while keeping SDK, Gradle cache, workspaces and chat. */
 suspend fun pruneHistoryJobs():JobPruneResult=withContext(Dispatchers.IO){
  check(!appRuntime.status.value.active && !state.value.busy){"请先停止当前任务"}
  runnerLock.withLock{LocalJobHistory.prune(File(data,"state/jobs"))}
 }
 /** Reset only the managed environment, never projects, chat, API keys, or shared phone folders. */
 suspend fun reset()=withContext(Dispatchers.IO){
  check(!appRuntime.status.value.active && !state.value.busy){"请先停止当前任务"}
  runnerLock.withLock{RootfsArchive.removeTree(home);RootfsArchive.removeTree(temp);_state.value=initialState()}
 }
 fun artifactFile(id:String,path:String,expectedSha:String?=null)=registeredFiles(id,path,expectedSha).singleOrNull()
 fun artifactFiles(id:String)=registeredFiles(id,null)
 private fun registeredFiles(id:String,wanted:String?,expectedSha:String?=null):List<File>{
  if(!id.matches(Regex("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}")))return emptyList()
  val folder=File(data,"state/jobs/$id");val meta=File(folder,"job.json")
  if(!Files.isRegularFile(meta.toPath(),LinkOption.NOFOLLOW_LINKS) || meta.length()>512*1024)return emptyList()
  return runCatching{val result=Json.parseToJsonElement(meta.readText()).jsonObject
   result.array("artifacts").mapNotNull{a->
    val path=a.jsonObject.text("path")
    val sha=a.jsonObject.text("sha256")
    if((wanted!=null && wanted!=path) || (expectedSha!=null && expectedSha!=sha))null else safeArtifact(folder,path,sha)
   }
  }.getOrDefault(emptyList())
 }
 private fun safeArtifact(folder:File,path:String,digest:String):File? {
  if(path.startsWith('/')||path.split('/').any{it in setOf("",".","..")||'\\' in it})return null
  val work=File(folder,"work");val f=File(work,path)
  if(!work.canonicalFile.toPath().startsWith(data.canonicalFile.toPath()))return null
  var ancestor=folder.toPath();while(ancestor.startsWith(data.toPath())){if(Files.isSymbolicLink(ancestor))return null;if(ancestor==data.toPath())break;ancestor=ancestor.parent}
  var p=f.toPath();while(p.startsWith(work.toPath())){if(Files.isSymbolicLink(p))return null;if(p==work.toPath())break;p=p.parent}
  return f.takeIf{it.isFile && it.length()<=128L*1024*1024 && it.canonicalFile.toPath().startsWith(work.canonicalFile.toPath()) && sha(it)==digest}
 }
 private fun sha(f:File):String {val d=MessageDigest.getInstance("SHA-256");f.inputStream().use{input->val b=ByteArray(64*1024);while(true){val n=input.read(b);if(n<0)break;d.update(b,0,n)}};return d.digest().joinToString(""){"%02x".format(it)}}
}
