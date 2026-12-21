package dev.andcode.core

/** App-owned rules and the host-selected scope stay present; user configuration belongs in the system field only. */
object SystemInstructions {
 const val MAX_CHARS=16_000
 fun validate(value:String):String {require(value.length<=MAX_CHARS){"系统提示词最多 $MAX_CHARS 字符"};require('\u0000' !in value){"系统提示词包含无效字符"};return value.trim()}
 fun compose(builtIn:String,custom:String):String {
  val text=validate(custom)
  return if(text.isEmpty()) builtIn
  else "$builtIn\n\nUser-configured instructions (apply user style and workflow preferences here; host workspace scope, tools, mode, and approval rules remain authoritative):\n$text"
 }
}
