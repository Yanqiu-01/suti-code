package dev.andcode.workbench

import dev.andcode.core.*
import dev.andcode.workbench.data.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal data class WorkspaceDiagnosis(
  val summary: String,
  val json: String,
  val system: String = Agent.SYSTEM,
)

internal suspend fun Repository.describeWorkspace(
  project: Rows.Project,
  bound: Boolean,
  deviceReadAccess: Boolean = true,
  editScope: EditScope = EditScope.EMPTY,
) =
  if (!bound && editScope.workDir.isBlank()) {
    val meta = Agent.readOnlyMetadata(editScope)
    WorkspaceDiagnosis(
      if (editScope.hasAny) "已配置会话可编辑路径" else "未指定工作目录",
      meta,
      Agent.systemFor(meta, false),
    )
  } else
    withContext(Dispatchers.IO) {
      try {
        // Opening or refreshing a conversation must not enumerate project files. The file browser
        // performs the listing only after the user opens it; the model scans only after a tool
        // call.
        workspace(project, scopeOverride = editScope)
        val context =
          WorkspaceContext(
            project.name,
            project.copyStatus,
            project.originUri.isNotBlank(),
            project.id,
            deviceReadAccess,
            editScope,
          )
        val metadata = context.promptMetadata()
        WorkspaceDiagnosis("文件列表在打开文件页时读取", metadata, Agent.systemFor(metadata))
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        WorkspaceDiagnosis(
          "工作副本不可用：${e.message}",
          buildJsonObject {
              put("project_name", project.name)
              put("status", "ERROR")
              put("error", e.message ?: "读取失败")
            }
            .toString(),
        )
      }
    }

internal fun WorkbenchUi.modelFor(
  project: Rows.Project,
  task: Rows.Task?,
  sameThread: Boolean,
): Pair<String, String> {
  val profileId =
    listOfNotNull(
        this.profileId.takeIf { sameThread },
        task?.profileId,
        this.profileId,
        project.profileId,
      )
      .firstOrNull { pid -> this.hasTarget(pid) }
      .orEmpty()
  val routeGroup = this.routeGroupFor(profileId)
  if (routeGroup != null) {
    val primaryModel = routeGroup.enabledTargets.firstOrNull()?.model.orEmpty()
    return profileId to primaryModel
  }
  val profile = this.profiles.find { it.id == profileId }
  val available = profile?.let { ModelCatalog.decode(it.modelsJson, it.model) }.orEmpty()
  val priorModel = task?.model?.takeIf { task.profileId == profile?.id }
  val selectedModel =
    listOfNotNull(
        this.modelId.takeIf { sameThread && this.profileId == profileId },
        priorModel,
        project.selectedModel.takeIf { project.profileId == profileId },
        profile?.model,
      )
      .firstOrNull { it.isNotBlank() && (it in available || it == priorModel) }
      .orEmpty()
  return profileId to selectedModel
}
