package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable internal fun FontScaleSettings(scale:Float,onChange:(Float)->Unit){
 Column(Modifier.fillMaxWidth().testTag("font-scale-settings"),verticalArrangement=Arrangement.spacedBy(4.dp)){
  Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
   Text("文字大小",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold,maxLines=1,softWrap=false,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
   Text("${(scale*100).roundToInt()}%",Modifier.testTag("font-scale-value").widthIn(min=48.dp),style=MaterialTheme.typography.labelLarge,maxLines=1,softWrap=false)
  }
  Slider(value=scale.coerceIn(.85f,1.6f),onValueChange=onChange,valueRange=.85f..1.6f,steps=14,modifier=Modifier.fillMaxWidth().testTag("font-scale-slider"))
 }
}
