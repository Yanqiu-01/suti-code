package dev.andcode.workbench.data

import android.content.Context
import androidx.core.content.edit
import dev.andcode.core.EditScope

/** Persists per-conversation writable directories/files as quiet session environment settings. */
class EditScopeStore(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences("andcode.edit_scopes", Context.MODE_PRIVATE)

  private fun taskKey(taskId: String) = "task.$taskId"
  private fun draftKey(projectId: String) = "draft.$projectId"

  fun forTask(taskId: String): EditScope {
    if (taskId.isBlank()) return EditScope.EMPTY
    return EditScope.decode(prefs.getString(taskKey(taskId), null))
  }

  fun forDraft(projectId: String): EditScope {
    if (projectId.isBlank()) return EditScope.EMPTY
    return EditScope.decode(prefs.getString(draftKey(projectId), null))
  }

  fun load(projectId: String, taskId: String?): EditScope =
    if (!taskId.isNullOrBlank()) forTask(taskId) else forDraft(projectId)

  fun save(projectId: String, taskId: String?, scope: EditScope) {
    val key = if (!taskId.isNullOrBlank()) taskKey(taskId) else draftKey(projectId)
    val encoded = scope.normalized().encode()
    prefs.edit {
      if (encoded.isBlank()) remove(key) else putString(key, encoded)
    }
  }

  fun promoteDraftToTask(projectId: String, taskId: String): EditScope {
    val draft = forDraft(projectId)
    if (draft.isEmpty) return forTask(taskId)
    val encoded = draft.encode()
    prefs.edit {
      putString(taskKey(taskId), encoded)
      remove(draftKey(projectId))
    }
    return draft
  }

  fun copyTask(fromTaskId: String, toTaskId: String) {
    val scope = forTask(fromTaskId)
    val encoded = scope.encode()
    prefs.edit {
      if (encoded.isBlank()) remove(taskKey(toTaskId))
      else putString(taskKey(toTaskId), encoded)
    }
  }

  fun clearTask(taskId: String) {
    if (taskId.isBlank()) return
    prefs.edit { remove(taskKey(taskId)) }
  }

  fun clearProject(projectId: String, taskIds: Collection<String>) {
    prefs.edit {
      remove(draftKey(projectId))
      taskIds.forEach { if (it.isNotBlank()) remove(taskKey(it)) }
    }
  }
}
