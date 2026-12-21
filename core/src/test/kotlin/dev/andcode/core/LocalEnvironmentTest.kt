package dev.andcode.core

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

class LocalEnvironmentTest {
 private data class Entry(val name:String,val text:String="",val type:Char='0',val target:String="",val mode:Int=420)
 private fun archive(vararg entries:Entry):ByteArray {
  val out=ByteArrayOutputStream();GZIPOutputStream(out).use{gz->
   for(e in entries){val b=e.text.toByteArray();val h=ByteArray(512)
    fun write(at:Int,len:Int,s:String){val v=s.toByteArray();require(v.size<=len);v.copyInto(h,at)}
    write(0,100,e.name);write(100,8,"%07o".format(e.mode));write(124,12,"%011o".format(b.size));write(148,8,"        ");h[156]=e.type.code.toByte();write(157,100,e.target);write(257,6,"ustar\u0000");val sum=h.sumOf{it.toInt() and 255};write(148,8,"%06o\u0000 ".format(sum));gz.write(h);gz.write(b);gz.write(ByteArray((512-b.size%512)%512))
   };gz.write(ByteArray(1024))
  };return out.toByteArray()
 }
 private inline fun <T> directory(block:(File)->T):T {val root=Files.createTempDirectory("andcode-rootfs-test").toFile();return try{block(root)}finally{RootfsArchive.removeTree(root)}}
 private fun rejected(vararg entries:Entry)=runBlocking{directory{root->try{RootfsArchive.extract(ByteArrayInputStream(archive(*entries)),root);fail("unsafe archive accepted")}catch(_:IllegalArgumentException){}catch(_:IllegalStateException){}}}
 @Test fun extractsFilesAndPreservesExecutableMode()=runBlocking{directory{root->
  RootfsArchive.extract(ByteArrayInputStream(archive(Entry("usr",type='5',mode=493),Entry("usr/bin",type='5',mode=493),Entry("usr/bin/test","#!/bin/sh\necho ok",mode=493))),root)
  assertEquals("#!/bin/sh\necho ok",File(root,"usr/bin/test").readText());assertTrue(File(root,"usr/bin/test").canExecute())
 }}
 @Test fun createsLinksOnlyAfterOrdinaryFiles()=runBlocking{directory{root->
  RootfsArchive.extract(ByteArrayInputStream(archive(Entry("bin",type='2',target="usr/bin"),Entry("usr/bin/tool","ok"),Entry("usr/bin/other",type='1',target="usr/bin/tool"))),root)
  assertTrue(Files.isSymbolicLink(File(root,"bin").toPath()));assertEquals("ok",File(root,"usr/bin/other").readText());assertEquals("ok",File(root,"bin/tool").readText())
 }}
 @Test fun supportsAbsoluteGuestSymlinksWithoutDereferencing()=runBlocking{directory{root->
  RootfsArchive.extract(ByteArrayInputStream(archive(Entry("usr/bin/tool","ok"),Entry("etc/alt",type='2',target="/usr/bin/tool"))),root)
  assertEquals("/usr/bin/tool",Files.readSymbolicLink(File(root,"etc/alt").toPath()).toString())
 }}
 @Test fun refusesTraversal()=rejected(Entry("../outside","bad"))
 @Test fun refusesAbsoluteEntries()=rejected(Entry("/tmp/outside","bad"))
 @Test fun refusesWritesBelowLink()=rejected(Entry("x",type='2',target="/tmp"),Entry("x/bad","bad"))
 @Test fun refusesEscapingSymlink()=rejected(Entry("x",type='2',target="../../outside"))
 @Test fun refusesEscapingHardlink()=rejected(Entry("x",type='1',target="../outside"))
 @Test fun refusesUnresolvedHardlink()=rejected(Entry("x",type='1',target="missing"))
 @Test fun refusesDuplicateFiles()=rejected(Entry("x","a"),Entry("x","b"))
 @Test fun requiresEmptyDestination()=runBlocking{directory{root->File(root,"existing").writeText("keep");try{RootfsArchive.extract(ByteArrayInputStream(archive(Entry("new","x"))),root);fail()}catch(_:IllegalArgumentException){};assertEquals("keep",File(root,"existing").readText())}}
 @Test fun ignoresDeviceNodes()=runBlocking{directory{root->RootfsArchive.extract(ByteArrayInputStream(archive(Entry("dev/null",type='3'),Entry("normal","ok"))),root);assertFalse(File(root,"dev/null").exists());assertEquals("ok",File(root,"normal").readText())}}
 @Test fun rejectsTruncatedArchive()=runBlocking{directory{root->try{RootfsArchive.extract(ByteArrayInputStream(archive(Entry("x","data")).copyOf(20)),root);fail()}catch(_:Exception){}}}
 @Test fun cleanupDoesNotFollowLinks()=directory{outside->directory{root->File(outside,"keep").writeText("keep");Files.createSymbolicLink(File(root,"link").toPath(),outside.toPath());RootfsArchive.removeTree(root);assertEquals("keep",File(outside,"keep").readText())}}
 @Test fun refusesUnpinnedOrPlaintextImages(){for(p in listOf("http://bad" to "a".repeat(64),"https://example.com/root" to "bad")){try{RuntimeImage(p.first,p.second);fail()}catch(_:IllegalArgumentException){}}}
 @Test fun launchesOnlyApkExecutableWithPrivateBinds(){val args=LocalEnvironmentSpec.command(File("/apk/lib"),File("/private/rootfs"),File("/private/data"),File("/cache/local"),listOf("/usr/bin/python3","/andcode/andcode-runner.py"));assertEquals("/apk/lib/libandcode_proot.so",args.first());assertTrue("--kill-on-exit" in args);assertTrue("/private/data:/andcode" in args);assertFalse(args.any{it.contains("/storage/emulated")});assertTrue("-i" in args);assertTrue("GRADLE_USER_HOME=/andcode/gradle" in args)}
 @Test fun launcherEnvironmentIsAllowlisted(){val env=LocalEnvironmentSpec.environment(File("/apk/lib"),File("/cache/local"));assertEquals(setOf("LD_LIBRARY_PATH","PROOT_LOADER","PROOT_TMP_DIR","PROOT_NO_SECCOMP","HOME","TMPDIR","PATH"),env.keys);assertEquals("/apk/lib/libandcode_loader.so",env["PROOT_LOADER"])}
 @Test fun bindInjectionIsRejected(){try{LocalEnvironmentSpec.command(File("/apk/lib"),File("/private/root:bad"),File("/private/data"),File("/cache/local"),listOf("true"));fail()}catch(_:IllegalArgumentException){}}
 @Test fun cancellationStopsExtraction()=runBlocking{directory{root->val many=(1..200).map{Entry("file$it","text")}.toTypedArray();val job=launch{RootfsArchive.extract(ByteArrayInputStream(archive(*many)),root){_,_->throw CancellationException("stop")}};job.join();assertTrue(job.isCancelled);assertFalse(File(root,"file200").exists())}}
 private fun downloader(bytes:ByteArray,unknownLength:Boolean=false,fail:Boolean=false):RuntimeDownloader {
  val client=okhttp3.OkHttpClient.Builder().addInterceptor{chain->
   if(fail)throw IOException("test network error")
   val body=object:okhttp3.ResponseBody(){override fun contentType():okhttp3.MediaType?=null;override fun contentLength()=if(unknownLength)-1L else bytes.size.toLong();override fun source():okio.BufferedSource=okio.Buffer().write(bytes)}
   okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
  }.build();return RuntimeDownloader(client)
 }
 private fun image(bytes:ByteArray,max:Long=1000)=RuntimeImage("https://image.example.test/root.tar.gz",java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)},max)
 @Test fun downloaderWritesOnlyHashVerifiedImage()=runBlocking{directory{root->val bytes="verified".toByteArray();val target=File(root,"image");var size=0L;downloader(bytes).fetch(image(bytes),target){n,_->size=n};assertArrayEquals(bytes,target.readBytes());assertEquals(bytes.size.toLong(),size)}}
 @Test fun downloaderDeletesHashMismatch()=runBlocking{directory{root->val target=File(root,"image");try{downloader("wrong".toByteArray()).fetch(image("right".toByteArray()),target);fail()}catch(_:IllegalArgumentException){};assertFalse(target.exists())}}
 @Test fun downloaderBoundsUnknownLengthResponses()=runBlocking{directory{root->val target=File(root,"image");val bytes=ByteArray(500);try{downloader(bytes,true).fetch(image(bytes,100),target);fail()}catch(_:IllegalArgumentException){};assertFalse(target.exists())}}
 @Test fun downloaderNetworkFailureTerminatesWithoutHangingWatcher()=runBlocking{directory{root->try{withTimeout(3000){downloader(ByteArray(0),fail=true).fetch(image(ByteArray(0)),File(root,"image"))};fail()}catch(_:IOException){}}}

}
