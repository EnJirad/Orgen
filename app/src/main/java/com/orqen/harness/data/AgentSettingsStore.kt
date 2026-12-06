package com.orqen.harness.data

import com.orqen.harness.intelligence.ContextSettingsSnapshot
import com.orqen.harness.runtime.PermissionCategory
import com.orqen.harness.runtime.PermissionMode
import com.orqen.harness.runtime.PermissionPolicy
import com.orqen.harness.runtime.RememberedApproval
import org.json.JSONObject

/**
 * Typed access to the coding-settings preferences: context limits, permission
 * modes, remembered approvals and resume prompts.
 *
 * Everything here is persisted, so a settings change survives a restart and is
 * read back by the runtime instead of only being displayed.
 */
class AgentSettingsStore(private val preferences: AppPreferences) {

    // ---------------------------------------------------------------- context

    fun contextSettings(): ContextSettingsSnapshot =
        ContextSettingsSnapshot.fromJson(preferences.contextSettingsJson)

    fun saveContextSettings(snapshot: ContextSettingsSnapshot) {
        preferences.contextSettingsJson = snapshot.toJson().toString()
    }

    // ------------------------------------------------------------- permission

    var defaultPermissionMode: PermissionMode
        get() = PermissionMode.fromId(preferences.permissionMode)
        set(value) { preferences.permissionMode = value.id }

    private fun sessionOverrides(): Map<String, PermissionMode> {
        val raw = preferences.permissionModeOverridesJson
        if (raw.isBlank()) return emptyMap()
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return root.keys().asSequence().mapNotNull { key ->
            val mode = PermissionMode.entries.firstOrNull { it.id == root.optString(key) } ?: return@mapNotNull null
            key to mode
        }.toMap()
    }

    /** Mode selected for this chat, or null when the chat inherits the default. */
    fun sessionPermissionMode(chatKey: String): PermissionMode? =
        sessionOverrides()[chatKey]

    /** The mode actually in force for a chat. */
    fun effectivePermissionMode(chatKey: String): PermissionMode =
        sessionPermissionMode(chatKey) ?: defaultPermissionMode

    fun setSessionPermissionMode(chatKey: String, mode: PermissionMode?) {
        if (chatKey.isBlank()) return
        val next = sessionOverrides().toMutableMap()
        if (mode == null) next.remove(chatKey) else next[chatKey] = mode
        preferences.permissionModeOverridesJson = JSONObject().also { out ->
            next.forEach { (key, value) -> out.put(key, value.id) }
        }.toString()
    }

    // -------------------------------------------------------------- approvals

    fun approvals(): List<RememberedApproval> = RememberedApproval.decode(preferences.permissionApprovalsJson)

    fun approvalsFor(projectId: String): List<RememberedApproval> =
        approvals().filter { it.projectId == projectId }

    fun rememberApproval(projectId: String, category: PermissionCategory, scopeKey: String) {
        if (projectId.isBlank()) return
        // Package installs are never remembered; they must be approved each time.
        if (category == PermissionCategory.PACKAGE_INSTALL) return
        val current = approvals()
        if (current.any { it.projectId == projectId && it.category == category && it.scopeKey == scopeKey }) return
        val next = current + RememberedApproval(projectId, category, scopeKey)
        preferences.permissionApprovalsJson = RememberedApproval.encode(next)
    }

    fun revokeApproval(projectId: String, category: PermissionCategory, scopeKey: String) {
        val next = approvals().filterNot {
            it.projectId == projectId && it.category == category && it.scopeKey == scopeKey
        }
        preferences.permissionApprovalsJson = RememberedApproval.encode(next)
    }

    fun clearProjectApprovals(projectId: String) {
        preferences.permissionApprovalsJson = RememberedApproval.encode(
            approvals().filterNot { it.projectId == projectId },
        )
    }

    fun clearAllApprovals() {
        preferences.permissionApprovalsJson = ""
    }

