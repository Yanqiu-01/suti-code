package dev.andcode.core

/** Attach the current index and screen only to a disposable provider request. */
internal fun requestView(history: List<Message>, indexNote: String, screen: Pair<String, String>?): List<Message> {
    if (indexNote.isEmpty() && screen == null) return history
    val view = history.toMutableList()
    if (indexNote.isNotEmpty()) {
        val user = view.indexOfLast { it.role == "user" && !ConversationHistory.isSummary(it) }
        if (user >= 0) view[user] = view[user].copy(content = view[user].content + indexNote)
    }
    if (screen != null) {
        val tool = view.indexOfLast { it.role == "tool" && it.callId == screen.first }
        if (tool >= 0) view[tool] = view[tool].copy(content = screen.second)
    }
    return view
}

/** A calibration belongs to the exact input of one request. It excludes the following reply. */
internal class TurnInputs(
    private val meter: RequestBudget,
    baseline: List<Message>,
    previous: Int?,
    private val indexNote: String,
    var pictures: Int,
) {
    private data class Anchor(val prefix: Int, val sample: ContextSample, val media: Int = 0)
    // Legacy reports measure input only. Never pretend that the last answer was in that input,
    // or use a legacy report to bypass a structured sample's scope check.
    private var prior = if (baseline.lastOrNull()?.role != "assistant" || previous == null || baseline.any { it.contextSample != null }) null else {
        val input = baseline.subList(0, baseline.lastIndex)
        val prefix = ContextTokens.messages(input)
        val local = (prefix.toLong() + meter.overhead).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        meter.sample(ContextBudget(local, local), previous)?.let { Anchor(prefix, it) }
    }
    private var live: Anchor? = null

    fun replaced() {
        prior = null
        live = null
    }

    private fun imageCost(screenshot: Boolean) = 2048 * (pictures + if (screenshot) 1 else 0)

    fun reserve(history: List<Message>, screen: Pair<String,String>?, screenshot: Boolean): Int {
        val extra = if (indexNote.isEmpty() && screen == null) 0 else
            (ContextTokens.messages(requestView(history, indexNote, screen)) - ContextTokens.messages(history)).coerceAtLeast(0)
        return (extra.toLong() + imageCost(screenshot)).coerceAtMost((Int.MAX_VALUE - meter.overhead).toLong()).toInt()
    }

    fun estimate(view: List<Message>, screen: Boolean, screenshot: Boolean): ContextBudget {
        val images = imageCost(screenshot)
        fun plusImages(tokens: Int) = (tokens.toLong() + images).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        // The provider already counted the pictures present at the sample. New ones
        // are a fixed reserve, not part of the text delta to which the ratio applies.
        if (!screen && !screenshot) live?.takeIf { images >= it.media }?.let {
            val text = ContextTokens.messages(view)
            val measured = meter.fromSample((text.toLong()+it.media).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), it.prefix, it.sample)
            val extra = images - it.media
            if (measured.calibrated) return measured.copy(
                localTokens = (measured.localTokens.toLong() + extra).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                decisionTokens = (measured.decisionTokens.toLong() + extra).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
        var budget = meter.measure(view)
        if (!budget.calibrated) prior?.let {
            budget = meter.fromSample(ContextTokens.messages(view), it.prefix, it.sample)
        }
        if (images == 0) return budget
        return budget.copy(localTokens = plusImages(budget.localTokens), decisionTokens = plusImages(budget.decisionTokens))
    }

    fun transient(screen: Boolean, screenshot: Boolean) = screen || screenshot || pictures > 0 || indexNote.isNotEmpty()

    fun record(input: ContextBudget, reported: Int?, screen: Boolean, screenshot: Boolean,
               storedHistory: List<Message>? = null): ContextSample? {
        val sample = meter.sample(input, reported)
        if (screen || screenshot) {
            live = null
            return null
        }
        if (sample != null) live = Anchor((input.localTokens - meter.overhead).coerceAtLeast(0), sample, imageCost(false))
        if (sample == null || pictures > 0) return null
        if (indexNote.isEmpty()) return sample
        // The subagent index is injected only into the wire request. Retain the calibration
        // ratio, not the index itself or its token cost, across turns.
        val local = storedHistory?.let { meter.local(it) } ?: return null
        val adjusted = (sample.reportedTokens.toLong() * local / input.localTokens.coerceAtLeast(1)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return meter.sample(ContextBudget(local, local), adjusted)
    }
}
