package dev.andcode.workbench.data;

import androidx.room.Query;
import androidx.room.Transaction;

/** Delete one workspace and its owned records in a single Room transaction. */
public interface ProjectRecords {
 String EXISTS="SELECT COUNT(*) FROM projects WHERE id=:projectId";
 String LIVE="SELECT COUNT(*) FROM tasks WHERE projectId=:projectId AND state='RUNNING'";
 String EVENTS_LIVE="SELECT COUNT(*) FROM events WHERE taskId IN (SELECT id FROM tasks WHERE projectId=:projectId) AND status IN ('RUNNING','QUEUED')";
 String PATCHES_LIVE="SELECT COUNT(*) FROM patches WHERE projectId=:projectId AND status IN ('APPLYING','UNDOING')";
 String EVENTS="DELETE FROM events WHERE taskId IN (SELECT id FROM tasks WHERE projectId=:projectId)";
 String SNAPSHOTS="DELETE FROM context_snapshots WHERE taskId IN (SELECT id FROM tasks WHERE projectId=:projectId)";
 String DRAFTS="DELETE FROM composer_drafts WHERE projectId=:projectId";
 String PATCHES="DELETE FROM patches WHERE projectId=:projectId";
 String TASKS="DELETE FROM tasks WHERE projectId=:projectId";
 String PROJECT="DELETE FROM projects WHERE id=:projectId";
 @Query(EXISTS) int workspaceExists(String projectId);
 @Query(LIVE) int workspaceLiveTasks(String projectId);
 @Query(EVENTS_LIVE) int workspaceLiveEvents(String projectId);
 @Query(PATCHES_LIVE) int workspaceLivePatches(String projectId);
 @Query(EVENTS) int purgeWorkspaceEvents(String projectId);
 @Query(SNAPSHOTS) int purgeWorkspaceSnapshots(String projectId);
 @Query(DRAFTS) int purgeWorkspaceDrafts(String projectId);
 @Query(PATCHES) int purgeWorkspacePatches(String projectId);
 @Query(TASKS) int purgeWorkspaceTasks(String projectId);
 @Query(PROJECT) int purgeWorkspace(String projectId);
 @Transaction default void deleteWorkspace(String projectId) {
  if(projectId.isEmpty() || projectId.equals("andcode-home"))throw new IllegalArgumentException("主目录不能删除");
  if(workspaceExists(projectId)!=1)throw new IllegalStateException("工作区不存在");
  if(workspaceLiveTasks(projectId)>0 || workspaceLiveEvents(projectId)>0 || workspaceLivePatches(projectId)>0)throw new IllegalStateException("请先停止工作区任务");
  purgeWorkspaceEvents(projectId);purgeWorkspaceSnapshots(projectId);purgeWorkspaceDrafts(projectId);
  purgeWorkspacePatches(projectId);purgeWorkspaceTasks(projectId);
  if(purgeWorkspace(projectId)!=1)throw new IllegalStateException("工作区已变化");
 }
}
