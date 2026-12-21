package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class BackgroundCurlTest {
 private suspend fun transfer(server:HttpServer,native:Boolean):String {
  val args=buildJsonObject{
   put("url","http://127.0.0.1:${server.address.port}/data?q=abc");put("method","PATCH")
   put("headers",buildJsonArray{add("X-Test: demo");add("Content-Type: text/plain")})
   put("body","@文字 & a=b")
  }
  val request=BackgroundCurl.parse(args)
  return if(native)request.native{argv->ProcessBuilder(argv).redirectErrorStream(true).start()} else request.http()
 }
 @Test fun actualCurlAndHttpUseLiteralBodyCorrectHeadersAndStatus():Unit=runBlocking {
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0);val hits=AtomicInteger()
  server.createContext("/data"){e->
   val value=listOf(e.requestMethod,e.requestURI.rawQuery,e.requestHeaders.getFirst("X-Test"),e.requestBody.bufferedReader().readText()).joinToString("|")
   hits.incrementAndGet();val bytes=value.toByteArray();e.responseHeaders.add("Content-Type","text/plain; charset=utf-8");e.sendResponseHeaders(201,bytes.size.toLong());e.responseBody.use{it.write(bytes)}
  };server.start()
  try{for(native in listOf(true,false)){
   val result=transfer(server,native);assertTrue(result,result.startsWith("HTTP 201"));assertTrue(result,result.endsWith("PATCH|q=abc|demo|@文字 & a=b"))
  };assertEquals(2,hits.get())}finally{server.stop(0)}
 }
 @Test fun bothTransportsCancelDuringBody():Unit=runBlocking {
  for(native in listOf(true,false)){
   val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0);val entered=CountDownLatch(1);val release=CountDownLatch(1)
   server.createContext("/data"){e->e.requestBody.readBytes();e.sendResponseHeaders(200,0);e.responseBody.write(1);e.responseBody.flush();entered.countDown();release.await(12,TimeUnit.SECONDS);e.close()};server.start()
   try{
    val job=launch(Dispatchers.IO){transfer(server,native)}
    assertTrue(entered.await(5,TimeUnit.SECONDS));withTimeout(4000){job.cancelAndJoin()};assertTrue(job.isCancelled)
   }finally{release.countDown();server.stop(0)}
  }
 }
 @Test fun longReplyAndHttpFailureRemainIdentifiable():Unit=runBlocking {
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0);val hits=AtomicInteger()
  server.createContext("/data"){e->hits.incrementAndGet();e.requestBody.readBytes();val b="错误信息".repeat(15000).toByteArray();e.sendResponseHeaders(503,b.size.toLong());e.responseBody.use{it.write(b)}};server.start()
  try{for(native in listOf(false,true)){
   val text=transfer(server,native);assertTrue(text.startsWith("HTTP 503"));assertTrue("响应已截取" in text);assertTrue(text.length<19000)
  };assertEquals(2,hits.get())}finally{server.stop(0)}
 }
 @Test fun acceptsOnlyStructuredRequestFields(){
  for(arg in listOf("""{"url":"file:///data"}""","""{"url":"https://example.org","command":"ignored"}""","""{"url":"https://example.org","headers":["X-One: a\nX-Two: b"]}""","""{"url":"https://example.org","method":"GET","body":"x"}""")){
   assertTrue(runCatching{BackgroundCurl.parse(Json.parseToJsonElement(arg).jsonObject)}.isFailure)
  }
 }
 @Test fun redirectReportsLocationWithoutFollowing():Unit=runBlocking {
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  server.createContext("/old"){e->
   e.responseHeaders.add("Location","https://api.crossref.org/works")
   e.sendResponseHeaders(301,0);e.responseBody.close()
  };server.start()
  try {
   val req=BackgroundCurl.parse(buildJsonObject{put("url","http://127.0.0.1:${server.address.port}/old")})
   val res=req.http()
   assertTrue(res,res.startsWith("HTTP 301"))
   assertTrue(res,"Location: https://api.crossref.org/works" in res)
  }finally{server.stop(0)}
 }
}
