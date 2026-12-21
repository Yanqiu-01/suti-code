package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.Base64
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class PictureTurnTest {
 @get:Rule val temp=TemporaryFolder()
 private fun picture(format:String,rgb:Int=0):ByteArray {
  val bmp=BufferedImage(12,10,BufferedImage.TYPE_INT_RGB)
  for(x in 0..11)for(y in 0..9)bmp.setRGB(x,y,rgb)
  return ByteArrayOutputStream().also{ImageIO.write(bmp,format,it)}.toByteArray()
 }
 @Test fun binaryImageWouldFailUtf8ButIsNowSeparatedFromText():Unit=runBlocking {
  val w=Workspace(temp.newFolder());w.writeFileBytes("图.PNG",picture("png"));w.write("表.csv","a,b")
  try{w.readPage("图.PNG");fail()}catch(e:IllegalArgumentException){assertTrue(e.message!!.contains("UTF-8"));assertTrue(e.cause is java.nio.charset.MalformedInputException)}
  val refs=listOf("图.PNG","表.csv",DeviceRef("primary","photo.HEIC").key,ImageReference.newPhoto());val read=mutableListOf<String>()
  val bundle=ReferenceBundle.read(w,refs,imageReader={read+=it;TurnPicture(picture("jpg"))})
  assertEquals(listOf(refs[0],refs[2],refs[3]),read);assertEquals(3,bundle.pictures.size);assertTrue(bundle.phoneKeys.isEmpty())
  val text=bundle.forRequest(w,refs);assertTrue(text.contains("a,b"));assertFalse(text.contains("/@photo/"));assertFalse(text.contains("base64"))
  assertFalse(ImageReference.isPhoto("/@photo/../private.jpg"))
 }
 @Test fun videoFramesStayInMixedOrderAndOutOfTextTools():Unit=runBlocking {
  val w=Workspace(temp.newFolder());val video=ImageReference.newPhoto("mov");val photo=ImageReference.newPhoto("png")
  val phone=DeviceRef("primary","Movie.MP4").key
  val refs=listOf(photo,video,phone);val calls=mutableListOf<String>()
  val bundle=ReferenceBundle.read(w,refs,workDirectory=false,videoReader={calls+=it;List(3){TurnPicture(picture("jpg"))}},imageReader={TurnPicture(picture("jpg"))})
  assertEquals(listOf(video,phone),calls);assertTrue(bundle.phoneKeys.isEmpty());assertEquals(7,bundle.pictures.size)
  val text=bundle.forRequest(w,refs);assertTrue(text.contains("2–4"));assertTrue(text.contains("5–7"));assertFalse(text.contains("/@photo/"))
  assertFalse(ImageReference.isStored("/@photo/../test.mp4"));assertFalse(ImageReference.video("readme.md"))
 }
 @Test fun bothProtocolsKeepAllPhotosOnLatestUserBeforeToolsAndScreen(){
  val photos=listOf(picture("jpg",0xff00),picture("jpg",0xff))
  val history=listOf(Message("user","earlier"),Message("assistant","reply"),Message("user","look"),Message("tool","result",callId="c"))
  for(protocol in listOf(Protocol.CHAT,Protocol.RESPONSES)){
   val chat=protocol==Protocol.CHAT
   val c=ApiConfig("id","test","https://example.test","vision",protocol,"test")
   val body=ApiClient.payload(c,history,"sys",JsonArray(emptyList()),"screen",photos.map(::TurnPicture))
   val items=body[if(chat)"messages" else "input"]!!.jsonArray.drop(if(chat)1 else 0)
   assertEquals("earlier",items[0].jsonObject.text("content"));val parts=items[2].jsonObject["content"]!!.jsonArray
   assertEquals(3,parts.size);assertEquals("look",parts[0].jsonObject.text("text"))
   for((i,photo) in photos.withIndex()){
    val part=parts[i+1].jsonObject;assertEquals(if(chat)"image_url" else "input_image",part.text("type"))
    val url=if(chat)part.obj("image_url").text("url") else part.text("image_url")
    assertArrayEquals(photo,Base64.getDecoder().decode(url.substringAfter("data:image/jpeg;base64,")))
   }
   assertTrue(items[3].toString().contains("result"));assertTrue(items[4].toString().contains("base64,screen"))
  }
 }
 @Test fun selectedGalleryPhotoReachesServerWithoutDeviceAccessOrHistoryBytes():Unit=runBlocking {
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0);val requests=java.util.concurrent.LinkedBlockingQueue<String>()
  server.createContext("/v1/chat/completions"){e->
   requests.add(e.requestBody.bufferedReader().use{it.readText()})
   val bytes="""{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"收到图片"}}]}""".toByteArray()
   e.responseHeaders.add("Content-Type","application/json");e.sendResponseHeaders(200,bytes.size.toLong());e.responseBody.use{it.write(bytes)}
  };server.start()
  try {
   val config=ApiConfig("id","plain","http://127.0.0.1:${server.address.port}/v1","vision",Protocol.CHAT,"secret")
   var saved="";val states=mutableListOf<TaskState>();val sink=object:AgentSink{
    override suspend fun state(state:TaskState,detail:String){states+=state}
    override suspend fun event(kind:String,title:String,detail:String,status:String,patchId:String)="e"
    override suspend fun updateEvent(id:String,detail:String,status:String){}
    override suspend fun finishToolPreface(id:String,detail:String){}
    override suspend fun patch(draft:PatchDraft){}
    override suspend fun history(messages:List<Message>){saved=messagesJson(messages)}
    override fun delta(eventId:String,text:String){}
   }
   val workspace=Workspace(temp.newFolder());val refs=listOf(ImageReference.newPhoto());val data=picture("jpg")
   val bundle=ReferenceBundle.read(workspace,refs,workDirectory=false,imageReader={TurnPicture(data)})
   Agent().run(config,workspace,"看图",refs,sink,prepared=bundle,workDirectory=false)
   assertEquals(TaskState.COMPLETED,states.last());val request=requests.remove()
   assertTrue(request.contains(Base64.getEncoder().encodeToString(data)));assertFalse(request.contains(refs.single()))
   assertFalse(saved.contains("base64"));assertFalse(saved.contains(refs.single()));assertTrue(saved.contains("收到图片"))
  }finally{server.stop(0)}
 }
 @Test fun mediaBudgetRejectsExcessivePictureCountAndTotalBytes():Unit=runBlocking {
  val w=Workspace(temp.newFolder())
  val manyRefs=List(ReferenceBundle.MAX_PICTURES+1){ ImageReference.newPhoto("jpg") }
  val countErr=runCatching{
   ReferenceBundle.read(w,manyRefs,workDirectory=false,imageReader={TurnPicture(picture("jpg"))})
  }.exceptionOrNull()
  assertNotNull("expected picture count limit",countErr)
  assertTrue(countErr!!.message.orEmpty().contains("最多"))

  val bigJpeg=ByteArray(6*1024*1024).apply{
   this[0]=(-1).toByte();this[1]=(-40).toByte()
   this[size-2]=(-1).toByte();this[size-1]=(-39).toByte()
  }
  val fourRefs=List(4){ ImageReference.newPhoto("jpg") }
  val sizeErr=runCatching{
   ReferenceBundle.read(w,fourRefs,workDirectory=false,imageReader={TurnPicture(bigJpeg)})
  }.exceptionOrNull()
  assertNotNull("expected total media byte limit",sizeErr)
  assertTrue(sizeErr!!.message.orEmpty().contains("MiB"))
 }
}
