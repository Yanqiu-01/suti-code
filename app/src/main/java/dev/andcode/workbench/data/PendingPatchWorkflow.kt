package dev.andcode.workbench.data

import dev.andcode.core.*
import java.io.File
import android.net.Uri

/** Production pending-patch rules, with the database transaction supplied by the host. */
internal interface PendingPatchStorage {
 fun transaction(block:()->Unit)
 fun root(projectId:String):File
 fun workspace(projectId:String):Workspace=Workspace(root(projectId))
 fun workspaceForTask(projectId:String,taskId:String):Workspace=workspace(projectId)
 fun hasThread(projectId:String,taskId:String):Boolean
 fun pendingCount():Int
 fun pending(taskId:String):List<Rows.Patch>
 fun patch(id:String):Rows.Patch?
 fun save(row:Rows.Patch)
}
internal class PendingPatchWorkflow(private val storage:PendingPatchStorage) {
 fun propose(taskId:String,projectId:String,drafts:List<PatchDraft>)=storage.transaction {
  val w=storage.workspaceForTask(projectId,taskId);check(storage.hasThread(projectId,taskId)){"会话已删除"}
  require(drafts.isNotEmpty() && drafts.size<=12 && drafts.map{it.path}.distinct().size==drafts.size && drafts.map{it.id}.distinct().size==drafts.size && drafts.none{storage.patch(it.id)!=null} && storage.pendingCount()+drafts.size<=12){"补丁批次冲突或超过 12 个待审批上限"}
  val existing=storage.pending(taskId);require(drafts.none{d->existing.any{it.path==d.path}}){"同路径已有待审批补丁，请修订原提案"}
  drafts.forEach{d->require(d.id.isNotBlank() && d.id.length<=128 && !DeviceRef.isDevice(d.path) && d.after.toByteArray().size<=Workspace.EDITABLE_BYTES && '\u0000' !in d.after);require(sha(d.before)==d.baseHash && sha(w.snapshot(d.path))==d.baseHash){"补丁基线已变化"}}
  drafts.forEach{d->storage.save(Rows.Patch().apply{id=d.id;this.projectId=projectId;this.taskId=taskId;path=d.path;before=d.before;after=d.after;baseHash=d.baseHash;status="PENDING";created=System.currentTimeMillis()})}
 }
 fun revise(taskId:String,projectId:String,id:String,draft:PatchDraft)=storage.transaction {
  val row=storage.patch(id)?:error("补丁不存在")
  require(draft.id==id && row.taskId==taskId && row.projectId==projectId && row.status=="PENDING" && row.path==draft.path && row.baseHash==draft.baseHash && row.before==draft.before){"只能修订本会话仍待审批的相同补丁"}
  require(draft.after.toByteArray().size<=Workspace.EDITABLE_BYTES && '\u0000' !in draft.after)
  require(sha(storage.workspaceForTask(projectId,taskId).snapshot(row.path))==row.baseHash){"工作副本基线已变化"}
  row.after=draft.after;row.error="";storage.save(row)
 }
 suspend fun candidate(projectId:String,taskId:String,patches:List<PatchDraft>,forbidden:List<String>,externalRunner:Boolean=false):CandidateSnapshot {
  require(storage.hasThread(projectId,taskId)){"会话与项目不匹配"}
  val current=storage.pending(taskId).associateBy{it.id}
  require(patches.map{it.id}.toSet()==current.keys && patches.all{p->current[p.id]?.let{it.projectId==projectId && it.path==p.path && it.after==p.after && it.before==p.before && it.baseHash==p.baseHash}==true}){"待审批内容已改变，请刷新后重新检查"}
  return CandidateArchive.create(storage.workspaceForTask(projectId,taskId),patches,forbidden,externalRunner=externalRunner)
 }
}
