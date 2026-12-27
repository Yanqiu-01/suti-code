package dev.andcode.workbench.data;

import androidx.room.Dao;
import androidx.room.Embedded;
import androidx.room.Transaction;
import java.util.function.IntFunction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import java.util.List;

@Dao public interface Store extends ThreadRecords, ProjectRecords {
 String PREVIEWS="SELECT id,projectId,profileId,providerName,baseUrl,model,reasoningEffort,protocol,substr(prompt,1,240) AS prompt,'[]' AS `references`,state,error,'[]' AS history,windowTokens,created,updated FROM tasks ";
 String BY_RECENCY=" ORDER BY updated DESC,created DESC,id ASC";
 String ALLOWED_DRAFT=" WHERE EXISTS(SELECT 1 FROM projects WHERE id=:p) AND (:t='' OR EXISTS(SELECT 1 FROM tasks WHERE id=:t AND projectId=:p))";
 String SAVE_DRAFT="INSERT OR REPLACE INTO composer_drafts(projectId,threadId,body,refs) SELECT :p,:t,:body,:refs"+ALLOWED_DRAFT;
 @Query("SELECT detail FROM events WHERE kind='message_media'") List<String> messageMedia();
 @Query("SELECT refs FROM composer_drafts") List<String> draftReferences();
 @Query(SAVE_DRAFT) void saveComposer(String p,String t,String body,String refs);
 String IMPORT_DRAFT="INSERT OR IGNORE INTO composer_drafts(projectId,threadId,body,refs) SELECT :p,:t,:body,'[]'"+ALLOWED_DRAFT;
 @Query(IMPORT_DRAFT) void importComposer(String p,String t,String body);
 @Insert(onConflict=OnConflictStrategy.ABORT) void putContextSnapshot(Rows.ContextSnapshot row);
 @Query("SELECT * FROM projects ORDER BY updated DESC") List<Rows.Project> projects();
 @Query("SELECT * FROM profiles ORDER BY name") List<Rows.Profile> profiles();
 @Query(PREVIEWS+BY_RECENCY+" LIMIT 20") List<Rows.Task> tasks();
 @Query(PREVIEWS+BY_RECENCY) List<Rows.Task> historyPreviews();
 @Query(PREVIEWS+"WHERE projectId=:projectId"+BY_RECENCY) List<Rows.Task> projectTasks(String projectId);
 @Query(PREVIEWS+"WHERE id=:id") Rows.Task taskPreview(String id);
 // Keep the cursor bounded even when an old reply or tool event spans multiple MiB.
 class RecallLine { public String kind="", body=""; }
 @Query("SELECT kind,CASE WHEN kind='assistant' AND length(detail)>4096 THEN substr(detail,1,2048)||'…'||substr(detail,-2048) ELSE substr(detail,1,4097) END AS body FROM events WHERE taskId=:taskId AND status='COMPLETED' AND kind IN ('user','assistant') AND detail!='' ORDER BY created DESC,rowid DESC LIMIT 33")
 List<RecallLine> recallLines(String taskId);
 // The database keeps TEXT. Project only small values into the cursor; collect large
 // fields in one transaction. A UTF-8 character may straddle two byte slices.
 int BODY_BYTES=262144;
 private static String readBody(int size,IntFunction<byte[]> read){
  byte[] body=new byte[size];
  for(int at=0;at<size;){
   byte[] part=read.apply(at+1); // SQLite substr is one-based.
   if(part==null || part.length!=Math.min(BODY_BYTES,size-at))throw new IllegalStateException("正文分段读取失败");
   System.arraycopy(part,0,body,at,part.length);
   at+=part.length;
  }
  return new String(body,StandardCharsets.UTF_8);
 }

