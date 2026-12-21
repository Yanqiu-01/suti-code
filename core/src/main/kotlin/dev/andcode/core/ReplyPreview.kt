package dev.andcode.core

/** Keep network parsing lossless while bounding cumulative-string copies sent to a live UI. */
internal class ReplyPreview(private val clock:()->Long=System::nanoTime,private val intervalNanos:Long=24_000_000L) {
 private val text=StringBuilder();private var last:Long?=null
 @Synchronized fun append(delta:String):String? {
  text.append(delta)
  if(delta.isEmpty())return null
  val now=clock();val old=last
  if(old!=null&&now-old<intervalNanos)return null
  last=now;return text.toString()
 }
 @Synchronized fun snapshot()=text.toString()
}
