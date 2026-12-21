package dev.andcode.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExpandedReadLimitTest {
  @Rule @JvmField val temp = TemporaryFolder()

  @Test
  fun readsLargeFileInOnePageWhenItFitsAndLabelsOnlyOverflowAsPartial(): Unit = runBlocking {
    val workspace = Workspace(temp.newFolder("expanded-read"))
    val oneShot = "x".repeat(150_000)
    workspace.write("LargeOneShot.kt", oneShot)

    val complete = workspace.readPage("LargeOneShot.kt")
    assertEquals("1: $oneShot", complete.text)
    assertFalse(complete.hasMore)
    assertFalse(complete.partial)
    assertFalse(complete.toolText().contains("分段读取结果"))

    workspace.write("BeyondOnePage.kt", "y".repeat(180_000))
    val partial = workspace.readPage("BeyondOnePage.kt")
    assertTrue(partial.hasMore)
    assertTrue(partial.partial)
    assertTrue(partial.toolText().contains("以下为分段读取结果"))
  }
}
