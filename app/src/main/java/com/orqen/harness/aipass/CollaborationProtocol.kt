package com.orqen.harness.aipass

import org.json.JSONObject
import java.util.UUID

/**
 * All structured message types exchanged bidirectionally between AiPASS
 * (Planner / Reviewer) and the selected Orqen Coding Agent (Executor).
 */
enum class CollaborationMessageType {
    USER_REQUEST,
    CONTEXT_REQUEST,
    CONTEXT_RESPONSE,
    PLAN,
    TASK,
    TASK_RESULT,
    QUESTION,
    ANSWER,
    BLOCKER,
    ERROR,
    REVIEW,
    REPLAN,
    COMPLETED,
    CANCELLED,
}

enum class CollaborationActor {
    USER,
    AIPASS_PLANNER,
    AIPASS_REVIEWER,
    EXECUTOR,
    COORDINATOR,
}

/**
 * Structured, schema-validated message exchanged in the bidirectional
 * AiPASS <-> Executor collaboration protocol.
 */
data class CollaborationMessage(
    val messageId: String = UUID.randomUUID().toString(),
    val workflowId: String,
    val sessionId: String,
    val taskId: String = "",
    val sender: CollaborationActor,
    val receiver: CollaborationActor,
    val messageType: CollaborationMessageType,
    val content: String,
    val parentMessageId: String? = null,
    val planVersion: Int = 1,
    val timestamp: Long = System.currentTimeMillis(),
) {
    fun validate(): List<String> = buildList {
        if (messageId.isBlank()) add("messageId is required")
        if (workflowId.isBlank()) add("workflowId is required")
        if (sessionId.isBlank()) add("sessionId is required")
        if (planVersion < 1) add("planVersion must be >= 1")
        if (timestamp <= 0L) add("timestamp must be positive")
        if (messageType in setOf(
                CollaborationMessageType.USER_REQUEST,
                CollaborationMessageType.TASK,
                CollaborationMessageType.QUESTION,
                CollaborationMessageType.ANSWER,
                CollaborationMessageType.COMPLETED,
            ) && content.isBlank()
        ) {
            add("content is required for ${messageType.name}")
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("messageId", messageId)
        put("workflowId", workflowId)
        put("sessionId", sessionId)
        put("taskId", taskId)
        put("sender", sender.name)
        put("receiver", receiver.name)
        put("messageType", messageType.name)
        put("content", content)
        parentMessageId?.let { put("parentMessageId", it) }
        put("planVersion", planVersion)
        put("timestamp", timestamp)
    }

    companion object {
        fun fromJson(json: JSONObject): CollaborationMessage? = runCatching {
            CollaborationMessage(
                messageId = json.getString("messageId"),
                workflowId = json.getString("workflowId"),
                sessionId = json.getString("sessionId"),
                taskId = json.optString("taskId", ""),
                sender = CollaborationActor.valueOf(json.getString("sender")),
                receiver = CollaborationActor.valueOf(json.getString("receiver")),
                messageType = CollaborationMessageType.valueOf(json.getString("messageType")),
                content = json.optString("content", ""),
                parentMessageId = json.optString("parentMessageId").takeIf(String::isNotBlank),
                planVersion = json.optInt("planVersion", 1).coerceAtLeast(1),
                timestamp = json.optLong("timestamp", 0L),
            )
        }.getOrNull()
    }
}

/** Explicit completion lifecycle for any response arriving from an AiPASS transport. */
enum class AiPassResponseStatus {
    WAITING,
    GENERATING,
    COMPLETED,
    INTERRUPTED,
    FAILED,
    CANCELLED,
    ;

    val isExecutable: Boolean get() = this == COMPLETED
    val isTerminal: Boolean get() = this == COMPLETED || this == INTERRUPTED || this == FAILED || this == CANCELLED
}

data class AiPassResponseEnvelope(
    val requestId: String,
    val messageId: String,
    val workflowId: String,
    val sessionId: String,
    val taskId: String = "",
    val sequence: Int = 0,
    val status: AiPassResponseStatus,
    val content: String = "",
    val error: String? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val cacheReadTokens: Long? = null,
    val durationMs: Long = 0L,
    val model: String = "",
    val timestamp: Long = System.currentTimeMillis(),
)

sealed interface ResponseValidationResult {
    data object Valid : ResponseValidationResult
    data class Rejected(val reason: String) : ResponseValidationResult
}

/**
 * Enforces strict response integrity before any AiPASS output is fed into
 * the Coordinator or dispatched to the Executor.
 *
 * Prevents:
 * - partial / still-generating responses from being executed
 * - duplicate message IDs
 * - stale / cross-session / cross-workflow / wrong-task contamination
 * - out-of-order sequence numbers
 * - empty or incomplete instructions
 */
class AiPassResponseValidator(
    private val expectedWorkflowId: String,
    private val expectedSessionId: String,
) {
    private val seenMessageIds = mutableSetOf<String>()
    private var lastSequence: Int = -1

    fun validate(
        envelope: AiPassResponseEnvelope,
        expectedTaskId: String = "",
    ): ResponseValidationResult {
        if (!envelope.status.isExecutable) {
            return ResponseValidationResult.Rejected(
                "Response is not completed (status=${envelope.status.name}); partial responses are never executed.",
            )
        }
        if (envelope.workflowId != expectedWorkflowId) {
            return ResponseValidationResult.Rejected(
                "Cross-workflow contamination rejected (expected=$expectedWorkflowId, actual=${envelope.workflowId}).",
            )
        }
        if (envelope.sessionId != expectedSessionId) {
            return ResponseValidationResult.Rejected(
                "Cross-session contamination rejected (expected=$expectedSessionId, actual=${envelope.sessionId}).",
            )
        }
        if (expectedTaskId.isNotBlank() && envelope.taskId.isNotBlank() && envelope.taskId != expectedTaskId) {
            return ResponseValidationResult.Rejected(
                "Stale task response rejected (expected=$expectedTaskId, actual=${envelope.taskId}).",
            )
        }
        if (envelope.messageId.isBlank() || !seenMessageIds.add(envelope.messageId)) {
            return ResponseValidationResult.Rejected(
                "Duplicate or empty messageId rejected (${envelope.messageId}).",
            )
        }
        if (envelope.sequence < lastSequence) {
            return ResponseValidationResult.Rejected(
                "Out-of-order response rejected (sequence=${envelope.sequence} < last=$lastSequence).",
            )
        }
        if (envelope.content.isBlank()) {
            return ResponseValidationResult.Rejected("Incomplete or empty response content.")
        }
        lastSequence = envelope.sequence
        return ResponseValidationResult.Valid
    }
}
