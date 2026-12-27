package dev.andcode.workbench

import android.app.Application
import dev.andcode.core.*
import dev.andcode.workbench.security.SecretVault

internal fun resolvedAutoSaveArtifacts(stored: Boolean?): Boolean = stored ?: true

internal fun autoSaveArtifactsAfterClear(hasStoredChoice: Boolean, enabled: Boolean): Boolean? =
  if (hasStoredChoice) enabled else null

private const val AUTO_SAVE_ARTIFACTS_KEY = "auto.save.artifacts"

internal class RunnerSettings(private val app: Application) {
  private val prefs = app.getSharedPreferences("execution", 0)
  private val vault = SecretVault()
  val url
    get() = prefs.getString("url", "").orEmpty()

  var localMode: Boolean
    get() = prefs.getString("mode", "local") == "local"
    set(value) {
      check(prefs.edit().putString("mode", if (value) "local" else "remote").commit())
    }

  val configured
    get() = url.isNotBlank() && prefs.contains("token")

  internal val context: android.content.Context
    get() = app

  var overlay: Boolean
    get() = prefs.getBoolean("overlay", false)
    set(value) {
      prefs.edit().putBoolean("overlay", value).apply()
    }

  var autoSaveArtifacts: Boolean
    get() = resolvedAutoSaveArtifacts(
      if (prefs.contains(AUTO_SAVE_ARTIFACTS_KEY)) prefs.getBoolean(AUTO_SAVE_ARTIFACTS_KEY, false) else null,
    )
    set(value) { prefs.edit().putBoolean(AUTO_SAVE_ARTIFACTS_KEY, value).apply() }
  fun config(): RunnerConfig {
    require(configured) { "请先连接运行端" }
    return RunnerConfig(url, vault.decrypt("runner.token", prefs.getString("token", "").orEmpty()))
  }

  fun save(url: String, token: String) {
    val actual =
      token.ifBlank {
        require(configured) { "首次配对请输入令牌" }
        config().token
      }
    val c = RunnerConfig(url.trim().trimEnd('/'), actual)
    val encrypted = vault.encrypt("runner.token", c.token)
    check(prefs.edit().putString("url", c.url).putString("token", encrypted).commit()) {
      "运行端配置保存失败"
    }
  }

  val lastJob
    get() = prefs.getString("last.job", "").orEmpty()

  val lastJobUrl
    get() = prefs.getString("last.url", "").orEmpty()

  fun rememberJob(id: String, endpoint: String) {
    check(prefs.edit().putString("last.job", id).putString("last.url", endpoint).commit()) {
      "无法持久化命令 ID"
    }
  }

  fun clear() {
    val keepAutoSave = autoSaveArtifactsAfterClear(prefs.contains(AUTO_SAVE_ARTIFACTS_KEY), autoSaveArtifacts)
    check(prefs.edit().clear().apply {
      keepAutoSave?.let { putBoolean(AUTO_SAVE_ARTIFACTS_KEY, it) }
    }.commit())
  }
}
