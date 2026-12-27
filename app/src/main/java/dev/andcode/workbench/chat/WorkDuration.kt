package dev.andcode.workbench

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import dev.andcode.workbench.data.Rows
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.andcode.core.StepUsage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull

internal const val MIN_VISIBLE_DURATION_MS = 1_000L
private const val SUBAGENT_DURATION_PREFIX = "sub:"

/** Editorial duration label for chat headers and metadata, e.g. "18秒", "1分24秒", "1小时5分". */
internal fun formatWorkDuration(millis: Long): String {
  val totalSeconds = (millis / 1000L).coerceAtLeast(0L)
  if (totalSeconds < 60L) return "${totalSeconds}秒"
  val minutes = totalSeconds / 60L
  val seconds = totalSeconds % 60L
  if (minutes < 60L) {
    return if (seconds == 0L) "${minutes}分" else "${minutes}分${seconds}秒"
  }
  val hours = minutes / 60L
  val remMinutes = minutes % 60L
  return if (remMinutes == 0L) "${hours}小时" else "${hours}小时${remMinutes}分"
}

/** Compact tabular clock label for floating overlay and tight slots, e.g. "0:18", "1:24". */
internal fun formatClockDuration(millis: Long): String {
  val totalSeconds = (millis / 1000L).coerceAtLeast(0L)
  val hours = totalSeconds / 3600L
  val minutes = (totalSeconds % 3600L) / 60L
  val seconds = totalSeconds % 60L
  return if (hours > 0L) {
    "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
  } else {
    "$minutes:${seconds.toString().padStart(2, '0')}"
  }
}

internal fun turnDurationsKey(taskId: String) = "turn.durations.$taskId"
internal fun subagentDurationKey(eventId: String) = "$SUBAGENT_DURATION_PREFIX$eventId"

internal class TurnDurationStore(private val prefs: SharedPreferences) {
  fun load(taskId: String?): Map<String, Long> {
    if (taskId.isNullOrBlank()) return emptyMap()
    val raw = prefs.getString(turnDurationsKey(taskId), "").orEmpty()
    if (raw.isBlank()) return emptyMap()
    return runCatching {
      val obj = Json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching emptyMap()
      buildMap {
        for ((k, v) in obj) {
          val ms = (v as? JsonPrimitive)?.longOrNull ?: continue
          if (ms >= MIN_VISIBLE_DURATION_MS) put(k, ms)
        }
      }
    }.getOrDefault(emptyMap())
  }

  @Synchronized
  fun record(taskId: String, key: String, durationMs: Long): Map<String, Long> {
    if (taskId.isBlank() || key.isBlank() || durationMs < MIN_VISIBLE_DURATION_MS) {
      return load(taskId)
    }
    val updated = load(taskId).toMutableMap()
    updated[key] = durationMs
    return save(taskId, updated)
  }

  @Synchronized
  fun retain(taskId: String, events: List<Rows.Event>): Map<String, Long> {
    val keys = events.mapTo(mutableSetOf()) { if (it.kind == "subagent") subagentDurationKey(it.id) else it.id }
    return save(taskId, load(taskId).filterKeys { it in keys })
  }

  @Synchronized
  fun copyBranch(source: String, target: String, ids: Map<String, String>) {
    val timings = load(source)
    if (timings.isEmpty()) return
    val copy = buildMap {
      for ((from, to) in ids) {
        timings[from]?.let { put(to, it) }
        timings[subagentDurationKey(from)]?.let { put(subagentDurationKey(to), it) }
      }
    }
    if (copy.isNotEmpty()) save(target, copy)
  }

  private fun save(taskId: String, updated: Map<String, Long>): Map<String, Long> {
    if (updated.isEmpty()) {
      clearTask(taskId)
      return updated
    }
    val encoded = buildJsonObject {
      for ((k, v) in updated) put(k, JsonPrimitive(v))
    }.toString()
    prefs.edit { putString(turnDurationsKey(taskId), encoded) }
    return updated
  }

  fun clearTask(taskId: String) {
    if (taskId.isBlank()) return
    prefs.edit { remove(turnDurationsKey(taskId)) }
  }

  fun clearTasks(taskIds: Collection<String>) {
    if (taskIds.isEmpty()) return
    prefs.edit { taskIds.forEach { if (it.isNotBlank()) remove(turnDurationsKey(it)) } }
  }
}

internal data class TurnDurationTargets(
  val activityDurations: Map<String, Long> = emptyMap(),
  val replyDurations: Map<String, Long> = emptyMap(),
)

/** A reply is opened before the HTTP call. Neither its created timestamp nor tasks.updated
 * is a completion time. Show only recorded durations, once per real run, never inferred gaps. */
internal fun computeTurnDurations(
  items: List<TranscriptItem>,
  savedDurations: Map<String, Long>,
  liveTurnId: String? = null,
): TurnDurationTargets {
  if (savedDurations.isEmpty()) return TurnDurationTargets()
  val activities = mutableMapOf<String, Long>()
  val replies = mutableMapOf<String, Long>()
  var duration: Long? = null
  var activity: String? = null
  var reply: String? = null
  fun finish() {
    val elapsed = duration ?: return
    val key = activity
    if (key != null) activities[key] = elapsed else reply?.let { replies[it] = elapsed }
  }
  for (part in items) when (part) {
    is TranscriptItem.User -> {
      finish()
      activity = null
      reply = null
      duration = savedDurations[part.e.id]?.takeIf {
        it >= MIN_VISIBLE_DURATION_MS && part.e.id != liveTurnId
      }
    }
    is TranscriptItem.Activity -> if (reply == null || part.count > 0) activity = part.key
    is TranscriptItem.Reply -> reply = part.e.id
    else -> Unit
  }
  finish()
  return TurnDurationTargets(activities, replies)
}

