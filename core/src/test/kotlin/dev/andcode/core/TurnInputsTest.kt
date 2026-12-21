package dev.andcode.core

import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.*
import org.junit.Test

class TurnInputsTest {
    private val config = ApiConfig("a", "test", "https://example.test/", "gpt", Protocol.CHAT, "")
    private val meter = RequestBudget(config, "system", JsonArray(emptyList()), true)
    private val history = listOf(Message("user", "a".repeat(21000)))

    @Test fun samePictureAndIndexCountOnceAndDoNotLeak() {
        val inputs = TurnInputs(meter, emptyList(), null, "[index]", 1)
        val view = requestView(history, "[index]", null)
        assertFalse(history.single().content.contains("[index]"))
        assertTrue(view.single().content.endsWith("[index]"))
        val first = inputs.estimate(view, false, false)
        assertEquals(meter.local(view) + 2048, first.localTokens)
        assertNull(inputs.record(first, 10_000, false, false))
        assertEquals(10_000, inputs.estimate(view, false, false).decisionTokens)
        val next = inputs.estimate(view + Message("assistant", "done"), false, false)
        assertTrue(next.decisionTokens in 10001..10100)
        inputs.replaced()
        assertFalse(inputs.estimate(view, false, false).calibrated)
    }
    @Test fun liveReportOverridesOlderSampleButNotAfterAScreenshot() {
        val old = meter.sample(meter.measure(history), 8000)
        val prior = history + Message("assistant", "old", contextSample=old)
        val inputs = TurnInputs(meter, prior, 7500, "[index]", 0)
        val view = requestView(prior + Message("user", "continue"), "[index]", null)
        val initial = inputs.estimate(view, false, false)
        assertEquals(8000, initial.sampleInputTokens)
        assertNull(inputs.record(initial, 11111, false, false))
        assertEquals(11111, inputs.estimate(view, false, false).decisionTokens)
        val screenshot = inputs.estimate(view, false, true)
        assertNull(inputs.record(screenshot, 13000, false, true))
        assertEquals(8000, inputs.estimate(view, false, false).sampleInputTokens)
    }
    @Test fun deadlineIsAbsoluteAndOuterCancellationIsNotSwallowed():Unit = runBlocking {
        var now = 0L
        val window = SummaryWindow(Protocol.RESPONSES, RetryPolicy().persistent()) { now }
        assertEquals(480_000L, window.remaining())
        now = 479_999_000_000L
        assertNull(window.segment { delay(1000); 1 })
        now += 1_000_000L
        assertNull(window.segment { error("late request") })
        val other = SummaryWindow(Protocol.CHAT, RetryPolicy())
        val error = runCatching { withTimeout(10) { other.segment { delay(1000); 1 } } }.exceptionOrNull()
        assertTrue(error is TimeoutCancellationException)
    }
}
