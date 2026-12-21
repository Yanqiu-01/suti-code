package dev.andcode.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream

class CodingToolsTest {
 @get:Rule val temp=TemporaryFolder()
 private fun entries(s:CandidateSnapshot):Map<String,String>{val values=mutableMapOf<String,String>();ZipInputStream(ByteArrayInputStream(s.zip)).use{z->while(true){val e=z.nextEntry?:break;values[e.name]=z.readBytes().toString(Charsets.UTF_8)}};return values}
 @Test fun candidateContainsCoordinatedChangesWithoutWritingTheWorkspace()=runBlocking{val w=Workspace(temp.newFolder());w.write("main.py","return 1\n");val p=Patches.propose(w,"main.py","1","2");val n=Patches.propose(w,"tests/test_main.py","","assert True\n",true);val s=CandidateArchive.create(w,listOf(p,n));assertEquals("return 2\n",entries(s)["main.py"]);assertEquals("assert True\n",entries(s)[n.path]);assertEquals("return 1\n",w.read("main.py"));assertNull(w.snapshot(n.path));assertEquals(listOf(p.id,n.id),s.patchIds);assertEquals(2,s.files)}
 @Test fun candidateDigestIsStableForUnchangedContent()=runBlocking{val w=Workspace(temp.newFolder());w.write("a","hello");val a=CandidateArchive.create(w,emptyList());val b=CandidateArchive.create(w,emptyList());assertEquals(a.digest,b.digest);assertEquals(64,a.digest.length)}
 @Test fun staleBaselineNeverLeavesAnExecutableCandidate()=runBlocking{val w=Workspace(temp.newFolder());w.write("a","old");val p=Patches.propose(w,"a","old","new");w.write("a","user");assertTrue(runCatching{CandidateArchive.create(w,listOf(p))}.isFailure);assertEquals("user",w.read("a"))}
 @Test fun duplicateCandidatePathsAreRejectedBeforeArchive()=runBlocking{val w=Workspace(temp.newFolder());w.write("a","old");val p=Patches.propose(w,"a","old","new");assertTrue(runCatching{CandidateArchive.create(w,listOf(p,p.copy(id=newId())))}.isFailure)}
 @Test fun keysAndCredentialsAreExcludedFromUpload()=runBlocking{val dir=temp.newFolder();val w=Workspace(dir);w.write("a","secret-token-12345");assertTrue(runCatching{CandidateArchive.create(w,emptyList(),listOf("secret-token-12345"))}.isFailure);w.write("a","safe");File(dir,".env").writeText("private");File(dir,"local.properties").writeText("sdk.dir=/private");assertEquals(setOf("a"),entries(CandidateArchive.create(w,emptyList())).keys)}
 @Test fun exceedsOldLimitAndRejectsOversizedFilesWithoutAllocatingTheirSize()=runBlocking {
  val dir=temp.newFolder();val w=Workspace(dir);val file=File(dir,"big.bin")
  java.io.RandomAccessFile(file,"rw").use { it.setLength(65L*1024*1024) }
  CandidateArchive.create(w,emptyList()).use { s->
   assertEquals(65L*1024*1024,s.bytes);assertEquals(1,s.files)
   val wire=okio.Buffer();val upload=SnapshotUpload(CommandRequest(command="true"),s,true)
   upload.writeTo(wire);assertEquals(upload.contentLength(),wire.size)
   val meta=Json.parseToJsonElement(wire.readUtf8(wire.readInt().toLong())).jsonObject
   assertEquals(s.digest,meta.text("snapshot_sha256"));assertEquals(s.compressedBytes,wire.size)
  }
  java.io.RandomAccessFile(file,"rw").use { it.setLength(CandidateArchive.MAX_BYTES.toLong()+1) }
  assertTrue(runCatching{CandidateArchive.create(w,emptyList())}.isFailure)
 }
 @Test fun secretAcrossBlockBoundaryIsStillRejected()=runBlocking {
  val w=Workspace(temp.newFolder());val token="fixture-secret-12345"
  w.write("a.txt","a".repeat(65536-5)+token)
  val failure=runCatching { CandidateArchive.create(w,emptyList(),listOf(token)) }.exceptionOrNull()
  assertTrue(failure?.message.orEmpty().contains("连接密钥"))
 }
 @Test fun fileBackedSnapshotCanBeReplayedThenClosed()=runBlocking {
  val dir=temp.newFolder();val block=ByteArray(65536);val random=java.util.Random(7)
  File(dir,"file.bin").outputStream().use { out->repeat(80){random.nextBytes(block);out.write(block)} }
  val s=CandidateArchive.create(Workspace(dir),emptyList())
  s.use {
   assertTrue(s.compressedBytes>CandidateArchive.MEMORY_BYTES)
   val upload=SnapshotUpload(CommandRequest(command="true"),s,false)
   val wire=okio.Buffer();upload.writeTo(wire);assertEquals(upload.contentLength(),wire.size)
   val json=Json.parseToJsonElement(wire.readUtf8()).jsonObject
   assertArrayEquals(s.openZip().use { it.readBytes() },java.util.Base64.getDecoder().decode(json.text("snapshot_zip")))
  }
  assertTrue(runCatching { s.openZip().close() }.isFailure)
 }
 @Test fun symlinkCannotReadOutsideCandidateRoot()=runBlocking{val dir=temp.newFolder();val secret=temp.newFile().apply{writeText("private")};Files.createSymbolicLink(File(dir,"link").toPath(),secret.toPath());val result=runCatching{CandidateArchive.create(Workspace(dir),emptyList())};if(result.isSuccess)assertFalse(entries(result.getOrThrow()).containsKey("link"))}
 @Test fun batchIsFullyValidatedBeforeAnyProposalCanBeSaved(){val w=Workspace(temp.newFolder());w.write("a","old");val changes=buildJsonArray{add(buildJsonObject{put("path","a");put("old_text","old");put("new_text","new")});add(buildJsonObject{put("path","missing");put("old_text","x");put("new_text","y")})};assertTrue(runCatching{PatchBatch.propose(w,changes)}.isFailure);assertEquals("old",w.read("a"))}
 @Test fun batchRejectsDuplicateSpansAndUnknownArguments(){val w=Workspace(temp.newFolder());w.write("a","old");val item=buildJsonObject{put("path","a");put("old_text","old");put("new_text","new")};assertTrue(runCatching{PatchBatch.propose(w,JsonArray(listOf(item,item)))}.isFailure);assertTrue(runCatching{PatchBatch.propose(w,JsonArray(listOf(JsonObject(item+mapOf("force" to JsonPrimitive(true))))))}.isFailure)}
 @Test fun longCommandAndDefaultTimeout(){assertEquals(CommandRequest.DEFAULT_TIMEOUT_SECONDS,CommandRequest(command="x".repeat(200000)).timeoutSeconds);assertEquals(7200,CommandRequest(command="true",timeoutSeconds=7200).timeoutSeconds)}
 @Test fun commandValidationBlocksTraversalAndOutOfRangeTimeout(){for(path in listOf("../x","/tmp","a/../b","a//b","a/./b","a\\b")){assertTrue(runCatching{CommandRequest(command="true",directory=path)}.isFailure)};assertTrue(runCatching{CommandRequest(command=" ")}.isFailure);assertTrue(runCatching{CommandRequest(command="echo x",timeoutSeconds=0)}.isFailure);assertTrue(runCatching{CommandRequest(command="echo x",timeoutSeconds=-1)}.isFailure);assertTrue(runCatching{CommandRequest(command="echo x",timeoutSeconds=7201)}.isFailure);assertTrue(runCatching{CommandRequest(id="bad",command="true")}.isFailure);assertEquals("src",CommandRequest(command="python3 -m unittest",directory="src").directory)}
 @Test fun runnerConfigRequiresAuthenticatedHttpsOrLoopback(){for(url in listOf("http://example.com","https://u:p@example.com","https://example.com?a=b","https://example.com#x")){assertTrue(runCatching{RunnerConfig(url,"x".repeat(40))}.isFailure)};assertTrue(runCatching{RunnerConfig("https://example.com","short")}.isFailure);val c=RunnerConfig("http://127.0.0.1:8765/prefix","x".repeat(40));assertFalse(c.toString().contains(c.token));assertFalse(c.redact(c.token).contains(c.token));assertEquals("/prefix/v1/health",c.endpoint("v1/health").encodedPath)}
}