 class TaskHead {
  @Embedded public Rows.Task task;
  public int historyBytes;
  public int promptBytes;
  public int refsBytes;
  @androidx.room.Ignore public boolean getOverflow(){return historyBytes>BODY_BYTES;}
 }
 String HISTORY_BYTES="length(CAST(history AS BLOB))";
 String HISTORY_COLUMNS="CASE WHEN "+HISTORY_BYTES+">"+BODY_BYTES+" THEN '' ELSE history END AS history, "+HISTORY_BYTES+" AS historyBytes";
 String PROMPT_BYTES="length(CAST(prompt AS BLOB))";
 String TASK_REFS_BYTES="length(CAST(`references` AS BLOB))";
 String PROMPT_COLUMNS="CASE WHEN "+PROMPT_BYTES+">"+BODY_BYTES+" THEN '' ELSE prompt END AS prompt, "+PROMPT_BYTES+" AS promptBytes";
 String TASK_REFS_COLUMNS="CASE WHEN "+TASK_REFS_BYTES+">"+BODY_BYTES+" THEN '' ELSE `references` END AS `references`, "+TASK_REFS_BYTES+" AS refsBytes";
 @Query("SELECT id,projectId,profileId,providerName,baseUrl,model,reasoningEffort,protocol,state,error,windowTokens,created,updated,"+PROMPT_COLUMNS+","+TASK_REFS_COLUMNS+","+HISTORY_COLUMNS+" FROM tasks WHERE id=:id")
 TaskHead taskHead(String id);
 @Query("SELECT substr(CAST(history AS BLOB),:start,"+BODY_BYTES+") FROM tasks WHERE id=:id") byte[] historySlice(String id,int start);
 @Query("SELECT substr(CAST(prompt AS BLOB),:start,"+BODY_BYTES+") FROM tasks WHERE id=:id") byte[] promptSlice(String id,int start);
 @Query("SELECT substr(CAST(`references` AS BLOB),:start,"+BODY_BYTES+") FROM tasks WHERE id=:id") byte[] taskRefsSlice(String id,int start);
 @Transaction default Rows.Task task(String id){
  TaskHead row=taskHead(id);
  if(row==null)return null;
  if(row.getOverflow())row.task.history=readBody(row.historyBytes,start->historySlice(id,start));
  if(row.promptBytes>BODY_BYTES)row.task.prompt=readBody(row.promptBytes,start->promptSlice(id,start));
  if(row.refsBytes>BODY_BYTES)row.task.references=readBody(row.refsBytes,start->taskRefsSlice(id,start));
  return row.task;
 }

 class EventHead {
  @Embedded public Rows.Event event;
  public int detailBytes;
  public String detailHead="",detailMiddle="",detailTail="";
  @androidx.room.Ignore public boolean getOverflow(){return detailBytes>BODY_BYTES;}
 }
 String DETAIL_BYTES="length(CAST(detail AS BLOB))";
 String EVENT_HEAD="SELECT id,taskId,kind,title,status,patchId,created,outputTokens,outputEstimated,detailVersion,CASE WHEN "+DETAIL_BYTES+">"+BODY_BYTES+" THEN '' ELSE detail END AS detail, "+DETAIL_BYTES+" AS detailBytes,'' AS detailHead,'' AS detailMiddle,'' AS detailTail FROM events ";
 @Query(EVENT_HEAD+"WHERE taskId=:taskId ORDER BY created ASC,rowid ASC") List<EventHead> eventHeads(String taskId);
 @Query(EVENT_HEAD+"ORDER BY created ASC,rowid ASC") List<EventHead> allEventHeads();
 @Query(EVENT_HEAD+"WHERE id=:id") EventHead eventHead(String id);
 String EVENT_HEADER="SELECT id,taskId,kind,title,status,patchId,created,outputTokens,outputEstimated,detailVersion,CASE WHEN "+DETAIL_BYTES+"<=4096 THEN detail ELSE '' END AS detail, "+DETAIL_BYTES+" AS detailBytes,'' AS detailHead,'' AS detailMiddle,'' AS detailTail FROM events ";
 @Query(EVENT_HEADER+"WHERE taskId=:taskId ORDER BY created ASC,rowid ASC") List<EventHead> taskEventHeaders(String taskId);

 // Called on each main model request. Never hydrate tool outputs or complete reports here.
 class SubagentHead {
  public String id="", title="", status="", preview="";
 }
 @Query("SELECT id,title,status,substr(detail,1,241) AS preview FROM events WHERE taskId=:taskId AND kind='subagent' ORDER BY created ASC,rowid ASC")
 List<SubagentHead> subagentHeads(String taskId);
 @Query(EVENT_HEAD+"WHERE taskId=:taskId AND kind='subagent' AND id=:id") EventHead subagentHead(String taskId,String id);
 @Transaction default Rows.Event subagentEvent(String taskId,String id){return withDetail(subagentHead(taskId,id));}
 @Query("SELECT substr(CAST(detail AS BLOB),:start,"+BODY_BYTES+") FROM events WHERE id=:id") byte[] detailSlice(String id,int start);
 private Rows.Event withDetail(EventHead row){
  if(row==null)return null;
  if(row.getOverflow() || (row.detailBytes>0 && row.event.detail.isEmpty()))row.event.detail=readBody(row.detailBytes,start->detailSlice(row.event.id,start));
  return row.event;
 }
 private List<Rows.Event> withDetails(List<EventHead> rows){
  List<Rows.Event> out=new ArrayList<>(rows.size());
  for(EventHead row:rows)out.add(withDetail(row));
  return out;
 }
 @Transaction default List<Rows.Event> taskEvents(String taskId){return withDetails(eventHeads(taskId));}
 @Transaction default List<Rows.Event> events(){return withDetails(allEventHeads());}
 @Transaction default Rows.Event event(String id){return withDetail(eventHead(id));}

