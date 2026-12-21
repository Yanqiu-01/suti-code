package dev.andcode.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Resolve and validate every destination before a search-page or result-page request. */
internal fun validatePublicWebUrl(raw:String,resolver:(String)->List<InetAddress> = {InetAddress.getAllByName(it).toList()}):URI {
 val uri=URI(raw.trim()).normalize()
 require(uri.scheme.equals("https",true) && uri.userInfo==null && uri.host!=null && uri.port in setOf(-1,443)){"只允许标准 HTTPS 网页地址"}
 val host=uri.host.lowercase().trimEnd('.')
 require(host.length<=253 && !host.endsWith(".local") && !host.endsWith(".internal") && !host.endsWith(".localhost")){"不允许访问本地或内部网络地址"}
 val addresses=resolver(host)
 require(addresses.isNotEmpty() && addresses.all(::isPublicWebAddress)){"不允许访问本地、保留或内部网络地址"}
 return uri
}
fun isPublicWebAddress(address:InetAddress):Boolean {
 if(address.isAnyLocalAddress||address.isLoopbackAddress||address.isLinkLocalAddress||address.isSiteLocalAddress||address.isMulticastAddress)return false
 if(address is Inet4Address){val b=address.address.map{it.toInt() and 255};return when {
  b[0]==0||b[0]==10||b[0]==127||b[0]>=224->false
  b[0]==100&&b[1] in 64..127->false
  b[0]==169&&b[1]==254->false
  b[0]==172&&b[1] in 16..31->false
  b[0]==192&&b[1]==168||b[0]==192&&b[1]==0->false
  b[0]==192&&b[1]==88&&b[2]==99->false
  b[0]==198&&b[1] in 18..19->false
  b[0]==198&&b[1]==51&&b[2]==100->false
  b[0]==203&&b[1]==0&&b[2]==113->false
  else->true
 }}
 val bytes=address.address
 if(bytes.size==16){val first=bytes[0].toInt() and 255;val second=bytes[1].toInt() and 255
  if(first !in 0x20..0x3f || first and 0xfe==0xfc || first==0x20&&second==0x01&&(bytes[2].toInt() and 255)==0x0d&&(bytes[3].toInt() and 255)==0xb8)return false
  if(bytes[0]==0x20.toByte()&&bytes[1]==0x02.toByte())return false
  if(bytes.take(10).all{it==0.toByte()}&&bytes[10]==0xff.toByte()&&bytes[11]==0xff.toByte())return false
 }
 return true
}

/** Built-in public search engines and bounded web-page reader; no API key is required. */
enum class SearchEngine { DUCKDUCKGO, BING, GOOGLE, ALL;
 companion object { fun parse(value:String)=entries.firstOrNull{it.name.equals(value,true)}?:ALL }
}
data class WebResult(val title:String,val url:String,val snippet:String)
data class WebSearchReport(val results:List<WebResult>,val notices:List<String> = emptyList())
interface WebSearchProvider {
 suspend fun search(query:String,engine:SearchEngine=SearchEngine.ALL,limit:Int=8):List<WebResult>
 suspend fun open(url:String):String
 suspend fun report(query:String,engine:SearchEngine,limit:Int):WebSearchReport=WebSearchReport(search(query,engine,limit))
}

