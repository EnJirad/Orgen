package com.orqen.harness.swarm

/**
 * Token usage for one swarm agent.
 *
 * [contextWindowTokens] belongs to that agent's own model and is deliberately kept per-agent:
 * the team view must never add several context windows together and present the sum as if it
 * were one model's window.
 */
data class SwarmAgentUsage(
    val memberId: String,
    val label: String,
    val provider: String,
    val model: String,
    val contextWindowTokens: Long = 0L,
    val usedContextTokens: Long = 0L,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
    val requests: Int = 0,
) {
    val usagePercent: Int
        get() = if (contextWindowTokens <= 0L) 0
        else ((usedContextTokens.toDouble() / contextWindowTokens.toDouble()) * 100.0).toInt().coerceIn(0, 100)

    val cacheHitRate: Double?
        get() {
            val denominator = inputTokens + cacheReadTokens + cacheWriteTokens
            if (denominator <= 0L) return null
            if (cacheReadTokens <= 0L && cacheWriteTokens <= 0L) return null
            return (cacheReadTokens.toDouble() / denominator.toDouble()) * 100.0
        }
}

/**
 * Team-wide usage for the Context Inspector in swarms mode.
 *
 * Only additive quantities are totalled. Context window is intentionally absent from the totals:
 * it is a per-model property, and a "team context window" would be a fabricated number.
 */
data class SwarmTeamUsage(val agents: List<SwarmAgentUsage> = emptyList()) {
    val totalInputTokens: Long get() = agents.sumOf { it.inputTokens }
    val totalOutputTokens: Long get() = agents.sumOf { it.outputTokens }
    val totalCacheReadTokens: Long get() = agents.sumOf { it.cacheReadTokens }
    val totalCacheWriteTokens: Long get() = agents.sumOf { it.cacheWriteTokens }
    val totalRequests: Int get() = agents.sumOf { it.requests }

    val teamCacheHitRate: Double?
        get() {
            val denominator = totalInputTokens + totalCacheReadTokens + totalCacheWriteTokens
            if (denominator <= 0L) return null
            if (totalCacheReadTokens <= 0L && totalCacheWriteTokens <= 0L) return null
            return (totalCacheReadTokens.toDouble() / denominator.toDouble()) * 100.0
        }

    /** Highest single-agent pressure, which is the only honest team-level context signal. */
    val peakAgentUsagePercent: Int get() = agents.maxOfOrNull { it.usagePercent } ?: 0

    val hasAgents: Boolean get() = agents.isNotEmpty()
}
