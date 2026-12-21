package dev.andcode.core

import kotlinx.serialization.json.*

internal class ToolCallConflict : IllegalArgumentException("工具调用标识或名称冲突，本批工具未执行")

/** Merge the two wire representations of a Responses reply, never two parts of the answer itself. */
internal class ResponsesStream {
    private class Call {
        var index: Int? = null
        var id = ""
        var callId = ""
        var name = ""
        var arguments: String? = null
        var closed = false
        var item: JsonObject? = null
        val fragments = StringBuilder()
    }
    private val calls = mutableListOf<Call>()
    private val byId = hashMapOf<String,Call>()
    private val byCall = hashMapOf<String,Call>()
    private val byIndex = hashMapOf<Int,Call>()
    private val other = mutableListOf<Pair<Int?, JsonObject>>()
    val sawCall get() = calls.isNotEmpty()

    private fun index(frame: JsonObject): Int? {
        val raw = frame["output_index"] ?: return null
        if (raw == JsonNull) return null
        return requireNotNull((raw as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }) { "无效的输出索引" }
    }
    // A gateway can send an indexed header without item.id, followed by deltas
    // that carry only item_id. Join only on an explicit frame linking both keys.
    private fun bridge(index: Int?, id: String, callId: String, name: String): Call? {
        val header = index?.let(byIndex::get) ?: return null
        val tail = byId[id] ?: return null
        if (header === tail || header.id.isNotEmpty() || header.closed || header.fragments.isNotEmpty() ||
            header.callId.isBlank() || header.callId != callId || header.name != name ||
            tail.index != null || tail.callId.isNotEmpty() || tail.name.isNotEmpty() || tail.closed ||
            tail.item != null || tail.fragments.isEmpty()) return null
        header.fragments.append(tail.fragments)
        byId[id] = header
        calls.remove(tail)
        return header
    }

    private fun bind(index: Int?, id: String, callId: String, name: String, terminal: Boolean = false): Call {
        val matches = listOfNotNull(byId[id], byCall[callId], index?.let(byIndex::get)).distinct()
        val slot = when {
            matches.size > 1 -> if (terminal && matches.size == 2) bridge(index, id, callId, name) ?: throw ToolCallConflict() else throw ToolCallConflict()
            matches.size == 1 -> matches.first()
            index == null && id.isBlank() && callId.isBlank() ->
                calls.singleOrNull { !it.closed } ?: error("工具分片缺少唯一标识，未执行本轮工具")
            terminal && calls.size == 1 && calls.first().index == null &&
                calls.first().id.isBlank() && calls.first().callId.isBlank() -> calls.first()
            else -> Call().also { calls += it }
        }
        fun unique(previous: String, incoming: String): String {
            if (previous.isNotBlank() && incoming.isNotBlank() && previous != incoming) throw ToolCallConflict()
            return incoming.ifBlank { previous }
        }
        slot.name = unique(slot.name, name)
        slot.id = unique(slot.id, id)
        slot.callId = unique(slot.callId, callId)
        if (index != null) {
            if (slot.index != null && slot.index != index) throw ToolCallConflict()
            byIndex[index] = slot
            slot.index = index
        }
        if (id.isNotBlank()) byId[id] = slot
        if (callId.isNotBlank()) byCall[callId] = slot
        return slot
    }

    private fun close(slot: Call, raw: JsonObject, argumentsEnd: Boolean = false) {
        require(raw.text("status") in setOf("", "completed")) { "工具调用未完成，未执行本轮工具" }
        val value = raw["arguments"]
        require(value == null || value == JsonNull || (value is JsonPrimitive && value.isString)) { "工具参数类型错误" }
        val args = raw.text("arguments").ifBlank {
            if (argumentsEnd) slot.fragments.toString() else ""
        }
        if (args.isNotBlank()) {
            val previous = slot.arguments
            require(previous == null || previous == args || Json.parseToJsonElement(previous) == Json.parseToJsonElement(args)) {
                "工具参数不一致，未执行本轮工具"
            }
            slot.arguments = args
        }
        if (!argumentsEnd) slot.item = raw
        slot.closed = true
        slot.fragments.clear()
    }

    fun item(frame: JsonObject) {
        val raw = frame.obj("item")
        val done = frame.text("type") == "response.output_item.done"
        val position = index(frame) ?: index(raw)
        require(index(raw) == null || index(raw) == position) { "输出位置冲突" }
        if (raw.text("type") != "function_call") {
            if (done) ApiClient.cleanResponsesItem(raw)?.let { clean ->
                require(position == null || position !in byIndex) { "工具与文字索引冲突" }
                val id = clean.text("id")
                val old = other.indexOfFirst { (at, previous) ->
                    (position != null && at == position) || (id.isNotBlank() && id == previous.text("id"))
                }
                if (old < 0) other += position to clean else {
                    val (at, previous) = other[old]
                    require(at == null || position == null || at == position) { "消息位置冲突" }
                    require(previous.text("type") == clean.text("type")) { "消息类型冲突" }
                    other[old] = (position ?: at) to clean
                }
            }
            return
        }
        require(position == null || other.none { it.first == position }) { "工具与文字索引冲突" }
        val slot = bind(position,raw.text("id"),raw.text("call_id"),raw.text("name"),done)
        if (done) close(slot,raw)
    }

