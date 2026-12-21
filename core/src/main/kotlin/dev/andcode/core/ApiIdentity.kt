package dev.andcode.core

/** A request uses exactly one header set. The Codex window identifies this app process. */
data class ApiIdentity(val kind:Kind,val custom:String="") {
 enum class Kind(val title:String){ CLAUDE("Claude CLI 2.1.346"),CODEX("Codex CLI RS 0.171.0"),CUSTOM("自定义 UA") }
 init {
  if(kind==Kind.CUSTOM)require(validCustom(custom)){"请填写单行、可打印的 ASCII User-Agent"}
  else require(custom.isEmpty())
 }
 val userAgent:String get()=when(kind){
  Kind.CLAUDE->ApiClient.CLIENT_USER_AGENT
  Kind.CODEX->"codex_cli_rs/$CODEX_VERSION (Ubuntu 22.4.0; x86_64) xterm-256color"
  Kind.CUSTOM->custom.trim(' ')
 }
 fun headers():Map<String,String> = buildMap {
  put("User-Agent",userAgent)
  when(kind){
   Kind.CLAUDE->{
    put("x-app",ApiClient.CLIENT_APP)
    put("anthropic-version",ApiClient.ANTHROPIC_VERSION)
    put("x-stainless-package-version",ApiClient.STAINLESS_PACKAGE_VERSION)
    put("x-stainless-runtime-version",ApiClient.STAINLESS_RUNTIME_VERSION)
   }
   Kind.CODEX->{
    put("originator","codex_cli_rs")
    put("version",CODEX_VERSION)
    put("x-codex-window-id",windowId)
   }
   Kind.CUSTOM->Unit
  }
 }
 companion object {
  const val CODEX_VERSION="0.171.0"
  val CLAUDE=ApiIdentity(Kind.CLAUDE)
  val CODEX=ApiIdentity(Kind.CODEX)
  private val windowId by lazy{newId()}
  fun validCustom(value:String)=value.isNotBlank() && value.all{it.code in 32..126}
 }
}
