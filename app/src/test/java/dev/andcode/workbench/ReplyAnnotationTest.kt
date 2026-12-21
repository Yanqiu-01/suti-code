package dev.andcode.workbench

import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class ReplyAnnotationTest {
  @Test fun quoteCanBeSentWithoutAnyTypedText() {
    assertEquals("> 第一行\n>\n> 第三行", quotedMessageBody("第一行\n\n第三行", " ", ""))
  }

  @Test fun feedbackAndDraftAreOutsideTheQuotedBlock() {
    assertEquals("> 引用\n\n批注：这里需要说明\n\n另一个问题",
      quotedMessageBody("引用", " 这里需要说明 ", "另一个问题"))
    assertEquals("普通消息", quotedMessageBody("", "不会串到普通消息", "普通消息"))
  }

  @Test fun quoteIsOwnedByItsConversationAndOnlyMatchingSubmissionClearsIt() {
    val p = Rows.Project().apply { id = "p" }
    val t = Rows.Task().apply { id = "t"; projectId = "p" }
    val selection = "p\u0000t" to "原回复"
    val open = WorkbenchUi(project = p, task = t, quotedSelection = selection, quotedFeedback = "留着")
    val submitted = checkNotNull(open.activeChatQuote)
    val other = open.copy(task = Rows.Task().apply { id = "other"; projectId = "p" })
    assertNull(other.activeChatQuote)
    val updated = open.copy(quotedFeedback = "修改后")
    assertSame(updated, updated.withoutSubmittedQuote(submitted))
    assertNull(open.withoutSubmittedQuote(submitted).activeChatQuote)
    assertNull(open.copy(quotedSelection = null).activeChatQuote)
  }
}
