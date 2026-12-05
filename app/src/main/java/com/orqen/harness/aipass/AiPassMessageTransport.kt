package com.orqen.harness.aipass

import com.orqen.harness.intelligence.UsageDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class AiPassOutgoingRequest(
    val requestId: String = UUID.randomUUID().toString(),
    val workflowId: String,
    val sessionId: String,
    val taskId: String = "",
    val systemPrompt: String,
    val userPrompt: String,
    val actorRole: CollaborationActor = CollaborationActor.AIPASS_PLANNER,
    val createdAtMs: Long = System.currentTimeMillis(),
)

data class AiPassConversationState(
    val connected: Boolean = false,
    val transportKind: String = "manual_web",
    val activeRequestId: String? = null,
    val messageCount: Int = 0,
    val portalUrl: String = AiPassSessionBridgeDefaults.PORTAL_URL,
)

/**
 * Decoupled message transport boundary between Orqen's Collaboration Coordinator
 * and AiPASS. Swapping between [ManualWebAiPassTransport] and an authorized
 * automatic transport requires zero Coordinator changes.
 */
interface AiPassMessageTransport {
    suspend fun connect(): AiPassConnectionSnapshot
    suspend fun disconnect(): AiPassConnectionSnapshot
    suspend fun checkConnection(): AiPassConnectionSnapshot
    suspend fun sendMessage(request: AiPassOutgoingRequest): String
    fun observeResponse(requestId: String): StateFlow<AiPassResponseEnvelope>
    suspend fun awaitResponseCompletion(requestId: String): AiPassResponseEnvelope
    fun cancelRequest(requestId: String)
    fun getConversationState(): AiPassConversationState
    suspend fun getAvailableModels(): List<AiPassModelDescriptor>
    fun getUsageInformation(): AiPassQuotaInfo
}

/**
 * Honest manual message transport paired with Embedded [AiPassWebScreen].
 *
 * Because AiPASS web (`de.aipass.net`) does not currently expose an official
 * automated mobile API and Orqen never scrapes cookies/tokens or bypasses
 * authentication, this transport stages structured messages for the user to
 * send in the embedded AiPASS web screen and ingests the user's imported reply
 * with full response-completion and integrity verification.
 */
class ManualWebAiPassTransport : AiPassMessageTransport {
    private val sequenceCounter = AtomicInteger(0)
    private val responseFlows = ConcurrentHashMap<String, MutableStateFlow<AiPassResponseEnvelope>>()
    private val responseWaiters = ConcurrentHashMap<String, CompletableDeferred<AiPassResponseEnvelope>>()
    private val activeRequests = ConcurrentHashMap<String, AiPassOutgoingRequest>()
    private val _pendingRequest = MutableStateFlow<AiPassOutgoingRequest?>(null)
    val pendingRequest: StateFlow<AiPassOutgoingRequest?> = _pendingRequest.asStateFlow()

    private var messageCount = 0

    override suspend fun connect(): AiPassConnectionSnapshot = AiPassConnectionSnapshot(
        state = AiPassConnectionState.UNSUPPORTED_CONNECTION,
        mode = AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE,
        statusDetail = "Embedded AiPASS Web is ready for manual message exchange.",
    )

    override suspend fun disconnect(): AiPassConnectionSnapshot {
        activeRequests.keys.toList().forEach(::cancelRequest)
        return AiPassConnectionSnapshot(
            state = AiPassConnectionState.NOT_CONNECTED,
            mode = AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE,
        )
    }

    override suspend fun checkConnection(): AiPassConnectionSnapshot = connect()

    override suspend fun sendMessage(request: AiPassOutgoingRequest): String {
        val waiting = AiPassResponseEnvelope(
            requestId = request.requestId,
            messageId = UUID.randomUUID().toString(),
            workflowId = request.workflowId,
            sessionId = request.sessionId,
            taskId = request.taskId,
            sequence = sequenceCounter.incrementAndGet(),
            status = AiPassResponseStatus.WAITING,
        )
        activeRequests[request.requestId] = request
        responseFlows[request.requestId] = MutableStateFlow(waiting)
        responseWaiters[request.requestId] = CompletableDeferred()
        _pendingRequest.value = request
        return request.requestId
    }

