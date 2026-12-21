package dev.andcode.workbench

import dev.andcode.core.*
import dev.andcode.workbench.data.Repository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

internal class AndroidImageApiRuntime(
 private val repo: Repository,
 private val photos: PhotoAttachments,
 private val taskId: String,
 private val workspace: Workspace,
 private val device: DeviceLibrary,
 private val workDirectory: Boolean,
 private val editScope: EditScope,
) : ImageApiRuntime {
 override suspend fun readInputImage(path: String): Pair<String, ByteArray> =
  readInputImage(path, ImageApiClient.MAX_INPUT_IMAGE_BYTES)

 override suspend fun readInputImage(path: String, maxBytes: Int): Pair<String, ByteArray> = withContext(Dispatchers.IO) {
  val clean = path.trim()
  require(clean.isNotBlank()) { "图片路径不能为空" }
  require(maxBytes in 1..ImageApiClient.MAX_INPUT_IMAGE_BYTES)
  fun read(file: File): Pair<String, ByteArray> {
   require(file.isFile && file.canRead()) { "无法读取图片文件：$clean" }
   require(file.length() in 1..maxBytes.toLong()) { "源图片为空或超过本次剩余大小上限：$clean" }
   val bytes = file.inputStream().use { it.readBytesLimited(maxBytes + 1) }
   require(bytes.size in 1..maxBytes) { "源图片为空或超过本次剩余大小上限：$clean" }
   return file.name to bytes
  }
  when {
   ImageReference.isStored(clean) -> read(photos.file(clean))
   DeviceRef.isDevice(clean) -> {
    val ref = DeviceRef.parse(clean)
    val bytes = ByteArrayOutputStream()
    device.copyTo(ref, object : java.io.OutputStream() {
     override fun write(b: Int) {
      require(bytes.size() < maxBytes) { "源图片超过本次剩余大小上限：$clean" }
      bytes.write(b)
     }
     override fun write(b: ByteArray, off: Int, len: Int) {
      require(len <= maxBytes - bytes.size()) { "源图片超过本次剩余大小上限：$clean" }
      bytes.write(b, off, len)
     }
    })
    require(bytes.size() > 0) { "源图片为空：$clean" }
    ref.path.substringAfterLast('/').ifBlank { "image.png" } to bytes.toByteArray()
   }
   File(clean).isAbsolute -> read(File(clean))
   else -> {
    require(workDirectory) { "未指定工作目录，请传 /@photo/...、/@device/... 或绝对路径：$clean" }
    read(workspace.resolve(clean))
   }
  }
 }

 override suspend fun saveGeneratedImages(
  eventId: String,
  images: List<Pair<String, ByteArray>>,
  outputPath: String?,
 ): List<SavedImageResult> = withContext(Dispatchers.IO) {
  val savedKeys = mutableListOf<String>()
  val displayPaths = mutableListOf<String>()
  val results = mutableListOf<SavedImageResult>()
  var committed = false
  try {
   images.forEachIndexed { idx, (ext, bytes) ->
    val key = photos.saveBytes(ext, bytes)
    savedKeys += key
    val written = outputPath?.let { raw ->
     val targetPath = indexedPath(raw, idx, images.size, ext)
     writeOptionalFile(targetPath, bytes)
    }
    val label = written ?: "generated_${idx + 1}.$ext"
    displayPaths += label
    results += SavedImageResult(
     photoKey = key,
     displayPath = label,
     writtenPath = written,
     bytes = bytes.size,
    )
   }
   if (savedKeys.isNotEmpty()) {
    val media = EventMedia(savedKeys, paths = displayPaths)
    withContext(NonCancellable) {
     repo.attachEventMedia(taskId, eventId, media)
     committed = true
    }
   }
   results
  } finally {
   if (!committed && savedKeys.isNotEmpty()) {
    photos.discard(savedKeys)
   }
  }
 }

 private fun indexedPath(raw: String, index: Int, total: Int, ext: String): String {
  val trimmed = raw.trim()
  if (total <= 1) return trimmed
  val dot = trimmed.lastIndexOf('.')
  val slash = trimmed.lastIndexOf('/')
  return if (dot > slash) {
   "${trimmed.substring(0, dot)}_${index + 1}${trimmed.substring(dot)}"
  } else {
   "${trimmed}_${index + 1}.$ext"
  }
 }

 private fun writeOptionalFile(path: String, bytes: ByteArray): String? {
  val file = when {
   File(path).isAbsolute -> {
    if (!editScope.hasAny) return null
    runCatching { editScope.resolveAuthorized(path, create = true) }.getOrNull() ?: return null
   }
   workDirectory -> runCatching { workspace.resolve(path) }.getOrNull() ?: return null
   else -> return null
  }
  file.parentFile?.mkdirs()
  file.writeBytes(bytes)
  return if (File(path).isAbsolute) file.path else path
 }
}
