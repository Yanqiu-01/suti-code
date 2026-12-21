package dev.andcode.workbench

internal data class WorkbenchCommand(
 val name:String,
 val title:String
)

internal data class WorkbenchCommandInput(val command:WorkbenchCommand,val argument:String)

internal object WorkbenchCommands {
 val all=listOf(
  WorkbenchCommand("/compact","压缩上下文"),
  WorkbenchCommand("/context","查看上下文"),
  WorkbenchCommand("/goal","目标模式"),
  WorkbenchCommand("/rewind","回退会话"),
  WorkbenchCommand("/fork","分叉会话"),
  WorkbenchCommand("/new","新建会话"),
  WorkbenchCommand("/export","导出项目"),
  WorkbenchCommand("/help","命令列表")
 )

 fun matching(input:String):List<WorkbenchCommand>{
  val token=input.trimStart().takeWhile{!it.isWhitespace()}.lowercase()
  return if(token=="/")all else all.filter{it.name.startsWith(token)}
 }

 fun parse(input:String):WorkbenchCommandInput? {
  val clean=input.trim()
  if(!clean.startsWith('/'))return null
  val token=clean.takeWhile{!it.isWhitespace()}.lowercase()
  val command=all.firstOrNull{it.name==token}?:return null
  val argument=clean.substring(token.length).trim()
  return WorkbenchCommandInput(command,argument)
 }
}
