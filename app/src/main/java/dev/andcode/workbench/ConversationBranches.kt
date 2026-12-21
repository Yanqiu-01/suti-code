package dev.andcode.workbench

import dev.andcode.core.ConversationHistory
import dev.andcode.core.Message
import dev.andcode.workbench.data.Rows

internal const val REFERENCE_HEADING = "\n\n引用文件：\n"

internal data class ConversationBranchPoint(
  val event: Rows.Event,
  val messageIndex: Int,
  val prompt: String,
)

/**
 * A pasted heading is ordinary user text. Recover only from the redacted display event, never copy
 * a request's host instructions, attachment samples or read capabilities.
 */
private fun originalPrompt(detail: String, message: Message): String {
  val end = message.userTextLength
  if (
    end != null &&
      end in 1..detail.length &&
      (end == detail.length || detail.startsWith(REFERENCE_HEADING, end))
  )
    return detail.take(end)
  // Legacy entries have no explicit boundary. Actual attachment labels follow the last heading.
  if (
    REFERENCE_HEADING !in detail ||
      message.content.startsWith(detail) ||
      message.content.contains("\n[用户本轮消息]\n$detail")
  )
    return detail
  return detail.substringBeforeLast(REFERENCE_HEADING)
}

/** Persisted turn IDs survive compaction. Older histories use only unambiguous prompt matches. */
internal fun conversationBranchPoints(
  history: List<Message>,
  events: List<Rows.Event>,
): List<ConversationBranchPoint> {
  val users = events.filter { it.kind == "user" }
  val byId = users.associateBy { it.id }
  val out = mutableListOf<ConversationBranchPoint>()
  var ceiling = users.size
  history.withIndex().toList().asReversed().forEach { (index, message) ->
    if (message.role != "user" || ConversationHistory.isSummary(message)) return@forEach
    val event =
      if (message.turnId.isNotBlank()) byId[message.turnId]
      else
        users
          .take(ceiling)
          .filter { candidate ->
            val prompt = originalPrompt(candidate.detail, message)
            prompt.isNotBlank() &&
              (message.content == prompt || message.content.startsWith(prompt + "\n"))
          }
          .singleOrNull()
    if (event != null) {
      val position = users.indexOfFirst { it.id == event.id }
      if (position < ceiling) {
        out += ConversationBranchPoint(event, index, originalPrompt(event.detail, message))
        ceiling = position
      }
    }
  }
  return out.asReversed()
}

internal data class BranchContent(
  val messages: List<Message>,
  val events: List<Rows.Event>,
  val draft: String,
)

/** Compute both history boundaries before mutating the database. */
internal fun branchContent(
  history: List<Message>,
  events: List<Rows.Event>,
  forkEventId: String?,
): BranchContent {
  if (forkEventId == null) return BranchContent(history, events, "")
  val selectedIndex = events.indexOfFirst { it.id == forkEventId }
  require(selectedIndex >= 0) { "这条消息已不存在，请重新选择" }
  val selected = events[selectedIndex]
  val owner = events.subList(0, selectedIndex + 1).lastOrNull { it.kind == "user" }
  val point =
    conversationBranchPoints(history, events).firstOrNull { it.event.id == owner?.id }
      ?: error("这条消息已不在当前上下文中，请重新选择节点")
  if (selected.kind == "user")
    return BranchContent(history.take(point.messageIndex), events.take(selectedIndex), point.prompt)
  val nextUser =
    (point.messageIndex + 1 until history.size).firstOrNull { history[it].role == "user" }
      ?: history.size
  val answer =
    (point.messageIndex + 1 until nextUser).lastOrNull {
      history[it].role == "assistant" && history[it].calls.isEmpty()
    }
  return BranchContent(
    history.take(answer?.plus(1) ?: nextUser),
    events.take(selectedIndex + 1),
    "",
  )
}