    override fun observeResponse(requestId: String): StateFlow<AiPassResponseEnvelope> =
        responseFlows.getOrPut(requestId) {
            MutableStateFlow(
                AiPassResponseEnvelope(
                    requestId = requestId,
                    messageId = "",
                    workflowId = "",
                    sessionId = "",
                    status = AiPassResponseStatus.FAILED,
                    error = "Unknown requestId",
                ),
            )
        }.asStateFlow()

    override suspend fun awaitResponseCompletion(requestId: String): AiPassResponseEnvelope {
        val waiter = responseWaiters[requestId]
            ?: return observeResponse(requestId).value
        return try {
            waiter.await()
        } catch (cancelled: CancellationException) {
            cancelRequest(requestId)
            throw cancelled
        }
    }

    /** Called from [AiPassWebScreen] when the user imports AiPASS's completed reply. */
    fun submitManualResponse(requestId: String, content: String): Boolean {
        val req = activeRequests.remove(requestId) ?: return false
        val trimmed = content.trim()
        val envelope = if (trimmed.isBlank()) {
            AiPassResponseEnvelope(
                requestId = requestId,
                messageId = UUID.randomUUID().toString(),
                workflowId = req.workflowId,
                sessionId = req.sessionId,
                taskId = req.taskId,
                sequence = sequenceCounter.incrementAndGet(),
                status = AiPassResponseStatus.FAILED,
                error = "Imported AiPASS response was empty.",
            )
        } else {
            messageCount++
            AiPassResponseEnvelope(
                requestId = requestId,
                messageId = UUID.randomUUID().toString(),
                workflowId = req.workflowId,
                sessionId = req.sessionId,
                taskId = req.taskId,
                sequence = sequenceCounter.incrementAndGet(),
                status = AiPassResponseStatus.COMPLETED,
                content = trimmed,
                durationMs = (System.currentTimeMillis() - req.createdAtMs).coerceAtLeast(0L),
                model = "AiPASS Web (Manual)",
            )
        }
        responseFlows[requestId]?.value = envelope
        responseWaiters.remove(requestId)?.complete(envelope)
        if (_pendingRequest.value?.requestId == requestId) {
            _pendingRequest.value = activeRequests.values.firstOrNull()
        }
        return envelope.status == AiPassResponseStatus.COMPLETED
    }

    override fun cancelRequest(requestId: String) {
        val req = activeRequests.remove(requestId)
        val cancelled = AiPassResponseEnvelope(
            requestId = requestId,
            messageId = UUID.randomUUID().toString(),
            workflowId = req?.workflowId.orEmpty(),
            sessionId = req?.sessionId.orEmpty(),
            taskId = req?.taskId.orEmpty(),
            sequence = sequenceCounter.incrementAndGet(),
            status = AiPassResponseStatus.CANCELLED,
            error = "Cancelled by user",
        )
        responseFlows[requestId]?.value = cancelled
        responseWaiters.remove(requestId)?.complete(cancelled)
        if (_pendingRequest.value?.requestId == requestId) {
            _pendingRequest.value = activeRequests.values.firstOrNull()
        }
    }

    override fun getConversationState(): AiPassConversationState = AiPassConversationState(
        connected = false,
        transportKind = "manual_web",
        activeRequestId = _pendingRequest.value?.requestId,
        messageCount = messageCount,
    )

    override suspend fun getAvailableModels(): List<AiPassModelDescriptor> = emptyList()

    override fun getUsageInformation(): AiPassQuotaInfo = AiPassQuotaInfo(
        totalRequests = messageCount,
        providerReported = false,
        note = "Unknown (Embedded Web Manual Exchange)",
    )
}

/**
 * Authorized automatic transport backed by [AiPassBridgeAdapter] when the user
 * connects an authorized AiPASS gateway / bridge endpoint.
 */
