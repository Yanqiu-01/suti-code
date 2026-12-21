package dev.andcode.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Collections
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RunnerClientTest {
 private val token="fake-pairing-token-12345678901234567890"
 private class Endpoint(val respond:(String,String,String)->Pair<Int,String>):AutoCloseable {
  val methods=Collections.synchronizedList(mutableListOf<String>());val bodies=Collections.synchronizedList(mutableListOf<String>());val auth=Collections.synchronizedList(mutableListOf<String>())
  val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
  init{server.createContext("/"){e->val body=e.requestBody.use{it.readBytes().toString(Charsets.UTF_8)};methods+=e.requestMethod;auth+=e.requestHeaders.getFirst("Authorization").orEmpty();bodies+=body;val (status,text)=respond(e.requestMethod,e.requestURI.path,body);e.responseHeaders.add("Content-Type","application/json");val bytes=text.toByteArray();e.sendResponseHeaders(status,bytes.size.toLong());e.responseBody.use{it.write(bytes)}};server.start()}
  val url get()="http://127.0.0.1:${server.address.port}"
  override fun close(){server.stop(0)}
 }
 private fun snap()=CandidateSnapshot(byteArrayOf(1,2,3),1,3,listOf("pending-1"))
 @Test fun unicodeArtifactUsesSingleAuthenticatedGet():Unit=runBlocking {
  val id=newId();val file="成品/灯下 100% #1.mp4";var seen=""
  Endpoint{_,path,_->seen=path;200 to "fixture data"}.use{e->
   val bytes=java.io.ByteArrayOutputStream();RunnerClient(RunnerConfig(e.url,token)).downloadArtifact(id,file,bytes)
   assertEquals("/v1/jobs/$id/artifacts/$file",seen);assertEquals("fixture data",bytes.toString())
   assertEquals(listOf("GET"),e.methods);assertEquals(listOf("Bearer $token"),e.auth)
  }
 }
 @Test fun nonzeroOrMissingExitNeverOverridesFailureAndKeepsFirstAssertion():Unit=runBlocking {
  val log="Encoded 1440 frames\n  File \"checks.py\", line 7\nAssertionError: index 5\n"+"x".repeat(36000)+"\nIndexError: later"
  for(code in listOf(1,null))Endpoint{_,path,body->
   val d=Json.parseToJsonElement(body).jsonObject
   200 to buildJsonObject{put("job_id",path.substringAfterLast('/'));put("snapshot_sha256",d.getValue("snapshot_sha256"));put("state","COMPLETED");code?.let{put("exit_code",it)};put("output",log)}.toString()
  }.use{e->
   val result=RunnerClient(RunnerConfig(e.url,token)).execute(CommandRequest(command="check"),snap()){}
   val obj=Json.parseToJsonElement(result).jsonObject;assertEquals("FAILED",obj.text("state"))
   assertEquals("File \"checks.py\", line 7 · AssertionError: index 5",obj.text("first_error"));assertFalse("checks.py" in obj.text("output"))
  }
 }
 @Test fun healthAuthenticatesAndChecksProtocol()=runBlocking{Endpoint{_,_,_->200 to "{\"service\":\"andcode-runner\",\"protocol\":1,\"tools\":[\"python3\"]}"}.use{e->assertTrue(RunnerClient(RunnerConfig(e.url,token)).health().contains("python3"));assertEquals(listOf("Bearer $token"),e.auth)}}
 @Test fun wrongRunnerProtocolFailsClearly()=runBlocking{Endpoint{_,_,_->200 to "{\"service\":\"other\",\"protocol\":1}"}.use{e->assertTrue(runCatching{RunnerClient(RunnerConfig(e.url,token)).health()}.isFailure)}}
 @Test fun runnerVersionIsOptionalForExternalAndStrictForExpected()=runBlocking {
  Endpoint{_,_,_->200 to "{\"service\":\"andcode-runner\",\"protocol\":1,\"runner_version\":\"${RunnerClient.RUNNER_VERSION}\",\"tools\":[\"python3\"]}"}.use{e->
   assertTrue(RunnerClient(RunnerConfig(e.url,token)).health(RunnerClient.RUNNER_VERSION).contains("python3"))
   assertTrue(runCatching{RunnerClient(RunnerConfig(e.url,token)).health("1.9.9")}.isFailure)
  }
  Endpoint{_,_,_->200 to "{\"service\":\"andcode-runner\",\"protocol\":1,\"tools\":[\"python3\"]}"}.use{e->
   assertTrue(RunnerClient(RunnerConfig(e.url,token)).health().contains("python3"))
   assertTrue(runCatching{RunnerClient(RunnerConfig(e.url,token)).health(RunnerClient.RUNNER_VERSION)}.isFailure)
  }
  Endpoint{_,_,_->200 to "{\"service\":\"andcode-runner\",\"protocol\":1,\"runner_version\":\"2.0.0\",\"tools\":[]}"}.use{e->
   assertTrue(runCatching{RunnerClient(RunnerConfig(e.url,token)).health()}.isFailure)
  }
 }
 @Test fun outputMetadataIsPassedThroughWithoutFabricatingLegacyFields()=runBlocking {
  val req=CommandRequest(command="echo hi");val snap=snap()
  Endpoint{_,path,body->val d=Json.parseToJsonElement(body).jsonObject;200 to buildJsonObject{put("job_id",path.substringAfterLast('/'));put("snapshot_sha256",d.getValue("snapshot_sha256"));put("state","COMPLETED");put("exit_code",0);put("output","x".repeat(33000));put("output_bytes",300000);put("output_truncated",true)}.toString()}.use{e->
   val obj=Json.parseToJsonElement(RunnerClient(RunnerConfig(e.url,token)).execute(req,snap){}).jsonObject
   assertEquals(300000,obj["output_bytes"]?.jsonPrimitive?.int)
   assertEquals(true,obj["output_truncated"]?.jsonPrimitive?.boolean)
   assertEquals(true,obj["client_output_truncated"]?.jsonPrimitive?.boolean)
  }
  val legacyReq=CommandRequest(command="echo ok")
  Endpoint{_,path,body->val d=Json.parseToJsonElement(body).jsonObject;200 to buildJsonObject{put("job_id",path.substringAfterLast('/'));put("snapshot_sha256",d.getValue("snapshot_sha256"));put("state","COMPLETED");put("exit_code",0);put("output","ok")}.toString()}.use{e->
   val obj=Json.parseToJsonElement(RunnerClient(RunnerConfig(e.url,token)).execute(legacyReq,snap){}).jsonObject
   assertNull(obj["output_bytes"]);assertNull(obj["output_truncated"]);assertNull(obj["client_output_truncated"])
  }
 }
 @Test fun completedJobReturnsSnapshotBoundEvidenceAndRedactsPairingKey()=runBlocking{val request=CommandRequest(command="python3 -m unittest");val snapshot=snap();Endpoint{_,path,body->assertTrue(path.endsWith(request.id));val data=Json.parseToJsonElement(body).jsonObject;assertEquals(snapshot.digest,data["snapshot_sha256"]?.jsonPrimitive?.content);200 to "{\"job_id\":\"${request.id}\",\"snapshot_sha256\":\"${snapshot.digest}\",\"state\":\"COMPLETED\",\"exit_code\":0,\"output\":\"$token\\nOK\"}"}.use{e->val output=mutableListOf<String>();val result=RunnerClient(RunnerConfig(e.url,token)).execute(request,snapshot){output+=it};val json=Json.parseToJsonElement(result).jsonObject;assertEquals(0,json["exit_code"]?.jsonPrimitive?.int);assertEquals(snapshot.digest,json["snapshot_sha256"]?.jsonPrimitive?.content);assertEquals("pending-1",json["tested_pending_patch_ids"]?.jsonArray?.single()?.jsonPrimitive?.content);assertFalse(result.contains(token));assertTrue(output.none{it.contains(token)});assertEquals(listOf("POST"),e.methods)}}
 @Test fun failingCommandIsReturnedAsEvidenceNotSilentlyRetried()=runBlocking{Endpoint{_,path,body->val d=Json.parseToJsonElement(body).jsonObject;200 to buildJsonObject{put("job_id",path.substringAfterLast('/'));put("snapshot_sha256",d["snapshot_sha256"]!!);put("state","FAILED");put("exit_code",1);put("output","AssertionError")}.toString()}.use{e->val result=RunnerClient(RunnerConfig(e.url,token)).execute(CommandRequest(command="false"),snap()){};assertTrue(result.contains("AssertionError"));assertEquals(listOf("POST"),e.methods)}}
 @Test fun statusTakeoverOnlyGetsExistingJobAndNeverPosts()=runBlocking{val id=newId();Endpoint{method,path,_->assertEquals("GET",method);assertTrue(path.endsWith(id));200 to "{\"state\":\"RUNNING\",\"job_id\":\"$id\"}"}.use{e->assertEquals("RUNNING",RunnerClient(RunnerConfig(e.url,token)).status(id)["state"]?.jsonPrimitive?.content);assertEquals(listOf("GET"),e.methods)}}
 @Test fun cancellationTargetsSameJobInsteadOfStartingAnother()=runBlocking{val posted=CompletableDeferred<Unit>();val deleted=CompletableDeferred<Unit>();val req=CommandRequest(command="sleep 30");Endpoint{method,path,_->assertTrue(path.endsWith(req.id));if(method=="DELETE")deleted.complete(Unit) else posted.complete(Unit);200 to "{\"job_id\":\"${req.id}\",\"snapshot_sha256\":\"${snap().digest}\",\"state\":\"RUNNING\",\"output\":\"\"}"}.use{e->val client=RunnerClient(RunnerConfig(e.url,token));val job=launch{client.execute(req,snap()){}};withTimeout(5000){posted.await()};job.cancelAndJoin();withTimeout(2000){deleted.await()};assertEquals(1,e.methods.count{it=="POST"});assertTrue(e.methods.contains("DELETE"))}}
 @Test fun httpAuthFailureDoesNotReplayPost()=runBlocking{Endpoint{method,_,_->if(method=="DELETE")200 to "{\"state\":\"CANCELLED\"}" else 401 to "{\"error\":\"unauthorized\"}"}.use{e->assertTrue(runCatching{RunnerClient(RunnerConfig(e.url,token)).execute(CommandRequest(command="true"),snap()){}}.isFailure);assertEquals(1,e.methods.count{it=="POST"})}}
 @Test fun mismatchedSnapshotCannotBeReportedAsSuccessfulEvidence()=runBlocking{Endpoint{_,_,_->200 to "{\"job_id\":\"wrong\",\"snapshot_sha256\":\"wrong\",\"state\":\"COMPLETED\",\"exit_code\":0}"}.use{e->assertTrue(runCatching{RunnerClient(RunnerConfig(e.url,token)).execute(CommandRequest(command="true"),snap()){}}.isFailure);assertEquals(1,e.methods.count{it=="POST"})}}

}
