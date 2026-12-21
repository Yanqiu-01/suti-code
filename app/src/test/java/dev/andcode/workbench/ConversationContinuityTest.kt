package dev.andcode.workbench

import dev.andcode.core.ContextBudget
import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class ConversationContinuityTest {
    @Test fun draftToLiveDoesNotDropOrDoubleCount() {
        val task = Rows.Task().apply { id="thread"; profileId="p"; model="m" }
        val before = WorkbenchUi(task=task, profileId="p", modelId="m", usageTokens=80_000,
            contextTokensExact=true, pendingEstimate=1200 to "")
        val sending = before.copy(pendingEstimate=null, runningId=task.id,
            liveContextBudgets=mapOf(task.id to requireNotNull(before.submissionBudget())))
        assertEquals(81_200, sending.contextMeter().used)
        val active = sending.copy(liveContextBudgets=mapOf(task.id to ContextBudget(160000,81201,80000)))
        assertEquals(81_201, active.contextMeter().used)
        val settled = active.copy(runningId="", savedBudget=ContextBudget(165000,83200,81201))
        assertEquals(83_200, settled.contextMeter().used)
        assertNull(settled.copy(modelId="other").contextAnchor())
    }

    @Test fun continuousTextIncludesAllPagesAndOneHeaderPerTable() {
        val source = "起点\n\n" + "段落\n\n".repeat(45) + "文".repeat(5000) + "\n\n|甲|乙|\n|---|---|\n" +
            "|1|2|\n".repeat(30) + "\n终点"
        assertTrue(markdownPages(source).size > 1)
        val blocks = continuousMarkdown(source)
        assertEquals("终点", (blocks.last() as MarkdownBlock.Paragraph).text.trim())
        assertEquals(30, blocks.filterIsInstance<MarkdownBlock.Table>().single().rows.size)
        assertEquals(5000, blocks.filterIsInstance<MarkdownBlock.Paragraph>().sumOf { p -> p.text.count { it=='文' } })
    }
}
