package dev.andcode.workbench.data

import androidx.core.net.toUri
import android.content.Context
import dev.andcode.core.*
import dev.andcode.workbench.security.SecretVault
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import dev.andcode.workbench.replyTextPrefix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import dev.andcode.workbench.ComposerDraft
import dev.andcode.workbench.DraftKey
import dev.andcode.workbench.EventMedia
import java.util.concurrent.Callable
import java.util.UUID
import java.util.concurrent.TimeUnit

internal const val UI_INLINE_EVENT_BYTES=4096
private val EAGER_UI_EVENT_KINDS=setOf("user","assistant","assistant_step",EventMedia.KIND,"update_plan","config","context","retry")
internal fun needsEagerEventDetail(kind:String,status:String,detailBytes:Int):Boolean =
 detailBytes<=UI_INLINE_EVENT_BYTES || status in setOf("RUNNING","QUEUED") || kind in EAGER_UI_EVENT_KINDS ||
  (kind=="command_job" && status!="COMPLETED")
internal fun needsEagerPatchBody(status:String):Boolean = status in setOf("PENDING","APPLYING","UNDOING")
internal fun lightweightEventFromHeader(header:Store.EventHead):Rows.Event =
 header.event.apply { detail=""; detailLoaded=false; detailBytes=header.detailBytes }
internal fun lightweightPatchFromMeta(meta:Store.PatchMeta):Rows.Patch =
 Rows.Patch().apply {
  id=meta.id; projectId=meta.projectId; taskId=meta.taskId; path=meta.path
  before=null; after=""; baseHash=meta.baseHash; status=meta.status
  error=meta.error; journalHash=meta.journalHash; undoContent=null; created=meta.created
  bodyLoaded=false
 }

