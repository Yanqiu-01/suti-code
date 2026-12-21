package dev.andcode.workbench.data

import dev.andcode.core.Workspace
import dev.andcode.core.sha
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/** Execute the production DAO default method and its exact SQL against a temporary on-disk SQLite DB. */
class ConversationDeletionTest {
 @get:Rule val temp=TemporaryFolder()
 private lateinit var db:Connection
 private lateinit var records:JdbcRecords
 private lateinit var url:String
 private fun exec(sql:String,vararg v:Any?)=db.prepareStatement(sql).use{p->v.forEachIndexed{i,x->p.setObject(i+1,x)};p.executeUpdate()}
 private fun scalar(sql:String,vararg v:Any?):String?=db.prepareStatement(sql).use{p->v.forEachIndexed{i,x->p.setObject(i+1,x)};p.executeQuery().use{r->if(r.next())r.getString(1) else null}}
 private fun seedThread(id:String,p:String,n:Int,state:String="COMPLETED"){
  exec("INSERT INTO tasks VALUES(?,?,?,?,?,?,?)",id,p,state,n,n,"same title","history:$id");exec("INSERT INTO events VALUES(?,?,?)","e:$id",id,"COMPLETED");exec("INSERT INTO context_snapshots VALUES(?,?,?)","snap:$id",id,"original:$id");exec("INSERT INTO composer_drafts VALUES(?,?,?,?)",p,id,"draft:$id","[\"$id.kt\"]")
 }
 @Before fun setup(){Class.forName("org.sqlite.JDBC");url="jdbc:sqlite:"+temp.newFile("history.db").absolutePath;db=DriverManager.getConnection(url);records=JdbcRecords(db)
  for(s in listOf("CREATE TABLE projects(id TEXT PRIMARY KEY,lastTaskId TEXT)","CREATE TABLE tasks(id TEXT PRIMARY KEY,projectId TEXT,state TEXT,updated INTEGER,created INTEGER,prompt TEXT,history TEXT)","CREATE TABLE events(id TEXT PRIMARY KEY,taskId TEXT,status TEXT)","CREATE TABLE context_snapshots(id TEXT PRIMARY KEY,taskId TEXT,history TEXT)","CREATE TABLE composer_drafts(projectId TEXT,threadId TEXT,body TEXT,refs TEXT,PRIMARY KEY(projectId,threadId))","CREATE TABLE patches(id TEXT PRIMARY KEY,projectId TEXT,taskId TEXT,status TEXT,before TEXT,after TEXT,journalHash TEXT,undoContent TEXT)","CREATE TABLE profiles(id TEXT PRIMARY KEY,encryptedKey TEXT)"))db.createStatement().use{it.execute(s)}
  exec("INSERT INTO projects VALUES('p','B'),('q','Q')");exec("INSERT INTO profiles VALUES('api','ciphertext')");seedThread("A","p",30);seedThread("B","p",20);seedThread("C","p",10);seedThread("Q","q",100)
  exec("INSERT INTO composer_drafts VALUES('p','','new draft','[]')")
  listOf("PENDING","APPLIED","REJECTED","UNDONE","APPLYING","UNDOING").forEach{exec("INSERT INTO patches VALUES(?,?,?,?,?,?,?,?)",it,"p","B",it,"old","new","journal","undo")};exec("INSERT INTO patches VALUES('other','q','Q','PENDING','foo','bar','','')")
 }
 @After fun tearDown(){db.close()}
 private fun delete(id:String,p:String="p"):String {db.autoCommit=false;try {return records.deleteConversation(p,id).also{db.commit()}}catch(t:Throwable){db.rollback();throw t}finally{db.autoCommit=true}}
 @Test fun confirmedDeletionRemovesEveryChatOwnedTableButNotOtherSessions(){assertEquals("C",delete("B"));assertNull(scalar("SELECT id FROM tasks WHERE id='B'"));for(t in listOf("events","context_snapshots"))assertEquals("0",scalar("SELECT COUNT(*) FROM $t WHERE taskId='B'"));assertEquals("0",scalar("SELECT COUNT(*) FROM composer_drafts WHERE threadId='B'"));for(t in listOf("A","C","Q"))assertEquals("history:$t",scalar("SELECT history FROM tasks WHERE id=?",t));assertEquals("ciphertext",scalar("SELECT encryptedKey FROM profiles"))}
 @Test fun deletingMiddleCurrentSelectsNextInSameProject(){delete("B");assertEquals("C",scalar("SELECT lastTaskId FROM projects WHERE id='p'"));assertEquals("Q",scalar("SELECT lastTaskId FROM projects WHERE id='q'"))}
 @Test fun deletingLastInListSelectsPreviousAndFinalSelectsNewDraft(){delete("B");assertEquals("A",delete("C"));assertEquals("",delete("A"));assertEquals("",scalar("SELECT lastTaskId FROM projects WHERE id='p'"));assertEquals("new draft",scalar("SELECT body FROM composer_drafts WHERE projectId='p' AND threadId=''"))}
 @Test fun deletingNoncurrentDoesNotMoveSelectionOrChangeDraft(){assertEquals("B",delete("A"));assertEquals("B",scalar("SELECT lastTaskId FROM projects WHERE id='p'"));assertEquals("draft:B",scalar("SELECT body FROM composer_drafts WHERE threadId='B'"))}
 @Test fun liveThreadCannotBeDeleted(){exec("UPDATE tasks SET state='RUNNING' WHERE id='B'");assertThrows(IllegalStateException::class.java){delete("B")};assertEquals("B",scalar("SELECT taskId FROM patches WHERE id='APPLIED'"));assertEquals("e:B",scalar("SELECT id FROM events WHERE taskId='B'"))}
 @Test fun manualCompactionBlocksDeletionEvenAfterChatTurnCompleted(){exec("INSERT INTO events VALUES('compact','B','RUNNING')");assertThrows(IllegalStateException::class.java){delete("B")};assertEquals("snap:B",scalar("SELECT id FROM context_snapshots WHERE taskId='B'"));exec("UPDATE events SET status='CANCELLED' WHERE id='compact'");delete("B");assertFalse(records.orderedThreadIds("p").contains("B"))}
 @Test fun otherLiveThreadDoesNotBlockDeletingIdleTarget(){exec("UPDATE tasks SET state='RUNNING' WHERE id='A'");delete("B");assertEquals("RUNNING",records.threadState("p","A"))}
 @Test fun wrongProjectOrEmptyDraftIsNeverDeleted(){assertThrows(IllegalStateException::class.java){delete("B","q")};assertThrows(IllegalArgumentException::class.java){delete("")};assertEquals("draft:B",scalar("SELECT body FROM composer_drafts WHERE threadId='B'"));assertEquals("new draft",scalar("SELECT body FROM composer_drafts WHERE threadId=''"))}
 @Test fun aFailureOnTheLastStatementRollsEverythingBack(){exec("CREATE TRIGGER refuse BEFORE UPDATE OF lastTaskId ON projects BEGIN SELECT RAISE(ABORT, 'injected'); END");assertThrows(SQLException::class.java){delete("B")};assertEquals("history:B",scalar("SELECT history FROM tasks WHERE id='B'"));assertEquals("original:B",scalar("SELECT history FROM context_snapshots WHERE taskId='B'"));assertEquals("e:B",scalar("SELECT id FROM events WHERE taskId='B'"));assertEquals("draft:B",scalar("SELECT body FROM composer_drafts WHERE threadId='B'"));assertEquals("6",scalar("SELECT COUNT(*) FROM patches WHERE taskId='B'"))}
 @Test fun allPatchStatesAndRecoveryFieldsSurviveUnchanged(){delete("B");assertEquals("6",scalar("SELECT COUNT(*) FROM patches WHERE projectId='p' AND taskId='' AND status=id AND before='old' AND after='new' AND journalHash='journal' AND undoContent='undo'"));assertEquals("Q",scalar("SELECT taskId FROM patches WHERE id='other'"))}
 @Test fun deletedThreadCannotReappearAfterDatabaseReopenOrDelayedDraftWrite(){delete("B");db.close();db=DriverManager.getConnection(url);records=JdbcRecords(db);assertEquals(listOf("A","C"),records.orderedThreadIds("p"));assertEquals(0,exec(Store.SAVE_DRAFT,"p","B","late","[]"));assertNull(scalar("SELECT body FROM composer_drafts WHERE threadId='B'"))}
 @Test fun legacyDraftIsImportedOnceWithoutOverwritingNewerText(){assertEquals(0,exec(Store.IMPORT_DRAFT,"p","A","legacy"));assertEquals("draft:A",scalar("SELECT body FROM composer_drafts WHERE threadId='A'"));exec("DELETE FROM composer_drafts WHERE threadId='A'");assertEquals(1,exec(Store.IMPORT_DRAFT,"p","A","legacy"));assertEquals("legacy",scalar("SELECT body FROM composer_drafts WHERE threadId='A'"))}
 @Test fun approvedAndPendingChangesStillUseTheNormalApplyAndUndoWorkflow(){
  val w=Workspace(temp.newFolder("files"));w.write("approved.txt","new");w.write("pending.txt","old");w.write("mine.txt","my edit");delete("B");assertEquals("new",w.read("approved.txt"));assertEquals("old",w.read("pending.txt"));assertEquals("my edit",w.read("mine.txt"))
  val store=object:PatchStorage {
   override fun patch(id:String):Rows.Patch? {val status=scalar("SELECT status FROM patches WHERE id=?",id)?:return null;return Rows.Patch().also{it.id=id;it.projectId="p";it.taskId=scalar("SELECT taskId FROM patches WHERE id=?",id)!!;it.status=status;it.before=scalar("SELECT before FROM patches WHERE id=?",id);it.after=scalar("SELECT after FROM patches WHERE id=?",id)!!;it.path=if(id=="APPLIED")"approved.txt" else "pending.txt";it.baseHash=sha(it.before)}}
   override fun projectRoot(projectId:String)=w.root;override fun save(patch:Rows.Patch){exec("UPDATE patches SET status=?,journalHash=?,undoContent=? WHERE id=?",patch.status,patch.journalHash,patch.undoContent,patch.id)};override fun unfinished()=emptyList<Rows.Patch>()
  };val flow=PatchWorkflow(store);flow.apply("PENDING");flow.undo("APPLIED");assertEquals("old",w.read("approved.txt"));assertEquals("new",w.read("pending.txt"));assertEquals("my edit",w.read("mine.txt"))
 }
 private class JdbcRecords(val c:Connection):ThreadRecords {
  private fun <T> stmt(sql:String,args:Array<out String>,f:(java.sql.PreparedStatement)->T)=c.prepareStatement(sql).use{s->args.forEachIndexed{i,v->s.setString(i+1,v)};f(s)}
  private fun one(sql:String,vararg a:String)=stmt(sql,a){it.executeQuery().use{r->if(r.next())r.getString(1) else null}}
  private fun change(sql:String,vararg a:String)=stmt(sql,a){it.executeUpdate()}
  override fun threadState(p:String,t:String)=one(ThreadRecords.STATE,p,t)
  override fun liveItems(t:String)=one(ThreadRecords.LIVE,t)!!.toInt()
  override fun orderedThreadIds(p:String)=stmt(ThreadRecords.ORDER,arrayOf(p)){it.executeQuery().use{r->buildList{while(r.next())add(r.getString(1))}}}
  override fun purgeItems(t:String)=change(ThreadRecords.EVENTS,t)
  override fun purgeSnapshots(t:String)=change(ThreadRecords.SNAPSHOTS,t)
  override fun purgeComposer(p:String,t:String)=change(ThreadRecords.DRAFT,p,t)
  override fun detachPatchRecords(p:String,t:String)=change(ThreadRecords.DETACH,p,t)
  override fun removeIdleThread(p:String,t:String)=change(ThreadRecords.REMOVE,p,t)
  override fun replaceResumePointer(n:String,p:String,t:String)=change(ThreadRecords.REPOINT,n,p,t)
 }
}
