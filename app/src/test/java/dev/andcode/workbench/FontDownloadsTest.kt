package dev.andcode.workbench

import java.io.File
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FontDownloadsTest {
 @get:Rule val temporary=TemporaryFolder()
 private fun fontBytes():ByteArray=listOf(File("src/main/res/font/anthropic_serif_sc_regular.ttf"),File("app/src/main/res/font/anthropic_serif_sc_regular.ttf")).first{it.isFile}.readBytes()
 private fun response(bytes:ByteArray,code:Int=200,run:(String)->Unit){
  ServerSocket(0).use{server->
   val worker=thread(isDaemon=true){server.accept().use{socket->
    val reader=socket.getInputStream().bufferedReader()
    while(!reader.readLine().isNullOrEmpty()){}
    socket.getOutputStream().use{out->out.write("HTTP/1.1 $code Test\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray());out.write(bytes)}
   }}
   try{run("http://127.0.0.1:${server.localPort}/font.ttf")}finally{worker.join(5000)}
  }
 }
 @Test fun downloadValidatesInstallsAndPersistsCatalogIdentity(){
  val folder=temporary.newFolder();val fonts=InterfaceFonts(folder);val progress=mutableListOf<Int?>();val bytes=fontBytes()
  response(bytes){url->runBlocking{
   var checked=false
   val installed=FontDownloads(fonts).install(url,"测试字体.ttf","test-font",{checked=true},{progress+=it})
   assertTrue(checked);assertEquals("测试字体",installed.name);assertEquals("test-font",installed.catalogId)
   assertEquals(listOf(installed),InterfaceFonts(folder).entries());assertArrayEquals(bytes,File(installed.path).readBytes())
   assertEquals(0,progress.first());assertTrue(progress.last()!!>=90)
   fonts.remove(installed.path);assertTrue(folder.listFiles()!!.isEmpty())
  }}
 }
 @Test fun httpFailureLeavesNoFontAndCanRetryTheSameEntry(){
  val fonts=InterfaceFonts(temporary.newFolder());val loader=FontDownloads(fonts)
  response("unavailable".toByteArray(),503){url->
   val error=runCatching{runBlocking{loader.install(url,"retry.ttf","retry",{},{})}}.exceptionOrNull()
   assertTrue(error?.message.orEmpty().contains("503"));assertTrue(fonts.entries().isEmpty())
  }
  response(fontBytes()){url->runBlocking{assertEquals("retry",loader.install(url,"retry.ttf","retry",{},{}).catalogId)}}
  assertEquals(1,fonts.entries().size)
 }
 @Test fun invalidDownloadNeverReplacesAnInstalledFont(){
  val folder=temporary.newFolder();val fonts=InterfaceFonts(folder)
  val original=fonts.install("kept.ttf",fontBytes().inputStream()){}
  response("not a font".toByteArray()){url->
   assertTrue(runCatching{runBlocking{FontDownloads(fonts).install(url,"bad.ttf","bad",{fail("invalid font passed validation")},{})}}.isFailure)
  }
  assertEquals(listOf(original),fonts.entries());assertFalse(folder.listFiles()!!.any{it.extension=="tmp"})
 }
 @Test fun thirtyCatalogEntriesHaveOfficialSourcesRealPreviewsAndLicenses(){
  assertEquals(30,FontCatalog.entries.size);assertEquals(30,FontCatalog.entries.map{it.id}.distinct().size)
  val root=listOf(File("src/main"),File("app/src/main")).first{it.isDirectory}
  FontCatalog.entries.forEach{entry->
   assertTrue(entry.downloadUrl.startsWith("https://raw.githubusercontent.com/google/fonts/main/ofl/"))
   assertFalse(entry.downloadUrl.contains("["));assertTrue(entry.bytes in 28..InterfaceFonts.MAX_BYTES)
   assertTrue(File(root,"assets/${entry.licenseAsset}").readText().contains("SIL OPEN FONT LICENSE"))
   assertTrue(File(root,"res/drawable-nodpi/font_preview_${entry.id}.png").length()>100)
  }
  assertEquals(listOf("anthropic_serif_italic.ttf","anthropic_serif_sc_bold.ttf","anthropic_serif_sc_regular.ttf","maple_mono_nf_bold.ttf","maple_mono_nf_italic.ttf","maple_mono_nf_regular.ttf"),File(root,"res/font").listFiles()!!.map{it.name}.sorted())
 }
}
