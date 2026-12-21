package dev.andcode.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class StreamContinuationTest {
    private val complete = (1..18).joinToString("\n") { i ->
        "第 $i 节：AndCode 会保留这段完整说明、精确状态和后续操作路径。"
    }

    @Test fun exactFullReplayKeepsOneCopy() {
        assertEquals(complete, mergeContinuation(complete, complete))
    }

    @Test fun fullReplayAfterAnInterruptedPrefixKeepsTheCompleteAnswer() {
        assertEquals(complete, mergeContinuation(complete.take(complete.length * 2 / 3), complete))
        assertEquals(complete, mergeContinuation(complete, complete.take(complete.length / 2)))
    }

    @Test fun genuineContinuationAppendsOnlyItsNewTail() {
        assertEquals(complete + "\n补充结论", mergeContinuation(complete, "补充结论"))
        assertEquals(complete + "\n结尾补充", mergeContinuation(complete, "${complete.takeLast(40)}\n结尾补充"))
    }

    @Test fun clearlyDifferentShortRepliesAreNotCollapsed() {
        assertNotEquals("甲问题的独立答复乙问题的独立答复", mergeContinuation("甲问题的独立答复", "乙问题的独立答复"))
        assertEquals("甲问题的独立答复乙问题的独立答复", mergeContinuation("甲问题的独立答复", "乙问题的独立答复"))
    }

    @Test fun regeneratedNearDuplicateAnswerStaysSingle() {
        val regenerated=complete.replace("这段完整说明","这份详细说明").replace("精确状态","准确状态")
        assertEquals(regenerated,mergeContinuation(complete,regenerated))
    }
}
