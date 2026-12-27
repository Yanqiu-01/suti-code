package dev.andcode.workbench

import android.content.Context
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.io.OutputStream
import java.net.URLConnection

/** Save command artifacts into the public Downloads/AndCode folder without broad storage access. */
internal object ArtifactExport {
  private val RELATIVE_DIRECTORY = "${Environment.DIRECTORY_DOWNLOADS}/AndCode/"
  internal const val MAX_FILE_BYTES = 128L * 1024L * 1024L
  internal const val MAX_AUTO_SAVE_FILES = 8
  // Keep implicit discovery in sync with andcode-runner.py. JARs require an explicit output.
  private val AUTO_SAVE_EXTENSIONS = setOf("apk", "aab", "zip", "whl")
  private val buildFiles = Regex(
    """(?:^|/)(?:build/(?:intermediates|tmp|generated|kotlin|reports|test-results|outputs/native-debug-symbols)|\.gradle|gradle/wrapper|src/[^/]+/res)/""",
    RegexOption.IGNORE_CASE,
  )

  internal fun isBuildFile(path: String) = buildFiles.containsMatchIn(path)

  internal fun isAutoSaveArtifact(path: String, saveOutputs: List<String> = emptyList()): Boolean {
    if (path.isBlank() || path.any { it == '\\' || it.isISOControl() } ||
        path.split('/').any { it == "" || it == "." || it == ".." }) return false
    if (saveOutputs.isNotEmpty()) return path in saveOutputs
    val ext = path.substringAfterLast('/').trimEnd().substringAfterLast('.', "").lowercase()
    return ext in AUTO_SAVE_EXTENSIONS && !isBuildFile(path)
  }

  fun saveToDownloads(context: Context, file: File): String {
    require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { "Android 9 及更早版本请使用“另存为”" }
    require(file.isFile && file.length() in 0L..MAX_FILE_BYTES) { "产物文件不可用或超过 128 MiB" }
    return writeMediaStoreDownload(context, file.name) { output ->
      file.inputStream().use { it.copyTo(output) }
    }
  }

  suspend fun saveStreamToDownloads(
    context: Context,
    originalName: String,
    expectedBytes: Long,
    writer: suspend (OutputStream) -> Unit,
  ): String = withContext(Dispatchers.IO) {
    require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { "Android 9 及更早版本请使用“另存为”" }
    require(expectedBytes in 0L..MAX_FILE_BYTES) { "产物文件超过 128 MiB" }
    val safeName = originalName.substringAfterLast('/').ifBlank { "artifact.bin" }
    writeMediaStoreDownloadSuspend(context, safeName, writer)
  }

  suspend fun autoSaveCommandArtifacts(
    context: Context,
    detailJson: String,
    saveOutputs: List<String>,
    readArtifact: suspend (String, OutputStream) -> Unit,
  ): List<String> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
    val saved = mutableListOf<String>()
    for ((path, size) in autoSaveCandidates(detailJson, saveOutputs)) {
      currentCoroutineContext().ensureActive()
      try {
        saved += saveStreamToDownloads(context, path.substringAfterLast('/'), size) { out ->
          readArtifact(path, out)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // Optional export must not discard the command result.
      }
    }
    return saved
  }

  internal fun autoSaveCandidates(detailJson: String, saveOutputs: List<String>): List<Pair<String, Long>> {
    val receipt = runCatching { Json.parseToJsonElement(detailJson) as? JsonObject }.getOrNull()
      ?: return emptyList()
    if ((receipt["state"] as? JsonPrimitive)?.contentOrNull != "COMPLETED") return emptyList()
    val artifacts = receipt["artifacts"] as? JsonArray ?: return emptyList()
    val seen = hashSetOf<String>()
    return artifacts.asSequence().mapNotNull { item ->
      val obj = item as? JsonObject ?: return@mapNotNull null
      val path = (obj["path"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        ?: return@mapNotNull null
      val size = (obj["bytes"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
        ?: return@mapNotNull null
      if (size !in 0L..MAX_FILE_BYTES || !isAutoSaveArtifact(path, saveOutputs) || !seen.add(path))
        return@mapNotNull null
      path to size
    }.take(MAX_AUTO_SAVE_FILES).toList()
  }

  private fun writeMediaStoreDownload(context: Context, rawName: String, write: (OutputStream) -> Unit): String {
    val resolver = context.contentResolver
    val name = uniqueName(rawName, existingDisplayNames(context))
    val values = ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, name)
      put(MediaStore.MediaColumns.MIME_TYPE, URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream")
      put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_DIRECTORY)
      put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("无法创建下载文件")
    try {
      resolver.openOutputStream(uri, "w")?.use(write) ?: error("无法写入下载文件")
      val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
      check(resolver.update(uri, publish, null, null) == 1) { "无法完成下载文件发布" }
      return "Download/AndCode/${publishedName(resolver, uri, name)}"
    } catch (error: Exception) {
      runCatching { resolver.delete(uri, null, null) }
      throw error
    }
  }

  private suspend fun writeMediaStoreDownloadSuspend(
    context: Context,
    rawName: String,
    write: suspend (OutputStream) -> Unit,
  ): String {
    val resolver = context.contentResolver
    val name = uniqueName(rawName, existingDisplayNames(context))
    val values = ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, name)
      put(MediaStore.MediaColumns.MIME_TYPE, URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream")
      put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_DIRECTORY)
      put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("无法创建下载文件")
    try {
      val stream = resolver.openOutputStream(uri, "w") ?: error("无法写入下载文件")
      stream.use { write(it) }
      currentCoroutineContext().ensureActive()
      val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
      check(resolver.update(uri, publish, null, null) == 1) { "无法完成下载文件发布" }
      return "Download/AndCode/${publishedName(resolver, uri, name)}"
    } catch (error: Exception) {
      runCatching { resolver.delete(uri, null, null) }
      throw error
    }
  }

  private fun publishedName(resolver: ContentResolver, uri: Uri, fallback: String): String =
    runCatching {
      resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
      }
    }.getOrNull().orEmpty().ifBlank { fallback }

  private fun existingDisplayNames(context: Context): Set<String> {
    val existing = linkedSetOf<String>()
    context.contentResolver.query(
      MediaStore.Downloads.EXTERNAL_CONTENT_URI,
      arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
      "${MediaStore.MediaColumns.RELATIVE_PATH}=?",
      arrayOf(RELATIVE_DIRECTORY),
      null,
    )?.use { cursor ->
      val column = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
      if (column >= 0) while (cursor.moveToNext()) existing += cursor.getString(column).orEmpty()
    }
    return existing
  }

  internal fun uniqueName(original: String, existing: Set<String>): String {
    if (original !in existing) return original
    val dot = original.lastIndexOf('.').takeIf { it > 0 } ?: original.length
    val stem = original.substring(0, dot)
    val extension = original.substring(dot)
    var index = 1
    while (true) {
      val candidate = "$stem ($index)$extension"
      if (candidate !in existing) return candidate
      index++
    }
  }
}
