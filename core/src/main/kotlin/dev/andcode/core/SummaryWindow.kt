package dev.andcode.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * All segments and retries share one deadline. Explicit zero disables it for callers that opt out.
 */
internal class SummaryWindow(
    protocol: Protocol,
    private val policy: RetryPolicy,
    private val clock: () -> Long = System::nanoTime,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val forceBounded: Boolean = false,
) {
    constructor(protocol: Protocol, policy: RetryPolicy, clock: () -> Long) :
        this(protocol, policy, clock, DEFAULT_TIMEOUT_MILLIS, false)
    private val bounded = timeoutMillis > 0L && (forceBounded || protocol == Protocol.CHAT || protocol == Protocol.RESPONSES)
    private val start = clock()
    private val shared = RetrySession(policy, clock).also { if (bounded) it.remainingMillis = ::remaining }
    fun remaining() = if (!bounded) Long.MAX_VALUE else (timeoutMillis - ((clock() - start) / 1_000_000L).coerceAtLeast(0)).coerceAtLeast(0)

    suspend fun <T : Any> segment(request: suspend (RetrySession) -> T): T? {
        currentCoroutineContext().ensureActive()
        if (!bounded) return request(RetrySession(policy, clock))
        val left = remaining()
        if (left == 0L) return null
        // Cancel the in-flight call or retry delay at the same deadline.
        val result = withTimeoutOrNull(left) { request(shared) }
        currentCoroutineContext().ensureActive()
        return result?.takeIf { remaining() > 0L }
    }

    companion object {
        const val AUTO_COMPACTION_TIMEOUT_MILLIS = 480_000L
        const val DEFAULT_TIMEOUT_MILLIS = AUTO_COMPACTION_TIMEOUT_MILLIS
        const val NO_PROGRESS_MILLIS = 300_000L
    }
}
