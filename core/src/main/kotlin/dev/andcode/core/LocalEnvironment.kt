package dev.andcode.core

import kotlinx.coroutines.*
import okhttp3.*
import java.io.*
import java.nio.file.*
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Fixed HTTPS image; downloaded files never become executable until their digest has matched. */
data class RuntimeImage(val url:String,val sha256:String,val maxDownloadBytes:Long=96L*1024*1024) {
 init {require(url.startsWith("https://") && sha256.matches(Regex("[a-f0-9]{64}")))}
}
object LocalEnvironmentSpec {
 const val VERSION="ubuntu-24.04.3-arm64-v1"
 val IMAGE=RuntimeImage("https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.3-base-arm64.tar.gz","7b2dced6dd56ad5e4a813fa25c8de307b655fdabc6ea9213175a92c48dabb048")
 const val LOCAL_ENDPOINT="andcode-local://arm64-v1"
 const val MIN_FREE_BYTES=768L*1024*1024
 fun requiredFreeBytes(includeAndroid:Boolean,includeGo:Boolean)=when{includeAndroid->4L*1024*1024*1024;includeGo->1280L*1024*1024;else->MIN_FREE_BYTES}
 /** No Android storage, model credentials or Android parent environment is inherited by the guest. */
 fun command(nativeDir:File,root:File,data:File,temp:File,args:List<String>,working:String="/root"):List<String> {
  require(listOf(nativeDir,root,data,temp).all{it.isAbsolute && ':' !in it.path && '\u0000' !in it.path})
  require(working.startsWith('/'))
  return listOf(File(nativeDir,"libandcode_proot.so").path,"--kill-on-exit","--link2symlink","--sysvipc","-0","-r",root.path,"-b","/dev","-b","/proc","-b","/sys","-b",data.path+":/andcode","-b",temp.path+":/tmp","-w",working,"/usr/bin/env","-i","HOME=/root","USER=root","LOGNAME=root","PATH=/opt/andcode/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin","LANG=C.UTF-8","TERM=dumb","TMPDIR=/tmp","DEBIAN_FRONTEND=noninteractive","ANDROID_HOME=/opt/android-sdk","ANDROID_SDK_ROOT=/opt/android-sdk","GRADLE_USER_HOME=/andcode/gradle","JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64")+args
 }
 fun environment(nativeDir:File,temp:File)=mapOf("LD_LIBRARY_PATH" to nativeDir.path,"PROOT_LOADER" to File(nativeDir,"libandcode_loader.so").path,"PROOT_TMP_DIR" to temp.path,"PROOT_NO_SECCOMP" to "1","HOME" to temp.path,"TMPDIR" to temp.path,"PATH" to "/system/bin")
}

class RuntimeDownloader(private val client:OkHttpClient=OkHttpClient.Builder().connectTimeout(20,java.util.concurrent.TimeUnit.SECONDS).readTimeout(40,java.util.concurrent.TimeUnit.SECONDS).followRedirects(false).build()) {
 suspend fun fetch(image:RuntimeImage,target:File,progress:(Long,Long)->Unit={_,_->})=withContext(Dispatchers.IO) {
  val call=client.newCall(Request.Builder().url(image.url).build())
  val cancellationWatcher=launch(start=CoroutineStart.UNDISPATCHED){try{awaitCancellation()}finally{call.cancel()}}
  try {
   val response=suspendCancellableCoroutine<Response>{c->
   c.invokeOnCancellation{call.cancel()}
   call.enqueue(object:Callback {
    override fun onFailure(call:Call,e:IOException){if(c.isActive)c.resumeWithException(e)}
    override fun onResponse(call:Call,response:Response){if(c.isActive)c.resume(response){_,value,_->value.close()} else response.close()}
   })
   }
   response.use{r->
    check(r.isSuccessful){"环境下载失败：HTTP ${r.code}"}
    val body=r.body?:error("环境下载为空");val length=body.contentLength();require(length<=image.maxDownloadBytes){"环境下载超过大小限制"}
    val digest=MessageDigest.getInstance("SHA-256");var total=0L
    body.byteStream().use{input->FileOutputStream(target).use{out->val buffer=ByteArray(64*1024);while(true){currentCoroutineContext().ensureActive();val n=input.read(buffer);if(n<0)break;total+=n;require(total<=image.maxDownloadBytes){"环境下载超过大小限制"};digest.update(buffer,0,n);out.write(buffer,0,n);progress(total,length)};out.fd.sync()}}
    require(length<0 || total==length){"环境下载不完整"}
    require(digest.digest().joinToString(""){"%02x".format(it)}==image.sha256){"环境 SHA-256 校验失败，请重新下载"}
   }
  }catch(e:Exception){target.delete();throw e}finally{cancellationWatcher.cancel()}
 }
}

