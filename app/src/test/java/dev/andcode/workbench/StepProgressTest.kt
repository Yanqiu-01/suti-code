package dev.andcode.workbench

import dev.andcode.core.StepUsage
import dev.andcode.workbench.data.Rows
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StepProgressTest {
    private fun row(key: String, type: String, state: String = "COMPLETED") = Rows.Event().apply {
        id = key; kind = type; taskId = "t"; status = state
    }
    @Test fun prefacesPairWithTheirToolsAndNotTheAnswer() {
        val rows = listOf(row("a", "assistant_step").apply { detail = "先读文件" },
            row("b", "read_file"), row("c", "grep"), row("d", "assistant_step").apply { outputTokens = 9 },
            row("e", "run_command", "FAILED"), row("f", "assistant").apply { detail = "完成" })
        val items = transcript(rows, "COMPLETED")
        val groups = progressBlocks((items.first() as TranscriptItem.Activity).steps)
        assertEquals(listOf("a", "d"), groups.map { it.lead?.id })
        assertEquals(listOf("b", "c"), groups[0].tools.map { it.id })
        assertTrue(groups[1].needsAttention)
        assertEquals("f", (items.last() as TranscriptItem.Reply).e.id)
    }
    @Test fun retryDoesNotLoseCurrentReplyAndNewTurnCannotInheritIt() {
        val events = listOf(row("u", "user"), row("a", "assistant", "RUNNING"), row("r", "retry"))
        assertEquals("a", activeReply(events,"t")?.id)
        assertNull(activeReply(events, "other"))
        assertNull(activeReply(events + row("v","user"), "t"))
        assertEquals("约 1,286 tokens", usageLabel(1286, true))
        assertEquals("0 tokens", usageLabel(0, false))
    }
    @Test fun pureThinkingIsLocalAndEndingUsesTheLatestValue() = runTest {
        var writes = 0
        val streams = ReplyStreams(backgroundScope, checkpoint = { _,_,_ -> writes++ })
        streams.open("t", "a")
        val view = streams.observeUsage("t", "a")
        streams.offerUsage("other", "a", StepUsage(300))
        assertNull(streams.latestUsage("t", "a"))
        repeat(75) { streams.offerUsage("t", "a", StepUsage(it, true, StepUsage.Phase.THINK)) }
        runCurrent()
        assertEquals(74, view.value?.tokens); assertEquals(0, writes)
        assertTrue(streams.offer("t", "a", "开头"))
        streams.offerUsage("t", "a", StepUsage(56, false))
        assertEquals(56, streams.latestUsage("t", "a")?.tokens)
        streams.end("a"); streams.offerUsage("t", "a", StepUsage(99))
        assertNull(view.value); assertNull(streams.latestUsage("t", "a"))
    }
    @Test fun cumulativeOutputTokensAccumulateWithinTurnResetAcrossTurnsAndSumWholeSession() {
        val events = listOf(
            row("u1", "user"),
            row("s1", "assistant_step").apply { outputTokens = 199; outputEstimated = false },
            row("t1", "curl"),
            row("s2", "assistant_step").apply { outputTokens = 166; outputEstimated = false },
            row("s3", "assistant_step").apply { outputTokens = 136; outputEstimated = true },
            row("r1", "assistant").apply { outputTokens = 400; outputEstimated = false },
            row("u2", "user"),
            row("s4", "assistant_step").apply { outputTokens = 120; outputEstimated = false },
            row("r2", "assistant", "RUNNING"),
        )
        val priors = computeTurnPriorTokens(events)
        assertEquals("199 tokens", cumulativeUsageLabel(199, false, priors.getValue("s1")))
        assertEquals("累计 365 tokens（+166）", cumulativeUsageLabel(166, false, priors.getValue("s2")))
        assertEquals("累计约 501 tokens（+136）", cumulativeUsageLabel(136, true, priors.getValue("s3")))
        assertEquals("累计约 901 tokens（+400）", cumulativeUsageLabel(400, false, priors.getValue("r1")))
        // Second turn starts fresh; running reply still shows turn cumulative even before step tokens arrive.
        assertEquals("120 tokens", cumulativeUsageLabel(120, false, priors.getValue("s4")))
        assertEquals("累计 120 tokens", cumulativeUsageLabel(null, true, priors.getValue("r2")))
        assertEquals("累计约 150 tokens（+30）", cumulativeUsageLabel(30, true, priors.getValue("r2")))

        val turnAccum = computeTurnAccum(events, "t")
        assertEquals(120L, turnAccum.tokens)
        assertFalse(turnAccum.estimated)

        val sessionTotal = computeSessionOutputTokens(events, "t")
        assertEquals(1021L, sessionTotal.tokens)
        assertTrue(sessionTotal.estimated)
    }
    @Test fun resolvConfPrefersActiveSystemDnsWithGlibcThreeServerLimit() {
        val servers = listOf(
            java.net.InetAddress.getByName("127.0.0.1"),
            java.net.InetAddress.getByName("fe80::1"),
            java.net.InetAddress.getByName("2400:3200::1"),
            java.net.InetAddress.getByName("192.168.1.1"),
            java.net.InetAddress.getByName("198.18.0.2"),
            java.net.InetAddress.getByName("10.0.0.1"),
        )
        val picked = resolveNameservers(servers)
        assertEquals(listOf("192.168.1.1", "198.18.0.2", "223.5.5.5"), picked)
        val conf = formatResolvConf(picked)
        assertTrue(conf.contains("options timeout:2 attempts:2"))
        assertEquals(3, conf.lines().count { it.startsWith("nameserver ") })
        assertEquals(listOf("223.5.5.5", "1.1.1.1", "8.8.8.8"), resolveNameservers(emptyList()))
    }
}
