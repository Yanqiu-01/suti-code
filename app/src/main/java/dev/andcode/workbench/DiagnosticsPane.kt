package dev.andcode.workbench

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable internal fun DiagnosticsPane(diagnostics:AppDiagnostics,close:()->Unit){
 val context=LocalContext.current;val scope=rememberCoroutineScope()
 var report by remember{mutableStateOf("正在读取…")};var status by remember{mutableStateOf("")}
 fun reload(){scope.launch{report=diagnostics.report()}}
 LaunchedEffect(diagnostics){report=diagnostics.report()}
 val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")){uri->if(uri!=null)scope.launch{
  status=try{val snapshot=diagnostics.report();withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri,"w")?.bufferedWriter()?.use{it.write(snapshot)}?:error("无法写入所选位置")};"诊断已导出"}catch(e:CancellationException){throw e}catch(_:Exception){"导出失败，请重新选择位置"}
 }}
 BackHandler(onBack=close)
 Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)){
  PageHeading("运行诊断",close,"settings-back")
  Row(Modifier.padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
   OutlinedButton(onClick={reload()},modifier=Modifier.testTag("reload-diagnostics")){Text("刷新")}
   Button(onClick={export.launch("AndCode-diagnostics.txt")},modifier=Modifier.testTag("export-diagnostics")){Text("导出诊断")}
   TextButton(onClick={scope.launch{try{diagnostics.clear();report=diagnostics.report();status="本地记录已清除"}catch(_:Exception){status="清除失败"}}}){Text("清除本地")}
  }
  if(status.isNotBlank())Text(status,Modifier.padding(horizontal=16.dp),style=MaterialTheme.typography.bodySmall)
  DiagnosticReportText(report,Modifier.weight(1f).fillMaxWidth().padding(horizontal=16.dp))
 }
}


/** Keep an expanded native report out of a single oversized Android text layout. */
@Composable internal fun DiagnosticReportText(report:String,modifier:Modifier=Modifier){
 val pages=remember(report){messagePages(report)}
 SelectionContainer(modifier){
  LazyColumn(Modifier.fillMaxSize().testTag("diagnostic-report")){
   itemsIndexed(pages,key={index,_->index}){index,page->
    Text(page,style=MaterialTheme.typography.bodySmall,modifier=Modifier.fillMaxWidth().testTag("diagnostic-chunk-$index"))
   }
  }
 }
}
