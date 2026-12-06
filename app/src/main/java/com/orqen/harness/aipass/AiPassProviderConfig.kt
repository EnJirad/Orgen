package com.orqen.harness.aipass

import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.ProviderKind
import org.json.JSONObject
import java.util.Locale

enum class AiPassAuthType(val storageId: String) {
    BEARER_TOKEN("bearer"),
    API_KEY("api_key"),
    SESSION_TOKEN("session"),
    ;

    companion object {
        fun fromStorage(value: String?): AiPassAuthType =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase(Locale.ROOT) } ?: BEARER_TOKEN
    }
}

enum class AiPassWireProtocol(val storageId: String) {
    OPENAI_CHAT("openai_chat"),
    ANTHROPIC_MESSAGES("anthropic_messages"),
    ;

    companion object {
        fun fromStorage(value: String?): AiPassWireProtocol =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase(Locale.ROOT) } ?: OPENAI_CHAT
    }
}

enum class AiPassPermissionPolicy(val storageId: String) {
    REQUIRE_APPROVAL("require_approval"),
    ALLOW_SAFE_TOOLS("allow_safe_tools"),
    ;

    companion object {
        fun fromStorage(value: String?): AiPassPermissionPolicy =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase(Locale.ROOT) } ?: REQUIRE_APPROVAL
    }
}

/**
 * How the AiPASS provider participates in a conversation.
 *
 * - [NORMAL]: AiPASS orchestration is off. Orqen runs the selected Executor exactly like any
 *   ordinary single-agent provider, so choosing AiPASS never changes behavior unless asked.
 * - [PLANNER_EXECUTOR]: AiPASS plans/reviews and the Executor edits files, runs tools and tests.
 * - [DIRECT]: AiPASS answers the request itself; no work order is dispatched to an Executor.
 */
enum class AiPassExecutionMode(val storageId: String) {
    NORMAL("normal"),
    PLANNER_EXECUTOR("planner_executor"),
    DIRECT("direct"),
    ;

    companion object {
        fun fromStorage(value: String?): AiPassExecutionMode =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase(Locale.ROOT) }
                ?: PLANNER_EXECUTOR
    }
}

enum class AiPassContextPolicy(val storageId: String) {
    MINIMAL_DIFF("minimal_diff"),
    RELEVANT_FILES("relevant_files"),
    SUMMARY_ONLY("summary_only"),
    ;

    companion object {
        fun fromStorage(value: String?): AiPassContextPolicy =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase(Locale.ROOT) } ?: RELEVANT_FILES
    }
}

/**
 * Isolated configuration for the native AiPASS composite provider.
 *
 * Stored independently from all other providers so switching away from AiPASS
 * never loses AiPASS settings, and changing the Executor inside AiPASS never
 * overwrites that provider's standalone single-agent configuration.
 */
