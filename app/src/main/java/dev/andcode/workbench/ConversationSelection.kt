package dev.andcode.workbench

import dev.andcode.workbench.data.Rows

/** Immediately forget deleted UI data; unrelated readers, editors and any running stream keep their state. */
internal fun WorkbenchUi.withoutConversation(removed:Rows.Task,successor:String):WorkbenchUi {
 val updated=copy(tasks=tasks.filterNot{it.id==removed.id},recentTasks=recentTasks.filterNot{it.id==removed.id})
 if(project?.id!=removed.projectId || task?.id!=removed.id)return updated
 return updated.copy(task=updated.tasks.find{it.id==successor},events=emptyList(),turnDurations=emptyMap(),draft="",references=emptyList(),targetGoal="",goalPlan=emptyList(),
  usageTokens=null,savedBudget=null,historyTokens=null,contextTokensExact=false,planMode=false,freshConversation=successor.isEmpty(),projectLoading=true)
}
