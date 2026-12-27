package dev.andcode.workbench

import dev.andcode.core.SystemInstructions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Converts a selected Markdown or JSON document into the existing global prompt draft. */
internal object SystemPromptImport {
  const val MAX_BYTES = 128 * 1024
  private val instructionKeys = listOf("instructions", "system_prompt", "systemPrompt", "prompt", "content")

  fun parse(fileName: String, source: String): String {
    val cleanName = fileName.substringAfterLast('/').substringAfterLast(':')
    val prompt = when (cleanName.substringAfterLast('.', "").lowercase()) {
      "md" -> source.removePrefix("\uFEFF")
      "json" -> parseJson(source.removePrefix("\uFEFF"))
      else -> error("请选择 .md 或 .json 文件")
    }
    return SystemInstructions.validate(prompt)
  }

  private fun parseJson(source: String): String {
    val root = try {
      Json.parseToJsonElement(source)
    } catch (e: Exception) {
      throw IllegalArgumentException("JSON 格式无效", e)
    }
    val prompt = when (root) {
      is JsonPrimitive -> root.stringValue()
      is JsonObject -> instructionKeys.firstNotNullOfOrNull { key -> root[key]?.stringValue() }
      else -> null
    }
    return prompt ?: error("JSON 须为字符串，或包含 instructions、system_prompt、systemPrompt、prompt、content 文本字段")
  }

  private fun JsonElement.stringValue(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content
}
