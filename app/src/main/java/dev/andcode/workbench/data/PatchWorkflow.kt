package dev.andcode.workbench.data

import dev.andcode.core.*
import java.io.File

/** Journal writes must commit before changing workspace bytes. Caller serializes workspace mutations. */
interface PatchStorage {
 fun patch(id:String):Rows.Patch?
 fun projectRoot(projectId:String):File
 fun workspace(projectId:String):Workspace=Workspace(projectRoot(projectId))
 fun workspaceForPatch(patch:Rows.Patch):Workspace=workspace(patch.projectId)
 fun save(patch:Rows.Patch)
 fun unfinished():List<Rows.Patch>
 fun transaction(block:()->Unit) { error("当前存储不支持批量提交") }
 fun state(p:Rows.Patch,status:String,error:String,hash:String) {
  p.status=status;p.error=error;p.journalHash=hash;save(p)
 }
}
class PatchWorkflow(private val storage:PatchStorage) {
 // These markers cannot collide with SHA-256 journal hashes from single-file changes.
 private companion object {
  const val READY="batch:ready"
  const val WRITING="batch:writing"
 }

 /** Stage and commit are short Room transactions. No database lock is held during writes.
  * Until the final commit, every touched path can be restored by recover() after a restart. */
 internal fun applyBatch(drafts:List<PatchDraft>,checkActive:()->Unit,stage:()->Unit) {
  require(drafts.isNotEmpty() && drafts.map { it.path }.distinct().size==drafts.size)
  checkActive()
  storage.transaction {
   // PendingPatchWorkflow checks every original, permission, and prior pending proposal first.
   stage()
   for(d in drafts) {
    val p=requireNotNull(storage.patch(d.id))
    check(p.status=="PENDING" && p.path==d.path && p.baseHash==d.baseHash && p.before==d.before && p.after==d.after)
    storage.state(p,"APPLYING","",READY)
   }
   checkActive()
  }
  try {
   var written = 0
   for(d in drafts) {
    checkActive()
    val p=requireNotNull(storage.patch(d.id))
    check(p.status=="APPLYING" && p.journalHash==READY)
    val w=storage.workspaceForPatch(p)
    val content=Patches.checkApply(w,d)
    storage.state(p,"APPLYING","",WRITING)
    w.write(d.path,content)
    check(w.snapshot(d.path)==content){"${d.path} 写入后核对失败"}
    fileProgress.get()?.invoke("写入 ${++written}/${drafts.size}")
   }
   checkActive()
   storage.transaction {
    for(d in drafts) {
     val p=requireNotNull(storage.patch(d.id))
     check(p.status=="APPLYING" && p.journalHash==WRITING)
     storage.state(p,"APPLIED","",sha(d.after))
    }
    checkActive()
   }
  } catch (failure:Exception) {
   // Synchronous cleanup under the same workspace lock, including when the job was cancelled.
   val unresolved=mutableListOf<String>()
   for(d in drafts.asReversed()) {
    try { restoreBatchFile(requireNotNull(storage.patch(d.id))) }
    catch (e:Exception) { failure.addSuppressed(e);unresolved+=d.path }
   }
   if(unresolved.isNotEmpty())throw IllegalStateException("批量写入失败，以下文件需要检查：${unresolved.joinToString()}；${failure.message.orEmpty()}",failure)
   throw failure
  }
 }

 private fun restoreBatchFile(p:Rows.Patch) {
  check(p.status=="APPLYING" && p.journalHash in setOf(READY,WRITING))
  if(p.journalHash==WRITING) {
   val w=storage.workspaceForPatch(p)
   val current=w.snapshot(p.path)
   if(current==p.after) {
    if(p.before==null)w.delete(p.path) else w.write(p.path,requireNotNull(p.before))
    check(w.snapshot(p.path)==p.before){"${p.path} 恢复后核对失败"}
    storage.state(p,"UNDONE","本批未完成，已恢复原文件",p.baseHash)
    return
   }
   if(current!=p.before)throw PatchConflict("${p.path} 已被其他操作修改，未覆盖现有内容")
  }
  storage.state(p,"REJECTED","本批未完成，未保留写入","")
 }

 fun apply(id:String):String {
  val p=storage.patch(id)?:error("补丁不存在")
  require(p.status=="PENDING") { "补丁已审查或撤销" }
  val w=storage.workspaceForPatch(p)
  val content=Patches.checkApply(w,PatchDraft(p.id,p.path,p.before,p.after,p.baseHash))
  p.status="APPLYING";p.error="";p.journalHash=sha(content);storage.save(p)
  // If a write or final journal commit fails, leave APPLYING for deterministic recovery.
  w.write(p.path,content)
  require(w.snapshot(p.path)==content) { "写入后核对失败" }
  p.status="APPLIED";storage.save(p)
  return p.journalHash
 }
 fun reject(id:String) {
  val p=storage.patch(id)?:error("补丁不存在");require(p.status=="PENDING") { "补丁已处理" }
  p.status="REJECTED";p.error="用户拒绝";storage.save(p)
 }
 fun undo(id:String):String {
  val p=storage.patch(id)?:error("补丁不存在");require(p.status=="APPLIED") { "只有已应用的补丁可以撤销" }
  val w=storage.workspaceForPatch(p)
  val reverted=Patches.undoText(w,PatchDraft(p.id,p.path,p.before,p.after,p.baseHash))
  p.undoContent=reverted;p.journalHash=sha(reverted);p.status="UNDOING";p.error="";storage.save(p)
  if(reverted==null)w.delete(p.path) else w.write(p.path,reverted)
  require(sha(w.snapshot(p.path))==p.journalHash) { "撤销后核对失败" }
  p.status="UNDONE";storage.save(p)
  return "已撤销 ${p.path} 的 AI 修改，保留了不冲突的手动编辑。"
 }
 fun recover(onFailure: (Rows.Patch, Throwable) -> Unit = { _, _ -> }): Int {
  var failed = 0
  storage.unfinished().forEach { p ->
   try {
    if(p.status=="APPLYING" && p.journalHash in setOf(READY,WRITING)) {
     restoreBatchFile(p)
     return@forEach
    }
    val current=storage.workspaceForPatch(p).snapshot(p.path)
    if(p.status=="APPLYING") {
     p.status=if(sha(current)==sha(p.after))"APPLIED" else "PENDING"
     p.error=if(p.status=="APPLIED")"已恢复完成的应用记录" else "应用被中断；再次应用将重新检查文件基线"
    } else if(p.status=="UNDOING") {
     p.status=if(sha(current)==p.journalHash)"UNDONE" else "APPLIED"
     p.error=if(p.status=="UNDONE")"已恢复完成的撤销记录" else "撤销被中断；已保留当前文件，可重新审查后撤销"
    }
    storage.save(p)
   } catch (e: Exception) {
    failed++
    val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
    p.error = "补丁恢复失败：$detail；请检查工作区后重试恢复"
    runCatching { storage.save(p) }
    onFailure(p, e)
   }
  }
  return failed
 }
}
