package dev.andcode.core

import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

enum class RouteStrategy {
 PRIORITY,
 ROUND_ROBIN;

 fun title(): String = when (this) {
  PRIORITY -> "优先级故障转移"
  ROUND_ROBIN -> "轮询负载均衡"
 }

 fun shortTitle(): String = when (this) {
  PRIORITY -> "优先级"
  ROUND_ROBIN -> "轮询"
 }
}

object RouteGroupIds {
 const val PREFIX = "route:"
 fun isRoute(id: String): Boolean = id.startsWith(PREFIX) && id.length > PREFIX.length
 fun toProfileId(groupId: String): String = if (isRoute(groupId)) groupId else PREFIX + groupId.trim()
 fun groupId(profileId: String): String = profileId.removePrefix(PREFIX)
}

data class RouteTargetSpec(
 val profileId: String,
 val model: String,
 val reasoningEffort: String = "",
 val enabled: Boolean = true,
) {
 init {
  ReasoningEffort.validate(reasoningEffort)
 }
}

data class RouteGroupSpec(
 val id: String,
 val name: String,
 val strategy: RouteStrategy = RouteStrategy.PRIORITY,
 val stickySession: Boolean = true,
 val cooldownSeconds: Int = DEFAULT_COOLDOWN_SECONDS,
 val targets: List<RouteTargetSpec> = emptyList(),
) {
 init {
  require(id.isNotBlank()) { "路由组 ID 不能为空" }
  require(name.trim().isNotEmpty()) { "路由组名称不能为空" }
  require(cooldownSeconds in MIN_COOLDOWN_SECONDS..MAX_COOLDOWN_SECONDS) {
   "冷却时长须为 ${MIN_COOLDOWN_SECONDS}–${MAX_COOLDOWN_SECONDS} 秒"
  }
 }

 val enabledTargets: List<RouteTargetSpec> get() = targets.filter { it.enabled && it.profileId.isNotBlank() && it.model.isNotBlank() }

 companion object {
  const val DEFAULT_COOLDOWN_SECONDS = 60
  const val MIN_COOLDOWN_SECONDS = 5
  const val MAX_COOLDOWN_SECONDS = 3600
 }
}

data class RoleModelConfig(
 val targetId: String = "",
 val modelId: String = "",
 val reasoningEffort: String = "",
) {
 init {
  ReasoningEffort.validate(reasoningEffort)
 }
 val isFollowCurrent: Boolean get() = targetId.isBlank()
 val isRouteGroup: Boolean get() = RouteGroupIds.isRoute(targetId)
}

object RoleModelCodec {
 fun encode(config: RoleModelConfig): String = buildJsonObject {
  put("targetId", config.targetId.trim())
  put("modelId", config.modelId.trim())
  put("reasoningEffort", config.reasoningEffort.trim())
 }.toString()

 fun decode(raw: String): RoleModelConfig {
  if (raw.isBlank()) return RoleModelConfig()
  return runCatching {
   val obj = Json.parseToJsonElement(raw).jsonObject
   val targetId = obj.text("targetId").trim()
   val modelId = obj.text("modelId").trim()
   val effort = obj.text("reasoningEffort").trim().takeIf { it.isEmpty() || it in ReasoningEffort.allValues }.orEmpty()
   RoleModelConfig(targetId, modelId, effort)
  }.getOrDefault(RoleModelConfig())
 }
}

object RouteGroupCodec {
 fun encode(groups: List<RouteGroupSpec>): String = buildJsonArray {
  groups.forEach { group ->
   add(buildJsonObject {
    put("id", group.id)
    put("name", group.name.trim())
    put("strategy", group.strategy.name)
    put("stickySession", group.stickySession)
    put("cooldownSeconds", group.cooldownSeconds)
    put("targets", buildJsonArray {
     group.targets.forEach { target ->
      add(buildJsonObject {
       put("profileId", target.profileId)
       put("model", target.model)
       put("reasoningEffort", target.reasoningEffort)
       put("enabled", target.enabled)
      })
     }
    })
   })
  }
 }.toString()

