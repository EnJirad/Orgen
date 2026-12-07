package com.orqen.harness.data

import android.content.Context
import com.orqen.harness.intelligence.IntelligenceConfig
import com.orqen.harness.intelligence.OrqenIntelligence
import com.orqen.harness.intelligence.OutputLevel
import com.orqen.harness.intelligence.TelemetryDisplayConfig
import com.orqen.harness.intelligence.TurnTelemetry
import com.orqen.harness.intelligence.UsageDisplayMode
import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.ChatMessage
import com.orqen.harness.model.ChatAttachment
import com.orqen.harness.model.ChangeStatus
import com.orqen.harness.model.WorkArea
import com.orqen.harness.model.WorkReport
import com.orqen.harness.model.WorkReportFile
import com.orqen.harness.model.WorkReportSection
import com.orqen.harness.model.WorkReportStep
import com.orqen.harness.model.Project
import com.orqen.harness.model.ProjectKind
import com.orqen.harness.model.ProjectType
import com.orqen.harness.model.AndroidTemplate
import com.orqen.harness.model.ProjectChat
import com.orqen.harness.model.ProviderKind
import com.orqen.harness.model.ProviderProfile
import com.orqen.harness.model.defaultDshApiForProvider
import com.orqen.harness.model.projectSlug
import com.orqen.harness.model.providersForAgent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

private const val CLAUDE_CUSTOM_HEADERS_ID = "claude_custom_provider_headers"

class AppPreferences(private val context: Context) {
    private val preferences = context.getSharedPreferences("orqen_preferences", Context.MODE_PRIVATE)

    var onboardingComplete: Boolean
        get() = preferences.getBoolean("onboarding_complete", false)
        set(value) { preferences.edit().putBoolean("onboarding_complete", value).apply() }

    var runtimeSetupComplete: Boolean
        get() = preferences.getBoolean("runtime_setup_complete", false)
        set(value) { preferences.edit().putBoolean("runtime_setup_complete", value).apply() }

    var backgroundSetupComplete: Boolean
        get() = preferences.getBoolean("background_setup_complete", false)
        set(value) { preferences.edit().putBoolean("background_setup_complete", value).apply() }

    var initialLanguageSelected: Boolean
        get() = preferences.getBoolean("initial_language_selected", onboardingComplete || runtimeSetupComplete)
        set(value) { preferences.edit().putBoolean("initial_language_selected", value).apply() }

    /** Coding agent engine the user picked during setup. Absent = pre-agent-choice install → Claude. */
    var agentKind: String
        get() = preferences.getString("agent_kind", AgentKind.CLAUDE_CODE.stableId) ?: AgentKind.CLAUDE_CODE.stableId
        set(value) { preferences.edit().putString("agent_kind", value).apply() }

    /** Agent chosen for the initial runtime installation; used as the leading UI tab. */
    var primaryAgentKind: String
        get() = preferences.getString("primary_agent_kind", "") ?: ""
        set(value) { preferences.edit().putString("primary_agent_kind", value).apply() }

    /**
     * Removes every preference owned by the retired AiPASS provider and repairs a saved
     * selection of it. Returns true when anything changed.
     *
     * Only AiPASS keys are deleted; project data, chat history and the sessions of every other
     * provider are untouched.
     */
    fun migrateRemovedAiPass(): Boolean {
        val repairedAgent = LegacyAiPassState.repairedAgentId(preferences.getString("agent_kind", null))
        val repairedPrimary = LegacyAiPassState.repairedAgentId(preferences.getString("primary_agent_kind", null))
        val staleKeys = preferences.all.keys.filter(LegacyAiPassState::isAiPassDataKey)
        if (repairedAgent == null && repairedPrimary == null && staleKeys.isEmpty()) return false
        preferences.edit().apply {
            repairedAgent?.let { putString("agent_kind", it) }
            if (repairedPrimary != null) remove("primary_agent_kind")
            staleKeys.forEach { remove(it) }
        }.apply()
        return true
    }

    var antigravityModel: String
        get() = preferences.getString("agent_antigravity_model", "") ?: ""
        set(value) { preferences.edit().putString("agent_antigravity_model", value).apply() }

    var antigravityEffort: String
        get() = preferences.getString("agent_antigravity_effort", "high") ?: "high"
        set(value) { preferences.edit().putString("agent_antigravity_effort", value).apply() }

    /** Raw MCP server configuration ({"mcpServers": {...}}) passed to Claude Code (#78). */
    var mcpServersJson: String
        get() = preferences.getString("agent_mcp_servers_json", "").orEmpty()
        set(value) { preferences.edit().putString("agent_mcp_servers_json", value).apply() }

    /** Models the signed-in account offered on the last `agy models` run, in agy's order. */
    var antigravityModels: List<String>
        get() = preferences.getString("agent_antigravity_models", "").orEmpty()
            .split('\n').map(String::trim).filter(String::isNotEmpty)
        set(value) { preferences.edit().putString("agent_antigravity_models", value.joinToString("\n")).apply() }

    var antigravityModelsRefreshedMillis: Long
        get() = preferences.getLong("agent_antigravity_models_refreshed", 0L)
        set(value) { preferences.edit().putLong("agent_antigravity_models_refreshed", value).apply() }

    fun clearAntigravityModelCache() {
        preferences.edit()
            .remove("agent_antigravity_model")
            .remove("agent_antigravity_models")
            .remove("agent_antigravity_models_refreshed")
            .apply()
    }

