package dev.andcode.workbench

import dev.andcode.core.FileHit
import dev.andcode.core.FileRelevance
import dev.andcode.core.Workspace

/** Search the visible subtree. Keep folders navigable, including empty direct children. */
internal suspend fun Workspace.browserMatches(
  folder: String,
  query: String,
  open: String,
  entries: List<String>,
): List<FileHit> {
  val matcher = FileRelevance.Query(query, open)
  val hits = linkedMapOf<String, FileHit>()
  fun add(path: String, directory: Boolean) {
    matcher.hit(path, directory)?.let { hits[path] = it }
  }
  entries.filter { it.endsWith('/') }.forEach { add(it.dropLast(1), true) }
  val seen = hashSetOf<String>()
  val scan = visitFiles(folder) { path ->
    add(path, false)
    var parent = path.substringBeforeLast('/', "")
    while (parent.isNotEmpty() && parent != folder && seen.add(parent)) {
      add(parent, true)
      parent = parent.substringBeforeLast('/', "")
    }
    true
  }
  scan.requireReadable()
  return hits.values.sortedWith(FileRelevance.best)
}
