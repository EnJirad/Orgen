package com.orqen.harness.data

import com.orqen.harness.model.AgentKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The retired AiPASS provider must never crash a device that had it selected.
 *
 * These tests pin the two halves of the migration contract:
 *  - a saved AiPASS selection is repaired to a supported agent, and
 *  - only AiPASS-owned keys and credential pools are touched. Sessions, project data and every
 *    other provider's preferences must survive untouched.
 */
class LegacyAiPassMigrationTest {

    @Test
    fun `a saved aipass selection is repaired to a supported agent`() {
        assertEquals(AgentKind.CLAUDE_CODE.stableId, LegacyAiPassState.repairedAgentId("aipass"))
        assertEquals(AgentKind.CLAUDE_CODE.stableId, LegacyAiPassState.repairedAgentId("AIPASS"))
        assertEquals(AgentKind.CLAUDE_CODE.stableId, LegacyAiPassState.repairedAgentId(" AiPass "))
    }

    @Test
    fun `a supported selection is left exactly as it is`() {
        assertNull(LegacyAiPassState.repairedAgentId(null))
        assertNull(LegacyAiPassState.repairedAgentId(""))
        assertNull(LegacyAiPassState.repairedAgentId("claude-code"))
        assertNull(LegacyAiPassState.repairedAgentId("deepseek-harness"))
        assertNull(LegacyAiPassState.repairedAgentId("antigravity"))
        // A near-miss must not be treated as AiPASS.
        assertNull(LegacyAiPassState.repairedAgentId("aipass2"))
    }

    @Test
    fun `only aipass owned preference keys are removed`() {
        assertTrue(LegacyAiPassState.isAiPassDataKey("aipass_provider_config"))
        assertTrue(LegacyAiPassState.isAiPassDataKey("aipass_session_snapshot"))
        assertTrue(LegacyAiPassState.isAiPassDataKey("provider_aipass_model"))
        assertTrue(LegacyAiPassState.isAiPassDataKey("agent_conversation_aipass"))

        // Another provider's profile, a project's data and general settings are not AiPASS data.
        assertFalse(LegacyAiPassState.isAiPassDataKey("provider_claude_code_model"))
        assertFalse(LegacyAiPassState.isAiPassDataKey("agent_conversation_claude-code"))
        assertFalse(LegacyAiPassState.isAiPassDataKey("project_workspace"))
        assertFalse(LegacyAiPassState.isAiPassDataKey("theme_mode"))
        assertFalse(LegacyAiPassState.isAiPassDataKey("browser_session_example_com"))
    }

    @Test
    fun `the vault cleanup targets only aipass credential pools`() {
        val pools = LegacyAiPassState.vaultProviderIds()
        assertTrue(LegacyAiPassState.LEGACY_VAULT_PROVIDER_ID in pools)
        assertEquals(pools.size, pools.toSet().size)
        // No other provider may be listed for deletion.
        pools.forEach { id ->
            assertEquals(LegacyAiPassState.LEGACY_AGENT_ID, id.lowercase())
        }
    }

    @Test
    fun `the removed provider id is not a live agent any more`() {
        // AgentKind must no longer contain AiPASS: this is what made a saved id crash the app.
        assertFalse(AgentKind.entries.any { LegacyAiPassState.isLegacyAgentId(it.stableId) })
    }
}
