package dev.andcode.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import kotlin.coroutines.coroutineContext

data class CodeHit(val path:String,val line:Int,val column:Int,val snippet:String)
data class CodeResults(val query:String,val hits:List<CodeHit>,val skipped:Int,val limited:Boolean,val partial:Boolean)
/** The UI shows up to four hits per file; a generated log cannot consume the whole result page. */
suspend fun Workspace.codeResults(query:String,open:String="",limit:Int=80,directory:String="."):CodeResults {
 require(query.length in 1..200 && '\n' !in query && '\r' !in query){"请输入 1–200 个单行字符"};require(limit in 1..150)
 val list=contentListing(directory=directory);list.traversal.requireReadable()
 val hits=mutableListOf<CodeHit>();var skipped=0;var limited=false
 for(hit in FileRelevance.project(list.paths,"",open)){coroutineContext.ensureActive();val cap=minOf(4,limit-hits.size);val batch=mutableListOf<CodeHit>()
  try {
   // Probe one extra matching line so exactly four rows are not marked as truncated.
   grepPath(hit.path,query,false,cap+1,Int.MAX_VALUE){batch+=it}
   if(batch.size>cap)limited=true
   hits+=batch.take(cap)
  }catch(e:CancellationException){throw e}catch(_:Exception){skipped++}
  if(hits.size>=limit){limited=true;break}
 }
 return CodeResults(query,hits,skipped,limited,list.hasMore||list.traversal.issueCount>0)
}
suspend fun Workspace.findFiles(query:String,offset:Int,limit:Int):String {
 require(query.isNotBlank() && offset>=0 && limit>0){"请输入文件名或路径及有效分页参数"}
 val list=listing(maxResults=50000,maxPathChars=Int.MAX_VALUE);list.traversal.requireReadable();val sorted=FileRelevance.project(list.paths,query);val page=mutableListOf<String>();var used=0
 for(hit in sorted.drop(offset).take(limit)){val cost=JsonPrimitive(hit.path).toString().length;if(page.isNotEmpty()&&used+cost>8000)break;page+=hit.path;used+=cost}
 return buildJsonObject{put("status",when{!list.traversal.complete->"PARTIAL";sorted.isEmpty()->"NO_MATCH";else->"READY"});put("paths",JsonArray(page.map(::JsonPrimitive)));put("matched_count",sorted.size);put("has_more",offset.toLong()+page.size<sorted.size);if(offset.toLong()+page.size<sorted.size)put("next_offset",offset+page.size);put("scan",list.traversal.json())}.toString()
}