    var antigravitySignedIn: Boolean
        get() = preferences.getBoolean("agent_antigravity_signed_in", false)
        set(value) { preferences.edit().putBoolean("agent_antigravity_signed_in", value).apply() }

    var antigravityAccountEmail: String
        get() = preferences.getString("agent_antigravity_account_email", "") ?: ""
        set(value) { preferences.edit().putString("agent_antigravity_account_email", value).apply() }

    /** versionCode whose "What's new" dialog the user has already seen. */
    var whatsNewSeenVersionCode: Int
        get() = preferences.getInt("whats_new_seen_code", 0)
        set(value) { preferences.edit().putInt("whats_new_seen_code", value).apply() }

    /** Whether the user has opened Backup & Restore since it was introduced (clears the "new" dot). */
    var backupFeatureSeen: Boolean
        get() = preferences.getBoolean("backup_feature_seen", false)
        set(value) { preferences.edit().putBoolean("backup_feature_seen", value).apply() }

    // --- Orqen intelligence engine -------------------------------------------

    var intelligenceEnabled: Boolean
        get() = preferences.getBoolean("intelligence_enabled", true)
        set(value) { preferences.edit().putBoolean("intelligence_enabled", value).apply() }

    var intelligenceOutputLevel: String
        get() = preferences.getString("intelligence_output_level", "balanced") ?: "balanced"
        set(value) { preferences.edit().putString("intelligence_output_level", value).apply() }

    var intelligenceDeduplicate: Boolean
        get() = preferences.getBoolean("intelligence_deduplicate", true)
        set(value) { preferences.edit().putBoolean("intelligence_deduplicate", value).apply() }

    /**
     * Reads the stored engine configuration and publishes it to the live engine.
     *
     * Publishing here matters: the engine reads [OrqenIntelligence.config] on the
     * hot path, and without this an app restart would silently fall back to the
     * defaults, so a user who selected Full (exact pass-through) would quietly get
     * Balanced output instead.
     */
    fun loadIntelligenceConfig(): IntelligenceConfig {
        val config = IntelligenceConfig(
            enabled = intelligenceEnabled,
            level = OutputLevel.fromStorage(intelligenceOutputLevel),
            deduplicateIdenticalResults = intelligenceDeduplicate,
        )
        OrqenIntelligence.config = config
        return config
    }

    /** Persists the configuration and publishes it to the live engine immediately. */
    fun saveIntelligenceConfig(config: IntelligenceConfig) {
        intelligenceEnabled = config.enabled
        intelligenceOutputLevel = config.level.storageId
        intelligenceDeduplicate = config.deduplicateIdenticalResults
        OrqenIntelligence.config = config
    }

    fun loadTelemetryDisplayConfig(): TelemetryDisplayConfig = TelemetryDisplayConfig(
        mode = UsageDisplayMode.fromStorage(preferences.getString("telemetry_display_mode", UsageDisplayMode.COMPACT.storageId)),
        showContextIndicator = preferences.getBoolean("telemetry_show_context", true),
        showTokenUsage = preferences.getBoolean("telemetry_show_tokens", true),
        showCachePercentage = preferences.getBoolean("telemetry_show_cache", true),
        showEstimatedCost = preferences.getBoolean("telemetry_show_cost", true),
        showGenerationSpeed = preferences.getBoolean("telemetry_show_speed", true),
        showRequestDuration = preferences.getBoolean("telemetry_show_duration", true),
        showAgentActivity = preferences.getBoolean("telemetry_show_activity", true),
    )

    fun saveTelemetryDisplayConfig(config: TelemetryDisplayConfig) {
        preferences.edit()
            .putString("telemetry_display_mode", config.mode.storageId)
            .putBoolean("telemetry_show_context", config.showContextIndicator)
            .putBoolean("telemetry_show_tokens", config.showTokenUsage)
            .putBoolean("telemetry_show_cache", config.showCachePercentage)
            .putBoolean("telemetry_show_cost", config.showEstimatedCost)
            .putBoolean("telemetry_show_speed", config.showGenerationSpeed)
            .putBoolean("telemetry_show_duration", config.showRequestDuration)
            .putBoolean("telemetry_show_activity", config.showAgentActivity)
            .apply()
    }

    /**
     * Swarm settings are stored per chat, so turning the team on in one conversation never changes
     * another conversation's agent mode.
     */
    fun loadSwarmConfig(chatId: String): com.orqen.harness.swarm.SwarmConfig? {
        if (chatId.isBlank()) return null
        val raw = preferences.getString("swarm_config_$chatId", null) ?: return null
        return runCatching {
            com.orqen.harness.swarm.SwarmConfigCodec.fromJson(org.json.JSONObject(raw))
        }.getOrNull()
    }

    fun saveSwarmConfig(config: com.orqen.harness.swarm.SwarmConfig) {
        if (config.chatId.isBlank()) return
        preferences.edit()
            .putString("swarm_config_${config.chatId}", com.orqen.harness.swarm.SwarmConfigCodec.toJson(config).toString())
            .apply()
    }

    fun clearSwarmConfig(chatId: String) {
        if (chatId.isBlank()) return
        preferences.edit().remove("swarm_config_$chatId").apply()
    }

