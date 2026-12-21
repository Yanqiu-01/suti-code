package dev.andcode.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

/** User stop is a normal task outcome. Only isolated work is cancelled, never the Agent owner. */
class TaskStopSignal {
 private val stopped=CompletableDeferred<Unit>()
 val requested:Boolean get()=stopped.isCompleted
 fun request(){stopped.complete(Unit)}
 fun check(){if(requested)throw ApiRequestStopped()}
 suspend fun <T> operation(block:suspend ()->T):T=coroutineScope {
  check()
  val work=async { check();block() }
  try {
   select<T> {
    stopped.onAwait {throw ApiRequestStopped()}
    work.onAwait {result->check();result}
   }
  }finally{work.cancelAndJoin()}
 }
}