class WebSearchClient(private val http:OkHttpClient=secureClient()):WebSearchProvider {
 override suspend fun search(query:String,engine:SearchEngine,limit:Int):List<WebResult> = report(query,engine,limit).results
 override suspend fun report(query:String,engine:SearchEngine,limit:Int):WebSearchReport = withContext(Dispatchers.IO) {
  require(query.isNotBlank()){"搜索词不能为空"};require(limit>0){"搜索结果数须为正数"}
  val engines=if(engine==SearchEngine.ALL)listOf(SearchEngine.DUCKDUCKGO,SearchEngine.BING,SearchEngine.GOOGLE) else listOf(engine)
  val batches=coroutineScope { engines.map{provider->async {
   ensureActive()
   try {
    val page=get(searchUrl(provider,query),MAX_SEARCH_BYTES)
    val parsed=parseResults(provider,page.html)
    parsed to if(parsed.isEmpty())"${provider.name} 未解析到搜索结果，可能遇到验证码或页面布局变化" else ""
   }catch(error:kotlinx.coroutines.CancellationException){throw error}catch(error:Exception){emptyList<WebResult>() to "${provider.name}: ${error.message.orEmpty().wholePrefix(120)}"}
  }}.awaitAll() }
  val collected=(0 until 10).flatMap{rank->batches.mapNotNull{it.first.getOrNull(rank)}}
  val failures=batches.map{it.second}.filter{it.isNotBlank()}
  val unique=collected.distinctBy{canonical(it.url)}.take(limit)
  require(unique.isNotEmpty()){"网页搜索没有返回结果。${failures.joinToString("；")}"}
  WebSearchReport(unique,failures)
 }
 override suspend fun open(url:String):String=withContext(Dispatchers.IO){
  val uri=validatePublicUrl(url)
  val page=get(uri.toString(),MAX_PAGE_BYTES)
  val document=Jsoup.parse(page.html,page.url)
  document.select("script,style,noscript,svg,canvas,iframe,nav,footer,header,form,button,aside").remove()
  val title=document.title().trim().wholePrefix(300)
  val fullText=document.body().text().replace(Regex("\\s+")," ").trim()
  val body=fullText.wholePrefix(MAX_PAGE_TEXT)
  require(body.isNotBlank()){"页面没有可读取的正文"}
  "标题：$title\nURL：${page.url}\n抓取时间：${java.time.Instant.now()}\n正文：\n$body"+(if(fullText.length>MAX_PAGE_TEXT)"\n[正文已截断至 $MAX_PAGE_TEXT 字符]" else "")
 }
 private fun searchUrl(engine:SearchEngine,query:String):String {
  val q=URLEncoder.encode(query,"UTF-8")
  return when(engine){
   SearchEngine.DUCKDUCKGO->"https://html.duckduckgo.com/html/?q=$q"
   SearchEngine.BING->"https://www.bing.com/search?q=$q&count=10"
   SearchEngine.GOOGLE->"https://www.google.com/search?q=$q&num=10"
   SearchEngine.ALL->error("ALL is an aggregator, not a search endpoint")
  }
 }
 internal fun parseResults(engine:SearchEngine,html:String):List<WebResult> {
  val doc=Jsoup.parse(html,searchUrl(engine.takeUnless{it==SearchEngine.ALL}?:SearchEngine.BING,""))
  val rows=when(engine){
   SearchEngine.DUCKDUCKGO->doc.select(".result")
   SearchEngine.BING->doc.select("li.b_algo")
   SearchEngine.GOOGLE->doc.select("div.MjjYud, div.g")
   SearchEngine.ALL-> emptyList()
  }
  val out=mutableListOf<WebResult>();val seen=hashSetOf<String>()
  for(row in rows){
   val anchor=when(engine){
    SearchEngine.DUCKDUCKGO->row.selectFirst("a.result__a")
    SearchEngine.BING->row.selectFirst("h2 a, a:has(h2)")
    SearchEngine.GOOGLE->row.select("a").firstOrNull{it.selectFirst("h3")!=null}
    SearchEngine.ALL->null
   }?:continue
   val title=(anchor.selectFirst("h3, h2")?.text()?:anchor.text()).trim()
   val href=unwrapSearchUrl(anchor.absUrl("href"))?:continue
   if(isSearchEngineUrl(href))continue
   val snippet=when(engine){
    SearchEngine.DUCKDUCKGO->row.selectFirst(".result__snippet")?.text()
    SearchEngine.BING->row.selectFirst(".b_caption p")?.text()?:row.selectFirst(".b_snippet")?.text()
    SearchEngine.GOOGLE->row.selectFirst(".VwiC3b, .IsZvec, .s3v9rd")?.text()
    SearchEngine.ALL->null
   }.orEmpty().trim()
   if(title.isBlank()||!seen.add(canonical(href)))continue
   out+=WebResult(title.wholePrefix(300),href,snippet.wholePrefix(1000));if(out.size>=10)break
  }
  return out
 }
 private fun unwrapSearchUrl(raw:String):String?=runCatching{
  val uri=URI(raw.trim()).normalize();require(uri.scheme.equals("https",true)&&uri.host!=null&&uri.userInfo==null)
  val host=uri.host.lowercase()
  val target=when {
   (host=="duckduckgo.com"||host.endsWith(".duckduckgo.com"))->uri.getQueryParameter("uddg")?:raw
   (host=="google.com"||host.endsWith(".google.com")) && uri.path=="/url"->uri.getQueryParameter("q")?:raw
   (host=="bing.com"||host.endsWith(".bing.com")) && uri.path.startsWith("/ck/a")->uri.getQueryParameter("u")?.removePrefix("a1")?.let{String(java.util.Base64.getUrlDecoder().decode(it))}?:raw
   else->raw
  }
  val result=URI(target.trim()).normalize();require(result.scheme.equals("https",true)&&result.host!=null&&result.userInfo==null&&result.port in setOf(-1,443));result.toString()
 }.getOrNull()
 private data class WebPage(val url:String,val html:String)
 private suspend fun get(initial:String,maxBytes:Int):WebPage {
  var url=validatePublicUrl(initial).toString()
  repeat(MAX_REDIRECTS+1){redirect->
   kotlin.coroutines.coroutineContext.ensureActive()
   val request=Request.Builder().url(url).header("User-Agent",USER_AGENT).header("Accept","text/html,application/xhtml+xml;q=0.9,*/*;q=0.5").get().build()
   val received=fetch(request,maxBytes)
   if(received.code in 300..399){
    require(redirect<MAX_REDIRECTS){"网页跳转次数过多"}
    val location=received.location?:error("网页跳转缺少 Location")
    url=validatePublicUrl(URI(url).resolve(location).toString()).toString()
   }else return WebPage(url,received.html)

  }
  error("网页跳转失败")
 }
 private data class FetchedPage(val code:Int,val location:String?,val html:String)
 private suspend fun fetch(request:Request,maxBytes:Int):FetchedPage=suspendCancellableCoroutine { continuation->
  val call=http.newCall(request)
  continuation.invokeOnCancellation{call.cancel()}
  call.enqueue(object:okhttp3.Callback {
   override fun onFailure(call:okhttp3.Call,error:java.io.IOException){if(continuation.isActive)continuation.resumeWithException(error)}
   override fun onResponse(call:okhttp3.Call,response:okhttp3.Response){
    try {
     val result=response.use{received->
      if(received.code in 300..399)FetchedPage(received.code,received.header("Location"),"")
      else {
       require(received.isSuccessful){"网页请求 HTTP ${received.code}"}
       val body=received.body?:error("网页响应为空")
       require(body.contentType()?.subtype?.contains("html",true)==true){"目标不是 HTML 网页"}
       require(body.contentLength() in -1L..maxBytes.toLong()){"网页超过 ${maxBytes/1024} KiB 限制"}
       val output=java.io.ByteArrayOutputStream()
       body.byteStream().use{input->val buffer=ByteArray(8192);var total=0
        while(true){if(!continuation.isActive)throw java.io.IOException("网页读取已取消");val n=input.read(buffer);if(n<0)break;total+=n;require(total<=maxBytes){"网页超过 ${maxBytes/1024} KiB 限制"};output.write(buffer,0,n)}
       }
       FetchedPage(received.code,null,output.toByteArray().toString(body.contentType()?.charset(Charsets.UTF_8)?:Charsets.UTF_8))
      }
     }
     if(continuation.isActive)continuation.resume(result)
    }catch(error:Exception){if(continuation.isActive)continuation.resumeWithException(error)}
   }
  })
 }
 private fun validatePublicUrl(raw:String):URI=validatePublicWebUrl(raw)

