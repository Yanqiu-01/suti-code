package dev.andcode.workbench.data

import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/** Production DAO default method and SQL on a disk SQLite database, including injected rollback. */
class ProjectDeletionTest {
 @get:Rule val temp=TemporaryFolder()
 private lateinit var db:Connection
 private lateinit var records:JdbcRecords
 private lateinit var url:String
 private fun exec(sql:String,vararg v:String)=db.prepareStatement(sql).use{p->v.forEachIndexed{i,x->p.setString(i+1,x)};p.executeUpdate()}
 private fun scalar(sql:String):String?=db.createStatement().use{s->s.executeQuery(sql).use{r->if(r.next())r.getString(1) else null}}
 @Before fun setup(){
  Class.forName("org.sqlite.JDBC");url="jdbc:sqlite:"+temp.newFile("workspaces.db").absolutePath;db=DriverManager.getConnection(url);records=JdbcRecords(db)
  listOf("CREATE TABLE projects(id TEXT PRIMARY KEY)","CREATE TABLE tasks(id TEXT PRIMARY KEY,projectId TEXT,state TEXT)","CREATE TABLE events(id TEXT PRIMARY KEY,taskId TEXT,status TEXT)","CREATE TABLE context_snapshots(id TEXT PRIMARY KEY,taskId TEXT)","CREATE TABLE composer_drafts(projectId TEXT,threadId TEXT,body TEXT,refs TEXT,PRIMARY KEY(projectId,threadId))","CREATE TABLE patches(id TEXT PRIMARY KEY,projectId TEXT,taskId TEXT,status TEXT)","CREATE TABLE profiles(id TEXT PRIMARY KEY,encryptedKey TEXT)").forEach{exec(it)}
  exec("INSERT INTO projects VALUES('p'),('q'),('andcode-home')");exec("INSERT INTO profiles VALUES('api','ciphertext')")
  for(p in listOf("p","q","andcode-home")){
   exec("INSERT INTO tasks VALUES(?,?,?)","t:$p",p,"COMPLETED");exec("INSERT INTO events VALUES(?,?,?)","e:$p","t:$p","COMPLETED")
   exec("INSERT INTO context_snapshots VALUES(?,?)","s:$p","t:$p");exec("INSERT INTO composer_drafts VALUES(?,?,?,?)",p,"t:$p","unsent","[]")
   exec("INSERT INTO composer_drafts VALUES(?,?,?,?)",p,"","new draft","[]");exec("INSERT INTO patches VALUES(?,?,?,?)","diff:$p",p,"t:$p","PENDING")
  }
  exec("INSERT INTO patches VALUES('detached','p','','APPLIED')")
 }
 @After fun close(){db.close()}
 private fun delete(id:String){db.autoCommit=false;try{records.deleteWorkspace(id);db.commit()}catch(t:Throwable){db.rollback();throw t}finally{db.autoCommit=true}}
 @Test fun deletionRemovesWorkspaceOwnedRowsIncludingDetachedPatches(){
  delete("p");assertEquals("0",scalar("SELECT COUNT(*) FROM projects WHERE id='p'"));assertEquals("0",scalar("SELECT COUNT(*) FROM tasks WHERE projectId='p'"))
  assertEquals("0",scalar("SELECT COUNT(*) FROM events WHERE taskId='t:p'"));assertEquals("0",scalar("SELECT COUNT(*) FROM context_snapshots WHERE taskId='t:p'"));assertEquals("0",scalar("SELECT COUNT(*) FROM composer_drafts WHERE projectId='p'"));assertEquals("0",scalar("SELECT COUNT(*) FROM patches WHERE projectId='p'"))
  assertEquals("2",scalar("SELECT COUNT(*) FROM projects"));assertEquals("ciphertext",scalar("SELECT encryptedKey FROM profiles"));assertEquals("e:q",scalar("SELECT id FROM events WHERE taskId='t:q'"))
 }
 @Test fun runningTaskBlocksDeletionWithoutRemovingRows(){exec("UPDATE tasks SET state='RUNNING' WHERE projectId='p'");assertThrows(IllegalStateException::class.java){delete("p")};assertEquals("2",scalar("SELECT COUNT(*) FROM patches WHERE projectId='p'"))}
 @Test fun liveSubagentOrCompactionEventBlocksDeletionEvenAfterTaskCompletes(){exec("INSERT INTO events VALUES('worker','t:p','RUNNING')");assertThrows(IllegalStateException::class.java){delete("p")};assertEquals("p",scalar("SELECT id FROM projects WHERE id='p'"));exec("UPDATE events SET status='CANCELLED' WHERE id='worker'");delete("p");assertEquals("0",scalar("SELECT COUNT(*) FROM events WHERE id='worker'"))}
 @Test fun unfinishedPatchJournalPreventsDeletion(){for(state in listOf("APPLYING","UNDOING")){exec("UPDATE patches SET status=? WHERE id='diff:p'",state);assertThrows(IllegalStateException::class.java){delete("p")}};assertEquals("p",scalar("SELECT id FROM projects WHERE id='p'"))}
 @Test fun homeAndUnknownOrBlankIdsAreRejected(){assertThrows(IllegalArgumentException::class.java){delete("andcode-home")};assertThrows(IllegalArgumentException::class.java){delete("")};assertThrows(IllegalStateException::class.java){delete("not-found")};assertEquals("3",scalar("SELECT COUNT(*) FROM projects"))}
 @Test fun lastStatementFailureRollsBackEveryOwnedTable(){
  exec("CREATE TRIGGER refuse BEFORE DELETE ON projects BEGIN SELECT RAISE(ABORT, 'injected'); END")
  assertThrows(SQLException::class.java){delete("p")}
  assertEquals("p",scalar("SELECT id FROM projects WHERE id='p'"));assertEquals("t:p",scalar("SELECT id FROM tasks WHERE projectId='p'"));assertEquals("e:p",scalar("SELECT id FROM events WHERE taskId='t:p'"));assertEquals("s:p",scalar("SELECT id FROM context_snapshots WHERE taskId='t:p'"));assertEquals("2",scalar("SELECT COUNT(*) FROM composer_drafts WHERE projectId='p'"));assertEquals("2",scalar("SELECT COUNT(*) FROM patches WHERE projectId='p'"))
 }
 @Test fun lateDraftAndReopenCannotResurrectDeletedWorkspace(){delete("p");db.close();db=DriverManager.getConnection(url);assertEquals(0,exec(Store.SAVE_DRAFT,"p","","late","[]"));assertEquals("0",scalar("SELECT COUNT(*) FROM composer_drafts WHERE projectId='p'"));assertEquals("0",scalar("SELECT COUNT(*) FROM projects WHERE id='p'"))}
 @Test fun anotherWorkspaceRunningTaskDoesNotBlockTargetDeletion(){exec("UPDATE tasks SET state='RUNNING' WHERE projectId='q'");exec("UPDATE events SET status='RUNNING' WHERE taskId='t:q'");delete("p");assertEquals("RUNNING",scalar("SELECT state FROM tasks WHERE projectId='q'"))}
 @Test fun queuedChildEventAlsoBlocksDeletionUntilSettled(){exec("INSERT INTO events VALUES('queued','t:p','QUEUED')");assertThrows(IllegalStateException::class.java){delete("p")};assertEquals("p",scalar("SELECT id FROM projects WHERE id='p'"))}

