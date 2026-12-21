package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.andcode.core.ContextPolicy
import kotlin.math.roundToInt

/** The single context configuration editor, hosted by Settings. */
@Composable internal fun ContextSettings(s:WorkbenchUi,onSave:(Int,Boolean,Int,Int)->Unit){
 ContextSettings(s){window,automatic,percent,recent,_->onSave(window,automatic,percent,recent)}
}

@Composable internal fun ContextSettings(
 s:WorkbenchUi,
 onSave:(Int,Boolean,Int,Int,Int)->Unit,
){
 var window by rememberSaveable(s.defaultPolicy.windowTokens){mutableStateOf(s.defaultPolicy.windowTokens.toString())}
 var percent by rememberSaveable(s.defaultPolicy.thresholdPercent){mutableStateOf(s.defaultPolicy.thresholdPercent.toString())}
 var recent by rememberSaveable(s.defaultPolicy.keepRecentTurns){mutableStateOf(s.defaultPolicy.keepRecentTurns.toString())}
 var automatic by rememberSaveable(s.defaultPolicy.autoCompact){mutableStateOf(s.defaultPolicy.autoCompact)}
 var summaryTokens by rememberSaveable(s.defaultPolicy.summaryTokens){mutableIntStateOf(s.defaultPolicy.summaryTokens.coerceIn(ContextPolicy.MIN_SUMMARY_TOKENS,ContextPolicy.MAX_SUMMARY_TOKENS))}
 val parsed=parseWindow(window,false)
 val percentValue=percent.toIntOrNull()
 val recentValue=recent.toIntOrNull()
 val editable=!s.busy&&!s.projectLoading&&!s.anyTaskRunning
 val valid=parsed.valid&&percentValue?.let{it in 20..95}==true&&recentValue?.let{it in 0..20}==true
 val step=2_048
 val minSummary=ContextPolicy.MIN_SUMMARY_TOKENS
 val maxSummary=ContextPolicy.MAX_SUMMARY_TOKENS
 val sliderSteps=((maxSummary-minSummary)/step-1).coerceAtLeast(0)
 Column(Modifier.fillMaxWidth().testTag("settings-context-editor"),verticalArrangement=Arrangement.spacedBy(12.dp)){
  OutlinedTextField(value=window,onValueChange={window=it},enabled=editable,singleLine=true,
   label={Text("上下文窗口（tokens）")},supportingText=if(parsed.valid)null else ({Text(parsed.error?:"窗口无效")}),isError=!parsed.valid,
   keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Ascii),modifier=Modifier.fillMaxWidth().testTag("window-field"))
  Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("自动压缩",Modifier.weight(1f));Switch(checked=automatic,onCheckedChange={automatic=it},enabled=editable)}
  OutlinedTextField(value=percent,onValueChange={percent=it.filter(Char::isDigit)},enabled=editable,singleLine=true,
   label={Text("压缩阈值")},suffix={Text("%")},supportingText=if(percentValue in 20..95)null else ({Text("20–95%")}),isError=percentValue !in 20..95,
   keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth().testTag("context-threshold"))
  OutlinedTextField(value=recent,onValueChange={recent=it.filter(Char::isDigit)},enabled=editable,singleLine=true,
   label={Text("保留最近轮数")},supportingText=if(recentValue in 0..20)null else ({Text("0–20")}),isError=recentValue !in 0..20,
   keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth().testTag("context-recent-turns"))
  Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)){
   Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
    Text("压缩摘要目标",style=MaterialTheme.typography.titleSmall,modifier=Modifier.weight(1f))
    Text("$summaryTokens tokens",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
   }
   Slider(
    value=summaryTokens.toFloat(),
    onValueChange={raw->
     val snapped=((raw-minSummary)/step).roundToInt()*step+minSummary
     summaryTokens=snapped.coerceIn(minSummary,maxSummary)
    },
    valueRange=minSummary.toFloat()..maxSummary.toFloat(),
    steps=sliderSteps,
    enabled=editable,
    modifier=Modifier.fillMaxWidth().testTag("context-summary-slider"),
   )
   Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
    Text("${shortTokens(minSummary)}",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    Text("${shortTokens(maxSummary)}",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
   }
  }
  Button(onClick={onSave(requireNotNull(parsed.value),automatic,requireNotNull(percentValue),requireNotNull(recentValue),summaryTokens)},enabled=editable&&valid,modifier=Modifier.testTag("save-global-context-policy")){Text("保存")}

 }
}
