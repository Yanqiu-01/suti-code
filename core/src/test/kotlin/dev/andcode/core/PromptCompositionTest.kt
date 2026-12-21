package dev.andcode.core

import org.junit.Assert.*
import org.junit.Test

class PromptCompositionTest {
 @Test fun planModeAndSubagentOmitEditingGuidanceWhileKeepingWorkspaceFiles() {
  val planBase = Agent.buildBaseSystem(workDirectory = true, canEdit = true, coding = true, subagent = false, planMode = true)
  assertTrue(planBase.contains("<workspace_and_files>"))
  assertFalse(planBase.contains("<editing_and_verification>"))
  assertFalse(planBase.contains("propose_patch"))
  assertFalse(planBase.contains("run_command"))

  val childSystem = Agent.subagentSystem("{\"project_name\":\"demo\"}", workDirectory = true, parentContext = "summary")
  assertTrue(childSystem.contains("<workspace_and_files>"))
  assertTrue(childSystem.contains("<subagent_execution>"))
  assertFalse(childSystem.contains("<editing_and_verification>"))
  assertFalse(childSystem.contains("dispatch_subagents"))
 }

 @Test fun readOnlyWithAuthorizedEditScopeIncludesPatchGuidanceWithoutRunCommand() {
  val base = Agent.buildBaseSystem(workDirectory = false, canEdit = true, coding = false, subagent = false, planMode = false)
  assertTrue(base.contains("<editing_and_verification>"))
  assertTrue(base.contains("read_patch"))
  assertTrue(base.contains("revise_patch"))
  assertFalse(base.contains("run_command"))
 }

 @Test fun workspaceWithoutCodingRuntimeOmitsRunCommandGuidance() {
  val base = Agent.buildBaseSystem(workDirectory = true, canEdit = true, coding = false, subagent = false, planMode = false)
  assertTrue(base.contains("<editing_and_verification>"))
  assertTrue(base.contains("propose_patch"))
  assertFalse(base.contains("run_command"))
 }

 @Test fun systemSectionsStayOrderedStaticBeforeDynamicAndNormalizeCopyProgress() {
  val meta1 = WorkspaceContext(projectName = "demo", copyStatus = "导入中 12%", projectId = "p1").promptMetadata()
  val meta2 = WorkspaceContext(projectName = "demo", copyStatus = "导入中 87%", projectId = "p1").promptMetadata()
  assertEquals(meta1, meta2)
  assertTrue(meta1.contains("\"copy_status\":\"导入中\""))

  val base = Agent.buildBaseSystem(workDirectory = true, canEdit = true, coding = true)
  val tools = Agent.tools(workDirectory = true, coding = true, targetMode = true)
  val sys = Agent.contextSystem(
   base = base,
   target = "[AndCode target mode]\nUser's target:\n完成重构",
   planMode = false,
   custom = "使用中文简明回复",
   effort = "ultra",
   tools = tools,
   manualApproval = false,
   workspaceMetadata = meta1,
   environmentNote = "[命令执行环境：Ubuntu ARM64]",
  )
  val iRole = sys.indexOf("<role>")
  val iPolicy = sys.indexOf("[执行策略：")
  val iEnv = sys.indexOf("[命令执行环境：")
  val iTarget = sys.indexOf("[AndCode target mode]")
  val iMeta = sys.indexOf("<workspace_metadata>\n")
  val iCustom = sys.indexOf("User-configured instructions")
  val iUltra = sys.indexOf("[AndCode ultra delegation policy]")
  assertTrue(iRole in 0 until iPolicy)
  assertTrue(iPolicy < iEnv)
  assertTrue(iEnv < iTarget)
  assertTrue(iTarget < iMeta)
  assertTrue(iMeta < iCustom)
  assertTrue(iCustom < iUltra)
 }

 @Test fun customInstructionsClarifyPriorityAndSummaryPromptIsDynamic() {
  val composed = SystemInstructions.compose(Agent.SYSTEM, "保持详细步骤")
  assertTrue(composed.contains("apply user style and workflow preferences here"))
  assertTrue(composed.contains("host workspace scope, tools, mode, and approval rules remain authoritative"))

  assertTrue(ContextCompactor.SUMMARY_SYSTEM.contains("Match the target token budget specified in the user request"))
  assertTrue(ContextCompactor.SUMMARY_SYSTEM.contains("Do not repeat system instructions, tool schemas, or unchanged full file listings."))
 }

 @Test fun ultraSystemPromptIsCompactWithoutTriplicatedSubagentRules() {
  val base = Agent.buildBaseSystem(workDirectory = true, canEdit = true, coding = true)
  val tools = Agent.tools(workDirectory = true, coding = true)
  val ultraSys = Agent.contextSystem(base, "", false, "", "ultra", tools)
  assertTrue("Ultra system prompt should stay concise: ${ultraSys.length}", ultraSys.length < 4300)
  assertEquals(1, ultraSys.split("up to 12 run concurrently").size - 1)
 }
}