    var githubLogin: String
        get() = preferences.getString("github_login", "") ?: ""
        set(value) { preferences.edit().putString("github_login", value).apply() }

    fun saveAgentConversation(agent: AgentKind, projectId: String, chatId: String, conversationId: String?) {
        val key = agentConversationKey(agent, projectId, chatId)
        preferences.edit().apply {
            if (conversationId.isNullOrBlank()) remove(key) else putString(key, conversationId)
        }.commit()
    }

    fun loadAgentConversation(agent: AgentKind, projectId: String, chatId: String): String? =
        preferences.getString(agentConversationKey(agent, projectId, chatId), null)

    fun clearAgentConversations(agent: AgentKind) {
        val stable = agent.stableId
        val keys = preferences.all.keys.filter { key ->
            key.startsWith("agent_conversation_${stable}_") ||
                key.startsWith("agent_conversation_v2_${stable}_")
        }
        if (keys.isEmpty()) return
        preferences.edit().apply { keys.forEach(::remove) }.apply()
    }

    private fun agentConversationKey(agent: AgentKind, projectId: String, chatId: String): String {
        // Antigravity v2 sessions are created with an explicit CLI project so
        // old default-project conversations cannot redirect writes to scratch.
        val version = if (agent == AgentKind.ANTIGRAVITY) "v2_" else ""
        return "agent_conversation_${version}${agent.stableId}_${projectId}_$chatId"
    }

    /** Pinned dsh version recorded when DeepSeek Harness was installed. */
    var dshVersion: String
        get() = preferences.getString("dsh_version", "") ?: ""
        set(value) { preferences.edit().putString("dsh_version", value).apply() }

    var themeMode: String
        get() = preferences.getString("theme_mode", "dark") ?: "dark"
        set(value) { preferences.edit().putString("theme_mode", value).apply() }

    var languageCode: String
        get() = preferences.getString("language_code", "system") ?: "system"
        set(value) { preferences.edit().putString("language_code", value).apply() }

    /**
     * Language the agent must answer in. Empty means "automatic": the model picks
     * the language itself, which is the historical behaviour. A language code such
     * as `th` forces every explanation, question and status update into that
     * language, independently of the language the app UI uses.
     */
    var aiReplyLanguage: String
        get() = preferences.getString("ai_reply_language", "") ?: ""
        set(value) { preferences.edit().putString("ai_reply_language", value).apply() }

    /** Context window / budget settings for every scope, as JSON. */
    var contextSettingsJson: String
        get() = preferences.getString("context_settings_json", "") ?: ""
        set(value) { preferences.edit().putString("context_settings_json", value).apply() }

    /** Default agent permission mode id (see PermissionMode). */
    var permissionMode: String
        get() = preferences.getString("permission_mode", "full_auto") ?: "full_auto"
        set(value) { preferences.edit().putString("permission_mode", value).apply() }

    /** Per-chat permission mode overrides, as a JSON map of chat key to mode id. */
    var permissionModeOverridesJson: String
        get() = preferences.getString("permission_mode_overrides_json", "") ?: ""
        set(value) { preferences.edit().putString("permission_mode_overrides_json", value).apply() }

    /** Remembered approvals, as a JSON array. Scoped per project. */
    var permissionApprovalsJson: String
        get() = preferences.getString("permission_approvals_json", "") ?: ""
        set(value) { preferences.edit().putString("permission_approvals_json", value).apply() }

    /** Custom global resume prompt. Empty means the built-in default is used. */
    var resumePrompt: String
        get() = preferences.getString("resume_prompt", "") ?: ""
        set(value) { preferences.edit().putString("resume_prompt", value).apply() }

    /** Per-chat resume prompt overrides, as a JSON map of chat key to prompt. */
    var resumePromptOverridesJson: String
        get() = preferences.getString("resume_prompt_overrides_json", "") ?: ""
        set(value) { preferences.edit().putString("resume_prompt_overrides_json", value).apply() }

    /**
     * Whether a run that stops for a transient reason continues by itself.
     *
     * On by default: the point of the feature is that a dropped connection or a
     * rate limit no longer ends the task.
     */
    var autoResumeEnabled: Boolean
        get() = preferences.getBoolean("auto_resume_enabled", true)
        set(value) { preferences.edit().putBoolean("auto_resume_enabled", value).apply() }

    /** How many times an in-process run continues before the failure is reported. */
    var autoResumeMaxAttempts: Int
        get() = preferences.getInt("auto_resume_max_attempts", 6)
        set(value) { preferences.edit().putInt("auto_resume_max_attempts", value.coerceIn(0, 50)).apply() }

    /** How many times a run is replayed after the process itself died. */
    var runRecoveryMaxAttempts: Int
        get() = preferences.getInt("run_recovery_max_attempts", 3)
        set(value) { preferences.edit().putInt("run_recovery_max_attempts", value.coerceIn(0, 20)).apply() }

    /**
     * Turn cap handed to the coding CLI.
     *
     * A low cap is a direct cause of a run stopping mid-task, so the default is
     * high enough that a long refactor finishes in one session.
     */
    var agentMaxTurns: Int
        get() = preferences.getInt("agent_max_turns", 1000)
        set(value) { preferences.edit().putInt("agent_max_turns", value.coerceIn(1, 100_000)).apply() }

    var legacySeededCredentialRemoved: Boolean
        get() = preferences.getBoolean("legacy_seeded_credential_removed", false)
        set(value) { preferences.edit().putBoolean("legacy_seeded_credential_removed", value).apply() }

