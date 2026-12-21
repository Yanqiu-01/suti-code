package dev.andcode.workbench.data

import dev.andcode.core.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** Execute the production rules with real disk SQLite transactions, independent of ARM64 Robolectric natives. */
class PendingPatchWorkflowTest {
 @get:Rule val temp=TemporaryFolder()
 private lateinit var db:Connection
 private lateinit var workspace:Workspace
 private lateinit var flow:PendingPatchWorkflow
 private lateinit var store:JdbcPending
 @Before fun setup(){
  Class.forName("org.sqlite.JDBC");db=DriverManager.getConnection("jdbc:sqlite:"+temp.newFile("pending.db").absolutePath)
  db.createStatement().use{it.execute("CREATE TABLE patches(id TEXT PRIMARY KEY,projectId TEXT,taskId TEXT,path TEXT,before TEXT,after TEXT,baseHash TEXT,status TEXT,error TEXT,journalHash TEXT,undoContent TEXT,created INTEGER)");it.execute("CREATE TABLE tasks(id TEXT PRIMARY KEY,projectId TEXT)");it.execute("INSERT INTO tasks VALUES('task','project'),('other','project'),('foreign','elsewhere')")}
  workspace=Workspace(temp.newFolder("work"));store=JdbcPending(db,workspace.root);flow=PendingPatchWorkflow(store)
 }
 @After fun close(){db.close()}
 @Test fun batchRollsBackWhenTheSecondInsertFails(){
  workspace.write("a","old");workspace.write("b","old")
  db.createStatement().use{it.execute("CREATE TRIGGER refuse BEFORE INSERT ON patches WHEN NEW.path='b' BEGIN SELECT RAISE(ABORT,'injected'); END")}
  val a=Patches.propose(workspace,"a","old","new");val b=Patches.propose(workspace,"b","old","new")
  assertTrue(runCatching{flow.propose("task","project",listOf(a,b))}.isFailure);assertEquals(0,store.pendingCount());assertEquals("old",workspace.read("a"))
 }
 @Test fun revisionKeepsIdentityAndBaselineWithoutApplyingFiles(){workspace.write("a","old");val p=Patches.propose(workspace,"a","old","bad");flow.propose("task","project",listOf(p));flow.revise("task","project",p.id,p.copy(after="fixed"));val row=store.patch(p.id)!!;assertEquals(p.id,row.id);assertEquals(p.baseHash,row.baseHash);assertEquals("old",row.before);assertEquals("fixed",row.after);assertEquals("PENDING",row.status);assertEquals("old",workspace.read("a"))}
 @Test fun changedBaselineAndApprovedStatusRejectRevision(){workspace.write("a","old");val p=Patches.propose(workspace,"a","old","new");flow.propose("task","project",listOf(p));workspace.write("a","mine");assertTrue(runCatching{flow.revise("task","project",p.id,p.copy(after="fixed"))}.isFailure);workspace.write("a","old");val row=store.patch(p.id)!!;row.status="APPLIED";store.save(row);assertTrue(runCatching{flow.revise("task","project",p.id,p.copy(after="fixed"))}.isFailure)}
 @Test fun anotherConversationCannotReviseOrExecuteThePatch()=runBlocking{workspace.write("a","old");val p=Patches.propose(workspace,"a","old","new");flow.propose("task","project",listOf(p));assertTrue(runCatching{flow.revise("other","project",p.id,p.copy(after="wrong"))}.isFailure);assertTrue(runCatching{flow.candidate("project","other",listOf(p),emptyList())}.isFailure);assertTrue(runCatching{flow.candidate("elsewhere","task",listOf(p),emptyList())}.isFailure)}
 @Test fun candidateMustMatchEveryCurrentPendingContent()=runBlocking{workspace.write("a","old");val p=Patches.propose(workspace,"a","old","new");flow.propose("task","project",listOf(p));assertEquals(listOf(p.id),flow.candidate("project","task",listOf(p),emptyList()).patchIds);assertTrue(runCatching{flow.candidate("project","task",emptyList(),emptyList())}.isFailure);flow.revise("task","project",p.id,p.copy(after="newer"));assertTrue(runCatching{flow.candidate("project","task",listOf(p),emptyList())}.isFailure)}
 @Test fun duplicateIdsAndPathsNeverOverwriteAnExistingProposal(){workspace.write("a","old");val p=Patches.propose(workspace,"a","old","new");flow.propose("task","project",listOf(p));assertTrue(runCatching{flow.propose("task","project",listOf(p.copy(after="replace")))}.isFailure);assertTrue(runCatching{flow.propose("task","project",listOf(p.copy(id=newId())))}.isFailure);assertEquals("new",store.patch(p.id)!!.after)}
 @Test fun rejectedPatchInvalidatesPreviouslyPreparedCandidate()=runBlocking{workspace.write("a","old");val p=Patches.propose(workspace,"a","old","new");flow.propose("task","project",listOf(p));val row=store.patch(p.id)!!;row.status="REJECTED";store.save(row);assertTrue(runCatching{flow.candidate("project","task",listOf(p),emptyList())}.isFailure)}
 private class JdbcPending(private val db:Connection,private val work:File):PendingPatchStorage {
  override fun transaction(block:()->Unit){db.autoCommit=false;try{block();db.commit()}catch(t:Throwable){db.rollback();throw t}finally{db.autoCommit=true}}
  override fun root(projectId:String):File {require(projectId=="project");return work}
  override fun hasThread(projectId:String,taskId:String)=db.prepareStatement("SELECT 1 FROM tasks WHERE id=? AND projectId=?").use{it.setString(1,taskId);it.setString(2,projectId);it.executeQuery().use{r->r.next()}}
  override fun pendingCount()=db.createStatement().use{it.executeQuery("SELECT COUNT(*) FROM patches WHERE status='PENDING'").use{r->r.next();r.getInt(1)}}
  private fun rows(sql:String,arg:String)=db.prepareStatement(sql).use{it.setString(1,arg);it.executeQuery().use{r->buildList{while(r.next())add(Rows.Patch().apply{id=r.getString("id");projectId=r.getString("projectId");taskId=r.getString("taskId");path=r.getString("path");before=r.getString("before");after=r.getString("after");baseHash=r.getString("baseHash");status=r.getString("status");error=r.getString("error");journalHash=r.getString("journalHash");undoContent=r.getString("undoContent");created=r.getLong("created")})}}}
  override fun pending(taskId:String)=rows("SELECT * FROM patches WHERE taskId=? AND status='PENDING'",taskId)
  override fun patch(id:String)=rows("SELECT * FROM patches WHERE id=?",id).firstOrNull()
  override fun save(row:Rows.Patch){db.prepareStatement("INSERT OR REPLACE INTO patches VALUES(?,?,?,?,?,?,?,?,?,?,?,?)").use{s->listOf(row.id,row.projectId,row.taskId,row.path,row.before,row.after,row.baseHash,row.status,row.error,row.journalHash,row.undoContent,row.created).forEachIndexed{i,v->s.setObject(i+1,v)};s.executeUpdate()}}
 }
}
