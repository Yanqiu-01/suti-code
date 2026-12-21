package dev.andcode.core

import kotlinx.serialization.json.JsonArray
import org.junit.Assert.*
import org.junit.Test

class CalibrationContinuityTest {
    private val config = ApiConfig("a", "test", "https://example.test/", "gpt", Protocol.CHAT, "")
    private val tools = JsonArray(emptyList())
    private val meter = RequestBudget(config, "system", tools, true)
    private val history = listOf(Message("user", "文字".repeat(5000)))

    @Test fun reloadIncludesLatestAnswerAndScalesTextOnly() {
        val input = meter.measure(history)
        val sample = meter.sample(input, 10_000)
        val reply = Message("assistant", "答".repeat(2000), contextSample = sample)
        val next = history + reply
        val display = meter.measure(next)
        assertTrue(display.decisionTokens > 10_000)
        assertEquals(display, HistoryCost.read(parseMessages(messagesJson(next))).calibrated(config, "system", tools, true))
        assertEquals(2048 + (1200 * display.textScale).toInt(), display.estimateAddition(1200, 2048))
        assertEquals(display, TurnInputs(meter, next, 10_000, "", 0).estimate(next, false, false))
        val changed = RequestBudget(config, "other", tools, true)
        assertFalse(TurnInputs(changed, next, 10_000, "", 0).estimate(next, false, false).calibrated)
    }

    @Test fun appendedPictureNeverInheritsTextMultiplier() {
        val turn = TurnInputs(meter, emptyList(), null, "", 1)
        val original = turn.estimate(history, false, false)
        val report = original.localTokens / 2
        assertNull(turn.record(original, report, false, false, history))
        val after = history + Message("assistant", "回复".repeat(400))
        val textOnly = turn.estimate(after, false, false)
        assertEquals(0.5, textOnly.textScale, 0.001)
        turn.pictures++
        val next = turn.estimate(after, false, false)
        assertEquals(textOnly.decisionTokens + 2048, next.decisionTokens)
        assertEquals(textOnly.localTokens + 2048, next.localTokens)
    }

    @Test fun failureBeforeNewUsageDoesNotRelabelOldInputAsCurrentTotal() {
        val old = meter.sample(meter.measure(history), 10000)
        val failed = history + Message("assistant", "回复".repeat(400), contextSample = old) + Message("user", "追问".repeat(500))
        val reloaded = HistoryCost.read(parseMessages(messagesJson(failed)))
        assertEquals(meter.measure(failed), reloaded.calibrated(config, "system", tools, true, 10000))
        assertTrue(meter.measure(failed).decisionTokens > 10000)
        assertNull(reloaded.calibrated(config, "different", tools, true, 10000))
        val legacy = history + Message("assistant", "旧答复".repeat(400))
        assertEquals(TurnInputs(meter, legacy, 10000, "", 0).estimate(legacy, false, false),
            HistoryCost.read(legacy).calibrated(config, "system", tools, true, 10000))
        val appended = legacy + Message("user", "追问")
        assertNull(HistoryCost.read(appended).calibrated(config, "system", tools, true, 10000))
        assertFalse(TurnInputs(meter, appended, 10000, "", 0).estimate(appended, false, false).calibrated)
    }

    @Test fun transientIndexIsChargedOnceAndNeverStoredAsHistory() {
        val note = "进度".repeat(1000)
        val view = requestView(history, note, null)
        val turn = TurnInputs(meter, emptyList(), null, note, 0)
        val sample = turn.record(turn.estimate(view, false, false), 12_000, false, false, history)
        assertNotNull(sample)
        assertTrue(sample!!.reportedTokens < 12_000)
        assertEquals(12_000, turn.estimate(view, false, false).decisionTokens)
        val saved = history + Message("assistant", "好", contextSample=sample)
        assertTrue(meter.measure(saved).decisionTokens < 12_000)
        val photos = TurnInputs(meter, emptyList(), null, note, 2)
        assertNull(photos.record(photos.estimate(view, false, false), 15_000, false, false, history))
        turn.replaced()
        assertFalse(turn.estimate(history, false, false).calibrated)
    }
}
