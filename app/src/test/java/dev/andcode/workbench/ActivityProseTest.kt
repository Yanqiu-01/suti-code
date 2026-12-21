package dev.andcode.workbench

import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class ActivityProseTest {
  private val read = Rows.Event().apply { kind = "read_file"; title = "读取文件 · README.md" }

  @Test fun blankPrefaceAndEchoDoNotBecomeAnswerBody() {
    assertFalse(hasActivityProse("", listOf(read)))
    assertFalse(hasActivityProse("读取文件", listOf(read)))
    assertFalse(hasActivityProse("正在读取文件 · README.md。", listOf(read)))
  }

  @Test fun labelMatchIsSpecificToTheAdjacentToolEvenWithAnAlternateTitle() {
    val reading = Rows.Event().apply { kind = "read_file"; title = "README.md" }
    val listing = Rows.Event().apply { kind = "list_files"; title = "浏览文件" }
    assertFalse(hasActivityProse("正在读取文件…", listOf(reading)))
    assertFalse(hasActivityProse("**读取文件**", listOf(reading)))
    assertTrue(hasActivityProse("读取文件", listOf(listing)))
    assertTrue(hasActivityProse("读取文件\n发现版本号为 98。", listOf(reading)))
    assertTrue(hasActivityProse("读取文件？", listOf(reading)))
  }

  @Test fun actualProseAndToolWordsOutsideAnActivityStayVisible() {
    assertTrue(hasActivityProse("我会读取文件来核对版本号。", listOf(read)))
    assertTrue(hasActivityProse("读取文件", emptyList()))
  }
}