 private class JdbcRecords(val c:Connection):ProjectRecords {
  private fun scalar(sql:String,id:String)=c.prepareStatement(sql).use{s->s.setString(1,id);s.executeQuery().use{r->r.next();r.getInt(1)}}
  private fun change(sql:String,id:String)=c.prepareStatement(sql).use{s->s.setString(1,id);s.executeUpdate()}
  override fun workspaceExists(projectId:String)=scalar(ProjectRecords.EXISTS,projectId)
  override fun workspaceLiveTasks(projectId:String)=scalar(ProjectRecords.LIVE,projectId)
  override fun workspaceLiveEvents(projectId:String)=scalar(ProjectRecords.EVENTS_LIVE,projectId)
  override fun workspaceLivePatches(projectId:String)=scalar(ProjectRecords.PATCHES_LIVE,projectId)
  override fun purgeWorkspaceEvents(projectId:String)=change(ProjectRecords.EVENTS,projectId)
  override fun purgeWorkspaceSnapshots(projectId:String)=change(ProjectRecords.SNAPSHOTS,projectId)
  override fun purgeWorkspaceDrafts(projectId:String)=change(ProjectRecords.DRAFTS,projectId)
  override fun purgeWorkspacePatches(projectId:String)=change(ProjectRecords.PATCHES,projectId)
  override fun purgeWorkspaceTasks(projectId:String)=change(ProjectRecords.TASKS,projectId)
  override fun purgeWorkspace(projectId:String)=change(ProjectRecords.PROJECT,projectId)
 }
}
