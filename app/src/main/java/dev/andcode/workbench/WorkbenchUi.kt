package dev.andcode.workbench

import dev.andcode.core.*
import dev.andcode.workbench.data.*
import kotlinx.serialization.json.*

internal fun launchKeyToken(projectId: String, threadId: String) = "$projectId:$threadId"

/**
 * Single immutable screen snapshot; database entities are never mutated for streaming UI updates.
 */
data class WorkbenchUi(
  val projects: List<Rows.Project> = emptyList(),
  val profiles: List<Rows.Profile> = emptyList(),
  val recentTasks: List<Rows.Task> = emptyList(),
  val tasks: List<Rows.Task> = emptyList(),
  val events: List<Rows.Event> = emptyList(),
  val patches: List<Rows.Patch> = emptyList(),
  val files: List<String> = emptyList(),
  val project: Rows.Project? = null,
  val task: Rows.Task? = null,
  val runningId: String = "",
  val runningIds: Set<String> = emptySet(),
  val runningProjects: Map<String, String> = emptyMap(),
  val launchingKeys: Set<String> = emptySet(),
  val phoneScreenOwnerId: String = "",
  val stoppedMainIds: Set<String> = emptySet(),
  val submittingIds: Set<String> = emptySet(),
  val queuedMessageCount: Int = 0,
  val queuedInputOpen: Boolean = false,
  val queuedMessageCounts: Map<String, Int> = emptyMap(),
  val queuedInputOpenIds: Set<String> = emptySet(),
  private val working: Boolean = false,
  val notice: String = "",
  val tab: Int = 0,
  val draft: String = "",
  val quotedSelection: Pair<String, String>? = null,
  val quotedFeedback: String = "",
  val quotedOwnerToken: String = "",
  val quotedEntries: List<QuoteEntry> = emptyList(),
  val references: List<String> = emptyList(),
  val profileId: String = "",
  val modelId: String = "",
  val directoryPath: String = "",
  val query: String = "",
  val searchResult: CodeResults? = null,
  val fromHit: Boolean = false,
  val hitError: String? = null,
  // A saved path is only opened on entry to Files, never during a chat refresh.
  val resumeFile: String = "",
  val editorPath: String = "",
  val editorRoot: String = "",
  val editorText: String = "",
  val editorBaseline: String? = null,
  val editorProgress: androidx.compose.runtime.State<String>? = null,
  val editorLoading: Boolean = false,
  val theme: Int = 0,
  val fontScale: Float = 1f,
  val backgroundPath: String = "",
  val backgroundRevision: Long = 0,
  val backgroundFrost: Int = DEFAULT_FROST,
  val fontPath: String = "",
  val fontName: String = "",
  val installedFonts: List<InstalledInterfaceFont> = emptyList(),
  val freshConversation: Boolean = false,
  val planMode: Boolean = false,
  val persistentMode: Boolean = false,
  val defaultPolicy: ContextPolicy = ContextPolicy(),
  val usageTokens: Int? = null,
  val contextTokensExact: Boolean = false,
  val savedBudget: ContextBudget? = null,
  val lastContextBudget: ContextBudget? = null,
  val liveContextBudgets: Map<String, ContextBudget> = emptyMap(),
  val deletingId: String = "",
  val projectLoading: Boolean = false,
  val reviewPatchId: String = "",
  val fontDownloads: Map<String, FontDownloadState> = emptyMap(),
  val historyTokens: Int? = null,
  val contextCommands: Boolean = false,
  val contextEnvironment: String = "",
  val measuredHistory: Pair<String, HistoryCost>? = null,
  val phoneAccess: PhoneAccess = PhoneAccess(),
  val contextOverhead: Int = ContextTokens.overhead(),
  val baseSystem: String = Agent.SYSTEM,
  val customSystem: String = "",
  val skills: List<SkillDefinition> = emptyList(),
  val skillsLoading: Boolean = false,
  val workspacePartial: Boolean = false,
  val workspaceSummary: String = "正在检查工作副本…",
  val workspaceDiagnostics: String = "",
  val workspaceRetryable: Boolean = false,
  val workspaceEmpty: Boolean = false,
  val editorPaged: Boolean = false,
  val editorFullAvailable: Boolean = false,
  val editorPageLine: Int = 1,
  val editorNextLine: Int = 1,
  val editorNextColumn: Int = 1,
  val editorHasMore: Boolean = false,
  val defaultUa: ApiIdentity = ApiIdentity.CLAUDE,
  val palette: Int = 0,
  val targetGoal: String = "",
  val goalPlan: List<GoalStep> = emptyList(),
  val manualApproval: Boolean = false,
  val editScope: EditScope = EditScope.EMPTY,
  val turnDurations: Map<String, Long> = emptyMap(),
  val routeGroups: List<RouteGroupSpec> = emptyList(),
  val compactionModel: RoleModelConfig = RoleModelConfig(),
  val subagentModel: RoleModelConfig = RoleModelConfig(),
  val routeEfforts: Map<String, String> = emptyMap(),
  val pendingEstimate: Pair<Int, String>? = null,
) {
  internal val activeQuoteEntries: List<QuoteEntry>
    get() {
      val token = composerKey?.let { "${it.project}\u0000${it.thread}" } ?: return emptyList()
      if (quotedEntries.isNotEmpty() && quotedOwnerToken == token) return quotedEntries
      val legacy = quotedSelection?.takeIf { it.first == token && it.second.isNotBlank() } ?: return emptyList()
      return listOf(QuoteEntry(id = "legacy", text = legacy.second, feedback = quotedFeedback))
    }

  internal val activeChatQuote: ChatQuote?
    get() {
      val token = composerKey?.let { "${it.project}\u0000${it.thread}" } ?: return null
      val list = activeQuoteEntries
      if (list.isEmpty()) return null
      val legacyPair = quotedSelection?.takeIf { it.first == token } ?: (token to list.first().text)
      return ChatQuote(legacyPair, list.first().feedback, list)
    }

  val activeQuote: String
    get() = activeChatQuote?.text.orEmpty()

  val homeDirectory: Boolean
    get() = project?.let { DirectoryScope.isHome(it) } == true

  val browseOnly: Boolean
    get() = project?.let { !DirectoryScope.selected(it) } == true

  val effectiveWorkDirectory: Boolean
    get() = !browseOnly || editScope.workDir.isNotBlank()

  val effectiveEditable: Boolean
    get() = effectiveWorkDirectory || editScope.hasAny

  fun routeGroupFor(id: String): RouteGroupSpec? =
    if (RouteGroupIds.isRoute(id)) routeGroups.firstOrNull { RouteGroupIds.toProfileId(it.id) == id }
    else null

  val currentRouteGroup: RouteGroupSpec?
    get() = routeGroupFor(profileId)

  fun hasTarget(id: String): Boolean =
    id.isNotBlank() && (profiles.any { it.id == id } || routeGroupFor(id) != null)

  fun effectiveProfileFor(id: String = profileId): Rows.Profile? {
    val group = routeGroupFor(id)
    if (group != null) {
      val firstTarget = group.enabledTargets.firstOrNull { t -> profiles.any { it.id == t.profileId } }
      return firstTarget?.let { t -> profiles.firstOrNull { it.id == t.profileId } }
    }
    return profiles.firstOrNull { it.id == id }
  }

  fun effectiveReasoningEffort(id: String = profileId): String {
    val group = routeGroupFor(id)
    if (group != null) {
      val override = routeEfforts[group.id]?.takeIf { it.isNotBlank() }
      if (override != null) return override
      val targetEffort = group.enabledTargets.firstOrNull()?.reasoningEffort?.takeIf { it.isNotBlank() }
      if (targetEffort != null) return targetEffort
      return effectiveProfileFor(id)?.reasoningEffort?.ifBlank { "high" } ?: "high"
    }
    return profiles.firstOrNull { it.id == id }?.reasoningEffort?.ifBlank { "high" }.orEmpty()
  }

  fun roleTargetSummary(config: RoleModelConfig, followLabel: String = "跟随当前"): String {
    if (config.isFollowCurrent) return followLabel
    val effortSuffix =
      if (config.reasoningEffort.isNotBlank()) " · 思考 ${ReasoningEffort.label(config.reasoningEffort)}"
      else ""
    val group = routeGroupFor(config.targetId)
    if (group != null) {
      val activeCount = group.enabledTargets.count { t -> profiles.any { it.id == t.profileId } }
      return "路由组 · ${group.name}（${group.strategy.shortTitle()} · $activeCount 节点）$effortSuffix"
    }
    val profile = profiles.firstOrNull { it.id == config.targetId }
      ?: return "$followLabel（原模型配置已移除）"
    val model = config.modelId.ifBlank { profile.model }
    return "${profile.name} · $model$effortSuffix"
  }

  private fun contextTools() =
    Agent.tools(
      effectiveWorkDirectory,
      coding = effectiveWorkDirectory && contextCommands,
      targetMode = targetGoal.isNotBlank(),
      planMode = planMode,
      access = phoneAccess,
      editable = effectiveEditable,
      imageApi = true,
      transfer = editScope.hasAny && !manualApproval,
    )

  private fun systemWith(tools: JsonArray) =
    Agent.contextSystem(
      Agent.buildBaseSystem(effectiveWorkDirectory, effectiveEditable, effectiveWorkDirectory && contextCommands, planMode = planMode),
      if (targetGoal.isNotBlank()) TargetMode.system(targetGoal, goalPlan, planMode) else "",
      planMode,
      SkillCatalog.composeUserInstructionsOrFallback(customSystem, skills),
      effectiveReasoningEffort(profileId),
      tools,
      manualApproval,
      workspaceMetadata = workspaceDiagnostics,
      environmentNote = if (effectiveWorkDirectory && !planMode) contextEnvironment else "",
    )

  val projectSystem: String
    get() = systemWith(contextTools())

  // Keep local history independent of the last provider total. A configuration change
  // only needs to rebuild the fixed system and tool costs, not parse a long history on Main.
  internal fun restoreCost(cost: HistoryCost?, report: Int?): WorkbenchUi {
    // A plain usage number has no evidence about additions after the request. A
    // scoped sample or an eligible legacy assistant prefix is required to reuse it.
    val counted = recountContext(cost?.tokens, if (cost == null) report else null).copy(
      measuredHistory = if (task != null && cost != null) task.id to cost else null,
    )
    if (cost == null || task == null || task.profileId != profileId ||
      (currentRouteGroup == null && task.model != modelId)) return counted
    // The sample ends before the assistant's reply, including on the last row.
    val profile = effectiveProfileFor(profileId) ?: return counted
    val tools = contextTools()
    val valid = runCatching {
      val config = ApiConfig(profileId, profile.name, profile.baseUrl, if (currentRouteGroup != null) task?.model ?: return counted else modelId.ifBlank { profile.model }, Protocol.valueOf(profile.protocol),
        "", reasoningEffort = effectiveReasoningEffort(profileId).ifBlank { "high" })
      cost.calibrated(config, systemWith(tools), tools, effectiveWorkDirectory, report)
    }.getOrNull() ?: return counted
    return counted.copy(savedBudget = valid, usageTokens = valid.decisionTokens, contextTokensExact = false)
  }

  internal fun recountContext(local: Int? = historyTokens, reported: Int? = null): WorkbenchUi {
    val tools = contextTools()
    val fixed = ContextTokens.overhead(systemWith(tools), effectiveWorkDirectory, tools)
    return copy(
      savedBudget = null,
      historyTokens = local,
      contextOverhead = fixed,
      contextTokensExact = reported != null,
      usageTokens =
        reported
          ?: local?.let { (it.toLong() + fixed).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() },
    )
  }

  val busy: Boolean
    get() = working || deletingId.isNotEmpty()

  val activeRunningIds: Set<String>
    get() = if (runningId.isBlank()) runningIds else runningIds + runningId

  val anyTaskRunning: Boolean
    get() = activeRunningIds.isNotEmpty()

  val currentTaskLaunching: Boolean
    get() = composerKey?.let { launchKeyToken(it.project, it.thread) in launchingKeys } == true

  /** Controls belong to the conversation currently shown; multiple conversations may run in parallel. */
  val currentTaskRunning: Boolean
    get() = task?.id?.let { it in activeRunningIds } == true

  val otherRunningIds: Set<String>
    get() = task?.id?.let { id -> activeRunningIds - id } ?: activeRunningIds

  val anotherTaskRunning: Boolean
    get() = otherRunningIds.isNotEmpty()

  val currentQueuedMessageCount: Int
    get() = task?.id?.let { queuedMessageCounts[it] } ?: if (currentTaskRunning) queuedMessageCount else 0

  val submitting: Boolean get() = task?.id in submittingIds
  val mainStopped: Boolean get() = task?.id in stoppedMainIds
  val currentQueuedInputOpen: Boolean
    get() =
      (task?.id?.let { it in queuedInputOpenIds } == true) ||
        (currentTaskRunning && queuedInputOpen)

  val currentLastContextBudget: ContextBudget?
    get() =
      task?.id?.takeIf { it in activeRunningIds }?.let { id ->
        liveContextBudgets[id] ?: lastContextBudget?.takeIf {
          liveContextBudgets.isEmpty() && activeRunningIds.singleOrNull() == id
        }
      }

  fun isTaskRunning(taskId: String?): Boolean =
    !taskId.isNullOrBlank() && taskId in activeRunningIds

  fun isTaskLaunching(projectId: String?, taskId: String?): Boolean =
    !projectId.isNullOrBlank() &&
      !taskId.isNullOrBlank() &&
      launchKeyToken(projectId, taskId) in launchingKeys

  fun hasRunningTaskInProject(projectId: String?): Boolean {
    if (projectId.isNullOrBlank()) return false
    if (runningProjects.values.any { it == projectId }) return true
    if (launchingKeys.any { it.startsWith("$projectId:") }) return true
    return tasks.any { it.projectId == projectId && isTaskRunning(it.id) } ||
      recentTasks.any { it.projectId == projectId && isTaskRunning(it.id) }
  }

  fun canDelete(t: Rows.Task) =
    !busy &&
      !projectLoading &&
      !isTaskRunning(t.id) &&
      !isTaskLaunching(t.projectId, t.id) &&
      t.state != "RUNNING"

  internal fun withRunState(
    runningIds: Set<String> = this.runningIds,
    runningProjects: Map<String, String> = this.runningProjects,
    launchingKeys: Set<String> = this.launchingKeys,
    phoneScreenOwnerId: String = this.phoneScreenOwnerId,
    queuedMessageCounts: Map<String, Int> = this.queuedMessageCounts,
    queuedInputOpenIds: Set<String> = this.queuedInputOpenIds,
    liveContextBudgets: Map<String, ContextBudget> = this.liveContextBudgets,
  ): WorkbenchUi {
    val currentId = task?.id
    val projectedRunning =
      when {
        currentId != null && currentId in runningIds -> currentId
        runningIds.isNotEmpty() -> runningIds.last()
        else -> ""
      }
    return copy(
      runningId = projectedRunning,
      runningIds = runningIds,
      stoppedMainIds = stoppedMainIds.intersect(runningIds),
      submittingIds = submittingIds.intersect(runningIds),
      runningProjects = runningProjects,
      launchingKeys = launchingKeys,
      phoneScreenOwnerId = phoneScreenOwnerId,
      queuedMessageCounts = queuedMessageCounts,
      queuedInputOpenIds = queuedInputOpenIds,
      liveContextBudgets = liveContextBudgets,
      queuedMessageCount = currentId?.let { queuedMessageCounts[it] } ?: 0,
      queuedInputOpen = currentId != null && currentId in queuedInputOpenIds,
      lastContextBudget = currentId?.takeIf { it in runningIds }?.let { liveContextBudgets[it] },
    )
  }

  internal fun projectVisibleRunState(): WorkbenchUi = withRunState()

  internal val composerKey
    get() = project?.let { DraftKey(it.id, task?.id.orEmpty()) }

  val resolvedWindow
    get() = resolveWindow(defaultPolicy)

  val contextPolicy
    get() = resolvedWindow.policy

  val contextTokens
    get() = usageTokens ?: ContextTokens.withOverhead(emptyList(), contextOverhead)

  val editorDirty: Boolean
    get() =
      !editorLoading &&
        !editorPaged &&
        editorPath.isNotBlank() &&
        (editorBaseline == null || editorText != editorBaseline)

  internal val fileRoot: String get() = editScope.workDir.ifBlank { project?.rootPath.orEmpty() }
  internal val fileScope: EditScope get() = EditScope(workDir = editScope.workDir)

  internal fun clearEditor() =
    copy(
      editorRoot = "",
      fromHit = false,
      hitError = null,
      resumeFile = "",
      editorPath = "",
      editorText = "",
      editorBaseline = null,
      editorProgress = null,
      editorLoading = false,
      editorPaged = false,
      editorFullAvailable = false,
      editorPageLine = 1,
      editorNextLine = 1,
      editorNextColumn = 1,
      editorHasMore = false,
    )

  // Keep global preferences and the running task handle, never the previous project's content.
  internal fun leaveWorkspace() =
    clearEditor()
      .copy(
        phoneAccess = PhoneAccess(),
        project = null,
        task = null,
        tasks = emptyList(),
        events = emptyList(),
        patches = emptyList(),
        files = emptyList(),
        references = emptyList(),
        targetGoal = "",
        goalPlan = emptyList(),
        planMode = false,
        persistentMode = false,
        draft = "",
        directoryPath = "",
        tab = 0,
        profileId = "",
        modelId = "",
        baseSystem = Agent.SYSTEM,
        queuedMessageCount = 0,
        queuedInputOpen = false,
        lastContextBudget = null,
        reviewPatchId = "",
        query = "",
        searchResult = null,
        workspaceSummary = "正在检查工作副本…",
        workspaceDiagnostics = "",
        projectLoading = false,
        workspacePartial = false,
        workspaceEmpty = false,
        workspaceRetryable = false,
        freshConversation = false,
        editScope = EditScope.EMPTY,
        turnDurations = emptyMap(),
      )
      .recountContext(local = null)
}
