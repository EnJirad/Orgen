package com.orqen.harness.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.orqen.harness.aipass.AiPassBrowserSessionController
import com.orqen.harness.aipass.AiPassBrowserSessionState
import com.orqen.harness.aipass.AiPassCustomTabsLauncher
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orqen.harness.R
import com.orqen.harness.aipass.AiPassBridgeAdapter
import com.orqen.harness.aipass.AiPassConnectionState
import com.orqen.harness.aipass.AiPassContextPolicy
import com.orqen.harness.aipass.AiPassExecutionMode
import com.orqen.harness.aipass.AiPassPermissionPolicy
import com.orqen.harness.aipass.AiPassProviderConfig
import com.orqen.harness.aipass.AiPassSessionBridgeDefaults
import com.orqen.harness.aipass.AiPassSessionMode
import com.orqen.harness.aipass.AiPassTransportResult
import com.orqen.harness.aipass.AiPassWireProtocol
import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.ProviderKind
import com.orqen.harness.runtime.AntigravityAuthStatus
import com.orqen.harness.ui.theme.OrqenEmerald
import kotlinx.coroutines.launch

/**
 * Dedicated AiPASS Provider Settings tab inside the existing Providers screen.
 *
 * Split cleanly into:
 * 1. Brain Configuration (AiPASS — fixed Primary Brain)
 * 2. Executor Configuration (select any existing non-AiPASS Orqen provider + its real models)
 */
