package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import dev.andcode.core.GoalStep
import dev.andcode.core.GoalPlan
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler

internal object TargetMode {
 const val SYSTEM_POLICY="""[AndCode target mode]
Drive the conversation toward the user's stated outcome across turns. On the first reply, create concise, verifiable milestones with update_goal_plan and start the first useful step. Call update_goal_plan whenever milestone progress changes. Keep completed checks stable, update progress as work is verified, and identify the next concrete action. Run relevant tests or checks before marking implementation work complete; distinguish verified results from work that still needs access, user input, or an external device. Keep the plan focused and ask one clear question when a genuine blocker prevents safe progress.
[/AndCode target mode]"""
 private const val PLAN_CONTEXT="""[AndCode target mode]
Use the saved target and milestones as background for this read-only planning turn. Propose the next steps without executing them or updating milestones.
[/AndCode target mode]"""
 fun system(goal:String,steps:List<GoalStep> = emptyList(),planMode:Boolean=false):String {
  if(goal.isBlank())return ""
  val policy=if(planMode)PLAN_CONTEXT else SYSTEM_POLICY
  return "$policy\nUser's target:\n${goal.trim()}"
 }
 fun turnPrompt(goal:String,steps:List<GoalStep>,userMessage:String,planMode:Boolean=false):String {
  if(goal.isBlank())return userMessage
  val note=if(planMode)"本轮仅围绕已有目标制定计划。" else "当前已开启目标模式；请把本轮消息纳入同一目标并持续推进。"
  // Repeat the user's goal and current progress, not the host's system policy.
  val progress=if(steps.isEmpty())"" else "\n当前步骤：${GoalPlan.json(steps)}"
  return "[AndCode target mode]\n$note\n${goal.trim()}$progress\n[/AndCode target mode]\n[用户本轮消息]\n$userMessage"
 }
 fun validate(value:String):String{
  val clean=value.trim()
  require(clean.none{it=='\u0000'}){"目标不能包含 NUL 字符"}
  return clean
 }
}

@Composable internal fun TargetModePane(goal:String,locked:Boolean,onSave:(String)->Unit,onClear:()->Unit,onDismiss:()->Unit){
 var value by remember(goal){mutableStateOf(goal)}
 val clean=runCatching{TargetMode.validate(value)}.getOrElse{""}
 BackHandler(onBack=onDismiss)
 Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime),contentAlignment=Alignment.TopCenter){
  Surface(Modifier.widthIn(max=640.dp).fillMaxWidth().padding(14.dp).testTag("target-mode-dialog"),shape=MaterialTheme.shapes.extraLarge,color=MaterialTheme.colorScheme.surface){
   Column(Modifier.padding(22.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
    Text("目标模式",style=MaterialTheme.typography.headlineSmall)
    Text("写下希望最终完成的结果。AndCode 会列出可验证的步骤、持续更新进度，并在完成前检查结果。",style=MaterialTheme.typography.bodyMedium)
    OutlinedTextField(value=value,onValueChange={value=it},enabled=!locked,label={Text("要完成的结果")},placeholder={Text("例如：把登录流程改为读取环境变量，并补齐失败场景测试")},modifier=Modifier.fillMaxWidth().height(144.dp).testTag("target-goal-input"))
    if(locked)Text("任务运行期间目标保持不变；结束后可以调整。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
     if(goal.isNotBlank())TextButton(onClick={onClear();onDismiss()},enabled=!locked,modifier=Modifier.testTag("target-clear")){Text("关闭目标")}
     Spacer(Modifier.weight(1f))
     TextButton(onClick=onDismiss){Text("取消")}
     Button(onClick={onSave(clean);onDismiss()},enabled=!locked&&clean.isNotBlank(),modifier=Modifier.testTag("target-save")){Text(if(goal.isBlank())"开始推进" else "保存")}
    }
   }
  }
 }
}
