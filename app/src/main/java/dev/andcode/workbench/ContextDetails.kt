package dev.andcode.workbench

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Anchored to the same indicator for both tap and /context. Menu handles IME bounds and back. */
@Composable internal fun ContextDetails(s:WorkbenchUi,onClose:()->Unit,onCompact:()->Unit){
 val task=s.task
 val policy=s.contextPolicy
 val meter=s.contextMeter()
 val c=MaterialTheme.colorScheme
 var selected by remember(task?.id){mutableIntStateOf(-1)}
 var details by remember(task?.id){mutableStateOf(false)}
 val system = s.projectSystem
 val history = task?.history.orEmpty()
 val overhead = s.contextOverhead
 val parts by key(task?.id, history, system, overhead) {
  produceState<List<ContextPart>?>(null) {
   value = withContext(Dispatchers.Default) {
    try { contextParts(history, system, overhead) }
    catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (_: Exception) { emptyList() }
   }
  }
 }
 val data=parts.orEmpty()+listOfNotNull(s.pendingEstimate?.let{ContextPart("待发送",it.first,4)})
 val focus=data.firstOrNull{it.index==selected}
 val colors=listOf(c.primary,c.secondary,c.tertiary,if(c.surface.luminance()>.5f)Color(0xFF258679) else Color(0xFF7DD5C5),if(c.surface.luminance()>.5f)Color(0xFF916000) else Color(0xFFFFCA73))
 DropdownMenu(expanded=true,onDismissRequest=onClose,modifier=Modifier.width(306.dp).testTag("context-details"),shape=RoundedCornerShape(22.dp),containerColor=c.surface,shadowElevation=7.dp){
  Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=4.dp)){
   Text("上下文",style=MaterialTheme.typography.titleMedium)
   val sessionOutput=remember(s.events,task?.id){computeSessionOutputTokens(s.events,task?.id)}
   Row(Modifier.fillMaxWidth().padding(top=3.dp,bottom=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
    Text(meter.percent,style=MaterialTheme.typography.headlineMedium,color=if(meter.used>=policy.requestLimit)c.error else c.primary,modifier=Modifier.testTag("context-percent"))
    Column(Modifier.weight(1f)){
     Text("${shortTokens(meter.used)} / ${shortTokens(meter.capacity)} tokens",style=MaterialTheme.typography.labelLarge)
     Text(if(meter.used>meter.capacity)"超出 ${shortTokens(meter.used-meter.capacity)}" else "剩余 ${shortTokens(meter.remaining)}",style=MaterialTheme.typography.labelSmall,color=c.onSurfaceVariant)
     if(sessionOutput.hasAny)Text("本会话累计输出 ${usageLabel(sessionOutput.tokens,sessionOutput.estimated)}",style=MaterialTheme.typography.labelSmall.copy(fontFeatureSettings="tnum"),color=c.onSurfaceVariant,modifier=Modifier.testTag("session-output-tokens"))
    }
   }
   Text(meter.source,style=MaterialTheme.typography.labelSmall,color=c.onSurfaceVariant)
   val cells=remember(meter,data,parts==null){
    if(parts==null || data.none { it.tokens > 0 }) List(400){-1} else contextGrid(data,meter)
   }
   val free=c.onSurface.copy(alpha=.10f)
   Canvas(Modifier.fillMaxWidth().height(112.dp).testTag("context-grid").semantics{contentDescription="上下文已用 ${tokensText(meter.used)}，总计 ${tokensText(meter.capacity)} tokens"}){
    val dx=size.width/25;val dy=size.height/16
    val gap=minOf(dx,dy)*.25f
    val cell=Size(dx-gap,dy-gap);val radius=CornerRadius(gap*.72f)
    cells.forEachIndexed{i,part->
     val ink=when{part<0->free;focus!=null && part!=focus.index->colors[part].copy(alpha=.26f);else->colors[part]}
     drawRoundRect(ink,Offset((i%25)*dx+gap/2,(i/25)*dy+gap/2),cell,radius)
    }
   }
   Spacer(Modifier.height(6.dp))
   if(parts==null)LinearProgressIndicator(Modifier.fillMaxWidth())
   else if(data.isEmpty())Text("暂无分类数据",style=MaterialTheme.typography.labelSmall)
   else data.chunked(2).forEach{pair->
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
     pair.forEach{part->
      val active=part.index==selected
      Row(Modifier.weight(1f).background(if(active)colors[part.index].copy(alpha=.11f) else Color.Transparent,RoundedCornerShape(9.dp)).testTag("context-part-${part.index}").clickable(role=Role.Button){selected=if(active)-1 else part.index}.heightIn(min=34.dp).padding(horizontal=5.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
       Box(Modifier.size(9.dp).background(colors[part.index],RoundedCornerShape(3.dp)))
       Text(part.label,style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
      }
     }
     if(pair.size==1)Spacer(Modifier.weight(1f))
    }
   }
   if(focus!=null)Text("${focus.label} · 本地估算 ${tokensText(focus.tokens)} tokens",style=MaterialTheme.typography.bodySmall,color=c.onSurfaceVariant,modifier=Modifier.padding(vertical=4.dp).testTag("context-focus"))
   if(details){
    HorizontalDivider(Modifier.padding(vertical=7.dp),color=c.outlineVariant)
    Metric("已用 / 窗口","${tokensText(meter.used)} / ${tokensText(meter.capacity)}")
    val same=policy.autoCompact && policy.triggerTokens==policy.requestLimit
    if(!policy.autoCompact)Metric("自动压缩","关闭")
    else if(!same)Metric("自动压缩","${tokensText(policy.triggerTokens)} · ${policy.thresholdPercent}%")
    Metric(if(same)"压缩与请求上限" else "请求上限","${tokensText(policy.requestLimit)} · 95%")
    s.contextAnchor()?.sampleInputTokens?.let{Metric("校准样本",tokensText(it))}
    val ranking=data.firstOrNull{it.index==3}?.ranking.orEmpty()
    if(ranking.isNotEmpty()){
     HorizontalDivider(Modifier.padding(vertical=6.dp),color=c.outlineVariant)
     Text("工具结果占用 · 本地估算",style=MaterialTheme.typography.labelLarge,modifier=Modifier.testTag("tool-usage-ranking"))
     ranking.forEach{row->
      val title=dev.andcode.core.Agent.label(row.name)
      Metric("$title × ${row.count}","${tokensText(row.tokens)} tokens")
     }
    }
    if(s.pendingEstimate != null && s.references.any { dev.andcode.core.ImageReference.video(it) }) {
     Metric("视频估算", "每段最多 6 帧")
    }
   }
   if(!s.compactionModel.isFollowCurrent || s.compactionModel.reasoningEffort.isNotBlank()){
    val label=if(s.compactionModel.isFollowCurrent) "跟随当前 · 思考 ${effortDisplayLabel(s.compactionModel.reasoningEffort)}" else s.roleTargetSummary(s.compactionModel,"跟随当前")
    Text("压缩模型：$label",style=MaterialTheme.typography.labelSmall,color=c.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=4.dp).testTag("context-compaction-model"))
   }
   Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
    Row(Modifier.testTag("context-more").clickable(role=Role.Button){details=!details}.heightIn(min=40.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
     Text(if(details)"收起" else "详情",style=MaterialTheme.typography.labelMedium,color=c.onSurfaceVariant)
     Glyph(if(details)"up" else "down",Modifier.size(12.dp))
    }
    Spacer(Modifier.weight(1f))
    if(task!=null)TextButton(onClick=onCompact,enabled=!s.currentTaskRunning&&!s.currentTaskLaunching&&!s.busy&&!s.projectLoading,contentPadding=PaddingValues(horizontal=6.dp)){Text("压缩上下文",style=MaterialTheme.typography.labelMedium)}
   }
  }
 }
}

@Composable private fun Metric(label:String,amount:String){
 Row(Modifier.fillMaxWidth().padding(vertical=3.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
  Text(label,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
  Text(amount,style=MaterialTheme.typography.labelMedium)
 }
}
