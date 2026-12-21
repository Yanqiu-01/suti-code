package dev.andcode.workbench

import dev.andcode.workbench.data.Rows
import org.junit.Assert.*
import org.junit.Test

class ConversationSelectionTest {
 private val p=Rows.Project().apply{id="p"}
 private val a=Rows.Task().apply{id="a";projectId="p";state="COMPLETED"}
 private val b=Rows.Task().apply{id="b";projectId="p";state="COMPLETED"}
 private val q=Rows.Task().apply{id="q";projectId="q";state="COMPLETED"}
 private val event=Rows.Event().apply{id="e";taskId="a";detail="not in new thread"}
 private val ui=WorkbenchUi(project=p,task=a,tasks=listOf(a,b),recentTasks=listOf(q,a,b),draft="from a",references=listOf("a.kt"),events=listOf(event),usageTokens=1234,reviewPatchId="kept-review",editorPath="f",editorBaseline="old",editorText="uncommitted")
 @Test fun adjacentSelectionClearsOnlyDeletedConversationState(){val n=ui.withoutConversation(a,"b");assertSame(b,n.task);assertEquals(listOf(b),n.tasks);assertEquals(listOf(q,b),n.recentTasks);assertNull(n.usageTokens);assertTrue(n.events.isEmpty());assertEquals("",n.draft);assertTrue(n.references.isEmpty());assertTrue(n.editorDirty);assertEquals("kept-review",n.reviewPatchId);assertFalse(n.freshConversation);assertTrue(n.projectLoading)}
 @Test fun deletingNoncurrentNeverDisturbsAnActiveStream(){val live=ui.copy(runningId="a");val n=live.withoutConversation(b,"a");assertSame(a,n.task);assertEquals("a",n.runningId);assertSame(live.events,n.events);assertEquals(live.references,n.references);assertEquals(live.draft,n.draft);assertFalse(n.projectLoading);assertEquals(1234,n.usageTokens)}
 @Test fun homeAndOtherProjectNeverNavigateOnDelete(){val n=ui.copy(project=null,task=null).withoutConversation(q,"");assertNull(n.project);assertNull(n.task);assertEquals(listOf(a,b),n.recentTasks);val other=ui.withoutConversation(q,"");assertSame(ui.task,other.task);assertSame(ui.events,other.events)}
 @Test fun finalDeletionSelectsNewConversationInsteadOfUnrelatedProject(){val n=ui.copy(tasks=listOf(a),recentTasks=listOf(a,q)).withoutConversation(a,"");assertNull(n.task);assertTrue(n.freshConversation);assertEquals(listOf(q),n.recentTasks);assertTrue(n.draft.isEmpty());assertTrue(n.references.isEmpty())}
 @Test fun anyViewOfRunningThreadIsProtected(){assertFalse(ui.copy(runningId=a.id).canDelete(a));assertFalse(ui.canDelete(Rows.Task().apply{id="r";state="RUNNING"}));assertTrue(ui.copy(runningId=a.id).canDelete(b));assertFalse(ui.copy(deletingId=b.id).canDelete(a))}
}
