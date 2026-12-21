package dev.andcode.workbench

import dev.andcode.workbench.data.Rows

/** Only a view of the snapshots. Actions and comments always use a real Rows.Patch. */
internal class PatchFileGroup(val path: String, val patches: List<Rows.Patch>) {
  val latest = patches.last()
  val pendingCount = patches.count { it.status == "PENDING" }
  private val active = patches.filterNot { it.status == "REJECTED" || it.status == "UNDONE" }
  val focus = patches.lastOrNull { it.status == "PENDING" } ?: active.lastOrNull() ?: latest
  val before = patches.first().before
  val after = active.lastOrNull()?.after ?: before.orEmpty()
  val multiple = patches.size > 1
  val status = focus.status
}

internal fun patchFileGroups(
  patches: List<Rows.Patch>,
  pendingOnly: Boolean = false,
): List<PatchFileGroup> {
  // Store returns newest first, including rowid for equal timestamps. Never sort by random UUID.
  return patches
    .sortedByDescending { it.created }
    .groupBy { it.path }
    .mapNotNull { (path, rows) ->
      PatchFileGroup(path, rows.asReversed()).takeIf { !pendingOnly || it.pendingCount > 0 }
    }
}
