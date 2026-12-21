package dev.andcode.workbench

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkbenchCommandsTest {
 @Test fun slashSuggestionsFilterByCommandName(){
  assertEquals(listOf("/compact"),WorkbenchCommands.matching("/comp").map{it.name})
  assertEquals(listOf("/goal"),WorkbenchCommands.matching("/goal").map{it.name})
  assertEquals(WorkbenchCommands.all.map{it.name},WorkbenchCommands.matching("/" ).map{it.name})
 }

 @Test fun commandNamesStayShortAndHaveNoDescriptionField(){
  assertEquals(listOf("压缩上下文","查看上下文","目标模式","回退会话","分叉会话","新建会话","导出项目","命令列表"),WorkbenchCommands.all.map{it.title})
  assertTrue(WorkbenchCommand::class.java.declaredFields.none{it.name=="description"})
 }

 @Test fun commandArgumentsStaySeparateFromTheCommand(){
  val parsed=WorkbenchCommands.parse("  /goal  为同步接口补充重试与测试  ")!!
  assertEquals("/goal",parsed.command.name)
  assertEquals("为同步接口补充重试与测试",parsed.argument)
 }

 @Test fun commandsContainWorkActionsAndExcludeConfigurationAndNavigation(){
  assertEquals(listOf("/compact","/context","/goal","/rewind","/fork","/new","/export","/help"),WorkbenchCommands.all.map{it.name})
  for(configEntry in listOf("/prompt","/settings","/files","/changes","/browse","/history")){
   assertNull(WorkbenchCommands.parse(configEntry))
   assertTrue(WorkbenchCommands.matching(configEntry).isEmpty())
  }
 }
 @Test fun unknownSlashCommandsAreNotParsedAsValidActions(){
  assertNull(WorkbenchCommands.parse("/unknown"))
  assertNull(WorkbenchCommands.parse("请修复这个文件"))
  assertTrue(WorkbenchCommands.all.any{it.name=="/rewind"})
  assertTrue(WorkbenchCommands.all.any{it.name=="/fork"})
 }
}
