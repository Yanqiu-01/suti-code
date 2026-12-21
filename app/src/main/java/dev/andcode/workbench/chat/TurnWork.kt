package dev.andcode.workbench

import dev.andcode.core.GoalPlan
import dev.andcode.core.GoalStep
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Read only the host receipt of a successful plan call, never prose or tool output from a file. */
internal fun readPlanReceipt(raw: String): List<GoalStep> =
  runCatching {
    val record = Json.parseToJsonElement(raw) as JsonObject
    require(record["status"] == JsonPrimitive("SAVED"))
    GoalPlan.read(record.getValue("steps") as JsonArray)
  }.getOrDefault(emptyList())

internal data class ThreadWork(
  val items: List<TranscriptItem>,
  val turnId: String,
  val pinned: List<GoalStep>,
)

/** Keep only the latest snapshot for each user turn. Only the newest turn can be pinned. */
internal fun threadWork(
  items: List<TranscriptItem>,
  taskId: String?,
  pinCurrent: Boolean,
  live: Boolean = false,
): ThreadWork {
  val out = ArrayList<TranscriptItem>(items.size)
  var user = ""
  var start = 0
  var plan = emptyList<GoalStep>()
  var pinnedPlan = emptyList<GoalStep>()
  val media = mutableListOf<ChatMedia>()
  val body = mutableListOf<TranscriptItem>()

  fun finish(last: Boolean) {
    val shouldPin = last && pinCurrent && plan.isNotEmpty() && (live || plan.any { it.status != "completed" })
    if (shouldPin) pinnedPlan = plan
    else if (plan.isNotEmpty()) out.add(start, TranscriptItem.Plan(user, plan))
    // File patches are consolidated into the bottom-left session artifacts pill so chat stays
    // focused on conversation and progress. Generated media still follows completed answers.
    val answers = body.filterIsInstance<TranscriptItem.Reply>().filter { it.e.status == "COMPLETED" }
    // A build may unpack hundreds of icons. Only promote command images explicitly linked
    // in an answer. Preserve the original attachment and the same download key otherwise.
    val linked = if (media.any { it.commandImage }) answers.flatMap { answer ->
      val text = answer.e.detail
      if ("](" !in text) emptyList() else mediaReply(text).items
        .filterNot { it.remote || it.implicit }.map { it.source }
    }.toSet() else emptySet()
    val results = if (answers.isEmpty()) emptyList() else media.filter {
      !it.commandImage || it.artifactPath in linked
    }.distinctBy { it.source }
    val moved = results.mapTo(hashSetOf()) { it.source }
    for (part in body) when (part) {
      is TranscriptItem.Review -> Unit
      is TranscriptItem.Activity ->
        out += if (moved.isEmpty() || part.media.isEmpty()) part else part.copy(media = part.media.filterNot { it.source in moved })
      else -> out += part
    }
    if (results.isNotEmpty()) {
      out += TranscriptItem.Results(user, results, emptyList())
    }
    body.clear()
    media.clear()
  }

  for (item in items) {
    when (item) {
      is TranscriptItem.User -> {
        finish(false)
        out += item
        user = item.e.id
        start = out.size
        plan = emptyList()
        continue
      }
      is TranscriptItem.Activity -> {
        for (e in item.steps.asReversed()) {
          if (user.isNotEmpty() && e.kind == "update_plan" && e.status == "COMPLETED" &&
            e.taskId == taskId) {
            val snapshot = readPlanReceipt(e.detail)
            if (snapshot.isNotEmpty()) {
              plan = snapshot
              break
            }
          }
        }
        media.addAll(item.media)
      }
      is TranscriptItem.Review -> continue
      else -> Unit
    }
    body += item
  }
  finish(true)
  return ThreadWork(out, user, pinnedPlan)
}
