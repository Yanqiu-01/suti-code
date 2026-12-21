package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test

class TargetModeTest {
 @Test fun emptyTargetAddsNoSystemPrompt(){assertEquals("",TargetMode.system("  "))}
 @Test fun targetPolicyPreservesTheGoalAndDefinesVerifiedProgress(){
  val goal="让离线缓存可恢复，并补齐回归测试"
  val system=TargetMode.system(goal)
  assertTrue(system.contains("[AndCode target mode]"));assertTrue(system.contains(goal));assertTrue(system.contains("concise, verifiable milestones"));assertTrue(system.contains("update_goal_plan"));assertTrue(system.contains("before marking implementation work complete"))
 }
 @Test fun goalIsRepeatedAsAnExplicitInstructionWithEveryUserTurn(){
  val goal="完成离线模式";val message="你好"
  val prompt=TargetMode.turnPrompt(goal,emptyList(),message)
  assertTrue(prompt.contains("[AndCode target mode]"));assertTrue(prompt.contains(goal));assertTrue(prompt.contains("[用户本轮消息]\n$message"))
  assertEquals(message,TargetMode.turnPrompt("",emptyList(),message))
 }
 @Test fun goalTrimsWhitespaceButRetainsMultilineContent(){assertEquals("整理\n测试",TargetMode.validate(" \n整理\n测试 \n"))}
 @Test fun goalRetainsLongInstructionsAndRejectsNul(){assertEquals(5000,TargetMode.validate("x".repeat(5000)).length);assertThrows(IllegalArgumentException::class.java){TargetMode.validate("bad\u0000goal")}}
 @Test fun builtInAnthropicFamilyIsUsedThroughoutMaterialTypography(){
  val bodyAndTitles=listOf(WorkbenchTypography.displayLarge,WorkbenchTypography.displayMedium,WorkbenchTypography.displaySmall,WorkbenchTypography.headlineLarge,WorkbenchTypography.headlineMedium,WorkbenchTypography.headlineSmall,WorkbenchTypography.titleLarge,WorkbenchTypography.titleMedium,WorkbenchTypography.titleSmall,WorkbenchTypography.bodyLarge,WorkbenchTypography.bodyMedium,WorkbenchTypography.bodySmall)
  val labels=listOf(WorkbenchTypography.labelLarge,WorkbenchTypography.labelMedium,WorkbenchTypography.labelSmall)
  assertTrue(bodyAndTitles.all{it.fontFamily==AndCodeDefaultFont})
  assertTrue(labels.all{it.fontFamily==AndCodeSansFont})
 }
 @Test fun bodyAndNavigationTitlesHaveAReadableHierarchy(){
  assertEquals(16f,WorkbenchTypography.bodyLarge.fontSize.value,0.01f)
  assertEquals(15f,WorkbenchTypography.bodyMedium.fontSize.value,0.01f)
  assertEquals(13f,WorkbenchTypography.bodySmall.fontSize.value,0.01f)
  assertEquals(22f,WorkbenchTypography.titleLarge.fontSize.value,0.01f)
  assertEquals(18f,WorkbenchTypography.titleMedium.fontSize.value,0.01f)
  assertEquals(16f,WorkbenchTypography.titleSmall.fontSize.value,0.01f)
  assertTrue(WorkbenchTypography.titleMedium.fontSize>WorkbenchTypography.bodyMedium.fontSize)
 }
 @Test fun maximumCustomInstructionsRemainUsableWithAMaximumTarget(){
  val state=WorkbenchUi(customSystem="x".repeat(dev.andcode.core.SystemInstructions.MAX_CHARS),targetGoal="目".repeat(800))
  assertTrue(state.projectSystem.contains(state.customSystem));assertTrue(state.projectSystem.contains(state.targetGoal))
 }
 @Test fun persistedMilestonesStayInTurnPromptWhileSystemPrefixRemainsStable(){
  val before=listOf(dev.andcode.core.GoalStep("验证","in_progress",""))
  val after=listOf(dev.andcode.core.GoalStep("验证","completed","测试退出 0"))
  val sysBefore=WorkbenchUi(targetGoal="完成开发",goalPlan=before).projectSystem
  val sysAfter=WorkbenchUi(targetGoal="完成开发",goalPlan=after).projectSystem
  assertEquals(sysBefore,sysAfter)
  assertFalse(sysAfter.contains("Persisted milestone state"))
  val turn=TargetMode.turnPrompt("完成开发",after,"继续")
  assertTrue(turn.contains("当前步骤"))
  assertTrue(turn.contains("测试退出 0"))
 }

}
