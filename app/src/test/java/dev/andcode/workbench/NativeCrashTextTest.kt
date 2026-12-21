package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test

class NativeCrashTextTest {
 @Test fun keepsArtFailureAndCheckConditionInsteadOfOnlyACategory(){
  val value=NativeCrashText.summarize("/apex/com.android.art/runtime/art_method.cc:752 Check failed: header != nullptr art::ArtMethod::GetOatQuickMethodHeader")!!
  assertTrue(value.text,value.text.contains("art_method.cc:752"))
  assertTrue(value.text,value.text.contains("Check failed: header != nullptr"))
  assertTrue(value.text.contains("art::ArtMethod::GetOatQuickMethodHeader"))
  assertFalse(value.text.contains("/apex/"))
  assertEquals("Android ART 运行时",DiagnosticText.nativeCategory("art::ArtMethod::GetOatQuickMethodHeader"))
 }
 @Test fun preservesThreadSuspensionTimeoutAndAllocatorFailureWords(){
  val timeout=NativeCrashText.summarize("Thread suspension timed out while waiting for mutator lock")!!.text
  assertTrue(timeout.contains("Thread suspension timed out"));assertTrue(timeout.contains("mutator lock"))
  assertEquals("Android ART 运行时",DiagnosticText.nativeCategory(timeout))
  val memory=NativeCrashText.summarize("Scudo ERROR: corrupted chunk header double free")!!.text
  assertTrue(memory.contains("corrupted"));assertTrue(memory.contains("double free"))
 }
 @Test fun removesCredentialsQuotesPrivatePathsAndUnknownPayload(){
  val text=NativeCrashText.summarize("JNI DETECTED ERROR IN APPLICATION PRIVATE_PROMPT Bearer fixture-token api_key=sk-private-key /data/user/0/private/file https://example.test/key 'some private chat' person@example.test 0x12345678")!!.text
  for(secret in listOf("PRIVATE_PROMPT","Bearer","fixture-token","api_key","sk-private-key","/data/","example.test","some private chat","person@","0x12345678"))assertFalse(secret,text.contains(secret))
  assertTrue(text.contains("JNI DETECTED ERROR"))
 }
 @Test fun filteredFingerprintDoesNotHashSecretValues(){
  val a=NativeCrashText.summarize("Check failed: header != nullptr Bearer first-private-key")!!
  val b=NativeCrashText.summarize("Check failed: header != nullptr Bearer second-private-key")!!
  assertEquals(a.text,b.text);assertEquals(a.sha256,b.sha256)
  assertEquals(64,a.sha256.length);assertTrue(a.redacted)
 }
 @Test fun unknownPayloadCannotBecomeACheckOperand(){
  val value=NativeCrashText.summarize("Check failed: PRIVATE_PROMPT != nullptr")!!
  assertFalse(value.text.contains("PRIVATE_PROMPT"));assertTrue(value.redacted)
 }
 @Test fun textAndInputAreBoundedAndClippingIsExplicit(){
  val value=NativeCrashText.summarize("art::Runtime::Abort ".repeat(10000))!!
  assertTrue(value.text.length<=2048);assertTrue(value.truncated)
  val out=StringBuilder();NativeCrashText.append(out,"abortMessage","art::Runtime::Abort ".repeat(10000))
  assertTrue(out.contains("abortMessageTruncated=true"));assertTrue(out.length<2500)
 }
 @Test fun reportedPendingExceptionRetainsTheExceptionTypeAndKnownContextReason(){
  val value=NativeCrashText.summarize("No pending exception expected: java.lang.IllegalArgumentException: 上下文接近设定容量，请立即压缩 PRIVATE_PROMPT")!!
  assertTrue(value.text,value.text.contains("java.lang.IllegalArgumentException"))
  assertTrue(value.text.contains("No pending exception expected:"));assertEquals("context_budget_exceeded",value.reason)
  assertFalse(value.text.contains("PRIVATE_PROMPT"))
 }
 @Test fun reportedPageRangeErrorKeepsItsFixedReasonCode(){
  val out=StringBuilder();NativeCrashText.append(out,"abortMessage","No pending exception expected: java.lang.IllegalArgumentException: 读取行列范围无效")
  assertTrue(out.toString(),out.contains("abortMessageReason=invalid_page_range"))
 }
 @Test fun unknownAndMissingMessagesHaveExplicitStatesWithoutRawData(){
  assertNull(NativeCrashText.summarize(null));assertNull(NativeCrashText.summarize("  "))
  val value=NativeCrashText.summarize("PRIVATE_PROMPT fixture-key")!!
  assertTrue(value.redacted);assertFalse(value.text.contains("PRIVATE"));assertFalse(value.text.contains("fixture"))
  val out=StringBuilder();NativeCrashText.append(out,"abortMessage",null)
  assertEquals("abortMessage=unavailable\n",out.toString())
 }
}