 class DraftHead {
  @Embedded public Rows.ComposerDraft draft;
  public int bodyBytes;
 }
 String DRAFT_BYTES="length(CAST(body AS BLOB))";
 String DRAFT_WHERE=" FROM composer_drafts WHERE projectId=:p AND threadId=:t";
 @Query("SELECT projectId,threadId,refs,CASE WHEN "+DRAFT_BYTES+">"+BODY_BYTES+" THEN '' ELSE body END AS body,"+DRAFT_BYTES+" AS bodyBytes"+DRAFT_WHERE)
 DraftHead draftHead(String p,String t);
 @Query("SELECT substr(CAST(body AS BLOB),:start,"+BODY_BYTES+")"+DRAFT_WHERE) byte[] draftSlice(String p,String t,int start);
 @Transaction default Rows.ComposerDraft readComposer(String p,String t){
  DraftHead row=draftHead(p,t);
  if(row==null)return null;
  if(row.bodyBytes>BODY_BYTES)row.draft.body=readBody(row.bodyBytes,start->draftSlice(p,t,start));
  return row.draft;
 }

 class SnapshotHead {
  @Embedded public Rows.ContextSnapshot snapshot;
  public int historyBytes,summaryBytes;
 }
 String SUMMARY_BYTES="length(CAST(summary AS BLOB))";
 @Query("SELECT id,taskId,automatic,created,"+HISTORY_COLUMNS+",CASE WHEN "+SUMMARY_BYTES+">"+BODY_BYTES+" THEN '' ELSE summary END AS summary,"+SUMMARY_BYTES+" AS summaryBytes FROM context_snapshots WHERE taskId=:taskId ORDER BY created ASC,rowid ASC")
 List<SnapshotHead> snapshotHeads(String taskId);
 @Query("SELECT substr(CAST(history AS BLOB),:start,"+BODY_BYTES+") FROM context_snapshots WHERE id=:id") byte[] snapshotSlice(String id,int start);
 @Query("SELECT substr(CAST(summary AS BLOB),:start,"+BODY_BYTES+") FROM context_snapshots WHERE id=:id") byte[] summarySlice(String id,int start);
 @Transaction default List<Rows.ContextSnapshot> contextSnapshots(String taskId){
  List<Rows.ContextSnapshot> out=new ArrayList<>();
  for(SnapshotHead row:snapshotHeads(taskId)){
   Rows.ContextSnapshot snap=row.snapshot;
   if(row.historyBytes>BODY_BYTES)snap.history=readBody(row.historyBytes,start->snapshotSlice(snap.id,start));
   if(row.summaryBytes>BODY_BYTES)snap.summary=readBody(row.summaryBytes,start->summarySlice(snap.id,start));
   out.add(snap);
  }
  return out;
 }