    fun arguments(frame: JsonObject) {
        val slot = bind(index(frame),frame.text("item_id"),frame.text("call_id"),frame.text("name"))
        if (frame.text("type").endsWith(".done")) close(slot, frame, true)
        else {
            require(!slot.closed && (frame["delta"] as? JsonPrimitive)?.isString == true) { "参数结束后收到分片或分片无效，未执行本轮工具" }
            slot.fragments.append(frame.text("delta"))
        }
    }

    private fun finished(slot: Call): JsonObject {
        require(slot.closed && slot.arguments != null && slot.name.isNotBlank() && slot.callId.isNotBlank()) {
            "工具调用未完整返回，未执行本轮工具"
        }
        return buildJsonObject {
            slot.item?.forEach { (key, value) -> if (key != "output_index") put(key, value) }
            put("type","function_call")
            if (slot.id.isNotBlank()) put("id",slot.id)
            put("call_id",slot.callId); put("name",slot.name); put("arguments",slot.arguments)
        }
    }

    private var conflict: ToolCallConflict? = null
    fun accept(frame: JsonObject, argumentsFrame: Boolean) {
        if (conflict != null) return
        try {
            if (argumentsFrame) arguments(frame) else item(frame)
        } catch (error: ToolCallConflict) {
            // Keep consuming text and usage until the terminal frame. Never expose partial calls.
            conflict = error
        }
    }
    fun checkConflict() { conflict?.let { throw it } }

    fun textOnConflict(final: JsonObject, text: (JsonElement?) -> String): String {
        val parts = other.filter { (_, item) ->
            item.text("type") == "message" && item.text("role", "assistant") == "assistant"
        }.toMutableList()
        final.array("output").forEachIndexed { fallbackIndex, element ->
            val item = element as? JsonObject ?: return@forEachIndexed
            if (item.text("type") != "message" || item.text("role", "assistant") != "assistant") return@forEachIndexed
            val at = index(item)
            val id = item.text("id")
            val match = parts.indexOfFirst { (previousAt, previous) ->
                val previousId = previous.text("id")
                (id.isNotBlank() && previousId == id) ||
                    (at != null && previousAt == at) ||
                    (id.isBlank() && previousId.isBlank() && previous == item)
            }
            if (match < 0) parts += (at ?: fallbackIndex) to item
            else parts[match] = (at ?: parts[match].first) to item
        }
        return parts.joinToString("") { text(it.second["content"]) }
    }

    fun finish(final: JsonObject, text: (JsonElement?) -> String): MutableList<JsonObject> {
        checkConflict()
        val included = mutableSetOf<Call>()
        val positions = mutableListOf<Int>()
        val explicitPositions = mutableSetOf<Int>()
        val result = final.array("output").mapIndexedNotNull { i, element ->
            val raw = element.jsonObject
            val explicit = index(raw)
            require(explicit == null || explicitPositions.add(explicit)) { "重复输出位置" }
            require(explicit == null || if (raw.text("type") == "function_call") other.none { it.first == explicit } else explicit !in byIndex) { "工具与文字索引冲突" }
            val item = if (explicit == null) raw else JsonObject(raw - "output_index")
            require(item.text("status") !in setOf("incomplete", "failed", "in_progress")) { "响应条目未完成" }
            if (item.text("type") != "function_call") ApiClient.cleanResponsesItem(item)?.also { positions += explicit ?: i }
            else {
                // Some gateways omit earlier reasoning items from the final array. Explicit
                // identifiers take precedence over its compacted position.
                val id = item.text("id"); val callId = item.text("call_id")
                val known = byId[id] ?: byCall[callId]
                val slot = bind(explicit ?: (if (known == null) i else known.index), id, callId, item.text("name"), true)
                positions += slot.index ?: i
                require(included.add(slot)) { "工具调用重复，未执行本轮工具" }
                close(slot,item)
                finished(slot)
            }
        }.toMutableList()
        val missing = mutableListOf<Pair<Int?,JsonObject>>()
        calls.filterNot { it in included }.forEach { missing += it.index to finished(it) }
        // One-to-one matching preserves intentional equal paragraphs in separate output slots.
        val matched = mutableSetOf<Int>()
        for ((index,item) in other) {
            val id = item.text("id")
            val same = result.indices.firstOrNull { i ->
                val candidate = result[i]
                val candidateId = candidate.text("id")
                i !in matched && candidate.text("type") == item.text("type") &&
                    candidate.text("role", "assistant") == item.text("role", "assistant") &&
                    (if (id.isNotBlank() && candidateId.isNotBlank()) id == candidateId
                     else (index == null || positions[i] == index) && (candidate == item ||
                         (item.text("type") == "message" && text(item["content"]) == text(candidate["content"]))))
            }
            if (same != null) matched += same else missing += index to item
        }
        for ((index,item) in missing.sortedBy { it.first ?: Int.MAX_VALUE }) {
            result.add((index ?: result.size).coerceAtMost(result.size),item)
        }
        return result
    }
}
