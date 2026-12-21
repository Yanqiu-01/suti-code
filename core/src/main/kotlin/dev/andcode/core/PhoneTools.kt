package dev.andcode.core

import kotlinx.serialization.json.*

/** The host supplies only the capabilities selected for this run. Images never enter Room. */
data class PhoneAccess(val screen:Boolean=false,val screenshots:Boolean=false,val curl:Boolean=false){
 val any get()=screen || curl
 init {require(!screenshots || screen)}
}
class PhoneResult(val summary:String,val text:String=summary,val jpegBase64:String?=null)
interface PhoneTools {
 fun forWorker(signal:TaskStopSignal):PhoneTools=this
 val access:PhoneAccess
 suspend fun phone(args:JsonObject):PhoneResult
 suspend fun curl(request:BackgroundCurl):String
}
internal object PhoneSchema {
 private fun field(type:String,meaning:String)=buildJsonObject {put("type",type);put("description",meaning)}
 private fun choices(vararg values:String)=buildJsonObject{put("type","string");put("enum",JsonArray(values.map(::JsonPrimitive)))}
 fun screen(images:Boolean)=buildJsonObject {
  val actions=listOf("list_apps","open_app","observe","tap","long_press","swipe","scroll","type","press","wait")+if(images)listOf("screenshot") else emptyList()
  put("action",choices(*actions.toTypedArray()))
  put("app",field("string","Launcher app label or package, or filter for list_apps"))
  put("element",field("integer","Index from most recent observation. Prefer over x/y. Omit for focused text input."))
  for(k in listOf("x","y","to_x","to_y")) put(k,field("integer","Normalized screen coordinate 0..1000; to_x/to_y end a swipe"))
  put("direction",choices("up","down","left","right"));put("key",choices("back","home","recents","notifications","quick_settings","enter"))
  put("text",field("string","Replacement text for type"));put("submit",field("boolean","Use the editor action after typing (Android 11+)"))
  put("seconds",field("number","Time to wait for UI loading"));put("duration_ms",field("integer","Swipe or long press duration"))
  put("offset",field("integer","Continue observe or list_apps from next_offset"))
 }
 val curl=buildJsonObject {
  put("url",field("string","Absolute HTTP(S) URL including query, no credentials"))
  put("method",choices("GET","HEAD","POST","PUT","PATCH","DELETE","OPTIONS"))
  put("headers",buildJsonObject{put("type","array");put("items",field("string","Header: value"));put("description","Optional HTTP headers e.g. Content-Type: application/json")})
  put("body",field("string","Literal request body, no shell or file expansion; defaults to POST when supplied"))
  put("timeout_seconds",field("integer","Request timeout in seconds, default 60"))
 }
 const val screenDescription="Operate the user's Android screen for the requested task. Start with open_app or press home to leave AndCode. Actions return updated elements; reuse element indices from the latest observation. Coordinates use a 0..1000 grid. Hand off to the user for login, payment, or permission dialogs, and confirm before irreversible actions such as sending, deleting, or publishing."
 const val curlDescription="Make a user-requested HTTP API call on the phone in the background without switching apps. Provide a direct HTTP(S) endpoint, headers, and literal request body, and check the HTTP status code in the response."
}
