package dev.andcode.core

import okhttp3.OkHttpClient

/**
 * OkHttp's follow-up interceptor can replay 503/Retry-After:0 even when connection
 * retries are disabled. Hide only automatic-replay statuses inside that interceptor,
 * then restore the exact status before it reaches our explicit retry controller.
 * The internal marker is stripped from network responses to prevent spoofing.
 */
internal fun controlledTransport(base:OkHttpClient):OkHttpClient {
 val marker="X-AndCode-Internal-Original-Status"
 val replayStatuses=setOf(408,421,503)
 val builder=base.newBuilder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
 if(base.dispatcher.maxRequestsPerHost < 16 || base.dispatcher.maxRequests < 64) {
  base.dispatcher.maxRequests = maxOf(base.dispatcher.maxRequests, 64)
  base.dispatcher.maxRequestsPerHost = maxOf(base.dispatcher.maxRequestsPerHost, 16)
 }
 return builder
  .addInterceptor{chain->
   val response=chain.proceed(chain.request());val code=response.header(marker)?.toIntOrNull()
   if(code in replayStatuses)response.newBuilder().code(requireNotNull(code)).removeHeader(marker).build() else response
  }
  .addNetworkInterceptor{chain->
   val response=chain.proceed(chain.request());val builder=response.newBuilder().removeHeader(marker)
   if(response.code in replayStatuses)builder.header(marker,response.code.toString()).code(599)
   builder.build()
  }.build()
}
