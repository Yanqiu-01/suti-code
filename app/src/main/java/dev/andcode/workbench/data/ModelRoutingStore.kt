package dev.andcode.workbench.data

import android.content.Context
import androidx.core.content.edit
import dev.andcode.core.ReasoningEffort
import dev.andcode.core.RoleModelCodec
import dev.andcode.core.RoleModelConfig
import dev.andcode.core.RouteGroupCodec
import dev.andcode.core.RouteGroupIds
import dev.andcode.core.RouteGroupSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

internal class ModelRoutingStore(context: Context) {
  private val prefs = context.getSharedPreferences("model-routing", Context.MODE_PRIVATE)

  @Synchronized
  fun routeGroups(): List<RouteGroupSpec> =
    RouteGroupCodec.decode(prefs.getString(KEY_ROUTE_GROUPS, "").orEmpty())

  @Synchronized
  fun saveRouteGroups(groups: List<RouteGroupSpec>) {
    prefs.edit { putString(KEY_ROUTE_GROUPS, RouteGroupCodec.encode(groups)) }
  }

  @Synchronized
  fun upsertRouteGroup(spec: RouteGroupSpec): List<RouteGroupSpec> {
    val current = routeGroups().toMutableList()
    val idx = current.indexOfFirst { it.id == spec.id }
    if (idx >= 0) current[idx] = spec else current.add(0, spec)
    saveRouteGroups(current)
    return current
  }

  @Synchronized
  fun deleteRouteGroup(groupId: String): List<RouteGroupSpec> {
    val updated = routeGroups().filterNot { it.id == groupId }
    saveRouteGroups(updated)
    val routeProfileId = RouteGroupIds.toProfileId(groupId)
    if (compactionModel().targetId == routeProfileId) saveCompactionModel(RoleModelConfig())
    if (subagentModel().targetId == routeProfileId) saveSubagentModel(RoleModelConfig())
    val efforts = routeEfforts().toMutableMap()
    if (efforts.remove(groupId) != null) saveRouteEfforts(efforts)
    return updated
  }

  @Synchronized
  fun removeProfile(profileId: String): List<RouteGroupSpec> {
    val updated =
      routeGroups().map { group ->
        val kept = group.targets.filterNot { it.profileId == profileId }
        if (kept.size == group.targets.size) group else group.copy(targets = kept)
      }
    saveRouteGroups(updated)
    if (compactionModel().targetId == profileId) saveCompactionModel(RoleModelConfig())
    if (subagentModel().targetId == profileId) saveSubagentModel(RoleModelConfig())
    return updated
  }

  @Synchronized
  fun compactionModel(): RoleModelConfig =
    RoleModelCodec.decode(prefs.getString(KEY_COMPACTION_MODEL, "").orEmpty())

  @Synchronized
  fun saveCompactionModel(config: RoleModelConfig) {
    prefs.edit {
      if (config.isFollowCurrent) remove(KEY_COMPACTION_MODEL)
      else putString(KEY_COMPACTION_MODEL, RoleModelCodec.encode(config))
    }
  }

  @Synchronized
  fun subagentModel(): RoleModelConfig =
    RoleModelCodec.decode(prefs.getString(KEY_SUBAGENT_MODEL, "").orEmpty())

  @Synchronized
  fun saveSubagentModel(config: RoleModelConfig) {
    prefs.edit {
      if (config.isFollowCurrent) remove(KEY_SUBAGENT_MODEL)
      else putString(KEY_SUBAGENT_MODEL, RoleModelCodec.encode(config))
    }
  }

  @Synchronized
  fun routeEfforts(): Map<String, String> {
    val raw = prefs.getString(KEY_ROUTE_EFFORTS, "").orEmpty()
    if (raw.isBlank()) return emptyMap()
    return runCatching {
      val obj = Json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching emptyMap()
      buildMap {
        for ((k, v) in obj) {
          val effort = (v as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
          if (k.isNotBlank() && effort in ReasoningEffort.allValues) put(k, effort)
        }
      }
    }.getOrDefault(emptyMap())
  }

  @Synchronized
  fun saveRouteEffort(groupId: String, effort: String): Map<String, String> {
    ReasoningEffort.validate(effort)
    val next = routeEfforts().toMutableMap()
    if (effort.isBlank()) next.remove(groupId) else next[groupId] = effort
    saveRouteEfforts(next)
    return next
  }

  private fun saveRouteEfforts(efforts: Map<String, String>) {
    prefs.edit {
      if (efforts.isEmpty()) remove(KEY_ROUTE_EFFORTS)
      else putString(KEY_ROUTE_EFFORTS, buildJsonObject { efforts.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }.toString())
    }
  }

  companion object {
    private const val KEY_ROUTE_GROUPS = "route.groups.v1"
    private const val KEY_COMPACTION_MODEL = "role.compaction.v1"
    private const val KEY_SUBAGENT_MODEL = "role.subagent.v1"
    private const val KEY_ROUTE_EFFORTS = "route.efforts.v1"
  }
}
