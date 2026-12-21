package dev.andcode.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Test

class PersistentRetryModeTest {
  @Test fun disablingPersistentModeInterruptsAndRechecksBackoff() = runBlocking {
    val waiting = CompletableDeferred<Unit>()
    val policy = RetryPolicy().persistent()
    val api = ApiClient(retryPolicy = policy, retryDelay = { millis ->
      waiting.complete(Unit)
      delay(millis)
    })
    val session = RetrySession(policy)
    val retry = async {
      api.waitForRetry(
        session,
        ApiFailure(FailureKind.NETWORK, "temporary", retryable = true),
      ) {}
    }
    withTimeout(3_000) { waiting.await() }
    session.updatePolicy(RetryPolicy.forMinutes(0))
    assertFalse(withTimeout(3_000) { retry.await() })
  }
}