internal fun subagentDurationMs(
  event: Rows.Event,
  taskRunning: Boolean,
  savedDurations: Map<String, Long>,
  now: Long,
): Long {
  val live = taskRunning && event.status in setOf("RUNNING", "QUEUED")
  if (live) {
    return if (event.created > 0L) (now - event.created).coerceAtLeast(0L) else 0L
  }
  return savedDurations[subagentDurationKey(event.id)] ?: 0L
}

/** Only tick while this view is visible. Device sleep and background time are included on return. */
@Composable
internal fun rememberWorkTick(enabled: Boolean): State<Long> {
  val owner = LocalLifecycleOwner.current
  return produceState(SystemClock.elapsedRealtime(), owner, enabled) {
    if (enabled) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        value = SystemClock.elapsedRealtime()
        delay(1_000L)
      }
    }
  }
}

internal data class WorkFigures(val total: TokenAccum, val part: Int = 0, val done: Int = 0)

/** Sample the latest figures, not every parser delta. A null hand-off from the
 * stream to the stored event must not clear the last visible count for a frame. */
@Composable
internal fun rememberWorkFigures(current: WorkFigures?): WorkFigures? {
  val latest by rememberUpdatedState(current)
  var visible by remember { mutableStateOf(current) }
  LaunchedEffect(current != null) {
    if (current == null) {
      delay(600L)
      visible = null
    } else {
      snapshotFlow { latest }.collect { next ->
        if (next != null) visible = next
        delay(400L)
      }
    }
  }
  return visible
}

@Composable
internal fun LiveWorkStatus(
  runtime: RuntimeStatus,
  label: String,
  liveReply: Rows.Event? = null,
  streams: ReplyStreams? = null,
  modifier: Modifier = Modifier,
  turnCompletedTokens: TokenAccum = TokenAccum(),
) {
  val tick by rememberWorkTick(runtime.active)
  val elapsed = runtime.workMillis(tick)
  val scheme = MaterialTheme.colorScheme
  val usageStream = remember(streams, liveReply?.taskId, liveReply?.id) {
    liveReply?.let { streams?.observeUsage(it.taskId, it.id) }
  }
  val usage = key(usageStream) { usageStream?.collectAsStateWithLifecycle()?.value }
  val phaseLabel = usage?.hint ?: when {
     liveReply?.kind == "context" -> if (runtime.retryAt > System.currentTimeMillis()) "压缩等待重试" else "压缩中"
     label == "已用时" -> label
     label == "压缩中" -> if (usage?.phase == StepUsage.Phase.RETRY) "等待重试" else label
     usage?.phase == StepUsage.Phase.THINK -> "思考中"
     usage?.phase == StepUsage.Phase.TEXT -> "回复中"
     usage?.phase == StepUsage.Phase.ARGUMENTS -> "准备工具"
     usage?.phase == StepUsage.Phase.RETRY -> "等待重试"
     else -> label
   }
   val stablePhaseLabel = rememberStableLivePhaseLabel(
     phaseLabel,
     runtime.active,
     runtime.runs.values.singleOrNull()?.leaseId.orEmpty(),
   )
  val count = usage?.tokens ?: liveReply?.outputTokens
  val total = turnCompletedTokens.plus(count, usage?.estimated ?: liveReply?.outputEstimated ?: true)
  val figures = rememberWorkFigures(
    if (total.hasAny || (usage?.part ?: 0) > 0) WorkFigures(total, usage?.part ?: 0, usage?.done ?: 0) else null
  )
  val text = remember(stablePhaseLabel, figures) {
    buildList {
      add(stablePhaseLabel)
      if (figures != null) {
        if (figures.part > 0) add("第${figures.part}段 ${figures.done}%")
        val value = figures.total
        if (value.hasAny) {
          val compact = if (value.tokens in 1000L..Int.MAX_VALUE.toLong()) shortTokens(value.tokens.toInt()) else value.tokens.toString()
          add((if (value.estimated) "≈" else "") + compact + " tokens")
        }
      }
    }.joinToString(" · ")
  }
  val labelStyle = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
  val ink = scheme.onSurfaceVariant.copy(alpha = .88f)
  val pillShape = RoundedCornerShape(10.dp)
  Box(
    modifier =
      modifier
        .clip(pillShape)
        .background(scheme.surfaceContainerLow.copy(alpha = 0.78f), pillShape)
        .border(BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = 0.42f)), pillShape)
        .diagonalWorkShimmer(runtime.active, scheme.primary)
        .then(if (runtime.active) Modifier.testTag("live-work-shimmer") else Modifier),
  ) {
    Row(
      modifier = Modifier.testTag("live-work-status")
        .widthIn(min = if (figures != null) 204.dp else 104.dp)
        .padding(horizontal = 7.dp, vertical = 3.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
      Box(Modifier.size(5.dp).background(HighlightAmber, CircleShape))
      Text(
        text,
        modifier = Modifier.weight(1f, fill = figures != null),
        style = labelStyle,
        color = ink,
        maxLines = if (liveReply?.kind == "context" || usage?.hint != null) 2 else 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (elapsed >= MIN_VISIBLE_DURATION_MS) {
        Text(formatClockDuration(elapsed), style = labelStyle, color = ink, maxLines = 1)
      }
    }
  }
}
