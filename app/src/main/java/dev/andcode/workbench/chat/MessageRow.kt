package dev.andcode.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.andcode.workbench.data.Rows

@Composable
internal fun MessageRow(
  event: Rows.Event,
  user: Boolean,
  streams: ReplyStreams? = null,
  actions: MessageActions? = null,
  media: EventMedia? = null,
  shownMedia: Set<String> = emptySet(),
  workDurationMs: Long = 0L,
  priorTokens: TokenAccum = TokenAccum(),
  replyMount: ReplyMount? = null,
  afterActivity: Boolean = false,
) {
  val scheme = MaterialTheme.colorScheme
  val highlighted = actions?.highlighted == true
  val highlightAccent = androidx.compose.ui.graphics.Color(0xFFC4843E)
  if (user) {
    Column(
      Modifier.fillMaxWidth().padding(start = 28.dp),
      horizontalAlignment = Alignment.End,
      verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        CompositionLocalProvider(LocalContentColor provides scheme.onSecondaryContainer) {
          Box(
            Modifier.background(
              if (highlighted) highlightAccent.copy(alpha = .12f) else scheme.secondaryContainer,
              RoundedCornerShape(16.dp),
            )
          ) {
            if (media == null) {
              val parsed = remember(event.detail) { parseQuotedUserMessage(event.detail) }
              Column(
                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                if (parsed.quotes.isNotEmpty()) SentQuoteCards(parsed.quotes, event.id)
                if (parsed.body.isNotBlank() || parsed.quotes.isEmpty()) {
                  ReplyText(event, true, streams, if (parsed.quotes.isEmpty()) event.detail else parsed.body)
                }
              }
            } else
              Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.End) {
                MediaStrip(media.keys.map { ChatMedia(it, stored = true) }, event.id, outgoing = true)
                val visible =
                  if (media.automaticPrompt)
                    event.detail.substringAfter(REFERENCE_HEADING, "").let {
                      if (it.isBlank()) "" else "引用文件：\n$it"
                    }
                  else event.detail
                if (visible.isNotBlank()) {
                  val parsed = remember(visible) { parseQuotedUserMessage(visible) }
                  Column(
                    Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    if (parsed.quotes.isNotEmpty()) SentQuoteCards(parsed.quotes, event.id)
                    if (parsed.body.isNotBlank() || parsed.quotes.isEmpty()) {
                      ReplyText(event, true, streams, if (parsed.quotes.isEmpty()) visible else parsed.body)
                    }
                  }
                }
              }
          }
        }
      }
      if (actions != null) MessageActionBar(event.id, actions, Alignment.End)
    }
  } else
    Column(
      Modifier.fillMaxWidth()
        .then(
          if (highlighted)
            Modifier.drawBehind {
              val strokePx = 2.5.dp.toPx()
              val topPx = 2.dp.toPx()
              val bottomPx = 6.dp.toPx()
              val barHeight = (size.height - topPx - bottomPx).coerceAtLeast(0f)
              drawRoundRect(
                color = highlightAccent,
                topLeft = Offset(0f, topPx),
                size = Size(strokePx, barHeight),
                cornerRadius = CornerRadius(strokePx, strokePx),
              )
            }.padding(start = 12.dp)
          else Modifier
        ),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      val showHead = replyMount !is ReplyMount.End &&
        (replyMount !is ReplyMount.Section || replyMount.index == 0)
      if (showHead) {
        Row(
          Modifier.fillMaxWidth().padding(top = if (afterActivity) 2.dp else 4.dp, bottom = 2.dp)
            .testTag("reply-heading-${event.id}"),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
          Box(
            Modifier.size(if (afterActivity) 7.dp else 5.dp)
              .background(if (afterActivity) scheme.primary else scheme.outlineVariant, CircleShape)
          )
          Text(
            if (afterActivity) "最终回复" else "回复",
            style = if (afterActivity) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelSmall,
            fontWeight = if (afterActivity) FontWeight.SemiBold else FontWeight.Medium,
            color = if (afterActivity) scheme.primary else scheme.onSurfaceVariant,
          )
        }
      }
      if (showHead && afterActivity) {
        HorizontalDivider(
          modifier = Modifier.padding(bottom = 5.dp),
          thickness = 1.dp,
          color = scheme.primary.copy(alpha = 0.30f),
        )
      }
      if (showHead && event.status in setOf("FAILED", "CANCELLED", "INTERRUPTED")) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          StatePill(event.status)
        }
      }
      if (showHead && workDurationMs >= MIN_VISIBLE_DURATION_MS && event.status !in setOf("RUNNING", "QUEUED")) {
        Text(
          "已工作 ${formatWorkDuration(workDurationMs)}",
          style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
          color = scheme.onSurfaceVariant.copy(alpha = 0.72f),
          modifier = Modifier.testTag("reply-duration-${event.id}"),
        )
      }
      when (replyMount) {
        null -> if (event.detail.isNotBlank()) ReplyText(event, false, streams, shownMedia = shownMedia)
        else Text(
          when (event.status) {
            "FAILED" -> "未收到回复"
            "INTERRUPTED" -> "回复中断"
            "CANCELLED" -> "回复已停止"
            else -> "等待回复"
          },
          style = MaterialTheme.typography.bodySmall,
          color = scheme.onSurfaceVariant,
        )
        ReplyMount.Pending -> Text("正在排版长回复…", style = MaterialTheme.typography.bodySmall)
        is ReplyMount.Section -> LongReplySection(event.id, replyMount)
        is ReplyMount.End -> if (replyMount.content.media.isNotEmpty()) MediaStrip(replyMount.content.media, event.id)
      }
      if (replyMount !is ReplyMount.Section) {
        StepProgress(event, streams, priorTokens)
        if (actions != null) MessageActionBar(event.id, actions, Alignment.Start)
      }
    }
}
