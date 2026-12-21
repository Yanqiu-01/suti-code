package dev.andcode.workbench

import dev.andcode.workbench.data.Rows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Batch2StabilityFixesTest {
 @Rule @JvmField val temp = TemporaryFolder()

 private fun samplePatch(id: String, path: String) = Rows.Patch().apply {
  this.id = id
  this.projectId = "proj-1"
  this.taskId = "task-1"
  this.path = path
  this.before = "old"
  this.after = "new"
  this.baseHash = "h-$id"
  this.status = "PENDING"
 }

 @Test
 fun unvalidatedNetworkShowsDedicatedWarning() {
  val state = BackgroundNetworkState(connected = true, validated = false)
  assertTrue(state.warning(blocked = false).contains("未通过互联网验证"))
  val validated = BackgroundNetworkState(connected = true, validated = true)
  assertEquals("", validated.warning(blocked = false))
 }

 @Test
 fun reviewNotesRestoreMergesEarlyEditsAndFlushSyncPersistsOnClose() = runBlocking {
  val store = File(temp.root, "review_notes_v1.json")
  val p1 = samplePatch("p1", "A.kt")
  val p2 = samplePatch("p2", "B.kt")
  // Seed disk with p1 note
  val initial = ReviewNotes(store, scope = null)
  initial.edit(p1, ReviewLine(null, 1), "existing note")

  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  try {
   val notes = ReviewNotes(store, scope = scope)
   // Edit p2 BEFORE restore finishes — must not wipe p1 on disk and must survive restore()
   notes.edit(p2, ReviewLine(null, 2), "early note")
   notes.restore()
   assertEquals("existing note", notes.get(p1)?.items?.get(ReviewLine(null, 1))?.body)
   assertEquals("early note", notes.get(p2)?.items?.get(ReviewLine(null, 2))?.body)
   notes.flushSync()
  } finally {
   scope.cancel()
  }

  val reloaded = ReviewNotes(store, scope = null)
  assertEquals("existing note", reloaded.get(p1)?.items?.get(ReviewLine(null, 1))?.body)
  assertEquals("early note", reloaded.get(p2)?.items?.get(ReviewLine(null, 2))?.body)
 }
}
