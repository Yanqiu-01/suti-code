package dev.andcode.core

import java.util.Locale
import java.util.PriorityQueue
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** The same ordering drives the project tree search, reference picker and phone search. */
data class FileHit(val path:String,val directory:Boolean=false,val match:Int=0,val affinity:Int=0,val importance:Int=0,val project:Boolean=false,val current:Boolean=false){
 internal val folded=path.lowercase(Locale.ROOT)
 internal val depth=path.count{it=='/'}
 val name get()=path.substringAfterLast('/')
 val parent get()=path.substringBeforeLast('/',"")
 val reason get()=when{current->"当前文件";directory&&project->"项目目录";match>=90->"精确匹配";affinity>=2->"同目录";match==20->"目录匹配";else->""}
}
object FileRelevance {
 val markers=setOf("settings.gradle","settings.gradle.kts","gradlew","package.json","cargo.toml","pyproject.toml","go.mod","pom.xml","cmakelists.txt","pubspec.yaml",".git")
 private val sourceDirs=setOf("src","main","kotlin","java","lib","include","crates","sources","app","packages","components")
 private val noise=setOf("cache",".cache","tmp","temp","backup","backups","dist","out","coverage",".trash",".thumbnails","__pycache__",".next","vendor","target","logs","node_modules","build")
 private val sources=setOf("kt","kts","java","c","h","cc","cpp","hpp","py","rs","go","sh","ts","tsx","js","jsx","vue","swift","m","cs","dart","lua","rb","php","html","css","sql","xml","toml","yaml","yml","gradle")
 private val downloads=setOf("download","downloads","dcim","pictures","screenshots","movies","music")
 val best:Comparator<FileHit> = compareByDescending<FileHit>{it.match}.thenByDescending{it.current}.thenByDescending{it.affinity}.thenByDescending{it.importance}.thenBy{it.depth}.thenBy{it.folded}.thenBy{it.path}
 val browse:Comparator<FileHit> = compareByDescending<FileHit>{it.directory}.then(best)
 fun isMarker(name:String)=name.lowercase(Locale.ROOT) in markers
 class Query(raw:String,open:String="") {
  private val q=raw.trim().replace('\\','/').lowercase(Locale.ROOT).removePrefix("./")
  private val words=q.split(Regex("\\s+")).filter{it.isNotEmpty()}
  private val openPath=open
  private val openDir=open.substringBeforeLast('/',"")
  fun hit(path:String,directory:Boolean=false,inProject:Boolean=false,projectRoot:Boolean=false):FileHit? {
   val p=path.lowercase(Locale.ROOT);val parts=p.split('/');val n=parts.last();val stem=n.substringBeforeLast('.',n)
   val match=when {
    q.isEmpty()->0
    '/' in q && p==q->110
    '/' in q && p.endsWith("/$q")->105
    n==q->100
    stem==q->95
    n.startsWith(q)->80
    n.contains(q) && (n.indexOf(q).let{it>0 && !n[it-1].isLetterOrDigit()})->75
    n.contains(q)->70
    '/' in q && p.contains(q)->62
    words.size>1 && words.all(n::contains)->60
    words.size>1 && words.all(p::contains)->45
    p.contains(q)->20
    else->return null
   }
   val dirs=parts.dropLast(1);val openFile=path==openPath && openPath.isNotEmpty()
   val parent=path.substringBeforeLast('/',"")
   val affinity=when {openPath.isEmpty()->0;parent==openDir->2;openDir.isNotEmpty() && parent.startsWith("$openDir/")->1;else->0}
   val noisy=parts.any{it in noise || it.startsWith(".trashed-")} || n.endsWith(".bak") || n.endsWith(".tmp") || n.endsWith("~")
   val importance=(if(noisy)-130 else 0)+(if(inProject)45 else 0)+(if(projectRoot)60 else 0)+(if(n in markers)40 else 0)+(if((dirs.any{it in sourceDirs} || (directory && n in sourceDirs)))32 else 0)+(if(n.substringAfterLast('.',"") in sources)18 else 0)+(if(n=="readme.md")12 else 0)-(if(dirs.any{it in downloads})12 else 0)
   return FileHit(path,directory,match,affinity,importance,projectRoot,openFile)
  }
 }
 suspend fun project(paths:List<String>,query:String,open:String=""):List<FileHit> {
  val matcher=Query(query,open);val hits=ArrayList<FileHit>();paths.forEachIndexed{i,p->if(i%128==0)coroutineContext.ensureActive();matcher.hit(p)?.let(hits::add)};return hits.sortedWith(best)
 }
}
/** Keep the best matches over the entire scanned scope, never just the first N from traversal. */
internal class BestHits(private val limit:Int,private val order:Comparator<FileHit>){
 private val heap=PriorityQueue(limit,order.reversed());var count=0;private set
 fun add(hit:FileHit){count++;if(heap.size<limit)heap.add(hit) else if(order.compare(hit,heap.peek())<0){heap.poll();heap.add(hit)}}
 fun results()=heap.sortedWith(order)
}
