package dev.andcode.workbench

import androidx.compose.runtime.mutableStateMapOf
import dev.andcode.core.DiffRow
import dev.andcode.core.sha
import dev.andcode.workbench.data.Rows
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import dev.andcode.core.readBytesLimited
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal enum class ReviewNoteStatus(val label: String) {
 OPEN("待处理"),
 RESOLVED("已处理"),
 DISMISSED("已忽略");

 fun next(): ReviewNoteStatus = when (this) {
  OPEN -> RESOLVED
  RESOLVED -> OPEN
  DISMISSED -> OPEN
 }

 companion object {
  fun parse(raw: String?): ReviewNoteStatus = entries.firstOrNull { it.name == raw } ?: OPEN
 }
}

internal data class ReviewNoteItem(
 val body: String,
 val status: ReviewNoteStatus = ReviewNoteStatus.OPEN,
 val updatedAt: Long = System.currentTimeMillis(),
)

internal data class ReviewLine(val old: Int?, val new: Int?) {
 val label get() = when {
  new == null -> "原文件第 $old 行（删除）"
  old == null -> "候选第 $new 行（新增）"
  else -> "候选第 $new 行（原第 $old 行）"
 }
 val tag get() = "${old ?: 0}-${new ?: 0}"
}

internal val DiffRow.anchor get() = if (oldLine == null && newLine == null) null else ReviewLine(oldLine, newLine)

