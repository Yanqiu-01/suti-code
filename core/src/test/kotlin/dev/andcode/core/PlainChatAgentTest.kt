package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress

class PlainChatAgentTest {
 @get:Rule val temp=TemporaryFolder()
 @Test fun ordinaryTextOnlyAssistantReplyCompletesTaskWithoutTools():Unit=runBlocking {
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  server.createContext("/v1/chat/completions"){exchange->
   exchange.requestBody.use{it.readBytes()};val bytes="""{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"你好，这是一条普通聊天回复。"}}]}""".toByteArray()
   exchange.responseHeaders.add("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.size.toLong());exchange.responseBody.use{it.write(bytes)}
  };server.start()
  try {
   val config=ApiConfig("id","plain","http://127.0.0.1:${server.address.port}/v1","chat-model",Protocol.CHAT,"secret")
   val states=mutableListOf<TaskState>();val sink=object:AgentSink{
    override suspend fun state(state:TaskState,detail:String){states+=state}
    override suspend fun event(kind:String,title:String,detail:String,status:String,patchId:String)="e"
    override suspend fun updateEvent(id:String,detail:String,status:String){}
    override suspend fun finishToolPreface(id:String,detail:String){}
    override suspend fun patch(draft:PatchDraft){}
    override suspend fun history(messages:List<Message>){}
    override fun delta(eventId:String,text:String){}
   }
   Agent().run(config,Workspace(temp.newFolder()),"随便聊聊",emptyList(),sink)
   assertEquals(TaskState.COMPLETED,states.last());assertFalse(states.contains(TaskState.FAILED))
  }finally{server.stop(0)}
 }
}
