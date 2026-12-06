package com.orqen.harness.aipass

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Explicit connection lifecycle for the native AiPASS Session Bridge.
 *
 * Strictly enforces honest state reporting: [CONNECTED] is only entered after
 * a real, verified message round-trip succeeds.
 */
enum class AiPassConnectionState(val storageId: String) {
    NOT_CONNECTED("not_connected"),
    AUTHENTICATING("authenticating"),
    VERIFYING_CONNECTION("verifying_connection"),
    CONNECTED("connected"),
    SESSION_EXPIRED("session_expired"),
    RECONNECT_REQUIRED("reconnect_required"),
    UNSUPPORTED_CONNECTION("unsupported_connection"),
    CONNECTION_ERROR("connection_error"),
    ;

    companion object {
        fun fromStorage(value: String?): AiPassConnectionState =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase(Locale.ROOT) }
                ?: NOT_CONNECTED
    }
}

/**
 * Transport strategy for the AiPASS Brain inside Orqen on Android.
 */
enum class AiPassSessionMode(val storageId: String) {
    /** Connect via an authorized AiPASS session gateway / bridge endpoint. */
    AUTHORIZED_SESSION_BRIDGE("authorized_session_bridge"),

    /**
     * Honest fallback when no official public API or automated Android session
     * transport is available: Orqen formats structured Work Orders for the user
     * to exchange with AiPASS manually without bypassing auth/CAPTCHA/OTP.
     */
    MANUAL_WORK_ORDER_EXCHANGE("manual_work_order_exchange"),
    ;

    companion object {
        fun fromStorage(value: String?): AiPassSessionMode =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase(Locale.ROOT) }
                ?: AUTHORIZED_SESSION_BRIDGE
    }
}

object AiPassSessionBridgeDefaults {
    const val OFFICIAL_PORTAL_URL = "https://aipass.go.th/"
    const val PORTAL_URL = OFFICIAL_PORTAL_URL
    const val CHAT_URL = "https://de.aipass.net/chat"
    const val PORTAL_HOST = "de.aipass.net"
    const val OFFICIAL_HOST = "aipass.go.th"
}

data class AiPassAccountInfo(
    val portalUrl: String = AiPassSessionBridgeDefaults.PORTAL_URL,
    val accountLabel: String = "",
    val connectedAtMs: Long? = null,
    val lastVerifiedAtMs: Long? = null,
    val verifiedModel: String = "",
)

data class AiPassModelDescriptor(
    val id: String,
    val displayName: String,
    val verified: Boolean = false,
)

data class AiPassQuotaInfo(
    val totalInputTokens: Long = 0L,
    val totalOutputTokens: Long = 0L,
    val totalRequests: Int = 0,
    val providerReported: Boolean = false,
    val note: String = "",
)

data class AiPassConnectionSnapshot(
    val state: AiPassConnectionState = AiPassConnectionState.NOT_CONNECTED,
    val mode: AiPassSessionMode = AiPassSessionMode.AUTHORIZED_SESSION_BRIDGE,
    val account: AiPassAccountInfo = AiPassAccountInfo(),
    val statusDetail: String = "",
    val lastHttpStatus: Int? = null,
    val lastLatencyMs: Long? = null,
) {
    val isVerifiedConnected: Boolean
        get() = state == AiPassConnectionState.CONNECTED
}

/**
 * Native Kotlin internal gateway interface for AiPASS.
 *
 * Replaces any desktop Node.js localhost server or Chrome extension architecture
 * with a direct, in-process Kotlin service boundary.
 */
