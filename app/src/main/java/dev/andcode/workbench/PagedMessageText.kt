package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.andcode.workbench.data.Rows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/** Replies render as one continuous transcript item; the transcript itself provides vertical scrolling. */
@Composable internal fun ReplyText(event:Rows.Event,user:Boolean,streams:ReplyStreams?,visible:String=event.detail,shownMedia:Set<String> = emptySet()){
 val live=event.status=="RUNNING"&&!user
 val stream=remember(streams,event.id,live){if(live)streams?.observe(event.id) else null}
 var latest by remember(event.id) { mutableStateOf<String?>(null) }
 val incoming = if (stream == null) null else stream.collectAsStateWithLifecycle().value
 val current = if (live) incoming ?: latest ?: visible else visible
 SideEffect { latest = if (live) current else null }
 val workspace=LocalMediaWorkspace.current
  val parsed by key(if(live) null else current,live,user,shownMedia,workspace){produceState<Pair<List<MarkdownBlock>,List<ChatMedia>>?>(null){
  if(!live && !user)value=withContext(Dispatchers.Default){
    val result=readableReply(current,shownMedia,workspace)
    continuousMarkdown(result.text) to result.items
  }
 }}
 val selection = androidx.compose.foundation.text.selection.rememberSelectionState()
 var pressed by remember(event.id) { mutableStateOf(false) }
 val hasSelection by remember(selection) { derivedStateOf { selection.selectedTexts.isNotEmpty() } }
 var lastShown by remember(event.id) { mutableStateOf<String?>(null) }
 val frozen = if (pressed || hasSelection) lastShown else null
 val shown = frozen ?: current
  val literal = !user && (live || parsed == null || frozen != null)
  SideEffect { lastShown = if (literal) shown else null }
  val width = if (user) Modifier else Modifier.fillMaxWidth()
  Column(width.testTag("message-body-${event.id}")){
   val literalStyle = if (user) MaterialTheme.typography.bodyMedium.copy(
     textAlign = androidx.compose.ui.text.style.TextAlign.Start,
   ) else replyReadingStyle(shown.contains('`'))
  val touch = if (literal) Modifier.observeSelectionTouch { pressed = it } else Modifier
  ChatSelection(touch.testTag("message-selection-${event.id}"), selection){
   val rich = parsed
    if (!user && !literal && rich != null) {
      MarkdownBlocksContent(rich.first, width.testTag("markdown-reply-${event.id}"), replyBody = literalStyle)
    } else LiteralBody(shown, if (live) width.testTag("live-reply-${event.id}") else width, literalStyle, user)
  }
  if (frozen == null) parsed?.second?.takeIf{it.isNotEmpty()}?.let{items->
   Spacer(Modifier.height(6.dp));MediaStrip(items,event.id)
  }
 }
}

// Incoming chunks are already coalesced. Only reflow the tail of an appending stream.
@Composable private fun LiteralBody(text:String,modifier:Modifier,style:TextStyle,user:Boolean=false){
 val cache=remember{object{var old=""; var pages=listOf("")}}
 val parts=remember(text){
  val pages=cache.pages
  if(pages.isNotEmpty() && text.startsWith(cache.old)) {
   val start=cache.old.length-pages.last().length
   pages.dropLast(1)+messagePages(text.substring(start.coerceAtLeast(0)))
  } else messagePages(text)
 }
 SideEffect { cache.old=text; cache.pages=parts }
 Column(modifier){parts.forEachIndexed{i,part->
  val body=if(i>0 && part.startsWith('\n'))part.drop(1) else part
  Text(body,style=style,modifier=if(user) Modifier else Modifier.fillMaxWidth())
 }}
}