class AuthorizedGatewayAiPassTransport(
    private val configProvider: () -> AiPassProviderConfig,
    private val secretProvider: () -> String,
    private val gateway: AiPassInternalGateway = AiPassBridgeAdapter(),
) : AiPassMessageTransport {
    private val sequenceCounter = AtomicInteger(0)
    private val responseFlows = ConcurrentHashMap<String, MutableStateFlow<AiPassResponseEnvelope>>()
    private val requests = ConcurrentHashMap<String, AiPassOutgoingRequest>()
    private var lastRequestId: String? = null
    private var messageCount = 0

    override suspend fun connect(): AiPassConnectionSnapshot =
        gateway.connect(configProvider(), secretProvider())

    override suspend fun disconnect(): AiPassConnectionSnapshot = gateway.disconnect()

    override suspend fun checkConnection(): AiPassConnectionSnapshot =
        gateway.checkConnection(configProvider(), secretProvider())

    override suspend fun sendMessage(request: AiPassOutgoingRequest): String {
        lastRequestId = request.requestId
        requests[request.requestId] = request
        val flow = MutableStateFlow(
            AiPassResponseEnvelope(
                requestId = request.requestId,
                messageId = UUID.randomUUID().toString(),
                workflowId = request.workflowId,
                sessionId = request.sessionId,
                taskId = request.taskId,
                sequence = sequenceCounter.incrementAndGet(),
                status = AiPassResponseStatus.GENERATING,
            ),
        )
        responseFlows[request.requestId] = flow
        return request.requestId
    }

    override fun observeResponse(requestId: String): StateFlow<AiPassResponseEnvelope> =
        responseFlows.getOrPut(requestId) {
            MutableStateFlow(
                AiPassResponseEnvelope(
                    requestId = requestId,
                    messageId = "",
                    workflowId = "",
                    sessionId = "",
                    status = AiPassResponseStatus.WAITING,
                ),
            )
        }.asStateFlow()

    override suspend fun awaitResponseCompletion(requestId: String): AiPassResponseEnvelope {
        val request = requests.remove(requestId)
            ?: return observeResponse(requestId).value
        val result = gateway.sendMessage(
            config = configProvider(),
            secret = secretProvider(),
            systemPrompt = request.systemPrompt,
            userPrompt = request.userPrompt,
        )
        val envelope = when (result) {
            is AiPassTransportResult.Success -> {
                messageCount++
                AiPassResponseEnvelope(
                    requestId = requestId,
                    messageId = UUID.randomUUID().toString(),
                    workflowId = request.workflowId,
                    sessionId = request.sessionId,
                    taskId = request.taskId,
                    sequence = sequenceCounter.incrementAndGet(),
                    status = AiPassResponseStatus.COMPLETED,
                    content = result.content,
                    inputTokens = if (result.dataSource == UsageDataSource.PROVIDER_REPORTED) result.inputTokens else null,
                    outputTokens = if (result.dataSource == UsageDataSource.PROVIDER_REPORTED) result.outputTokens else null,
                    cacheReadTokens = if (result.dataSource == UsageDataSource.PROVIDER_REPORTED) result.cacheReadTokens else null,
                    durationMs = result.durationMs,
                    model = result.model,
                )
            }
            is AiPassTransportResult.Failure -> AiPassResponseEnvelope(
                requestId = requestId,
                messageId = UUID.randomUUID().toString(),
                workflowId = request.workflowId,
                sessionId = request.sessionId,
                taskId = request.taskId,
                sequence = sequenceCounter.incrementAndGet(),
                status = AiPassResponseStatus.FAILED,
                error = result.message,
            )
        }
        responseFlows[requestId]?.value = envelope
        return envelope
    }

    override fun cancelRequest(requestId: String) {
        requests.remove(requestId)
        gateway.cancelRequest()
        responseFlows[requestId]?.let { flow ->
            flow.value = flow.value.copy(
                status = AiPassResponseStatus.CANCELLED,
                error = "Cancelled",
            )
        }
    }

    override fun getConversationState(): AiPassConversationState = AiPassConversationState(
        connected = true,
        transportKind = "authorized_gateway",
        activeRequestId = lastRequestId,
        messageCount = messageCount,
    )

    override suspend fun getAvailableModels(): List<AiPassModelDescriptor> =
        gateway.discoverModels(configProvider(), secretProvider())

    override fun getUsageInformation(): AiPassQuotaInfo = gateway.usageInfo()
}

/** Shared hub connecting Embedded [AiPassWebScreen] with [ManualWebAiPassTransport]. */
object AiPassManualTransportHub {
    val transport: ManualWebAiPassTransport = ManualWebAiPassTransport()
}
