package com.orqen.harness.data

import com.orqen.harness.model.AgentKind

/**
 * Repairs state left behind by the retired AiPASS provider.
 *
 * AiPASS was a planner/executor composite that ran on a WebView chat surface. It has been
 * removed permanently. A device that previously selected it still stores
 * `agent_kind = "aipass"`, an AiPASS provider profile, AiPASS session snapshots and an AiPASS
 * key-pool entry. Reading that state after the enum entry is gone would either crash the agent
 * registry or start the app with an agent that cannot run, so the selection is migrated before
 * any UI state is built.
 *
 * The cleanup is deliberately narrow: it touches only keys and credential pools that belong to
 * AiPASS. Sessions, cookies, profile data and credentials of every other provider are left
 * exactly as they are.
 */
object LegacyAiPassState {

    /** Stable agent id used by the removed provider. */
    const val LEGACY_AGENT_ID = "aipass"

    /** Credential-vault provider id used by the removed provider. */
    const val LEGACY_VAULT_PROVIDER_ID = "AIPASS"

    /** True when a stored agent id refers to the removed provider (case-insensitive). */
    fun isLegacyAgentId(value: String?): Boolean =
        value?.trim()?.equals(LEGACY_AGENT_ID, ignoreCase = true) == true

    /**
     * Replacement agent id for a saved selection, or null when [stored] is already usable.
     * Claude Code is the historical default and is always present in the registry.
     */
    fun repairedAgentId(stored: String?): String? =
        if (isLegacyAgentId(stored)) AgentKind.CLAUDE_CODE.stableId else null

    /**
     * True only for preference keys that the AiPASS provider owned:
     * - `aipass_provider_config`, `aipass_session_*`
     * - `provider_aipass_*` (per-agent provider profile written by `providerPrefix`)
     * - `agent_conversation_*aipass*` (per-agent conversation ids)
     */
    fun isAiPassDataKey(key: String): Boolean =
        key.startsWith("aipass_") ||
            key.startsWith("provider_aipass_") ||
            (key.startsWith("agent_conversation_") && key.contains(LEGACY_AGENT_ID, ignoreCase = true))

    /** Credential pools that belonged to AiPASS and must be deleted from the vault. */
    fun vaultProviderIds(): List<String> = listOf(LEGACY_VAULT_PROVIDER_ID, LEGACY_AGENT_ID)
}
