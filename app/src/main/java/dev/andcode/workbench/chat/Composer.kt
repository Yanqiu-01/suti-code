package dev.andcode.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.andcode.core.DeviceRef
import dev.andcode.core.ImageReference

/** Ignore a second tap on the same submission, including the brief send→stop transition.
 * The token is tied to the composed draft, not its text: the guard retains no message data. */
internal class SendTapGuard {
  private var sentAt = -300L
  private var sentRevision: Any? = null
  private var sentThread: String? = null

  fun accept(revision: Any, thread: String?, stop: Boolean, now: Long): Boolean {
    if (now - sentAt in 0L until 300L) {
      if (!stop && sentRevision === revision) return false
      if (stop && (sentThread == null || sentThread == thread)) return false
    }
    if (!stop) {
      sentAt = now
      sentThread = thread
      sentRevision = revision
    }
    return true
  }
}

@Composable
internal fun Composer(
  s: WorkbenchUi,
  actions: ThreadActions,
  here: Boolean,
  targetEntryMode: Boolean,
  onTargetEntryMode: (Boolean) -> Unit,
  onManageConnections: () -> Unit,
  onReferences: () -> Unit,
  onEditScope: () -> Unit = {},
  contextDetails: Boolean,
  onContextDetails: (Boolean) -> Unit,
  onEditGoal: () -> Unit,
  onRunCommand: (String) -> Unit,
  quotedText: String = "",
  onClearQuote: () -> Unit = {},
  quoteFeedback: String = "",
  onQuoteFeedback: (String) -> Unit = {},
  quoteEntries: List<QuoteEntry> = emptyList(),
  onQuoteEntryFeedback: (String, String) -> Unit = { _, text -> onQuoteFeedback(text) },
  onRemoveQuoteEntry: (String) -> Unit = { onClearQuote() },
) {
  val c = MaterialTheme.colorScheme
  val absolutePathPrompt = s.draft.trimStart().matches(
    Regex("""^/(?:storage|sdcard|data|mnt|system|vendor|proc|dev|etc|home|root|opt|workspace|var|usr|media|run|apex|product|metadata|obb|cache)(?:/|$).*""", RegexOption.IGNORE_CASE)
  )
  val slashMode = s.draft.trimStart().startsWith("/") && !absolutePathPrompt
  val suggestions = if (slashMode) WorkbenchCommands.matching(s.draft.trimStart()) else emptyList()
  val effectiveQuotes = remember(quoteEntries, quotedText, quoteFeedback) {
    if (quoteEntries.isNotEmpty()) quoteEntries
    else if (quotedText.isNotBlank()) listOf(QuoteEntry(id = "single", text = quotedText, feedback = quoteFeedback))
    else emptyList()
  }
  val hasQuoteFeedback = effectiveQuotes.any { it.feedback.isNotBlank() }
  val hasContent = s.draft.isNotBlank() || (!targetEntryMode && (s.references.isNotEmpty() || effectiveQuotes.isNotEmpty()))
  val canSend = hasContent && !s.projectLoading && !s.currentTaskLaunching && !s.submitting &&
    !s.busy && !s.mainStopped && (!here || s.currentQueuedInputOpen)
  val quoting = effectiveQuotes.isNotEmpty() && !targetEntryMode && !slashMode
  val prompt = remember(effectiveQuotes, s.draft, quoting) {
    if (quoting) quotedMessageBody(effectiveQuotes, s.draft) else s.draft
  }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val compact = maxWidth < 392.dp || LocalDensity.current.fontScale * s.fontScale > 1.25f
    // Use the conversation pane after IME padding, not the device's full screen.
    val pickerSize =
      DpSize((maxWidth - 16.dp).coerceIn(0.dp, 520.dp), (maxHeight - 68.dp).coerceIn(144.dp, 396.dp))
    val commandViewport = (maxHeight - 140.dp).coerceIn(0.dp, 220.dp)
    val dragState = LocalChatImageDrag.current
    val hoveringDrop = dragState?.hoveringComposer == true
    Surface(
      shape = RoundedCornerShape(24.dp),
      color = c.surface,
      shadowElevation = if (hoveringDrop) 4.dp else 1.dp,
      border = BorderStroke(
        if (hoveringDrop) 1.6.dp else 0.8.dp,
        if (hoveringDrop) c.primary else c.outlineVariant.copy(alpha = .65f),
      ),
      modifier =
        Modifier.fillMaxWidth()
          .padding(horizontal = if (compact) 10.dp else 14.dp, vertical = 8.dp)
          .onGloballyPositioned { coords -> dragState?.composerBounds = coords.boundsInRoot() }
          .testTag("composer-shell"),
    ) {
      Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
        if (suggestions.isNotEmpty() && commandViewport > 0.dp)
          Surface(
            color = c.surfaceContainer,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().testTag("slash-command-list"),
          ) {
            LazyColumn(Modifier.heightIn(max = commandViewport).testTag("slash-command-options")) {
              items(suggestions, key = { it.name }) { command ->
                Row(
                  Modifier.fillMaxWidth()
                    .clickable(enabled = canSend) {
                      val argument = s.draft.trimStart().dropWhile { !it.isWhitespace() }.trim()
                      onRunCommand(command.name + (if (argument.isBlank()) "" else " $argument"))
                    }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("slash-command-${command.name.removePrefix("/")}"),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    command.name + " · " + command.title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = c.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
            }
          }
        if (s.phoneAccess.any && (!s.currentTaskRunning || here)) {
          val label =
            listOfNotNull(
                if (s.phoneAccess.screen) if (s.phoneAccess.screenshots) "手机操作含截图" else "手机操作"
                else null,
                if (s.phoneAccess.curl) "后台 curl" else null,
              )
              .joinToString(" · ")
          Text(
            label,
            Modifier.testTag("phone-active-tools")
              .clickable(onClick = actions.phoneSettings)
              .padding(horizontal = 10.dp, vertical = 6.dp),
            color = c.primary,
            style = MaterialTheme.typography.labelMedium,
          )
        }
        if (effectiveQuotes.isNotEmpty()) {
          val editable = !s.submitting && !s.projectLoading && !s.currentTaskLaunching &&
            (!s.busy || (here && s.currentQueuedInputOpen))
          ComposerQuoteDeck(
            entries = effectiveQuotes,
            editable = editable,
            onUpdateFeedback = onQuoteEntryFeedback,
            onRemove = onRemoveQuoteEntry,
          )
        }
        if (targetEntryMode || s.planMode || s.persistentMode)
          Row(Modifier.padding(start = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (s.persistentMode)
 ModeLabel("持续运行", "persistent-mode-hint", s.persistentMode || (!s.currentTaskRunning && !s.currentTaskLaunching && !s.busy)) {
                actions.setPersistentMode(false)
              }
            if (s.planMode)
              ModeLabel("计划 · 只读", "plan-mode-hint", !s.currentTaskRunning && !s.currentTaskLaunching && !s.busy) {
                actions.setPlanMode(false)
              }
            if (targetEntryMode)
              ModeLabel("设置目标", "target-entry-hint", true) { onTargetEntryMode(false) }
          }
        val draftMedia = remember(s.references) {
  s.references.filter(ImageReference::media).map { ChatMedia(it, stored = ImageReference.isStored(it)) }
}
var draftGallery by remember(s.composerKey, s.references) { mutableStateOf<Int?>(null) }
draftGallery?.takeIf { it in draftMedia.indices }?.let { index ->
  MediaGalleryFullscreenDialog(
    items = draftMedia,
    initialIndex = index,
    id = "draft-${s.task?.id.orEmpty()}",
    device = LocalDraftDevice.current,
    onDismiss = { draftGallery = null },
    replaceDraftMedia = true,
  )
}
if (s.references.isNotEmpty())
          LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(s.references, key = { it }) { path ->
              if (ImageReference.media(path)) {
  val index = draftMedia.indexOfFirst { it.source == path }
  PhotoChip(
    path,
    remove = { actions.toggleReference(path) },
    onPreview = { if (index >= 0) draftGallery = index },
  )
}
              else
                InputChip(
                  selected = true,
                  onClick = { actions.toggleReference(path) },
                  label = {
                    Text(
                      DeviceRef.label(path) + " ×",
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  },
                  modifier =
                    Modifier.widthIn(max = 280.dp).semantics {
                      contentDescription = "移除引用：${DeviceRef.label(path)}"
                    },
                )
            }
          }
        if (draftMedia.any { it.video }) {
          Text("视频会按时长抽取 1–6 帧发送，不含音轨。", style = MaterialTheme.typography.labelSmall,
            color = c.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
        }
        BasicTextField(
          s.draft,
          actions.setDraft,
          enabled = !s.submitting && !s.projectLoading && !s.currentTaskLaunching &&
            (!s.busy || (s.currentTaskRunning && s.currentQueuedInputOpen)),
          minLines = 1,
          maxLines = 5,
          textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface),
          cursorBrush = SolidColor(c.primary),
          modifier =
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp).semantics {
              contentDescription = "会话输入"
            },
          decorationBox = { inner ->
            Box {
              if (s.draft.isEmpty())
                Text(
                  if (targetEntryMode) "输入目标…" else "输入消息…",
                  color = c.onSurfaceVariant,
                  style = MaterialTheme.typography.bodyLarge,
                )
              inner()
            }
          },
        )
        Row(
          Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          ComposerTools(
            s,
            actions,
            targetEntryMode,
            onTargetEntryMode,
            onEditGoal,
            onReferences,
            onEditScope,
            compact,
          )
          val metered = if (!hasContent || slashMode || targetEntryMode || s.mainStopped) s
            else s.copy(pendingEstimate = actions.estimate(prompt))
          ModelControls(
            metered,
            actions,
            compact,
            contextDetails,
            onContextDetails,
            onManageConnections,
            pickerSize,
          )
          val running = here || s.currentTaskLaunching
          val workers = here && s.events.any { it.kind == "subagent" && it.status in setOf("RUNNING", "QUEUED") }
          val stopOnly = running && (!hasContent || s.mainStopped || s.currentTaskLaunching)
          val label = when {
            s.mainStopped -> if (workers) "停止子组" else "正在停止"
            stopOnly -> "停止主任务"
            s.submitting -> "正在发送"
            slashMode -> "运行命令"
            targetEntryMode -> "开始推进目标"
            here -> "中断并发送"
            s.planMode -> "发送计划请求"
            quoting && hasQuoteFeedback -> "发送批注"
            quoting && s.draft.isBlank() -> "发送引用"
            else -> "发送"
          }
          var menu by remember(s.composerKey, running, s.mainStopped) { mutableStateOf(false) }
          val send: () -> Unit = send@{
            if (!canSend) return@send
            if (slashMode) { onRunCommand(s.draft); return@send }
            if (targetEntryMode) {
              val goal = runCatching { TargetMode.validate(s.draft) }
                .getOrElse { actions.notify(it.message ?: "目标无效"); return@send }
              actions.setTargetGoal(goal)
              onTargetEntryMode(false)
            } else if (quoting && actions.submitQuoted != null) {
              actions.submitQuoted.invoke(metered.submissionBudget())
              return@send
            } else if (quoting) {
              // Legacy callers without a dedicated submit hook still receive the prepared text.
              actions.setDraft(prompt)
              onClearQuote()
            }
            actions.submitEstimated?.invoke(metered.submissionBudget()) ?: actions.submitTask()
          }
          val guard = remember(s.project?.id) { SendTapGuard() }
          val revision = remember(s.composerKey, prompt, s.references, targetEntryMode, s.planMode) { Any() }
          val tap = if (!stopOnly) send else if (s.mainStopped) actions.cancelWorkers else actions.cancelTask
          val enabled = if (stopOnly) !s.mainStopped || workers else canSend
          Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Surface(
              shape = CircleShape,
              color = when { stopOnly -> c.secondaryContainer; canSend -> c.primary; else -> c.surfaceVariant },
              modifier = Modifier.size(42.dp).combinedClickable(
                enabled = enabled || (here && !s.mainStopped), role = Role.Button,
                onClick = {
                  if (!enabled) actions.notify("暂时无法发送，草稿已保留")
                  else if (s.mainStopped || guard.accept(revision, s.task?.id, stopOnly, android.os.SystemClock.uptimeMillis())) tap()
                },
                onLongClickLabel = "发送与停止选项",
                onLongClick = if (here && !s.mainStopped) ({ menu = true }) else null,
              ).semantics { contentDescription = label },
            ) {
              Box(contentAlignment = Alignment.Center) {
                Glyph(if (stopOnly) "stop" else "send", Modifier.size(20.dp),
                  if (stopOnly) c.error else if (canSend) c.onPrimary else c.onSurfaceVariant)
              }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
              if (hasContent) DropdownMenuItem(text = { Text(if (slashMode) "运行命令" else "发送") },
                enabled = canSend, onClick = { menu = false; send() })
              DropdownMenuItem(text = { Text("停止主任务") },
                onClick = { menu = false; actions.cancelTask() })
              DropdownMenuItem(text = { Text("停止子组") }, enabled = workers,
                onClick = { menu = false; actions.cancelWorkers() })
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ModeLabel(label: String, tag: String, enabled: Boolean, close: () -> Unit) {
  val c = MaterialTheme.colorScheme
  Surface(
    shape = RoundedCornerShape(10.dp),
    color = c.secondaryContainer,
    modifier =
      Modifier.testTag(tag)
        .clickable(
          enabled = enabled,
          role = Role.Button,
          onClickLabel = "退出$label",
          onClick = close,
        ),
  ) {
    Text(
      label + if (enabled) "  ×" else "",
      style = MaterialTheme.typography.labelSmall,
      color = c.onSecondaryContainer,
      modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun ComposerTools(
  s: WorkbenchUi,
  actions: ThreadActions,
  targetEntryMode: Boolean,
  onTargetEntryMode: (Boolean) -> Unit,
  onEditGoal: () -> Unit,
  onReferences: () -> Unit,
  onEditScope: () -> Unit,
  compact: Boolean,
) {
  val c = MaterialTheme.colorScheme
  var tools by remember(s.project?.id, s.task?.id) { mutableStateOf(false) }
  Box {
    IconButton(
      onClick = { tools = true },
      enabled = !s.projectLoading && !s.busy && !s.submitting && !s.currentTaskLaunching,
      modifier =
        Modifier.size(if (compact) 38.dp else 40.dp).testTag("composer-tools").semantics {
          contentDescription = "附件与模式"
        },
    ) {
      Glyph("attach", Modifier.size(22.dp))
    }
    DropdownMenu(
      expanded = tools,
      onDismissRequest = { tools = false },
      shape = RoundedCornerShape(18.dp),
      containerColor = c.surface,
      modifier = Modifier.widthIn(min = 192.dp),
    ) {
      DropdownMenuItem(
        text = { Text("上传图片和视频") },
        leadingIcon = { Glyph("image", Modifier.size(18.dp)) },
        onClick = {
          tools = false
          actions.pickPhotos()
        },
        modifier = Modifier.testTag("photo-menu"),
      )
      DropdownMenuItem(
        text = { Text("引用文件") },
        leadingIcon = { Glyph("folder", Modifier.size(18.dp)) },
        onClick = {
          tools = false
          onReferences()
        },
        modifier = Modifier.testTag("reference-button"),
      )
      DropdownMenuItem(
        text = { Text("工作目录与编辑权限") },
        leadingIcon = { Glyph("workspace", Modifier.size(18.dp)) },
        trailingIcon =
          if (s.editScope.hasAny) {
            {
              Text(
                "已配置",
                style = MaterialTheme.typography.labelSmall,
                color = c.primary,
              )
            }
          } else null,
        enabled = !s.currentTaskRunning && !s.currentTaskLaunching,
        onClick = {
          tools = false
          onEditScope()
        },
        modifier = Modifier.testTag("edit-scope-button"),
      )
      DropdownMenuItem(
        text = { Text("手机工具") },
        leadingIcon = { Glyph("mobile", Modifier.size(18.dp)) },
        onClick = {
          tools = false
          actions.phoneSettings()
        },
        modifier = Modifier.testTag("composer-phone-tools"),
      )
      HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = c.outlineVariant)
      DropdownMenuItem(
        text = { Text(if (s.planMode) "退出计划" else "计划模式") },
        leadingIcon = { Glyph("activity", Modifier.size(18.dp)) },
        enabled = !s.currentTaskRunning && !s.currentTaskLaunching,
        onClick = {
          tools = false
          actions.setPlanMode(!s.planMode)
        },
        modifier = Modifier.testTag("plan-mode-toggle"),
      )
      DropdownMenuItem(
        text = {
          Column {
            Text(if (s.persistentMode) "关闭持续模式" else "持续模式 · Persistent")
            Text("断网、限流时持续重试至恢复或手动停止", style = MaterialTheme.typography.labelSmall)
          }
        },
        leadingIcon = { Text("∞", style = MaterialTheme.typography.titleLarge) },
 enabled = s.persistentMode || (!s.currentTaskRunning && !s.currentTaskLaunching && !s.busy),
        onClick = {
          tools = false
          actions.setPersistentMode(!s.persistentMode)
        },
        modifier = Modifier.testTag("persistent-mode-toggle"),
      )
      DropdownMenuItem(
        text = {
          Text(
            when {
              targetEntryMode -> "取消设置目标"
              s.targetGoal.isNotBlank() -> "调整目标"
              else -> "设置目标"
            }
          )
        },
        leadingIcon = { Glyph("target", Modifier.size(18.dp)) },
        enabled = !s.currentTaskRunning && !s.currentTaskLaunching,
        onClick = {
          tools = false
          if (!targetEntryMode && s.targetGoal.isNotBlank()) onEditGoal()
          else onTargetEntryMode(!targetEntryMode)
        },
        modifier = Modifier.testTag("target-entry-toggle"),
      )
    }
  }
}
