package com.orqen.harness.intelligence

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Thread-safe, UI-decoupled telemetry store for Orqen Intelligence Engine 2.0.
 *
 * - Captures every upstream API request (100+ per session without UI bloat).
 * - Isolates context and cumulative usage strictly per chat session key (`projectId/chatId`).
 * - Never fabricates provider metrics: local estimates are explicitly labelled [UsageDataSource.LOCAL_ESTIMATE].
 */
class SessionTelemetryStore {

    private class ActiveTurnState(
        val turnId: String,
        val sessionKey: String,
        val provider: String,
        val model: String,
        val startedAtMillis: Long,
        var firstTokenAtMillis: Long? = null,
        val requests: MutableList<ApiRequestTelemetry> = mutableListOf(),
    )

    private val lock = Any()
    private val sessions = ConcurrentHashMap<String, SessionContextTelemetry>()
    private val activeTurns = ConcurrentHashMap<String, ActiveTurnState>()
    @Volatile
    private var activeSessionKey: String? = null

    private val _sessionUpdates = MutableStateFlow<Map<String, SessionContextTelemetry>>(emptyMap())
    val sessionUpdates: StateFlow<Map<String, SessionContextTelemetry>> = _sessionUpdates.asStateFlow()

    fun snapshotForSession(sessionKey: String): SessionContextTelemetry? = sessions[sessionKey]

    fun seedFromHistory(
        sessionKey: String,
        provider: String,
        model: String,
        messagesTextEstimateTokens: Long,
        turns: List<TurnTelemetry>,
    ): SessionContextTelemetry {
        synchronized(lock) {
            val existing = sessions[sessionKey]
            if (existing != null && existing.sessionRequestCount > 0) return existing
            val input = turns.sumOf { it.inputTokens }
            val output = turns.sumOf { it.outputTokens }
            val reasoning = turns.sumOf { it.reasoningTokens }
            val cacheRead = turns.sumOf { it.cacheReadTokens }
            val cacheWrite = turns.sumOf { it.cacheWriteTokens }
            val reqs = turns.sumOf { it.requestCount }
            val hits = turns.sumOf { t -> t.requests.count { it.cacheStatus == CacheStatus.HIT }.toLong() }
            val misses = turns.sumOf { t -> t.requests.count { it.cacheStatus == CacheStatus.MISS || it.cacheStatus == CacheStatus.MISS_WRITE }.toLong() }
            val lastTurn = turns.lastOrNull()
            val lastReq = lastTurn?.requests?.lastOrNull()
            val usedContext = lastReq?.totalPromptTokens?.takeIf { it > 0L }
                ?: lastTurn?.totalPromptTokens?.takeIf { it > 0L }
                ?: messagesTextEstimateTokens
            val costs = turns.mapNotNull { it.estimatedCostUsd }
            val dataSource = lastTurn?.dataSource ?: UsageDataSource.LOCAL_ESTIMATE
            val effectiveModel = lastTurn?.model?.ifBlank { model } ?: model
            val effectiveProvider = lastTurn?.provider?.ifBlank { provider } ?: provider
            val seeded = SessionContextTelemetry(
                sessionKey = sessionKey,
                provider = effectiveProvider,
                model = effectiveModel,
                contextWindowTokens = EffectiveContextLimitsRegistry.windowTokensFor(effectiveModel, sessionKey),
                usedContextTokens = usedContext,
                reservedOutputTokens = EffectiveContextLimitsRegistry.reservedOutputTokensFor(effectiveModel, sessionKey),
                sessionInputTokens = input,
                sessionOutputTokens = output,
                sessionReasoningTokens = reasoning,
                sessionCacheReadTokens = cacheRead,
                sessionCacheWriteTokens = cacheWrite,
                sessionCacheHits = hits,
                sessionCacheMisses = misses,
                sessionEstimatedCostUsd = if (costs.isNotEmpty()) costs.sum() else null,
                sessionRequestCount = reqs,
                dataSource = dataSource,
            )
            sessions[sessionKey] = seeded
            publishLocked()
            return seeded
        }
    }

    fun beginTurn(
        sessionKey: String,
        provider: String,
        model: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): String {
        synchronized(lock) {
            val turnId = UUID.randomUUID().toString()
            activeSessionKey = sessionKey
            activeTurns[sessionKey] = ActiveTurnState(
                turnId = turnId,
                sessionKey = sessionKey,
                provider = provider,
                model = model,
                startedAtMillis = nowMillis,
            )
            val current = sessions[sessionKey] ?: SessionContextTelemetry(
                sessionKey = sessionKey,
                provider = provider,
                model = model,
                contextWindowTokens = EffectiveContextLimitsRegistry.windowTokensFor(model, sessionKey),
                reservedOutputTokens = EffectiveContextLimitsRegistry.reservedOutputTokensFor(model, sessionKey),
            )
            sessions[sessionKey] = current.copy(
                provider = provider.ifBlank { current.provider },
                model = model.ifBlank { current.model },
                contextWindowTokens = EffectiveContextLimitsRegistry.windowTokensFor(model.ifBlank { current.model }, sessionKey),
                reservedOutputTokens = EffectiveContextLimitsRegistry.reservedOutputTokensFor(model.ifBlank { current.model }, sessionKey),
            )
            publishLocked()
            return turnId
        }
    }

