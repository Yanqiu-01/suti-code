package dev.andcode.workbench

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

internal data class MessageActions(
  val rewindEnabled: Boolean,
  val editEnabled: Boolean,
  val rewind: () -> Unit,
  val fork: () -> Unit,
  val copy: () -> Unit,
  val edit: () -> Unit,
  val highlighted: Boolean = false,
  val toggleHighlight: (() -> Unit)? = null,
  val quoteAsk: (() -> Unit)? = null,
)

// Message actions use the same warm neutral palette as the rest of the icon family.
@Composable
internal fun MessageInkImage(
  kind: String,
  description: String?,
  modifier: Modifier = Modifier,
  alpha: Float = 1f,
) {
  InkAsset(kind, modifier, description = description, alpha = alpha)
}

@Composable
private fun MessageActionButton(
  eventId: String,
  action: String,
  label: String,
  enabled: Boolean = true,
  onClick: () -> Unit,
) {
  IconButton(
    onClick = onClick,
    enabled = enabled,
    modifier = Modifier.size(width = 34.dp, height = 34.dp).testTag("message-action-$action-$eventId"),
  ) {
    MessageInkImage(
      kind = "message_$action",
      description = label,
      modifier = Modifier.size(18.dp).testTag("message-action-glyph-$action-$eventId"),
      alpha = if (enabled) .72f else .28f,
    )
  }
}

@Composable
internal fun MessageActionBar(
  eventId: String,
  actions: MessageActions,
  alignment: androidx.compose.ui.Alignment.Horizontal,
) {
  val scheme = MaterialTheme.colorScheme
  Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    horizontalArrangement = Arrangement.spacedBy(0.dp, alignment),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    MessageActionButton(eventId, "rewind", "回退本轮", actions.rewindEnabled, actions.rewind)
    MessageActionButton(eventId, "fork", "从此处分支", actions.rewindEnabled, actions.fork)
    MessageActionButton(eventId, "copy", "复制消息", onClick = actions.copy)
    MessageActionButton(eventId, "edit", "编辑消息", actions.editEnabled, actions.edit)
    actions.toggleHighlight?.let { onHighlight ->
      TextButton(
        onClick = onHighlight,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
        modifier = Modifier.height(30.dp).testTag("message-action-highlight-$eventId"),
      ) {
        Text(
          if (actions.highlighted) "★ 已高亮" else "☆ 高亮",
          style = MaterialTheme.typography.labelSmall,
          color =
            if (actions.highlighted) androidx.compose.ui.graphics.Color(0xFFC4843E)
            else scheme.onSurfaceVariant.copy(alpha = .75f),
        )
      }
    }
    actions.quoteAsk?.let { onQuote ->
      TextButton(
        onClick = onQuote,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
        modifier = Modifier.height(30.dp).testTag("message-action-quote-$eventId"),
      ) {
        Text(
          "添加到对话",
          style = MaterialTheme.typography.labelSmall,
          color = scheme.onSurfaceVariant.copy(alpha = .75f),
        )
      }
    }
  }
}
