package dev.andcode.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PatchBatchTest {
    @get:Rule val temp = TemporaryFolder()
    private val w by lazy { Workspace(temp.newFolder()) }
    private fun edit(old: String, text: String, path: String = "a", create: Boolean = false) = buildJsonObject {
        put("path", path); put("old_text", old); put("new_text", text); put("create", create)
    }
    private fun batch(vararg changes: JsonObject) = PatchBatch.propose(w, JsonArray(changes.toList()))

    @Test fun mixedOrderAndAliasesUseOneOriginalAndOneUndoPerFile() {
        val original = "前文\r\nα🧩β\r\n结尾"
        w.write("a", original)
        val result = batch(edit("结尾", "末"), edit("", "新建", "b", true),
            edit("前文", "结尾 + 加长前文", "./a"), edit("α", ""), edit("🧩", "😀"))
        assertEquals(listOf("a", "b"), result.map { it.path })
        val a = result.first()
        assertEquals(original, a.before); assertEquals(sha(original), a.baseHash)
        assertEquals("结尾 + 加长前文\r\n😀β\r\n末", a.after)
        assertEquals(original, w.read("a")); assertNull(w.snapshot("b"))
        w.write("a", Patches.checkApply(w, a)); assertEquals(original, Patches.undoText(w, a))
    }
    @Test fun adjacentChangesCanSwapValuesWithoutRematchingNewText() {
        w.write("a", "ABCD")
        assertEquals("CDAB", batch(edit("AB", "CD"), edit("CD", "AB")).single().after)
        assertEquals("CDAB", batch(edit("CD", "AB"), edit("AB", "CD")).single().after)
    }
    @Test fun overlappingAmbiguousChainedOrNoOpEditsRejectWholeInput() {
        w.write("a", "abcde aaa")
        val failures = listOf(
            listOf(edit("abc", "1"), edit("cde", "2")),
            listOf(edit("abcde", "1"), edit("bc", "2")),
            listOf(edit("abc", "1"), edit("abc", "2")),
            listOf(edit("aa", "1")), listOf(edit("abc", "xyz"), edit("xyz", "2")),
            listOf(edit("a", "1")), listOf(edit("", "1")), listOf(edit("abc", "abc")),
            listOf(edit("ab", "a"), edit("cd", "bcd")), listOf(edit("abc", "\u0000")),
            listOf(edit("", "new", "x", true), edit("new", "edit", "x")),
            listOf(edit("", "new", "x", true), edit("", "again", "x", true)),
        )
        for (changes in failures) {
            assertTrue(changes.toString(), runCatching { batch(edit("", "new", "b", true), *changes.toTypedArray()) }.isFailure)
            assertNull(w.snapshot("b")); assertNull(w.snapshot("x")); assertEquals("abcde aaa", w.read("a"))
        }
    }
    @Test fun finalUtf8LimitAndExternalEditAreChecked() {
        w.write("a", "first-second")
        val large = "中".repeat(Workspace.EDITABLE_BYTES / 6 + 1)
        assertTrue(runCatching { batch(edit("first", large), edit("second", large)) }.isFailure)
        val draft = batch(edit("first", "1"), edit("second", "2")).single()
        w.write("a", "manual")
        assertTrue(runCatching { Patches.checkApply(w, draft) }.exceptionOrNull() is PatchConflict)
        assertEquals("manual", w.read("a"))
    }
}