class Repository(private val context:Context,private val database:WorkbenchDatabase) {
 val dao=database.store();private val vault=SecretVault();private val io=Dispatchers.IO
 internal val turnDurations=dev.andcode.workbench.TurnDurationStore(context.getSharedPreferences("work-durations",0))
 internal val identities=ApiIdentityStore(context)
 internal val editScopes=EditScopeStore(context)
 internal val routing=ModelRoutingStore(context)
 private val workspaceLock=Mutex()
 internal fun editDir(id:String)=File(context.noBackupFilesDir,"edit-drafts/"+sha(id))
 private val workflow=PatchWorkflow(object:PatchStorage {
  override fun patch(id:String)=dao.patch(id)
  override fun projectRoot(projectId:String)=writeRoot(projectId)
  override fun workspace(projectId:String)=this@Repository.workspace(requireNotNull(dao.project(projectId)))
  override fun workspaceForPatch(patch:Rows.Patch):Workspace {
   val project=requireNotNull(dao.project(patch.projectId))
   val scope=editScopes.forTask(patch.taskId)
   if(File(patch.path).isAbsolute) {
    require(scope.isAuthorized(patch.path,patch.before==null)){"原补丁路径已不在授权范围，请重新授权：${patch.path}"}
    require(dev.andcode.workbench.platform.PhoneStorage(context).editGranted()){"手机存储写入权限已撤销，请重新授权"}
    // Absolute targets do not depend on the availability of a newly selected working directory.
    return this@Repository.workspace(project,scopeOverride=scope.copy(workDir="",directories=scope.effectiveDirectories))
   }
   return this@Repository.workspace(project,patch.taskId)
  }
  override fun save(patch:Rows.Patch)=dao.putPatch(patch)
  override fun unfinished()=dao.unfinishedPatches()
  override fun transaction(block:()->Unit){database.runInTransaction { block() }}
  override fun state(p:Rows.Patch,status:String,error:String,hash:String){dao.patchState(p.id,status,error,hash)}
 })
 private val pending=PendingPatchWorkflow(object:PendingPatchStorage {
  override fun transaction(block:()->Unit){database.runInTransaction{block()}}
  override fun root(projectId:String)=writeRoot(projectId)
  override fun workspace(projectId:String)=this@Repository.workspace(requireNotNull(dao.project(projectId)))
  override fun workspaceForTask(projectId:String,taskId:String)=this@Repository.workspace(requireNotNull(dao.project(projectId)),taskId)
  override fun hasThread(projectId:String,taskId:String)=dao.threadState(projectId,taskId)!=null
  override fun pendingCount()=dao.pendingPatchCount()
  override fun pending(taskId:String)=dao.pendingTaskPatches(taskId)
  override fun patch(id:String)=dao.patch(id)
  override fun save(row:Rows.Patch)=dao.putPatch(row)
 })
 suspend fun projects()=withContext(io){dao.projects()}
 suspend fun profiles()=withContext(io){dao.profiles()}
 suspend fun recentTasks()=withContext(io){dao.tasks()}
 suspend fun historyPreviews()=withContext(io){dao.historyPreviews()}
 suspend fun tasks(project:String)=withContext(io){dao.projectTasks(project)}
 suspend fun events(task:String,previous:List<Rows.Event> = emptyList())=withContext(io){
  if(previous.isEmpty())return@withContext dao.taskEvents(task)
  val cached=previous.associateBy { it.id }
  dao.taskEventHeaders(task).map { header ->
   val event=header.event
   val old=cached[event.id]
   val unchanged=old!=null && old.detailLoaded && old.taskId==event.taskId && old.kind==event.kind && old.title==event.title &&
    old.status==event.status && old.patchId==event.patchId && old.created==event.created &&
    old.outputTokens==event.outputTokens && old.outputEstimated==event.outputEstimated &&
    old.detailVersion==event.detailVersion &&
    (if(header.detailBytes<=4096) old.detail==event.detail else old.detail.isNotEmpty())
   if(unchanged) old!! else dao.event(event.id)?.also { it.detailBytes=header.detailBytes; it.detailLoaded=true } ?: header.event.also { it.detailBytes=header.detailBytes }
  }
 }
 /** Keep large collapsed tool outputs out of UI heap; load on demand only when expanded. */
 internal suspend fun uiEvents(task:String,previous:List<Rows.Event> = emptyList())=withContext(io){
  val cached=if(previous.isEmpty()) emptyMap() else previous.associateBy { it.id }
  dao.taskEventHeaders(task).map { header ->
   val event=header.event
   val eager=needsEagerEventDetail(event.kind,event.status,header.detailBytes)
   val old=cached[event.id]
   val sameMeta=old!=null && old.taskId==event.taskId && old.kind==event.kind && old.title==event.title &&
    old.status==event.status && old.patchId==event.patchId && old.created==event.created &&
    old.outputTokens==event.outputTokens && old.outputEstimated==event.outputEstimated &&
    old.detailVersion==event.detailVersion
   if(eager) {
    val unchanged=sameMeta && old.detailLoaded &&
     (if(header.detailBytes<=4096) old.detail==event.detail else old.detail.isNotEmpty())
    if(unchanged) old
    else if(header.detailBytes<=4096) event.also { it.detailLoaded=true; it.detailBytes=header.detailBytes }
    else dao.event(event.id)?.also { it.detailLoaded=true; it.detailBytes=header.detailBytes }
     ?: event.also { it.detailLoaded=true; it.detailBytes=header.detailBytes }
   } else {
    if(sameMeta && !old.detailLoaded && old.detailBytes==header.detailBytes) old
    else lightweightEventFromHeader(header)
   }
  }
 }
 internal suspend fun subagentHeads(task:String)=withContext(io){dao.subagentHeads(task)}
 internal suspend fun subagentDetail(task:String,id:String)=withContext(io){dao.subagentEvent(task,id)?.detail}
 internal suspend fun eventDetail(id:String)=withContext(io){dao.event(id)?.detail.orEmpty()}
 internal suspend fun eventDetails(ids:List<String>)=withContext(io){
  ids.mapNotNull{dao.event(it)?.detail?.takeIf(String::isNotBlank)}.joinToString("\n\n---\n\n")
 }
 internal suspend fun patch(id:String)=withContext(io){dao.patch(id)}
 suspend fun patches(project:String,previous:List<Rows.Patch> = emptyList())=withContext(io){
  if(previous.isEmpty())return@withContext dao.projectPatches(project)
  val cached=previous.associateBy{it.id}
  dao.projectPatchMetas(project).mapNotNull{meta->
   val old=cached[meta.id]
   val reusable=old!=null && old.bodyLoaded && !needsEagerPatchBody(meta.status) &&
    old.projectId==meta.projectId && old.taskId==meta.taskId && old.path==meta.path &&
    old.baseHash==meta.baseHash && old.status==meta.status && old.error==meta.error &&
    old.journalHash==meta.journalHash && old.created==meta.created &&
    (meta.beforeBytes==0 || !old.before.isNullOrEmpty()) &&
    (meta.afterBytes==0 || old.after.isNotEmpty()) &&
    (meta.undoBytes==0 || !old.undoContent.isNullOrEmpty())
   if(reusable) old else dao.patch(meta.id)
  }
 }
 /** Keep historical applied/rejected/undone full-file patch bodies out of UI heap; load on demand when opened. */
 internal suspend fun uiPatches(project:String,previous:List<Rows.Patch> = emptyList())=withContext(io){
  val cached=if(previous.isEmpty()) emptyMap() else previous.associateBy{it.id}
  dao.projectPatchMetas(project).mapNotNull{meta->
   if(needsEagerPatchBody(meta.status)) {
    dao.patch(meta.id)
   } else {
    val old=cached[meta.id]
    val reusable=old!=null && !old.bodyLoaded &&
     old.projectId==meta.projectId && old.taskId==meta.taskId && old.path==meta.path &&
     old.baseHash==meta.baseHash && old.status==meta.status && old.error==meta.error &&
     old.journalHash==meta.journalHash && old.created==meta.created
    if(reusable) old else lightweightPatchFromMeta(meta)
   }
  }
 }
 internal suspend fun patchSummaries(project:String)=withContext(io){dao.projectPatchSummaries(project)}
 internal suspend fun pendingPatches(taskId:String)=withContext(io){dao.pendingTaskPatches(taskId)}
 internal suspend fun hasPendingPatch(taskId:String)=withContext(io){dao.hasPendingPatch(taskId)}
 internal suspend fun draft(key:DraftKey)=withContext(io){dao.readComposer(key.project,key.thread)?.let{ComposerDraft.decode(it.body,it.refs)} ?: ComposerDraft()}
 internal suspend fun writeDraft(key:DraftKey,draft:ComposerDraft)=withContext(io){
  if(draft.empty)dao.purgeComposer(key.project,key.thread) else dao.saveComposer(key.project,key.thread,draft.body,draft.encodedFiles());Unit
 }
 internal suspend fun importLegacyDraft(projectId:String,fresh:Boolean,body:String)=withContext(io){database.runInTransaction {
  val project=dao.project(projectId)?:return@runInTransaction
  val owner=if(fresh)"" else project.lastTaskId.takeIf{it.isNotBlank()&&dao.threadState(projectId,it)!=null}?:dao.orderedThreadIds(projectId).firstOrNull().orEmpty()
  if(body.isNotEmpty())dao.importComposer(projectId,owner,body)
 }}
 suspend fun deleteConversation(projectId:String,id:String):String=withContext(io){workspaceLock.withLock{dao.deleteConversation(projectId,id).also{editScopes.clearTask(id)}}}
 suspend fun project(id:String)=withContext(io){dao.project(id)}
 suspend fun task(id:String)=withContext(io){dao.task(id)}
 internal suspend fun taskPreview(id:String)=withContext(io){dao.taskPreview(id)}
 data class RewindResult(
  val task:Rows.Task,
  val prompt:String,
  val undoneCount:Int=0,
  val discardedPendingCount:Int=0,
  val skippedConflicts:List<String> = emptyList(),
 )
 internal suspend fun rewindConversation(projectId:String,taskId:String,eventId:String,revertFiles:Boolean=false):RewindResult = withContext(io){
  var undoneCount=0
  var discardedPendingCount=0
  val skippedConflicts=mutableListOf<String>()
  val work:( () -> RewindResult ) = {
   if(revertFiles){
    val task=dao.task(taskId)?:error("会话已不存在")
    require(task.projectId==projectId){"会话不属于当前工作区"}
    require(task.state!="RUNNING"&&dao.liveItems(taskId)==0){"请等待当前会话结束后再回退"}
    val history=parseMessages(task.history);val events=dao.taskEvents(taskId)
    val point=dev.andcode.workbench.conversationBranchPoints(history,events).firstOrNull{it.event.id==eventId}
     ?:error("这条消息已不在当前上下文中，请重新选择节点")
    val index=events.indexOf(point.event)
    check(index>=0){"历史记录已变化，请重新选择节点"}
    val affectedIds=events.drop(index).mapNotNull{it.patchId.takeIf{id->id.isNotBlank()}}.toSet()
    val cutoff=point.event.created
    val candidates=dao.taskPatchSummaries(taskId).filter{it.id in affectedIds || it.created>=cutoff}
    candidates.filter{it.status=="APPLIED"}.sortedByDescending{it.created}.forEach{patch->
     try{
      workflow.undo(patch.id)
      undoneCount++
     }catch(e:Exception){
      skippedConflicts+=patch.path
     }
    }
    candidates.filter{it.status=="PENDING"}.forEach{summary->
     val patch=dao.patch(summary.id) ?: return@forEach
     patch.status="REJECTED"
     patch.error="随会话检查点回退取消"
     dao.putPatch(patch)
     discardedPendingCount++
    }
   }
   database.runInTransaction(Callable {
    val task=dao.task(taskId)?:error("会话已不存在")
    require(task.projectId==projectId){"会话不属于当前工作区"}
    require(task.state!="RUNNING"&&dao.liveItems(taskId)==0){"请等待当前会话结束后再回退"}
    val history=parseMessages(task.history);val events=dao.taskEvents(taskId)
    val point=dev.andcode.workbench.conversationBranchPoints(history,events).firstOrNull{it.event.id==eventId}
     ?:error("这条消息已不在当前上下文中，请重新选择节点")
    val index=events.indexOf(point.event)
    check(index>=0 && dao.deleteEventsFrom(taskId,index)==events.size-index){"历史记录已变化，请重新选择节点"}
    task.history=messagesJson(history.take(point.messageIndex));task.updated=System.currentTimeMillis()
    task.state=if(dao.hasPendingPatch(taskId))"WAITING_APPROVAL" else "COMPLETED"
    task.error="";task.windowTokens=null
    if(events.take(index).none{it.kind=="user"})task.prompt="新会话"
    // References are task-wide, not checkpoint-scoped. Do not re-inherit handles from turns removed by rewind.
    task.references="[]"
    dao.putTask(task);dao.saveComposer(projectId,taskId,point.prompt,"[]")
    RewindResult(task,point.prompt,undoneCount,discardedPendingCount,skippedConflicts.toList())
   })
  }
  if(revertFiles) workspaceLock.withLock { work() } else work()
 }
 suspend fun createConversationBranch(sourceId:String,history:List<Message>,events:List<Rows.Event>,draft:String=""):Rows.Task=withContext(io){database.runInTransaction(Callable {
  val source=dao.task(sourceId)?:error("源会话已不存在")
  require(source.state!="RUNNING"&&dao.liveItems(sourceId)==0){"请等待当前会话结束后再分支"}
  require(events.all{it.taskId==sourceId}){"分支记录不属于源会话"}
  val now=System.currentTimeMillis();val branchId=newId()
  val eventIds=events.associate{it.id to newId()}
  val branchHistory=history.map{message->message.copy(turnId=eventIds[message.turnId].orEmpty())}
  val branch=Rows.Task().apply{
   id=branchId;projectId=source.projectId;profileId=source.profileId;providerName=source.providerName;baseUrl=source.baseUrl;model=source.model;reasoningEffort=source.reasoningEffort;protocol=source.protocol
   prompt="分支 · "+source.prompt;references=source.references;state="COMPLETED";error="";this.history=messagesJson(branchHistory);windowTokens=null;created=now;updated=now
  }
  dao.putTask(branch)
  events.forEach{event->dao.putEvent(Rows.Event().apply{id=eventIds.getValue(event.id);taskId=branchId;kind=event.kind;title=if(kind==EventMedia.KIND)eventIds.getValue(event.title) else event.title;detail=event.detail;status=if(event.status in setOf("RUNNING","QUEUED"))"INTERRUPTED" else event.status;patchId=event.patchId;created=event.created;outputTokens=event.outputTokens;outputEstimated=event.outputEstimated;detailVersion=event.detailVersion})}
  dao.recordTask(source.projectId,branchId,source.profileId,source.model,now)
  if(draft.isNotBlank())dao.saveComposer(source.projectId,branchId,draft,"[]")
  insertEvent(branchId,"context","分支已创建","基于「${source.prompt.lineSequence().firstOrNull().orEmpty().take(100)}」创建；源会话保留。","COMPLETED","")
  branch to eventIds
 }).let { (branch, ids) ->
  runCatching { turnDurations.copyBranch(sourceId,branch.id,ids) }
  branch
 }}
 suspend fun profile(id:String)=withContext(io){dao.profile(id)}
 suspend fun profileKey(id:String):String=withContext(io){dao.profile(id)?.let{vault.decrypt(it.id,it.encryptedKey)}.orEmpty()}
 suspend fun config(id:String,model:String=""):ApiConfig=withContext(io){
  val p=dao.profile(id) ?: error("先选择 API 配置")
  val selected=model.ifBlank{p.model}
  require(selected.isNotBlank()){"请填写模型 ID"};ModelCatalog.normalize(listOf(selected))
  ApiConfig(p.id,p.name,p.baseUrl,selected,Protocol.valueOf(p.protocol),vault.decrypt(p.id,p.encryptedKey),reasoningEffort=p.reasoningEffort.ifBlank{"high"},identity=identities.resolve(p.id))
 }
 internal suspend fun importProfiles(choices:List<ProfileChoice>)=withContext(io){
  database.insertProfiles(choices,vault::encrypt)
 }
 suspend fun saveProfile(id:String?,name:String,url:String,model:String,protocol:Protocol,key:String,window:Int?,models:List<String> = listOf(model),effort:String="",identity:ApiIdentity?=id?.let(identities::load)) = withContext(io) {
  window?.let{ContextPolicy(windowTokens=it)}
  val allModels=ModelCatalog.normalize(listOf(model)+models);ReasoningEffort.validate(effort)
  val old=id?.let(dao::profile);val profileId=old?.id ?: UUID.randomUUID().toString()
  val validationKey=key.ifBlank { old?.let { vault.decrypt(it.id,it.encryptedKey) }.orEmpty() }
  val config=ApiConfig(profileId,name.trim(),url.trim(),model.trim(),protocol,validationKey)
  require(config.name.isNotBlank() && config.model.isNotBlank() && config.key.isNotBlank()) { "名称、模型和 API Key 均为必填项" }
  Urls.endpoint(config.baseUrl,config.protocol,config.model)
  require(config.key.none { it.isWhitespace() || it.code<33 || it.code>126 }) { "API Key 必须为可打印 ASCII 字符" }
  val row=Rows.Profile().apply { this.id=profileId;this.name=config.name;baseUrl=config.baseUrl;this.model=config.model;modelsJson=ModelCatalog.encode(allModels);reasoningEffort=effort;this.protocol=protocol.name;windowTokens=window;encryptedKey=vault.encrypt(profileId,config.key) }
  dao.putProfile(row);identities.save(profileId,identity);profileId
 }
 suspend fun deleteProfile(id:String)=withContext(io){database.runInTransaction{dao.clearProfile(id);dao.deleteProfile(id)};identities.save(id,null)}
 private val managed get()=File(context.filesDir,"workspaces")
 private fun writeRoot(id:String):File {val p=dao.project(id)?:error("项目不存在");DirectoryScope.requireSelected(p);return DirectoryScope.privateRoot(managed,p)}
 suspend fun homeProject():String=withContext(io){workspaceLock.withLock {
  dao.project(DirectoryScope.HOME_ID)?.let{home->
   val root=DirectoryScope.privateRoot(managed,home,allowMissing=true)
   check(root.isDirectory || root.mkdirs() || root.isDirectory){"无法创建主目录"}
   return@withLock home.id
  }
  val root=File(managed,"home/project");check(root.isDirectory || root.mkdirs()){"无法创建主目录"}
  dao.putProject(Rows.Project().apply{id=DirectoryScope.HOME_ID;name="主目录";rootPath=root.canonicalPath;copyStatus="应用内主目录";updated=System.currentTimeMillis()})
  DirectoryScope.HOME_ID
 }}
 internal suspend fun importHomeFile(library:DeviceLibrary,ref:DeviceRef):String =
  importWorkspaceFile(library,ref,homeProject(),EditScope.EMPTY)

