package dev.andcode.core

/** A retry window normally starts on the first failure. A caller may also impose an
 * earlier absolute deadline. Never shorten a server's backoff to fit it. */
 internal class RetrySession(
  @Volatile private var policy:RetryPolicy,
  private val clock:()->Long=System::nanoTime,
 ) {
 private var started:Long?=null
 private var scheduledWaitMillis=0L
 private var retries=0
 private fun elapsed(now:Long)=maxOf(scheduledWaitMillis,started?.let{((now-it)/1_000_000L).coerceAtLeast(0L)}?:0L)
 internal var remainingMillis:(()->Long)?=null
 private val policyChanges=kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
 internal fun updatePolicy(next:RetryPolicy){policy=next;policyChanges.trySend(Unit)}
 internal suspend fun awaitPolicyChange(){policyChanges.receive()}

 fun next(failure:ApiFailure,reason:String):RetryNotice? {
  val now=clock()
  if(started==null)started=now
  val used=elapsed(now)
  val failedAttempt=retries+1
  val wait=policy.waitMillis(failure,failedAttempt,used)?:return null
  val left=remainingMillis?.invoke()
  if(left!=null && wait>=left)return null
  retries++
  scheduledWaitMillis=used+wait
  val limit=if(left==null)policy.maxWaitMillis else minOf(used+left,if(policy.unlimitedWait)Long.MAX_VALUE else policy.maxWaitMillis)
  return RetryNotice(failedAttempt,policy.maxAttempts,wait,reason,used,limit)
 }

 fun exhausted(failure:ApiFailure):ApiFailure {
  if(retries==0 || failure.retryForbidden)return failure
  val spent=elapsed(clock())/1000
  val reason=failure.message?.takeIf{it.isNotBlank()}?:failure.javaClass.simpleName
  return ApiFailure(failure.kind,"$reason\n已自动重试 $retries 次，用时约 $spent 秒；本次请求已停止。",failure.statusCode,failure.retryAfterMillis,retryable=false,retryForbidden=true,sizeLimit=failure.sizeLimit,contextLimit=failure.contextLimit)
 }
}
