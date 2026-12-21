package dev.andcode.core

import org.junit.Assert.*
import org.junit.Test

class ReplyPreviewTest {
 @Test fun throttlesCopiesWithoutLosingFragments(){
  var now=0L;val preview=ReplyPreview(clock={now})
  assertEquals("a",preview.append("a"));repeat(1000){assertNull(preview.append("b"))}
  now=50_000_000L;assertEquals("a"+"b".repeat(1000)+"c",preview.append("c"))
  assertEquals("a"+"b".repeat(1000)+"c",preview.snapshot())
 }
 @Test fun finalSnapshotContainsUnpublishedTail(){
  val preview=ReplyPreview(clock={0});assertEquals("first",preview.append("first"));assertNull(preview.append("-last"));assertEquals("first-last",preview.snapshot())
 }
 @Test fun emptyFragmentDoesNotConsumeInitialEmission(){val preview=ReplyPreview(clock={0});assertNull(preview.append(""));assertEquals("😀",preview.append("😀"))}
 @Test fun handlesMonotonicClockWithNegativeOrigin(){var now=-90_000_000L;val preview=ReplyPreview(clock={now});assertEquals("a",preview.append("a"));now+=23_999_999L;assertNull(preview.append("b"));now++;assertEquals("abc",preview.append("c"))}
}
