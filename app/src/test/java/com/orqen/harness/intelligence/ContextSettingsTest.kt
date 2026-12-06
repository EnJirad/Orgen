package com.orqen.harness.intelligence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Context limits must never exceed what the model can actually accept, and a
 * narrower scope must win over a broader one.
 */
class ContextSettingsTest {

    private val claude = "claude-sonnet-4-20250514"

    @Test
    fun `auto keeps the model capability`() {
        val resolved = ContextLimitResolver.resolve(claude, ContextSettingsSnapshot.DEFAULT)
        assertEquals(TelemetryModelCatalog.contextWindowForModel(claude), resolved.effectiveWindowTokens)
        assertEquals(resolved.modelWindowTokens, resolved.effectiveWindowTokens)
        assertFalse(resolved.clampedByModel)
    }

    @Test
    fun `a smaller preset lowers the effective window`() {
        val snapshot = ContextSettingsSnapshot(
            global = ContextLimitSettings(preset = ContextWindowPreset.K64.id),
        )
        val resolved = ContextLimitResolver.resolve(claude, snapshot)
        assertEquals(65_536L, resolved.effectiveWindowTokens)
        assertEquals(200_000L, resolved.modelWindowTokens)
        assertFalse(resolved.clampedByModel)
    }

    @Test
    fun `a preset larger than the model is clamped, never inflated`() {
        val snapshot = ContextSettingsSnapshot(
            global = ContextLimitSettings(preset = ContextWindowPreset.M2.id),
        )
        val resolved = ContextLimitResolver.resolve(claude, snapshot)
        assertEquals(200_000L, resolved.effectiveWindowTokens)
        assertTrue(resolved.clampedByModel)
    }

    @Test
    fun `custom tokens are honoured`() {
        val snapshot = ContextSettingsSnapshot(
            global = ContextLimitSettings(preset = ContextWindowPreset.CUSTOM.id, customWindowTokens = 30_000L),
        )
        assertEquals(30_000L, ContextLimitResolver.resolve(claude, snapshot).effectiveWindowTokens)
    }

    @Test
    fun `max context tokens caps the preset`() {
        val snapshot = ContextSettingsSnapshot(
            global = ContextLimitSettings(preset = ContextWindowPreset.K128.id, maxContextTokens = 40_000L),
        )
        assertEquals(40_000L, ContextLimitResolver.resolve(claude, snapshot).effectiveWindowTokens)
    }

    @Test
    fun `chat scope overrides model and global`() {
        val snapshot = ContextSettingsSnapshot(
            global = ContextLimitSettings(preset = ContextWindowPreset.K32.id),
            models = mapOf(claude to ContextLimitSettings(preset = ContextWindowPreset.K64.id)),
            chats = mapOf("p/c" to ContextLimitSettings(preset = ContextWindowPreset.K16.id)),
        )
        assertEquals(16_384L, ContextLimitResolver.resolve(claude, snapshot, "P", "p/c").effectiveWindowTokens)
        // Without the chat override the model scope wins.
        assertEquals(65_536L, ContextLimitResolver.resolve(claude, snapshot, "P", "other").effectiveWindowTokens)
    }

    @Test
    fun `provider scope applies when no model or chat override exists`() {
        val snapshot = ContextSettingsSnapshot(
            global = ContextLimitSettings(preset = ContextWindowPreset.K8.id),
            providers = mapOf("ANTHROPIC" to ContextLimitSettings(preset = ContextWindowPreset.K32.id)),
        )
        assertEquals(32_768L, ContextLimitResolver.resolve(claude, snapshot, "ANTHROPIC").effectiveWindowTokens)
    }

    @Test
    fun `reserved output never consumes the whole window`() {
        val snapshot = ContextSettingsSnapshot(
            global = ContextLimitSettings(
                preset = ContextWindowPreset.K8.id,
                reservedOutputTokens = 100_000L,
            ),
        )
        val resolved = ContextLimitResolver.resolve(claude, snapshot)
        assertTrue(resolved.reservedOutputTokens <= resolved.effectiveWindowTokens / 2)
    }

    @Test
    fun `compaction threshold produces a real token budget`() {
        val snapshot = ContextSettingsSnapshot(
            global = ContextLimitSettings(preset = ContextWindowPreset.K128.id, compactThresholdPercent = 80),
        )
        val resolved = ContextLimitResolver.resolve(claude, snapshot)
        assertEquals((131_072L * 80 / 100L), resolved.compactAtTokens)
    }

    @Test
    fun `settings round trip through json`() {
        val snapshot = ContextSettingsSnapshot(
            global = ContextLimitSettings(preset = ContextWindowPreset.K64.id, autoCompact = false),
            models = mapOf(claude to ContextLimitSettings(preset = ContextWindowPreset.CUSTOM.id, customWindowTokens = 12_345L)),
            chats = mapOf("p/c" to ContextLimitSettings(compactThresholdPercent = 70)),
        )
        val restored = ContextSettingsSnapshot.fromJson(snapshot.toJson().toString())
        assertEquals(snapshot, restored)
    }

    @Test
    fun `invalid stored json falls back to defaults`() {
        assertEquals(ContextSettingsSnapshot.DEFAULT, ContextSettingsSnapshot.fromJson("not json"))
        assertEquals(ContextSettingsSnapshot.DEFAULT, ContextSettingsSnapshot.fromJson(null))
    }

    @Test
    fun `default scope values are dropped instead of persisted`() {
        val snapshot = ContextSettingsSnapshot.DEFAULT
            .withScope(ContextSettingsScope.GLOBAL, "", ContextLimitSettings.DEFAULT)
        assertEquals(ContextLimitSettings.DEFAULT, snapshot.global)

        val withModel = snapshot.withScope(
            ContextSettingsScope.MODEL,
            claude,
            ContextLimitSettings(preset = ContextWindowPreset.K32.id),
        )
        assertEquals(1, withModel.models.size)

        val cleared = withModel.withScope(ContextSettingsScope.MODEL, claude, ContextLimitSettings.DEFAULT)
        assertTrue(cleared.models.isEmpty())
    }

    @Test
    fun `registry update changes telemetry window for the active chat`() {
        val snapshot = ContextSettingsSnapshot(
            chats = mapOf("p/c" to ContextLimitSettings(preset = ContextWindowPreset.K32.id)),
        )
        EffectiveContextLimitsRegistry.update(snapshot, "ANTHROPIC", "p/c")
        try {
            assertEquals(32_768L, EffectiveContextLimitsRegistry.windowTokensFor(claude, "p/c"))
            // A different chat keeps the model default.
            assertEquals(
                TelemetryModelCatalog.contextWindowForModel(claude),
                EffectiveContextLimitsRegistry.windowTokensFor(claude, "p/other"),
            )
        } finally {
            EffectiveContextLimitsRegistry.resetForTests()
        }
    }

    @Test
    fun `preset ids round trip`() {
        ContextWindowPreset.entries.forEach { preset ->
            assertEquals(preset, ContextWindowPreset.fromId(preset.id))
        }
        assertEquals(ContextWindowPreset.AUTO, ContextWindowPreset.fromId("nonsense"))
    }
}
