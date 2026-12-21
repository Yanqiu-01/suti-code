package dev.andcode.core

/** 1-based file positions. A hunk header never identifies a file line. */
data class DiffRow(val sign:Char,val text:String,val oldLine:Int?=null,val newLine:Int?=null,val noEol:Boolean=false)
class NumberedDiff(val rows:List<DiffRow>,val added:Int,val removed:Int,val coarse:Boolean=false)

private class Lines(val source:String){
 // Keep offsets rather than splitting multi-megabyte snapshots into individual Strings.
 private val starts=IntArray(source.count{it=='\n'} + (if(source.isEmpty() || source.endsWith('\n'))0 else 1) + 1)
 val size get()=starts.lastIndex
 init {
  var at=1
  for(i in source.indices)if(source[i]=='\n')starts[at++]=i+1
  starts[size]=source.length
 }
 fun equal(i:Int,other:Lines,j:Int):Boolean {
  val len=starts[i+1]-starts[i]
  return len==other.starts[j+1]-other.starts[j] && source.regionMatches(starts[i],other.source,other.starts[j],len)
 }
 fun row(sign:Char,old:Int?,new:Int?):DiffRow {
  val i=(new?:requireNotNull(old))-1
  val end=starts[i+1];val noEol=source[end-1]!='\n'
  return DiffRow(sign,source.substring(starts[i],if(noEol)end else end-1),old,new,noEol)
 }
}

private fun header(old:Int,n:Int,new:Int,m:Int)=DiffRow('@',"@@ -${if(n==0)old-1 else old},$n +${if(m==0)new-1 else new},$m @@")

/** Clip common edges before LCS. For large replacements render the changed block lazily. */
fun numberedDiff(before:String?,after:String):NumberedDiff {
 val original=before.orEmpty()
 if(original==after)return NumberedDiff(listOf(DiffRow('@',if(before==null)"新建空文件" else "无改动")),0,0)
 val a=Lines(original);val b=Lines(after)
 var head=0;var tail=0
 val limit=minOf(a.size,b.size)
 while(head<limit && a.equal(head,b,head))head++
 while(tail<limit-head && a.equal(a.size-tail-1,b,b.size-tail-1))tail++
 val n=a.size-head-tail;val m=b.size-head-tail
 val left=minOf(3,head);val right=minOf(3,tail)
 val coarse=(n+1L)*(m+1L)>1_000_000L || maxOf(n,m)>10000
 if(coarse || n==0 || m==0){
  val rows=object:AbstractList<DiffRow>() {
   override val size=1+left+n+m+right
   override fun get(index:Int):DiffRow {
    if(index !in indices)throw IndexOutOfBoundsException()
    if(index==0)return header(head+1-left,left+n+right,head+1-left,left+m+right)
    val k=index-left-1
    return when {
     k<0 -> b.row(' ',head+k+1,head+k+1)
     k<n -> a.row('-',head+k+1,null)
     k<n+m -> b.row('+',null,head+k-n+1)
     else -> b.row(' ',head+k-m+1,head+k-n+1)
    }
   }
  }
  return NumberedDiff(rows,m,n,coarse && n>0 && m>0)
 }
 val dp=Array(n+1){IntArray(m+1)}
 for(i in n-1 downTo 0)for(j in m-1 downTo 0)
  dp[i][j]=if(a.equal(head+i,b,head+j))dp[i+1][j+1]+1 else maxOf(dp[i+1][j],dp[i][j+1])
 val ops=StringBuilder().append(" ".repeat(left));var i=0;var j=0
 while(i<n || j<m){
  if(i<n && j<m && a.equal(head+i,b,head+j)){ops.append(' ');i++;j++}
  else if(i<n && (j==m || dp[i+1][j]>=dp[i][j+1])){ops.append('-');i++}
  else {ops.append('+');j++}
 }
 ops.append(" ".repeat(right))
 val keep=BooleanArray(ops.length)
 for(at in ops.indices)if(ops[at]!=' ')for(k in maxOf(0,at-3)..minOf(ops.lastIndex,at+3))keep[k]=true
 val result=mutableListOf<DiffRow>();var old=head-left+1;var new=old
 var at=0
 while(at<ops.length){
  if(!keep[at]){old++;new++;at++;continue}
  val start=result.size;val from=old;val to=new
  result+=DiffRow('@',"")
  while(at<ops.length && keep[at])result+=when(ops[at++]){
   '-' -> a.row('-',old++,null)
   '+' -> b.row('+',null,new++)
   else -> b.row(' ',old++,new++)
  }
  result[start]=header(from,old-from,to,new-to)
 }
 return NumberedDiff(result,m-dp[0][0],n-dp[0][0])
}