    fun recordFirstToken(sessionKey: String, nowMillis: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val turn = activeTurns[sessionKey] ?: return
            if (turn.firstTokenAtMillis == null) {
                turn.firstTokenAtMillis = nowMillis
            }
        }
    }

    /**
     * Records a single upstream API request. Called from gateways and runtime bridges.
     * If [sessionKey] is blank, attributes to the currently active turn's session key.
     */
    fun recordApiRequest(
        sessionKey: String = "",
        provider: String = "",
        model: String = "",
        httpStatus: Int? = null,
        inputTokens: Long = 0L,
        outputTokens: Long = 0L,
        reasoningTokens: Long = 0L,
        cacheReadTokens: Long = 0L,
        cacheWriteTokens: Long = 0L,
        durationMs: Long = 0L,
        timeToFirstTokenMs: Long? = null,
        reportedCostUsd: Double? = null,
        dataSource: UsageDataSource = UsageDataSource.PROVIDER_REPORTED,
        wasRetried: Boolean = false,
        recoveredError: String? = null,
        sanitizedNote: String? = null,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            val resolvedKey = sessionKey.ifBlank { activeSessionKey.orEmpty() }
            if (resolvedKey.isBlank()) return
            val turn = activeTurns[resolvedKey]
            val effectiveModel = model.ifBlank { turn?.model.orEmpty() }
            val effectiveProvider = provider.ifBlank { turn?.provider.orEmpty() }
            val cost = reportedCostUsd ?: TelemetryModelCatalog.estimateCostUsd(
                model = effectiveModel,
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                cacheReadTokens = cacheReadTokens,
                cacheWriteTokens = cacheWriteTokens,
            )
            val nextIndex = (turn?.requests?.size ?: 0) + 1
            val entry = ApiRequestTelemetry(
                requestIndex = nextIndex,
                timestampMillis = nowMillis,
                provider = effectiveProvider,
                model = effectiveModel,
                httpStatus = httpStatus,
                inputTokens = inputTokens.coerceAtLeast(0L),
                outputTokens = outputTokens.coerceAtLeast(0L),
                reasoningTokens = reasoningTokens.coerceAtLeast(0L),
                cacheReadTokens = cacheReadTokens.coerceAtLeast(0L),
                cacheWriteTokens = cacheWriteTokens.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L),
                timeToFirstTokenMs = timeToFirstTokenMs,
                estimatedCostUsd = cost,
                dataSource = dataSource,
                wasRetried = wasRetried,
                recoveredError = recoveredError,
                sanitizedNote = sanitizedNote,
            )
            turn?.requests?.add(entry)
            updateSessionWithRequestLocked(resolvedKey, entry)
            publishLocked()
        }
    }

    fun recordCompaction(
        sessionKey: String = "",
        savedTokensEstimate: Long,
        originalBytes: Long,
        optimizedBytes: Long,
        note: String,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (savedTokensEstimate <= 0L) return
        synchronized(lock) {
            val resolvedKey = sessionKey.ifBlank { activeSessionKey.orEmpty() }
            if (resolvedKey.isBlank()) return
            val current = sessions[resolvedKey] ?: SessionContextTelemetry(sessionKey = resolvedKey)
            val event = ContextCompactionEvent(
                timestampMillis = nowMillis,
                savedTokensEstimate = savedTokensEstimate,
                originalBytes = originalBytes,
                optimizedBytes = optimizedBytes,
                note = note,
            )
            sessions[resolvedKey] = current.copy(
                compactionHistory = (current.compactionHistory + event).takeLast(25),
            )
            publishLocked()
        }
    }

    /**
     * Finalizes the active turn and returns an immutable [TurnTelemetry] for attachment
     * to the final assistant [com.orqen.harness.model.ChatMessage].
     *
     * When the agent/provider did not emit per-request usage (e.g. CLI without usage block),
     * records a single honest [UsageDataSource.LOCAL_ESTIMATE] entry using [TokenEstimator]
     * so duration, TTFT, and estimated tokens remain transparent without fabricating provider data.
     */
    fun completeTurn(
        sessionKey: String,
        promptText: String,
        answerText: String,
        conversationEstimateTokens: Long,
        nowMillis: Long = System.currentTimeMillis(),
    ): TurnTelemetry? {
        synchronized(lock) {
            val turn = activeTurns.remove(sessionKey) ?: return null
            val totalDuration = (nowMillis - turn.startedAtMillis).coerceAtLeast(0L)
            val ttft = turn.firstTokenAtMillis?.let { (it - turn.startedAtMillis).coerceAtLeast(0L) }

            val requests = if (turn.requests.isNotEmpty()) {
                turn.requests.toList()
            } else {
                val estInput = conversationEstimateTokens.coerceAtLeast(TokenEstimator.estimate(promptText).toLong())
                val estOutput = TokenEstimator.estimate(answerText).toLong()
                val estCost = TelemetryModelCatalog.estimateCostUsd(turn.model, estInput, estOutput, 0L, 0L)
                val fallback = ApiRequestTelemetry(
                    requestIndex = 1,
                    timestampMillis = nowMillis,
                    provider = turn.provider,
                    model = turn.model,
                    inputTokens = estInput,
                    outputTokens = estOutput,
                    durationMs = totalDuration,
                    timeToFirstTokenMs = ttft,
                    estimatedCostUsd = estCost,
                    dataSource = UsageDataSource.LOCAL_ESTIMATE,
                )
                updateSessionWithRequestLocked(sessionKey, fallback)
                listOf(fallback)
            }

            val input = requests.sumOf { it.inputTokens }
            val output = requests.sumOf { it.outputTokens }
            val reasoning = requests.sumOf { it.reasoningTokens }
            val cacheRead = requests.sumOf { it.cacheReadTokens }
            val cacheWrite = requests.sumOf { it.cacheWriteTokens }
            val costs = requests.mapNotNull { it.estimatedCostUsd }
            val sources = requests.map { it.dataSource }.toSet()
            val mergedSource = when {
                sources.size == 1 -> sources.first()
                sources.contains(UsageDataSource.PROVIDER_REPORTED) || sources.contains(UsageDataSource.GATEWAY_REPORTED) -> UsageDataSource.HYBRID
                else -> UsageDataSource.LOCAL_ESTIMATE
            }
            val effectiveModel = requests.lastOrNull()?.model?.ifBlank { turn.model } ?: turn.model
            val effectiveProvider = requests.lastOrNull()?.provider?.ifBlank { turn.provider } ?: turn.provider

            publishLocked()
            return TurnTelemetry(
                turnId = turn.turnId,
                provider = effectiveProvider,
                model = effectiveModel,
                inputTokens = input,
                outputTokens = output,
                reasoningTokens = reasoning,
                cacheReadTokens = cacheRead,
                cacheWriteTokens = cacheWrite,
                estimatedCostUsd = if (costs.isNotEmpty()) costs.sum() else null,
                requestCount = requests.size,
                durationMs = totalDuration,
                timeToFirstTokenMs = ttft ?: requests.firstOrNull()?.timeToFirstTokenMs,
                dataSource = mergedSource,
                requests = requests,
            )
        }
    }

    fun clearSession(sessionKey: String) {
        synchronized(lock) {
            activeTurns.remove(sessionKey)
            sessions.remove(sessionKey)
            publishLocked()
        }
    }

    private fun updateSessionWithRequestLocked(sessionKey: String, entry: ApiRequestTelemetry) {
        val current = sessions[sessionKey] ?: SessionContextTelemetry(
            sessionKey = sessionKey,
            provider = entry.provider,
            model = entry.model,
            contextWindowTokens = EffectiveContextLimitsRegistry.windowTokensFor(entry.model, sessionKey),
            reservedOutputTokens = EffectiveContextLimitsRegistry.reservedOutputTokensFor(entry.model, sessionKey),
        )
        val model = entry.model.ifBlank { current.model }
        val provider = entry.provider.ifBlank { current.provider }
        val nextCost = when {
            current.sessionEstimatedCostUsd == null && entry.estimatedCostUsd == null -> null
            else -> (current.sessionEstimatedCostUsd ?: 0.0) + (entry.estimatedCostUsd ?: 0.0)
        }
        val nextHits = current.sessionCacheHits + if (entry.cacheStatus == CacheStatus.HIT) 1L else 0L
        val nextMisses = current.sessionCacheMisses + if (entry.cacheStatus == CacheStatus.MISS || entry.cacheStatus == CacheStatus.MISS_WRITE) 1L else 0L
        val usedContext = entry.totalPromptTokens.takeIf { it > 0L } ?: current.usedContextTokens
        sessions[sessionKey] = current.copy(
            provider = provider,
            model = model,
            contextWindowTokens = EffectiveContextLimitsRegistry.windowTokensFor(model, sessionKey),
            usedContextTokens = usedContext,
            reservedOutputTokens = EffectiveContextLimitsRegistry.reservedOutputTokensFor(model, sessionKey),
            sessionInputTokens = current.sessionInputTokens + entry.inputTokens,
            sessionOutputTokens = current.sessionOutputTokens + entry.outputTokens,
            sessionReasoningTokens = current.sessionReasoningTokens + entry.reasoningTokens,
            sessionCacheReadTokens = current.sessionCacheReadTokens + entry.cacheReadTokens,
            sessionCacheWriteTokens = current.sessionCacheWriteTokens + entry.cacheWriteTokens,
            sessionCacheHits = nextHits,
            sessionCacheMisses = nextMisses,
            sessionEstimatedCostUsd = nextCost,
            sessionRequestCount = current.sessionRequestCount + 1,
            dataSource = if (entry.dataSource != UsageDataSource.LOCAL_ESTIMATE) entry.dataSource else current.dataSource,
        )
    }

    private fun publishLocked() {
        _sessionUpdates.value = HashMap(sessions)
    }
}
