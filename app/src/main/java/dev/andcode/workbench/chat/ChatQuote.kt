package dev.andcode.workbench

internal const val QUOTE_FEEDBACK_LIMIT = 3000
internal const val MAX_QUOTE_ENTRIES = 12

data class QuoteEntry(
  val id: String = java.util.UUID.randomUUID().toString(),
  val text: String,
  val feedback: String = "",
)

internal data class ChatQuote(
  val selection: Pair<String, String>,
  val feedback: String,
  val entries: List<QuoteEntry> = listOf(QuoteEntry(id = "legacy", text = selection.second, feedback = feedback)),
) {
  val text: String get() = entries.joinToString("\n\n") { it.text }
  val hasFeedback: Boolean get() = entries.any { it.feedback.isNotBlank() }
}

internal data class ParsedQuotedMessage(
  val quotes: List<QuoteEntry>,
  val body: String,
)

internal fun WorkbenchUi.withoutSubmittedQuote(sent: ChatQuote?): WorkbenchUi {
  if (sent == null) return this
  val sameLegacy = quotedSelection === sent.selection && quotedFeedback == sent.feedback
  val sameDeck = quotedOwnerToken == sent.selection.first && quotedEntries == sent.entries
  return if (sameLegacy || sameDeck)
    copy(quotedSelection = null, quotedFeedback = "", quotedEntries = emptyList(), quotedOwnerToken = "")
  else this
}

/** Build the outgoing turn without rewriting the user's editable draft. */
internal fun quotedMessageBody(quote: String, feedback: String, draft: String): String {
  if (quote.isBlank()) return draft
  val block = quote.trim().lineSequence().joinToString("\n") { "> $it".trimEnd() }
  return listOf(block, feedback.trim().takeIf(String::isNotEmpty)?.let { "批注：$it" }, draft.trimStart())
    .filterNotNull().filter(String::isNotBlank).joinToString("\n\n")
}

internal fun quotedMessageBody(entries: List<QuoteEntry>, draft: String): String {
  val valid = entries.filter { it.text.isNotBlank() }
  if (valid.isEmpty()) return draft
  val sections = mutableListOf<String>()
  for (entry in valid) {
    sections += entry.text.trim().lineSequence().joinToString("\n") { "> $it".trimEnd() }
    entry.feedback.trim().takeIf(String::isNotEmpty)?.let { sections += "批注：$it" }
  }
  draft.trimStart().takeIf(String::isNotBlank)?.let { sections += it }
  return sections.joinToString("\n\n")
}

/** Parse one or more leading blockquote + optional annotation pairs back into persistent cards. */
internal fun parseQuotedUserMessage(raw: String): ParsedQuotedMessage {
  val trimmed = raw.trimStart('\n', '\r')
  if (!trimmed.startsWith(">")) return ParsedQuotedMessage(emptyList(), raw)
  val lines = trimmed.lines()
  var i = 0
  val quotes = mutableListOf<QuoteEntry>()
  while (i < lines.size) {
    while (i < lines.size && lines[i].isBlank()) i++
    if (i >= lines.size || !lines[i].startsWith(">")) break
    val quoteLines = mutableListOf<String>()
    while (i < lines.size && lines[i].startsWith(">")) {
      quoteLines += lines[i].removePrefix(">").removePrefix(" ")
      i++
    }
    while (i < lines.size && lines[i].isBlank()) i++
    var note = ""
    if (i < lines.size && (lines[i].startsWith("批注：") || lines[i].startsWith("批注:"))) {
      val firstLine = lines[i].removePrefix("批注：").removePrefix("批注:")
      val noteLines = mutableListOf(firstLine)
      i++
      while (i < lines.size) {
        val line = lines[i]
        if (line.isBlank()) {
          // Stop annotation paragraph at blank line so following user body or next quote stays separate.
          break
        }
        if (line.startsWith(">")) break
        noteLines += line
        i++
      }
      note = noteLines.joinToString("\n").trim()
    }
    val quoteText = quoteLines.joinToString("\n").trim()
    if (quoteText.isNotBlank()) {
      quotes += QuoteEntry(id = "sent-${quotes.size}", text = quoteText, feedback = note)
    }
  }
  while (i < lines.size && lines[i].isBlank()) i++
  val body = if (i < lines.size) lines.subList(i, lines.size).joinToString("\n") else ""
  return if (quotes.isEmpty()) ParsedQuotedMessage(emptyList(), raw)
  else ParsedQuotedMessage(quotes, body)
}
