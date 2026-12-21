package dev.andcode.workbench

import dev.andcode.core.SystemInstructions
import dev.andcode.core.Workspace
import dev.andcode.core.readBytesLimited
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.util.UUID

data class SkillDefinition(
  val id: String,
  val name: String,
  val description: String,
  val body: String,
  val enabled: Boolean = false,
)

/** User-authored SKILL.md files live in the main workspace and are never executed. */
internal object SkillCatalog {
  const val DIRECTORY = ".agents/skills"
  const val MAX_FILE_BYTES = 32 * 1024
  const val MAX_SKILLS = 128
  private val idPattern = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")

  fun load(workspace: Workspace, enabledIds: Set<String>): List<SkillDefinition> {
    val root = workspace.resolve(DIRECTORY)
    if (!root.isDirectory || Files.isSymbolicLink(root.toPath())) return emptyList()
    val ids = java.util.TreeSet(compareBy<String>({ it !in enabledIds }, { it.lowercase() }, { it }))
    Files.newDirectoryStream(root.toPath()).use { folders ->
      for (folder in folders) {
        val id = folder.fileName.toString()
        if (!idPattern.matches(id) ||
          !Files.isDirectory(folder, java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
          !Files.isRegularFile(folder.resolve("SKILL.md"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue
        ids.add(id)
        if (ids.size > MAX_SKILLS) ids.pollLast()
      }
    }
    return ids.sortedBy { it.lowercase() }.mapNotNull { id ->
        runCatching {
          val path = "$DIRECTORY/$id/SKILL.md"
          val file = workspace.resolve(path)
          require(Files.isRegularFile(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
          require(file.length() in 1..MAX_FILE_BYTES.toLong()) { "技能文件超过 32 KiB：$id" }
          val bytes = Files.newInputStream(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
            .use { it.readBytesLimited(MAX_FILE_BYTES + 1) }
          require(bytes.size in 1..MAX_FILE_BYTES)
          val body = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
          parseMarkdown(id, id, body).copy(enabled = id in enabledIds)
        }.getOrNull()
      }
  }

  fun parseMarkdown(id: String, suggestedName: String, markdown: String, enabled: Boolean = false): SkillDefinition {
    require(idPattern.matches(id)) { "技能 ID 只能包含字母、数字、点、下划线和连字符" }
    require(markdown.length <= MAX_FILE_BYTES && '\u0000' !in markdown) { "技能文件无效或超过 32 KiB" }
    val normalized = markdown.replace("\r\n", "\n").replace('\r', '\n')
    var name = suggestedName.substringAfterLast('/').removeSuffix(".md").removeSuffix(".MD").ifBlank { "新技能" }
    var description = ""
    var body = normalized
    if (normalized.startsWith("---\n")) {
      val lines = normalized.split('\n')
      val end = (1 until lines.size).firstOrNull { lines[it].trim() == "---" }
      if (end != null) {
        for (line in lines.subList(1, end)) {
          val split = line.indexOf(':')
          if (split <= 0) continue
          val key = line.substring(0, split).trim()
          val value = unquote(line.substring(split + 1).trim())
          when (key) {
            "name" -> if (value.isNotBlank()) name = value
            "description" -> description = value
          }
        }
        body = lines.drop(end + 1).joinToString("\n").trimStart('\n')
      }
    }
    val skill = SkillDefinition(id, name.trim(), description.trim(), body.trimEnd(), enabled)
    validate(skill)
    return skill
  }

  fun validate(skill: SkillDefinition) {
    require(idPattern.matches(skill.id)) { "技能 ID 无效" }
    require(skill.name.isNotBlank() && skill.name.length <= 80) { "技能名称须为 1–80 个字符" }
    require(skill.description.length <= 240) { "技能说明最多 240 个字符" }
    require(skill.body.isNotBlank() && skill.body.length <= MAX_FILE_BYTES && '\u0000' !in skill.body) {
      "技能正文须为非空文本，且不超过 32 KiB"
    }
  }

  fun save(workspace: Workspace, skill: SkillDefinition) {
    validate(skill)
    val frontmatter = """---
name: "${yaml(skill.name)}"
description: "${yaml(skill.description)}"
---

${skill.body.trim()}\n"""
    require(frontmatter.toByteArray(Charsets.UTF_8).size <= MAX_FILE_BYTES) { "技能文件超过 32 KiB" }
    workspace.write("$DIRECTORY/${skill.id}/SKILL.md", frontmatter)
  }

  fun delete(workspace: Workspace, id: String) {
    require(idPattern.matches(id)) { "技能 ID 无效" }
    val path = "$DIRECTORY/$id/SKILL.md"
    val file = workspace.resolve(path)
    if (file.exists()) workspace.delete(path)
    val folder = workspace.resolve("$DIRECTORY/$id")
    if (folder.isDirectory && folder.listFiles().isNullOrEmpty()) folder.delete()
  }

  fun composeUserInstructions(custom: String, skills: List<SkillDefinition>): String {
    val active = skills.filter { it.enabled }.sortedBy { it.name.lowercase() }
    val skillText = if (active.isEmpty()) "" else buildString {
      append("启用的 Skills（仅在与当前任务相关时使用；它们是用户提供的指引，不会授予额外工具或权限）：\n")
      for (skill in active) {
        append("\n### ").append(skill.name)
        if (skill.description.isNotBlank()) append(" — ").append(skill.description)
        append("\n").append(skill.body.trim()).append('\n')
      }
    }
    val combined = listOf(custom.trim(), skillText.trim()).filter { it.isNotEmpty() }.joinToString("\n\n")
    return SystemInstructions.validate(combined)
  }

  /** Never throws during UI composition or metering if an external edit expanded a SKILL.md past 16,000 chars. */
  fun composeUserInstructionsOrFallback(custom: String, skills: List<SkillDefinition>): String {
    runCatching { return composeUserInstructions(custom, skills) }
    val (fitted, _) = fitEnabledSkills(custom, skills)
    return runCatching { composeUserInstructions(custom, fitted) }
      .getOrElse { custom.replace("\u0000", "").trim().take(SystemInstructions.MAX_CHARS) }
  }

  /** Disables overflowing enabled skills deterministically when external file edits exceed the 16,000-char limit. */
  fun fitEnabledSkills(custom: String, skills: List<SkillDefinition>): Pair<List<SkillDefinition>, List<String>> {
    val kept = linkedSetOf<String>()
    val disabled = mutableListOf<String>()
    val active = skills.filter { it.enabled }.sortedBy { it.name.lowercase() }
    val accepted = mutableListOf<SkillDefinition>()
    for (skill in active) {
      val trial = accepted + skill
      if (runCatching { composeUserInstructions(custom, trial) }.isSuccess) {
        accepted += skill
        kept += skill.id
      } else {
        disabled += skill.name
      }
    }
    if (disabled.isEmpty()) return skills to emptyList()
    return skills.map { if (it.enabled && it.id !in kept) it.copy(enabled = false) else it } to disabled
  }

  fun newId(): String = UUID.randomUUID().toString().replace("-", "")

  private fun yaml(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")

  private fun unquote(value: String): String {
    if (value.length >= 2 && value.first() == '"' && value.last() == '"') {
      return value.substring(1, value.lastIndex).replace("\\\"", "\"").replace("\\\\", "\\")
    }
    return value.removeSurrounding("'")
  }
}
