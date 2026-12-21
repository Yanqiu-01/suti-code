package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.andcode.core.StepUsage
import dev.andcode.workbench.data.Rows
import kotlinx.coroutines.delay
import java.util.Locale

internal fun activeReply(events: List<Rows.Event>, taskId: String): Rows.Event? {
    for (i in events.indices.reversed()) {
        val event = events[i]
        if (event.taskId != taskId) continue
        if (event.kind == "user") return null
        if (event.kind == "assistant") return event.takeIf { it.status == "RUNNING" }
    }
    return null
}

internal fun activeCompaction(events: List<Rows.Event>, taskId: String): Rows.Event? {
    for (i in events.indices.reversed()) {
        val event = events[i]
        if (event.taskId != taskId) continue
        if (event.kind == "context" && event.status == "RUNNING") return event
        if (event.kind in setOf("user", "assistant")) return null
    }
    return null
}

internal data class TokenAccum(
    val tokens: Long = 0L,
    val estimated: Boolean = false,
    val hasAny: Boolean = false,
) {
    fun plus(count: Int?, stepEstimated: Boolean): TokenAccum {
        if (count == null) return this
        val safe = count.coerceAtLeast(0).toLong()
        return TokenAccum(
            tokens = tokens + safe,
            estimated = (hasAny && estimated) || stepEstimated,
            hasAny = true,
        )
    }
}

internal fun computeTurnPriorTokens(events: List<Rows.Event>): Map<String, TokenAccum> {
    if (events.isEmpty()) return emptyMap()
    val result = HashMap<String, TokenAccum>()
    var accum = TokenAccum()
    for (event in events) {
        when (event.kind) {
            "user" -> accum = TokenAccum()
            "assistant_step", "assistant" -> {
                result[event.id] = accum
                if (event.status != "RUNNING" && event.outputTokens != null) {
                    accum = accum.plus(event.outputTokens, event.outputEstimated != false)
                }
            }
        }
    }
    return result
}

internal fun computeTurnAccum(events: List<Rows.Event>, taskId: String): TokenAccum {
    if (activeCompaction(events, taskId) != null) return TokenAccum()
    val lastTaskEvent = events.lastOrNull { it.taskId == taskId && it.kind != EventMedia.KIND }
    if (lastTaskEvent != null && lastTaskEvent.kind == "assistant" && lastTaskEvent.status != "RUNNING") {
        return TokenAccum()
    }
    val start = events.indexOfLast { it.taskId == taskId && it.kind == "user" } + 1
    var accum = TokenAccum()
    for (i in start until events.size) {
        val event = events[i]
        if (event.taskId != taskId) continue
        if (event.kind in setOf("assistant_step", "assistant") && event.status != "RUNNING" && event.outputTokens != null) {
            accum = accum.plus(event.outputTokens, event.outputEstimated != false)
        }
    }
    return accum
}

internal fun computeSessionOutputTokens(
    events: List<Rows.Event>,
    taskId: String? = null,
    liveReply: Rows.Event? = null,
    liveUsage: StepUsage? = null,
): TokenAccum {
    var accum = TokenAccum()
    for (event in events) {
        if (taskId != null && event.taskId != taskId) continue
        if (event.kind !in setOf("assistant_step", "assistant")) continue
        if (liveReply != null && event.id == liveReply.id && event.status == "RUNNING") {
            val liveCount = liveUsage?.tokens ?: event.outputTokens
            val liveEst = liveUsage?.estimated ?: event.outputEstimated ?: true
            accum = accum.plus(liveCount, liveEst)
        } else if (event.status != "RUNNING" && event.outputTokens != null) {
            accum = accum.plus(event.outputTokens, event.outputEstimated != false)
        }
    }
    return accum
}

internal fun usageLabel(count: Int, estimated: Boolean): String =
    usageLabel(count.toLong(), estimated)

internal fun usageLabel(count: Long, estimated: Boolean): String =
    (if (estimated) "约 " else "") + String.format(Locale.US, "%,d tokens", count)

internal fun cumulativeUsageLabel(
    stepCount: Int?,
    stepEstimated: Boolean,
    prior: TokenAccum,
): String? {
    if (stepCount == null) {
        if (!prior.hasAny) return null
        val prefix = if (prior.estimated) "累计约 " else "累计 "
        return prefix + String.format(Locale.US, "%,d tokens", prior.tokens)
    }
    if (!prior.hasAny) return usageLabel(stepCount, stepEstimated)
    val total = prior.plus(stepCount, stepEstimated)
    val prefix = if (total.estimated) "累计约 " else "累计 "
    val delta = String.format(Locale.US, "%,d", stepCount.coerceAtLeast(0))
    return prefix + String.format(Locale.US, "%,d tokens（+%s）", total.tokens, delta)
}

