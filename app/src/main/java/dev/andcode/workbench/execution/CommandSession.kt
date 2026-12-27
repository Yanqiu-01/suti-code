package dev.andcode.workbench

import dev.andcode.core.*
import dev.andcode.workbench.data.*
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** The selected endpoint and approval refusal belong to exactly one turn. */
internal class CommandSession(
  private val repo: Repository,
  private val runnerSettings: RunnerSettings,
  private val runtime: TaskRuntime,
  private val localEnvironment: LocalEnvironmentManager,
  private val photos: PhotoAttachments,
) {
  fun environmentNote() =
    if (runnerSettings.localMode && localEnvironment.available)
      "[命令执行环境：这台手机的应用内 Ubuntu ARM64；Shell、Python 3、venv/pip 和 Git 为基础工具。其他工具先用 command -v 检查，缺少时请求用户安装，不假定存在 Node.js、npm 或 C/C++ 工具链。" +
        (if (localEnvironment.state.value.goReady) " Go 工具链已准备，可用 go version 检查版本。"
        else " Go 未登记安装，可在编程环境设置按需添加。") +
        (if (localEnvironment.state.value.androidReady)
          " Android SDK=/opt/android-sdk，已准备 API35、Build Tools36.1.0、OpenJDK21/17 和 ARM64/QEMU aapt2。JAVA_HOME 默认 /usr/lib/jvm/java-21-openjdk-arm64；需 JDK17 时在同一命令显式设置。Gradle 使用项目自己的 ./gradlew，共享依赖缓存；可用 sdkmanager 添加其他 API。"
        else " Android SDK/JDK 未登记准备，请用户在编程环境设置安装 Android 工具后再构建 Android。") +
        " 每次命令在新候选副本执行，不把上次命令生成的文件当作仍然存在；需要的生成、构建、测试放在同一命令中。用户要求生成或交付 APK、ZIP、文档或二进制文件时，run_command 必须传入 save_outputs 相对路径列表，成功后直接写回当前工作目录，不让用户手动搬运。]"
    else if (runnerSettings.localMode)
      "[${localEnvironment.unavailableReason}。]"
    else ""

  fun forTurn(
    projectId: String,
    taskId: String,
    api: ApiConfig,
    manualApproval: Boolean,
    leaseId: String = "",
    taskLabel: String = "",
  ): CodingRuntime {
    val local = runnerSettings.localMode
    val runner = if (local) null else runnerSettings.config()
    val endpoint = if (local) LocalEnvironmentSpec.LOCAL_ENDPOINT else requireNotNull(runner).url
    var refused = false
    return object : CodingRuntime {
      override suspend fun run(
        request: CommandRequest,
        patches: List<PatchDraft>,
        output: suspend (String) -> Unit,
      ): String {
        check(!refused) { "本轮命令权限已拒绝，等待用户下一轮明确授权" }
        val secrets = listOf(api.key) + listOfNotNull(runner?.token)
        require(
          secrets
            .filter { it.length >= 8 }
            .none { request.command.contains(it) || request.directory.contains(it) }
        ) {
          "命令涉及密钥，已拒绝"
        }
        repo.candidate(projectId, taskId, patches, secrets, externalRunner = !local).use { snapshot ->
        val approval =
          CommandApproval(
            request.id,
            request.command,
            request.directory,
            snapshot.files,
            snapshot.bytes,
            patches.size,
            endpoint,
            snapshot.digest,
            taskId = taskId,
            taskLabel = taskLabel,
            saveOutputs = request.saveOutputs,
          )
        val approved =
          if (leaseId.isBlank()) runtime.authorize(manualApproval, approval)
          else runtime.authorize(leaseId, manualApproval, approval)
        if (!approved) {
          refused = true
          return buildJsonObject {
              put("state", "DENIED")
              put("message", "用户拒绝了本次命令；本轮不得再提交命令")
              put("job_id", request.id)
            }
            .toString()
        }
        currentCoroutineContext().ensureActive()
        withContext(Dispatchers.IO) { runnerSettings.rememberJob(request.id, endpoint) }
        val metadata =
          buildJsonObject {
              put("job_id", request.id)
              put("endpoint", endpoint)
              put("snapshot_sha256", snapshot.digest)
              put("command", request.command)
              put("directory", request.directory)
              put("parent_event_id", request.parentEventId)
            }
            .toString()
        val event =
          repo.createEvent(
            taskId,
            "command_job",
            if (local) "手机本地命令" else "运行端命令",
            api.redact(metadata),
            "RUNNING",
            request.parentEventId,
          )
        runtime.phase(leaseId.ifBlank { null }, if (local) "正在手机上执行命令" else "正在执行命令")
        fun clean(text: String) = api.redact(runner?.redact(text) ?: text)
        try {
          val remote = runner?.let { RunnerClient(it) }
          val result =
            if (remote == null)
              localEnvironment.withRunner(request.id) { internal, client ->
                client.execute(request, snapshot) { text -> output(clean(internal.redact(text))) }
              }
            else remote.execute(request, snapshot) { text -> output(clean(text)) }
          val readArtifact: suspend (String, java.io.OutputStream) -> Unit = { path, out ->
            if (remote != null) remote.downloadArtifact(request.id, path, out)
            else {
              val source = requireNotNull(localEnvironment.artifactFile(request.id, path))
              Files.newInputStream(source.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS).use {
                it.copyTo(out, 65536)
              }
            }
          }
          val detail = saveCommandResult(
            repo,
            photos,
            taskId,
            event,
            request.id,
            clean(metadata),
            clean(result),
            saveOutputs = request.saveOutputs,
            writeOutput = { relPath, expectedBytes, expectedSha, reader ->
              repo.saveCommandOutput(projectId, taskId, relPath, expectedBytes, expectedSha, reader)
            },
            read = readArtifact,
          )
          if (runnerSettings.autoSaveArtifacts) {
            try {
              ArtifactExport.autoSaveCommandArtifacts(
                runnerSettings.context,
                detail,
                request.saveOutputs,
                readArtifact,
              )
            } catch (e: CancellationException) {
              throw e
            } catch (_: Exception) {
              // Keep an already recorded command result even if optional export fails.
            }
          }
          return detail
        } catch (e: CancellationException) {
          withContext(NonCancellable) {
            repo.updateEvent(event, clean(metadata) + "\n任务已中断；可在设置检查同一命令 ID。", "INTERRUPTED")
          }
          throw e
        } catch (e: Exception) {
          repo.updateEvent(
            event,
            clean(metadata) + "\n" + clean(e.message.orEmpty()),
            "INTERRUPTED",
          )
          throw e
        } finally {
          runtime.phase(leaseId.ifBlank { null }, "运行中")
        }
        } // snapshot.use also releases the archive on denial and cancellation
      }
    }
  }
}
