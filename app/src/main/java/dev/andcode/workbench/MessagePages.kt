package dev.andcode.workbench

/** Bound each native paragraph/layout and preserve every UTF-16 character, including surrogate pairs. */
internal fun messagePages(text:String):List<String> = toolPages(text)

internal data class MarkdownSection(
 val blocks:List<MarkdownBlock>,
 val tableGroup:Int?=null,
 val tableHeader:Boolean=true,
 val literal:String?=null,
)

internal fun continuousMarkdown(text:String):List<MarkdownBlock> =
 markdownSections(text, joinShortTables=true).flatMap { it.blocks }

internal fun markdownPages(text:String, continuous:Boolean=false):List<List<MarkdownBlock>> =
 markdownSections(text, joinShortTables=continuous).ifEmpty { listOf(MarkdownSection(emptyList())) }.map { it.blocks }

/** The transcript mounts one budgeted section per lazy item, not all sections in one Column. */
internal fun markdownSections(text:String,joinShortTables:Boolean=false,check:()->Unit={}):List<MarkdownSection> {
 val result=mutableListOf<MarkdownSection>();val page=mutableListOf<MarkdownBlock>()
 var chars=0;var lines=0;var nextTable=0
 fun flush(){if(page.isNotEmpty()){result+=MarkdownSection(page.toList());page.clear();chars=0;lines=0}}
 for(block in parseMarkdownBlocks(text)){
  check()
  if(block is MarkdownBlock.Table){
   flush()
   val group=nextTable++
   val parts=tablePages(block)
   if(joinShortTables) result+=MarkdownSection(listOf(block.copy(rows=parts.flatMap { it.rows })))
   else parts.forEachIndexed{i,part->result+=MarkdownSection(listOf(part),group,tableHeader=i==0)}
   continue
  }
  val source=when(block){is MarkdownBlock.Code->block.source;is MarkdownBlock.Paragraph->block.text;is MarkdownBlock.Heading->block.text;is MarkdownBlock.ListItem->block.text;is MarkdownBlock.Quote->block.text;is MarkdownBlock.Table->error("handled above")}
  for((index,part) in messagePages(source).withIndex()){
   check()
   val count=part.count{it=='\n'}+1
   if(chars+part.length>1800||lines+count>26||page.size>=26)flush()
   page+=when(block){
    is MarkdownBlock.Table->error("handled above")
    is MarkdownBlock.Code->block.copy(source=part)
    is MarkdownBlock.Paragraph->block.copy(text=part)
    is MarkdownBlock.Heading->if(index==0)block.copy(text=part) else MarkdownBlock.Paragraph(part)
    is MarkdownBlock.ListItem->if(index==0)block.copy(text=part) else MarkdownBlock.Paragraph(part)
    is MarkdownBlock.Quote->block.copy(text=part)
   };chars+=part.length;lines+=count
  }
 }
 flush();return result
}