 internal suspend fun importWorkspaceFile(library:DeviceLibrary,ref:DeviceRef,projectId:String,scope:EditScope):String =
  withContext(io){workspaceLock.withLock {
   val project=requireNotNull(dao.project(projectId)){"工作区不存在"}
   if(scope.workDir.isBlank()) DirectoryScope.requireSelected(project)
   val work=workspace(project,scopeOverride=scope)
   LocalTransfer.importPicked(work,library,ref)
  }}
 suspend fun deleteProject(id:String):Boolean=withContext(io){workspaceLock.withLock {
  require(id!=DirectoryScope.HOME_ID){"主目录不能删除"}
  val project=dao.project(id)?:error("工作区不存在")
  val root=DirectoryScope.privateRoot(managed,project,allowMissing=true)
  require(dao.projects().none{it.id!=id && (File(it.rootPath).canonicalFile.toPath().startsWith(root.toPath()) || root.toPath().startsWith(File(it.rootPath).canonicalFile.toPath()))}){"工作目录与其他工作区重叠"}
  val taskIds=dao.projectTasks(id).map{it.id}
  dao.deleteWorkspace(id)
  editScopes.clearProject(id,taskIds)
  if(!root.exists())return@withLock true
  // No FOLLOW_LINKS: deleting a cached symlink must never touch the phone source.
  runCatching {
   dev.andcode.core.RootfsArchive.removeTree(root)
   true
  }.getOrDefault(false)
 }}
 suspend fun browsingProject():String=homeProject()
 suspend fun renameProject(id:String,name:String)=withContext(io){val p=dao.project(id)?:return@withContext;p.name=name.trim().ifBlank { p.name };p.updated=System.currentTimeMillis();dao.putProject(p)}
 fun workspace(project:Rows.Project,taskId:String?=null,scopeOverride:EditScope?=null):Workspace {
  val scope=(scopeOverride ?: taskId?.let(editScopes::forTask) ?: EditScope.EMPTY).normalized()
  if(scope.workDir.isNotBlank()) {
   val external=File(scope.workDir)
   require(external.isDirectory && external.canRead()) { "会话工作目录不可用或无权限，请重新选择：${scope.workDir}" }
   return Workspace(external,null,scope)
  }
  val root=DirectoryScope.privateRoot(managed,project)
  return if(project.copyStatus.startsWith("按需读取 SAF")) dev.andcode.workbench.platform.ProjectTransfer(context).workspace(project.originUri.toUri(),root,scope)
  else Workspace(root,null,scope)
 }
 data class SentTurn(val task:Rows.Task,val initial:List<Message>,val userEventId:String,val userTextLength:Int)
 /** Enqueue the user message and consume exactly its draft under one commit. Content was sampled before this call. */
 suspend fun beginTurn(project:Rows.Project,existing:String?,config:ApiConfig,prompt:String,references:List<String>,media:List<String> = emptyList(),automaticPrompt:Boolean=false):SentTurn=withContext(io){database.runInTransaction(Callable {
  require(dao.project(project.id)!=null){"工作区已删除"}
  require(prompt.isNotBlank()){"消息不能为空"}
  val now=System.currentTimeMillis();val address=Urls.base(config.baseUrl,config.protocol).toString()
  val task=if(existing==null)Rows.Task().apply{id=newId();projectId=project.id;this.prompt=config.redact(prompt);this.references=references.distinct().joinToString("\n"){config.redact(it)};created=now}
   else requireNotNull(dao.task(existing)?.takeIf{it.projectId==project.id}){"会话已删除或已切换项目"}
  if(existing!=null && task.history=="[]" && task.prompt=="新会话"){task.prompt=config.redact(prompt);task.references=references.distinct().joinToString("\n"){config.redact(it)}}
  else if(existing!=null){
   val latestPhone=references.distinct().filter{DeviceRef.isDevice(it) && !ImageReference.media(it)}
   if(latestPhone.isNotEmpty()){
    val prev=task.references.lineSequence().map{it.trim()}.filter{DeviceRef.isDevice(it) && !ImageReference.media(it)}.toList()
    task.references=(latestPhone+prev).distinct().joinToString("\n"){config.redact(it)}
   }
  }
  val portable=existing!=null && (task.profileId!=config.id || task.protocol!=config.protocol.name || task.model!=config.model || task.baseUrl!=address || task.reasoningEffort.ifBlank{"high"}!=config.reasoningEffort.ifBlank{"high"})
  val history=if(existing==null)emptyList() else ConversationHistory.readyForTurn(parseMessages(task.history),portable)
  if(portable)insertEvent(task.id,"config","会话切换模型连接","${task.providerName} · ${task.model} · ${task.reasoningEffort.ifBlank{"high"}} → ${config.name} · ${config.model} · ${config.reasoningEffort.ifBlank{"high"}}；会话历史保留。","COMPLETED","")
  task.profileId=config.id;task.providerName=config.name;task.baseUrl=address;task.model=config.model;task.reasoningEffort=config.reasoningEffort;task.protocol=config.protocol.name
  task.state=TaskState.RUNNING.name;task.error="";task.updated=now
  dao.putTask(task);dao.recordTask(project.id,task.id,config.id,config.model,now)
  val body=config.redact(prompt)
  val files=if(media.isEmpty())references else references.filterNot(ImageReference::media)
  val labels=if(files.isEmpty())"" else dev.andcode.workbench.REFERENCE_HEADING+files.joinToString("\n"){config.redact(DeviceRef.label(it))}
  val userEventId=insertEvent(task.id,"user","消息",body+labels,"COMPLETED","")
  if(media.isNotEmpty()){
   require(media.size==references.distinct().count(ImageReference::media))
   insertEvent(task.id,EventMedia.KIND,userEventId,EventMedia(media,automaticPrompt).encode(),"COMPLETED","")
  }
  dao.purgeComposer(project.id,existing.orEmpty());SentTurn(task,history,userEventId,body.length)
 })}
 suspend fun saveCompaction(taskId:String,before:List<Message>,result:CompactionResult,automatic:Boolean):String=withContext(io) {
  val raw=messagesJson(result.messages)
  database.runInTransaction {
   val snapshot=Rows.ContextSnapshot().apply{id=newId();this.taskId=taskId;history=messagesJson(before);summary=result.summary;this.automatic=automatic;created=System.currentTimeMillis()}
   dao.putContextSnapshot(snapshot);check(dao.setTaskHistory(taskId,raw,System.currentTimeMillis())==1){"会话不存在"}
  }
  raw
 }
 internal suspend fun stopMainEvents(taskId:String)=withContext(io){dao.endMainEvents(taskId,TaskState.CANCELLED.name)}
 suspend fun state(taskId:String,state:TaskState,error:String="")=withContext(io){
  database.runInTransaction {
   dao.setTaskState(taskId,state.name,error.take(1200),System.currentTimeMillis())
   if(state in setOf(TaskState.CANCELLED,TaskState.FAILED,TaskState.INTERRUPTED))dao.endOpenEvents(taskId,state.name)
  }
 }
 suspend fun history(taskId:String,messages:List<Message>):String=withContext(io){
  val raw=messagesJson(messages)
  check(dao.setTaskHistory(taskId,raw,System.currentTimeMillis())==1){"会话不存在"}
  raw
 }
 suspend fun createEvent(taskId:String,kind:String,title:String,detail:String,status:String,patchId:String):String=withContext(io){database.runInTransaction(Callable {
  check(dao.taskExists(taskId)){"会话已删除"};insertEvent(taskId,kind,title,detail,status,patchId)
 })}
 internal suspend fun commitAddition(key:DraftKey,eventId:String,config:ApiConfig,prompt:String,draft:ComposerDraft,media:List<String>,history:List<Message>,checkActive:()->Unit)=withContext(io){
  val raw=messagesJson(redactedMessages(history,config))
  val labels=draft.files.filterNot(ImageReference::media)
  val text=config.redact(prompt+if(labels.isEmpty())"" else dev.andcode.workbench.REFERENCE_HEADING+labels.joinToString("\n"){DeviceRef.label(it)})
  database.runInTransaction {
   val task=requireNotNull(dao.task(key.thread)?.takeIf{it.projectId==key.project}){"原会话已删除"}
   val added=draft.files.filter{DeviceRef.isDevice(it) && !ImageReference.media(it)}
   if(added.isNotEmpty()){
    task.references=(added+task.references.lines().filter{DeviceRef.isDevice(it)&&!ImageReference.media(it)}).distinct().joinToString("\n"){config.redact(it)}
   }
   task.history=raw;task.updated=System.currentTimeMillis();dao.putTask(task)
   insertEvent(task.id,"user","消息",text,"COMPLETED","",eventId)
   if(media.isNotEmpty())insertEvent(task.id,EventMedia.KIND,eventId,EventMedia(media,draft.body.isBlank()).encode(),"COMPLETED","")
   dao.purgeComposer(key.project,key.thread)
   // A stop while Room is writing rolls the event, history and draft deletion back together.
   checkActive()
  }
 }
 private fun insertEvent(taskId:String,kind:String,title:String,detail:String,status:String,patchId:String,eventId:String=UUID.randomUUID().toString()):String {
  val event=Rows.Event().apply{id=eventId;this.taskId=taskId;this.kind=kind.take(60);this.title=title.take(240);this.detail=if(status=="RUNNING")replyTextPrefix(detail) else detail;this.status=status;this.patchId=patchId;created=System.currentTimeMillis()};dao.putEvent(event);return event.id
 }
 internal suspend fun finishCommand(taskId:String,id:String,detail:String,state:String,media:EventMedia?)=withContext(io){
  database.runInTransaction {
   val event=requireNotNull(dao.event(id))
   check(event.taskId==taskId && event.kind=="command_job" && event.status=="RUNNING")
   dao.finishEvent(id,detail,state)
   if(media!=null)insertEvent(taskId,EventMedia.KIND,id,media.encode(),"COMPLETED","")
  }
 }
 internal suspend fun attachEventMedia(taskId:String,eventId:String,media:EventMedia)=withContext(io){
  database.runInTransaction {
   check(dao.taskExists(taskId)){"会话已删除"}
   insertEvent(taskId,EventMedia.KIND,eventId,media.encode(),"COMPLETED","")
  }
 }
 internal suspend fun checkpointEvent(taskId:String,id:String,detail:String)=withContext(io){dao.checkpointEvent(taskId,id,replyTextPrefix(detail))}
 suspend fun updateEvent(id:String,detail:String,status:String,usage:StepUsage?=null)=withContext(io){
  if(usage?.tokens!=null && status !in setOf("RUNNING","QUEUED"))
   dao.finishReply(id,detail,status,"assistant",requireNotNull(usage.tokens),usage.estimated)
  else dao.finishEvent(id,if(status=="RUNNING")replyTextPrefix(detail) else detail,status)
 }
 suspend fun finishToolPreface(id:String,detail:String,usage:StepUsage?=null)=withContext(io){
  if(usage?.tokens!=null)dao.finishReply(id,detail,"COMPLETED","assistant_step",requireNotNull(usage.tokens),usage.estimated)
  else dao.finishToolPreface(id,detail)
 }
 suspend fun saveDraft(taskId:String,projectId:String,draft:PatchDraft)=saveDrafts(taskId,projectId,listOf(draft))
 suspend fun saveDrafts(taskId:String,projectId:String,drafts:List<PatchDraft>)=withContext(io){workspaceLock.withLock{pending.propose(taskId,projectId,drafts)}}
 suspend fun revisePending(taskId:String,projectId:String,id:String,draft:PatchDraft)=withContext(io){workspaceLock.withLock{pending.revise(taskId,projectId,id,draft)}}
 suspend fun candidate(projectId:String,taskId:String,patches:List<PatchDraft>,forbidden:List<String>,externalRunner:Boolean=false):CandidateSnapshot {
  // Dispatcher cancellation can discard the result after the ZIP has been closed.
  var built:CandidateSnapshot?=null
  try {
   return withContext(io){workspaceLock.withLock{
    pending.candidate(projectId,taskId,patches,forbidden,externalRunner=externalRunner).also { built=it }
   }}
  } catch(error:Throwable) { built?.close();throw error }
 }
 suspend fun saveCommandOutput(projectId:String,taskId:String,relativePath:String,expectedBytes:Long,expectedSha256:String,read:suspend(java.io.OutputStream)->Unit)=withContext(io){
  require(CommandRequest.validRelativePath(relativePath)){"输出路径无效：$relativePath"}
  require(expectedBytes in 0L..128L*1024*1024){"输出文件超过 128 MiB 上限：$relativePath"}
  require(expectedSha256.matches(Regex("[a-f0-9]{64}"))){"输出校验摘要无效：$relativePath"}
  val temp=File.createTempFile("cmd-output-",".tmp",context.cacheDir)
  try {
   val digest=java.security.MessageDigest.getInstance("SHA-256")
   var written=0L
   temp.outputStream().buffered(65536).use { raw ->
    val verified=object:java.io.OutputStream() {
     override fun write(b:Int){
      written++
      require(written<=128L*1024*1024){"输出文件超过 128 MiB 上限：$relativePath"}
      digest.update(b.toByte());raw.write(b)
     }
     override fun write(b:ByteArray,off:Int,len:Int){
      if(len<=0)return
      written+=len
      require(written<=128L*1024*1024){"输出文件超过 128 MiB 上限：$relativePath"}
      digest.update(b,off,len);raw.write(b,off,len)
     }
     override fun flush()=raw.flush()
    }
    read(verified);verified.flush()
   }
   val actualSha=digest.digest().joinToString(""){"%02x".format(it)}
   require(written==expectedBytes && actualSha==expectedSha256){"输出文件完整性校验失败：$relativePath"}
   workspaceLock.withLock {
    val project=dao.project(projectId)?:error("工作区已删除")
    val scope=editScopes.load(project.id,taskId)
    if(scope.workDir.isNotBlank())require(dev.andcode.workbench.platform.PhoneStorage(context).editGranted()){"无存储写入权限，无法写回产物：$relativePath"}
    val w=workspace(project,taskId)
    temp.inputStream().use { input -> w.copyFrom(relativePath,input) }
   }
  } finally { temp.delete() }
 }
 suspend fun applyPatch(id:String):String=withContext(io){workspaceLock.withLock{recordPatchError(id){workflow.apply(id).also{dao.finishPatchEvents(id,"变更已应用 · ${dao.patch(id)?.path.orEmpty()}","已写入工作副本")}}}}
 internal suspend fun applyBatch(taskId:String,projectId:String,drafts:List<PatchDraft>,checkActive:()->Unit)=withContext(io){
  workspaceLock.withLock {
   workflow.applyBatch(drafts,checkActive){pending.propose(taskId,projectId,drafts)}
  }
 }
 suspend fun rejectPatch(id:String)=withContext(io){workspaceLock.withLock{workflow.reject(id)}}
 suspend fun undoPatch(id:String):String=withContext(io){workspaceLock.withLock{recordPatchError(id){workflow.undo(id)}}}
 private fun <T> recordPatchError(id:String,block:()->T):T=try{block()}catch(e:Exception){runCatching{dao.patch(id)?.let{it.error=e.message?:"补丁处理失败";dao.putPatch(it)}};throw e}
 suspend fun saveFile(project:Rows.Project,path:String,content:String,baseline:String?,
  taskId:String?,openedRoot:String)=withContext(io){workspaceLock.withLock {
  val scope=editScopes.load(project.id,taskId)
  val external=scope.workDir.isNotBlank()
  require(!File(path).isAbsolute && (external || DirectoryScope.selected(project))){"请在当前工作目录内选择文件"}
  require(scope.workDir.ifBlank { project.rootPath }==openedRoot){"工作目录已切换，请重新打开文件"}
  if(external)require(dev.andcode.workbench.platform.PhoneStorage(context).editGranted()){"无存储写入权限，请重新授权"}
  val w=workspace(project,scopeOverride=EditScope(workDir=scope.workDir))
  require(w.root.canonicalPath==openedRoot){"原工作目录已改变，请重新打开文件"}
  require(w.snapshot(path)==baseline){"文件在编辑期间发生变化；请重新打开后再保存"}
  w.write(path,content)
  check(w.snapshot(path)==content){"保存后文件核对失败，请检查存储状态"}
 }}
 suspend fun testConfig(id:String?,name:String,url:String,model:String,protocol:Protocol,key:String,effort:String="",identity:ApiIdentity?=id?.let(identities::load)):ApiConfig=withContext(io){
  val saved=id?.let{dao.profile(it)}
  val secret=key.ifBlank{saved?.let{vault.decrypt(it.id,it.encryptedKey)}.orEmpty()}
  require(secret.isNotBlank()){ "请填写 API Key" }
  ApiConfig(id?:UUID.randomUUID().toString(),name.ifBlank{"测试配置"},url.trim(),model.trim(),protocol,secret,reasoningEffort=effort,identity=identity?:identities.resolve(null))
 }
 suspend fun importProject(uri:android.net.Uri,allowEmpty:Boolean=false):String=withContext(io){workspaceLock.withLock {
  val transfer=dev.andcode.workbench.platform.ProjectTransfer(context);val name=transfer.validateTree(uri)
  dao.projects().firstOrNull{it.originUri==uri.toString()}?.let{return@withLock it.id}
  val root=File(context.filesDir,"workspaces/${UUID.randomUUID()}/project");require(root.mkdirs()){"无法创建私有工作副本"}
  val project=Rows.Project().apply{id=UUID.randomUUID().toString();this.name=name;rootPath=root.canonicalPath;originUri=uri.toString();copyStatus="按需读取 SAF · 修改保存在应用私有副本";updated=System.currentTimeMillis()}
  try{dao.putProject(project);project.id}catch(e:Exception){root.parentFile?.deleteRecursively();throw e}
 }}
 suspend fun retryEmptyImport(projectId:String,replacementUri:android.net.Uri?=null,bindDirectory:Boolean=false)=withContext(io){workspaceLock.withLock{
  val project=dao.project(projectId)?:error("项目不存在")
  val sourceUri=replacementUri?.toString()?:project.originUri
  require(dao.projectTasks(projectId).none{it.state==TaskState.RUNNING.name}){"请先停止正在运行的任务"}
  require(sourceUri.isNotBlank()){"这是新建项目，请通过首页‘导入源码目录’选择源码"}
  if(bindDirectory)require(!DirectoryScope.selected(project)&&replacementUri!=null){"工作目录已经指定，请重新打开项目"}
  val root=DirectoryScope.privateRoot(managed,project)
  require(root.listFiles()?.isEmpty()==true){"项目已有本地修改，不能直接更换目录"}
  val transfer=dev.andcode.workbench.platform.ProjectTransfer(context)
  val name=transfer.validateTree(sourceUri.toUri())
  project.rootPath=root.canonicalPath;project.originUri=sourceUri
  if(replacementUri!=null)project.name=name
  project.copyStatus="按需读取 SAF · 修改保存在应用私有副本";project.updated=System.currentTimeMillis();dao.putProject(project)
 }}
 suspend fun exportProject(projectId:String,destination:android.net.Uri)=withContext(io){
  val p=dao.project(projectId)?:error("项目不存在")
  dev.andcode.workbench.platform.ProjectTransfer(context).exportZip(workspace(p),destination)
 }
 suspend fun createProject(name:String):String=withContext(io){
  require(name.isNotBlank()&&name.length<=80);val root=File(context.filesDir,"workspaces/${UUID.randomUUID()}/project");require(root.mkdirs());val p=Rows.Project().apply{id=UUID.randomUUID().toString();this.name=name.trim();rootPath=root.canonicalPath;copyStatus="应用私有工作副本";updated=System.currentTimeMillis()};dao.putProject(p);p.id
 }
 suspend fun recoverPatches(onFailure: (Rows.Patch, Throwable) -> Unit = { _, _ -> }): Int =
  withContext(io) { workspaceLock.withLock { workflow.recover(onFailure) } }
 suspend fun interruptPrevious(onRecoveryFailure: (Rows.Patch, Throwable) -> Unit = { _, _ -> })=withContext(io){workspaceLock.withLock {
  dao.interruptTasks();dao.interruptEvents()
  workflow.recover(onRecoveryFailure)
 }}
}
