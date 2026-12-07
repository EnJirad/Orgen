package com.orqen.harness.swarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for team modes, roles, presets and the locked-member merge.
 *
 * The rule these protect is that an automatic re-plan can never quietly throw away a choice the
 * user made by hand, and that a member which cannot write files is never described as able to.
 */
class SwarmTeamConfigTest {

    private fun member(
        id: String,
        role: SwarmRole = SwarmRole.WORKER,
        workRole: SwarmWorkRole = SwarmWorkRole.DEVELOPER,
        providerKind: String = SwarmProviderIds.of("CLAUDE_CODE"),
        locked: Boolean = false,
    ) = SwarmMember(
        id = id,
        name = id,
        role = role,
        providerLabel = id,
        providerKind = providerKind,
        model = "m",
        workRole = workRole,
        locked = locked,
    )

    private fun config(vararg members: SwarmMember, mode: SwarmTeamMode = SwarmTeamMode.MANUAL) = SwarmConfig(
        chatId = "chat-1",
        enabled = true,
        members = members.toList(),
        leadMemberId = members.firstOrNull()?.id,
        mode = mode,
    )

    @Test
    fun `mode round trips through storage and an unknown value falls back to manual`() {
        assertEquals(SwarmTeamMode.AUTO, SwarmTeamMode.fromStorage("AUTO"))
        assertEquals(SwarmTeamMode.HYBRID, SwarmTeamMode.fromStorage(" hybrid "))
        assertEquals(SwarmTeamMode.MANUAL, SwarmTeamMode.fromStorage(null))
        assertEquals(SwarmTeamMode.MANUAL, SwarmTeamMode.fromStorage("nonsense"))
    }

    @Test
    fun `a runtime-backed developer may write code and a chat-backed planner may not`() {
        val developer = member("dev", workRole = SwarmWorkRole.DEVELOPER)
        val planner = member(
            "plan",
            workRole = SwarmWorkRole.PLANNER,
            providerKind = SwarmProviderIds.of("OPENCODE_GO"),
        )

        assertTrue(developer.canWriteCode)
        assertTrue("a runtime session can edit files", developer.runsInRuntime)
        assertFalse(planner.canWriteCode)
        assertFalse(planner.runsInRuntime)
    }

    @Test
    fun `runtime ids are recognised in both spellings the app stores`() {
        // The settings screen stores SwarmProviderIds.of(...) while SwarmCapabilities uses the
        // bare stable id; both must be recognised as the same runtime.
        assertTrue(SwarmProviderIds.isAgentRuntime("claude-code"))
        assertTrue(SwarmProviderIds.isAgentRuntime(SwarmProviderIds.of("CLAUDE_CODE")))
        assertTrue(SwarmProviderIds.isAgentRuntime(SwarmProviderIds.of("deepseek_harness")))
        assertFalse(SwarmProviderIds.isAgentRuntime(SwarmProviderIds.of("OPENCODE_GO")))
    }

    @Test
    fun `a role default tool set is used until the user overrides it`() {
        val reviewer = member("rev", workRole = SwarmWorkRole.REVIEWER)
        assertEquals(SwarmWorkRole.REVIEWER.defaultTools, reviewer.effectiveTools)

        val overridden = reviewer.copy(allowedTools = setOf("read", "browser"))
        assertEquals(setOf("read", "browser"), overridden.effectiveTools)
    }

    @Test
    fun `text-only members are named explicitly so the UI cannot imply they wrote code`() {
        val team = config(
            member("lead", role = SwarmRole.LEAD, workRole = SwarmWorkRole.LEAD),
            member("dev", workRole = SwarmWorkRole.DEVELOPER),
            member("plan", workRole = SwarmWorkRole.PLANNER, providerKind = SwarmProviderIds.of("OPENCODE_GO")),
        )

        val textOnly = SwarmConfigResolver.textOnlyMembers(team).map { it.id }

        assertEquals(listOf("plan"), textOnly)
    }

    @Test
    fun `a preset captured from a team can be applied to another chat with new ids`() {
        val team = config(
            member("lead", role = SwarmRole.LEAD, workRole = SwarmWorkRole.LEAD),
            member("dev"),
            mode = SwarmTeamMode.AUTO,
        )
        val preset = SwarmTeamPresets.fromConfig(team, name = "Feature team", now = 100L)

        val applied = SwarmTeamPresets.apply(preset, chatId = "chat-2", now = 200L)

        assertEquals("chat-2", applied.chatId)
        assertEquals(SwarmTeamMode.AUTO, applied.mode)
        assertEquals(preset.id, applied.presetId)
        assertEquals(2, applied.members.size)
        assertTrue(applied.isRunnable)
        // Fresh ids keep two chats from sharing member identity.
        assertTrue(applied.members.none { it.id in team.members.map { m -> m.id } })
        // The lead is still the lead.
        assertEquals(applied.leadMemberId, applied.lead?.id)
        assertTrue(applied.lead?.isLead == true)
    }

