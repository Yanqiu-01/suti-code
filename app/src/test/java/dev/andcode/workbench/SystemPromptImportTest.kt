package dev.andcode.workbench

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SystemPromptImportTest {
  @Test fun markdownIsImportedAsTextAndTrimmedByTheSharedValidator() {
    assertEquals("请使用中文。\n先说明结论。", SystemPromptImport.parse("rules.md", "\n请使用中文。\n先说明结论。\n"))
  }

  @Test fun jsonAcceptsStringDocumentsAndKnownInstructionFields() {
    assertEquals("直接字符串", SystemPromptImport.parse("prompt.json", "\"直接字符串\""))
    assertEquals("按需补充", SystemPromptImport.parse("prompt.json", "{\"name\":\"设置\",\"instructions\":\"按需补充\"}"))
    assertEquals("使用简洁中文", SystemPromptImport.parse("prompt.json", "{\"system_prompt\":\"使用简洁中文\"}"))
    assertEquals("优先测试", SystemPromptImport.parse("prompt.json", "{\"prompt\":\"优先测试\"}"))
  }

  @Test fun unsupportedAndInvalidDocumentsAreRejected() {
    assertThrows(IllegalStateException::class.java) { SystemPromptImport.parse("prompt.txt", "文本") }
    assertThrows(IllegalArgumentException::class.java) { SystemPromptImport.parse("prompt.json", "{") }
    assertThrows(IllegalStateException::class.java) { SystemPromptImport.parse("prompt.json", "{\"instructions\":12}") }
    assertThrows(IllegalArgumentException::class.java) { SystemPromptImport.parse("prompt.md", "bad\u0000text") }
    assertThrows(IllegalArgumentException::class.java) { SystemPromptImport.parse("prompt.md", "x".repeat(16_001)) }
  }
}