@Composable
fun AiPassProviderSettingsCard(
    state: AppUiState,
    isActive: Boolean,
    initialConfig: AiPassProviderConfig,
    hasSavedAiPassSecret: Boolean,
    hasSavedExecutorKey: (ProviderKind) -> Boolean,
    onSaveConfig: (AiPassProviderConfig, String) -> Unit,
    onActivateAiPass: (AiPassProviderConfig, String) -> Unit,
    onTestConnection: suspend (AiPassProviderConfig, String) -> AiPassTransportResult,
    onDiscoverModels: suspend (AiPassProviderConfig, String) -> com.orqen.harness.aipass.AiPassModelCatalog = { _, _ ->
        com.orqen.harness.aipass.AiPassModelCatalog(errorMessage = "Model discovery is not available.")
    },
    onOpenAiPassWeb: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val browserSessionController = remember(context) { AiPassBrowserSessionController.getInstance(context) }
    val browserSession by browserSessionController.snapshot.collectAsState()
    val uriHandler = LocalUriHandler.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val url = AiPassRetainedWebViewHost.currentUrl()
                val hasWebViewCookies = runCatching {
                    !url.isNullOrBlank() && !android.webkit.CookieManager.getInstance().getCookie(url).isNullOrBlank()
                }.getOrDefault(false)
                browserSessionController.verifyForegroundWebViewState(
                    webViewUrl = url,
                    hasWebViewCookies = hasWebViewCookies,
                )
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var sessionMode by rememberSaveable(initialConfig.sessionMode) { mutableStateOf(initialConfig.sessionMode) }
    var executionMode by rememberSaveable(initialConfig.executionMode) { mutableStateOf(initialConfig.executionMode) }
    var isDiscoveringModels by remember { mutableStateOf(false) }
    var discoveredModels by remember { mutableStateOf<List<com.orqen.harness.aipass.AiPassDiscoveredModel>>(emptyList()) }
    var discoveryMessage by remember { mutableStateOf<String?>(null) }
    var endpointUrl by rememberSaveable(initialConfig.endpointUrl) { mutableStateOf(initialConfig.endpointUrl) }
    var wireProtocol by rememberSaveable(initialConfig.wireProtocol) { mutableStateOf(initialConfig.wireProtocol) }
    var plannerModel by rememberSaveable(initialConfig.plannerModel) { mutableStateOf(initialConfig.plannerModel) }
    var secretInput by rememberSaveable { mutableStateOf("") }
    var secretVisible by rememberSaveable { mutableStateOf(false) }
    var bridgeDetailsExpanded by rememberSaveable { mutableStateOf(initialConfig.endpointUrl.isNotBlank()) }
    var connectionState by remember {
        mutableStateOf(
            when {
                initialConfig.sessionMode == AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE -> AiPassConnectionState.UNSUPPORTED_CONNECTION
                AiPassBridgeAdapter.isUnsupportedWebPortalEndpoint(initialConfig.endpointUrl) -> AiPassConnectionState.UNSUPPORTED_CONNECTION
                else -> AiPassConnectionState.NOT_CONNECTED
            },
        )
    }

    var executorAgent by rememberSaveable(initialConfig.executorAgent) { mutableStateOf(initialConfig.safeExecutorAgent) }
    var executorProviderKind by rememberSaveable(initialConfig.executorProviderKind) { mutableStateOf(initialConfig.executorProviderKind) }
    var executorModel by rememberSaveable(initialConfig.executorModel) { mutableStateOf(initialConfig.executorModel) }
    var executorEffort by rememberSaveable(initialConfig.executorReasoningEffort) { mutableStateOf(initialConfig.executorReasoningEffort) }
    var permissionPolicy by rememberSaveable(initialConfig.permissionPolicy) { mutableStateOf(initialConfig.permissionPolicy) }
    var maxIterations by rememberSaveable(initialConfig.maxIterations) { mutableStateOf(initialConfig.maxIterations) }
    var contextPolicy by rememberSaveable(initialConfig.contextPolicy) { mutableStateOf(initialConfig.contextPolicy) }

    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var testStatusOk by remember { mutableStateOf<Boolean?>(null) }
    var testStatusMessage by remember { mutableStateOf<String?>(null) }

    fun currentConfig(): AiPassProviderConfig = AiPassProviderConfig(
        sessionMode = sessionMode,
        executionMode = executionMode,
        endpointUrl = endpointUrl.trim(),
        wireProtocol = wireProtocol,
        plannerModel = plannerModel.trim(),
        executorAgent = AiPassProviderConfig.sanitizeExecutorAgent(executorAgent),
        executorProviderKind = executorProviderKind,
        executorModel = executorModel.trim(),
        executorReasoningEffort = executorEffort,
        permissionPolicy = permissionPolicy,
        maxIterations = maxIterations,
        contextPolicy = contextPolicy,
    ).sanitized()

    val executorOptions = remember {
        listOf(
            Triple(AgentKind.ANTIGRAVITY, ProviderKind.CUSTOM, "Antigravity"),
            Triple(AgentKind.CLAUDE_CODE, ProviderKind.CLAUDE, "Claude Code"),
            Triple(AgentKind.DEEPSEEK_HARNESS, ProviderKind.DEEPSEEK, "DeepSeek"),
            Triple(AgentKind.CLAUDE_CODE, ProviderKind.ANTHROPIC, "Anthropic API"),
            Triple(AgentKind.DEEPSEEK_HARNESS, ProviderKind.LLM_ROUTER, "OpenRouter"),
            Triple(AgentKind.DEEPSEEK_HARNESS, ProviderKind.KIMI, "Kimi"),
            Triple(AgentKind.DEEPSEEK_HARNESS, ProviderKind.NVIDIA_NIM, "NVIDIA NIM"),
            Triple(AgentKind.DEEPSEEK_HARNESS, ProviderKind.OPENCODE_GO, "OpenCode Go"),
            Triple(AgentKind.DEEPSEEK_HARNESS, ProviderKind.CUSTOM, "Custom API"),
        )
    }

    val executorHasCredential = if (executorAgent == AgentKind.ANTIGRAVITY) {
        state.antigravityAuth.status == AntigravityAuthStatus.SIGNED_IN
    } else {
        hasSavedExecutorKey(executorProviderKind)
    }

    val realExecutorModels = remember(executorAgent, executorProviderKind, state.antigravityModels) {
        if (executorAgent == AgentKind.ANTIGRAVITY) {
            state.antigravityModels.ifEmpty {
                listOf("gemini-3.8-flash-medium", "gemini-3.8-flash-high", "claude-sonnet-4-6")
            }
        } else {
            when (executorProviderKind) {
                ProviderKind.CLAUDE -> listOf("default")
                ProviderKind.DEEPSEEK -> listOf("deepseek-v4-flash")
                ProviderKind.ANTHROPIC -> listOf("claude-sonnet-4-6", "claude-3-7-sonnet-20250219", "claude-3-5-haiku-20241022")
                ProviderKind.LLM_ROUTER -> listOf("deepseek/deepseek-r1", "anthropic/claude-3.7-sonnet", "openai/gpt-4o")
                ProviderKind.KIMI -> listOf("kimi-k2.6", "moonshot-v1-32k")
                ProviderKind.NVIDIA_NIM -> listOf(ProviderKind.NVIDIA_NIM.defaultModel)
                ProviderKind.OPENCODE_GO -> listOf("deepseek-v4.1-flash", "kimi-k3.1-pro")
                else -> emptyList()
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // ── 1. Brain Configuration Card (AiPASS) ──
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                width = if (isActive) 1.4.dp else 1.dp,
                color = if (isActive) OrqenEmerald.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(OrqenEmerald.copy(alpha = 0.14f), RoundedCornerShape(11.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Psychology, null, tint = OrqenEmerald, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.aipass_brain_section_title), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            stringResource(R.string.aipass_brain_section_desc),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // Connection State Badge
                val (stateLabelRes, stateColor) = when (connectionState) {
                    AiPassConnectionState.CONNECTED -> R.string.aipass_state_connected to Color(0xFF2E9D72)
                    AiPassConnectionState.AUTHENTICATING -> R.string.aipass_state_authenticating to OrqenEmerald
                    AiPassConnectionState.VERIFYING_CONNECTION -> R.string.aipass_state_verifying to OrqenEmerald
                    AiPassConnectionState.SESSION_EXPIRED -> R.string.aipass_state_expired to MaterialTheme.colorScheme.error
                    AiPassConnectionState.RECONNECT_REQUIRED -> R.string.aipass_state_reconnect to MaterialTheme.colorScheme.error
                    AiPassConnectionState.UNSUPPORTED_CONNECTION -> R.string.aipass_state_unsupported to Color(0xFFD97706)
                    AiPassConnectionState.CONNECTION_ERROR -> R.string.aipass_state_error to MaterialTheme.colorScheme.error
                    AiPassConnectionState.NOT_CONNECTED -> R.string.aipass_state_not_connected to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = stateColor.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, stateColor.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(stateColor, RoundedCornerShape(50)),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(stateLabelRes),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = stateColor,
                        )
                    }
                }

                // Browser Session Status (strictly separate from Coordinator Transport Status)
                val browserStatusText = when (browserSession.state) {
                    AiPassBrowserSessionState.IDLE -> stringResource(R.string.aipass_browser_idle)
                    AiPassBrowserSessionState.BROWSER_OPENED -> stringResource(R.string.aipass_browser_opened)
                    AiPassBrowserSessionState.AUTHENTICATION_IN_PROGRESS -> stringResource(R.string.aipass_browser_auth_in_progress)
                    AiPassBrowserSessionState.RETURNED_TO_APP -> stringResource(R.string.aipass_browser_returned)
                    AiPassBrowserSessionState.AUTHENTICATION_VERIFIED -> stringResource(R.string.aipass_browser_verified)
                    AiPassBrowserSessionState.WEBVIEW_SESSION_AUTHENTICATED -> stringResource(R.string.aipass_browser_webview_auth)
                    AiPassBrowserSessionState.TRANSPORT_CONNECTED -> stringResource(R.string.aipass_state_connected)
                    AiPassBrowserSessionState.SESSION_EXPIRED -> stringResource(R.string.aipass_state_expired)
                    AiPassBrowserSessionState.AUTHENTICATION_FAILED -> stringResource(R.string.aipass_browser_auth_failed)
                }
                Text(
                    text = "${stringResource(R.string.aipass_browser_session_label)}: $browserStatusText",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Primary Browser Actions: Open AiPASS / Sign in with Google via Chrome Custom Tabs
                // (shares the exact same persistent Chrome browser session; never fakes Connected)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            if (AiPassCustomTabsLauncher.launch(context, AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL)) {
                                browserSessionController.onCustomTabOpened(
                                    AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL,
                                    forGoogleAuth = true,
                                )
                                connectionState = AiPassConnectionState.AUTHENTICATING
                            } else {
                                browserSessionController.onAuthenticationFailed("No compatible browser installed")
                            }
                        },
                        modifier = Modifier.weight(1f).height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.aipass_google_signin_cta), fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = {
                            testStatusOk = null
                            testStatusMessage = null
                            onOpenAiPassWeb()
                        },
                        modifier = Modifier.height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(stringResource(R.string.aipass_open_web_short), fontSize = 12.sp)
                    }
                }
                if (connectionState != AiPassConnectionState.NOT_CONNECTED || browserSession.state != AiPassBrowserSessionState.IDLE) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (AiPassCustomTabsLauncher.launch(context, browserSession.lastUrl)) {
                                    browserSessionController.onCustomTabOpened(browserSession.lastUrl, forGoogleAuth = false)
                                }
                            },
                            modifier = Modifier.weight(1f).height(38.dp),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(stringResource(R.string.aipass_open_custom_tab_short), fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                connectionState = AiPassConnectionState.NOT_CONNECTED
                                AiPassRetainedWebViewHost.destroyAndClear()
                                browserSessionController.onDisconnectOrLogout()
                                testStatusOk = null
                                testStatusMessage = null
                            },
                            modifier = Modifier.height(38.dp),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(stringResource(R.string.aipass_disconnect_cta), fontSize = 11.sp)
                        }
                    }
                }

                // Execution mode: Normal / Planner + Executor / Direct
                Text(
                    stringResource(R.string.aipass_exec_mode_title),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        AiPassExecutionMode.NORMAL to R.string.aipass_exec_mode_normal,
                        AiPassExecutionMode.PLANNER_EXECUTOR to R.string.aipass_exec_mode_planner,
                        AiPassExecutionMode.DIRECT to R.string.aipass_exec_mode_direct,
                    ).forEach { (mode, labelRes) ->
                        val selected = executionMode == mode
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) OrqenEmerald.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            border = BorderStroke(1.dp, if (selected) OrqenEmerald.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    executionMode = mode
                                    discoveryMessage = null
                                },
                        ) {
                            Box(Modifier.padding(vertical = 9.dp, horizontal = 6.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    stringResource(labelRes),
                                    fontSize = 10.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = stringResource(
                        when (executionMode) {
                            AiPassExecutionMode.NORMAL -> R.string.aipass_exec_mode_normal_notice
                            AiPassExecutionMode.PLANNER_EXECUTOR -> R.string.aipass_exec_mode_planner_notice
                            AiPassExecutionMode.DIRECT -> R.string.aipass_exec_mode_direct_notice
                        },
                    ),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Mode toggle: Authorized Session Bridge vs Manual Work Order Exchange
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        AiPassSessionMode.AUTHORIZED_SESSION_BRIDGE to R.string.aipass_mode_session_bridge,
                        AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE to R.string.aipass_mode_manual_exchange,
                    ).forEach { (mode, labelRes) ->
                        val selected = sessionMode == mode
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) OrqenEmerald.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            border = BorderStroke(1.dp, if (selected) OrqenEmerald.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    sessionMode = mode
                                    if (mode == AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE) {
                                        connectionState = AiPassConnectionState.UNSUPPORTED_CONNECTION
                                    }
                                },
                        ) {
                            Box(Modifier.padding(vertical = 9.dp, horizontal = 8.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    stringResource(labelRes),
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // Honest feasibility explanation (never fake automated web-extension bridge on Android)
                Text(
                    text = stringResource(
                        if (sessionMode == AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE) {
                            R.string.aipass_manual_exchange_notice
                        } else {
                            R.string.aipass_session_bridge_notice
                        },
                    ),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Collapsible Advanced Bridge Connection (no forced API Key / Base URL / Port on main view)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { bridgeDetailsExpanded = !bridgeDetailsExpanded }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Tune, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.aipass_advanced_bridge_toggle),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (bridgeDetailsExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                AnimatedVisibility(visible = bridgeDetailsExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = endpointUrl,
                            onValueChange = { endpointUrl = it; testStatusMessage = null },
                            label = { Text(stringResource(R.string.aipass_endpoint_label)) },
                            placeholder = { Text(stringResource(R.string.aipass_endpoint_placeholder)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        )

                        // Wire protocol selector
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                stringResource(R.string.aipass_protocol_label),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(
                                    AiPassWireProtocol.OPENAI_CHAT to "OpenAI Chat",
                                    AiPassWireProtocol.ANTHROPIC_MESSAGES to "Anthropic",
                                ).forEach { (proto, label) ->
                                    val selected = wireProtocol == proto
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) OrqenEmerald.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                        border = BorderStroke(1.dp, if (selected) OrqenEmerald.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable { wireProtocol = proto },
                                    ) {
                                        Box(Modifier.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                                            Text(
                                                label,
                                                fontSize = 12.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = secretInput,
                            onValueChange = { secretInput = it; testStatusMessage = null },
                            label = { Text(stringResource(R.string.aipass_auth_token_label)) },
                            placeholder = {
                                Text(
                                    if (hasSavedAiPassSecret) stringResource(R.string.aipass_auth_token_saved)
                                    else stringResource(R.string.providers_quick_key_placeholder),
                                )
                            },
                            singleLine = true,
                            visualTransformation = if (secretVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            trailingIcon = {
                                IconButton(onClick = { secretVisible = !secretVisible }) {
                                    Icon(if (secretVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility, null)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        )

                        OutlinedTextField(
                            value = plannerModel,
                            onValueChange = { plannerModel = it },
                            label = { Text(stringResource(R.string.aipass_planner_model_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        )

                        // Real model discovery: asks the gateway catalog or the signed-in page.
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        isDiscoveringModels = true
                                        discoveryMessage = null
                                        val catalog = onDiscoverModels(currentConfig(), secretInput.trim())
                                        discoveredModels = catalog.models
                                        discoveryMessage = catalog.errorMessage
                                        isDiscoveringModels = false
                                    }
                                },
                                enabled = !isDiscoveringModels,
                                modifier = Modifier.height(34.dp),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Default.Refresh, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.aipass_discover_models), fontSize = 11.sp)
                            }
                            if (discoveredModels.isNotEmpty()) {
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    stringResource(R.string.aipass_discovered_models, discoveredModels.size),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (discoveredModels.isNotEmpty()) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                discoveredModels.take(24).forEach { model ->
                                    val selected = plannerModel == model.id
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (selected) OrqenEmerald.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                        border = BorderStroke(1.dp, if (selected) OrqenEmerald.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                                        modifier = Modifier.clickable { plannerModel = model.id },
                                    ) {
                                        Text(
                                            model.displayName,
                                            fontSize = 10.sp,
                                            color = if (selected) OrqenEmerald else MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }
                        discoveryMessage?.let { message ->
                            Text(
                                message,
                                fontSize = 10.sp,
                                lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            isTesting = true
                            connectionState = AiPassConnectionState.VERIFYING_CONNECTION
                            testStatusMessage = null
                            val cfg = currentConfig()
                            onSaveConfig(cfg, secretInput.trim())
                            when (val res = onTestConnection(cfg, secretInput.trim())) {
                                is AiPassTransportResult.Success -> {
                                    connectionState = AiPassConnectionState.CONNECTED
                                    testStatusOk = true
                                    testStatusMessage = "${res.model.ifBlank { "AiPASS" }} (${res.durationMs}ms)"
                                }
                                is AiPassTransportResult.Failure -> {
                                    connectionState = when {
                                        cfg.sessionMode == AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE -> AiPassConnectionState.UNSUPPORTED_CONNECTION
                                        AiPassBridgeAdapter.isUnsupportedWebPortalEndpoint(cfg.endpointUrl) -> AiPassConnectionState.UNSUPPORTED_CONNECTION
                                        res.httpStatus == 401 -> AiPassConnectionState.SESSION_EXPIRED
                                        res.httpStatus == 403 || res.requiresHumanAuth -> AiPassConnectionState.RECONNECT_REQUIRED
                                        else -> AiPassConnectionState.CONNECTION_ERROR
                                    }
                                    testStatusOk = false
                                    testStatusMessage = res.message
                                }
                            }
                            isTesting = false
                        }
                    },
                    enabled = !isTesting,
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, OrqenEmerald.copy(alpha = 0.6f)),
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.8.dp, color = OrqenEmerald)
                    } else {
                        Icon(Icons.Default.Refresh, null, Modifier.size(15.dp), tint = OrqenEmerald)
                    }
                    Spacer(Modifier.width(7.dp))
                    Text(stringResource(R.string.aipass_test_connection), color = OrqenEmerald, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }

                testStatusMessage?.let { msg ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (testStatusOk == true) Icons.Default.CheckCircle else Icons.Default.Warning,
                            contentDescription = null,
                            tint = if (testStatusOk == true) Color(0xFF2E9D72) else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (testStatusOk == true) "${stringResource(R.string.aipass_connection_ok)} · $msg" else msg,
                            fontSize = 11.sp,
                            color = if (testStatusOk == true) Color(0xFF2E9D72) else MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }

        // ── 2. Executor Configuration Card ──
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(11.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.SmartToy, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.aipass_executor_section_title), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            stringResource(R.string.aipass_executor_section_desc),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // Execution Provider selector chips (AiPASS is strictly excluded)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.aipass_executor_provider_label),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        executorOptions.forEach { (agent, kind, label) ->
                            val selected = if (agent == AgentKind.ANTIGRAVITY) {
                                executorAgent == AgentKind.ANTIGRAVITY
                            } else {
                                executorAgent != AgentKind.ANTIGRAVITY && executorProviderKind == kind
                            }
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (selected) OrqenEmerald.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                border = BorderStroke(1.dp, if (selected) OrqenEmerald.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                                modifier = Modifier.clickable {
                                    executorAgent = agent
                                    executorProviderKind = kind
                                    executorModel = if (agent == AgentKind.ANTIGRAVITY) {
                                        state.antigravityModel.ifBlank { "gemini-3.8-flash-medium" }
                                    } else {
                                        kind.defaultModel
                                    }
                                },
                            ) {
                                Text(
                                    label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) OrqenEmerald else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                    Text(
                        stringResource(
                            if (executorHasCredential) R.string.aipass_executor_reuses_key else R.string.aipass_executor_needs_key,
                        ),
                        fontSize = 11.sp,
                        color = if (executorHasCredential) Color(0xFF2E9D72) else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Execution Model selector (real models for chosen provider + editable field)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.aipass_executor_model_label),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (realExecutorModels.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            realExecutorModels.take(8).forEach { modelId ->
                                val selected = executorModel == modelId
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (selected) OrqenEmerald.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                                    border = BorderStroke(1.dp, if (selected) OrqenEmerald.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                                    modifier = Modifier.clickable { executorModel = modelId },
                                ) {
                                    Text(
                                        modelId,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (selected) OrqenEmerald else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = executorModel,
                        onValueChange = { executorModel = it },
                        label = { Text(stringResource(R.string.aipass_executor_model_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    )
                }

                // Reasoning Effort (when Executor supports it)
                if (executorAgent == AgentKind.ANTIGRAVITY) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(R.string.aipass_executor_effort_label),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("low", "medium", "high").forEach { level ->
                                val selected = executorEffort == level
                                Surface(
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (selected) OrqenEmerald.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                    border = BorderStroke(1.dp, if (selected) OrqenEmerald.copy(alpha = 0.55f) else Color.Transparent),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { executorEffort = level },
                                ) {
                                    Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                        Text(
                                            level.replaceFirstChar { it.uppercase() },
                                            fontSize = 12.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Advanced Workflow Limits & Permissions (collapsed by default)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { advancedExpanded = !advancedExpanded }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Tune, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.aipass_advanced_section_title),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (advancedExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                AnimatedVisibility(visible = advancedExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.aipass_permission_policy), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                AiPassPermissionPolicy.REQUIRE_APPROVAL to stringResource(R.string.aipass_perm_require_approval),
                                AiPassPermissionPolicy.ALLOW_SAFE_TOOLS to stringResource(R.string.aipass_perm_allow_safe),
                            ).forEach { (policy, label) ->
                                val selected = permissionPolicy == policy
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) OrqenEmerald.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                                    border = BorderStroke(1.dp, if (selected) OrqenEmerald.copy(alpha = 0.5f) else Color.Transparent),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { permissionPolicy = policy },
                                ) {
                                    Box(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                                        Text(label, fontSize = 11.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }

                        Text(stringResource(R.string.aipass_max_iterations), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(3, 6, 10).forEach { limit ->
                                val selected = maxIterations == limit
                                Surface(
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (selected) OrqenEmerald.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { maxIterations = limit },
                                ) {
                                    Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                        Text("$limit", fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                                    }
                                }
                            }
                        }

                        Text(stringResource(R.string.aipass_context_policy), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                AiPassContextPolicy.MINIMAL_DIFF to "Diff",
                                AiPassContextPolicy.RELEVANT_FILES to "Relevant",
                                AiPassContextPolicy.SUMMARY_ONLY to "Summary",
                            ).forEach { (policy, label) ->
                                val selected = contextPolicy == policy
                                Surface(
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (selected) OrqenEmerald.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { contextPolicy = policy },
                                ) {
                                    Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                        Text(label, fontSize = 11.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = {
                        val cfg = currentConfig()
                        onActivateAiPass(cfg, secretInput.trim())
                    },
                    enabled = !state.isRunning,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(13.dp),
                ) {
                    Icon(if (isActive) Icons.Default.Check else Icons.Default.AutoAwesome, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.aipass_activate_button), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
