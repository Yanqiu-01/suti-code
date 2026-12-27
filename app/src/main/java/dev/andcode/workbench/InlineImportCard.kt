package dev.andcode.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.andcode.core.FileImportRequest
import kotlinx.coroutines.CompletableDeferred

/** Bound to a single live request, never reused across tasks or after cancellation. */
internal class PendingFileImport(val file: FileImportRequest) {
    private val decision = CompletableDeferred<Boolean>()
    suspend fun await() = decision.await()
    fun answer(allow: Boolean) = decision.complete(allow)
}

@Composable
internal fun InlineImportCard(pending: PendingFileImport) = key(pending) {
    val file = pending.file
    val colors = MaterialTheme.colorScheme
    var answered by remember { mutableStateOf(false) }
    fun decide(allow: Boolean) {
        answered = true
        pending.answer(allow)
    }
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("inline-import"),
        colors = CardDefaults.outlinedCardColors(containerColor = colors.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 224.dp).padding(horizontal = 14.dp, vertical = 6.dp)) {
            // Measure the action row first. Long paths scroll in the space above it.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("导入到工作目录？", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Text(android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, file.bytes),
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
                Text(file.name, style = MaterialTheme.typography.bodyMedium)
                Text("来自：${file.source.substringBeforeLast('/')}", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Text("存到：${file.destination}", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Text("只复制这一个文件，保留原件。导入后可用于构建。", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                TextButton({ decide(false) }, enabled = !answered, modifier = Modifier.testTag("import-deny")) { Text("不导入") }
                Spacer(Modifier.width(8.dp))
                Button({ decide(true) }, enabled = !answered, modifier = Modifier.testTag("import-accept")) { Text("同意导入") }
            }
        }
    }
}
