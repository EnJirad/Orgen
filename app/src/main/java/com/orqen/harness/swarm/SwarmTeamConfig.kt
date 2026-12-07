package com.orqen.harness.swarm

import java.util.UUID

/**
 * How much of the team the user controls.
 *
 * AUTO and HYBRID are not cosmetic: they change who is allowed to write the member list, and in
 * HYBRID the user's locked members survive an automatic re-plan.
 */
enum class SwarmTeamMode(val storageId: String) {
    /** The lead picks the agents, providers, models and roles from what is connected. */
    AUTO("auto"),

    /** Only the user writes the team; the lead may plan tasks but not invent members. */
    MANUAL("manual"),

    /** The user pins some agents; the lead fills in the rest without touching locked ones. */
    HYBRID("hybrid"),
    ;

    companion object {
        fun fromStorage(value: String?): SwarmTeamMode =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase() } ?: MANUAL
    }
}

/** Where a team configuration came from, and therefore which one wins. */
enum class SwarmConfigScope(val storageId: String, val priority: Int) {
    GLOBAL_DEFAULT("global", 0),
    PROJECT("project", 1),
    CHAT("chat", 2),
    ;

    companion object {
        fun fromStorage(value: String?): SwarmConfigScope =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase() } ?: CHAT
    }
}

/**
 * Functional role of an agent.
 *
 * [canWriteCode] is the important field: it is what separates an agent that can really change
 * the workspace from one that is only able to write prose. Only roles with a runtime session can
 * set it, so a planner running on a chat-completion provider is never reported as having edited
 * files.
 */
enum class SwarmWorkRole(
    val storageId: String,
    val displayName: String,
    val canWriteCode: Boolean,
    val defaultTools: Set<String> = emptySet(),
) {
    LEAD("lead", "Lead", canWriteCode = true, defaultTools = setOf("read", "edit", "bash")),
    PLANNER("planner", "Planner", canWriteCode = false),
    RESEARCHER("researcher", "Researcher", canWriteCode = false, defaultTools = setOf("read", "web")),
    DEVELOPER("developer", "Developer", canWriteCode = true, defaultTools = setOf("read", "edit", "bash")),
    DEBUGGER("debugger", "Debugger", canWriteCode = true, defaultTools = setOf("read", "edit", "bash")),
    REVIEWER("reviewer", "Reviewer", canWriteCode = false, defaultTools = setOf("read")),
    TESTER("tester", "Tester", canWriteCode = true, defaultTools = setOf("read", "bash")),
    BROWSER("browser", "Browser Agent", canWriteCode = false, defaultTools = setOf("browser")),
    SECURITY_REVIEWER(
        "security_reviewer",
        "Security Reviewer",
        canWriteCode = false,
        defaultTools = setOf("read"),
    ),
    INTEGRATOR("integrator", "Integrator", canWriteCode = true, defaultTools = setOf("read", "edit", "bash", "git")),
    CUSTOM("custom", "Custom Agent", canWriteCode = false),
    ;

    companion object {
        fun fromStorage(value: String?): SwarmWorkRole =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase() } ?: CUSTOM
    }
}

/** A saved team the user can reuse across chats and projects. */
data class SwarmTeamPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val mode: SwarmTeamMode = SwarmTeamMode.MANUAL,
    val members: List<SwarmMember> = emptyList(),
    val leadMemberId: String? = null,
    val budget: SwarmBudget = SwarmBudget(),
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    val isUsable: Boolean get() = members.any { it.isLead } && members.size >= 2
}

/**
 * Turns presets into configurations and back.
 *
 * Kept free of storage so the settings screen, the chat path and the tests all use one truth.
 */
object SwarmTeamPresets {

    /** Snapshots the current team so it can be reused. */
    fun fromConfig(
        config: SwarmConfig,
        name: String,
        now: Long,
        presetId: String = UUID.randomUUID().toString(),
    ): SwarmTeamPreset = SwarmTeamPreset(
        id = presetId,
        name = name.trim().ifBlank { "Team" },
        mode = config.mode,
        members = config.members,
        leadMemberId = config.leadMemberId,
        budget = config.budget,
        createdAtMillis = now,
        updatedAtMillis = now,
    )

    /** Applies a preset to a chat, giving every member a fresh id so two chats never collide. */
    fun apply(preset: SwarmTeamPreset, chatId: String, now: Long): SwarmConfig {
        val remapped = preset.members.map { it.copy(id = UUID.randomUUID().toString()) }
        val leadIndex = preset.leadMemberId?.let { id -> preset.members.indexOfFirst { it.id == id } }
            ?: preset.members.indexOfFirst { it.isLead }
        return SwarmConfig(
            chatId = chatId,
            enabled = true,
            mode = preset.mode,
            members = remapped,
            leadMemberId = remapped.getOrNull(leadIndex)?.id ?: remapped.firstOrNull()?.id,
            budget = preset.budget,
            presetId = preset.id,
            updatedAtMillis = now,
        )
    }

    /** Copies a preset under a new name so editing one never changes the other. */
    fun duplicate(preset: SwarmTeamPreset, name: String, now: Long): SwarmTeamPreset = preset.copy(
        id = UUID.randomUUID().toString(),
        name = name.trim().ifBlank { "${preset.name} copy" },
        createdAtMillis = now,
        updatedAtMillis = now,
    )
}

/**
 * Merges the user's locked members with what an automatic planner proposed.
 *
 * In HYBRID mode a re-plan must never silently replace a member the user pinned. Locked members
 * are kept verbatim and the planner's suggestions fill the remaining slots.
 */
object SwarmTeamMerge {

    fun merge(userMembers: List<SwarmMember>, proposed: List<SwarmMember>, maxMembers: Int = 8): List<SwarmMember> {
        if (userMembers.isEmpty()) return proposed.take(maxMembers)
        val locked = userMembers.filter { it.locked }
        val unlocked = userMembers.filterNot { it.locked }
        // Keep the user's unlocked choices first, then fill with the planner's non-duplicates.
        val kept = (locked + unlocked).toMutableList()
        proposed.forEach { candidate ->
            if (kept.size >= maxMembers) return@forEach
            val duplicate = kept.any { it.workRole == candidate.workRole && it.providerKind == candidate.providerKind }
            if (!duplicate) kept += candidate
        }
        // The team must still have exactly one lead; the user's locked lead wins.
        val lead = kept.firstOrNull { it.isLead && it.locked }
            ?: kept.firstOrNull { it.isLead }
            ?: kept.first().copy(role = SwarmRole.LEAD)
        return kept.map { member ->
            if (member.id == lead.id) member.copy(role = SwarmRole.LEAD) else member.copy(role = SwarmRole.WORKER)
        }.take(maxMembers)
    }
}

/**
 * Resolves the effective configuration for a chat.
 *
 * A chat override beats a project override, which beats the global default. This is the only
 * place that ordering lives, so the settings screen and the run path cannot disagree.
 */
object SwarmConfigResolver {

    fun resolve(
        chat: SwarmConfig?,
        project: SwarmConfig?,
        global: SwarmConfig?,
    ): SwarmConfig? = chat ?: project ?: global

    /** True when the resolved config may actually run a team. */
    fun isRunnable(config: SwarmConfig?): Boolean = config?.isRunnable == true

    /**
     * Roles that can only ever produce text.
     *
     * Used by the UI to state plainly which agents cannot change the repository, instead of
     * implying every member writes code.
     */
    fun textOnlyMembers(config: SwarmConfig): List<SwarmMember> =
        config.members.filter { !it.canWriteCode || !it.runsInRuntime }
}
