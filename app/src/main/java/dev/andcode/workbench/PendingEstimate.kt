package dev.andcode.workbench

import androidx.compose.runtime.*
import dev.andcode.core.*
import kotlinx.coroutines.*

/** The draft is an increment, never a replacement for a provider measurement. */
@Composable
internal fun pendingEstimate(s: WorkbenchUi, model: WorkbenchModel, prompt: String): Pair<Int, String> {
  val files = remember(s.references) { s.references.distinct() }
  val refs = remember(files) { files.filterNot(ImageReference::media) }
  val live = s.currentTaskRunning
  val inherited = if (live) "" else s.task?.references.orEmpty()
  val referenceCost by key(s.composerKey, refs, inherited, s.editScope, s.effectiveWorkDirectory) {
    produceState<Int?>(null) {
      if (refs.isEmpty() && inherited.isBlank()) { value = 0; return@produceState }
      delay(160)
      value = withContext(Dispatchers.IO) {
        try {
          val phone = model.phone.library
          val w = model.repo.workspace(requireNotNull(s.project), s.task?.id, s.editScope)
          val bundle = ReferenceBundle.read(w, refs, phone, workDirectory = s.effectiveWorkDirectory,
            inheritedPhoneKeys = if (model.phone.granted()) inherited.lines() else emptyList(),
            editScope = s.editScope, phonePathResolver = phone::resolveFilePath)
          ContextTokens.text(bundle.forRequest(w, refs) + bundle.inheritedSummary())
        } catch (e: CancellationException) { throw e } catch (_: Exception) { -1 }
      }
    }
  }
  val body by key(s.composerKey) {
    produceState(0L, prompt, files, live, s.targetGoal, s.goalPlan, s.planMode) {
      delay(100)
      value = withContext(Dispatchers.Default) {
        val p = model.messagePrompt(ComposerDraft(prompt, files))
        val text = if (live) p else TargetMode.turnPrompt(s.targetGoal, s.goalPlan, p, s.planMode)
        ContextTokens.messages(listOf(Message("user", text))).toLong()
      }
    }
  }
  val media = (files.count(ImageReference::matches) + 6L * files.count(ImageReference::video)) * 2048L
  val text = body + maxOf(0, referenceCost ?: 0)
  val anchor = s.contextAnchor()?.takeIf { it.calibrated }
  val extra = anchor?.estimateAddition(text, media) ?: (text + media).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
  return extra to when (referenceCost) { null -> " · 引用读取中"; -1 -> " · 引用未计入"; else -> "" }
}
