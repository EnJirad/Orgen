package com.orqen.harness.swarm

import org.json.JSONArray
import org.json.JSONObject

/**
 * JSON codec for persisted swarm settings.
 *
 * Kept out of the UI and out of Android types so the round-trip can be unit tested: settings that
 * silently lose a field on restart would be worse than not persisting them at all.
 */
object SwarmConfigCodec {

    fun toJson(config: SwarmConfig): JSONObject = JSONObject().apply {
        put("chatId", config.chatId)
        put("enabled", config.enabled)
        put("modelMode", config.modelMode.storageId)
        put("assignment", config.assignment.storageId)
        config.leadMemberId?.let { put("leadMemberId", it) }
        put("budget", JSONObject().apply {
            put("maxParallelism", config.budget.maxParallelism)
            config.budget.maxTokenBudget?.let { put("maxTokenBudget", it) }
            config.budget.maxCostUsdBudget?.let { put("maxCostUsdBudget", it) }
        })
        put("members", JSONArray().apply {
            config.members.forEach { member ->
                put(JSONObject().apply {
                    put("id", member.id)
                    put("role", member.role.name)
                    put("name", member.name)
                    put("providerLabel", member.providerLabel)
                    put("providerKind", member.providerKind)
                    put("model", member.model)
                    put("brief", member.brief)
                })
            }
        })
        put("updatedAtMillis", config.updatedAtMillis)
    }

    fun fromJson(json: JSONObject): SwarmConfig {
        val members = mutableListOf<SwarmMember>()
        json.optJSONArray("members")?.let { array ->
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                members += SwarmMember(
                    id = item.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
                    role = runCatching { SwarmRole.valueOf(item.optString("role")) }.getOrDefault(SwarmRole.WORKER),
                    name = item.optString("name"),
                    providerLabel = item.optString("providerLabel"),
                    providerKind = item.optString("providerKind"),
                    model = item.optString("model"),
                    brief = item.optString("brief"),
                )
            }
        }
        val budget = json.optJSONObject("budget")
        return SwarmConfig(
            chatId = json.optString("chatId"),
            enabled = json.optBoolean("enabled", false),
            modelMode = SwarmModelMode.fromStorage(json.optString("modelMode")),
            assignment = SwarmTaskAssignment.fromStorage(json.optString("assignment")),
            leadMemberId = json.optString("leadMemberId").takeIf(String::isNotBlank),
            members = members,
            budget = SwarmBudget(
                maxParallelism = budget?.optInt("maxParallelism", SwarmBudget.DEFAULT_PARALLELISM)
                    ?: SwarmBudget.DEFAULT_PARALLELISM,
                maxTokenBudget = budget?.takeIf { it.has("maxTokenBudget") }?.optLong("maxTokenBudget"),
                maxCostUsdBudget = budget?.takeIf { it.has("maxCostUsdBudget") }?.optDouble("maxCostUsdBudget"),
            ),
            updatedAtMillis = json.optLong("updatedAtMillis", 0L),
        )
    }
}

/**
 * Applies the settings sheet's edits to a config without losing the chat identity or the
 * last-updated stamp semantics.
 */
object SwarmConfigEditor {

    /** Ensures a config always has a lead and a stable worker count, whatever the UI sends. */
    fun normalize(config: SwarmConfig, nowMillis: Long = System.currentTimeMillis()): SwarmConfig {
        val members = config.members.toMutableList()
        if (members.none { it.isLead }) {
            val first = members.firstOrNull()
            if (first != null) {
                val index = members.indexOf(first)
                members[index] = first.copy(role = SwarmRole.LEAD)
            }
        }
        val lead = members.firstOrNull { it.isLead }
        return config.copy(
            members = members,
            leadMemberId = config.leadMemberId?.takeIf { id -> members.any { it.id == id && it.isLead } } ?: lead?.id,
            budget = config.budget.copy(
                maxParallelism = config.budget.maxParallelism.coerceIn(1, SwarmBudget.MAX_PARALLELISM),
            ),
            updatedAtMillis = nowMillis,
        )
    }

    /**
     * Grows or shrinks the worker list to [workerCount], keeping the lead in place and preserving
     * existing worker settings so changing the count does not wipe someone's model choice.
     */
    fun withWorkerCount(
        config: SwarmConfig,
        workerCount: Int,
        template: SwarmMember,
        nowMillis: Long = System.currentTimeMillis(),
    ): SwarmConfig {
        val target = workerCount.coerceIn(1, SwarmBudget.MAX_PARALLELISM)
        val lead = config.members.firstOrNull { it.isLead }
        val existingWorkers = config.members.filter { it.role == SwarmRole.WORKER }
        val workers = (0 until target).map { index ->
            existingWorkers.getOrNull(index) ?: template.copy(
                id = java.util.UUID.randomUUID().toString(),
                role = SwarmRole.WORKER,
                name = template.name.ifBlank { "Worker ${index + 1}" },
                brief = "",
            )
        }
        val members = listOfNotNull(lead) + workers
        return normalize(config.copy(members = members), nowMillis)
    }
}