 // A patch may hold three distinct versions of a long document. Preserve NULL for
 // new files and absent undo records, distinguishing them from empty files.
 class PatchHead {
  @Embedded public Rows.Patch patch;
  public int beforeBytes,afterBytes,undoBytes;
 }
 class PatchSummary {
  public String id="",projectId="",taskId="",path="",status="";
  public long created=0L;
 }
 class PatchMeta {
  public String id="",projectId="",taskId="",path="",baseHash="",status="",error="",journalHash="";
  public long created=0L;
  public int beforeBytes=0,afterBytes=0,undoBytes=0;
 }
 String BEFORE_BYTES="coalesce(length(CAST(`before` AS BLOB)),0)";
 String AFTER_BYTES="length(CAST(`after` AS BLOB))";
 String UNDO_BYTES="coalesce(length(CAST(undoContent AS BLOB)),0)";
 String PATCH_HEAD="SELECT id,projectId,taskId,path,baseHash,status,error,journalHash,created,"
  +"CASE WHEN "+BEFORE_BYTES+">"+BODY_BYTES+" THEN NULL ELSE `before` END AS `before`,"+BEFORE_BYTES+" AS beforeBytes,"
  +"CASE WHEN "+AFTER_BYTES+">"+BODY_BYTES+" THEN '' ELSE `after` END AS `after`,"+AFTER_BYTES+" AS afterBytes,"
  +"CASE WHEN "+UNDO_BYTES+">"+BODY_BYTES+" THEN NULL ELSE undoContent END AS undoContent,"+UNDO_BYTES+" AS undoBytes FROM patches ";
 @Query(PATCH_HEAD+"ORDER BY created DESC") List<PatchHead> allPatchHeads();
 @Query(PATCH_HEAD+"WHERE taskId=:taskId ORDER BY created DESC") List<PatchHead> taskPatchHeads(String taskId);
 @Query(PATCH_HEAD+"WHERE projectId=:projectId ORDER BY created DESC,rowid DESC") List<PatchHead> projectPatchHeads(String projectId);
 @Query(PATCH_HEAD+"WHERE id=:id") PatchHead patchHead(String id);
 @Query(PATCH_HEAD+"WHERE status IN ('APPLYING','UNDOING') ORDER BY created DESC") List<PatchHead> unfinishedHeads();
 @Query("SELECT id,projectId,taskId,path,status,created FROM patches WHERE projectId=:projectId ORDER BY created DESC,rowid DESC") List<PatchSummary> projectPatchSummaries(String projectId);
 @Query("SELECT id,projectId,taskId,path,baseHash,status,error,journalHash,created,"+BEFORE_BYTES+" AS beforeBytes,"+AFTER_BYTES+" AS afterBytes,"+UNDO_BYTES+" AS undoBytes FROM patches WHERE projectId=:projectId ORDER BY created DESC,rowid DESC") List<PatchMeta> projectPatchMetas(String projectId);
 @Query("SELECT id,projectId,taskId,path,status,created FROM patches WHERE taskId=:taskId ORDER BY created DESC,rowid DESC") List<PatchSummary> taskPatchSummaries(String taskId);
 @Query(PATCH_HEAD+"WHERE taskId=:taskId AND status='PENDING' ORDER BY created DESC,rowid DESC") List<PatchHead> pendingTaskPatchHeads(String taskId);
 @Query("SELECT EXISTS(SELECT 1 FROM patches WHERE taskId=:taskId AND status='PENDING')") boolean hasPendingPatch(String taskId);
 @Query("SELECT COUNT(*) FROM patches WHERE status='PENDING'") int pendingPatchCount();
 @Query("SELECT substr(CAST(`before` AS BLOB),:start,"+BODY_BYTES+") FROM patches WHERE id=:id") byte[] beforeSlice(String id,int start);
 @Query("SELECT substr(CAST(`after` AS BLOB),:start,"+BODY_BYTES+") FROM patches WHERE id=:id") byte[] afterSlice(String id,int start);
 @Query("SELECT substr(CAST(undoContent AS BLOB),:start,"+BODY_BYTES+") FROM patches WHERE id=:id") byte[] undoSlice(String id,int start);
 private Rows.Patch withVersions(PatchHead row){
  if(row==null)return null;
  Rows.Patch p=row.patch;
  if(row.beforeBytes>BODY_BYTES)p.before=readBody(row.beforeBytes,start->beforeSlice(p.id,start));
  if(row.afterBytes>BODY_BYTES)p.after=readBody(row.afterBytes,start->afterSlice(p.id,start));
  if(row.undoBytes>BODY_BYTES)p.undoContent=readBody(row.undoBytes,start->undoSlice(p.id,start));
  return p;
 }
 private List<Rows.Patch> withVersions(List<PatchHead> rows){
  List<Rows.Patch> out=new ArrayList<>(rows.size());
  for(PatchHead row:rows)out.add(withVersions(row));
  return out;
 }
 @Transaction default Rows.Patch patch(String id){return withVersions(patchHead(id));}
 @Transaction default List<Rows.Patch> allPatches(){return withVersions(allPatchHeads());}
 @Transaction default List<Rows.Patch> projectPatches(String projectId){return withVersions(projectPatchHeads(projectId));}
 @Transaction default List<Rows.Patch> taskPatches(String taskId){return withVersions(taskPatchHeads(taskId));}
 @Transaction default List<Rows.Patch> pendingTaskPatches(String taskId){return withVersions(pendingTaskPatchHeads(taskId));}
 @Transaction default List<Rows.Patch> unfinishedPatches(){return withVersions(unfinishedHeads());}
 @Query("SELECT * FROM projects WHERE id=:id") Rows.Project project(String id);
 @Query("SELECT * FROM projects WHERE rootPath=:rootPath LIMIT 1") Rows.Project projectByPath(String rootPath);
 @Query("SELECT * FROM profiles WHERE id=:id") Rows.Profile profile(String id);
 @Query("SELECT EXISTS(SELECT 1 FROM tasks WHERE id=:id)") boolean taskExists(String id);
 @Insert(onConflict=OnConflictStrategy.REPLACE) void putProject(Rows.Project row);
 @Insert(onConflict=OnConflictStrategy.REPLACE) void putProfile(Rows.Profile row);
 @Insert(onConflict=OnConflictStrategy.REPLACE) void putTask(Rows.Task row);
 @Insert(onConflict=OnConflictStrategy.REPLACE) void putEvent(Rows.Event row);
 @Insert(onConflict=OnConflictStrategy.REPLACE) void putPatch(Rows.Patch row);
 @Query("UPDATE events SET detail=:detail,detailVersion=detailVersion+1 WHERE id=:id AND taskId=:taskId AND status='RUNNING'") int checkpointEvent(String taskId,String id,String detail);
 @Query("UPDATE events SET detail=:detail,detailVersion=detailVersion+1,status=:status WHERE id=:id") void finishEvent(String id,String detail,String status);
  @Query("UPDATE events SET detail=:detail,detailVersion=detailVersion+1,status=:status,kind=:kind,outputTokens=:tokens,outputEstimated=:estimated WHERE id=:id AND kind='assistant' AND status='RUNNING'") void finishReply(String id,String detail,String status,String kind,int tokens,boolean estimated);
 @Query("DELETE FROM events WHERE taskId=:taskId AND id IN (SELECT id FROM events WHERE taskId=:taskId ORDER BY created ASC,rowid ASC LIMIT -1 OFFSET :start)") int deleteEventsFrom(String taskId,int start);
 @Query("UPDATE events SET title=:title,detail=:detail,detailVersion=detailVersion+1,status='COMPLETED' WHERE patchId=:patchId AND kind='patch'") void finishPatchEvents(String patchId,String title,String detail);
 @Query("UPDATE events SET kind='assistant_step',detail=:detail,detailVersion=detailVersion+1,status='COMPLETED' WHERE id=:id") void finishToolPreface(String id,String detail);
 @Query("UPDATE events SET status=:terminal WHERE taskId=:id AND status IN ('RUNNING','QUEUED')") void endOpenEvents(String id,String terminal);
 @Query("UPDATE events SET status=:terminal WHERE taskId=:id AND kind!='subagent' AND status IN ('RUNNING','QUEUED')") void endMainEvents(String id,String terminal);
 @Query("UPDATE tasks SET state=:state,error=:error,updated=:now WHERE id=:id") void setTaskState(String id,String state,String error,long now);
 @Query("UPDATE tasks SET history=:history,updated=:now WHERE id=:id") int setTaskHistory(String id,String history,long now);
 @Query("UPDATE tasks SET state='COMPLETED' WHERE id=:id AND state='WAITING_APPROVAL' AND NOT EXISTS (SELECT 1 FROM patches WHERE taskId=:id AND status='PENDING')") void settleApprovals(String id);
 @Query("UPDATE projects SET lastTaskId=:taskId WHERE id=:id AND EXISTS(SELECT 1 FROM tasks WHERE projectId=:id AND tasks.id=:taskId)") void selectThread(String id,String taskId);
 @Query("UPDATE patches SET status=:status,error=:error,journalHash=:hash WHERE id=:id") void patchState(String id,String status,String error,String hash);
 @Query("UPDATE projects SET profileId=:profileId,selectedModel=:model WHERE id=:id") void selectModel(String id,String profileId,String model);
 @Query("UPDATE projects SET profileId=:profileId,selectedModel='' WHERE id=:id") void selectProfile(String id,String profileId);
 @Query("UPDATE profiles SET reasoningEffort=:effort WHERE id=:id") void selectEffort(String id,String effort);
 @Query("UPDATE projects SET tab=:tab,lastFile=:path WHERE id=:id") void navigation(String id,int tab,String path);
 @Query("UPDATE projects SET lastTaskId=:taskId,profileId=:profileId,selectedModel=:model,updated=:updated WHERE id=:id") void recordTask(String id,String taskId,String profileId,String model,long updated);
 @Query("UPDATE projects SET profileId='',selectedModel='' WHERE profileId=:id") void clearProfile(String id);
 @Query("DELETE FROM profiles WHERE id=:id") void deleteProfile(String id);
 @Query("UPDATE tasks SET state='INTERRUPTED', error='' WHERE state='RUNNING'") void interruptTasks();
 @Query("UPDATE events SET status='INTERRUPTED' WHERE status IN ('RUNNING','QUEUED')") void interruptEvents();
}
