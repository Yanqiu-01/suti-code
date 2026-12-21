package dev.andcode.core

import kotlinx.serialization.json.*

/** The caller resolves edit permissions first. Every span is relative to the original snapshot. */
object PatchBatch {
    private val fields = setOf("path", "old_text", "new_text", "create")
    private data class Change(val number: Int, val old: String, val replacement: String, val create: Boolean)
    private data class Span(val start: Int, val change: Change) {
        val end get() = start + change.old.length
    }

    fun propose(workspace: Workspace, items: JsonArray): List<PatchDraft> {
        require(items.isNotEmpty()) { "变更列表不能为空" }
        val files = linkedMapOf<String, MutableList<Change>>()
        items.forEachIndexed { index, item ->
            val entry = item as? JsonObject ?: error("第 ${index + 1} 项须为补丁对象")
            require(entry.keys.all { it in fields }) { "补丁包含未知参数" }
            fun string(name: String): String = (entry[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw IllegalArgumentException("第 ${index + 1} 项的 $name 须为字符串")
            val path = string("path")
            require(path.isNotBlank()) { "路径不能为空" }
            val create = entry["create"]?.let { value ->
                (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                    ?: throw IllegalArgumentException("$path 的 create 须为布尔值")
            } ?: false
            val change = Change(index + 1, string("old_text"), string("new_text"), create)
            require('\u0000' !in change.replacement) { "$path 的新内容包含 NUL" }
            // Keep the host-authorized spelling for absolute paths, normalize project aliases.
            val file = workspace.resolve(path)
            val key = if (java.io.File(path).isAbsolute) file.path
                      else workspace.root.canonicalFile.toPath().relativize(file.toPath()).toString()
            files.getOrPut(key) { mutableListOf() } += change
        }
        return files.map { (path, changes) ->
            if (changes.any { it.create }) {
                require(changes.size == 1 && changes.single().old.isEmpty()) {
                    "$path 新建时只提交一次完整内容，old_text 必须为空，不能同时替换"
                }
                Patches.propose(workspace, path, "", changes.single().replacement, true)
            } else {
                val before = requireNotNull(workspace.snapshot(path)) { "$path 不存在，请先读取文件或使用 create" }
                merge(path, before, changes)
            }
        }
    }

    private fun merge(path: String, before: String, changes: List<Change>): PatchDraft {
        val spans = changes.map { edit ->
            require(edit.old.isNotEmpty()) { "$path 第 ${edit.number} 项的 old_text 不能为空" }
            require(edit.old != edit.replacement) { "$path 第 ${edit.number} 项没有修改内容" }
            val start = before.indexOf(edit.old)
            require(start >= 0 && before.indexOf(edit.old, start + 1) < 0) {
                "$path 第 ${edit.number} 项的 old_text 必须在修改前的原文中唯一匹配"
            }
            Span(start, edit)
        }.sortedBy { it.start }
        var size = before.length.toLong()
        var previous: Span? = null
        for (span in spans) {
            val last = previous
            require(last == null || last.end <= span.start) {
                "$path 第 ${last?.change?.number} 项和第 ${span.change.number} 项范围重叠，请合并成一处替换"
            }
            size += span.change.replacement.length.toLong() - span.change.old.length
            previous = span
        }
        // Bound allocation before assembling the result; UTF-8 bytes are checked below.
        require(size <= Workspace.EDITABLE_BYTES) { "$path 修改后超过 8 MiB 补丁快照预算" }
        val after = buildString(size.toInt()) {
            var cursor = 0
            for (span in spans) {
                append(before, cursor, span.start)
                append(span.change.replacement)
                cursor = span.end
            }
            append(before, cursor, before.length)
        }
        require(after != before) { "$path 合并后没有修改内容" }
        require(after.toByteArray(Charsets.UTF_8).size <= Workspace.EDITABLE_BYTES) { "$path 修改后超过 8 MiB 补丁快照预算" }
        return PatchDraft(newId(), path, before, after)
    }
}
