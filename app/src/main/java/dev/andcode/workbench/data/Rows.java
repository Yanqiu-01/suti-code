package dev.andcode.workbench.data;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.Entity;
import androidx.room.ColumnInfo;
import androidx.room.PrimaryKey;

public final class Rows {
 @Entity(tableName="projects") public static class Project {
  @PrimaryKey @NonNull public String id="";
  @NonNull public String name="";
  @NonNull public String rootPath="";
  @NonNull public String originUri="";
  @NonNull public String copyStatus="本地项目";
  @NonNull public String profileId="";
  @ColumnInfo(defaultValue="''") @NonNull public String selectedModel="";
  @NonNull public String lastTaskId="";
  @NonNull public String lastFile="";
  public int tab=0;
  public long updated=0;
 }
 @Entity(tableName="profiles") public static class Profile {
  @PrimaryKey @NonNull public String id="";
  @NonNull public String name="";
  @NonNull public String baseUrl="";
  @NonNull public String encryptedKey="";
  @Nullable public Integer windowTokens=null;
  @NonNull public String model="";
  @ColumnInfo(defaultValue="'[]'") @NonNull public String modelsJson="[]";
  @ColumnInfo(defaultValue="''") @NonNull public String reasoningEffort="";
  @NonNull public String protocol="CHAT";
 }
 @Entity(tableName="tasks") public static class Task {
  @PrimaryKey @NonNull public String id="";
  @NonNull public String projectId="";
  @NonNull public String profileId="";
  @NonNull public String providerName="";
  @NonNull public String baseUrl="";
  @NonNull public String model="";
  @ColumnInfo(defaultValue="''") @NonNull public String reasoningEffort="";
  @NonNull public String protocol="CHAT";
  @NonNull public String prompt="";
  @NonNull public String references="[]";
  @NonNull public String state="RUNNING";
  @NonNull public String error="";
  @NonNull public String history="[]";
  // Publish a fresh UI snapshot after a history write, without a second database read.
  public Task withHistory(@NonNull String body){
   Task t=new Task();
   t.id=id;t.projectId=projectId;t.profileId=profileId;t.providerName=providerName;t.baseUrl=baseUrl;
   t.model=model;t.reasoningEffort=reasoningEffort;t.protocol=protocol;t.prompt=prompt;t.references=references;
   t.state=state;t.error=error;t.history=body;t.windowTokens=windowTokens;t.created=created;t.updated=updated;
   return t;
  }
  @Nullable public Integer windowTokens=null;
  public long created=0;
  public long updated=0;
 }
 @Entity(tableName="events") public static class Event {
  @PrimaryKey @NonNull public String id="";
  @NonNull public String taskId="";
  @NonNull public String kind="";
  @NonNull public String title="";
  @NonNull public String detail="";
  @NonNull public String status="COMPLETED";
  @NonNull public String patchId="";
  public long created=0;
  @Nullable public Integer outputTokens=null;
  @Nullable public Boolean outputEstimated=null;
  @ColumnInfo(defaultValue="0") public long detailVersion=0;
  @androidx.room.Ignore public boolean detailLoaded=true;
  @androidx.room.Ignore public int detailBytes=0;
  @androidx.room.Ignore @NonNull public java.util.List<String> mergedIds=java.util.Collections.emptyList();
 }
 @Entity(tableName="patches") public static class Patch {
  @PrimaryKey @NonNull public String id="";
  @NonNull public String projectId="";
  @NonNull public String taskId="";
  @NonNull public String path="";
  @Nullable public String before=null;
  @NonNull public String after="";
  @NonNull public String baseHash="";
  @NonNull public String status="PENDING";
  @NonNull public String error="";
  @NonNull public String journalHash="";
  @Nullable public String undoContent=null;
  public long created=0;
  @androidx.room.Ignore public boolean bodyLoaded=true;
 }
 @Entity(tableName="composer_drafts",primaryKeys={"projectId","threadId"}) public static class ComposerDraft {
  @NonNull public String projectId="";
  @NonNull public String threadId="";
  @NonNull public String body="";
  @NonNull public String refs="[]";
 }
 @Entity(tableName="context_snapshots") public static class ContextSnapshot {
  @PrimaryKey @NonNull public String id="";
  @NonNull public String taskId="";
  @NonNull public String history="";
  @NonNull public String summary="";
  public boolean automatic=false;
  public long created=0;
 }

}
