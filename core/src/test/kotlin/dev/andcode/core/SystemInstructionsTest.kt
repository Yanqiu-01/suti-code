package dev.andcode.core

import org.junit.Test
import org.junit.Assert.*

class SystemInstructionsTest {
 @Test fun blankRestoresTheExactBuiltInSystem(){assertEquals(Agent.SYSTEM,SystemInstructions.compose(Agent.SYSTEM," \n "))}
 @Test fun sourceDiscoveryUsesWorkspaceToolsInsteadOfCandidateCommands(){
  assertTrue(Agent.SYSTEM.contains("Use workspace tools for fast, structured source discovery and reading"))
  assertTrue(Agent.SYSTEM.contains("Reserve `run_command` for builds, tests, and runtime diagnostics"))
  assertTrue(Agent.tools(coding=true).toString().contains("Use workspace tools (list_files, glob, find_files, grep) for source discovery and reading"))
  for(prompt in listOf(Agent.SYSTEM,Agent.systemFor(Agent.READ_ONLY_METADATA,false),Agent.contextSystem(Agent.SYSTEM,"",true,"","",Agent.tools(planMode=true)),ContextCompactor.SUMMARY_SYSTEM,Agent.tools(coding=true,access=PhoneAccess(true,true,true)).toString())){
   assertFalse("Prompt should not contain untrusted wording",prompt.contains("untrusted",ignoreCase=true))
   assertFalse("Prompt should not force Chinese",prompt.contains("Reply in Chinese",ignoreCase=true))
  }
 }
 @Test fun customInstructionsStayInTheSystemWithoutDroppingScope(){val base=Agent.systemFor("HOST_SCOPE");val sys=SystemInstructions.compose(base,"  自定义\n逐行规则  ");assertTrue(sys.startsWith(base));assertTrue(sys.endsWith("自定义\n逐行规则"));assertTrue(sys.contains("HOST_SCOPE"))}
 @Test fun oversizedAndInvalidPromptsAreRejected(){assertThrows(IllegalArgumentException::class.java){SystemInstructions.validate("x".repeat(16001))};assertThrows(IllegalArgumentException::class.java){SystemInstructions.validate("a\u0000b")};assertEquals(16000,SystemInstructions.validate("x".repeat(16000)).length)}
 @Test fun customSystemTokensCountInBothReadAndWriteModes(){val base=Agent.systemFor(Agent.READ_ONLY_METADATA,false);val custom=SystemInstructions.compose(base,"偏好".repeat(400));assertTrue(ContextTokens.request(emptyList(),custom,false)>ContextTokens.request(emptyList(),base,false));assertTrue(ContextTokens.overhead(custom,true)>ContextTokens.overhead(custom,false))}
 @Test fun defaultWindowIs272kAndCompressionIs217600(){
  val p=ContextPolicy()
  assertEquals(272000,p.windowTokens);assertEquals(217600,p.triggerTokens);assertEquals(258400,p.requestLimit)
  assertEquals(10_240,p.summaryTokens)
  assertThrows(IllegalArgumentException::class.java){ContextPolicy(summaryTokens=1024)}
  assertThrows(IllegalArgumentException::class.java){ContextPolicy(summaryTokens=100_000)}
  assertTrue(ContextCompactor.SUMMARY_SYSTEM.contains("10,240"))
  assertTrue(ContextCompactor.SUMMARY_SYSTEM.contains("Full Implementation Path"))
  assertTrue(Agent.SYSTEM.contains("<communication_style>"))
 }
}