data class AiPassProviderConfig(
    // Brain configuration (AiPASS is always the fixed Primary Brain)
    val sessionMode: AiPassSessionMode = AiPassSessionMode.AUTHORIZED_SESSION_BRIDGE,
    val executionMode: AiPassExecutionMode = AiPassExecutionMode.PLANNER_EXECUTOR,
    val endpointUrl: String = "",
    val authType: AiPassAuthType = AiPassAuthType.SESSION_TOKEN,
    val wireProtocol: AiPassWireProtocol = AiPassWireProtocol.OPENAI_CHAT,
    val plannerModel: String = "",
    val customHeaders: String = "",
    val quotaNote: String = "",
    // Executor configuration (any existing non-AiPASS Orqen provider)
    val executorAgent: AgentKind = AgentKind.CLAUDE_CODE,
    val executorProviderKind: ProviderKind = ProviderKind.DEEPSEEK,
    val executorModel: String = ProviderKind.DEEPSEEK.defaultModel,
    val executorReasoningEffort: String = "low",
    val permissionPolicy: AiPassPermissionPolicy = AiPassPermissionPolicy.REQUIRE_APPROVAL,
    // Workflow limits & context policy
    val maxCollaborationRounds: Int = CollaborationLimits.DEFAULT_MAX_ROUNDS,
    val maxIterations: Int = 6,
    val maxRetriesPerTask: Int = 2,
    val taskTimeoutSeconds: Int = 300,
    val maxBudgetUsd: Double? = null,
    val contextPolicy: AiPassContextPolicy = AiPassContextPolicy.RELEVANT_FILES,
    // Local pacing that keeps AiPASS traffic at a human-like rate (never a burst/attack).
    val minRequestIntervalSeconds: Int = 3,
    val maxRequestsPerMinute: Int = 12,
) {
    /** Guarantees AiPASS can never select itself as its own Executor (no recursive loop). */
    val safeExecutorAgent: AgentKind
        get() = sanitizeExecutorAgent(executorAgent)

    val executorDisplayLabel: String
        get() = when (safeExecutorAgent) {
            AgentKind.ANTIGRAVITY -> "Antigravity"
            AgentKind.CLAUDE_CODE, AgentKind.DEEPSEEK_HARNESS -> executorProviderKind.title
            AgentKind.AIPASS -> AgentKind.CLAUDE_CODE.title
        }

    fun sanitized(): AiPassProviderConfig = copy(
        endpointUrl = endpointUrl.trim(),
        plannerModel = plannerModel.trim(),
        executorAgent = sanitizeExecutorAgent(executorAgent),
        executorModel = executorModel.trim(),
        maxCollaborationRounds = maxCollaborationRounds.coerceIn(1, 30),
        maxIterations = maxIterations.coerceIn(1, 20),
        maxRetriesPerTask = maxRetriesPerTask.coerceIn(0, 5),
        taskTimeoutSeconds = taskTimeoutSeconds.coerceIn(30, 1800),
        minRequestIntervalSeconds = minRequestIntervalSeconds.coerceIn(1, 60),
        maxRequestsPerMinute = maxRequestsPerMinute.coerceIn(1, 60),
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("sessionMode", sessionMode.storageId)
        put("executionMode", executionMode.storageId)
        put("endpointUrl", endpointUrl)
        put("authType", authType.storageId)
        put("wireProtocol", wireProtocol.storageId)
        put("plannerModel", plannerModel)
        put("customHeaders", customHeaders)
        put("quotaNote", quotaNote)
        put("executorAgent", safeExecutorAgent.stableId)
        put("executorProviderKind", executorProviderKind.name)
        put("executorModel", executorModel)
        put("executorReasoningEffort", executorReasoningEffort)
        put("permissionPolicy", permissionPolicy.storageId)
        put("maxCollaborationRounds", maxCollaborationRounds)
        put("maxIterations", maxIterations)
        put("maxRetriesPerTask", maxRetriesPerTask)
        put("taskTimeoutSeconds", taskTimeoutSeconds)
        maxBudgetUsd?.let { put("maxBudgetUsd", it) }
        put("contextPolicy", contextPolicy.storageId)
        put("minRequestIntervalSeconds", minRequestIntervalSeconds)
        put("maxRequestsPerMinute", maxRequestsPerMinute)
    }

    companion object {
        const val VAULT_KEY = "AIPASS"
        val DEFAULT = AiPassProviderConfig()

        /** Prevents recursive coordinator loops by disallowing AgentKind.AIPASS as Executor. */
        fun sanitizeExecutorAgent(candidate: AgentKind): AgentKind =
            if (candidate == AgentKind.AIPASS) AgentKind.CLAUDE_CODE else candidate

        /** All valid Executor agents selectable inside AiPASS settings (never includes AiPASS). */
        fun allowedExecutorAgents(): List<AgentKind> =
            AgentKind.entries.filterNot { it == AgentKind.AIPASS }

        fun fromJson(json: JSONObject): AiPassProviderConfig {
            val agent = sanitizeExecutorAgent(AgentKind.fromStored(json.optString("executorAgent")))
            val providerKind = runCatching {
                ProviderKind.valueOf(json.optString("executorProviderKind", ProviderKind.DEEPSEEK.name))
            }.getOrDefault(ProviderKind.DEEPSEEK)
            return AiPassProviderConfig(
                sessionMode = AiPassSessionMode.fromStorage(json.optString("sessionMode")),
                executionMode = AiPassExecutionMode.fromStorage(json.optString("executionMode")),
                endpointUrl = json.optString("endpointUrl", ""),
                authType = AiPassAuthType.fromStorage(json.optString("authType")),
                wireProtocol = AiPassWireProtocol.fromStorage(json.optString("wireProtocol")),
                plannerModel = json.optString("plannerModel", ""),
                customHeaders = json.optString("customHeaders", ""),
                quotaNote = json.optString("quotaNote", ""),
                executorAgent = agent,
                executorProviderKind = providerKind,
                executorModel = json.optString("executorModel", providerKind.defaultModel),
                executorReasoningEffort = json.optString("executorReasoningEffort", "low"),
                permissionPolicy = AiPassPermissionPolicy.fromStorage(json.optString("permissionPolicy")),
                maxCollaborationRounds = json.optInt("maxCollaborationRounds", CollaborationLimits.DEFAULT_MAX_ROUNDS).coerceIn(1, 30),
                maxIterations = json.optInt("maxIterations", 6).coerceIn(1, 20),
                maxRetriesPerTask = json.optInt("maxRetriesPerTask", 2).coerceIn(0, 5),
                taskTimeoutSeconds = json.optInt("taskTimeoutSeconds", 300).coerceIn(30, 1800),
                maxBudgetUsd = if (json.has("maxBudgetUsd")) json.optDouble("maxBudgetUsd") else null,
                contextPolicy = AiPassContextPolicy.fromStorage(json.optString("contextPolicy")),
                minRequestIntervalSeconds = json.optInt("minRequestIntervalSeconds", 3).coerceIn(1, 60),
                maxRequestsPerMinute = json.optInt("maxRequestsPerMinute", 12).coerceIn(1, 60),
            ).sanitized()
        }
    }
}

/** Per-session snapshot isolating AiPASS Brain & Executor choices from other chat sessions. */
data class AiPassSessionSnapshot(
    val sessionKey: String,
    val config: AiPassProviderConfig,
    val capturedAtMillis: Long = System.currentTimeMillis(),
)
