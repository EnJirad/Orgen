package com.orqen.harness.aipass

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Native Structured Work Order inspired by AI-Bridge Coordinator's work-order protocol.
 * Dispatched from the AiPASS Brain to the selected Executor.
 */
data class StructuredWorkOrder(
    val taskId: String = "task-${UUID.randomUUID().toString().take(8)}",
    val sessionId: String,
    val planVersion: Int = 1,
    val objective: String,
    val implementationInstructions: String,
    val relevantFiles: List<String> = emptyList(),
    val allowedOperations: List<String> = listOf("read", "edit", "create", "test"),
    val dependencies: List<String> = emptyList(),
    val constraints: List<String> = emptyList(),
    val acceptanceCriteria: List<String> = emptyList(),
    val timeoutSeconds: Int = 300,
    val permissionRequirements: String = "orqen_standard",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("taskId", taskId)
        put("sessionId", sessionId)
        put("planVersion", planVersion)
        put("objective", objective)
        put("implementationInstructions", implementationInstructions)
        put("relevantFiles", JSONArray(relevantFiles))
        put("allowedOperations", JSONArray(allowedOperations))
        put("dependencies", JSONArray(dependencies))
        put("constraints", JSONArray(constraints))
        put("acceptanceCriteria", JSONArray(acceptanceCriteria))
        put("timeoutSeconds", timeoutSeconds)
        put("permissionRequirements", permissionRequirements)
    }

    companion object {
        fun fromJson(json: JSONObject, sessionId: String, defaultPlanVersion: Int, defaultTimeoutSeconds: Int): StructuredWorkOrder =
            StructuredWorkOrder(
                taskId = json.optString("taskId").ifBlank { "task-${UUID.randomUUID().toString().take(8)}" },
                sessionId = sessionId,
                planVersion = json.optInt("planVersion", defaultPlanVersion).coerceAtLeast(1),
                objective = json.optString("objective").ifBlank { json.optString("title", "Execute planned step") },
                implementationInstructions = json.optString("implementationInstructions")
                    .ifBlank { json.optString("instructions", "") },
                relevantFiles = json.optJSONArray("relevantFiles").toStringList(),
                allowedOperations = json.optJSONArray("allowedOperations").toStringList()
                    .ifEmpty { listOf("read", "edit", "create", "test") },
                dependencies = json.optJSONArray("dependencies").toStringList(),
                constraints = json.optJSONArray("constraints").toStringList(),
                acceptanceCriteria = json.optJSONArray("acceptanceCriteria").toStringList(),
                timeoutSeconds = json.optInt("timeoutSeconds", defaultTimeoutSeconds).coerceIn(30, 1800),
                permissionRequirements = json.optString("permissionRequirements", "orqen_standard"),
            )
    }
}

enum class ExecutionStatus { COMPLETED, FAILED, BLOCKED, CANCELLED, NEEDS_APPROVAL }

data class CommandEvidence(
    val command: String,
    val exitCode: Int? = null,
    val outputExcerpt: String = "",
)

/**
 * Verifiable execution evidence returned by the Executor back to AiPASS.
 * AiPASS never relies solely on the executor's prose summary as proof of completion.
 */
data class ExecutionEvidence(
    val taskId: String,
    val status: ExecutionStatus,
    val modifiedFiles: List<String> = emptyList(),
    val gitDiffExcerpt: String = "",
    val commandResults: List<CommandEvidence> = emptyList(),
    val buildResult: String? = null,
    val testResult: String? = null,
    val errorDetails: String? = null,
    val blockers: List<String> = emptyList(),
    val executorSummary: String = "",
) {
    /** True only when concrete file/diff/command/build/test evidence exists (not prose alone). */
    val hasVerifiableEvidence: Boolean
        get() = modifiedFiles.isNotEmpty() ||
            gitDiffExcerpt.isNotBlank() ||
            commandResults.isNotEmpty() ||
            !buildResult.isNullOrBlank() ||
            !testResult.isNullOrBlank()
}

enum class AiPassDecisionAction {
    DISPATCH_WORK_ORDER,
    COMPLETE,
    REQUEST_CONTEXT,
    REQUEST_USER_INPUT,
    FAIL,
}

/** Structured decision returned by the AiPASS Brain at planning or review stage. */
data class AiPassPlanDecision(
    val action: AiPassDecisionAction,
    val planVersion: Int = 1,
    val summary: String = "",
    val workOrder: StructuredWorkOrder? = null,
    val finalResponse: String? = null,
    val userQuestion: String? = null,
    val requestedFiles: List<String> = emptyList(),
    val errorMessage: String? = null,
)

private fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    val out = mutableListOf<String>()
    for (i in 0 until length()) {
        optString(i).takeIf(String::isNotBlank)?.let(out::add)
    }
    return out
}
