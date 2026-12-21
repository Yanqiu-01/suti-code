package dev.andcode.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/** Host-only production extractor check against the exact pinned Ubuntu image used on first install. */
object LocalEnvironmentImageProbe {
 @JvmStatic fun main(args:Array<String>)=runBlocking {
  require(args.size==2);val image=File(args[0]);val report=File(args[1]);val digest=MessageDigest.getInstance("SHA-256")
  image.inputStream().use{input->val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}}
  val actual=digest.digest().joinToString(""){"%02x".format(it)};check(actual==LocalEnvironmentSpec.IMAGE.sha256)
  val root=Files.createTempDirectory("andcode-pinned-image").toFile();var count=0;var expanded=0L
  try {
   image.inputStream().use{RootfsArchive.extract(it,root){n,bytes->count=n;expanded=bytes}}
   check(count>3000 && expanded>90_000_000)
   check(Files.isSymbolicLink(File(root,"bin").toPath()))
   check(Files.readSymbolicLink(File(root,"bin").toPath()).toString()=="usr/bin")
   val bash=File(root,"usr/bin/bash");check(bash.isFile && bash.canExecute())
   val elf=bash.inputStream().use{it.readNBytes(20)};check(elf[0]==127.toByte() && elf[18]==183.toByte())
   check(File(root,"usr/share/keyrings/ubuntu-archive-keyring.gpg").isFile)
   val output=buildJsonObject{put("image",LocalEnvironmentSpec.IMAGE.url);put("sha256",actual);put("compressedBytes",image.length());put("entries",count);put("expandedBytes",expanded);put("extractor","production RootfsArchive");put("status","PASSED");put("guestExecution","not executed: host already runs inside PRoot; nested PRoot exits 182")}
   report.parentFile.mkdirs();report.writeText(output.toString()+"\n");println(output)
  }finally{RootfsArchive.removeTree(root)}
 }
}
