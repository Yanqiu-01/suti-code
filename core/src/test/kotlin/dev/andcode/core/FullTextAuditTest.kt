package dev.andcode.core

import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class FullTextAuditTest {
 @get:Rule val temp=TemporaryFolder()
 private fun workspace()=Workspace(temp.newFolder())
 private fun valid(s:String)=s.toByteArray().toString(Charsets.UTF_8)==s
 private fun library(w:Workspace)=DeviceLibrary({true}){listOf(DeviceVolume("primary","手机",w.root))}
 private fun Workspace.zip(name:String, vararg parts:Pair<String, String>){
  ZipOutputStream(resolve(name).outputStream()).use{out->for((key,text) in parts){
   out.putNextEntry(ZipEntry(key));out.write(text.toByteArray());out.closeEntry()
  }}
 }
 private suspend fun rebuild(maxChars:Int,maxLines:Int,page:suspend (Int,Int)->FilePage):String {
  val text=StringBuilder();var l=1;var c=1
  while(true){
   val p=page(l,c)
   assertTrue("$l:$c — page length ${p.text.length} > $maxChars",p.text.length<=maxChars)
   assertTrue("$l:$c — invalid UTF-16",valid(p.text))
   val lines=p.text.splitToSequence('\n').toList()
   assertTrue(lines.size-(if(lines.last().isEmpty())1 else 0)<=maxLines)
   for((i,line) in lines.withIndex()){
    if(line.isEmpty() && i==lines.lastIndex)break
    val prefix=if(i==0 && c!=1)"$l:$c: " else "${l+i}: "
    assertTrue(line.startsWith(prefix));text.append(line.removePrefix(prefix));if(i<lines.lastIndex)text.append('\n')
   }
   if(!p.hasMore)break
   assertTrue(p.nextLine>l || (p.nextLine==l && p.nextColumn>c));l=p.nextLine;c=p.nextColumn
  }
  return text.toString()
 }
 @Test fun linePrefixAndEmojiShareTheLastFourColumns():Unit=runBlocking {
  val w=workspace();val src="x".repeat(492)+"\n🧪实验\n"
  w.write("f",src);val first=w.readPage("f",maxChars=500)
  assertTrue("line number prefix caused an unpaired high surrogate",valid(first.text))
  assertEquals(src,rebuild(500,160){l,c->w.readPage("f",l,160,c,500)})
 }
 @Test fun everyCursorReconstructsMixedTextExactlyOnBothSources():Unit=runBlocking {
  val w=workspace();val file="试验记录.txt";val ref=DeviceRef("primary",file);val lib=library(w)
  val rand=Random(4101);val glyphs=listOf("𠀀","🧪","α","字","0"," ","\t",":","𝄞","á")
  val src=buildString{repeat(57){row->repeat(rand.nextInt(760)){append(glyphs.random(rand))};append(if(row%3==0)"\r\n\n" else "\n")};append("尾部无换行")}
  w.write(file,src)
  for(cap in listOf(500,501,502,503,504,505,509,997)){
   assertEquals(src,rebuild(cap,3){l,c->w.readPage(file,l,3,c,cap)})
   assertEquals(src,rebuild(cap,3){l,c->lib.page(ref,l,3,c,cap)})
  }
  assertEquals(src,w.read(file))
 }
 @Test fun openingASearchHitNeverStartsOnHalfACharacter():Unit=runBlocking {
  val w=workspace();w.write("f","🧪"+"a".repeat(79)+"TAIL")
  val hit=w.codeResults("TAIL").hits.single();assertEquals(82,hit.column)
  val page=w.readPage(hit.path,hit.line,160,hit.column-80)
  assertTrue(valid(page.text));assertTrue(page.text.contains("🧪"));assertTrue(page.text.contains("TAIL"))
 }
 @Test fun grepClipsItsLeftAndRightContextOnCharacterBoundaries():Unit=runBlocking {
  val w=workspace();w.write("f","🧪"+"x".repeat(378)+"!"+"y".repeat(119)+"𠀀")
  val s=w.grep("!");assertTrue("invalid code unit in search context",valid(s));assertTrue(s.contains("!"))
  assertTrue(valid(w.codeResults("!").hits.single().snippet))
 }
 @Test fun grepRespectsTheResultBudgetWithoutBreakingUnicode():Unit=runBlocking {
  val w=workspace();w.write("f","🧪检测")
  val (s,_)=grepFile(w.resolve("f"),"f","检测",false,1,8)
  assertTrue(s.length<=8);assertTrue(valid(s))
 }
 @Test fun resultWindowReportsOmittedMatchingLines():Unit=runBlocking {
  val w=workspace();w.write("a", "line\n".repeat(5));w.write("b","line")
  val result=w.codeResults("line");assertEquals(4,result.hits.count{it.path=="a"});assertEquals(1,result.hits.count{it.path=="b"})
  assertTrue("the fifth matching row was hidden without a notice",result.limited)
  w.write("a","line\n".repeat(4));assertFalse(w.codeResults("line").limited)
 }
 @Test fun anExactLongPhoneIdDoesNotBecomeAnInvalidGlob():Unit=runBlocking {
  val w=workspace();val path="folder/".repeat(31)+"材料.txt";w.write(path,"材料记录")
  val id=DeviceRef("primary",path).key;val b=ReferenceBundle.read(w,listOf(id),library(w),false)
  assertTrue(id.length>200);assertTrue(b.phoneGrep("材料记录",id,true,5).contains("$id:1:1:"))
 }
 @Test fun literalPhoneIdTakesPriorityOverWildcards():Unit=runBlocking {
  val w=workspace();w.write("a?.txt","record A");w.write("ab.txt","record B")
  val keys=listOf("a?.txt","ab.txt").map{DeviceRef("primary",it).key}
  val b=ReferenceBundle.read(w,keys,library(w));val s=b.phoneGrep("record",keys.first(),false,5)
  assertTrue(s.contains("record A"));assertFalse(s.contains("record B"));assertTrue(b.phoneGrep("record","*.txt",false,5).contains("record B"))
 }
 @Test fun needleStraddlingDecoderBoundarySurvivesZipAndReferencePaging():Unit=runBlocking {
  val w=workspace();val text="x".repeat(8191)+"跨🧪边界\r\n"+"x".repeat(5000)+"\r\n最后一行"
  w.zip("data.zip","exp/a.txt" to text);val path="@archives/data.zip!/exp/a.txt"
  val b=ReferenceBundle.read(w,listOf(path));val prompt=b.forRequest(w,listOf(path))
  assertTrue(prompt.contains("后续内容"));assertFalse(prompt.contains("最后一行"))
  assertTrue(w.grep("跨🧪边界",path).contains("$path:1:8192:"))
  assertEquals(text,rebuild(5000,80){l,c->w.readPage(path,l,80,c,5000)})
 }
 @Test fun worksheetInlineTextExcludesPhoneticGuides():Unit=runBlocking {
  val w=workspace();w.zip("data.xlsx",
   "xl/workbook.xml" to """<workbook xmlns:r="urn:rel"><sheets><sheet name="样品" r:id="a"/></sheets></workbook>""",
   "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="a" Target="worksheets/sheet1.xml"/></Relationships>""",
   "xl/worksheets/sheet1.xml" to """<worksheet><sheetData><row r="3"><c r="B3" t="inlineStr"><is><r><t>密度</t></r><rPh sb="0" eb="2"><t>midu</t></rPh></is></c><c r="D3"><f>B3*2</f><v>7.4</v></c></row></sheetData></worksheet>""")
  val page=w.readPage("data.xlsx");assertEquals("1: 【工作表：样品】\n2: B3: 密度\tD3: =B3*2（缓存值：7.4）\n",page.text)
  assertEquals("未找到匹配文本",w.grep("midu"))
 }
 @Test fun docxParagraphTabStopsAreNotTextTabs():Unit=runBlocking {
  val w=workspace();w.zip("paper.docx","word/document.xml" to """<w:document xmlns:w="urn:word"><w:body><w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="720"/></w:tabs></w:pPr><w:r><w:t>工况</w:t><w:tab/><w:t>A</w:t></w:r></w:p></w:body></w:document>""")
  assertEquals("1: 工况\tA\n",w.readPage("paper.docx").text)
  assertEquals(1,w.codeResults("工况").hits.single().column)
 }
 @Test fun documentTailSearchContinuesWithoutGrantingAnotherTurnAccess():Unit=runBlocking {
  val w=workspace();val f="论文.docx";val rows=(1..303).joinToString(""){"<w:p><w:t>第${it}段</w:t></w:p>"}
  w.zip(f,"word/document.xml" to """<w:document xmlns:w="urn:word"><w:body>$rows</w:body></w:document>""")
  val id=DeviceRef("primary",f).key;val b=ReferenceBundle.read(w,listOf(id),library(w),false)
  assertFalse(b.forRequest(w,listOf(id)).contains("第303段"));assertTrue(b.phoneGrep("第303段",id,true,2).contains(":303:1:"))
  assertEquals("303: 第303段\n",b.phonePage(id,303,1,1).text)
  val other=ReferenceBundle.read(w,emptyList(),library(w),false)
  assertTrue(runCatching{other.phonePage(id,303,1,1)}.isFailure);assertFalse(other.phoneGrep("第303段",id,true,2).contains("第303段"))
 }
 @Test fun readonlyBudgetCountsOnlyTheToolsIncludedInTheRequest(){
  val cfg=ApiConfig("p","p","https://example.test/v1","m",Protocol.CHAT,"fixture-key")
  for(tools in listOf(Agent.tools(planMode=true),Agent.tools(subagent=true),Agent.tools(coding=true,targetMode=true))){
   val messages=listOf(Message("user","按需阅读"));val local=RequestBudget(cfg,Agent.SYSTEM,tools,true).local(messages)
   assertEquals(ContextTokens.text(Agent.SYSTEM)+ContextTokens.text(tools.toString())+256+ContextTokens.messages(messages),local)
  }
 }
 @Test fun allGeneralReadingToolsRemainAvailableInEveryReadScope(){
  for(work in listOf(true,false))for(plan in listOf(true,false))for(child in listOf(true,false)){
   val names=Agent.tools(work,true,child,true,plan).map{(it as kotlinx.serialization.json.JsonObject).obj("function").text("name")}.toSet()
   assertTrue(names.containsAll(setOf("workspace_info","list_files","read_file","search_code","grep","glob","web_open","web_search")))
   if(work)assertTrue("find_files" in names)
   if(plan||child)assertTrue(names.intersect(setOf("dispatch_subagents","update_goal_plan","propose_patch","run_command")).isEmpty())
   if(work && !plan && !child)assertTrue(names.containsAll(setOf("dispatch_subagents","propose_patch","run_command","update_goal_plan")))
  }
 }


 private class LazyZip(val bytes:ByteArray):WorkspaceSource {
  val opened=mutableListOf<String>();val listed=mutableListOf<String>()
  override fun entries(directory:String):List<WorkspaceNode>? {
   listed+=directory
   return when(directory){
    ""->listOf(WorkspaceNode("物性",true),WorkspaceNode("单独.txt",false))
    "物性"->listOf(WorkspaceNode("样品.zip",false),WorkspaceNode("非目标.zip",false))
    else->null
   }
  }
  override fun open(path:String):java.io.InputStream? {
   opened+=path
   return when(path){"物性/样品.zip","物性/非目标.zip"->bytes.inputStream();"单独.txt"->"普通文件".byteInputStream();else->null}
  }
 }
 private fun incoming():LazyZip {
  val w=workspace();w.zip("src.zip","data/测量.txt" to "起始\n测量正文\n原文尾部", "其他.txt" to "第二份")
  return LazyZip(w.resolve("src.zip").readBytes())
 }
 @Test fun traceLazyArchiveCanBeReferencedByMemberBeforeAnyListing():Unit=runBlocking {
  val source=incoming();val w=Workspace(temp.newFolder(),source);val p="@archives/物性/样品.zip!/data/测量.txt"
  val b=ReferenceBundle.read(w,listOf(p));assertTrue(b.forRequest(w,listOf(p)).contains("测量正文"))
  assertEquals("3: 原文尾部",w.readPage(p,3).text);assertEquals(listOf("物性/样品.zip"),source.opened)
  assertFalse(w.root.resolve("@archives/物性/样品.zip!/其他.txt").exists())
 }
 @Test fun traceLazyArchiveFolderExposesNamesWithoutOpeningBothZips():Unit=runBlocking {
  val source=incoming();val w=Workspace(temp.newFolder(),source)
  w.directoryListing();assertEquals(listOf(""),source.listed);assertTrue(source.opened.isEmpty())
  val names=w.directoryListing("@archives/物性").entries.map{it.path}.toSet()
  assertEquals(setOf("@archives/物性/样品.zip!","@archives/物性/非目标.zip!"),names);assertTrue(source.opened.isEmpty())
  assertTrue(w.listing("@archives/物性/样品.zip!").paths.any{it.endsWith("/data/测量.txt")})
  assertEquals(listOf("物性/样品.zip"),source.opened)
 }
 @Test fun traceFirstContentSearchIncludesZipMembersWithoutPriorPreview():Unit=runBlocking {
  val source=incoming();val w=Workspace(temp.newFolder(),source)
  val hits=w.codeResults("测量正文").hits
  assertEquals(2,hits.size);assertTrue(hits.all{it.path.startsWith("@archives/物性/") && it.line==2})
  assertEquals(1,source.opened.count{it=="物性/样品.zip"})
 }
 @Test fun traceScopedArchiveGrepOpensOnlyTheRequestedSource():Unit=runBlocking {
  val source=incoming();val w=Workspace(temp.newFolder(),source)
  val result=w.grep("测量正文","@archives/物性/样品.zip!/**/*.txt")
  assertTrue(result,result.contains("样品.zip!/data/测量.txt:2:1:"));assertEquals(listOf("物性/样品.zip"),source.opened)
 }
 @Test fun tracePlainFileSearchDoesNotOpenUnrelatedZips():Unit=runBlocking {
  val source=incoming();val w=Workspace(temp.newFolder(),source)
  assertTrue(w.grep("普通文件","单独.txt").contains("普通文件"));assertEquals(listOf("单独.txt"),source.opened)
 }
 @Test fun traceLongWorkspacePathReturnedByListingWorksInGrep():Unit=runBlocking {
  val w=workspace();val path="folder/".repeat(32)+"设备.txt";w.write(path,"原文");w.write("设备.txt","原文二")
  assertEquals("$path:1:1: 原文\n",w.grep("原文",w.list().single{it.length>200}))
  assertEquals(2,w.grep("原文","**/*.txt").lines().count{it.contains("原文")})
 }
 @Test fun traceEffortChangeInvalidatesCalibrationEvenWhenPlanToolsAreIdentical(){
  fun budget(level:String)=RequestBudget(ApiConfig("a","a","https://example.test/v1","m",Protocol.CHAT,"fixture",reasoningEffort=level),"system",Agent.tools(planMode=true),true)
  val input=listOf(Message("user","全文核对"));val first=budget("max");val used=first.measure(input)
  val source=input+Message("assistant","ok",contextSample=first.sample(used,used.localTokens+22))
  assertTrue(first.measure(source).calibrated);assertFalse(budget("ultra").measure(source).calibrated)
 }
 @Test fun traceUserTextBoundariesAreStrictlyLocalToHistory(){
  val src=Message("user","行一\n\n引用文件：\n手写的说明",turnId="turn-local-only",userTextLength=6)
  val restored=parseMessages(messagesJson(listOf(src)));assertEquals(src,restored.single())
  for(proto in Protocol.entries){
   val c=ApiConfig("p","p","https://example.test/v1","m",proto,"fixture")
   val wire=ApiClient.payload(c,restored,"system",Agent.tools()).toString()
   assertFalse(wire.contains("user_text_length"));assertFalse(wire.contains("turn-local-only"))
  }
 }

 private fun namesOf(zip:ByteArray)=java.util.zip.ZipInputStream(zip.inputStream()).use{z->
  buildList{while(true){val entry=z.nextEntry?:break;add(entry.name)}}
 }
 @Test fun round2ColdAndWarmSearchAndListingStayInTheSameOrder():Unit=runBlocking {
  val source=incoming();val w=Workspace(temp.newFolder(),source)
  val plain=w.listing().paths;assertTrue(source.opened.isEmpty())
  val cold=w.contentListing().paths;val hits=w.codeResults("测量正文")
  assertEquals(7,cold.size);assertEquals(cold.distinct(),cold);assertEquals(2,hits.hits.size)
  assertFalse(w.root.resolve("@archives").exists());w.readPage(hits.hits.first().path)
  val warm=Workspace(w.root,source);assertEquals(cold,warm.contentListing().paths);assertEquals(hits,warm.codeResults("测量正文"))
  assertEquals(plain,warm.listing().paths)
 }
 @Test fun round2PartlyCachedArchiveGlobDoesNotSkipOrRepeatAPage():Unit=runBlocking {
  val source=incoming();val w=Workspace(temp.newFolder(),source)
  w.readPage("@archives/物性/非目标.zip!/其他.txt")
  val expected=listOf("样品","非目标").flatMap{zip->listOf("data/测量.txt","其他.txt").map{"@archives/物性/$zip.zip!/$it"}}
  for(byPath in listOf(false,true)){
   val saved=mutableListOf<String>()
   repeat(expected.size){offset->
    val reopened=Workspace(w.root,source)
    val page=if(byPath)reopened.listing("@archives",1,offset) else reopened.listing(pattern="@archives/**/*.txt",maxResults=1,offset=offset)
    assertEquals(0,page.traversal.issueCount);assertEquals(1,page.paths.size);saved+=page.paths
    assertEquals(offset+1<expected.size,page.hasMore)
   }
   assertEquals(expected,saved)
  }
  assertEquals(2,source.opened.size)
 }
 @Test fun round2ScopedLookupSkipsAnUnrelatedUnreadableArchive():Unit=runBlocking {
  val source=incoming();val w=Workspace(temp.newFolder(),source)
  w.root.resolve("broken.zip").writeText("not an archive")
  val member="@archives/物性/样品.zip!/data/测量.txt"
  assertEquals(listOf(member),w.glob(member));assertEquals("$member:2:1: 测量正文\n",w.grep("测量正文",member))
  assertEquals(listOf("单独.txt"),w.glob("单独.txt"));assertEquals(listOf("物性/样品.zip"),source.opened)
 }
 @Test fun round2CandidateIncludesRealFilesExactlyOnceEvenAfterPreview():Unit=runBlocking {
  val source=incoming();val w=Workspace(temp.newFolder(),source)
  val files=listOf("单独.txt","物性/样品.zip","物性/非目标.zip")
  val before=CandidateArchive.create(w,emptyList());assertEquals(files,namesOf(before.zip))
  w.readPage("@archives/物性/样品.zip!/data/测量.txt")
  val after=CandidateArchive.create(Workspace(w.root,source),emptyList());assertEquals(files,namesOf(after.zip))
  assertArrayEquals(before.zip,after.zip)
 }
 @Test fun round2PackingRetainsPrivateEditsAndRealFilesNamedArchives():Unit=runBlocking {
  val w=workspace();w.zip("articles.ZIP","raw.txt" to "原始", "visible.txt" to "需更新", "unused.txt" to "无需复制")
  val member="@archives/articles.ZIP!/raw.txt";val other="@archives/articles.ZIP!/visible.txt"
  w.write("@archives/notes.txt","真实文件");w.write(member,"私有修改");val patch=Patches.propose(w,other,"需更新","已更新")
  val snapshot=CandidateArchive.create(w,listOf(patch))
  assertEquals(setOf("articles.ZIP","@archives/notes.txt",member,other),namesOf(snapshot.zip).toSet())
  java.util.zip.ZipInputStream(snapshot.zip.inputStream()).use{zip->while(true){val name=zip.nextEntry?.name?:break
   if(name==member || name==other)assertEquals(if(name==member)"私有修改" else "已更新",zip.readBytes().toString(Charsets.UTF_8))
  }}
 }
 @Test fun round2AClosedOrNonZipFileCanStillBeCopiedVerbatim():Unit=runBlocking {
  val w=workspace();w.write("未完成.zip","按原样导出");w.write("index.txt","记录")
  assertEquals(listOf("index.txt","未完成.zip"),namesOf(CandidateArchive.create(w,emptyList()).zip))
 }
}
