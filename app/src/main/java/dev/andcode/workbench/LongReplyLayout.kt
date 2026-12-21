package dev.andcode.workbench

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import dev.andcode.core.Workspace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

// The long path is selected before rendering a literal/Markdown fallback, including on restore.
internal fun needsLazyReply(text: String): Boolean =
  text.length > 3600 || text.count { it == '\n' } >= 48

internal suspend fun readableReply(
  text: String, shownMedia: Set<String>, workspace: (() -> Workspace)?,
): MediaReply {
  val parsed = mediaReply(text)
  return parsed.copy(items = parsed.items.filterNot { !it.remote && it.source in shownMedia }
    .filter { item ->
      if (!item.implicit || item.remote || item.stored) true
      else withContext(Dispatchers.IO) {
        try { workspace?.invoke()?.resolve(item.source)?.isFile == true }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
      }
    })
}

internal class LaidOutReply(
  private val source: String,
  private val shownMedia: Set<String>,
  val sections: List<MarkdownSection>,
  val media: List<ChatMedia>,
) {
  fun matches(reply: TranscriptItem.Reply) = source == reply.e.detail && shownMedia == reply.shownMedia
  private val tableScrolls = mutableMapOf<Int, ScrollState>()
  fun tableScroll(group: Int): ScrollState = tableScrolls.getOrPut(group) { ScrollState(0) }
}

internal class LongReplyLayouts {
  var ready by mutableStateOf<Map<String, LaidOutReply>>(emptyMap())
    private set
  private val parser = Mutex()

  // Launched by a mounted placeholder (or its saved anchor), never for the whole history.
  suspend fun prepare(
    part: TranscriptItem.Reply, workspace: (() -> Workspace)?, visible: () -> Set<String>,
  ) = parser.withLock {
    if (ready[part.key]?.matches(part) == true) return@withLock
    val source = part.e.detail
    val result = withContext(Dispatchers.Default) {
      try {
        val parsed = readableReply(source, part.shownMedia, workspace)
        val ctx = coroutineContext
        LaidOutReply(source, part.shownMedia,
          markdownSections(parsed.text) { ctx.ensureActive() }, parsed.items)
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        LaidOutReply(source, part.shownMedia, messagePages(source).mapIndexed { i, text ->
          MarkdownSection(emptyList(), literal = if (i == 0) text else text.removePrefix("\n"))
        }, emptyList())
      }
    }
    val keep = visible() + part.key
    val next = LinkedHashMap(ready)
    next.remove(part.key)
    next[part.key] = result
    while (next.size > 5) next.remove(next.keys.firstOrNull { it !in keep } ?: break)
    ready = next
  }
}

internal sealed interface ReplyMount {
  data object Pending : ReplyMount
  data class Section(val content: LaidOutReply, val index: Int) : ReplyMount
  data class End(val content: LaidOutReply) : ReplyMount
}

internal data class ChatListRow(
  val item: TranscriptItem, val key: String = item.key, val reply: ReplyMount? = null,
)

internal data class ChatListLayout(val rows: List<ChatListRow>, val itemOffsets: List<Int>) {
  fun indexOf(key: String) = rows.indexOfFirst { it.key == key }

  fun visibleKeys(list: LazyListState): Set<String> = list.layoutInfo.visibleItemsInfo.mapNotNull {
    rows.getOrNull(it.index)?.takeIf { row -> row.key == it.key }?.item?.key
  }.toSet()
}

internal fun liveLiteralLayout(source: String): LaidOutReply {
  // Keep offsets, not a new list of copied strings on every streaming update.
  val ends = ArrayList<Int>()
  var start = 0
  while (start < source.length) {
    var end = start + (source.length - start).coerceAtMost(1_600)
    var next = start
    var lines = 0
    while (next < end) {
      if (source[next++] == '\n' && ++lines == 32) {
        end = next
        break
      }
    }
    if (end < source.length && source[end - 1].isHighSurrogate() && source[end].isLowSurrogate())
      end--
    ends += end
    start = end
  }
  val sections = object : AbstractList<MarkdownSection>() {
    override val size: Int get() = ends.size
    override fun get(index: Int): MarkdownSection {
      val end = ends[index]
      val offset = if (index == 0) 0 else ends[index - 1]
      return MarkdownSection(emptyList(), literal = source.substring(offset, end))
    }
  }
  return LaidOutReply(source, emptySet(), sections, emptyList())
}

