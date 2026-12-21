package dev.andcode.core

import kotlinx.serialization.json.*

data class GoalStep(val title:String,val status:String="pending",val evidence:String="")

/** A small, persisted plan; completion requires concrete evidence rather than a bare boolean. */
object GoalPlan {
 val statuses=setOf("pending","in_progress","completed","blocked")
 fun read(value:JsonArray):List<GoalStep> {
  require(value.isNotEmpty()){"目标计划不能为空"}
  val steps=value.map{item->
   val row=item as? JsonObject?:error("计划步骤须为对象")
   require(row.keys.all{it in setOf("title","status","evidence")}){"计划步骤包含未知字段"}
   fun string(key:String):String{val field=row[key] as? JsonPrimitive;require(field?.isString==true){"$key 须为字符串"};return field.content}
   val title=string("title").trim()
   val status=string("status")
   val evidence=string("evidence").trim()
   require(title.isNotEmpty()&&'\u0000' !in title){"计划名称不能为空或含 NUL"}
   require(status in statuses){"未知计划状态"}
   require('\u0000' !in evidence){"步骤证据不能含 NUL"}
   require(status!="completed"||evidence.isNotBlank()){"完成步骤必须给出验证证据"}
   GoalStep(title,status,evidence)
  }
  require(steps.map{it.title}.distinct().size==steps.size){"计划步骤名称不能重复"}
  return steps
 }
 fun json(steps:List<GoalStep>):JsonArray=buildJsonArray{steps.forEach{step->add(buildJsonObject{put("title",step.title);put("status",step.status);put("evidence",step.evidence)})}}
 fun decode(value:String):List<GoalStep> = runCatching{if(value.isBlank())emptyList() else read(Json.parseToJsonElement(value).jsonArray)}.getOrDefault(emptyList())
}
