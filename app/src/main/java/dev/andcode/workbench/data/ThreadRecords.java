package dev.andcode.workbench.data;

import androidx.annotation.Nullable;
import androidx.room.Query;
import androidx.room.Transaction;
import java.util.List;

/** Conversation-owned rows are removed together. A patch belongs to the project independently of chat. */
public interface ThreadRecords {
 String STATE="SELECT state FROM tasks WHERE projectId=:projectId AND id=:threadId";
 String LIVE="SELECT COUNT(*) FROM events WHERE taskId=:threadId AND status IN ('RUNNING','QUEUED')";
 String ORDER="SELECT id FROM tasks WHERE projectId=:projectId ORDER BY updated DESC,created DESC,id ASC";
 String EVENTS="DELETE FROM events WHERE taskId=:threadId";
 String SNAPSHOTS="DELETE FROM context_snapshots WHERE taskId=:threadId";
 String DRAFT="DELETE FROM composer_drafts WHERE projectId=:projectId AND threadId=:threadId";
 String DETACH="UPDATE patches SET taskId='' WHERE projectId=:projectId AND taskId=:threadId";
 String REMOVE="DELETE FROM tasks WHERE projectId=:projectId AND id=:threadId AND state<>'RUNNING'";
 String REPOINT="UPDATE projects SET lastTaskId=:next WHERE id=:projectId AND lastTaskId=:threadId";
 @Query(STATE) @Nullable String threadState(String projectId,String threadId);
 @Query(LIVE) int liveItems(String threadId);
 @Query(ORDER) List<String> orderedThreadIds(String projectId);
 @Query(EVENTS) int purgeItems(String threadId);
 @Query(SNAPSHOTS) int purgeSnapshots(String threadId);
 @Query(DRAFT) int purgeComposer(String projectId,String threadId);
 @Query(DETACH) int detachPatchRecords(String projectId,String threadId);
 @Query(REMOVE) int removeIdleThread(String projectId,String threadId);
 @Query(REPOINT) int replaceResumePointer(String next,String projectId,String threadId);

 @Transaction default String deleteConversation(String projectId,String threadId) {
  if (projectId.isEmpty() || threadId.isEmpty()) throw new IllegalArgumentException("请选择已有的会话");
  String state=threadState(projectId,threadId);
  if (state==null) throw new IllegalStateException("会话不存在或不属于当前项目");
  if ("RUNNING".equals(state) || liveItems(threadId)!=0) throw new IllegalStateException("请先停止这段会话，等待当前操作结束");
  List<String> ids=orderedThreadIds(projectId);int i=ids.indexOf(threadId);
  if (i<0) throw new IllegalStateException("会话列表已变化");
  String next=i+1<ids.size()?ids.get(i+1):i>0?ids.get(i-1):"";
  purgeItems(threadId);purgeSnapshots(threadId);purgeComposer(projectId,threadId);
  detachPatchRecords(projectId,threadId);
  if (removeIdleThread(projectId,threadId)!=1) throw new IllegalStateException("会话状态已变化");
  replaceResumePointer(next,projectId,threadId);
  return next;
 }
}
