package com.orqen.harness.aipass

import com.orqen.harness.intelligence.UsageDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Single-line user-facing collaboration phase shown in the Minimal Chat UI. */
enum class CollaborationPhase {
    ANALYZING,
    PLANNING,
    EXECUTING,
    EXECUTOR_ASKING,
    REVIEWING,
    PAUSED,
    COMPLETED,
    BLOCKED,
    CANCELLED,
}

data class CollaborationLimits(
    val maxCollaborationRounds: Int = DEFAULT_MAX_ROUNDS,
    val maxTaskRetries: Int = 2,
    val maxWorkflowDurationMs: Long = 20 * 60_000L,
    val maxTokensBudget: Long? = null,
    val maxCostUsdBudget: Double? = null,
) {
    companion object {
        const val DEFAULT_MAX_ROUNDS = 10
    }
}

/** Honest role-separated usage telemetry (never fabricates unavailable metrics). */
data class CollaborationRoleUsage(
    val requests: Int = 0,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val cacheReadTokens: Long? = null,
    val durationMs: Long = 0L,
    val estimatedCostUsd: Double? = null,
    val dataSource: UsageDataSource = UsageDataSource.LOCAL_ESTIMATE,
) {
    val knownTotalTokens: Long get() = (inputTokens ?: 0L) + (outputTokens ?: 0L)

    fun plus(
        inTok: Long?,
        outTok: Long?,
        cacheTok: Long?,
        durMs: Long,
        source: UsageDataSource,
    ): CollaborationRoleUsage = copy(
        requests = requests + 1,
        inputTokens = mergeNullableLong(inputTokens, inTok),
        outputTokens = mergeNullableLong(outputTokens, outTok),
        cacheReadTokens = mergeNullableLong(cacheReadTokens, cacheTok),
        durationMs = durationMs + durMs.coerceAtLeast(0L),
        dataSource = if (source == UsageDataSource.PROVIDER_REPORTED && requests == 0) {
            UsageDataSource.PROVIDER_REPORTED
        } else if (dataSource == UsageDataSource.PROVIDER_REPORTED && source == UsageDataSource.PROVIDER_REPORTED) {
            UsageDataSource.PROVIDER_REPORTED
        } else {
            UsageDataSource.LOCAL_ESTIMATE
        },
    )

    private fun mergeNullableLong(a: Long?, b: Long?): Long? = when {
        a == null && b == null -> null
        else -> (a ?: 0L) + (b ?: 0L)
    }
}

data class CollaborationUsageBreakdown(
    val planner: CollaborationRoleUsage = CollaborationRoleUsage(),
    val reviewer: CollaborationRoleUsage = CollaborationRoleUsage(),
    val executor: CollaborationRoleUsage = CollaborationRoleUsage(),
) {
    val totalRequests: Int get() = planner.requests + reviewer.requests + executor.requests
    val totalKnownTokens: Long get() = planner.knownTotalTokens + reviewer.knownTotalTokens + executor.knownTotalTokens
    val totalDurationMs: Long get() = planner.durationMs + reviewer.durationMs + executor.durationMs
}

data class CollaborationWorkflowSnapshot(
    val workflowId: String,
    val sessionId: String,
    val phase: CollaborationPhase = CollaborationPhase.ANALYZING,
    val round: Int = 0,
    val planVersion: Int = 1,
    val executedTaskIds: Set<String> = emptySet(),
    val messages: List<CollaborationMessage> = emptyList(),
    val usage: CollaborationUsageBreakdown = CollaborationUsageBreakdown(),
    val finalResponse: String = "",
    val blockerReason: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("workflowId", workflowId)
        put("sessionId", sessionId)
        put("phase", phase.name)
        put("round", round)
        put("planVersion", planVersion)
        put("executedTaskIds", JSONArray().apply { executedTaskIds.forEach(::put) })
        put("messages", JSONArray().apply { messages.forEach { put(it.toJson()) } })
        put("finalResponse", finalResponse)
        blockerReason?.let { put("blockerReason", it) }
        put("updatedAtMs", updatedAtMs)
    }

    companion object {
        fun fromJson(json: JSONObject): CollaborationWorkflowSnapshot? = runCatching {
            val taskIds = buildSet {
                val arr = json.optJSONArray("executedTaskIds")
                if (arr != null) for (i in 0 until arr.length()) add(arr.getString(i))
            }
            val msgs = buildList {
                val arr = json.optJSONArray("messages")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        CollaborationMessage.fromJson(arr.getJSONObject(i))?.let(::add)
                    }
                }
            }
            CollaborationWorkflowSnapshot(
                workflowId = json.getString("workflowId"),
                sessionId = json.getString("sessionId"),
                phase = CollaborationPhase.valueOf(json.optString("phase", CollaborationPhase.ANALYZING.name)),
                round = json.optInt("round", 0),
                planVersion = json.optInt("planVersion", 1),
                executedTaskIds = taskIds,
                messages = msgs,
                finalResponse = json.optString("finalResponse", ""),
                blockerReason = json.optString("blockerReason").takeIf(String::isNotBlank),
                updatedAtMs = json.optLong("updatedAtMs", 0L),
            )
        }.getOrNull()
    }
}