/** A patch may be revised under the same ID. Always bind annotations to the reviewed contents. */
internal class FileReview internal constructor(
 val id: String,
 val path: String,
 val owner: DraftKey,
 private val beforeHash: String,
 private val afterHash: String,
 val items: Map<ReviewLine, ReviewNoteItem>,
) {
 constructor(snapshot: Rows.Patch, items: Map<ReviewLine, ReviewNoteItem>) : this(
  id = snapshot.id,
  path = snapshot.path,
  owner = DraftKey(snapshot.projectId, snapshot.taskId),
  beforeHash = sha(snapshot.before),
  afterHash = sha(snapshot.after),
  items = items,
 )

 val notes: Map<ReviewLine, String> get() = items.mapValues { it.value.body }
 val openItems: Map<ReviewLine, ReviewNoteItem> get() = items.filterValues { it.status == ReviewNoteStatus.OPEN }
 val openCount: Int get() = items.values.count { it.status == ReviewNoteStatus.OPEN }
 val resolvedCount: Int get() = items.values.count { it.status == ReviewNoteStatus.RESOLVED }
 val dismissedCount: Int get() = items.values.count { it.status == ReviewNoteStatus.DISMISSED }

 fun matches(p: Rows.Patch?) =
  p != null &&
   p.status == "PENDING" &&
   id == p.id &&
   owner.project == p.projectId &&
   owner.thread == p.taskId &&
   path == p.path &&
   beforeHash == sha(p.before) &&
   afterHash == sha(p.after)

 internal fun toJson(): JsonObject = buildJsonObject {
  put("id", JsonPrimitive(id))
  put("path", JsonPrimitive(path))
  put("project", JsonPrimitive(owner.project))
  put("thread", JsonPrimitive(owner.thread))
  put("beforeHash", JsonPrimitive(beforeHash))
  put("afterHash", JsonPrimitive(afterHash))
  put("items", buildJsonArray {
   for ((line, item) in items) {
    add(buildJsonObject {
     put("old", line.old?.let(::JsonPrimitive) ?: JsonNull)
     put("new", line.new?.let(::JsonPrimitive) ?: JsonNull)
     put("body", JsonPrimitive(item.body))
     put("status", JsonPrimitive(item.status.name))
     put("updatedAt", JsonPrimitive(item.updatedAt))
    })
   }
  })
 }

 companion object {
  internal fun fromJson(obj: JsonObject): FileReview? {
   val id = obj["id"]?.jsonPrimitive?.content ?: return null
   val path = obj["path"]?.jsonPrimitive?.content ?: return null
   val project = obj["project"]?.jsonPrimitive?.content ?: return null
   val thread = obj["thread"]?.jsonPrimitive?.content ?: return null
   val beforeHash = obj["beforeHash"]?.jsonPrimitive?.content ?: return null
   val afterHash = obj["afterHash"]?.jsonPrimitive?.content ?: return null
   val rawItems = obj["items"]?.jsonArray ?: return null
   val map = linkedMapOf<ReviewLine, ReviewNoteItem>()
   for (entry in rawItems) {
    val itemObj = entry.jsonObject
    val old = itemObj["old"]?.jsonPrimitive?.intOrNull
    val new = itemObj["new"]?.jsonPrimitive?.intOrNull
    if (old == null && new == null) continue
    val body = itemObj["body"]?.jsonPrimitive?.content?.trim().orEmpty()
    if (body.isBlank()) continue
    val status = ReviewNoteStatus.parse(itemObj["status"]?.jsonPrimitive?.content)
    val updatedAt = itemObj["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L
    map[ReviewLine(old, new)] = ReviewNoteItem(body, status, updatedAt)
   }
   if (map.isEmpty()) return null
   return FileReview(id, path, DraftKey(project, thread), beforeHash, afterHash, map)
  }
 }
}

internal class ReviewNotes(
 private val storageFile: File? = null,
 private val scope: CoroutineScope? = null,
 private val onFailure: (Exception) -> Unit = {},
) {
 private val files = mutableStateMapOf<String, FileReview>()
 private val pendingWrites = Channel<List<FileReview>>(Channel.CONFLATED)
 private val stateLock = Any()
 private val writeLock = Any()
 private val touchedIds = hashSetOf<String>()
 @Volatile private var restored = scope == null
 @Volatile private var writePending = false

 init {
  if (scope == null) files.putAll(readStored())
  else scope.launch {
   for (snapshot in pendingWrites) {
    try {
     withContext(Dispatchers.IO) {
      synchronized(writeLock) { writeStored(snapshot) }
     }
     synchronized(stateLock) {
      if (files.values.toList() == snapshot) writePending = false
     }
    }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { onFailure(e) }
   }
  }
 }

 suspend fun restore() {
  if (scope == null) return
  val stored = withContext(Dispatchers.IO) { readStored() }
  val needsFlush = synchronized(stateLock) {
   for ((id, review) in stored) {
    if (id !in touchedIds && id !in files) {
     files[id] = review
    }
   }
   restored = true
   writePending
  }
  if (needsFlush) persist()
 }

 fun flushSync() {
  if (storageFile == null) return
  val snapshot = synchronized(stateLock) {
   if (!restored || !writePending) return
   files.values.toList()
  }
  runCatching {
   synchronized(writeLock) { writeStored(snapshot) }
   synchronized(stateLock) {
    if (files.values.toList() == snapshot) writePending = false
   }
  }.onFailure { if (it is Exception) onFailure(it) }
 }

 fun get(p: Rows.Patch) = files[p.id]?.takeIf { it.matches(p) }

 fun edit(p: Rows.Patch, line: ReviewLine, body: String, status: ReviewNoteStatus? = null) {
  require(p.status == "PENDING" && (line.old != null || line.new != null))
  val current = get(p)?.items.orEmpty().toMutableMap()
  if (body.isBlank()) current.remove(line)
  else {
   val nextStatus = status ?: current[line]?.status ?: ReviewNoteStatus.OPEN
   current[line] = ReviewNoteItem(body.trim(), nextStatus, System.currentTimeMillis())
  }
  synchronized(stateLock) {
   touchedIds += p.id
   if (current.isEmpty()) files.remove(p.id) else files[p.id] = FileReview(p, current)
  }
  persist()
 }

 fun setStatus(p: Rows.Patch, line: ReviewLine, status: ReviewNoteStatus) {
  val existing = get(p) ?: return
  val item = existing.items[line] ?: return
  if (item.status == status) return
  val updated = existing.items.toMutableMap()
  updated[line] = item.copy(status = status, updatedAt = System.currentTimeMillis())
  synchronized(stateLock) {
   touchedIds += p.id
   files[p.id] = FileReview(p, updated)
  }
  persist()
 }

 fun markResolved(batch: List<FileReview>) {
  var changed = false
  val now = System.currentTimeMillis()
  synchronized(stateLock) {
   for (review in batch) {
    val current = files[review.id] ?: continue
    if (current !== review) continue
    val updated = current.items.mapValues { (_, item) ->
     if (item.status == ReviewNoteStatus.OPEN) item.copy(status = ReviewNoteStatus.RESOLVED, updatedAt = now)
     else item
    }
    touchedIds += review.id
    files[review.id] = FileReview(
     id = current.id,
     path = current.path,
     owner = current.owner,
     beforeHash = review.toJson()["beforeHash"]!!.jsonPrimitive.content,
     afterHash = review.toJson()["afterHash"]!!.jsonPrimitive.content,
     items = updated,
    )
    changed = true
   }
  }
  if (changed) persist()
 }

 fun clearCompleted(p: Rows.Patch) {
  val existing = get(p) ?: return
  val remaining = existing.items.filterValues { it.status == ReviewNoteStatus.OPEN }
  if (remaining.size == existing.items.size) return
  synchronized(stateLock) {
   touchedIds += p.id
   if (remaining.isEmpty()) files.remove(p.id) else files[p.id] = FileReview(p, remaining)
  }
  persist()
 }

 fun batch(p: Rows.Patch) =
  files.values.filter { it.owner == DraftKey(p.projectId, p.taskId) }.sortedBy { it.path }

 fun openBatch(p: Rows.Patch) =
  batch(p).filter { it.openCount > 0 }

 fun remove(batch: List<FileReview>) {
  var changed = false
  synchronized(stateLock) {
   batch.forEach {
    if (files[it.id] === it) {
     touchedIds += it.id
     files.remove(it.id)
     changed = true
    }
   }
  }
  if (changed) persist()
 }

 fun forget(project: String, thread: String? = null) =
  remove(files.values.filter { it.owner.project == project && (thread == null || it.owner.thread == thread) })

 fun prune(project: String, patches: List<Rows.Patch>) {
  remove(files.values.filter { r -> r.owner.project == project && !r.matches(patches.find { it.id == r.id }) })
 }

 private fun readStored(): Map<String, FileReview> {
  val file = storageFile ?: return emptyMap()
  if (!file.isFile) return emptyMap()
  return runCatching {
   val bytes = file.inputStream().use { it.readBytesLimited(8 * 1024 * 1024 + 1) }
   require(bytes.size <= 8 * 1024 * 1024) { "评语文件超出读取上限" }
   val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
   val arr = root?.get("files") as? JsonArray ?: return emptyMap()
   arr.mapNotNull { el ->
    runCatching { (el as? JsonObject)?.let { FileReview.fromJson(it) } }.getOrNull()
   }.associateBy { it.id }
  }.getOrDefault(emptyMap())
 }

 private fun persist() {
  if (storageFile == null) return
  val snapshot = synchronized(stateLock) {
   writePending = true
   if (!restored) return
   files.values.toList()
  }
  if (scope == null) {
   runCatching {
    synchronized(writeLock) { writeStored(snapshot) }
    synchronized(stateLock) { if (files.values.toList() == snapshot) writePending = false }
   }.onFailure { if (it is Exception) onFailure(it) }
  } else {
   pendingWrites.trySend(snapshot)
  }
 }

 private fun writeStored(snapshot: List<FileReview>) {
  val file = storageFile ?: return
  val directory = file.absoluteFile.parentFile ?: return
  directory.mkdirs()
  val payload = buildJsonObject {
   put("version", JsonPrimitive(1))
   put("files", buildJsonArray { snapshot.forEach { add(it.toJson()) } })
  }.toString()
  val temp = Files.createTempFile(directory.toPath(), "andcode-review-", ".tmp")
  try {
   Files.write(temp, payload.toByteArray(Charsets.UTF_8))
   try { Files.move(temp,file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING) }
   catch (_: AtomicMoveNotSupportedException) { Files.move(temp,file.toPath(),StandardCopyOption.REPLACE_EXISTING) }
  } finally { Files.deleteIfExists(temp) }
 }
}

internal fun reviewPrompt(key: DraftKey, batch: List<FileReview>, current: List<Rows.Patch>): String {
 require(key.thread.isNotBlank() && batch.isNotEmpty() && batch.all { it.owner == key }) { "只能合并同一会话的评语" }
 require(batch.all { r -> r.matches(current.find { it.id == r.id }) }) { "补丁已更新或已处理，请重新审查" }
 val active = batch.filter { it.openItems.isNotEmpty() }
 require(active.isNotEmpty()) { "没有待处理的评语" }
 return buildString {
  append("请根据以下行内评语修订待审查补丁。先用 read_patch 核对候选内容；原文件行号指修改前的版本。使用 revise_patch 更新原提案，保留其他改动，交由我审查。")
  append("\n补丁所属会话：${key.thread.take(8)}")
  for(file in active){
   append("\n\n文件：${JsonPrimitive(file.path)} · patch_id=${file.id}")
   for ((line, item) in file.openItems) {
    append("\n- ${line.label}：${item.body.replace("\n", "\n  ")}")
   }
  }
 }
}
