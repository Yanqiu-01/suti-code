package dev.andcode.workbench

import android.app.Application
import dev.andcode.core.*
import dev.andcode.workbench.security.SecretVault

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
    get() = prefs.getBoolean("auto.save.artifacts", false)
    set(value) {
      prefs.edit().putBoolean("auto.save.artifacts", value).apply()
    }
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
    val keepAutoSave = autoSaveArtifacts
    check(prefs.edit().clear().apply { if (keepAutoSave) putBoolean("auto.save.artifacts", true) }.commit())
  }
}
