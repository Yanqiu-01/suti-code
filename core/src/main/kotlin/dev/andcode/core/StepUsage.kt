package dev.andcode.core

import kotlinx.serialization.json.*

/** Only numbers and a phase cross the parser/UI boundary. Never retain reasoning text. */
data class StepUsage(
    val tokens: Int? = null,
    val estimated: Boolean = true,
    val phase: Phase = Phase.WAIT,
    val retry: Int = 0,
    val part: Int = 0,
    val done: Int = 0,
    val at: Long = 0L,
    val idleLimitSeconds: Long? = 180L,
) {
    val idleSeconds: Long get() = if (at == 0L) 0L else (System.nanoTime() - at) / 1_000_000_000L
    val hint: String? get() = idleLimitSeconds?.takeIf { it > 0L }
        ?.let { limit -> idleSeconds.takeIf { phase != Phase.RETRY && it >= 30 }
            ?.let { "无进展 ${it}秒 · ${limit}秒超时" } }
    enum class Phase { WAIT, THINK, TEXT, ARGUMENTS, RETRY }
}

/** Per-response cumulative usage. OpenAI output already includes reasoning tokens. */
internal fun JsonObject.outputCount(protocol: Protocol): Int? {
    fun JsonObject.n(field: String) = (get(field) as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
    fun JsonObject.output() = n("output_tokens") ?: n("completion_tokens")
    return when (protocol) {
        Protocol.CHAT -> obj("usage").output()
        Protocol.RESPONSES -> obj("response").obj("usage").output() ?: obj("usage").output()
        Protocol.CLAUDE -> obj("usage").output() ?: obj("message").obj("usage").output()
        Protocol.GEMINI -> with(obj("usageMetadata")) {
            val answer = n("candidatesTokenCount")
            val thoughts = n("thoughtsTokenCount")
            if (answer == null && thoughts == null) null
            else ((answer ?: 0).toLong() + (thoughts ?: 0)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
    }
}

// Count units before rounding so splitting the stream into smaller deltas cannot inflate it.
internal fun outputUnits(text: String): Long {
    var units = 0L
    for (c in text) units += when {
        c.code < 128 -> 1
        c.isLowSurrogate() -> 0
        else -> 4
    }
    return units
}
internal fun outputEstimate(units: Long) = ((units + 3L) / 4L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

internal class StreamUsage(private val publish: (StepUsage) -> Unit) {
    private var phase = StepUsage.Phase.WAIT
    private var progressAt = 0L
    private var units = 0L
    private var atReport = 0L
    private var reported: Int? = null
    private var last: StepUsage? = null

    fun delta(text: String, kind: StepUsage.Phase) {
        if (text.isEmpty()) return
        if (text.isNotBlank()) progressAt = System.nanoTime()
        units += outputUnits(text)
        phase = kind
    }

    fun frame(value: Int?) {
        if (value != null && value >= (reported ?: -1)) {
            if (value > (reported ?: 0)) progressAt = System.nanoTime()
            reported = value
            atReport = units
        }
        val extra = outputEstimate(units - atReport)
        if (reported == null && extra == 0) return
        val count = ((reported ?: 0).toLong() + extra).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val snapshot = StepUsage(count, reported == null || extra > 0, phase, at = progressAt)
        if (snapshot != last) { last = snapshot; publish(snapshot) }
    }

    fun finish(reply: ModelReply): ModelReply {
        val exact = reply.outputTokens ?: reported?.takeIf { atReport == units }
        val estimated = if (exact == null) maxOf(last?.tokens ?: 0, outputEstimate(maxOf(units,
            outputUnits(reply.text) + reply.calls.sumOf { outputUnits(it.arguments) }))) else 0
        val snapshot = StepUsage(exact ?: estimated.takeIf { it > 0 }, exact == null, phase)
        if (snapshot != last) publish(snapshot)
        return reply.copy(outputTokens = exact)
    }
}

internal fun ModelReply.outputSnapshot(): StepUsage {
    val count = outputTokens ?: outputEstimate(outputUnits(text) + calls.sumOf { outputUnits(it.arguments) })
    return StepUsage(count, outputTokens == null, if (calls.isEmpty()) StepUsage.Phase.TEXT else StepUsage.Phase.ARGUMENTS)
}
