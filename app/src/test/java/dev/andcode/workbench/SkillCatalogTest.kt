package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test

class SkillCatalogTest {
  @Test fun parsesAndWritesStandardSkillMarkdown() {
    val skill = SkillCatalog.parseMarkdown("local-skill", "fallback.md", """---
name: "Review helper"
description: "Look for concrete risks"
---

Check behavior, then cite evidence.
""")
    assertEquals("Review helper", skill.name)
    assertEquals("Look for concrete risks", skill.description)
    assertEquals("Check behavior, then cite evidence.", skill.body)
  }

  @Test fun disabledSkillsAreNotInjectedAndEnabledSkillsRespectPromptBudget() {
    val hidden = SkillDefinition("hidden", "Hidden", "", "secret body", false)
    val visible = SkillDefinition("visible", "Visible", "review code", "inspect auth", true)
    assertEquals("custom", SkillCatalog.composeUserInstructions("custom", listOf(hidden)))
    val combined = SkillCatalog.composeUserInstructions("custom", listOf(hidden, visible))
    assertTrue(combined.contains("Visible"))
    assertTrue(combined.contains("inspect auth"))
    assertFalse(combined.contains("secret body"))
  }

  @Test fun rejectsOversizedCombinedPromptAndInvalidSkill() {
    val huge = SkillDefinition("large", "Large", "", "x".repeat(16_000), true)
    assertThrows(IllegalArgumentException::class.java) { SkillCatalog.composeUserInstructions("custom", listOf(huge)) }
    assertThrows(IllegalArgumentException::class.java) { SkillCatalog.validate(huge.copy(id = "../outside")) }
  }

  @Test fun fallbackDisablesOverflowingExternallyEditedSkillsWithoutThrowing() {
    val small = SkillDefinition("a-small", "A Small", "", "keep me", true)
    val huge = SkillDefinition("b-huge", "B Huge", "", "y".repeat(15_950), true)
    val (fitted, disabled) = SkillCatalog.fitEnabledSkills("custom", listOf(small, huge))
    assertEquals(listOf("B Huge"), disabled)
    assertTrue(fitted.first { it.id == "a-small" }.enabled)
    assertFalse(fitted.first { it.id == "b-huge" }.enabled)
    val safe = SkillCatalog.composeUserInstructionsOrFallback("custom", listOf(small, huge))
    assertTrue(safe.contains("keep me"))
    assertFalse(safe.contains("yyyyyy"))
  }

  @Test fun activitySummaryDistinguishesPatchGenerationAndRevision() {
    val gen1 = dev.andcode.workbench.data.Rows.Event().apply { id = "1"; kind = "propose_patch"; status = "COMPLETED" }
    val gen2 = dev.andcode.workbench.data.Rows.Event().apply { id = "2"; kind = "propose_patches"; status = "COMPLETED" }
    val rev1 = dev.andcode.workbench.data.Rows.Event().apply { id = "3"; kind = "revise_patch"; status = "COMPLETED" }
    val summary = TranscriptItem.Activity(listOf(gen1, gen2, rev1), closed = true).summary
    assertTrue(summary.contains("生成补丁 2 次"))
    assertTrue(summary.contains("修订补丁 1 次"))
    assertFalse(summary.contains("提案"))
  }
}
