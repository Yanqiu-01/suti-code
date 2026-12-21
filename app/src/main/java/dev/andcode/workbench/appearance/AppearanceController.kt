package dev.andcode.workbench

import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal class AppearanceController(
  private val app: Application,
  private val prefs: android.content.SharedPreferences,
  private val _ui: MutableStateFlow<WorkbenchUi>,
  private val scope: CoroutineScope,
  private val operation: (suspend () -> Unit) -> Unit,
  private val notify: (String) -> Unit,
) {
  private val interfaceFonts = InterfaceFonts(File(app.filesDir, "appearance/fonts"))

  private fun rememberFont(font: InstalledInterfaceFont) {
    prefs.edit {
      putString("font.path", font.path)
      putString("font.name", font.name)
    }
  }

  suspend fun restoreFonts() {
    val fonts = withContext(Dispatchers.IO) { interfaceFonts.entries() }
    _ui.update { u ->
      val selected = fonts.firstOrNull { it.path == u.fontPath }
      u.copy(
        installedFonts = fonts,
        fontPath = selected?.path.orEmpty(),
        fontName = selected?.name.orEmpty(),
      )
    }
  }

  fun setTheme(mode: Int) {
    prefs.edit { putInt("theme", mode) }
    _ui.update { it.copy(theme = mode) }
  }

  fun setFontScale(value: Float) {
    val scale = value.coerceIn(.85f, 1.6f)
    prefs.edit { putFloat("font.scale", scale) }
    _ui.update { it.copy(fontScale = scale) }
  }

  fun setPalette(value: Int) {
    require(value in MacaronPalette.presets.indices)
    prefs.edit { putInt("palette", value) }
    _ui.update { it.copy(palette = value) }
  }

  fun setBackgroundFrost(percent: Int) {
    val value = percent.coerceIn(0, 100)
    prefs.edit { putInt("background.frost", value) }
    _ui.update { it.copy(backgroundFrost = value) }
  }

  fun installFont(uri: Uri) {
    operation {
      val installed =
        withContext(Dispatchers.IO) {
          val name =
            app.contentResolver
              .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
              ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }
              .orEmpty()
              .ifBlank { uri.lastPathSegment.orEmpty() }
          val source = app.contentResolver.openInputStream(uri) ?: error("无法读取所选字体")
          source.use { interfaceFonts.install(name, it) { file -> Typeface.createFromFile(file) } }
        }
      val entries = withContext(Dispatchers.IO) { interfaceFonts.entries() }
      rememberFont(installed)
      _ui.update {
        it.copy(fontPath = installed.path, fontName = installed.name, installedFonts = entries)
      }
      notify("界面字体已更新")
    }
  }

  internal fun downloadFont(id: String) {
    val entry = FontCatalog.entries.firstOrNull { it.id == id } ?: return
    val snapshot = _ui.value
    snapshot.installedFonts
      .firstOrNull { it.catalogId == id }
      ?.let {
        selectFont(it.path)
        return
      }
    if (snapshot.fontDownloads[id]?.downloading == true) return
    _ui.update { it.copy(fontDownloads = it.fontDownloads + (id to FontDownloadState(0))) }
    scope.launch {
      try {
        val installed =
          FontDownloads(interfaceFonts).install(entry, { Typeface.createFromFile(it) }) { progress
            ->
            _ui.update {
              it.copy(fontDownloads = it.fontDownloads + (id to FontDownloadState(progress)))
            }
          }
        val entries = withContext(Dispatchers.IO) { interfaceFonts.entries() }
        rememberFont(installed)
        _ui.update {
          it.copy(
            fontPath = installed.path,
            fontName = installed.name,
            installedFonts = entries,
            fontDownloads = it.fontDownloads - id,
          )
        }
      } catch (e: CancellationException) {
        _ui.update { it.copy(fontDownloads = it.fontDownloads - id) }
        throw e
      } catch (e: Exception) {
        _ui.update {
          it.copy(
            fontDownloads =
              it.fontDownloads + (id to FontDownloadState(error = e.message ?: "下载失败，点击重试"))
          )
        }
      }
    }
  }

  fun selectFont(path: String) {
    val font = _ui.value.installedFonts.firstOrNull { it.path == path } ?: return
    if (_ui.value.busy) return
    rememberFont(font)
    _ui.update { it.copy(fontPath = font.path, fontName = font.name) }
  }

  fun resetFont() {
    if (_ui.value.busy) return
    prefs.edit {
      remove("font.path")
      remove("font.name")
    }
    _ui.update { it.copy(fontPath = "", fontName = "") }
  }

  fun removeFont(path: String) {
    if (_ui.value.fontPath == path) resetFont()
    operation {
      val entries =
        withContext(Dispatchers.IO) {
          interfaceFonts.remove(path)
          interfaceFonts.entries()
        }
      _ui.update { it.copy(installedFonts = entries) }
    }
  }

  fun setBackgroundImage(uri: Uri) {
    operation {
      val destination = File(app.filesDir, "appearance/workbench-background")
      val saved =
        withContext(Dispatchers.IO) {
          destination.parentFile?.mkdirs() ?: error("无法创建背景图片目录")
          val temporary = File.createTempFile("background-", ".tmp", destination.parentFile)
          try {
            val input = app.contentResolver.openInputStream(uri) ?: error("无法读取所选图片")
            input.use { source ->
              temporary.outputStream().use { target ->
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                  val n = source.read(buffer)
                  if (n < 0) break
                  total += n
                  require(total <= 20L * 1024 * 1024) { "背景图片不能超过 20 MiB" }
                  target.write(buffer, 0, n)
                }
                target.fd.sync()
              }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temporary.absolutePath, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "所选文件不是可识别的图片" }
            try {
              Files.move(
                temporary.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
              )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
              Files.move(
                temporary.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
              )
            }
            destination.absolutePath
          } finally {
            temporary.delete()
          }
        }
      prefs.edit { putString("backgroundPath", saved) }
      _ui.update { it.copy(backgroundPath = saved, backgroundRevision = it.backgroundRevision + 1) }
      notify("工作台背景已更新")
    }
  }

  fun clearBackgroundImage() = operation {
    val old = _ui.value.backgroundPath
    prefs.edit { remove("backgroundPath") }
    _ui.update { it.copy(backgroundPath = "") }
    withContext(Dispatchers.IO) {
      if (old == File(app.filesDir, "appearance/workbench-background").absolutePath)
        File(old).delete()
    }
    notify("已恢复默认背景")
  }
}
