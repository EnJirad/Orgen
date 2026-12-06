package com.orqen.harness.aipass

import com.orqen.harness.intelligence.OrqenIntelligence
import com.orqen.harness.intelligence.UsageDataSource
import com.orqen.harness.model.AgentKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File

enum class AiPassStage {
    ANALYZING,
    PLANNING,
    EXECUTING,
    REVIEWING,
    COMPLETED,
    FAILED,
}

/** Role-separated usage counters so Planner, Review, and Executor are never double-counted. */
data class AiPassRoleUsage(
    val plannerInputTokens: Long = 0L,
    val plannerOutputTokens: Long = 0L,
    val plannerCacheReadTokens: Long = 0L,
    val plannerCacheWriteTokens: Long = 0L,
    val plannerRequests: Int = 0,
    val reviewInputTokens: Long = 0L,
    val reviewOutputTokens: Long = 0L,
    val reviewCacheReadTokens: Long = 0L,
    val reviewCacheWriteTokens: Long = 0L,
    val reviewRequests: Int = 0,
    val executorTaskCount: Int = 0,
) {
    val totalPlannerAndReviewRequests: Int get() = plannerRequests + reviewRequests
}

data class AiPassRunResult(
    val succeeded: Boolean,
    val finalResponse: String,
    val tasksDispatched: List<StructuredWorkOrder> = emptyList(),
    val evidences: List<ExecutionEvidence> = emptyList(),
    val roleUsage: AiPassRoleUsage = AiPassRoleUsage(),
    val errorMessage: String? = null,
    val requiresHumanAuth: Boolean = false,
)

/** Abstraction for dispatching a validated work order to the selected Orqen Executor. */
interface ExecutorProviderAdapter {
    val executorAgent: AgentKind
    suspend fun execute(workOrder: StructuredWorkOrder, prompt: String): ExecutionEvidence
}

/** Validates work orders before dispatch (blocks recursive AiPASS and dangerous commands). */
object TaskDispatcher {
    fun validate(workOrder: StructuredWorkOrder, executorAgent: AgentKind): String? {
        if (executorAgent == AgentKind.AIPASS) {
            return "Recursive routing prevented: AiPASS cannot dispatch tasks to itself."
        }
        if (workOrder.objective.isBlank() && workOrder.implementationInstructions.isBlank()) {
            return "Work order ${workOrder.taskId} has no objective or instructions."
        }
        if (AiPassSecretFilter.containsDangerousCommand(workOrder.implementationInstructions)) {
            return "Work order ${workOrder.taskId} contains a blocked destructive command."
        }
        return null
    }
}