interface AiPassInternalGateway {
    suspend fun connect(config: AiPassProviderConfig, secret: String): AiPassConnectionSnapshot
    suspend fun disconnect(): AiPassConnectionSnapshot
    suspend fun checkConnection(config: AiPassProviderConfig, secret: String): AiPassConnectionSnapshot
    suspend fun discoverModels(config: AiPassProviderConfig, secret: String): List<AiPassModelDescriptor>
    suspend fun sendMessage(
        config: AiPassProviderConfig,
        secret: String,
        systemPrompt: String,
        userPrompt: String,
    ): AiPassTransportResult
    fun cancelRequest()
    fun usageInfo(): AiPassQuotaInfo
    fun quotaInfo(): AiPassQuotaInfo
}

/**
 * Tracks verified models discovered from an active AiPASS session bridge.
 * Never fabricates models as verified.
 */
class AiPassModelRegistry {
    private val models = MutableStateFlow<List<AiPassModelDescriptor>>(emptyList())
    val discoveredModels: StateFlow<List<AiPassModelDescriptor>> = models.asStateFlow()

    fun recordVerifiedModel(modelId: String) {
        val clean = modelId.trim()
        if (clean.isBlank()) return
        val existing = models.value.filterNot { it.id.equals(clean, ignoreCase = true) }
        models.value = listOf(AiPassModelDescriptor(id = clean, displayName = clean, verified = true)) + existing
    }

    fun clear() {
        models.value = emptyList()
    }
}

/**
 * Manages non-secret AiPASS account/session metadata in memory.
 * Secrets remain exclusively in Android Keystore-backed [com.orqen.harness.data.ApiKeyVault].
 */
class AiPassAccountManager {
    private val current = MutableStateFlow(AiPassAccountInfo())
    val account: StateFlow<AiPassAccountInfo> = current.asStateFlow()

    fun updateVerified(portalUrl: String, verifiedModel: String, nowMs: Long = System.currentTimeMillis()) {
        val prev = current.value
        current.value = prev.copy(
            portalUrl = portalUrl.ifBlank { AiPassSessionBridgeDefaults.PORTAL_URL },
            connectedAtMs = prev.connectedAtMs ?: nowMs,
            lastVerifiedAtMs = nowMs,
            verifiedModel = verifiedModel,
        )
    }

    fun clearSession() {
        current.value = AiPassAccountInfo()
    }
}

/**
 * Coordinates AiPASS session lifecycle and honest feasibility enforcement.
 */
class AiPassSessionManager(
    val accountManager: AiPassAccountManager = AiPassAccountManager(),
    val modelRegistry: AiPassModelRegistry = AiPassModelRegistry(),
) {
    private val snapshot = MutableStateFlow(AiPassConnectionSnapshot())
    val connectionSnapshot: StateFlow<AiPassConnectionSnapshot> = snapshot.asStateFlow()

    fun update(transform: (AiPassConnectionSnapshot) -> AiPassConnectionSnapshot) {
        snapshot.value = transform(snapshot.value)
    }

    fun markAuthenticating(mode: AiPassSessionMode) {
        snapshot.value = snapshot.value.copy(
            state = AiPassConnectionState.AUTHENTICATING,
            mode = mode,
            statusDetail = "Waiting for user sign-in at ${AiPassSessionBridgeDefaults.PORTAL_URL}",
        )
    }

    fun markDisconnected(mode: AiPassSessionMode = snapshot.value.mode): AiPassConnectionSnapshot {
        accountManager.clearSession()
        modelRegistry.clear()
        val next = AiPassConnectionSnapshot(
            state = AiPassConnectionState.NOT_CONNECTED,
            mode = mode,
            account = AiPassAccountInfo(),
            statusDetail = "",
        )
        snapshot.value = next
        return next
    }
}

/**
 * Decoupled bridge adapter between Orqen's [AiPassCoordinator] and the underlying
 * authorized transport.
 *
 * Key honesty guarantees:
 * 1. Never reports [AiPassConnectionState.CONNECTED] without a verified real response.
 * 2. Detects direct web-portal URLs (`de.aipass.net`) that lack an official mobile API
 *    and reports [AiPassConnectionState.UNSUPPORTED_CONNECTION] transparently instead
 *    of scraping or faking success.
 * 3. Maps 401/403/CAPTCHA/OTP/HTML challenges to [AiPassConnectionState.SESSION_EXPIRED]
 *    or [AiPassConnectionState.RECONNECT_REQUIRED].
 */
