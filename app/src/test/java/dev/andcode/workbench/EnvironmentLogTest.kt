package dev.andcode.workbench

import org.junit.Assert.*
import org.junit.Test

class EnvironmentLogTest {
 @Test fun emptyAndShortLogsAreUnchanged(){
  assertEquals("",environmentLogPreview(""));assertEquals("first\nlast\n",environmentLogPreview("first\nlast\n"))
 }
 @Test fun packageListsShowAtMostTheLastOneHundredTwentyLines(){
  val source=(1..1000).joinToString("\n"){"package-$it"}
  val preview=environmentLogPreview(source)
  assertEquals(120,preview.lines().size);assertTrue(preview.startsWith("package-881\n"));assertTrue(preview.endsWith("package-1000"))
 }
 @Test fun singleHugeLineIsBoundedAndKeepsItsTail(){
  val source="x".repeat(15000)+"FINAL_MARKER"
  val preview=environmentLogPreview(source)
  assertEquals(6000,preview.length);assertTrue(preview.endsWith("FINAL_MARKER"))
 }
 @Test fun characterTruncationNeverBeginsInsideASurrogatePair(){
  val preview=environmentLogPreview("😀"+"x".repeat(5999))
  assertEquals("x".repeat(5999),preview);assertFalse(preview.first().isLowSurrogate())
 }
 @Test fun lineAndCharacterBudgetsApplyTogether(){
  val preview=environmentLogPreview((1..400).joinToString("\n"){"😀".repeat(200)+" $it"})
  assertTrue(preview.length<=6000);assertTrue(preview.lines().size<=120);assertTrue(preview.endsWith(" 400"));assertFalse(preview.first().isLowSurrogate())
 }
}