 fun decode(raw: String): List<RouteGroupSpec> {
  if (raw.isBlank()) return emptyList()
  return runCatching {
   Json.parseToJsonElement(raw).jsonArray.mapNotNull { el ->
    val obj = el as? JsonObject ?: return@mapNotNull null
    val id = obj.text("id").trim()
    val name = obj.text("name").trim()
    if (id.isBlank() || name.isBlank()) return@mapNotNull null
    val strategy = runCatching { RouteStrategy.valueOf(obj.text("strategy", RouteStrategy.PRIORITY.name)) }
     .getOrDefault(RouteStrategy.PRIORITY)
    val sticky = (obj["stickySession"] as? JsonPrimitive)?.booleanOrNull ?: true
    val cooldown = ((obj["cooldownSeconds"] as? JsonPrimitive)?.intOrNull ?: RouteGroupSpec.DEFAULT_COOLDOWN_SECONDS)
     .coerceIn(RouteGroupSpec.MIN_COOLDOWN_SECONDS, RouteGroupSpec.MAX_COOLDOWN_SECONDS)
    val targets = obj.array("targets").mapNotNull { item ->
     val t = item as? JsonObject ?: return@mapNotNull null
     val profileId = t.text("profileId").trim()
     val model = t.text("model").trim()
     if (profileId.isBlank() || model.isBlank()) return@mapNotNull null
     val effort = t.text("reasoningEffort").trim().takeIf { it.isEmpty() || it in ReasoningEffort.allValues }.orEmpty()
     val enabled = (t["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true
     RouteTargetSpec(profileId, model, effort, enabled)
    }
    RouteGroupSpec(id, name, strategy, sticky, cooldown, targets)
   }.distinctBy { it.id }
  }.getOrDefault(emptyList())
 }
}

data class RoutePlan(
 val groupId: String,
 val groupName: String,
 val strategy: RouteStrategy = RouteStrategy.PRIORITY,
 val stickySession: Boolean = true,
 val cooldownSeconds: Int = RouteGroupSpec.DEFAULT_COOLDOWN_SECONDS,
 val targets: List<ApiConfig>,
 val stickyKey: String = "",
)

data class RouteNodeHealth(
 val cooldownUntilMs: Long = 0L,
 val consecutiveFailures: Int = 0,
 val lastError: String = "",
 val lastSuccessMs: Long = 0L,
) {
 fun coolingDown(now: Long): Boolean = cooldownUntilMs > now
 fun remainingMillis(now: Long): Long = (cooldownUntilMs - now).coerceAtLeast(0L)
}

data class RouteWave(
 val candidates: List<ApiConfig>,
 val allCoolingDown: Boolean,
 val earliestReadyInMillis: Long,
)

/**
 * Shared Magpie-style provider pool health tracker:
 * - Tracks per-node cooldowns across concurrent conversations and parallel subagents.
 * - Supports PRIORITY (ordered failover) and ROUND_ROBIN (load-balanced across healthy nodes).
 * - Preserves per-session/subagent stickiness while the bound node remains healthy for prompt caching.
 */
class RouteHealthRegistry(private val clock: () -> Long = System::currentTimeMillis) {
 private val health = ConcurrentHashMap<String, RouteNodeHealth>()
 private val rrCursors = ConcurrentHashMap<String, AtomicInteger>()
 private val stickyOwners = ConcurrentHashMap<String, String>()

 fun nodeKey(groupId: String, profileId: String, model: String, protocol: Protocol): String =
  "$groupId|$profileId|$model|${protocol.name}"

 fun nodeKey(groupId: String, target: ApiConfig): String =
  nodeKey(groupId, target.id, target.model, target.protocol)

 fun stickyTargetKey(plan: RoutePlan): String? =
  if (plan.stickySession && plan.stickyKey.isNotBlank()) stickyOwners["${plan.groupId}|${plan.stickyKey}"] else null

 fun status(groupId: String, profileId: String, model: String, protocol: Protocol): RouteNodeHealth =
  health[nodeKey(groupId, profileId, model, protocol)] ?: RouteNodeHealth()

 fun coolingCount(group: RouteGroupSpec, protocolsByProfile: Map<String, Protocol>): Int {
  val now = clock()
  return group.enabledTargets.count { t ->
   val proto = protocolsByProfile[t.profileId] ?: return@count false
   status(group.id, t.profileId, t.model, proto).coolingDown(now)
  }
 }

 fun pickWave(plan: RoutePlan): RouteWave {
  val targets = plan.targets
  if (targets.isEmpty()) return RouteWave(emptyList(), allCoolingDown = false, earliestReadyInMillis = 0L)
  val now = clock()
  val healthy = mutableListOf<ApiConfig>()
  val cooling = mutableListOf<Pair<ApiConfig, Long>>()
  for (target in targets) {
   val state = health[nodeKey(plan.groupId, target)]
   if (state != null && state.coolingDown(now)) cooling += target to state.cooldownUntilMs
   else healthy += target
  }
  val stickySlot = if (plan.stickySession && plan.stickyKey.isNotBlank()) "${plan.groupId}|${plan.stickyKey}" else null
  val stickyKey = stickySlot?.let { stickyOwners[it] }
  if (healthy.isNotEmpty()) {
   val ordered = when (plan.strategy) {
    RouteStrategy.PRIORITY -> {
     if (stickyKey != null) {
      val idx = healthy.indexOfFirst { nodeKey(plan.groupId, it) == stickyKey }
      if (idx > 0) listOf(healthy[idx]) + healthy.filterIndexed { i, _ -> i != idx } else healthy.toList()
     } else healthy.toList()
    }
    RouteStrategy.ROUND_ROBIN -> {
     val stickyIdx = if (stickyKey != null) healthy.indexOfFirst { nodeKey(plan.groupId, it) == stickyKey } else -1
     if (stickyIdx >= 0) {
      buildList(healthy.size) {
       for (offset in healthy.indices) add(healthy[(stickyIdx + offset) % healthy.size])
      }
     } else {
      val cursor = rrCursors.computeIfAbsent(plan.groupId) { AtomicInteger(0) }
      val start = Math.floorMod(cursor.getAndIncrement(), healthy.size)
      buildList(healthy.size) {
       for (offset in healthy.indices) add(healthy[(start + offset) % healthy.size])
      }
     }
    }
   }
   return RouteWave(ordered, allCoolingDown = false, earliestReadyInMillis = 0L)
  }
  val sortedCooling = cooling.sortedBy { it.second }
  val earliestWait = (sortedCooling.first().second - now).coerceAtLeast(0L)
  return RouteWave(sortedCooling.map { it.first }, allCoolingDown = true, earliestReadyInMillis = earliestWait)
 }

 fun recordSuccess(plan: RoutePlan, target: ApiConfig) {
  val now = clock()
  val key = nodeKey(plan.groupId, target)
  health[key] = RouteNodeHealth(cooldownUntilMs = 0L, consecutiveFailures = 0, lastError = "", lastSuccessMs = now)
  if (plan.stickySession && plan.stickyKey.isNotBlank()) {
   if (stickyOwners.size > MAX_STICKY_ENTRIES) stickyOwners.clear()
   stickyOwners["${plan.groupId}|${plan.stickyKey}"] = key
  }
 }

 fun recordFailure(plan: RoutePlan, target: ApiConfig, failure: ApiFailure): Long {
  if (failure.contextLimit || failure.sizeLimit) return 0L
  val now = clock()
  val key = nodeKey(plan.groupId, target)
  val prev = health[key]
  val count = (prev?.consecutiveFailures ?: 0) + 1
  val baseMs = plan.cooldownSeconds.coerceIn(RouteGroupSpec.MIN_COOLDOWN_SECONDS, RouteGroupSpec.MAX_COOLDOWN_SECONDS) * 1000L
  val cooldownMs = when {
   failure.kind == FailureKind.RATE_LIMIT ->
    maxOf(failure.retryAfterMillis ?: 0L, baseMs).coerceAtMost(MAX_FAILURE_COOLDOWN_MS)
   failure.kind == FailureKind.AUTH || failure.statusCode == 402 ->
    maxOf(baseMs, HARD_FAILURE_COOLDOWN_MS).coerceAtMost(MAX_FAILURE_COOLDOWN_MS)
   failure.kind == FailureKind.MODEL || failure.kind == FailureKind.ADDRESS ->
    maxOf(baseMs, HARD_FAILURE_COOLDOWN_MS).coerceAtMost(MAX_FAILURE_COOLDOWN_MS)
   else -> {
    val multiplier = 1L shl (count - 1).coerceIn(0, 3)
    (baseMs * multiplier).coerceAtMost(TRANSIENT_COOLDOWN_CAP_MS)
   }
  }
  val reason = target.redact(failure.message.orEmpty()).wholePrefix(160)
  health[key] = RouteNodeHealth(
   cooldownUntilMs = now + cooldownMs,
   consecutiveFailures = count,
   lastError = reason,
   lastSuccessMs = prev?.lastSuccessMs ?: 0L,
  )
  if (plan.stickySession && plan.stickyKey.isNotBlank()) {
   val slot = "${plan.groupId}|${plan.stickyKey}"
   if (stickyOwners[slot] == key) stickyOwners.remove(slot)
  }
  return cooldownMs
 }

 fun resetGroup(groupId: String) {
  val prefix = "$groupId|"
  health.keys.removeIf { it.startsWith(prefix) }
  stickyOwners.keys.removeIf { it.startsWith(prefix) }
  rrCursors.remove(groupId)
 }

 fun resetAll() {
  health.clear()
  stickyOwners.clear()
  rrCursors.clear()
 }

 companion object {
  private const val HARD_FAILURE_COOLDOWN_MS = 300_000L
  private const val TRANSIENT_COOLDOWN_CAP_MS = 600_000L
  private const val MAX_FAILURE_COOLDOWN_MS = 1_800_000L
  private const val MAX_STICKY_ENTRIES = 256
  val default: RouteHealthRegistry = RouteHealthRegistry()
 }
}