    /** Policy for one chat, already carrying that project's approvals. */
    fun policyFor(chatKey: String, projectId: String): PermissionPolicy =
        PermissionPolicy(effectivePermissionMode(chatKey), approvalsFor(projectId))

    // ----------------------------------------------------------- resume prompt

    var resumePrompt: String
        get() = preferences.resumePrompt
        set(value) { preferences.resumePrompt = value }

    /** The prompt in force when no chat-specific prompt is set. */
    fun globalResumePrompt(): String =
        resumePrompt.ifBlank { ResumePromptDefaults.BUILT_IN }

    /** The resume prompt for a chat: chat-specific, else custom global, else built-in. */
    fun resumePromptFor(chatKey: String): String {
        val override = chatResumePrompt(chatKey)
        return when {
            override != null && override.isNotBlank() -> override
            else -> globalResumePrompt()
        }
    }

    private fun chatPromptOverrides(): Map<String, String> {
        val raw = preferences.resumePromptOverridesJson
        if (raw.isBlank()) return emptyMap()
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return root.keys().asSequence()
            .mapNotNull { key -> root.optString(key).takeIf { it.isNotBlank() }?.let { key to it } }
            .toMap()
    }

    fun chatResumePrompt(chatKey: String): String? =
        if (chatKey.isBlank()) null else chatPromptOverrides()[chatKey]

    fun setChatResumePrompt(chatKey: String, prompt: String?) {
        if (chatKey.isBlank()) return
        val next = chatPromptOverrides().toMutableMap()
        if (prompt.isNullOrBlank()) next.remove(chatKey) else next[chatKey] = prompt
        preferences.resumePromptOverridesJson = JSONObject().also { out ->
            next.forEach { (key, value) -> out.put(key, value) }
        }.toString()
    }

    // ------------------------------------------------------- run resilience

    /**
     * Policy the resume supervisor uses for a run that stopped for a transient
     * reason. Persisted, so the behaviour survives a restart.
     */
    fun autoResumePolicy(): com.orqen.harness.runtime.AutoResumePolicy =
        com.orqen.harness.runtime.AutoResumePolicy(
            enabled = preferences.autoResumeEnabled,
            maxAttempts = preferences.autoResumeMaxAttempts.coerceIn(0, 50),
        )

    var autoResumeEnabled: Boolean
        get() = preferences.autoResumeEnabled
        set(value) { preferences.autoResumeEnabled = value }

    var autoResumeMaxAttempts: Int
        get() = preferences.autoResumeMaxAttempts
        set(value) { preferences.autoResumeMaxAttempts = value }

    var runRecoveryMaxAttempts: Int
        get() = preferences.runRecoveryMaxAttempts
        set(value) { preferences.runRecoveryMaxAttempts = value }

    var agentMaxTurns: Int
        get() = preferences.agentMaxTurns
        set(value) { preferences.agentMaxTurns = value }
}

/** Prompts Orqen uses when resuming interrupted work. */
object ResumePromptDefaults {
    /**
     * Built-in resume prompt.
     *
     * It states that finished tool results are authoritative so a resumed agent inspects
     * reality instead of repeating an operation that already succeeded, and it removes the
     * habit that made continuations useless: the agent stopping to report the interruption
     * and ask whether to carry on. A continuation exists to finish the work, so a problem in
     * the way is something to diagnose and fix, not a reason to wait for the user.
     */
    const val BUILT_IN =
        "Resume the interrupted task from saved progress. Completed tool results are authoritative. " +
            "Inspect uncertain outcomes before further actions; do not repeat completed operations. " +
            "If the previous attempt stopped because of an error, work out what caused it, fix it, " +
            "and carry on. Do not stop to report the interruption or to ask whether to continue: " +
            "continue until the task is actually finished. Only ask the user when a decision is " +
            "genuinely theirs to make (a missing credential, a destructive action, or a product " +
            "choice); anything you can verify or repair yourself, do it and keep going."
}
