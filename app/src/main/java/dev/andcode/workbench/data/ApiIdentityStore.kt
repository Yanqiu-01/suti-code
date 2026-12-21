package dev.andcode.workbench.data

import android.content.Context
import dev.andcode.core.ApiIdentity

/** Empty override means follow the current default, including for imported connections. */
internal class ApiIdentityStore(context:Context) {
 private val prefs=context.getSharedPreferences("api_user_agent",Context.MODE_PRIVATE)
 private fun key(id:String?)=if(id==null)"default" else "connection.$id"
 fun load(id:String?):ApiIdentity? {
  val raw=prefs.getString(key(id),null)?:return null
  return when(raw){
   "CLAUDE"->ApiIdentity.CLAUDE
   "CODEX"->ApiIdentity.CODEX
   else->raw.takeIf{it.startsWith("CUSTOM:")}?.removePrefix("CUSTOM:")?.takeIf(ApiIdentity::validCustom)?.let{ApiIdentity(ApiIdentity.Kind.CUSTOM,it)}
  }
 }
 fun resolve(id:String?)=load(id)?:load(null)?:ApiIdentity.CLAUDE
 fun save(id:String?,value:ApiIdentity?){
  val stored=value?.let{if(it.kind==ApiIdentity.Kind.CUSTOM)"CUSTOM:${it.userAgent}" else it.kind.name}
  prefs.edit().putString(key(id),stored).apply()
 }
}