 private fun isSearchEngineUrl(url:String)=runCatching{val h=URI(url).host.lowercase();listOf("google.com","bing.com","duckduckgo.com").any{h==it||h.endsWith(".$it")}}.getOrDefault(true)
 private fun canonical(url:String)=runCatching{URI(url).let{"${it.scheme}://${it.host?.lowercase()}${it.path?.trimEnd('/')}?${it.query.orEmpty()}"}}.getOrDefault(url)
 private fun URI.getQueryParameter(name:String):String?=rawQuery?.split('&')?.firstNotNullOfOrNull{part->val pair=part.split('=',limit=2);if(java.net.URLDecoder.decode(pair[0],"UTF-8")==name)java.net.URLDecoder.decode(pair.getOrElse(1){""},"UTF-8") else null}
 companion object {
  private const val MAX_SEARCH_BYTES=2*1024*1024
  private const val MAX_PAGE_BYTES=4*1024*1024
  private const val MAX_PAGE_TEXT=36000
  private const val MAX_REDIRECTS=8
  private const val USER_AGENT="Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36 AndCode/0.9"
  private fun secureClient():OkHttpClient=OkHttpClient.Builder().dns(object:Dns{override fun lookup(hostname:String):List<InetAddress>{val addresses=InetAddress.getAllByName(hostname).toList();require(addresses.isNotEmpty()&&addresses.all(::isPublicWebAddress)){"DNS 指向内部网络地址"};return addresses}}).followRedirects(false).followSslRedirects(false).connectTimeout(8,TimeUnit.SECONDS).readTimeout(12,TimeUnit.SECONDS).callTimeout(20,TimeUnit.SECONDS).build()
 }
}
