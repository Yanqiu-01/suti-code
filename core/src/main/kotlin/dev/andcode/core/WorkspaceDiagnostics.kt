package dev.andcode.core

import kotlinx.serialization.json.*
import java.io.IOException

/** Counts distinguish a genuinely empty directory from filtering and incomplete enumeration. */
data class WorkspaceTraversal(
 val rootState:String,val visitedDirectories:Int,val examinedEntries:Int,val visibleFiles:Int,
 val skippedCredentials:Int,val skippedGenerated:Int,val skippedLinks:Int,
 val issues:List<String>,val issueCount:Int,val stopped:Boolean
) {
 val complete:Boolean get()=rootState=="READABLE" && issueCount==0 && !stopped
 val state:String get()=when {
  rootState!="READABLE"->rootState
  issueCount>0->"PARTIAL"
  stopped->"LIMIT_REACHED"
  visibleFiles>0->"READY"
  examinedEntries==0->"EMPTY"
  else->"NO_VISIBLE_FILES"
 }
 fun json():JsonObject=buildJsonObject {
  put("state",state);put("scan_complete",complete);put("visited_directories",visitedDirectories)
  put("examined_entries",examinedEntries);put("visible_files_seen",visibleFiles)
  put("skipped_credentials",skippedCredentials);put("skipped_generated",skippedGenerated);put("skipped_symlinks",skippedLinks)
  put("issue_count",issueCount);put("issues",JsonArray(issues.map(::JsonPrimitive)))
 }
 fun requireReadable() {
  if(rootState!="READABLE")throw IOException("工作区无法枚举（$rootState）：${issues.joinToString("；")}；不能将此结果解释为目录为空")
 }
 fun description():String=when(state) {
  "EMPTY"->"已成功枚举：当前枚举目录确实没有目录项。"
  "NO_VISIBLE_FILES"->"目录可读，但没有可见的普通文件；请查看排除数量及子目录情况。"
  "PARTIAL"->"枚举不完整（$issueCount 处）：${issues.take(3).joinToString("；")}"
  "LIMIT_REACHED"->"已达到本页结果上限，可按 next_offset 继续。"
  "READY"->"工作副本可读，已发现 $visibleFiles 个普通文件。"
  else->"工作副本不可枚举：${issues.joinToString("；")}"
 }
}

data class WorkspaceListing(val paths:List<String>,val traversal:WorkspaceTraversal,val offset:Int,val hasMore:Boolean,val directory:String=".",val pattern:String?=null) {
 fun json():JsonObject=buildJsonObject {
  put("status",if(pattern!=null && paths.isEmpty() && traversal.rootState=="READABLE" && traversal.issueCount==0 && traversal.visibleFiles>0)"NO_MATCH" else traversal.state)
  put("directory",directory);pattern?.let{put("pattern",it)}
  put("paths",JsonArray(paths.map(::JsonPrimitive)));put("returned_count",paths.size);put("offset",offset)
  put("has_more",hasMore);if(hasMore)put("next_offset",offset+paths.size)
  put("scan",traversal.json());put("detail",traversal.description())
 }
 fun toolText():String {
  val text=json().toString()
  return if(traversal.rootState!="READABLE")"工具失败：$text" else text
 }
}

data class WorkspaceContext(
 val projectName:String="",
 val copyStatus:String="",
 val imported:Boolean=false,
 val projectId:String="",
 val deviceReadAccess:Boolean=true,
 val editScope:EditScope=EditScope.EMPTY,
) {
 fun promptMetadata():String=buildJsonObject {
  val stableCopyStatus=if(copyStatus.contains("导入中") || Regex("""\d+%""").containsMatchIn(copyStatus)) "导入中" else copyStatus
  put("project_name",projectName.wholePrefix(80));put("project_id",projectId.wholePrefix(80));put("copy_status",stableCopyStatus.wholePrefix(200));put("imported_project",imported)
  put("device_read_access",deviceReadAccess);put("device_storage_root","/storage/emulated/0")
  if(editScope.hasAny){
   put("write_allowed",true)
   for((k,v) in editScope.toMetadataJson()) put(k,v)
  }
  put("scope",when {
   editScope.workDir.isNotBlank() -> "当前会话已将手机目录 ${editScope.workDir} 设为工作目录（原地可读写）；其余已授权文件夹或文件见 session_env / editable_directories / editable_files，可直接通过 propose_patch / propose_patches 原地修改。"
   editScope.hasAny -> "当前会话已通过环境变量授权可编辑手机路径（见 session_env / editable_directories / editable_files），可直接通过 propose_patch / propose_patches 原地修改这些真实路径；其余设备路径默认只读。"
   deviceReadAccess -> "当前选中的项目私有工作副本（文件按需读取）；默认具备全机只读权限，可直接读取、浏览或搜索 /storage/emulated/0、/sdcard 等绝对路径及 ZIP/JAR/APK 归档"
   else -> "当前选中的项目私有工作副本（文件按需读取）；手机全机只读需在应用内授予「所有文件访问权限」"
  })
 }.toString()
}
