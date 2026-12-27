package dev.andcode.workbench

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.andcode.core.*
import java.io.File
import java.io.Serializable
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Keep the original job and endpoint across navigation and the system file picker. */
internal data class GeneratedFile(
    val job: String, val endpoint: String, val path: String, val bytes: Long, val sha256: String,
    val written: Boolean? = null,
) : Serializable {
    val name get() = path.substringAfterLast('/')
}

internal fun generatedFiles(detail: String): List<GeneratedFile> {
    val meta = runCatching { Json.parseToJsonElement(detail.substringBefore('\n')).jsonObject }.getOrNull()
        ?: return emptyList()
    val result = runCatching { Json.parseToJsonElement(detail.substringAfter('\n', "")).jsonObject }.getOrNull()
        ?: return emptyList()
    val job = meta.text("job_id")
    val endpoint = meta.text("endpoint")
    if (job.isBlank() || endpoint.isBlank() || job != result.text("job_id") || result.commandState() != "COMPLETED") return emptyList()
    return generatedFiles(job, endpoint, result)
}

internal fun generatedFiles(job: String, endpoint: String, result: JsonObject): List<GeneratedFile> {
    fun names(key: String) = result.array(key).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    val saved = names("saved_outputs")
    val missing = names("unsaved_outputs")
    val requested = saved + missing
    return result.array("artifacts").mapNotNull { item ->
        val entry = item as? JsonObject ?: return@mapNotNull null
        val path = entry.text("path")
        val size = entry.text("bytes").toLongOrNull() ?: return@mapNotNull null
        val hash = entry.text("sha256")
        if (size !in 1L..ArtifactExport.MAX_FILE_BYTES || !hash.matches(Regex("[a-f0-9]{64}")) ||
            !ArtifactExport.isAutoSaveArtifact(path, requested)) return@mapNotNull null
        GeneratedFile(job, endpoint, path, size, hash, when (path) {
            in saved -> true
            in missing -> false
            else -> null
        })
    }.distinctBy { it.path }
}

internal class FileSaveActions(
    val downloads: ((List<GeneratedFile>) -> Unit)?,
    val saveAs: (GeneratedFile) -> Unit,
    val busy: Boolean = false,
)

@Composable
internal fun GeneratedFilesRow(
    files: List<GeneratedFile>,
    actions: FileSaveActions,
    onDisclosureChange: (Boolean) -> Unit = {},
) {
    if (files.isEmpty()) return
    var expanded by remember(files) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("generated-files")) {
        if (files.size > 1) {
            FileLine("${files.size} 个文件", expanded, {
                expanded = !expanded
                onDisclosureChange(expanded)
            }) {
                actions.downloads?.let { save ->
                    FileAction("全部下载", actions.busy) { save(files) }
                }
            }
        }
        if (files.size == 1 || expanded) {
            for (file in files) key(file.endpoint, file.job, file.path) {
                var details by remember(file) { mutableStateOf(false) }
                FileLine(file.name, details, {
                    details = !details
                    onDisclosureChange(details)
                }) {
                    actions.downloads?.let { save ->
                        FileAction("下载", actions.busy) { save(listOf(file)) }
                    }
                    FileAction("另存为", actions.busy) { actions.saveAs(file) }
                }
                if (details) {
                    val status = when (file.written) {
                        true -> " · 已写入工作目录"
                        false -> " · 未写入工作目录"
                        null -> ""
                    }
                    SelectionContainer {
                        Text(file.path + "\n" + formatStorageBytes(file.bytes) + status,
                            Modifier.padding(start = 24.dp, bottom = 6.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (file.written == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun FileLine(title: String, expanded: Boolean, toggle: () -> Unit, actions: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = toggle)
                .semantics { stateDescription = if (expanded) "已展开" else "已收起" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Glyph("file", Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall,
                maxLines = 1, softWrap = false, overflow = TextOverflow.MiddleEllipsis)
            DisclosureArrow(expanded)
        }
        actions()
    }
}

@Composable
private fun FileAction(label: String, busy: Boolean, click: () -> Unit) {
    TextButton(enabled = !busy, onClick = click, contentPadding = PaddingValues(horizontal = 6.dp)) {
        Text(label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun rememberFileSaveActions(model: WorkbenchModel): FileSaveActions {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf<GeneratedFile?>(null) }
    var saving by remember { mutableStateOf(false) }
    fun save(files: List<GeneratedFile>, destination: Uri?) {
        if (saving || pending != null) return
        saving = true
        scope.launch {
            var count = 0
            try {
                var target = ""
                for (file in files) {
                    target = withContext(Dispatchers.IO) {
                        model.withGeneratedFile(file) { source ->
                            Files.newInputStream(source.toPath(), NOFOLLOW_LINKS).use { input ->
                                if (destination != null) {
                                    requireNotNull(context.contentResolver.openOutputStream(destination, "wt")).use { input.copyTo(it) }
                                    file.name
                                } else ArtifactExport.saveStreamToDownloads(context, file.name, file.bytes) { input.copyTo(it) }
                            }
                        }
                    }
                    count++
                }
                model.notify(if (count == 1) "已保存：$target" else "已保存 $count 个文件到 Download/AndCode")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val prefix = if (count == 0) "" else "已保存 $count 个文件。"
                model.notify(prefix + if (e is UnavailableFile) e.message.orEmpty() else "保存失败，请检查剩余空间和保存位置")
            } finally { saving = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = pending
        pending = null
        if (uri != null && file != null) save(listOf(file), uri)
    }
    return FileSaveActions(
        downloads = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ({ save(it, null) }) else null,
        saveAs = { file ->
            if (!saving && pending == null) {
                pending = file
                try { picker.launch(file.name) } catch (_: Exception) {
                    pending = null
                    model.notify("无法打开系统文件选择器")
                }
            }
        },
        busy = saving || pending != null,
    )
}

private class UnavailableFile(message: String) : Exception(message)

private suspend fun <T> WorkbenchModel.withGeneratedFile(file: GeneratedFile, use: suspend (File) -> T): T {
    if (file.endpoint == LocalEnvironmentSpec.LOCAL_ENDPOINT) {
        val source = localEnvironment.artifactFile(file.job, file.path, file.sha256)
        if (source == null || source.length() != file.bytes) throw UnavailableFile("临时文件已清理或已变化，请查看原工作目录")
        return use(source)
    }
    val settings = runnerSettings
    val config = if (settings.configured && !settings.localMode) settings.config() else null
    if (config == null || config.url != file.endpoint) throw UnavailableFile("请先连接生成此文件的运行端")
    // Verify the remote response before publishing it to the selected provider.
    val tmp = File.createTempFile("generated-", ".tmp", settings.context.cacheDir)
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestOutputStream(tmp.outputStream(), digest).use { RunnerClient(config).downloadArtifact(file.job, file.path, it) }
        if (tmp.length() != file.bytes || digest.digest().joinToString("") { "%02x".format(it) } != file.sha256)
            throw UnavailableFile("文件已变化，未保存")
        return use(tmp)
    } finally { tmp.delete() }
}
