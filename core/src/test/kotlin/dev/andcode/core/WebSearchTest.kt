package dev.andcode.core

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.*
import org.junit.Test
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody

class WebSearchTest {
 private val search=WebSearchClient()
 @Test fun parsesDuckDuckGoResultTitleUrlAndSnippet(){
  val html="""<div class="result"><a class="result__a" href="https://example.com/guide">Official Guide</a><a class="result__snippet">Current documentation and examples</a></div>"""
  val results=search.parseResults(SearchEngine.DUCKDUCKGO,html)
  assertEquals(1,results.size);assertEquals("Official Guide",results.single().title);assertEquals("https://example.com/guide",results.single().url);assertTrue(results.single().snippet.contains("Current documentation"))
 }
 @Test fun parsesBingResultAndUnwrapsTrackingUrl(){
  val html="""<li class="b_algo"><h2><a href="https://example.com/releases">Latest Release</a></h2><div class="b_caption"><p>Release notes for the current version</p></div></li>"""
  val result=search.parseResults(SearchEngine.BING,html).single()
  assertEquals("Latest Release",result.title);assertEquals("https://example.com/releases",result.url);assertTrue(result.snippet.contains("Release notes"))
 }
 @Test fun parsesMobileBingWithTitleInsideLink(){
  val html="""<li class="b_algo"><a href="https://example.org/mobile"><h2>Mobile Title</h2><p>Extra label</p></a><div class="b_caption"><p>Mobile snippet</p></div></li>"""
  val result=search.parseResults(SearchEngine.BING,html).single()
  assertEquals("Mobile Title",result.title);assertEquals("https://example.org/mobile",result.url)
 }
 @Test fun parsesGoogleSearchResultWithoutNavigationCards(){
  val html="""<div class="MjjYud"><a href="https://example.com/project"><h3>Project Home</h3></a><div class="VwiC3b">Project documentation</div></div><div class="MjjYud"><a href="https://google.com/preferences"><h3>Settings</h3></a></div>"""
  val results=search.parseResults(SearchEngine.GOOGLE,html)
  assertEquals(1,results.size);assertEquals("Project Home",results.first().title);assertEquals("https://example.com/project",results.first().url)
 }
 @Test fun resultParserRejectsUnsafeAndDuplicateLinks(){
  val html="""<li class="b_algo"><h2><a href="javascript:alert(1)">Bad</a></h2></li><li class="b_algo"><h2><a href="https://example.com/a">A</a></h2></li><li class="b_algo"><h2><a href="https://example.com/a">Duplicate</a></h2></li></div>"""
  val results=search.parseResults(SearchEngine.BING,html)
  assertEquals(1,results.size);assertEquals("A",results.single().title)
 }
 @Test fun publicWebPolicyRejectsPlainHttpCredentialsAndNonstandardPorts(){
  val public=java.net.InetAddress.getByName("93.184.216.34")
  val dns:(String)->List<java.net.InetAddress> = {listOf(public)}
  assertEquals("example.org",validatePublicWebUrl("https://example.org/path",dns).host)
  for(url in listOf("http://example.org/","https://user@example.org/","https://example.org:444/"))assertThrows(IllegalArgumentException::class.java){validatePublicWebUrl(url,dns)}
 }
 @Test fun publicWebPolicyRejectsPrivateAndReservedDnsAnswers(){
  for(ip in listOf("127.0.0.1","10.0.0.4","192.168.1.5","192.0.2.10","203.0.113.8","169.254.1.1")) {
   val answer=java.net.InetAddress.getByName(ip)
   assertThrows("$ip",IllegalArgumentException::class.java){validatePublicWebUrl("https://example.org/",{listOf(answer)})}
  }
 }
 @Test fun publicWebPolicyRejectsLocalDomainEvenWithPublicDnsOverride(){
  assertThrows(IllegalArgumentException::class.java){validatePublicWebUrl("https://router.local/",{listOf(java.net.InetAddress.getByName("93.184.216.34"))})}
 }
 @Test fun trackingAndRelativeSearchLinksResolveToSources(){
  val target="https://example.org/docs?q=kotlin"
  val encoded=java.net.URLEncoder.encode(target,"UTF-8")
  assertEquals(target,search.parseResults(SearchEngine.DUCKDUCKGO,"""<div class="result"><a class="result__a" href="//duckduckgo.com/l/?uddg=$encoded">Docs</a></div>""").single().url)
  assertEquals(target,search.parseResults(SearchEngine.GOOGLE,"""<div class="g"><a href="/url?q=$encoded"><h3>Docs</h3></a></div>""").single().url)
  val b64=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(target.toByteArray())
  assertEquals(target,search.parseResults(SearchEngine.BING,"""<li class="b_algo"><h2><a href="https://www.bing.com/ck/a?u=a1$b64">Docs</a></h2></li>""").single().url)
 }
 private fun client(reply:(okhttp3.Request)->okhttp3.Response):WebSearchClient=WebSearchClient(okhttp3.OkHttpClient.Builder().followRedirects(false).addInterceptor{chain->reply(chain.request())}.build())
 private fun response(request:okhttp3.Request,code:Int=200,html:String="",type:String="text/html",location:String?=null):okhttp3.Response {
  val builder=okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("fixture")
   .body(html.toResponseBody(type.toMediaType()))
  if(location!=null)builder.header("Location",location)
  return builder.build()
 }
 @Test fun webpageReaderRemovesExecutableTextAndReportsTruncation()=kotlinx.coroutines.runBlocking {
  val web=client{request->assertNull(request.header("Authorization"));response(request,html="<title>Source</title><script>injected-code</script><main><p>body-evidence "+"a".repeat(37000)+"</p></main>")}
  val text=web.open("https://1.1.1.1/article")
  assertTrue(text.contains("标题：Source"));assertTrue(text.contains("body-evidence"));assertFalse(text.contains("injected-code"));assertTrue(text.contains("已截断"));assertTrue(text.contains("https://1.1.1.1/article"))
 }
 @Test fun readerRejectsRedirectToPrivateAddress()=kotlinx.coroutines.runBlocking {
  val web=client{request->response(request,302,location="https://127.0.0.1/secret")}
  try{web.open("https://1.1.1.1/");fail("private redirect accepted")}catch(expected:IllegalArgumentException){assertTrue(expected.message.orEmpty().contains("不允许"))}
 }
 @Test fun readerRejectsBinaryAndOversizedResponses()=kotlinx.coroutines.runBlocking {
  for((html,type) in listOf("bytes" to "application/octet-stream","a".repeat(4*1024*1024+1) to "text/html")) {
   val web=client{request->response(request,html=html,type=type)}
   try{web.open("https://1.1.1.1/");fail("unsafe response accepted")}catch(expected:IllegalArgumentException){assertTrue(expected.message.orEmpty().contains("HTML")||expected.message.orEmpty().contains("限制"))}
  }
 }
 @Test fun webToolsAreExposedInUnboundAndSubagentModes(){
  for(args in listOf(Agent.tools(workDirectory=false),Agent.tools(workDirectory=true,subagent=true))) {
   val definitions=args.map{it.jsonObject["function"]!!.jsonObject}.associateBy{it["name"].toString().trim('"')}
   assertTrue("web_search" in definitions);assertTrue("web_open" in definitions)
   val schema=definitions.getValue("web_search")["parameters"]!!.jsonObject["properties"]!!.jsonObject
   assertEquals(listOf("ALL","DUCKDUCKGO","BING","GOOGLE"),schema.getValue("engine").jsonObject["enum"]!!.jsonArray.map{it.toString().trim('"')})
  }
 }
}