    var testProviderDefaultsVersion: Int
        get() = preferences.getInt("test_provider_defaults_version", 0)
        set(value) { preferences.edit().putInt("test_provider_defaults_version", value).apply() }

    var lastAppUpdateCheckMillis: Long
        get() = preferences.getLong("last_app_update_check_millis", 0L)
        set(value) { preferences.edit().putLong("last_app_update_check_millis", value).apply() }

    /**
     * Debug-only manifest URL override. Empty in release builds; populated via
     * Settings → Update channel in debug builds so a local server (exposed via
     * Cloudflare Tunnel or ngrok) can be tested without publishing a release.
     */
    var debugUpdateManifestUrl: String
        get() = preferences.getString("debug_update_manifest_url", "") ?: ""
        set(value) { preferences.edit().putString("debug_update_manifest_url", value).apply() }

    /** Development stacks the user picked during onboarding (names of DevStack). */
    var selectedDevStacks: Set<String>
        get() {
            val raw = preferences.getString("selected_dev_stacks", null) ?: return emptySet()
            return runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.toSet()
            }.getOrDefault(emptySet())
        }
        set(value) {
            val arr = JSONArray()
            value.sorted().forEach(arr::put)
            preferences.edit().putString("selected_dev_stacks", arr.toString()).apply()
        }


    /** Raw string access for specialist stores that own their own encoding. */
    internal fun rawString(key: String): String = preferences.getString(key, "") ?: ""

    internal fun putRawString(key: String, value: String) {
        preferences.edit().putString(key, value).apply()
    }

    /** Every portable setting, typed, for backups. Device-only state stays out. */
    fun exportAll(): JSONObject {
        val result = JSONObject()
        preferences.all.forEach { (key, value) ->
            if (key in DEVICE_ONLY_KEYS || value == null) return@forEach
            val (type, encoded) = when (value) {
                is Boolean -> "bool" to value
                is Int -> "int" to value
                is Long -> "long" to value
                is Float -> "float" to value.toDouble()
                is String -> "string" to value
                is Set<*> -> "set" to JSONArray(value.filterIsInstance<String>())
                else -> return@forEach
            }
            result.put(key, JSONObject().put("t", type).put("v", encoded))
        }
        return result
    }

    /** Replaces portable settings with [backup] while keeping this device's install state. */
    fun importAll(backup: JSONObject) {
        val kept = preferences.all.filterKeys { it in DEVICE_ONLY_KEYS }
        val editor = preferences.edit().clear()
        kept.forEach { (key, value) -> editor.putTyped(key, value) }
        backup.keys().forEach { key ->
            if (key in DEVICE_ONLY_KEYS) return@forEach
            val item = backup.optJSONObject(key) ?: return@forEach
            when (item.optString("t")) {
                "bool" -> editor.putBoolean(key, item.optBoolean("v"))
                "int" -> editor.putInt(key, item.optInt("v"))
                "long" -> editor.putLong(key, item.optLong("v"))
                "float" -> editor.putFloat(key, item.optDouble("v").toFloat())
                "string" -> editor.putString(key, item.optString("v"))
                "set" -> item.optJSONArray("v")?.let { array ->
                    editor.putStringSet(key, (0 until array.length()).map(array::optString).toSet())
                }
            }
        }
        editor.commit()
    }

    private fun android.content.SharedPreferences.Editor.putTyped(key: String, value: Any?) {
        when (value) {
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            is Long -> putLong(key, value)
            is Float -> putFloat(key, value)
            is String -> putString(key, value)
            is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
        }
    }

    fun saveProvider(profile: ProviderProfile, agent: AgentKind? = null) {
        val editor = preferences.edit()
            .putString("provider_kind", profile.kind.name)
            .putString("provider_base_url", profile.baseUrl)
            .putString("provider_model", profile.model)
            .putString("provider_dsh_api", profile.dshApi)
            .putString("provider_openrouter_order", profile.openRouterProviderOrder)
            .putBoolean("provider_openrouter_allow_fallbacks", profile.openRouterAllowFallbacks)
        if (agent != null) {
            val prefix = providerPrefix(agent)
            editor
                .putString("${prefix}kind", profile.kind.name)
                .putString("${prefix}base_url", profile.baseUrl)
                .putString("${prefix}model", profile.model)
                .putString("${prefix}dsh_api", profile.dshApi)
                .putString("${prefix}openrouter_order", profile.openRouterProviderOrder)
                .putBoolean("${prefix}openrouter_allow_fallbacks", profile.openRouterAllowFallbacks)
        }
        editor.apply()
    }

    fun saveClaudeCustomHeaders(vault: ApiKeyVault, profile: ProviderProfile) {
        if (profile.customHeaders.isBlank()) {
            vault.remove(CLAUDE_CUSTOM_HEADERS_ID)
        } else {
            val value = "${profile.resolvedBaseUrl.trim().trimEnd('/')}\n${profile.customHeaders}"
            vault.put(CLAUDE_CUSTOM_HEADERS_ID, java.util.Base64.getUrlEncoder().encodeToString(value.toByteArray()))
        }
    }

    private fun loadClaudeCustomHeaders(vault: ApiKeyVault, baseUrl: String): String {
        val encoded = vault.get(CLAUDE_CUSTOM_HEADERS_ID) ?: return ""
        val decoded = runCatching { java.util.Base64.getUrlDecoder().decode(encoded).decodeToString() }
            .getOrDefault("")
        val prefix = "${baseUrl.trim().trimEnd('/')}\n"
        return if (decoded.startsWith(prefix)) decoded.removePrefix(prefix) else ""
    }

    fun loadProvider(vault: ApiKeyVault, agent: AgentKind? = null): ProviderProfile {
        val prefix = agent?.let(::providerPrefix)
        val hasAgentProfile = prefix != null && preferences.contains("${prefix}kind")
        val sourcePrefix = if (hasAgentProfile) prefix.orEmpty() else "provider_"
        val storedKind = runCatching {
            ProviderKind.valueOf(preferences.getString("${sourcePrefix}kind", null).orEmpty())
        }.getOrNull()
        val storedBaseUrl = storedKind?.let {
            preferences.getString("${sourcePrefix}base_url", it.defaultBaseUrl) ?: it.defaultBaseUrl
        }.orEmpty()
        val storedModel = storedKind?.let {
            preferences.getString("${sourcePrefix}model", it.defaultModel) ?: it.defaultModel
        }.orEmpty()
        // Older builds copied the global Claude/Anthropic default into a new
        // DeepSeek Harness profile. Treat that untouched, keyless placeholder
        // as unconfigured so DeepSeek opens on its own official provider.
        val legacyClaudeDefaultInDeepSeek = agent == AgentKind.DEEPSEEK_HARNESS &&
            storedKind == ProviderKind.ANTHROPIC &&
            !vault.contains(ProviderKind.ANTHROPIC.name) &&
            storedBaseUrl == ProviderKind.ANTHROPIC.defaultBaseUrl &&
            storedModel == ProviderKind.ANTHROPIC.defaultModel
        val kind = when {
            agent == null -> storedKind ?: ProviderKind.ANTHROPIC
            agent == AgentKind.DEEPSEEK_HARNESS && (!hasAgentProfile || legacyClaudeDefaultInDeepSeek) -> ProviderKind.DEEPSEEK
            storedKind != null && storedKind in providersForAgent(agent) -> storedKind
            agent == AgentKind.DEEPSEEK_HARNESS -> ProviderKind.DEEPSEEK
            else -> ProviderKind.ANTHROPIC
        }
        val useStoredValues = storedKind == kind
        val savedModel = if (useStoredValues) {
            preferences.getString("${sourcePrefix}model", kind.defaultModel) ?: kind.defaultModel
        } else {
            kind.defaultModel
        }
        // DeepSeek retired its legacy alias. Migrate only DeepSeek profiles so
        // custom and gateway providers keep their independently selected model.
        val model = if (
            kind == ProviderKind.DEEPSEEK &&
            savedModel in setOf("deepseek-chat", "deepseek-reasoner")
        ) {
            kind.defaultModel.also {
                preferences.edit().putString("${sourcePrefix}model", it).apply()
            }
        } else {
            savedModel
        }
        val baseUrl = if (useStoredValues) {
            preferences.getString("${sourcePrefix}base_url", kind.defaultBaseUrl) ?: kind.defaultBaseUrl
        } else {
            kind.defaultBaseUrl
        }
        return ProviderProfile(
            kind = kind,
            baseUrl = baseUrl,
            customHeaders = if (agent == AgentKind.CLAUDE_CODE && kind == ProviderKind.CUSTOM) {
                loadClaudeCustomHeaders(vault, baseUrl)
            } else {
                ""
            },
            model = model,
            hasSecret = vault.contains(kind.name),
            dshApi = if (useStoredValues) {
                preferences.getString("${sourcePrefix}dsh_api", defaultDshApiForProvider(kind))
                    ?: defaultDshApiForProvider(kind)
            } else {
                defaultDshApiForProvider(kind)
            },
            openRouterProviderOrder = if (useStoredValues) {
                preferences.getString("${sourcePrefix}openrouter_order", "").orEmpty()
            } else {
                ""
            },
            openRouterAllowFallbacks = if (useStoredValues) {
                preferences.getBoolean("${sourcePrefix}openrouter_allow_fallbacks", true)
            } else {
                true
            },
        )
    }

    private fun providerPrefix(agent: AgentKind): String = "provider_${agent.stableId.replace('-', '_')}_"

    fun saveProjects(projects: List<Project>) {
        val arr = JSONArray()
        projects.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("description", p.description)
                put("language", p.language)
                put("slug", p.slug)
                put("rootPath", p.rootPath)
                put("updatedAtMillis", p.updatedAtMillis)
                put("kind", p.kind.name)
                put("type", p.type.name)
                p.androidTemplate?.let { put("androidTemplate", it.name) }
            })
        }
        preferences.edit().putString("projects_json", arr.toString()).apply()
    }

    fun loadProjects(): List<Project> {
        val raw = preferences.getString("projects_json", null) ?: return emptyList()
        var needsSave = false
        var droppedEntries = false
        val list = runCatching {
            val arr = JSONArray(raw)
            val usedSlugs = mutableSetOf<String>()
            (0 until arr.length()).mapNotNull { i -> runCatching {
                val obj = arr.getJSONObject(i)
                val id = obj.getString("id")
                val name = obj.getString("name")
                val storedKind = obj.optString("kind", ProjectKind.PROJECT.name)
                if (!obj.has("kind") || storedKind == "QUICK_CHAT") needsSave = true
                val requestedSlug = obj.optString("slug").ifBlank { projectSlug(name) }
                var slug = requestedSlug
                if (!usedSlugs.add(slug)) {
                    slug = "$requestedSlug-${id.take(6)}"
                    var suffix = 2
                    while (!usedSlugs.add(slug)) slug = "$requestedSlug-${suffix++}"
                }
                if (slug != obj.optString("slug")) needsSave = true
                var millis = obj.optLong("updatedAtMillis", 0L)
                if (millis <= 0L) {
                    val workspaceDir = File(context.filesDir, "workspaces/$id")
                    millis = if (workspaceDir.exists() && workspaceDir.lastModified() > 0L) {
                        workspaceDir.lastModified()
                    } else {
                        System.currentTimeMillis() - 3600_000L
                    }
                    needsSave = true
                }
                Project(
                    id = id,
                    name = name,
                    description = obj.optString("description", ""),
                    language = obj.optString("language", ""),
                    slug = slug,
                    rootPath = obj.optString("rootPath", "").takeIf { root ->
                        root.isBlank() || (!root.startsWith('/') && !root.contains(".."))
                    } ?: "",
                    updatedAtMillis = millis,
                    kind = when (storedKind) {
                        "QUICK_CHAT" -> ProjectKind.QUICK_PROJECT
                        else -> runCatching { ProjectKind.valueOf(storedKind) }
                            .getOrDefault(ProjectKind.PROJECT)
                    },
                    type = runCatching {
                        ProjectType.valueOf(obj.optString("type", ProjectType.GENERAL.name))
                    }.getOrDefault(ProjectType.GENERAL),
                    androidTemplate = obj.optString("androidTemplate").takeIf(String::isNotBlank)?.let {
                        runCatching { AndroidTemplate.valueOf(it) }.getOrNull()
                    },
                )
            }.onFailure { droppedEntries = true }.getOrNull() }
        }.getOrElse {
            droppedEntries = true
            emptyList()
        }

        if (droppedEntries) {
            // Keep the unreadable original so a later save can never silently destroy it.
            preferences.edit().putString("projects_json_corrupt_backup", raw).apply()
            android.util.Log.w("AppPreferences", "Skipped unreadable project entries; original kept as backup")
        }
        if (needsSave && list.isNotEmpty() && !droppedEntries) {
            saveProjects(list)
        }
        return list
    }

    private val chatsDir = File(context.filesDir, "chats").also { it.mkdirs() }

    fun saveProjectChats(projectId: String, chats: List<ProjectChat>) {
        val projectDir = File(chatsDir, projectId).also { it.mkdirs() }
        val arr = JSONArray()
        chats.forEach { chat ->
            arr.put(JSONObject().apply {
                put("id", chat.id)
                put("title", chat.title)
                put("createdAtMillis", chat.createdAtMillis)
                put("updatedAtMillis", chat.updatedAtMillis)
            })
        }
        File(projectDir, "index.json").writeText(arr.toString())
    }

    fun loadProjectChats(projectId: String): List<ProjectChat> {
        val projectDir = File(chatsDir, projectId).also { it.mkdirs() }
        val index = File(projectDir, "index.json")
        if (index.exists()) {
            val parsed = runCatching {
                val arr = JSONArray(index.readText())
                (0 until arr.length()).mapNotNull { i ->
                    runCatching {
                        val obj = arr.getJSONObject(i)
                        ProjectChat(
                            id = obj.getString("id"),
                            title = obj.optString("title", "Chat"),
                            createdAtMillis = obj.optLong("createdAtMillis", System.currentTimeMillis()),
                            updatedAtMillis = obj.optLong("updatedAtMillis", System.currentTimeMillis()),
                        )
                    }.getOrNull()
                }.sortedByDescending { it.updatedAtMillis }
            }.getOrNull()
            if (parsed != null) return parsed
            // The index is unreadable: rebuild it from the chat files so conversations are not lost.
            runCatching { index.copyTo(File(projectDir, "index.json.corrupt-${System.currentTimeMillis()}")) }
            val rebuilt = rebuildChatIndex(projectDir)
            saveProjectChats(projectId, rebuilt)
            return rebuilt
        }

        // Migrate the original one-file-per-project conversation without losing it.
        val legacy = File(chatsDir, "$projectId.json")
        val legacyMessages = loadLegacyMessages(legacy)
        val now = System.currentTimeMillis()
        val chat = ProjectChat(
            id = "main",
            title = legacyMessages.firstOrNull { it.fromUser }?.text?.toChatTitle() ?: "Main chat",
            createdAtMillis = now,
            updatedAtMillis = now,
        )
        saveProjectChats(projectId, listOf(chat))
        if (legacyMessages.isNotEmpty()) saveMessages(projectId, chat.id, legacyMessages)
        return listOf(chat)
    }

    private fun rebuildChatIndex(projectDir: File): List<ProjectChat> =
        projectDir.listFiles { file ->
            file.isFile && file.name.endsWith(".json") && file.name != "index.json" && !file.name.startsWith(".")
        }.orEmpty().map { file ->
            val id = file.name.removeSuffix(".json")
            val firstUserText = loadLegacyMessages(file).firstOrNull { it.fromUser }?.text
            ProjectChat(
                id = id,
                title = firstUserText?.toChatTitle() ?: "Recovered chat",
                createdAtMillis = file.lastModified(),
                updatedAtMillis = file.lastModified(),
            )
        }.sortedByDescending { it.updatedAtMillis }

    /** True when the project has at least one chat transcript file with content, without parsing it. */
    fun hasChatContent(projectId: String): Boolean {
        val projectDir = File(chatsDir, projectId)
        val legacy = File(chatsDir, "$projectId.json")
        if (legacy.isFile && legacy.length() > 2) return true
        return projectDir.listFiles { file ->
            file.isFile && file.name.endsWith(".json") && file.name != "index.json" &&
                !file.name.startsWith(".") && file.length() > 2
        }?.isNotEmpty() == true
    }

    @Synchronized
    fun saveMessages(projectId: String, chatId: String, messages: List<ChatMessage>) {
        val arr = JSONArray()
        messages.forEach { m ->
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("fromUser", m.fromUser)
                put("text", m.text)
                put("createdAt", m.createdAt.toString())
                m.completedAt?.let { put("completedAt", it.toString()) }
                put("attachments", JSONArray().apply {
                    m.attachments.forEach { attachment ->
                        put(JSONObject().apply {
                            put("id", attachment.id)
                            put("displayName", attachment.displayName)
                            put("relativePath", attachment.relativePath)
                            put("mimeType", attachment.mimeType)
                            put("sizeBytes", attachment.sizeBytes)
                        })
                    }
                })
                put("workedMillis", m.workedMillis)
                if (m.edited) {
                    put("edited", true)
                    m.originalText?.let { put("originalText", it) }
                }
                put("workItems", JSONArray().apply {
                    m.workItems.forEach { item ->
                        put(JSONObject().apply {
                            put("title", item.title)
                            put("detail", item.detail)
                            put("isComplete", item.isComplete)
                            put("isCommand", item.isCommand)
                        })
                    }
                })
                m.workReport?.let { report -> put("workReport", report.toJson()) }
                m.turnTelemetry?.let { telemetry -> put("turnTelemetry", telemetry.toJson()) }
                m.cloudBuildResult?.let { cloud -> put("cloudBuildResult", com.orqen.harness.cloud.CloudBuildStore.encodeRecordJson(cloud)) }
            })
        }
        val projectDir = File(chatsDir, projectId).also { it.mkdirs() }
        val destination = File(projectDir, "$chatId.json")
        val temporary = File(projectDir, ".$chatId.json.tmp")
        temporary.writeText(arr.toString())
        if (!temporary.renameTo(destination)) {
            temporary.copyTo(destination, overwrite = true)
            temporary.delete()
        }
    }

    fun loadMessages(projectId: String, chatId: String): List<ChatMessage> {
        val file = File(File(chatsDir, projectId), "$chatId.json")
        return loadLegacyMessages(file)
    }

    /**
     * Unsent composer text, keyed by chat id inside the project's chat directory.
     *
     * It is a real file next to the transcripts instead of saved-instance state, so the draft
     * survives the process being killed or the task being swiped away — the composer restores it
     * when the user comes back, even days later.
     */
    fun saveChatDraft(projectId: String, chatId: String, text: String) {
        if (projectId.isBlank() || chatId.isBlank()) return
        val projectDir = File(chatsDir, projectId).also { it.mkdirs() }
        val file = File(projectDir, "drafts.json")
        val drafts = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
        if (text.isBlank()) drafts.remove(chatId) else drafts.put(chatId, text)
        val temporary = File(projectDir, ".drafts.json.tmp")
        temporary.writeText(drafts.toString())
        if (!temporary.renameTo(file)) {
            temporary.copyTo(file, overwrite = true)
            temporary.delete()
        }
    }

    fun loadChatDraft(projectId: String, chatId: String): String {
        if (projectId.isBlank() || chatId.isBlank()) return ""
        val file = File(File(chatsDir, projectId), "drafts.json")
        if (!file.isFile) return ""
        return runCatching { JSONObject(file.readText()).optString(chatId, "") }.getOrDefault("")
    }

    /** Drops every draft of a deleted chat; callers remove the chat file separately. */
    fun deleteChatDraft(projectId: String, chatId: String) = saveChatDraft(projectId, chatId, "")

    /**
     * Removes one chat transcript and its unsent draft. The caller saves the chat index
     * separately so the remaining chats keep their order and titles.
     */
    fun deleteProjectChat(projectId: String, chatId: String) {
        if (projectId.isBlank() || chatId.isBlank()) return
        runCatching { File(File(chatsDir, projectId), "$chatId.json").delete() }
        runCatching { deleteChatDraft(projectId, chatId) }
    }

    fun deleteProjectChats(projectId: String) {
        File(chatsDir, projectId).deleteRecursively()
        File(chatsDir, "$projectId.json").delete()
    }

    private fun loadLegacyMessages(file: File): List<ChatMessage> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { i -> runCatching {
                val obj = arr.getJSONObject(i)
                ChatMessage(
                    id = obj.getString("id"),
                    fromUser = obj.getBoolean("fromUser"),
                    text = obj.getString("text"),
                    createdAt = runCatching { Instant.parse(obj.getString("createdAt")) }
                        .getOrDefault(Instant.now()),
                    completedAt = obj.optString("completedAt")
                        .takeIf { it.isNotBlank() && obj.has("completedAt") }
                        ?.let { stored -> runCatching { Instant.parse(stored) }.getOrNull() },
                    attachments = obj.optJSONArray("attachments")?.let { attachments ->
                        (0 until attachments.length()).mapNotNull { index ->
                            runCatching {
                                attachments.getJSONObject(index).let { attachment ->
                                    ChatAttachment(
                                        id = attachment.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
                                        displayName = attachment.getString("displayName"),
                                        relativePath = attachment.getString("relativePath"),
                                        mimeType = attachment.optString("mimeType", "application/octet-stream"),
                                        sizeBytes = attachment.optLong("sizeBytes", 0L),
                                    )
                                }
                            }.getOrNull()
                        }
                    }.orEmpty(),
                    workedMillis = obj.optLong("workedMillis", 0L),
                    edited = obj.optBoolean("edited", false),
                    originalText = obj.optString("originalText").takeIf { it.isNotBlank() && obj.has("originalText") },
                    workItems = obj.optJSONArray("workItems")?.let { workItems ->
                        (0 until workItems.length()).mapNotNull { index ->
                            runCatching {
                                workItems.getJSONObject(index).let { item ->
                                    com.orqen.harness.model.ActivityItem(
                                        title = item.optString("title"),
                                        detail = item.optString("detail"),
                                        isComplete = item.optBoolean("isComplete", true),
                                        isCommand = item.optBoolean("isCommand", false),
                                    )
                                }
                            }.getOrNull()
                        }
                    }.orEmpty(),
                    workReport = obj.optJSONObject("workReport")?.let { report ->
                        runCatching { report.toWorkReport() }.getOrNull()
                    },
                    turnTelemetry = obj.optJSONObject("turnTelemetry")?.let { telemetry ->
                        runCatching { TurnTelemetry.fromJson(telemetry) }.getOrNull()
                    },
                    cloudBuildResult = obj.optJSONObject("cloudBuildResult")?.let { cloud ->
                        runCatching { com.orqen.harness.cloud.CloudBuildStore.parseRecordJson(cloud) }.getOrNull()
                    },
                )
            }.getOrNull() }
        }.getOrElse {
            // Keep a copy before a later save overwrites the unreadable transcript.
            runCatching { file.copyTo(File(file.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}")) }
            emptyList()
        }
    }

    private fun String.toChatTitle(): String {
        val clean = replace(Regex("\\s+"), " ").trim()
        return if (clean.length <= 42) clean else clean.take(39).trimEnd() + "…"
    }

    private fun WorkReport.toJson(): JSONObject = JSONObject().apply {
        put("durationMillis", durationMillis)
        put("createdAtMillis", createdAtMillis)
        put("sections", JSONArray().apply {
            sections.forEach { section ->
                put(JSONObject().apply {
                    put("area", section.area.name)
                    put("files", JSONArray().apply {
                        section.files.forEach { file ->
                            put(JSONObject().apply {
                                put("path", file.path)
                                put("kind", file.kind.name)
                                put("additions", file.additions)
                                put("deletions", file.deletions)
                            })
                        }
                    })
                })
            }
        })
        put("steps", JSONArray().apply {
            steps.forEach { step ->
                put(JSONObject().apply {
                    put("command", step.command)
                    put("succeeded", step.succeeded)
                })
            }
        })
    }

    private fun JSONObject.toWorkReport(): WorkReport = WorkReport(
        durationMillis = optLong("durationMillis", 0L),
        createdAtMillis = optLong("createdAtMillis", 0L),
        sections = optJSONArray("sections")?.let { sections ->
            (0 until sections.length()).mapNotNull { index ->
                runCatching {
                    sections.getJSONObject(index).let { section ->
                        WorkReportSection(
                            area = runCatching {
                                WorkArea.valueOf(section.optString("area"))
                            }.getOrDefault(WorkArea.OTHER),
                            files = section.optJSONArray("files")?.let { files ->
                                (0 until files.length()).mapNotNull { fileIndex ->
                                    runCatching {
                                        files.getJSONObject(fileIndex).let { file ->
                                            WorkReportFile(
                                                path = file.optString("path"),
                                                kind = runCatching {
                                                    ChangeStatus.valueOf(file.optString("kind"))
                                                }.getOrDefault(ChangeStatus.MODIFIED),
                                                additions = file.optInt("additions", 0),
                                                deletions = file.optInt("deletions", 0),
                                            )
                                        }
                                    }.getOrNull()
                                }
                            }.orEmpty(),
                        )
                    }
                }.getOrNull()
            }
        }.orEmpty(),
        steps = optJSONArray("steps")?.let { steps ->
            (0 until steps.length()).mapNotNull { index ->
                runCatching {
                    steps.getJSONObject(index).let { step ->
                        WorkReportStep(
                            command = step.optString("command"),
                            succeeded = step.optBoolean("succeeded", true),
                        )
                    }
                }.getOrNull()
            }
        }.orEmpty(),
    )

    companion object {
        /** Install and update state that describes this phone, not the user's work. */
        val DEVICE_ONLY_KEYS = setOf(
            "runtime_setup_complete",
            "background_setup_complete",
            "last_app_update_check_millis",
            "debug_update_manifest_url",
            "test_provider_defaults_version",
            "dsh_version",
            "whats_new_seen_code",
            "backup_feature_seen",
        )
    }
}
