package dev.andcode.workbench

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.provider.Settings
import android.view.WindowManager
import dev.andcode.core.TaskState
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

internal data class TaskOverlayCompletion(
  val runId: String,
  val taskId: String,
  val outcome: TaskState,
  val elapsedMillis: Long,
)

internal fun completionOverlayStatus(outcome: TaskState, elapsedMillis: Long): OverlayStatus {
  val title = when (outcome) {
    TaskState.COMPLETED -> "已完成"
    TaskState.WAITING_APPROVAL -> "等候指令"
    TaskState.CANCELLED -> "已停止"
    TaskState.FAILED -> "任务失败"
    else -> "已结束"
  }
  return OverlayStatus(
    OverlayMode.TERMINAL, title, "", formatClockDuration(elapsedMillis.coerceAtLeast(0)),
  )
}

/** The result window is independent of the running service, its wake lock and network lease. */
internal class TaskCompletionOverlay(private val app: WorkbenchApplication) {
  private var controller: TaskOverlayController? = null

  init {
    val runtime = app.runtime
    runtime.scope.launch {
      combine(runtime.status, runtime.visibility) { status, visible -> status.active || visible }
        .collect { if (it) clear() }
    }
  }

  fun show(completion: TaskOverlayCompletion, position: OverlayPosition?) {
    val runtime = app.runtime
    if (runtime.runId != completion.runId || runtime.status.value.active || runtime.appVisible ||
      !app.runnerSettings.overlay || !Settings.canDrawOverlays(app)) return
    clear()
    val windowContext = taskOverlayWindowContext(app) ?: return
    val window = TaskOverlayController(
      windowContext, completion.runId,
      open = {
        val intent = Intent(app, MainActivity::class.java).apply {
          putExtra(TASK, completion.taskId)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        runCatching {
          app.startActivity(intent)
          clear()
        }.onFailure { app.diagnostics.recordFailure("completion-overlay-open", it) }
      },
      stop = {},
      hide = ::clear,
      failure = { error ->
        app.diagnostics.recordFailure("completion-overlay", error)
        clear()
      },
      savedPosition = position,
    )
    controller = window
    try {
      window.show(completionOverlayStatus(completion.outcome, completion.elapsedMillis))
    } catch (e: Exception) {
      clear()
      throw e
    }
  }

  private fun clear() {
    val old = controller
    controller = null
    old?.dispose()
  }

  companion object {
    const val TASK = "dev.andcode.workbench.COMPLETED_TASK"
  }
}