interface CollaborationWorkflowStore {
    fun save(snapshot: CollaborationWorkflowSnapshot)
    fun load(workflowId: String): CollaborationWorkflowSnapshot?
}

class InMemoryCollaborationWorkflowStore : CollaborationWorkflowStore {
    private val map = linkedMapOf<String, CollaborationWorkflowSnapshot>()
    override fun save(snapshot: CollaborationWorkflowSnapshot) {
        map[snapshot.workflowId] = snapshot
    }
    override fun load(workflowId: String): CollaborationWorkflowSnapshot? = map[workflowId]
}

/** Result returned by the Executor for one structured work order. */
sealed interface ExecutorStepOutcome {
    data class Completed(
        val evidence: String,
        val changedFiles: List<String> = emptyList(),
        val inputTokens: Long? = null,
        val outputTokens: Long? = null,
        val durationMs: Long = 0L,
    ) : ExecutorStepOutcome

    data class Question(val question: String) : ExecutorStepOutcome
    data class Blocker(val reason: String) : ExecutorStepOutcome
    data class Error(val error: String) : ExecutorStepOutcome
}

/**
 * Native Kotlin Bidirectional Collaboration Coordinator (AiPASS <-> Existing Coding Agent).
 *
 * - Decoupled from WebView and transport implementation: works identically with
 *   [ManualWebAiPassTransport] or any authorized automatic [AiPassMessageTransport].
 * - Enforces [AiPassResponseValidator] integrity checks on every AiPASS response.
 * - Enforces [CollaborationLimits] loop protection (rounds, retries, duration,
 *   token budget, duplicate questions, duplicate errors, no-progress detection,
 *   pause/resume, and cancellation).
 * - Persists [CollaborationWorkflowSnapshot] with `executedTaskIds` so recovery
 *   never re-executes side-effect tasks already completed.
 */
