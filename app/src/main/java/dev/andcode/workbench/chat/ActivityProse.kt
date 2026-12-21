package dev.andcode.workbench

import dev.andcode.workbench.data.Rows

/** A blank preface or an exact tool-title echo is UI chrome, not assistant prose. */
internal fun hasActivityProse(detail: String, tools: List<Rows.Event>): Boolean {
  if (detail.isBlank()) return false
  if (tools.isEmpty() || detail.length > 180) return true
  val text = detail.trim().trimEnd('。', '.', '！', '!', '…', '·', '：', ':').trimEnd()
    .removeSurrounding("**").removePrefix("正在").trimStart()
  if (text.isBlank()) return true
  return tools.none { tool ->
    val title = tool.title.trim().trimEnd('·').trimEnd()
    val kind = tool.kind.orEmpty()
    val label = dev.andcode.core.Agent.label(kind)
    text == title || text == title.substringBefore('·').trimEnd() ||
      (label != kind && text == label)
  }
}