internal fun chatListLayout(
  items: List<TranscriptItem>,
  ready: Map<String, LaidOutReply>,
  liveTexts: Map<String, String> = emptyMap(),
): ChatListLayout {
  val offsets = ArrayList<Int>(items.size)
  val rows = ArrayList<ChatListRow>(items.size)
  for (item in items.asReversed()) {
    offsets += rows.size
    if (item !is TranscriptItem.Reply || item.e.status == "QUEUED") {
      rows += ChatListRow(item)
      continue
    }
    if (item.e.status == "RUNNING") {
      val liveBody = liveTexts[item.e.id] ?: item.e.detail
      if (!needsLazyReply(liveBody)) {
        rows += ChatListRow(item)
      } else {
        val content = liveLiteralLayout(liveBody)
        rows += ChatListRow(item, reply = ReplyMount.End(content))
        for (index in content.sections.indices.reversed())
          rows += ChatListRow(item, "${item.key}/section/$index", ReplyMount.Section(content, index))
      }
      continue
    }
    if (!needsLazyReply(item.e.detail)) {
      rows += ChatListRow(item)
      continue
    }
    val content = ready[item.key]?.takeIf { it.matches(item) }
    if (content == null) rows += ChatListRow(item, reply = ReplyMount.Pending)
    else {
      // Index zero is the newest edge in the reversed transcript. Retain the original
      // key at the bottom of the reply, where the whole-message actions belong.
      rows += ChatListRow(item, reply = ReplyMount.End(content))
      for (index in content.sections.indices.reversed())
        rows += ChatListRow(item, "${item.key}/section/$index", ReplyMount.Section(content, index))
    }
  }
  return ChatListLayout(rows, offsets)
}

/** Save the visible logical row, not an index that changes when a lazy reply is prepared. */
@Composable internal fun PreserveTranscriptAnchor(
  list: LazyListState, layout: ChatListLayout, prepare: suspend (TranscriptItem.Reply) -> Unit,
) {
  var saved by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
  var restoring by remember { mutableStateOf(saved.toList()) }
  val current by rememberUpdatedState(layout)
  val load by rememberUpdatedState(prepare)

  LaunchedEffect(list, layout, restoring) {
    if (restoring.size != 3 || layout.rows.isEmpty()) return@LaunchedEffect
    val (key, owner, offset) = restoring
    val ownerIndex = layout.indexOf(owner)
    val ownerRow = layout.rows.getOrNull(ownerIndex)
    if (key != owner && ownerRow?.reply == ReplyMount.Pending) {
      load(ownerRow.item as TranscriptItem.Reply)
      // Preparation changes the layout. Restore the exact slice in the next pass.
      return@LaunchedEffect
    }
    val exact = layout.indexOf(key)
    if (exact >= 0 || ownerIndex >= 0)
      list.scrollToItem(if (exact >= 0) exact else ownerIndex,
        if (exact >= 0) offset.toIntOrNull()?.coerceAtLeast(0) ?: 0 else 0)
    restoring = emptyList()
  }

  LaunchedEffect(list) {
    snapshotFlow {
      if (restoring.isNotEmpty()) return@snapshotFlow null
      val index = list.firstVisibleItemIndex
      val offset = list.firstVisibleItemScrollOffset
      val visible = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
      val row = current.rows.getOrNull(index)?.takeIf { it.key == visible?.key }
        ?: return@snapshotFlow null
      if (index == 0 && offset == 0) arrayListOf()
      else arrayListOf(row.key, row.item.key, offset.toString())
    }.collect { if (it != null) saved = it }
  }
}

@Composable internal fun replyReadingStyle(code: Boolean): TextStyle {
  val languages = LocaleList.current
  val locales = remember(languages) {
    LocaleList((languages.map { it.toLanguageTag() } + "en-US").distinct().joinToString(","))
  }
  return MaterialTheme.typography.bodyLarge.copy(
    localeList = locales,
    color = MaterialTheme.colorScheme.onSurface,
    textAlign = if (code) TextAlign.Start else TextAlign.Justify,
    lineBreak = if (code) LineBreak.Simple else LineBreak.Paragraph,
    hyphens = if (code) Hyphens.None else Hyphens.Auto,
  )
}

@Composable internal fun LongReplySection(eventId: String, mount: ReplyMount.Section) {
  val section = remember(mount.content, mount.index) { mount.content.sections[mount.index] }
  val group = section.tableGroup
  ChatSelection(Modifier.fillMaxWidth().testTag("reply-chunk-$eventId-${mount.index}")) {
    when {
      section.literal != null -> Text(section.literal, style = replyReadingStyle(section.literal.contains('`')))
      group != null -> {
        val scroll = remember(mount.content, group) { mount.content.tableScroll(group) }
        MarkdownTableContent(section.blocks.single() as MarkdownBlock.Table, scroll, section.tableHeader)
      }
      else -> MarkdownBlocksContent(section.blocks, Modifier.fillMaxWidth(), replyBody = replyReadingStyle(false))
    }
  }
}