/** Parses AiPASS Brain responses into typed [AiPassPlanDecision]s. */
class AiPassPlanner(
    val transport: AiPassTransport,
) {
    suspend fun plan(
        config: AiPassProviderConfig,
        secret: String,
        prompt: String,
        sessionId: String,
        planVersion: Int,
    ): Pair<AiPassTransportResult, AiPassPlanDecision?> {
        val result = transport.send(
            config = config,
            secret = secret,
            systemPrompt = "You are AiPASS, the primary architect and planner. Return strict JSON.",
            userPrompt = prompt,
        )
        if (result !is AiPassTransportResult.Success) return result to null
        val decision = parseDecision(result.content, sessionId, planVersion, config.taskTimeoutSeconds)
        return result to decision
    }

    internal fun parseDecision(
        rawContent: String,
        sessionId: String,
        defaultPlanVersion: Int,
        defaultTimeoutSeconds: Int,
    ): AiPassPlanDecision {
        val trimmed = rawContent.trim()
        val jsonText = extractJsonObject(trimmed)
        if (jsonText != null) {
            val obj = runCatching { JSONObject(jsonText) }.getOrNull()
            if (obj != null) {
                val actionRaw = obj.optString("action").uppercase()
                val version = obj.optInt("planVersion", defaultPlanVersion).coerceAtLeast(1)
                val summary = obj.optString("summary", "")
                val workOrderObj = obj.optJSONObject("workOrder")
                val workOrder = workOrderObj?.let {
                    StructuredWorkOrder.fromJson(it, sessionId, version, defaultTimeoutSeconds)
                }
                val action = when (actionRaw) {
                    "DISPATCH_WORK_ORDER", "DISPATCH", "EXECUTE" ->
                        if (workOrder != null) AiPassDecisionAction.DISPATCH_WORK_ORDER else AiPassDecisionAction.COMPLETE
                    "REQUEST_CONTEXT" -> AiPassDecisionAction.REQUEST_CONTEXT
                    "REQUEST_USER_INPUT" -> AiPassDecisionAction.REQUEST_USER_INPUT
                    "FAIL", "ERROR" -> AiPassDecisionAction.FAIL
                    else -> AiPassDecisionAction.COMPLETE
                }
                val reqFiles = mutableListOf<String>()
                obj.optJSONArray("requestedFiles")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optString(i).takeIf(String::isNotBlank)?.let(reqFiles::add)
                    }
                }
                return AiPassPlanDecision(
                    action = action,
                    planVersion = version,
                    summary = summary,
                    workOrder = workOrder,
                    finalResponse = obj.optString("finalResponse").takeIf(String::isNotBlank)
                        ?: obj.optString("response").takeIf(String::isNotBlank),
                    userQuestion = obj.optString("userQuestion").takeIf(String::isNotBlank),
                    requestedFiles = reqFiles,
                    errorMessage = obj.optString("errorMessage").takeIf(String::isNotBlank),
                )
            }
        }
        // Plain-text response from AiPASS is treated as a direct final answer.
        return AiPassPlanDecision(
            action = AiPassDecisionAction.COMPLETE,
            planVersion = defaultPlanVersion,
            finalResponse = trimmed,
        )
    }

    private fun extractJsonObject(text: String): String? {
        val fenced = Regex("```(?:json)?\\s*(\\{[\\s\\S]*?\\})\\s*```").find(text)?.groupValues?.getOrNull(1)
        if (fenced != null) return fenced
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start >= 0 && end > start) return text.substring(start, end + 1)
        return null
    }
}

/**
 * Native Planner–Executor Coordinator owned internally by the AiPASS Provider.
 *
 * Only ever instantiated/invoked when the user selects AiPASS as their active provider.
 * Standard single-agent providers never touch this class.
 */
