package dev.andcode.core

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/** Retry classified transient transport failures with exponential backoff within a time budget.
 *  maxAttempts == 0 means unlimited retries inside maxWaitMillis. */
data class RetryPolicy(
 val maxAttempts:Int=UNLIMITED_ATTEMPTS,
 val baseDelayMillis:Long=2_000,
 val maxDelayMillis:Long=30_000,
 val maxWaitMillis:Long=DEFAULT_MAX_WAIT_MILLIS,
 val unlimitedWait:Boolean=false,
) {
 init {
  require(
   maxAttempts in 0..1000 &&
    baseDelayMillis in 0..30_000 &&
    maxDelayMillis in baseDelayMillis..120_000 &&
    maxWaitMillis in 0..MAX_CONFIGURABLE_WAIT_MILLIS
  )
 }
 fun persistent():RetryPolicy = copy(maxAttempts=UNLIMITED_ATTEMPTS,maxWaitMillis=0L,unlimitedWait=true)
 fun waitMillis(failure:ApiFailure,attempt:Int,waited:Long,jitter:Double=Random.nextDouble()):Long? {
  if(!failure.retryable || failure.retryForbidden)return null
  if(maxAttempts>0 && attempt>=maxAttempts)return null
  val exponential=(baseDelayMillis*(1L shl (attempt-1).coerceIn(0,6))).coerceAtMost(maxDelayMillis)
  val backoff=(exponential*(0.85+0.3*jitter.coerceIn(0.0,1.0))).toLong().coerceAtMost(maxDelayMillis)
  val rawServerWait=failure.retryAfterMillis?:0L
  val isRateLimit=failure.kind==FailureKind.RATE_LIMIT
  val serverCap=when {
   failure.statusCode in setOf(502,504,520,521,522,523,524,525,526,530) -> minOf(maxDelayMillis,10_000L)
   failure.statusCode!=null && failure.statusCode in 500..599 -> minOf(maxDelayMillis,15_000L)
   else -> maxDelayMillis
  }
  val serverWait=if(unlimitedWait || isRateLimit) rawServerWait else rawServerWait.coerceAtMost(serverCap)
  val wait=maxOf(backoff,serverWait)
  if(unlimitedWait)return wait
  if(waited>=maxWaitMillis)return null
  // For rate limits, a far reset ends this run; do not shorten the server's cooldown and hammer it.
  if(isRateLimit && (serverWait>maxDelayMillis || waited+serverWait>maxWaitMillis))return null
  if(wait<=maxDelayMillis && waited+wait<=maxWaitMillis)return wait
  val remaining=maxWaitMillis-waited
  return if((!isRateLimit || serverWait==0L) && remaining>=1_000L) minOf(remaining,maxDelayMillis) else null
 }
 companion object {
  const val UNLIMITED_ATTEMPTS=0
  const val DEFAULT_MAX_WAIT_MINUTES=5
  const val DEFAULT_MAX_WAIT_MILLIS=DEFAULT_MAX_WAIT_MINUTES*60_000L
  const val MAX_CONFIGURABLE_WAIT_MILLIS=30*60_000L
  fun forMinutes(minutes:Int):RetryPolicy =
   if(minutes<=0) RetryPolicy(maxAttempts=1,maxWaitMillis=0L)
   else RetryPolicy(maxAttempts=UNLIMITED_ATTEMPTS,maxWaitMillis=minutes.coerceIn(1,30)*60_000L)
  fun retryAfter(raw:String?,now:Long=System.currentTimeMillis()):Long? {
   val text=raw?.trim()?.takeIf{it.isNotEmpty()}?:return null
   text.toLongOrNull()?.let{return if(it>=0)(it.coerceAtMost(Long.MAX_VALUE/1000)*1000) else null}
   return runCatching{(ZonedDateTime.parse(text,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()-now).coerceAtLeast(0)}.getOrNull()
  }
 }
}
data class RetryNotice(
 val failedAttempt:Int,
 val maxAttempts:Int,
 val delayMillis:Long,
 val reason:String,
 val waitedMillis:Long=0L,
 val maxWaitMillis:Long=0L,
)
typealias RetryListener = suspend (RetryNotice)->Unit
