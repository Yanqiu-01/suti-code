package dev.andcode.workbench

import dev.andcode.core.ImageReference
import kotlinx.serialization.json.*

/** A sidecar event is written with its user message or finished command. Its title points to that event's ID. */
internal data class EventMedia(val keys:List<String>,val automaticPrompt:Boolean=false,val paths:List<String> = emptyList()){
 init{require(keys.isNotEmpty() && keys.all(ImageReference::isStored) && (paths.isEmpty() || paths.size==keys.size))}
 fun encode()=buildJsonObject{
  put("media",JsonArray(keys.map(::JsonPrimitive)));put("automatic",automaticPrompt)
  if(paths.isNotEmpty())put("paths",JsonArray(paths.map(::JsonPrimitive)))
 }.toString()
 companion object {
  const val KIND="message_media"
  fun decode(raw:String)=runCatching{
   val obj=Json.parseToJsonElement(raw).jsonObject
   EventMedia(obj.getValue("media").jsonArray.map{it.jsonPrimitive.content},obj["automatic"]?.jsonPrimitive?.booleanOrNull==true, obj["paths"]?.jsonArray.orEmpty().map{it.jsonPrimitive.content})
  }.getOrNull()
 }
}
