package dev.andcode.workbench.data

import dev.andcode.core.*
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BatchWriteTest {
    @get:Rule val temp = TemporaryFolder()
    private val w by lazy { Workspace(temp.newFolder()) }
    private val rows = linkedMapOf<String, Rows.Patch>()
    private val storage = object : PatchStorage {
        override fun patch(id:String) = rows[id]
        override fun projectRoot(projectId:String) = w.root
        override fun save(patch:Rows.Patch) { rows[patch.id] = patch }
        override fun unfinished() = rows.values.filter { it.status == "APPLYING" }
        override fun transaction(block:()->Unit) = block()
    }
    private val workflow = PatchWorkflow(storage)
    private val drafts by lazy {
        w.write("one", "a b"); w.write("two", "before")
        listOf(PatchDraft("1", "one", "a b", "A B"), PatchDraft("2", "created", null, "new"),
            PatchDraft("3", "two", "before", "after"))
    }
    private fun stage() {
        drafts.forEach { d -> storage.save(Rows.Patch().apply {
            id=d.id; path=d.path; before=d.before; after=d.after; baseHash=d.baseHash; status="PENDING"
        }) }
    }
    @Test fun commitsAndUndoesOneFileAtATime() {
        workflow.applyBatch(drafts, {}, ::stage)
        assertEquals("A B", w.read("one")); assertEquals("new", w.read("created")); assertEquals("after", w.read("two"))
        assertTrue(rows.values.all { it.status=="APPLIED" && it.journalHash==sha(it.after) })
        workflow.undo("1"); assertEquals("a b", w.read("one")); assertEquals("after", w.read("two"))
    }
    @Test fun staleLastFileRestoresEarlierWritesAndDeletesOnlyTheNewFile() {
        val error = runCatching { workflow.applyBatch(drafts, {
            if (w.snapshot("created") == "new") w.write("two", "external")
        }, ::stage) }.exceptionOrNull()
        assertTrue(error is PatchConflict)
        assertEquals("a b", w.read("one")); assertNull(w.snapshot("created")); assertEquals("external", w.read("two"))
        assertEquals(listOf("UNDONE", "UNDONE", "REJECTED"), rows.values.map { it.status })
    }
    @Test fun cancellationRestoresTouchedPathsWithoutLeavingPendingDrafts() {
        val error = runCatching { workflow.applyBatch(drafts, {
            if (w.snapshot("one")=="A B") throw CancellationException("stop")
        }, ::stage) }.exceptionOrNull()
        assertTrue(error is CancellationException); assertEquals("a b",w.read("one"))
        assertTrue(rows.values.none { it.status in setOf("APPLYING", "PENDING") })
    }
    @Test fun restartCanRestoreAnUncommittedBatch() {
        class InterruptedProcess : Error()
        try {
            workflow.applyBatch(drafts, { if (w.snapshot("created")=="new") throw InterruptedProcess() }, ::stage)
            fail("test never interrupted")
        } catch (_:InterruptedProcess) {}
        assertEquals("A B", w.read("one")); assertEquals("new", w.read("created"))
        assertEquals(0, PatchWorkflow(storage).recover())
        assertEquals("a b",w.read("one")); assertNull(w.snapshot("created")); assertEquals("before",w.read("two"))
        assertTrue(storage.unfinished().isEmpty())
    }
    @Test fun rollbackNeverOverwritesLaterExternalEdits() {
        val failure=runCatching { workflow.applyBatch(drafts, {
            if (w.snapshot("created")=="new") { w.write("one", "manual"); error("stopped") }
        }, ::stage) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("one")); assertEquals("manual", w.read("one"))
        assertNull(w.snapshot("created")); assertEquals(1, workflow.recover()); assertEquals("manual", w.read("one"))
    }
}
