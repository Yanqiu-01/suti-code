package dev.andcode.workbench

import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

@Composable internal fun FontCatalogPane(s:WorkbenchUi,onDownload:(String)->Unit,onSelect:(String)->Unit){
 var category by rememberSaveable{mutableStateOf("全部")}
 var query by rememberSaveable{mutableStateOf("")}
 var license by remember{mutableStateOf<CatalogFont?>(null)}
 val c=MaterialTheme.colorScheme
 val rows=remember(category,query){FontCatalog.entries.filter{(category=="全部"||it.category==category)&&(query.isBlank()||it.name.contains(query.trim(),true)||it.id.contains(query.trim(),true))}}
 Column(Modifier.fillMaxSize().padding(horizontal=16.dp)){
  InkSearch(query,"搜索字体",Modifier.testTag("font-catalog-query")){query=it}
  Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
   FontCatalog.categories.forEach{value->FilterChip(selected=category==value,onClick={category=value},label={Text(value)},modifier=Modifier.testTag("font-category-$value"))}
  }
  LazyColumn(Modifier.weight(1f).testTag("font-catalog-list"),contentPadding=PaddingValues(bottom=16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
   if(rows.isEmpty())item{Text("没有匹配的字体",Modifier.padding(16.dp))}
   items(rows,key={it.id}){entry->
    val installed=s.installedFonts.firstOrNull{it.catalogId==entry.id}
    val transfer=s.fontDownloads[entry.id]
    val downloading=transfer?.downloading==true
    val selected=installed!=null&&installed.path==s.fontPath
    Surface(shape=RoundedCornerShape(16.dp),color=if(selected)c.primaryContainer.copy(alpha=.45f) else c.surfaceContainerLow,modifier=Modifier.fillMaxWidth().testTag("font-card-${entry.id}")){
     Column(Modifier.padding(horizontal=14.dp,vertical=8.dp)){
      Row(verticalAlignment=Alignment.CenterVertically){
       Column(Modifier.weight(1f)){
        Text(entry.name,style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
       }
       TextButton(enabled=!downloading&&!s.busy,onClick={if(installed==null)onDownload(entry.id) else onSelect(installed.path)},modifier=Modifier.testTag("font-download-${entry.id}")){
        Text(when{selected->"使用中";installed!=null->"使用";downloading->transfer.progress?.let{"$it%"}?:"下载中";transfer!=null->"重试";else->"下载"},maxLines=1)
       }
      }
      Image(painterResource(entry.preview),contentDescription="${entry.name} 字样：${entry.sample}",colorFilter=ColorFilter.tint(c.onSurface),contentScale=ContentScale.Fit,alignment=Alignment.CenterStart,modifier=Modifier.fillMaxWidth().height(44.dp).testTag("font-specimen-${entry.id}"))
      if(downloading){
       val progress=transfer.progress
       if(progress==null)LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator(progress={progress/100f},modifier=Modifier.fillMaxWidth())
      }
      if(transfer?.error?.isNotEmpty()==true)Text(transfer.error,style=MaterialTheme.typography.bodySmall,color=c.error,modifier=Modifier.testTag("font-error-${entry.id}"))
      Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
       Text("${entry.category} · ${String.format(Locale.ROOT,"%.1f",entry.bytes/1048576.0)} MB",Modifier.weight(1f),style=MaterialTheme.typography.labelSmall,color=c.onSurfaceVariant)
       TextButton(onClick={license=entry},contentPadding=PaddingValues(horizontal=6.dp),modifier=Modifier.heightIn(min=32.dp).testTag("font-license-${entry.id}")){Text("OFL",style=MaterialTheme.typography.labelSmall)}
      }
     }
    }
   }
  }
 }
 license?.let{entry->
  val assets=LocalContext.current.assets
  val text=remember(entry.id){assets.open(entry.licenseAsset).bufferedReader().use{it.readText()}}
  AlertDialog(onDismissRequest={license=null},title={Text(entry.name)},text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
   Text("来源：Google Fonts / ${entry.id}",style=MaterialTheme.typography.bodySmall)
   Text(text,style=MaterialTheme.typography.bodySmall)
  }},confirmButton={TextButton(onClick={license=null}){Text("关闭")}})
 }
}