class BidirectionalCollaborationCoordinator(
    private val transport: AiPassMessageTransport,
    private val limits: CollaborationLimits = CollaborationLimits(),
    private val store: CollaborationWorkflowStore = InMemoryCollaborationWorkflowStore(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val contextCollector: suspend (query: String) -> String = { "" },
    private val executorHandler: suspend (task: CollaborationMessage, answerToQuestion: String?) -> ExecutorStepOutcome,
) {
    private val _paused = MutableStateFlow(false)
    private val _cancelled = MutableStateFlow(false)
    private val _snapshot = MutableStateFlow<CollaborationWorkflowSnapshot?>(null)
    val snapshot: StateFlow<CollaborationWorkflowSnapshot?> = _snapshot.asStateFlow()

    fun pause() {
        _paused.value = true
        _snapshot.value?.let { current ->
            if (current.phase != CollaborationPhase.COMPLETED && current.phase != CollaborationPhase.CANCELLED) {
                emit(current.copy(phase = CollaborationPhase.PAUSED, updatedAtMs = clock()))
            }
        }
    }

    fun resume() {
        _paused.value = false
    }

    fun cancel() {
        _cancelled.value = true
        _paused.value = false
        transport.getConversationState().activeRequestId?.let(transport::cancelRequest)
    }

    suspend fun run(
        userRequest: String,
        workflowId: String = UUID.randomUUID().toString(),
        sessionId: String = UUID.randomUUID().toString(),
    ): CollaborationWorkflowSnapshot {
        val startedAt = clock()
        val validator = AiPassResponseValidator(workflowId, sessionId)
        val seenQuestions = mutableSetOf<String>()
        val seenErrors = mutableSetOf<String>()
        val taskRetryCounts = mutableMapOf<String, Int>()
        var consecutiveNoProgress = 0

        val recovered = store.load(workflowId)
        var state = recovered ?: CollaborationWorkflowSnapshot(
            workflowId = workflowId,
            sessionId = sessionId,
            phase = CollaborationPhase.ANALYZING,
            messages = listOf(
                CollaborationMessage(
                    workflowId = workflowId,
                    sessionId = sessionId,
                    sender = CollaborationActor.USER,
                    receiver = CollaborationActor.AIPASS_PLANNER,
                    messageType = CollaborationMessageType.USER_REQUEST,
                    content = redactSecrets(userRequest),
                    timestamp = startedAt,
                ),
            ),
            updatedAtMs = startedAt,
        )
        emit(state)

        var pendingPromptForAiPass = buildInitialPlannerPrompt(userRequest)
        var actorRole = CollaborationActor.AIPASS_PLANNER

        try {
            while (state.round < limits.maxCollaborationRounds) {
                if (_cancelled.value) {
                    return terminateCancelled(state)
                }
                if (_paused.value) {
                    emit(state.copy(phase = CollaborationPhase.PAUSED, updatedAtMs = clock()))
                    _paused.first { !it || _cancelled.value }
                    if (_cancelled.value) return terminateCancelled(state)
                }
                if (clock() - startedAt > limits.maxWorkflowDurationMs) {
                    return terminateBlocked(state, "Workflow duration limit exceeded (${limits.maxWorkflowDurationMs / 1000}s).")
                }
                val tokenBudget = limits.maxTokensBudget
                if (tokenBudget != null && state.usage.totalKnownTokens > tokenBudget) {
                    return terminateBlocked(state, "Token budget exceeded (${state.usage.totalKnownTokens} > $tokenBudget).")
                }

                val nextRound = state.round + 1
                val activePhase = if (actorRole == CollaborationActor.AIPASS_REVIEWER) {
                    CollaborationPhase.REVIEWING
                } else if (nextRound == 1) {
                    CollaborationPhase.ANALYZING
                } else {
                    CollaborationPhase.PLANNING
                }
                state = state.copy(round = nextRound, phase = activePhase, updatedAtMs = clock())
                emit(state)

                val requestId = transport.sendMessage(
                    AiPassOutgoingRequest(
                        workflowId = workflowId,
                        sessionId = sessionId,
                        systemPrompt = COLLABORATION_SYSTEM_PROMPT,
                        userPrompt = pendingPromptForAiPass,
                        actorRole = actorRole,
                    ),
                )
                val envelope = transport.awaitResponseCompletion(requestId)
                if (envelope.status == AiPassResponseStatus.CANCELLED || _cancelled.value) {
                    return terminateCancelled(state)
                }

                when (val validation = validator.validate(envelope)) {
                    is ResponseValidationResult.Rejected -> {
                        return terminateBlocked(state, "AiPASS response validation failed: ${validation.reason}")
                    }
                    ResponseValidationResult.Valid -> Unit
                }

                val updatedUsage = if (actorRole == CollaborationActor.AIPASS_REVIEWER) {
                    state.usage.copy(
                        reviewer = state.usage.reviewer.plus(
                            envelope.inputTokens,
                            envelope.outputTokens,
                            envelope.cacheReadTokens,
                            envelope.durationMs,
                            if (envelope.inputTokens != null) UsageDataSource.PROVIDER_REPORTED else UsageDataSource.LOCAL_ESTIMATE,
                        ),
                    )
                } else {
                    state.usage.copy(
                        planner = state.usage.planner.plus(
                            envelope.inputTokens,
                            envelope.outputTokens,
                            envelope.cacheReadTokens,
                            envelope.durationMs,
                            if (envelope.inputTokens != null) UsageDataSource.PROVIDER_REPORTED else UsageDataSource.LOCAL_ESTIMATE,
                        ),
                    )
                }
                state = state.copy(usage = updatedUsage, updatedAtMs = clock())

                val directive = parseDirective(envelope.content)
                when (directive.type) {
                    CollaborationMessageType.COMPLETED -> {
                        val doneMsg = CollaborationMessage(
                            workflowId = workflowId,
                            sessionId = sessionId,
                            sender = actorRole,
                            receiver = CollaborationActor.USER,
                            messageType = CollaborationMessageType.COMPLETED,
                            content = directive.content,
                            planVersion = state.planVersion,
                            timestamp = clock(),
                        )
                        state = state.copy(
                            phase = CollaborationPhase.COMPLETED,
                            messages = state.messages + doneMsg,
                            finalResponse = directive.content,
                            updatedAtMs = clock(),
                        )
                        emit(state)
                        return state
                    }

                    CollaborationMessageType.CONTEXT_REQUEST -> {
                        val reqMsg = CollaborationMessage(
                            workflowId = workflowId,
                            sessionId = sessionId,
                            sender = CollaborationActor.AIPASS_PLANNER,
                            receiver = CollaborationActor.COORDINATOR,
                            messageType = CollaborationMessageType.CONTEXT_REQUEST,
                            content = directive.content,
                            planVersion = state.planVersion,
                            timestamp = clock(),
                        )
                        val collected = redactSecrets(contextCollector(directive.content))
                        val respMsg = CollaborationMessage(
                            workflowId = workflowId,
                            sessionId = sessionId,
                            sender = CollaborationActor.COORDINATOR,
                            receiver = CollaborationActor.AIPASS_PLANNER,
                            messageType = CollaborationMessageType.CONTEXT_RESPONSE,
                            content = collected.ifBlank { "(No matching files found)" },
                            parentMessageId = reqMsg.messageId,
                            planVersion = state.planVersion,
                            timestamp = clock(),
                        )
                        state = state.copy(messages = state.messages + reqMsg + respMsg, updatedAtMs = clock())
                        emit(state)
                        pendingPromptForAiPass = "CONTEXT_RESPONSE:\n${respMsg.content}"
                        actorRole = CollaborationActor.AIPASS_PLANNER
                    }

                    CollaborationMessageType.TASK, CollaborationMessageType.PLAN, CollaborationMessageType.REPLAN -> {
                        val taskId = directive.taskId.ifBlank { "task-r$nextRound-v${state.planVersion}" }
                        val nextPlanVersion = if (directive.type == CollaborationMessageType.REPLAN) {
                            state.planVersion + 1
                        } else {
                            state.planVersion
                        }
                        // Side-effect guard: never re-execute a taskId that already completed before recovery
                        if (taskId in state.executedTaskIds) {
                            consecutiveNoProgress++
                            if (consecutiveNoProgress >= 2) {
                                return terminateBlocked(state, "No-progress loop detected (duplicate taskId=$taskId).")
                            }
                            pendingPromptForAiPass = "Task '$taskId' was already completed. Please review or issue the next task."
                            actorRole = CollaborationActor.AIPASS_REVIEWER
                            continue
                        }

                        val taskMsg = CollaborationMessage(
                            workflowId = workflowId,
                            sessionId = sessionId,
                            taskId = taskId,
                            sender = CollaborationActor.AIPASS_PLANNER,
                            receiver = CollaborationActor.EXECUTOR,
                            messageType = CollaborationMessageType.TASK,
                            content = directive.content,
                            planVersion = nextPlanVersion,
                            timestamp = clock(),
                        )
                        state = state.copy(
                            phase = CollaborationPhase.EXECUTING,
                            planVersion = nextPlanVersion,
                            messages = state.messages + taskMsg,
                            updatedAtMs = clock(),
                        )
                        emit(state)

                        val execOutcome = executorHandler(taskMsg, null)
                        when (execOutcome) {
                            is ExecutorStepOutcome.Completed -> {
                                consecutiveNoProgress = 0
                                val resultMsg = CollaborationMessage(
                                    workflowId = workflowId,
                                    sessionId = sessionId,
                                    taskId = taskId,
                                    sender = CollaborationActor.EXECUTOR,
                                    receiver = CollaborationActor.AIPASS_REVIEWER,
                                    messageType = CollaborationMessageType.TASK_RESULT,
                                    content = redactSecrets(execOutcome.evidence),
                                    parentMessageId = taskMsg.messageId,
                                    planVersion = nextPlanVersion,
                                    timestamp = clock(),
                                )
                                state = state.copy(
                                    executedTaskIds = state.executedTaskIds + taskId,
                                    messages = state.messages + resultMsg,
                                    usage = state.usage.copy(
                                        executor = state.usage.executor.plus(
                                            execOutcome.inputTokens,
                                            execOutcome.outputTokens,
                                            null,
                                            execOutcome.durationMs,
                                            if (execOutcome.inputTokens != null) UsageDataSource.PROVIDER_REPORTED else UsageDataSource.LOCAL_ESTIMATE,
                                        ),
                                    ),
                                    updatedAtMs = clock(),
                                )
                                emit(state)
                                pendingPromptForAiPass = "TASK_RESULT (taskId=$taskId):\n${resultMsg.content}\n\nPlease REVIEW and reply with COMPLETED, TASK, or REPLAN."
                                actorRole = CollaborationActor.AIPASS_REVIEWER
                            }

                            is ExecutorStepOutcome.Question -> {
                                val signature = execOutcome.question.trim().lowercase()
                                if (!seenQuestions.add(signature)) {
                                    return terminateBlocked(state, "Duplicate Executor question detected; stopped to prevent infinite loop.")
                                }
                                val qMsg = CollaborationMessage(
                                    workflowId = workflowId,
                                    sessionId = sessionId,
                                    taskId = taskId,
                                    sender = CollaborationActor.EXECUTOR,
                                    receiver = CollaborationActor.AIPASS_PLANNER,
                                    messageType = CollaborationMessageType.QUESTION,
                                    content = redactSecrets(execOutcome.question),
                                    parentMessageId = taskMsg.messageId,
                                    planVersion = nextPlanVersion,
                                    timestamp = clock(),
                                )
                                state = state.copy(
                                    phase = CollaborationPhase.EXECUTOR_ASKING,
                                    messages = state.messages + qMsg,
                                    updatedAtMs = clock(),
                                )
                                emit(state)
                                pendingPromptForAiPass = "EXECUTOR QUESTION (taskId=$taskId):\n${qMsg.content}\n\nProvide ANSWER or updated TASK."
                                actorRole = CollaborationActor.AIPASS_PLANNER
                            }

                            is ExecutorStepOutcome.Error -> {
                                val errSig = execOutcome.error.trim().lowercase().take(200)
                                val retries = (taskRetryCounts[taskId] ?: 0) + 1
                                taskRetryCounts[taskId] = retries
                                if (!seenErrors.add(errSig) || retries > limits.maxTaskRetries) {
                                    return terminateBlocked(state, "Repeated or retry-exhausted Executor error: ${execOutcome.error.take(200)}")
                                }
                                val errMsg = CollaborationMessage(
                                    workflowId = workflowId,
                                    sessionId = sessionId,
                                    taskId = taskId,
                                    sender = CollaborationActor.EXECUTOR,
                                    receiver = CollaborationActor.AIPASS_REVIEWER,
                                    messageType = CollaborationMessageType.ERROR,
                                    content = redactSecrets(execOutcome.error),
                                    parentMessageId = taskMsg.messageId,
                                    planVersion = nextPlanVersion,
                                    timestamp = clock(),
                                )
                                state = state.copy(messages = state.messages + errMsg, updatedAtMs = clock())
                                emit(state)
                                pendingPromptForAiPass = "EXECUTOR ERROR (taskId=$taskId, retry $retries/${limits.maxTaskRetries}):\n${errMsg.content}\n\nAnalyze and issue REPLAN."
                                actorRole = CollaborationActor.AIPASS_REVIEWER
                            }

                            is ExecutorStepOutcome.Blocker -> {
                                val blockMsg = CollaborationMessage(
                                    workflowId = workflowId,
                                    sessionId = sessionId,
                                    taskId = taskId,
                                    sender = CollaborationActor.EXECUTOR,
                                    receiver = CollaborationActor.COORDINATOR,
                                    messageType = CollaborationMessageType.BLOCKER,
                                    content = redactSecrets(execOutcome.reason),
                                    parentMessageId = taskMsg.messageId,
                                    planVersion = nextPlanVersion,
                                    timestamp = clock(),
                                )
                                return terminateBlocked(state.copy(messages = state.messages + blockMsg), execOutcome.reason)
                            }
                        }
                    }

                    CollaborationMessageType.BLOCKER -> {
                        return terminateBlocked(state, directive.content.ifBlank { "AiPASS reported a blocker." })
                    }

                    else -> {
                        val answerMsg = CollaborationMessage(
                            workflowId = workflowId,
                            sessionId = sessionId,
                            sender = actorRole,
                            receiver = CollaborationActor.USER,
                            messageType = CollaborationMessageType.COMPLETED,
                            content = directive.content,
                            planVersion = state.planVersion,
                            timestamp = clock(),
                        )
                        state = state.copy(
                            phase = CollaborationPhase.COMPLETED,
                            messages = state.messages + answerMsg,
                            finalResponse = directive.content,
                            updatedAtMs = clock(),
                        )
                        emit(state)
                        return state
                    }
                }
            }

            return terminateBlocked(
                state,
                "Reached maximum collaboration rounds (${limits.maxCollaborationRounds}). Completed ${state.executedTaskIds.size} task(s).",
            )
        } catch (cancelled: CancellationException) {
            terminateCancelled(state)
            throw cancelled
        }
    }

    private fun terminateBlocked(
        state: CollaborationWorkflowSnapshot,
        reason: String,
    ): CollaborationWorkflowSnapshot {
        val next = state.copy(
            phase = CollaborationPhase.BLOCKED,
            blockerReason = reason,
            updatedAtMs = clock(),
        )
        emit(next)
        return next
    }

    private fun terminateCancelled(state: CollaborationWorkflowSnapshot): CollaborationWorkflowSnapshot {
        val cancelMsg = CollaborationMessage(
            workflowId = state.workflowId,
            sessionId = state.sessionId,
            sender = CollaborationActor.COORDINATOR,
            receiver = CollaborationActor.USER,
            messageType = CollaborationMessageType.CANCELLED,
            content = "Collaboration cancelled by user.",
            planVersion = state.planVersion,
            timestamp = clock(),
        )
        val next = state.copy(
            phase = CollaborationPhase.CANCELLED,
            messages = state.messages + cancelMsg,
            blockerReason = "Cancelled by user",
            updatedAtMs = clock(),
        )
        emit(next)
        return next
    }

    private fun emit(snapshot: CollaborationWorkflowSnapshot) {
        _snapshot.value = snapshot
        store.save(snapshot)
    }

    private data class ParsedDirective(
        val type: CollaborationMessageType,
        val taskId: String = "",
        val content: String = "",
    )

    private fun parseDirective(raw: String): ParsedDirective {
        val trimmed = raw.trim()
        val jsonCandidate = Regex("```(?:json)?\\s*(\\{[\\s\\S]*?\\})\\s*```")
            .find(trimmed)?.groupValues?.get(1) ?: trimmed
        val obj = runCatching { JSONObject(jsonCandidate) }.getOrNull()
        if (obj != null && obj.has("messageType")) {
            val type = runCatching {
                CollaborationMessageType.valueOf(obj.optString("messageType").uppercase())
            }.getOrDefault(CollaborationMessageType.COMPLETED)
            return ParsedDirective(
                type = type,
                taskId = obj.optString("taskId", ""),
                content = obj.optString("content", trimmed),
            )
        }
        return ParsedDirective(CollaborationMessageType.COMPLETED, content = trimmed)
    }

    private fun buildInitialPlannerPrompt(userRequest: String): String =
        "USER_REQUEST:\n${redactSecrets(userRequest)}\n\nRespond with JSON: {\"messageType\":\"CONTEXT_REQUEST|TASK|COMPLETED|BLOCKER\",\"taskId\":\"...\",\"content\":\"...\"}"

    companion object {
        private const val COLLABORATION_SYSTEM_PROMPT =
            "You are AiPASS Planner & Reviewer collaborating with an Orqen Executor. " +
                "Reply using structured JSON with messageType (CONTEXT_REQUEST, TASK, REPLAN, COMPLETED, BLOCKER), taskId, and content."

        fun redactSecrets(input: String): String = input
            .replace(Regex("(Bearer\\s+)[A-Za-z0-9._~+/=-]{8,}", RegexOption.IGNORE_CASE), "$1[REDACTED]")
            .replace(Regex("(sk-[A-Za-z0-9_-]{12,})"), "[REDACTED]")
            .replace(Regex("(ghp_[A-Za-z0-9]{20,})"), "[REDACTED]")
    }
}