class AiPassCoordinator(
    private val planner: AiPassPlanner,
    private val telemetrySessionKey: String = "",
    private val recordTelemetry: Boolean = true,
) {
    suspend fun run(
        sessionId: String,
        userRequest: String,
        projectRoot: File?,
        config: AiPassProviderConfig,
        aiPassSecret: String,
        executor: ExecutorProviderAdapter,
        conversationContext: String = "",
        rateLimiter: AiPassRateLimiter? = null,
        onDelta: ((String) -> Unit)? = null,
        onStage: suspend (AiPassStage, String) -> Unit = { _, _ -> },
    ): AiPassRunResult {
        val safeConfig = config.sanitized()
        if (executor.executorAgent == AgentKind.AIPASS) {
            return AiPassRunResult(
                succeeded = false,
                finalResponse = "",
                errorMessage = "Recursive AiPASS execution blocked: Executor cannot be AiPASS.",
            )
        }
        if (safeConfig.executionMode == AiPassExecutionMode.DIRECT) {
            return runDirect(
                config = safeConfig,
                aiPassSecret = aiPassSecret,
                userRequest = userRequest,
                conversationContext = conversationContext,
                rateLimiter = rateLimiter,
                onDelta = onDelta,
                onStage = onStage,
            )
        }

        val dispatched = mutableListOf<StructuredWorkOrder>()
        val evidences = mutableListOf<ExecutionEvidence>()
        val planningHistory = mutableListOf<String>()
        var requestedFiles = emptyList<String>()
        var usage = AiPassRoleUsage()
        var planVersion = 1

        onStage(AiPassStage.ANALYZING, "Analyzing request and project context")

        var iteration = 0
        var lastEvidence: ExecutionEvidence? = null
        var lastWorkOrder: StructuredWorkOrder? = null

        while (iteration < safeConfig.maxIterations) {
            iteration += 1
            val isReview = lastEvidence != null && lastWorkOrder != null
            onStage(
                if (isReview) AiPassStage.REVIEWING else AiPassStage.PLANNING,
                if (isReview) "Reviewing execution evidence ($iteration/${safeConfig.maxIterations})"
                else "Creating structured plan ($iteration/${safeConfig.maxIterations})",
            )

            val limiter = rateLimiter
            if (limiter != null) {
                when (val outcome = limiter.acquire()) {
                    is AiPassRateLimitOutcome.Granted -> Unit
                    is AiPassRateLimitOutcome.TooSlow -> {
                        val waitSeconds = (outcome.requiredWaitMs / 1_000L).coerceAtLeast(1L)
                        val reason = "AiPASS rate limit reached: ${outcome.reason.message}. " +
                            "Try again in about ${waitSeconds}s."
                        onStage(AiPassStage.FAILED, reason)
                        return AiPassRunResult(
                            succeeded = false,
                            finalResponse = "",
                            tasksDispatched = dispatched,
                            evidences = evidences,
                            roleUsage = usage,
                            errorMessage = reason,
                        )
                    }
                }
            }

            val brainPrompt = if (isReview) {
                PlannerContextManager.buildReviewPrompt(
                    userRequest = userRequest,
                    workOrder = lastWorkOrder!!,
                    evidence = lastEvidence!!,
                    iteration = iteration,
                    maxIterations = safeConfig.maxIterations,
                    conversationContext = conversationContext,
                )
            } else {
                PlannerContextManager.buildInitialPlanningPrompt(
                    userRequest = userRequest,
                    projectRoot = projectRoot,
                    contextPolicy = safeConfig.contextPolicy,
                    requestedFiles = requestedFiles,
                    priorDecisions = planningHistory,
                    conversationContext = conversationContext,
                )
            }

            val (transportResult, decision) = planner.plan(
                config = safeConfig,
                secret = aiPassSecret,
                prompt = brainPrompt,
                sessionId = sessionId,
                planVersion = planVersion,
            )

            // Failure Handling (Section 13): if AiPASS is unavailable, STOP immediately.
            // NEVER silently fall back to making the Executor act as Planner.
            if (transportResult is AiPassTransportResult.Failure) {
                onStage(AiPassStage.FAILED, transportResult.message)
                return AiPassRunResult(
                    succeeded = false,
                    finalResponse = "",
                    tasksDispatched = dispatched,
                    evidences = evidences,
                    roleUsage = usage,
                    errorMessage = transportResult.message,
                    requiresHumanAuth = transportResult.requiresHumanAuth,
                )
            }

            val success = transportResult as AiPassTransportResult.Success
            usage = if (isReview) {
                usage.copy(
                    reviewInputTokens = usage.reviewInputTokens + success.inputTokens,
                    reviewOutputTokens = usage.reviewOutputTokens + success.outputTokens,
                    reviewCacheReadTokens = usage.reviewCacheReadTokens + success.cacheReadTokens,
                    reviewCacheWriteTokens = usage.reviewCacheWriteTokens + success.cacheWriteTokens,
                    reviewRequests = usage.reviewRequests + 1,
                )
            } else {
                usage.copy(
                    plannerInputTokens = usage.plannerInputTokens + success.inputTokens,
                    plannerOutputTokens = usage.plannerOutputTokens + success.outputTokens,
                    plannerCacheReadTokens = usage.plannerCacheReadTokens + success.cacheReadTokens,
                    plannerCacheWriteTokens = usage.plannerCacheWriteTokens + success.cacheWriteTokens,
                    plannerRequests = usage.plannerRequests + 1,
                )
            }
            if (recordTelemetry && telemetrySessionKey.isNotBlank()) {
                OrqenIntelligence.telemetry.recordApiRequest(
                    sessionKey = telemetrySessionKey,
                    provider = if (isReview) "AiPASS Review" else "AiPASS Planner",
                    model = success.model.ifBlank { safeConfig.plannerModel.ifBlank { "AiPASS" } },
                    httpStatus = success.httpStatus,
                    inputTokens = success.inputTokens,
                    outputTokens = success.outputTokens,
                    reasoningTokens = success.reasoningTokens,
                    cacheReadTokens = success.cacheReadTokens,
                    cacheWriteTokens = success.cacheWriteTokens,
                    durationMs = success.durationMs,
                    dataSource = success.dataSource,
                )
            }

            val resolved = decision ?: AiPassPlanDecision(AiPassDecisionAction.COMPLETE, finalResponse = success.content)
            planVersion = resolved.planVersion
            if (resolved.summary.isNotBlank()) planningHistory += resolved.summary

            when (resolved.action) {
                AiPassDecisionAction.COMPLETE -> {
                    onStage(AiPassStage.COMPLETED, "Completed")
                    return AiPassRunResult(
                        succeeded = true,
                        finalResponse = resolved.finalResponse?.ifBlank { resolved.summary } ?: success.content,
                        tasksDispatched = dispatched,
                        evidences = evidences,
                        roleUsage = usage,
                    )
                }
                AiPassDecisionAction.REQUEST_USER_INPUT -> {
                    val question = resolved.userQuestion ?: resolved.finalResponse ?: resolved.summary
                    onStage(AiPassStage.COMPLETED, "Waiting for user input")
                    return AiPassRunResult(
                        succeeded = true,
                        finalResponse = question,
                        tasksDispatched = dispatched,
                        evidences = evidences,
                        roleUsage = usage,
                    )
                }
                AiPassDecisionAction.REQUEST_CONTEXT -> {
                    requestedFiles = resolved.requestedFiles
                    lastEvidence = null
                    lastWorkOrder = null
                    continue
                }
                AiPassDecisionAction.FAIL -> {
                    val reason = resolved.errorMessage ?: resolved.summary.ifBlank { "AiPASS stopped the workflow." }
                    onStage(AiPassStage.FAILED, reason)
                    return AiPassRunResult(
                        succeeded = false,
                        finalResponse = "",
                        tasksDispatched = dispatched,
                        evidences = evidences,
                        roleUsage = usage,
                        errorMessage = reason,
                    )
                }
                AiPassDecisionAction.DISPATCH_WORK_ORDER -> {
                    val workOrder = resolved.workOrder ?: continue
                    val validationError = TaskDispatcher.validate(workOrder, executor.executorAgent)
                    if (validationError != null) {
                        onStage(AiPassStage.FAILED, validationError)
                        return AiPassRunResult(
                            succeeded = false,
                            finalResponse = "",
                            tasksDispatched = dispatched,
                            evidences = evidences,
                            roleUsage = usage,
                            errorMessage = validationError,
                        )
                    }
                    dispatched += workOrder
                    onStage(AiPassStage.EXECUTING, workOrder.objective)
                    val executorPrompt = ExecutorContextManager.buildExecutorPrompt(workOrder)
                    val evidence = try {
                        withTimeoutOrNull(workOrder.timeoutSeconds * 1_000L) {
                            executor.execute(workOrder, executorPrompt)
                        } ?: ExecutionEvidence(
                            taskId = workOrder.taskId,
                            status = ExecutionStatus.FAILED,
                            errorDetails = "Executor timed out after ${workOrder.timeoutSeconds}s.",
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (err: Exception) {
                        ExecutionEvidence(
                            taskId = workOrder.taskId,
                            status = ExecutionStatus.FAILED,
                            errorDetails = err.message ?: err.javaClass.simpleName,
                        )
                    }
                    evidences += evidence
                    usage = usage.copy(executorTaskCount = usage.executorTaskCount + 1)
                    lastWorkOrder = workOrder
                    lastEvidence = evidence
                    if (evidence.status == ExecutionStatus.CANCELLED) {
                        return AiPassRunResult(
                            succeeded = false,
                            finalResponse = "",
                            tasksDispatched = dispatched,
                            evidences = evidences,
                            roleUsage = usage,
                            errorMessage = "Workflow cancelled.",
                        )
                    }
                }
            }
        }

        // Max iterations reached — summarize honestly without fabricating completion.
        val limitMsg = "AiPASS reached maximum iterations (${safeConfig.maxIterations}). Review the completed work orders or continue in a follow-up turn."
        onStage(AiPassStage.COMPLETED, limitMsg)
        return AiPassRunResult(
            succeeded = true,
            finalResponse = limitMsg,
            tasksDispatched = dispatched,
            evidences = evidences,
            roleUsage = usage,
        )
    }

    /**
     * AI Pass Direct: the Brain answers the request itself. No work order is created and no
     * Executor is contacted, but the same timeout, cancellation and rate-limit rules apply.
     */
    private suspend fun runDirect(
        config: AiPassProviderConfig,
        aiPassSecret: String,
        userRequest: String,
        conversationContext: String,
        rateLimiter: AiPassRateLimiter?,
        onDelta: ((String) -> Unit)?,
        onStage: suspend (AiPassStage, String) -> Unit,
    ): AiPassRunResult {
        onStage(AiPassStage.ANALYZING, "Asking AiPASS directly")
        if (rateLimiter != null) {
            when (val outcome = rateLimiter.acquire()) {
                is AiPassRateLimitOutcome.Granted -> Unit
                is AiPassRateLimitOutcome.TooSlow -> {
                    val waitSeconds = (outcome.requiredWaitMs / 1_000L).coerceAtLeast(1L)
                    val reason = "AiPASS rate limit reached: ${outcome.reason.message}. " +
                        "Try again in about ${waitSeconds}s."
                    onStage(AiPassStage.FAILED, reason)
                    return AiPassRunResult(succeeded = false, finalResponse = "", errorMessage = reason)
                }
            }
        }
        val prompt = buildString {
            if (conversationContext.isNotBlank()) {
                appendLine("## Recent Conversation (oldest first)")
                appendLine(AiPassSecretFilter.sanitize(conversationContext))
                appendLine()
            }
            appendLine("## Current Request")
            append(AiPassSecretFilter.sanitize(userRequest))
        }
        onStage(AiPassStage.PLANNING, "Sending request to AiPASS")
        val result = try {
            planner.transport.sendStreaming(
                config = config,
                secret = aiPassSecret,
                systemPrompt = "You are AiPASS. Answer the user's request completely and concisely. " +
                    "You cannot edit files yourself; file changes are handled by the Executor in Planner+Executor mode.",
                userPrompt = prompt,
                onDelta = { delta -> onDelta?.invoke(delta) },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            AiPassTransportResult.Failure(
                "AiPASS direct request failed: ${err.message ?: err.javaClass.simpleName}",
            )
        }
        return when (result) {
            is AiPassTransportResult.Success -> {
                if (recordTelemetry && telemetrySessionKey.isNotBlank()) {
                    OrqenIntelligence.telemetry.recordApiRequest(
                        sessionKey = telemetrySessionKey,
                        provider = "AiPASS Direct",
                        model = result.model.ifBlank { config.plannerModel.ifBlank { "AiPASS" } },
                        httpStatus = result.httpStatus,
                        inputTokens = result.inputTokens,
                        outputTokens = result.outputTokens,
                        reasoningTokens = result.reasoningTokens,
                        cacheReadTokens = result.cacheReadTokens,
                        cacheWriteTokens = result.cacheWriteTokens,
                        durationMs = result.durationMs,
                        dataSource = result.dataSource,
                    )
                }
                val roleUsage = AiPassRoleUsage(
                    plannerInputTokens = result.inputTokens,
                    plannerOutputTokens = result.outputTokens,
                    plannerCacheReadTokens = result.cacheReadTokens,
                    plannerCacheWriteTokens = result.cacheWriteTokens,
                    plannerRequests = 1,
                )
                if (result.content.isBlank()) {
                    onStage(AiPassStage.FAILED, "AiPASS returned an empty answer")
                    return AiPassRunResult(
                        succeeded = false,
                        finalResponse = "",
                        roleUsage = roleUsage,
                        errorMessage = "AiPASS returned an empty answer. Nothing was displayed so a " +
                            "fake success is never shown.",
                    )
                }
                onStage(AiPassStage.COMPLETED, "Completed")
                AiPassRunResult(
                    succeeded = true,
                    finalResponse = result.content,
                    roleUsage = roleUsage,
                )
            }
            is AiPassTransportResult.Failure -> {
                onStage(AiPassStage.FAILED, result.message)
                AiPassRunResult(
                    succeeded = false,
                    finalResponse = "",
                    errorMessage = result.message,
                    requiresHumanAuth = result.requiresHumanAuth,
                )
            }
        }
    }
}
