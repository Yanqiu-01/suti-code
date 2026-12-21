package dev.andcode.workbench

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

class MainActivity : ComponentActivity() {
  private val app
    get() = application as WorkbenchApplication

  private val refresh by lazy {
    HighRefreshController(
      this,
      report = { app.diagnostics.display(it) },
      onFailure = { app.diagnostics.recordFailure("display", it) },
    )
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    app.diagnostics.lifecycle(
      if (savedInstanceState == null) "activity.create" else "activity.restore"
    )
    enableEdgeToEdge()
    setContent { WorkbenchApp(app.engine) }
    handleLaunchIntent(intent)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleLaunchIntent(intent)
  }

  private fun handleLaunchIntent(intent: Intent?) {
    val completedTask = intent?.getStringExtra(TaskCompletionOverlay.TASK)?.takeIf { it.isNotBlank() }
    if (completedTask != null) {
      intent.removeExtra(TaskCompletionOverlay.TASK)
      app.engine.showRunning(completedTask)
      return
    }
    if (intent?.getBooleanExtra("show_running", false) == true) app.engine.showRunning()
  }

  override fun onStart() {
    super.onStart()
    app.runtime.activityVisibility(this, true)
    refresh.start()
    app.diagnostics.lifecycle("activity.start")
  }

  override fun onResume() {
    super.onResume()
    app.diagnostics.lifecycle("activity.resume")
  }

  override fun onPause() {
    app.diagnostics.lifecycle("activity.pause")
    super.onPause()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) refresh.focus()
  }

  override fun onStop() {
    refresh.stop()
    app.runtime.activityVisibility(this, false)
    app.diagnostics.lifecycle("activity.stop")
    super.onStop()
  }

  override fun onDestroy() {
    refresh.stop()
    app.runtime.activityVisibility(this, false)
    app.diagnostics.lifecycle("activity.destroy")
    super.onDestroy()
  }
}
