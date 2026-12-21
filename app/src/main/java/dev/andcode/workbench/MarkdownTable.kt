package dev.andcode.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal enum class TableAlignment { LEFT,CENTER,RIGHT }

/** Pipes inside code spans or escaped with a backslash belong to the cell. */
internal fun markdownCells(line:String):List<String> {
 val text=line.trim();val cells=mutableListOf<String>();val cell=StringBuilder();var index=0;var ticks=0
 while(index<text.length){
  val char=text[index]
  if(char=='\\'&&index+1<text.length&&text[index+1]=='|'){cell.append('|');index+=2;continue}
  if(char=='`'){
   val start=index;while(index<text.length&&text[index]=='`')index++
   val count=index-start;if(ticks==0)ticks=count else if(ticks==count)ticks=0
   cell.append(text.substring(start,index));continue
  }
  if(char=='|'&&ticks==0){cells+=cell.toString().trim();cell.clear()}else cell.append(char)
  index++
 }
 cells+=cell.toString().trim()
 if(text.startsWith('|')&&cells.firstOrNull().isNullOrEmpty())cells.removeAt(0)
 if(text.endsWith('|')&&!text.endsWith("\\|")&&cells.lastOrNull().isNullOrEmpty())cells.removeAt(cells.lastIndex)
 return cells
}

internal fun readMarkdownTable(lines:List<String>,start:Int):Pair<MarkdownBlock.Table,Int>? {
 if(start+1>=lines.size||'|' !in lines[start])return null
 val headers=markdownCells(lines[start]);val separators=markdownCells(lines[start+1])
 // Extreme shapes stay as paged literal text instead of creating an enormous native layout.
 if(headers.size !in 1..8||headers.sumOf{it.length}>800||separators.size!=headers.size||separators.any{!it.matches(Regex(":?-{3,}:?"))})return null
 val alignments=separators.map{when{it.startsWith(':')&&it.endsWith(':')->TableAlignment.CENTER;it.endsWith(':')->TableAlignment.RIGHT;else->TableAlignment.LEFT}}
 val rows=mutableListOf<List<String>>();var index=start+2
 while(index<lines.size&&lines[index].isNotBlank()&&'|' in lines[index]){
  val row=markdownCells(lines[index]);if(row.size>headers.size)break
  rows+=row+List(headers.size-row.size){""};index++
 }
 return MarkdownBlock.Table(headers,rows,alignments) to index
}

/** Repeat the header on each page; split oversized cells without dropping text or surrogate pairs. */
internal fun tablePages(table:MarkdownBlock.Table):List<MarkdownBlock.Table> {
 val columns=table.headers.size;val headerChars=table.headers.sumOf{it.length}
 val cellLimit=(1800-headerChars)/columns
 fun chunks(text:String):List<String>{
  if(text.isEmpty())return listOf("")
  val result=mutableListOf<String>();var at=0
  while(at<text.length){var end=minOf(text.length,at+cellLimit);if(end<text.length&&text[end-1].isHighSurrogate()&&text[end].isLowSurrogate())end--;result+=text.substring(at,end);at=end}
  return result
 }
 val pages=mutableListOf<MarkdownBlock.Table>();val rows=mutableListOf<List<String>>();var chars=headerChars
 val rowLimit=(26/columns-1).coerceAtLeast(1)
 fun flush(){if(rows.isNotEmpty()){pages+=table.copy(rows=rows.toList());rows.clear();chars=headerChars}}
 table.rows.forEach{row->
  val cells=row.map(::chunks);repeat(cells.maxOfOrNull{it.size}?:1){part->
   val values=cells.map{it.getOrNull(part).orEmpty()};val size=values.sumOf{it.length}
   if(rows.isNotEmpty()&&(chars+size>1800||rows.size>=rowLimit))flush()
   rows+=values;chars+=size
  }
 }
 flush();return pages.ifEmpty{listOf(table)}
}

@Composable internal fun MarkdownTableContent(
 table:MarkdownBlock.Table,
 scroll:androidx.compose.foundation.ScrollState=rememberScrollState(),
 showHeader:Boolean=true,
){
 val scheme=MaterialTheme.colorScheme
 val onLink=LocalReplyLinkHandler.current
 BoxWithConstraints(Modifier.fillMaxWidth().testTag("markdown-table")){
  val cellWidth=(maxWidth/table.headers.size).coerceIn(128.dp,240.dp)
  Column(Modifier.horizontalScroll(scroll).testTag("markdown-table-scroll")){
   val rows=if(showHeader) listOf(table.headers)+table.rows else table.rows
   rows.forEachIndexed{rowIndex,row->
    val header=showHeader&&rowIndex==0
    Row(Modifier.height(IntrinsicSize.Min)){
     row.forEachIndexed{column,text->
      val alignment=when(table.alignments[column]){TableAlignment.LEFT->TextAlign.Start;TableAlignment.CENTER->TextAlign.Center;TableAlignment.RIGHT->TextAlign.End}
      val codeBg=scheme.surfaceVariant.copy(alpha=0.42f)
      val styled=remember(text,codeBg,scheme.onSurface,scheme.primary,onLink){inlineMarkdown(text,codeBg,scheme.onSurface,androidx.compose.ui.graphics.Color.Unspecified,scheme.primary,onLink)}
      Box(Modifier.width(cellWidth).fillMaxHeight().border(.5.dp,scheme.outlineVariant).background(if(header)scheme.surfaceVariant else scheme.surface).padding(8.dp)){
       Text(styled,Modifier.fillMaxWidth(),style=MaterialTheme.typography.bodyMedium,fontWeight=if(header)FontWeight.SemiBold else FontWeight.Normal,textAlign=alignment)
      }
     }
    }
   }
  }
 }
}