/** The destination must be empty. Defer every link until all ordinary files have been written. */
object RootfsArchive {
 private data class Link(val name:String,val target:String,val hard:Boolean)
 suspend fun extract(gzip:InputStream,root:File,onEntry:(Int,Long)->Unit={_,_->})=withContext(Dispatchers.IO) {
  require(!Files.isSymbolicLink(root.toPath())){"环境目录不能是链接"};root.mkdirs();require(root.list().isNullOrEmpty()){"环境解压目录必须为空"}
  val base=root.toPath().toAbsolutePath().normalize();val seen=mutableSetOf<String>();val links=mutableListOf<Link>();val modes=mutableListOf<Pair<Path,Int>>()
  var count=0;var total=0L;var nextName:String?=null;var nextLink:String?=null;var pax=emptyMap<String,String>()
  fun path(name:String):Path {val clean=name.removePrefix("./").trimEnd('/');require(!clean.startsWith('/') && '\\' !in clean && '\u0000' !in clean && clean.split('/').none{it==".."}){"环境归档包含越界路径"};val p=base.resolve(clean).normalize();require(p.startsWith(base)){"环境归档路径越界"};return p}
  fun field(h:ByteArray,start:Int,length:Int)=h.copyOfRange(start,start+length).takeWhile{it!=0.toByte()}.toByteArray().toString(Charsets.UTF_8)
  fun number(h:ByteArray,start:Int,length:Int):Long {val text=field(h,start,length).trim().trim('\u0000');return if(text.isEmpty())0 else text.toLong(8)}
  GZIPInputStream(gzip,64*1024).use{input->
   val header=ByteArray(512)
   while(true){
    currentCoroutineContext().ensureActive();val first=input.read();require(first>=0){"环境归档缺少结束记录"};header[0]=first.toByte();input.exact(header,1,511)
    if(header.all{it==0.toByte()})break
    val expected=number(header,148,8);val actual=header.mapIndexed{i,b->if(i in 148..155)32 else b.toInt() and 255}.sum().toLong();require(expected==actual){"环境归档头校验失败"}
    val size=number(header,124,12);require(size in 0..512L*1024*1024){"环境归档成员过大"}
    val kind=header[156].toInt().toChar();val short=field(header,0,100);val prefix=field(header,345,155);val original=if(prefix.isBlank())short else "$prefix/$short"
    if(kind in listOf('x','g','L','K')){
     require(size<=64*1024){"环境归档扩展头过大"};val bytes=ByteArray(size.toInt());input.exact(bytes,0,bytes.size);val text=bytes.toString(Charsets.UTF_8).trimEnd('\u0000','\n')
     when(kind){'L'->nextName=text;'K'->nextLink=text;'x'->pax=parsePax(bytes);'g'->Unit};input.discard((512-size%512)%512);continue
    }
    val name=pax["path"]?:nextName?:original;val link=pax["linkpath"]?:nextLink?:field(header,157,100);nextName=null;nextLink=null;pax=emptyMap()
    val dest=path(name);val relative=base.relativize(dest).toString();require(++count<=200_000){"环境归档文件过多"};total+=size;require(total<=1536L*1024*1024){"环境展开超过大小限制"}
    if(relative.isEmpty()){require(kind=='5'){"无效环境根条目"};input.discard(size);input.discard((512-size%512)%512);continue}
    require(seen.add(relative) || kind=='5' && Files.isDirectory(dest,LinkOption.NOFOLLOW_LINKS)){"环境归档重复路径：$relative"}
    Files.createDirectories(dest.parent)
    when(kind){
     '0','\u0000'->{Files.newOutputStream(dest,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE).use{out->input.copyCount(out,size)};setMode(dest,number(header,100,8).toInt())}
     '5'->{Files.createDirectories(dest);modes+=dest to number(header,100,8).toInt();input.discard(size)}
     '1','2'->{require(link.isNotEmpty() && '\u0000' !in link){"环境归档链接无效"};if(kind=='1')path(link);links+=Link(relative,link,kind=='1');input.discard(size)}
     '3','4','6'->input.discard(size) // Android supplies /dev; never create device nodes or FIFOs.
     else->error("不支持的环境归档成员类型：$kind")
    }
    input.discard((512-size%512)%512);if(count%100==0)onEntry(count,total)
   }
  }
  val linkNames=links.map{it.name}.toSet()
  require(seen.none{name->generateSequence(name.substringBeforeLast('/',"")){it.substringBeforeLast('/',"").takeIf{v->v.isNotEmpty()}}.any{it in linkNames}}){"环境归档通过链接目录写入"}
  val hard=links.filter{it.hard}.toMutableList()
  while(hard.isNotEmpty()){
   currentCoroutineContext().ensureActive();val ready=hard.filter{Files.isRegularFile(path(it.target),LinkOption.NOFOLLOW_LINKS)};require(ready.isNotEmpty()){"环境归档硬链接目标无效"}
   for(l in ready){Files.copy(path(l.target),path(l.name),StandardCopyOption.COPY_ATTRIBUTES);hard.remove(l)}
  }
  for(l in links.filter{!it.hard}){currentCoroutineContext().ensureActive();val target=Paths.get(l.target);val guest=if(target.isAbsolute)base.resolve(l.target.trimStart('/')).normalize() else path(l.name).parent.resolve(target).normalize();require(guest.startsWith(base)){"环境链接越界"};Files.createSymbolicLink(path(l.name),target)}
  modes.asReversed().forEach{(p,mode)->setMode(p,mode)};onEntry(count,total)
 }
 private fun parsePax(bytes:ByteArray):Map<String,String> {val result=mutableMapOf<String,String>();var p=0;while(p<bytes.size){val space=(p until bytes.size).firstOrNull{bytes[it]==32.toByte()}?:error("无效 PAX 头");val len=bytes.copyOfRange(p,space).toString(Charsets.US_ASCII).toInt();require(len>space-p+1 && p+len<=bytes.size){"无效 PAX 长度"};val item=bytes.copyOfRange(space+1,p+len).toString(Charsets.UTF_8).trimEnd('\n');val eq=item.indexOf('=');if(eq>0)result[item.substring(0,eq)]=item.substring(eq+1);p+=len};return result}
 private fun InputStream.exact(out:ByteArray,offset:Int,length:Int){var n=0;while(n<length){val c=read(out,offset+n,length-n);require(c>0){"环境归档被截断"};n+=c}}
 private suspend fun InputStream.copyCount(out:OutputStream,size:Long){var left=size;val b=ByteArray(64*1024);while(left>0){currentCoroutineContext().ensureActive();val n=read(b,0,minOf(left,b.size.toLong()).toInt());require(n>0){"环境归档被截断"};out.write(b,0,n);left-=n}}
 private suspend fun InputStream.discard(size:Long){copyCount(object:OutputStream(){override fun write(b:Int){};override fun write(b:ByteArray,off:Int,len:Int){}},size)}
 private fun setMode(path:Path,mode:Int){val names=arrayOf(PosixFilePermission.OWNER_READ,PosixFilePermission.OWNER_WRITE,PosixFilePermission.OWNER_EXECUTE,PosixFilePermission.GROUP_READ,PosixFilePermission.GROUP_WRITE,PosixFilePermission.GROUP_EXECUTE,PosixFilePermission.OTHERS_READ,PosixFilePermission.OTHERS_WRITE,PosixFilePermission.OTHERS_EXECUTE);Files.setPosixFilePermissions(path,names.filterIndexed{i,_->mode and (256 shr i)!=0}.toSet())}
 fun removeTree(root:File){
  val path=root.toPath()
  if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS))return
  Files.walkFileTree(path,object:SimpleFileVisitor<Path>(){
   override fun preVisitDirectory(dir:Path,attrs:java.nio.file.attribute.BasicFileAttributes):FileVisitResult {
    val view=Files.getFileAttributeView(dir,java.nio.file.attribute.PosixFileAttributeView::class.java,LinkOption.NOFOLLOW_LINKS)
    val mode=view?.readAttributes()?.permissions()
    if(mode!=null && PosixFilePermission.OWNER_WRITE !in mode)
     view.setPermissions(mode+PosixFilePermission.OWNER_WRITE+PosixFilePermission.OWNER_EXECUTE)
    return FileVisitResult.CONTINUE
   }
   override fun visitFile(file:Path,attrs:java.nio.file.attribute.BasicFileAttributes):FileVisitResult{
    Files.delete(file);return FileVisitResult.CONTINUE
   }
   override fun postVisitDirectory(dir:Path,e:IOException?):FileVisitResult{
    if(e!=null)throw e
    Files.delete(dir);return FileVisitResult.CONTINUE
   }
  })
 }
}
