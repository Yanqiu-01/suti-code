package dev.andcode.workbench

/** A bounded inspection preview; preparing an environment retains its original diagnostic log. */
internal fun environmentLogPreview(log:String):String {
 val tail=log.lineSequence().toList().takeLast(120).joinToString("\n")
 var start=(tail.length-6000).coerceAtLeast(0)
 if(start>0 && tail[start].isLowSurrogate() && tail[start-1].isHighSurrogate())start++
 return tail.substring(start)
}