    @Test
    fun `duplicating a preset leaves the original untouched`() {
        val team = config(member("lead", role = SwarmRole.LEAD), member("dev"))
        val original = SwarmTeamPresets.fromConfig(team, name = "Original", now = 1L)

        val copy = SwarmTeamPresets.duplicate(original, name = "Copy", now = 2L)

        assertNotEquals(original.id, copy.id)
        assertEquals("Copy", copy.name)
        assertEquals("Original", original.name)
        assertEquals(original.members, copy.members)
    }

    @Test
    fun `an empty preset name falls back instead of saving an unnamed team`() {
        val team = config(member("lead", role = SwarmRole.LEAD), member("dev"))

        assertEquals("Team", SwarmTeamPresets.fromConfig(team, name = "   ", now = 1L).name)
        val preset = SwarmTeamPresets.fromConfig(team, name = "Named", now = 1L)
        assertEquals("Named copy", SwarmTeamPresets.duplicate(preset, name = "", now = 2L).name)
    }

    @Test
    fun `hybrid mode keeps every locked member through an automatic re-plan`() {
        val lockedLead = member("lead", role = SwarmRole.LEAD, workRole = SwarmWorkRole.LEAD, locked = true)
        val lockedTester = member("tester", workRole = SwarmWorkRole.TESTER, locked = true)
        val proposed = listOf(
            member("p1", workRole = SwarmWorkRole.RESEARCHER, providerKind = SwarmProviderIds.of("OPENCODE_GO")),
            member("p2", workRole = SwarmWorkRole.REVIEWER),
        )

        val merged = SwarmTeamMerge.merge(listOf(lockedLead, lockedTester), proposed, maxMembers = 8)

        assertTrue("the locked lead survives", merged.any { it.id == "lead" })
        assertTrue("the locked tester survives", merged.any { it.id == "tester" })
        assertTrue("the lead fills the remaining slots", merged.any { it.workRole == SwarmWorkRole.REVIEWER })
        assertEquals("exactly one lead", 1, merged.count { it.isLead })
        assertEquals(lockedLead.id, merged.first { it.isLead }.id)
    }

    @Test
    fun `the merge never exceeds the member ceiling`() {
        val user = listOf(member("u1", role = SwarmRole.LEAD), member("u2"))
        val proposed = (1..10).map { index ->
            member("p$index", workRole = SwarmWorkRole.entries[index % SwarmWorkRole.entries.size])
        }

        val merged = SwarmTeamMerge.merge(user, proposed, maxMembers = 4)

        assertEquals(4, merged.size)
    }

    @Test
    fun `a re-plan does not add a second member with the same role and provider`() {
        val user = listOf(member("u1", role = SwarmRole.LEAD), member("u2", workRole = SwarmWorkRole.RESEARCHER))
        val duplicate = member("dup", workRole = SwarmWorkRole.RESEARCHER)

        val merged = SwarmTeamMerge.merge(user, listOf(duplicate), maxMembers = 8)

        assertFalse(merged.any { it.id == "dup" })
    }

    @Test
    fun `with no user configuration the proposal is adopted wholesale`() {
        val proposed = listOf(member("a", role = SwarmRole.LEAD), member("b"))

        val merged = SwarmTeamMerge.merge(emptyList(), proposed, maxMembers = 8)

        assertEquals(proposed.map { it.id }, merged.map { it.id })
    }

    @Test
    fun `a team with no lead still gets exactly one after merging`() {
        val user = listOf(member("u1"), member("u2"))

        val merged = SwarmTeamMerge.merge(user, emptyList(), maxMembers = 8)

        assertEquals(1, merged.count { it.isLead })
        assertEquals("u1", merged.first { it.isLead }.id)
    }

    @Test
    fun `configuration precedence is chat then project then global`() {
        val global = config(member("g", role = SwarmRole.LEAD), member("gw")).copy(chatId = "global")
        val project = config(member("p", role = SwarmRole.LEAD), member("pw")).copy(chatId = "project")
        val chat = config(member("c", role = SwarmRole.LEAD), member("cw")).copy(chatId = "chat")

        assertEquals(chat, SwarmConfigResolver.resolve(chat, project, global))
        assertEquals(project, SwarmConfigResolver.resolve(null, project, global))
        assertEquals(global, SwarmConfigResolver.resolve(null, null, global))
        assertEquals(null, SwarmConfigResolver.resolve(null, null, null))
    }

    @Test
    fun `a preset without a lead or with a single member is not usable`() {
        assertEquals(
            false,
            SwarmTeamPresets.fromConfig(config(member("only", role = SwarmRole.LEAD)), "solo", 1L).isUsable,
        )
        assertEquals(
            false,
            SwarmTeamPresets
                .fromConfig(config(member("a"), member("b")), "no lead", 1L)
                .isUsable,
        )
        assertEquals(
            true,
            SwarmTeamPresets
                .fromConfig(config(member("a", role = SwarmRole.LEAD), member("b")), "real", 1L)
                .isUsable,
        )
    }
}
