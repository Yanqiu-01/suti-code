package dev.andcode.core

import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Per-conversation writable filesystem environment (like session environment variables).
 * Allows authorizing whole directories (and optionally binding one as the active working
 * directory) or individual files on device storage without switching projects or cluttering UI.
 */
data class EditScope(
  val workDir: String = "",
  val directories: List<String> = emptyList(),
  val files: List<String> = emptyList(),
) {
  val isEmpty: Boolean
    get() = workDir.isBlank() && directories.isEmpty() && files.isEmpty()

  val hasAny: Boolean
    get() = !isEmpty

  val effectiveDirectories: List<String>
    get() = buildList {
      normalizePath(workDir)?.let(::add)
      directories.forEach { normalizePath(it)?.let(::add) }
    }.distinct()

  val normalizedFiles: List<String>
    get() = files.mapNotNull(::normalizePath).distinct()

  fun normalized(): EditScope {
    val cleanWorkDir = normalizePath(workDir).orEmpty()
    val cleanDirs = directories.mapNotNull(::normalizePath).distinct().filter { it != cleanWorkDir }
    val cleanFiles = files.mapNotNull(::normalizePath).distinct()
    return EditScope(cleanWorkDir, cleanDirs, cleanFiles)
  }

  fun isDirectoryAuthorized(rawPath: String): Boolean {
    val target = normalizePath(rawPath) ?: return false
    val targetPath = File(target).toPath()
    return effectiveDirectories.any { dir -> targetPath.startsWith(File(dir).toPath()) }
  }

  fun isFileAuthorized(rawPath: String): Boolean {
    val target = normalizePath(rawPath) ?: return false
    if (target in normalizedFiles) return true
    return isDirectoryAuthorized(target)
  }

  fun isAuthorized(rawPath: String, create: Boolean = false): Boolean =
    runCatching { resolveAuthorized(rawPath, create) }.isSuccess

  fun resolveAuthorized(rawPath: String, create: Boolean = false): File {
    val clean = rawPath.trim()
    require(clean.isNotEmpty() && '\u0000' !in clean) { "路径无效" }
    require(clean.none { it.code < 32 || it.code in 127..159 || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }) {
      "路径包含控制字符"
    }
    val rawFile = File(clean)
    require(rawFile.isAbsolute) { "外部编辑路径必须是绝对路径" }
    val normalized = normalizeTargetPath(rawFile)
    require(isSafeCanonicalPath(normalized)) { "禁止写入应用私有凭据目录或敏感文件：$rawPath" }
    val targetPath = File(normalized).toPath()

    // 1. Explicit file allowlist
    for (allowed in normalizedFiles) {
      if (allowed == normalized) {
        val allowedFile = File(allowed)
        require(!Files.isSymbolicLink(allowedFile.toPath())) { "不允许写入符号链接：$rawPath" }
        return allowedFile
      }
    }

    // 2. Authorized directory subtree (supports creating new files inside authorized dirs)
    for (dir in effectiveDirectories) {
      val dirPath = File(dir).toPath()
      if (targetPath.startsWith(dirPath) && targetPath != dirPath) {
        verifyNoSymlinks(dirPath, targetPath)
        val result = targetPath.toFile()
        if (result.exists()) {
          require(result.canonicalFile.toPath().startsWith(dirPath)) { "文件越界：$rawPath" }
        }
        return result
      }
    }

    val hint = if (create) "创建" else "修改"
    throw IllegalArgumentException(
      "路径未在当前会话的可编辑权限内，无法$hint：$rawPath；请在左下角「工作目录与编辑权限」中授权对应文件夹或文件。"
    )
  }

  fun toEnvMap(): Map<String, String> = buildMap {
    val norm = normalized()
    if (norm.workDir.isNotBlank()) put("ANDCODE_WORK_DIR", norm.workDir)
    val dirs = norm.effectiveDirectories
    if (dirs.isNotEmpty()) put("ANDCODE_EDITABLE_DIRS", dirs.joinToString(":"))
    if (norm.files.isNotEmpty()) put("ANDCODE_EDITABLE_FILES", norm.files.joinToString(":"))
  }

  fun toMetadataJson(): JsonObject = buildJsonObject {
    val norm = normalized()
    if (norm.workDir.isNotBlank()) put("active_work_directory", norm.workDir)
    put("editable_directories", JsonArray(norm.effectiveDirectories.map(::JsonPrimitive)))
    put("editable_files", JsonArray(norm.files.map(::JsonPrimitive)))
    put("session_env", buildJsonObject {
      toEnvMap().forEach { (k, v) -> put(k, v) }
    })
  }

  fun encode(): String {
    val norm = normalized()
    if (norm.isEmpty) return ""
    return buildJsonObject {
      if (norm.workDir.isNotBlank()) put("work_dir", norm.workDir)
      if (norm.directories.isNotEmpty()) {
        put("directories", JsonArray(norm.directories.map(::JsonPrimitive)))
      }
      if (norm.files.isNotEmpty()) {
        put("files", JsonArray(norm.files.map(::JsonPrimitive)))
      }
    }.toString()
  }

  companion object {
    val EMPTY = EditScope()

    fun decode(raw: String?): EditScope {
      if (raw.isNullOrBlank()) return EMPTY
      return runCatching {
        val obj = Json.parseToJsonElement(raw).jsonObject
        EditScope(
          workDir = obj.text("work_dir"),
          directories = obj.array("directories").mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
          files = obj.array("files").mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
        ).normalized()
      }.getOrDefault(EMPTY)
    }

    fun normalizePath(raw: String): String? {
      val clean = raw.trim()
      if (clean.isEmpty() || '\u0000' in clean) return null
      if (clean.any { it.code < 32 || it.code in 127..159 }) return null
      val f = File(clean)
      if (!f.isAbsolute) return null
      return normalizeTargetPath(f)
    }

    private fun normalizeTargetPath(file: File): String {
      if (file.exists()) {
        return runCatching { file.canonicalPath }.getOrElse { file.absoluteFile.toPath().normalize().toString() }
      }
      // For a not-yet-created file, canonicalize the deepest existing ancestor so /sdcard/... aligns with /storage/emulated/0/...
      val missing = ArrayDeque<String>()
      var current: File? = file.absoluteFile
      while (current != null && !current.exists()) {
        val name = current.name
        if (name.isNotEmpty()) missing.addFirst(name)
        current = current.parentFile
      }
      val base =
        if (current != null) runCatching { current.canonicalFile }.getOrElse { current.absoluteFile }
        else file.absoluteFile
      var path = base.toPath()
      for (part in missing) path = path.resolve(part)
      return path.normalize().toString()
    }

    internal fun isSafeCanonicalPath(canonicalPath: String): Boolean {
      if (canonicalPath.isBlank() || '\u0000' in canonicalPath) return false
      if (GlobalFileAccess.isProtectedAppPrivate(canonicalPath)) return false
      val parts = canonicalPath.replace('\\', '/').split('/').filter { it.isNotEmpty() }
      if (parts.any { it == ".." || Workspace.sensitive(it) }) return false
      return true
    }

    private fun verifyNoSymlinks(base: Path, target: Path) {
      var cur = base
      for (part in base.relativize(target)) {
        cur = cur.resolve(part)
        if (Files.exists(cur) || Files.isSymbolicLink(cur)) {
          require(!Files.isSymbolicLink(cur)) { "不允许通过符号链接写入文件：$target" }
        }
      }
    }
  }
}