@Composable
internal fun StepProgress(
    event: Rows.Event,
    streams: ReplyStreams?,
    priorTokens: TokenAccum = TokenAccum(),
) {
    val live = event.status == "RUNNING"
    val stream = remember(streams, event.taskId, event.id, live) {
        if (live) streams?.observeUsage(event.taskId, event.id) else null
    }
    val usage = if (stream == null) null else stream.collectAsStateWithLifecycle().value
    val count = usage?.tokens ?: event.outputTokens
    if (!live && count == null) return
    val labels = mutableListOf<String>()
    if (event.kind == "subagent" && (usage == null || (usage.at == 0L && usage.phase != StepUsage.Phase.RETRY))) return
    if (live) labels += usage?.hint ?: when (usage?.phase) {
        StepUsage.Phase.THINK -> "思考中"
        StepUsage.Phase.TEXT -> "正在回复"
        StepUsage.Phase.ARGUMENTS -> "准备调用工具"
        StepUsage.Phase.RETRY -> "等待第 ${usage.retry} 次重试"
        else -> if (event.detail.isBlank()) "等待模型响应" else "正在回复"
    }
    val usageText = cumulativeUsageLabel(count, usage?.estimated ?: event.outputEstimated ?: true, priorTokens)
    if (usageText != null) labels += usageText
    if (live) {
        val start = remember(event.id, event.created) {
            event.created.takeIf { it > 0 } ?: System.currentTimeMillis()
        }
        val now by rememberWorkTick(true)
        val elapsed = remember(now, start) { ((System.currentTimeMillis() - start) / 1000).coerceAtLeast(0) }
        labels += "${elapsed}s"
    }
    Text(labels.joinToString(" · "), Modifier.testTag("step-usage-${event.id}"),
        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        color = if (live) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
}

internal data class ProgressBlock(val lead: Rows.Event?, val tools: List<Rows.Event>) {
    val key get() = lead?.id ?: tools.first().id
    val needsAttention get() = tools.any { it.status !in setOf("COMPLETED", "APPLIED") }
}

// A model response can request several tools. Keep these together, in their original order.
internal fun progressBlocks(steps: List<Rows.Event>): List<ProgressBlock> = buildList {
    var lead: Rows.Event? = null
    var tools = mutableListOf<Rows.Event>()
    fun flush() {
        if (lead != null || tools.isNotEmpty()) add(ProgressBlock(lead, tools))
        tools = mutableListOf()
    }
    for (event in steps) {
        if (event.kind == "assistant_step" || event.kind == "assistant") {
            flush()
            lead = event
        } else tools += event
    }
    flush()
}

@Composable
internal fun ActivityRow(
    group: TranscriptItem.Activity,
    streams: ReplyStreams? = null,
    durationMs: Long = 0L,
    priorTokens: Map<String, TokenAccum> = emptyMap(),
    onStopSubagent: (String) -> Unit = {},
    onDisclosureChange: (Boolean) -> Unit = {},
    onStepCollapse: () -> Unit = {},
    liveRuntime: RuntimeStatus? = null,
) {
    val blocks = remember(group.steps) { progressBlocks(group.steps) }
    val lastToolBlock = remember(blocks) { blocks.indexOfLast { it.tools.isNotEmpty() } }
    var expanded by remember(group.key) { mutableStateOf(false) }
    val cutoff = (blocks.size - 5).coerceAtLeast(0)
    val hidden = blocks.take(cutoff).count { !it.needsAttention }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (hidden > 0) {
            TextButton(onClick = {
                expanded = !expanded
                onDisclosureChange(expanded)
            }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(if (expanded) "收起较早的步骤" else "展开较早的 $hidden 步")
            }
        }
        blocks.forEachIndexed { index, block ->
            if (!expanded && index < cutoff && !block.needsAttention) return@forEachIndexed
            key(block.key) {
                val lead = block.lead
                if (lead != null) {
                    if (hasActivityProse(lead.detail, block.tools)) ChatSelection {
                        MarkdownContent(lead.detail.trim(), Modifier.fillMaxWidth().testTag("activity-prose"))
                    }
                    if (block.tools.isEmpty()) StepProgress(lead, streams, priorTokens[lead.id] ?: TokenAccum())
                }
                if (block.tools.isNotEmpty()) {
                    val tools = remember(block.tools, group.closed, group.latestTurn, group.taskRunning) {
                        TranscriptItem.Activity(block.tools, group.closed, group.latestTurn, taskRunning = group.taskRunning)
                    }
                    val blockDuration = if (index == lastToolBlock) durationMs else 0L
                    val blockRuntime = if (index == lastToolBlock) liveRuntime else null
                    ToolGroup(tools, streams, blockDuration, onStopSubagent, onDisclosureChange,
                        onStepCollapse, blockRuntime, lead, lead?.let { priorTokens[it.id] } ?: TokenAccum())
                }
            }
        }
        if (lastToolBlock < 0 && durationMs >= MIN_VISIBLE_DURATION_MS && group.active == null && group.liveSubagents == 0) {
            Text(
                "已工作 ${formatWorkDuration(durationMs)}",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier.testTag("activity-duration-${group.key}"),
            )
        }
        if (group.media.isNotEmpty()) {
            val (files, direct) = remember(group.media) { group.media.partition { it.commandImage } }
            var showFiles by remember(group.key, files) { mutableStateOf(false) }
            if (files.isNotEmpty()) {
                TextButton(onClick = { showFiles = !showFiles; onDisclosureChange(showFiles) },
                    modifier = Modifier.testTag("command-images-${group.key}")) {
                    Text(if (showFiles) "收起命令图片" else "查看命令图片 · ${files.size}")
                }
            }
            val visible = if (showFiles) group.media else direct
            if (visible.isNotEmpty()) MediaStrip(visible, group.key)
        }
    }
}
