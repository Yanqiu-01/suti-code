package dev.andcode.workbench

import android.net.Uri
import dev.andcode.core.*
import dev.andcode.workbench.data.*
import dev.andcode.workbench.platform.PhoneStorage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

/** Draft references and committed message originals have different lifetimes. */
internal class ConversationAttachments(
  private val repo: Repository,
  private val _ui: MutableStateFlow<WorkbenchUi>,
  private val scope: CoroutineScope,
  private val drafts: ComposerDrafts,
  private val phone: PhoneStorage,
  private val photos: PhotoAttachments,
  private val diagnostics: AppDiagnostics,
  private val stage: (WorkbenchUi) -> Unit,
  private val operation: (suspend () -> Unit) -> Unit,
  private val notify: (String) -> Unit,
) {
  internal suspend fun referenceFiles(folder: String, query: String): List<FileHit> {
    val s = _ui.value
    val owner = s.project ?: return emptyList()
    if (s.editScope.workDir.isBlank()) DirectoryScope.requireSelected(owner)
    return withContext(Dispatchers.IO) {
      repo.workspace(owner, s.task?.id, s.editScope).referenceHits(folder, query)
    }
  }

  suspend fun cleanAfterRemoval() {
    try {
      // Other sessions may still be preparing snapshots not yet recorded in Room.
      // Sweep all files at startup only. Explicit removals still clean by key.
      drafts.flush()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      diagnostics.recordFailure("media-after-removal", e)
    }
  }

  suspend fun cleanMedia(removed:List<String>? = null) =
    withContext(Dispatchers.IO) {
      runCatching {
          val live =
            repo.dao.draftReferences().flatMap { ComposerDraft.decode("", it).files }.toMutableSet()
          repo.dao.messageMedia().forEach { live += requireNotNull(EventMedia.decode(it)).keys }
          if (removed == null) photos.cleanUnused(live)
          else photos.discard(removed.filterNot(live::contains))
        }
        .onFailure { diagnostics.recordFailure("media-cleanup", it) }
    }

  internal fun attachPhotos(owner: DraftKey, uris: List<Uri>) {
    val start = _ui.value
    if (start.composerKey != owner || start.projectLoading || start.busy || start.submitting || start.currentTaskLaunching) {
      notify("会话已切换，请重新选图")
      return
    }
    val existingMedia = start.references.count { ImageReference.media(it) }
    val remaining = (ReferenceBundle.MAX_PICTURES - existingMedia).coerceAtLeast(0)
    if (remaining <= 0) {
      notify("单轮最多附加 ${ReferenceBundle.MAX_PICTURES} 项图片或视频，请先移除部分或分批发送")
      return
    }
    val selectedUris = if (uris.size > remaining) {
      notify("超出单轮 ${ReferenceBundle.MAX_PICTURES} 项上限，仅导入前 $remaining 项")
      uris.take(remaining)
    } else uris
    operation commit@{
      val added = mutableListOf<String>()
      var committed = false
      try {
        withContext(Dispatchers.IO) { for (uri in selectedUris) added += photos.importPhoto(uri) }
        val current = _ui.value
        if (
          current.composerKey != owner || current.submitting || current.currentTaskLaunching ||
            current.projectLoading || current.references != start.references
        ) {
          notify("会话已切换，请重新选图")
          return@commit
        }
        val next = _ui.updateAndGet { it.copy(references = current.references + added) }
        stage(next)
        committed = true
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        notify(e.message?.takeIf { it.isNotBlank() && it.length <= 120 } ?: "无法读取所选图片或视频，请检查文件格式")
      } finally {
        if (!committed) withContext(NonCancellable + Dispatchers.IO) { photos.discard(added) }
      }
    }
  }

  internal fun applyPickedReferences(paths: List<String>) = setReferences(paths, true)

  fun setReferences(paths: List<String>) = setReferences(paths, false)

  private fun setReferences(paths: List<String>, fromPicker: Boolean) {
    val s = _ui.value
    if (s.project == null || s.projectLoading || s.busy || s.submitting || s.currentTaskLaunching) return
    val distinct = paths.distinct()
    if (
      distinct.any {
        it !in s.references &&
          (if (DeviceRef.isDevice(it))
            runCatching {
                DeviceRef.parse(it)
                !phone.granted()
              }
              .getOrDefault(true)
          else
            !s.effectiveWorkDirectory ||
              it.endsWith('/') ||
              (!fromPicker && it !in s.files && it != s.editorPath))
      }
    ) {
      notify("引用文件已不在当前项目列表，请刷新后重选")
      return
    }
    val next = _ui.updateAndGet { it.copy(references = distinct) }
    stage(next)
    val removed = (s.references - distinct.toSet()).filter(ImageReference::isStored)
    if (removed.isNotEmpty())
      scope.launch {
        try {
          drafts.flush()
          cleanMedia(removed)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          notify("草稿保存失败")
        }
      }
  }

  fun toggleReference(path: String) {
    val refs = _ui.value.references
    setReferences(if (path in refs) refs - path else refs + path)
  }
}