class AiPassBridgeAdapter(
    private val underlyingTransport: AiPassTransport = HttpAiPassTransport(),
    private val sessionManager: AiPassSessionManager = AiPassSessionManager(),
    private val manualTransport: ManualWebAiPassTransport = AiPassManualTransportHub.transport,
    private val modelDiscovery: NativeAiPassModelDiscovery = NativeAiPassModelDiscovery(),
) : AiPassInternalGateway, AiPassTransport {

    private val activeJob = AtomicReference<Job?>(null)
    private var totalInputTokens: Long = 0L
    private var totalOutputTokens: Long = 0L
    private var totalRequests: Int = 0
    private var lastProviderReported: Boolean = false

    val connectionSnapshot: StateFlow<AiPassConnectionSnapshot>
        get() = sessionManager.connectionSnapshot

    override suspend fun connect(
        config: AiPassProviderConfig,
        secret: String,
    ): AiPassConnectionSnapshot = verifySession(config, secret)

    override suspend fun disconnect(): AiPassConnectionSnapshot {
        cancelRequest()
        return sessionManager.markDisconnected()
    }

    override suspend fun checkConnection(
        config: AiPassProviderConfig,
        secret: String,
    ): AiPassConnectionSnapshot = verifySession(config, secret)

    /**
     * Asks the actually-connected surface (gateway `/models`, then the signed-in AiPASS page)
     * for its catalog. Never returns the configured model dressed up as a discovered one.
     */
    override suspend fun discoverModels(
        config: AiPassProviderConfig,
        secret: String,
    ): List<AiPassModelDescriptor> {
        val catalog = discoverModelsDetailed(config, secret)
        if (catalog.isEmpty) return emptyList()
        return catalog.models.map { model ->
            sessionManager.modelRegistry.recordVerifiedModel(model.id)
            AiPassModelDescriptor(id = model.id, displayName = model.displayName, verified = true)
        }
    }

    /** Same discovery call, keeping the honest failure reason for the settings UI. */
    suspend fun discoverModelsDetailed(
        config: AiPassProviderConfig,
        secret: String,
    ): AiPassModelCatalog = modelDiscovery.discover(config, secret)

    /**
     * Registers the running job so [cancelRequest] can really stop an exchange.
     *
     * `activeJob` was read by [cancelRequest] but never assigned, so Stop did nothing and the
     * request kept running until its own timeout.
     */
    override suspend fun sendMessage(
        config: AiPassProviderConfig,
        secret: String,
        systemPrompt: String,
        userPrompt: String,
    ): AiPassTransportResult {
        val self = currentCoroutineContext()[Job]
        val previous = activeJob.getAndSet(self)
        if (previous != null && previous !== self && previous.isActive) previous.cancel()
        return try {
            exchange(config, secret, systemPrompt, userPrompt)
        } finally {
            activeJob.compareAndSet(self, null)
        }
    }

    private suspend fun exchange(
        config: AiPassProviderConfig,
        secret: String,
        systemPrompt: String,
        userPrompt: String,
    ): AiPassTransportResult {
        val useManualWebExchange =
            config.sessionMode == AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE ||
                (config.endpointUrl.isBlank() && secret.isBlank())
        if (useManualWebExchange) {
            return sendViaManualWebExchange(systemPrompt = systemPrompt, userPrompt = userPrompt)
        }
        if (isUnsupportedWebPortalEndpoint(config.endpointUrl)) {
            sessionManager.update {
                it.copy(
                    state = AiPassConnectionState.UNSUPPORTED_CONNECTION,
                    mode = config.sessionMode,
                    statusDetail = UNSUPPORTED_PORTAL_REASON,
                )
            }
            return AiPassTransportResult.Failure(
                message = UNSUPPORTED_PORTAL_REASON,
                requiresHumanAuth = true,
            )
        }
        val result = try {
            underlyingTransport.send(config, secret, systemPrompt, userPrompt)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            AiPassTransportResult.Failure("AiPASS transport error: ${err.message ?: err.javaClass.simpleName}")
        }
        recordTransportOutcome(config, result)
        return result
    }

    override suspend fun send(
        config: AiPassProviderConfig,
        secret: String,
        systemPrompt: String,
        userPrompt: String,
    ): AiPassTransportResult = sendMessage(config, secret, systemPrompt, userPrompt)

    /**
     * Streaming pass-through. The in-page WebView bridge reports its answer as one completed
     * block (the page itself streams), so only the gateway HTTP path emits [onDelta] callbacks.
     */
    override suspend fun sendStreaming(
        config: AiPassProviderConfig,
        secret: String,
        systemPrompt: String,
        userPrompt: String,
        onDelta: (String) -> Unit,
    ): AiPassTransportResult {
        val self = currentCoroutineContext()[Job]
        val previous = activeJob.getAndSet(self)
        if (previous != null && previous !== self && previous.isActive) previous.cancel()
        return try {
            val useManualWebExchange =
                config.sessionMode == AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE ||
                    (config.endpointUrl.isBlank() && secret.isBlank())
            if (useManualWebExchange || isUnsupportedWebPortalEndpoint(config.endpointUrl)) {
                sendMessage(config, secret, systemPrompt, userPrompt)
            } else {
                val result = try {
                    underlyingTransport.sendStreaming(config, secret, systemPrompt, userPrompt, onDelta)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: Exception) {
                    AiPassTransportResult.Failure(
                        "AiPASS transport error: ${err.message ?: err.javaClass.simpleName}",
                    )
                }
                recordTransportOutcome(config, result)
                result
            }
        } finally {
            activeJob.compareAndSet(self, null)
        }
    }

    override suspend fun testConnection(
        config: AiPassProviderConfig,
        secret: String,
    ): AiPassTransportResult {
        if (config.sessionMode == AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE) {
            sessionManager.update {
                it.copy(
                    state = AiPassConnectionState.UNSUPPORTED_CONNECTION,
                    mode = config.sessionMode,
                    statusDetail = "Manual Work Order Exchange active — no automated session transport configured.",
                )
            }
            return AiPassTransportResult.Failure(
                message = "Manual Work Order Exchange is active. Sign in at ${AiPassSessionBridgeDefaults.PORTAL_URL} to exchange work orders manually, or configure an authorized session bridge in Advanced.",
            )
        }
        if (isUnsupportedWebPortalEndpoint(config.endpointUrl)) {
            sessionManager.update {
                it.copy(
                    state = AiPassConnectionState.UNSUPPORTED_CONNECTION,
                    mode = config.sessionMode,
                    statusDetail = UNSUPPORTED_PORTAL_REASON,
                )
            }
            return AiPassTransportResult.Failure(
                message = UNSUPPORTED_PORTAL_REASON,
                requiresHumanAuth = true,
            )
        }
        sessionManager.update {
            it.copy(
                state = AiPassConnectionState.VERIFYING_CONNECTION,
                mode = config.sessionMode,
                statusDetail = "Verifying real message exchange with AiPASS...",
            )
        }
        val result = underlyingTransport.testConnection(config, secret)
        recordTransportOutcome(config, result)
        return result
    }

    override fun cancelRequest() {
        // Stop the in-page polling loop as well as the coroutine; the loop is what actually waits.
        AiPassWebBridge.cancel()
        activeJob.getAndSet(null)?.cancel()
    }

    override fun usageInfo(): AiPassQuotaInfo = AiPassQuotaInfo(
        totalInputTokens = totalInputTokens,
        totalOutputTokens = totalOutputTokens,
        totalRequests = totalRequests,
        providerReported = lastProviderReported,
        note = if (lastProviderReported) "Reported by AiPASS gateway" else "Local session tally",
    )

    override fun quotaInfo(): AiPassQuotaInfo = usageInfo()

    private suspend fun sendViaManualWebExchange(
        systemPrompt: String,
        userPrompt: String,
    ): AiPassTransportResult {
        val combinedPrompt = buildString {
            if (systemPrompt.isNotBlank()) {
                append(systemPrompt.trim())
                append("\n\n---\n\n")
            }
            append(userPrompt.trim())
        }
        // Preferred path: the embedded AiPASS page is alive, so the prompt is typed into that
        // page's own composer and the finished answer is read back — the user just types in the
        // Orqen chat and never copies anything between the two AIs.
        if (AiPassWebBridge.isAttached()) {
            when (val webResult = AiPassWebBridge.ask(combinedPrompt)) {
                is AiPassWebBridgeResult.Success -> {
                    totalRequests++
                    return AiPassTransportResult.Success(
                        content = webResult.content,
                        durationMs = webResult.durationMs,
                        model = "AiPASS Web",
                        dataSource = com.orqen.harness.intelligence.UsageDataSource.LOCAL_ESTIMATE,
                    )
                }
                AiPassWebBridgeResult.Cancelled -> return AiPassTransportResult.Failure(
                    message = "AiPASS web request was cancelled.",
                )
                AiPassWebBridgeResult.Timeout -> return AiPassTransportResult.Failure(
                    message = "AiPASS web page did not finish the answer in time. Check the AiPASS tab and try again.",
                )
                AiPassWebBridgeResult.NotAttached -> Unit
                AiPassWebBridgeResult.NotSignedIn -> return AiPassTransportResult.Failure(
                    message = "Sign in to AiPASS in the AiPASS tab, then send the message again. " +
                        "Nothing was sent to the site.",
                )
                AiPassWebBridgeResult.ComposerNotFound -> return AiPassTransportResult.Failure(
                    message = "The AiPASS page has no chat composer right now. Open an AiPASS chat " +
                        "in the AiPASS tab and try again.",
                )
                is AiPassWebBridgeResult.Failed -> return AiPassTransportResult.Failure(
                    message = "AiPASS web bridge could not reach the site: ${webResult.reason}",
                )
            }
        }
        val outgoing = AiPassOutgoingRequest(
            workflowId = "aipass-manual",
            sessionId = "aipass-web",
            systemPrompt = systemPrompt,
            userPrompt = combinedPrompt,
        )
        val requestId = manualTransport.sendMessage(outgoing)
        val envelope = withTimeoutOrNull(MANUAL_EXCHANGE_TIMEOUT_MS) {
            manualTransport.awaitResponseCompletion(requestId)
        } ?: return AiPassTransportResult.Failure(
            message = "No AiPASS reply arrived within " +
                "${MANUAL_EXCHANGE_TIMEOUT_MS / 60_000} minutes. Open the AiPASS tab, sign in, " +
                "and send the message again.",
        )
        return when (envelope.status) {
            AiPassResponseStatus.COMPLETED -> AiPassTransportResult.Success(
                content = envelope.content,
                httpStatus = 200,
                durationMs = envelope.durationMs,
                model = envelope.model.ifBlank { "AiPASS Web (Manual)" },
                dataSource = com.orqen.harness.intelligence.UsageDataSource.LOCAL_ESTIMATE,
            )
            AiPassResponseStatus.CANCELLED -> AiPassTransportResult.Failure(
                message = envelope.error.orEmpty().ifBlank { "Manual AiPASS Web exchange cancelled." },
            )
            else -> AiPassTransportResult.Failure(
                message = envelope.error.orEmpty().ifBlank { "Manual AiPASS Web exchange failed." },
            )
        }
    }

    private suspend fun verifySession(
        config: AiPassProviderConfig,
        secret: String,
    ): AiPassConnectionSnapshot {
        testConnection(config, secret)
        return sessionManager.connectionSnapshot.value
    }

    private fun recordTransportOutcome(config: AiPassProviderConfig, result: AiPassTransportResult) {
        when (result) {
            is AiPassTransportResult.Success -> {
                totalRequests++
                totalInputTokens += result.inputTokens
                totalOutputTokens += result.outputTokens
                lastProviderReported = result.dataSource == com.orqen.harness.intelligence.UsageDataSource.PROVIDER_REPORTED
                val model = result.model.ifBlank { config.plannerModel }
                sessionManager.accountManager.updateVerified(config.endpointUrl, model)
                sessionManager.modelRegistry.recordVerifiedModel(model)
                sessionManager.update {
                    it.copy(
                        state = AiPassConnectionState.CONNECTED,
                        mode = config.sessionMode,
                        account = sessionManager.accountManager.account.value,
                        statusDetail = "Verified (${result.durationMs}ms)",
                        lastHttpStatus = result.httpStatus,
                        lastLatencyMs = result.durationMs,
                    )
                }
            }
            is AiPassTransportResult.Failure -> {
                val nextState = when {
                    result.httpStatus == 401 -> AiPassConnectionState.SESSION_EXPIRED
                    result.httpStatus == 403 || result.requiresHumanAuth -> AiPassConnectionState.RECONNECT_REQUIRED
                    config.endpointUrl.isBlank() -> AiPassConnectionState.NOT_CONNECTED
                    isUnsupportedWebPortalEndpoint(config.endpointUrl) -> AiPassConnectionState.UNSUPPORTED_CONNECTION
                    else -> AiPassConnectionState.CONNECTION_ERROR
                }
                sessionManager.update {
                    it.copy(
                        state = nextState,
                        mode = config.sessionMode,
                        statusDetail = result.message,
                        lastHttpStatus = result.httpStatus,
                    )
                }
            }
        }
    }

    companion object {
        /**
         * How long a manual (paste-in-the-dock) exchange may wait for a human. Bounded so a chat
         * turn can never hang forever when nobody answers.
         */
        const val MANUAL_EXCHANGE_TIMEOUT_MS: Long = 180_000L

        const val UNSUPPORTED_PORTAL_REASON =
            "AiPASS web portal (de.aipass.net) uses browser-only session authentication without an official mobile developer API, and Chrome Extensions cannot run on Android WebView. Use Manual Work Order Exchange or connect an authorized AiPASS session bridge."

        fun isUnsupportedWebPortalEndpoint(endpointUrl: String): Boolean {
            val trimmed = endpointUrl.trim().lowercase(Locale.ROOT)
            if (trimmed.isBlank()) return false
            return trimmed.contains(AiPassSessionBridgeDefaults.PORTAL_HOST) &&
                !trimmed.contains("/v1/") &&
                !trimmed.endsWith("/chat/completions") &&
                !trimmed.endsWith("/messages")
        }
    }
}

/**
 * Facade managing the AiPASS connection lifecycle across the app.
 */
class AiPassConnectionManager(
    val sessionManager: AiPassSessionManager = AiPassSessionManager(),
    val adapter: AiPassBridgeAdapter = AiPassBridgeAdapter(sessionManager = sessionManager),
) {
    val state: StateFlow<AiPassConnectionSnapshot> = sessionManager.connectionSnapshot

    fun onUserInitiatedSignIn(mode: AiPassSessionMode) {
        sessionManager.markAuthenticating(mode)
    }

    suspend fun verifyConnection(
        config: AiPassProviderConfig,
        secret: String,
    ): AiPassConnectionSnapshot = adapter.checkConnection(config, secret)

    suspend fun disconnect(): AiPassConnectionSnapshot = adapter.disconnect()
}
