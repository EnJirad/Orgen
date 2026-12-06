package com.orqen.harness.intelligence

import org.json.JSONObject

/**
 * Selectable context-window sizes.
 *
 * [AUTO] means "use whatever the model and server actually support". A preset
 * only ever lowers the effective window; it can never raise it above the real
 * model capability, which would show a usage figure that does not exist.
 */
enum class ContextWindowPreset(val id: String, val tokens: Long?) {
    AUTO("auto", null),
    K8("8k", 8_192),
    K16("16k", 16_384),
    K32("32k", 32_768),
    K64("64k", 65_536),
    K128("128k", 131_072),
    K200("200k", 200_000),
    K256("256k", 262_144),
    K512("512k", 524_288),
    M1("1m", 1_000_000),
    M2("2m", 2_000_000),
    CUSTOM("custom", null),
    ;

    companion object {
        fun fromId(id: String?): ContextWindowPreset =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/** Where a limit setting applies. Most specific scope wins. */
enum class ContextSettingsScope { GLOBAL, PROVIDER, MODEL, CHAT }

/**
 * Context limits for one scope.
 *
 * A value of `0` means "not set", so the next scope or the model default applies.
 */
data class ContextLimitSettings(
    val preset: String = ContextWindowPreset.AUTO.id,
    /** Used when [preset] is CUSTOM. */
    val customWindowTokens: Long = 0L,
    /** Hard cap in tokens; 0 means the preset decides. */
    val maxContextTokens: Long = 0L,
    /** Reserve kept free for the next reply; 0 means the model default. */
    val reservedOutputTokens: Long = 0L,
    val maxOutputTokens: Long = 0L,
    val autoCompact: Boolean = true,
    /** Compact once used context reaches this share of the window. */
    val compactThresholdPercent: Int = 85,
) {
    /** The window this scope asks for, or 0 when it defers to the model. */
    fun requestedWindowTokens(): Long {
        val presetTokens = ContextWindowPreset.fromId(preset).tokens ?: 0L
        val fromPreset = when {
            ContextWindowPreset.fromId(preset) == ContextWindowPreset.CUSTOM -> customWindowTokens
            else -> presetTokens
        }
        val cap = maxContextTokens
        return when {
            fromPreset <= 0L -> cap.coerceAtLeast(0L)
            cap <= 0L -> fromPreset
            else -> minOf(fromPreset, cap)
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("preset", preset)
        .put("customWindowTokens", customWindowTokens)
        .put("maxContextTokens", maxContextTokens)
        .put("reservedOutputTokens", reservedOutputTokens)
        .put("maxOutputTokens", maxOutputTokens)
        .put("autoCompact", autoCompact)
        .put("compactThresholdPercent", compactThresholdPercent)

    companion object {
        val DEFAULT = ContextLimitSettings()

        fun fromJson(json: JSONObject?): ContextLimitSettings {
            if (json == null) return DEFAULT
            return ContextLimitSettings(
                preset = ContextWindowPreset.fromId(json.optString("preset")).id,
                customWindowTokens = json.optLong("customWindowTokens").coerceAtLeast(0L),
                maxContextTokens = json.optLong("maxContextTokens").coerceAtLeast(0L),
                reservedOutputTokens = json.optLong("reservedOutputTokens").coerceAtLeast(0L),
                maxOutputTokens = json.optLong("maxOutputTokens").coerceAtLeast(0L),
                autoCompact = json.optBoolean("autoCompact", true),
                compactThresholdPercent = json.optInt("compactThresholdPercent", 85).coerceIn(50, 98),
            )
        }
    }
}

/** Every scope's settings, persisted as one encrypted-adjacent preference value. */
data class ContextSettingsSnapshot(
    val global: ContextLimitSettings = ContextLimitSettings.DEFAULT,
    val providers: Map<String, ContextLimitSettings> = emptyMap(),
    val models: Map<String, ContextLimitSettings> = emptyMap(),
    val chats: Map<String, ContextLimitSettings> = emptyMap(),
) {
    fun forScope(scope: ContextSettingsScope, key: String): ContextLimitSettings = when (scope) {
        ContextSettingsScope.GLOBAL -> global
        ContextSettingsScope.PROVIDER -> providers[key] ?: ContextLimitSettings.DEFAULT
        ContextSettingsScope.MODEL -> models[key] ?: ContextLimitSettings.DEFAULT
        ContextSettingsScope.CHAT -> chats[key] ?: ContextLimitSettings.DEFAULT
    }

    fun withScope(scope: ContextSettingsScope, key: String, settings: ContextLimitSettings): ContextSettingsSnapshot =
        when (scope) {
            ContextSettingsScope.GLOBAL -> copy(global = settings)
            ContextSettingsScope.PROVIDER -> copy(providers = providers.putOrRemove(key, settings))
            ContextSettingsScope.MODEL -> copy(models = models.putOrRemove(key, settings))
            ContextSettingsScope.CHAT -> copy(chats = chats.putOrRemove(key, settings))
        }

    private fun Map<String, ContextLimitSettings>.putOrRemove(
        key: String,
        settings: ContextLimitSettings,
    ): Map<String, ContextLimitSettings> =
        if (settings == ContextLimitSettings.DEFAULT) this - key else this + (key to settings)

    fun toJson(): JSONObject = JSONObject()
        .put("global", global.toJson())
        .put("providers", providers.toJson())
        .put("models", models.toJson())
        .put("chats", chats.toJson())

    companion object {
        val DEFAULT = ContextSettingsSnapshot()

        fun fromJson(text: String?): ContextSettingsSnapshot {
            if (text.isNullOrBlank()) return DEFAULT
            val root = runCatching { JSONObject(text) }.getOrNull() ?: return DEFAULT
            return ContextSettingsSnapshot(
                global = ContextLimitSettings.fromJson(root.optJSONObject("global")),
                providers = root.optJSONObject("providers").toSettingsMap(),
                models = root.optJSONObject("models").toSettingsMap(),
                chats = root.optJSONObject("chats").toSettingsMap(),
            )
        }

        private fun Map<String, ContextLimitSettings>.toJson(): JSONObject = JSONObject().also { out ->
            forEach { (key, value) -> out.put(key, value.toJson()) }
        }

        private fun JSONObject?.toSettingsMap(): Map<String, ContextLimitSettings> {
            if (this == null) return emptyMap()
            return keys().asSequence().associateWith { key -> ContextLimitSettings.fromJson(optJSONObject(key)) }
        }
    }
}

/**
 * The limits actually in force for one model in one session.
 *
 * [modelWindowTokens] is the capability reported or catalogued for the model and
 * [effectiveWindowTokens] is what Orqen will actually budget. They differ when the
 * user picks a smaller preset, which is exactly what the inspector must show.
 */
data class EffectiveContextLimits(
    val modelWindowTokens: Long,
    val effectiveWindowTokens: Long,
    val reservedOutputTokens: Long,
    val maxOutputTokens: Long,
    val autoCompact: Boolean,
    val compactThresholdPercent: Int,
    /** True when the requested window was larger than the model can accept. */
    val clampedByModel: Boolean,
    /** Scope that supplied the winning value. */
    val sourceScope: ContextSettingsScope,
) {
    val compactAtTokens: Long
        get() = (effectiveWindowTokens * compactThresholdPercent / 100L).coerceAtLeast(0L)
}

/**
 * Resolves persisted context settings into [EffectiveContextLimits].
 *
 * Resolution order is chat → model → provider → global → model default, which
 * matches the settings UI so a chat-level override always wins.
 */
object ContextLimitResolver {

    fun resolve(
        model: String,
        snapshot: ContextSettingsSnapshot,
        providerKey: String = "",
        chatKey: String = "",
    ): EffectiveContextLimits {
        val modelWindow = TelemetryModelCatalog.contextWindowForModel(model)
        val modelReserved = TelemetryModelCatalog.reservedOutputForModel(model)

        val candidates = buildList {
            if (chatKey.isNotBlank()) snapshot.chats[chatKey]?.let { add(ContextSettingsScope.CHAT to it) }
            snapshot.models[model]?.let { add(ContextSettingsScope.MODEL to it) }
            if (providerKey.isNotBlank()) snapshot.providers[providerKey]?.let { add(ContextSettingsScope.PROVIDER to it) }
            add(ContextSettingsScope.GLOBAL to snapshot.global)
        }

        var requested = 0L
        var reserved = 0L
        var maxOutput = 0L
        var autoCompact = true
        var threshold = 85
        var source = ContextSettingsScope.GLOBAL
        // First scope that sets a value wins; each field resolves independently.
        var windowTaken = false
        var reservedTaken = false
        var outputTaken = false
        var compactTaken = false
        for ((scope, settings) in candidates) {
            if (!windowTaken) {
                val value = settings.requestedWindowTokens()
                if (value > 0L) {
                    requested = value
                    windowTaken = true
                    source = scope
                }
            }
            if (!reservedTaken && settings.reservedOutputTokens > 0L) {
                reserved = settings.reservedOutputTokens
                reservedTaken = true
            }
            if (!outputTaken && settings.maxOutputTokens > 0L) {
                maxOutput = settings.maxOutputTokens
                outputTaken = true
            }
            if (!compactTaken && settings != ContextLimitSettings.DEFAULT) {
                autoCompact = settings.autoCompact
                threshold = settings.compactThresholdPercent
                compactTaken = true
            }
        }

        val clampedByModel = requested > modelWindow
        val effective = when {
            requested <= 0L -> modelWindow
            else -> minOf(requested, modelWindow)
        }
        // Reserving more than half the window leaves no room to work.
        val effectiveReserved = when {
            reserved <= 0L -> minOf(modelReserved, effective / 2)
            else -> minOf(reserved, effective / 2)
        }
        val effectiveMaxOutput = when {
            maxOutput > 0L -> minOf(maxOutput, effective - effectiveReserved)
            else -> (effective - effectiveReserved).coerceAtLeast(0L)
        }
        return EffectiveContextLimits(
            modelWindowTokens = modelWindow,
            effectiveWindowTokens = effective,
            reservedOutputTokens = effectiveReserved,
            maxOutputTokens = effectiveMaxOutput,
            autoCompact = autoCompact,
            compactThresholdPercent = threshold,
            clampedByModel = clampedByModel,
            sourceScope = source,
        )
    }
}

/**
 * Process-wide access to the context limits currently selected by the user.
 *
 * Telemetry and the request builder read from here, so the top-bar ring and every
 * token budget always describe the same effective window. [update] is called when
 * settings load, when the project or chat changes, and after a settings edit.
 */
object EffectiveContextLimitsRegistry {

    @Volatile
    private var snapshot: ContextSettingsSnapshot = ContextSettingsSnapshot.DEFAULT

    @Volatile
    private var providerKey: String = ""

    @Volatile
    private var chatKey: String = ""

    fun update(snapshot: ContextSettingsSnapshot, providerKey: String = "", chatKey: String = "") {
        this.snapshot = snapshot
        this.providerKey = providerKey
        this.chatKey = chatKey
    }

    fun currentSnapshot(): ContextSettingsSnapshot = snapshot

    fun resolve(model: String, providerKey: String = this.providerKey, chatKey: String = this.chatKey): EffectiveContextLimits =
        ContextLimitResolver.resolve(model, snapshot, providerKey, chatKey)

    /** Context window used in telemetry for this model in this session. */
    fun windowTokensFor(model: String, chatKey: String = this.chatKey): Long =
        resolve(model, this.providerKey, chatKey).effectiveWindowTokens

    fun reservedOutputTokensFor(model: String, chatKey: String = this.chatKey): Long =
        resolve(model, this.providerKey, chatKey).reservedOutputTokens

    /** Test-only reset so unit tests do not leak state into each other. */
    internal fun resetForTests() = update(ContextSettingsSnapshot.DEFAULT, "", "")
}
