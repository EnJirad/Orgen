package com.orqen.harness.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.annotation.StringRes
import com.orqen.harness.R
import com.orqen.harness.data.ApiKeyInfo
import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.DSH_PROTOCOL_PROVIDERS
import com.orqen.harness.model.ProviderKind
import com.orqen.harness.model.ProviderProfile
import com.orqen.harness.model.defaultDshApiForProvider
import com.orqen.harness.model.inferredDshApiForUrl
import com.orqen.harness.model.providersForAgent
import com.orqen.harness.network.ConnectionValidation
import com.orqen.harness.network.DiscoveredModel
import com.orqen.harness.network.ModelDiscoveryResult
import com.orqen.harness.runtime.AntigravityAuthStatus
import com.orqen.harness.ui.theme.OrqenMint
import com.orqen.harness.ui.theme.OrqenEmerald
import kotlinx.coroutines.launch

private data class KeyConnectionStatus(
    val message: String,
    val successful: Boolean? = null,
    val providerMessage: String? = null,
    val label: String = if (successful == true) "Verified" else "Failed",
)

private enum class ProvidersHubTab { RECOMMENDED, CUSTOM, AIPASS }

private const val ENTRY_ANTIGRAVITY = "ANTIGRAVITY"

@Composable
private fun localizeAgentInstallMessage(message: String): String {
    val trimmed = message.trim().removePrefix("• ").removePrefix("- ").trim()
    return if (trimmed.startsWith("Downloading ") && trimmed.endsWith(" bundle")) {
        stringResource(
            R.string.runtime_msg_downloading_bundle,
            trimmed.removePrefix("Downloading ").removeSuffix(" bundle"),
        )
    } else {
        message
    }
}

/**
 * Formats Antigravity model identifiers into human-friendly names without a fixed table, so new
 * families agy starts listing (for example gemini-4-argon or claude-sonnet-5-5) read correctly.
 * "gemini-3.8-flash-high" → "Gemini 3.8 Flash (High)", "claude-opus-4-6-thinking" →
 * "Claude Opus 4.6 (Thinking)". The medium effort is the default and is not labelled.
 */
internal fun formatAntigravityModelName(id: String): String {
    val tokens = id.trim().split('-').filter(String::isNotEmpty).toMutableList()
    if (tokens.isEmpty()) return id
    val qualifiers = mutableListOf<String>()
    while (tokens.size > 1) {
        when (tokens.last().lowercase(java.util.Locale.ROOT)) {
            "high" -> qualifiers.add(0, "High")
            "low" -> qualifiers.add(0, "Low")
            "minimal" -> qualifiers.add(0, "Minimal")
            "thinking" -> qualifiers.add(0, "Thinking")
            "medium" -> Unit
            else -> break
        }
        tokens.removeAt(tokens.lastIndex)
    }
    val words = mutableListOf<String>()
    for (token in tokens) {
        val previous = words.lastOrNull()
        // Claude-style versions are split into separate numbers: "4-6" means 4.6.
        if (token.all(Char::isDigit) && token.length <= 2 && previous != null &&
            previous.all { it.isDigit() } && !previous.contains('.')
        ) {
            words[words.lastIndex] = "$previous.$token"
            continue
        }
        words += when (token.lowercase(java.util.Locale.ROOT)) {
            "gpt" -> "GPT"
            "oss" -> "OSS"
            else -> if (token.any(Char::isDigit) && token.any(Char::isLetter)) {
                token.uppercase(java.util.Locale.ROOT)
            } else {
                token.replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.ROOT) else it.toString() }
            }
        }
    }
    val name = words.joinToString(" ")
    return if (qualifiers.isEmpty()) name else "$name (${qualifiers.joinToString(", ")})"
}

/** Returns tier classification badges for Antigravity models. */
@Composable
internal fun formatAntigravityModelTier(id: String): String {
    val geminiMajor = Regex("gemini-(\\d+)").find(id)?.groupValues?.get(1)?.toIntOrNull()
    return when {
        id.contains("claude") -> "Anthropic"
        id.contains("gpt") -> stringResource(R.string.st_tier_open_source)
        id.contains("-pro") -> stringResource(R.string.st_tier_pro_reasoning)
        geminiMajor != null && geminiMajor >= 4 -> stringResource(R.string.agent_recommended)
        id.contains("3.8") -> stringResource(R.string.agent_recommended)
        id.contains("3.6") -> stringResource(R.string.st_tier_stable)
        else -> ""
    }
}

/**
 * Dedicated Agent + AI connection hub.
 *
 * Replaces the old dashboard Terminal tab. Terminal is now a FAB
 * on the project/workspace screen; this screen owns:
 *  1. Status hero (active agent + model + connectivity)
 *  2. Coding agent picker + installs + updates
 *  3. AI connection (Antigravity OAuth OR provider + model + API keys)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentScreen(
    state: AppUiState,
    onSaveProvider: (ProviderProfile, String) -> Unit,
    onDiscoverModels: suspend (ProviderProfile, String) -> ModelDiscoveryResult,
    onValidateProvider: suspend (ProviderProfile, String, List<DiscoveredModel>) -> ConnectionValidation,
    onPing: () -> Unit,
    getSavedApiKey: (ProviderKind) -> String,
    getSavedApiKeys: (ProviderKind) -> List<ApiKeyInfo>,
    onAddApiKey: (ProviderKind, String, String) -> List<ApiKeyInfo>,
    onActivateApiKey: (ProviderKind, String) -> List<ApiKeyInfo>,
    onRemoveApiKey: (ProviderKind, String) -> List<ApiKeyInfo>,
    onSelectAgent: (AgentKind) -> Unit = {},
    onInstallAgent: (AgentKind) -> Unit = {},
    onCheckAgentUpdates: () -> Unit = {},
    onUpdateAgent: (AgentKind) -> Unit = {},
    onStartAntigravityLogin: () -> Unit = {},
    onSubmitAntigravityCode: (String) -> Unit = {},
    onLogoutAntigravity: () -> Unit = {},
    onRefreshAntigravityModels: () -> Unit = {},
    onSetAntigravityModel: (String) -> Unit = {},
    onSetAntigravityEffort: (String) -> Unit = {},
    onOpenMcpServers: () -> Unit = {},
    onSaveAiPassConfig: (com.orqen.harness.aipass.AiPassProviderConfig, String) -> Unit = { _, _ -> },
    onActivateAiPass: (com.orqen.harness.aipass.AiPassProviderConfig, String) -> Unit = { _, _ -> },
    onTestAiPassConnection: suspend (com.orqen.harness.aipass.AiPassProviderConfig, String) -> com.orqen.harness.aipass.AiPassTransportResult = { _, _ ->
        com.orqen.harness.aipass.AiPassTransportResult.Failure("Not configured")
    },
    onDiscoverAiPassModels: suspend (com.orqen.harness.aipass.AiPassProviderConfig, String) -> com.orqen.harness.aipass.AiPassModelCatalog = { _, _ ->
        com.orqen.harness.aipass.AiPassModelCatalog(errorMessage = "Not configured")
    },
    onOpenAiPassWeb: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var selectedKind by rememberSaveable { mutableStateOf(state.provider.kind) }
    val selectedProviderTitle = stringResource(selectedKind.titleRes())
    val selectedProviderVerifiedMessage = stringResource(
        R.string.agent_connection_verified,
        selectedProviderTitle,
    )
    val verifiedStatusLabel = stringResource(R.string.agent_status_verified)
    var baseUrl by rememberSaveable { mutableStateOf(state.provider.baseUrl) }
    var model by rememberSaveable { mutableStateOf(state.provider.model) }
    var dshApi by rememberSaveable { mutableStateOf(state.provider.dshApi) }
    var openRouterProviderOrder by rememberSaveable {
        mutableStateOf(state.provider.openRouterProviderOrder)
    }
    var openRouterAllowFallbacks by rememberSaveable {
        mutableStateOf(state.provider.openRouterAllowFallbacks)
    }
    var customHeaders by remember { mutableStateOf(state.provider.customHeaders) }
    var apiKey by rememberSaveable(selectedKind) { mutableStateOf(getSavedApiKey(selectedKind)) }
    var savedKeys by remember(selectedKind, state.activeApiKeyName) {
        mutableStateOf(getSavedApiKeys(selectedKind))
    }
    var newKeyName by rememberSaveable(selectedKind) { mutableStateOf("") }
    var newApiKey by rememberSaveable(selectedKind) { mutableStateOf("") }
    var newKeyVisible by rememberSaveable(selectedKind, savedKeys.isEmpty()) { mutableStateOf(savedKeys.isEmpty()) }
    var models by remember(selectedKind, baseUrl) { mutableStateOf(emptyList<DiscoveredModel>()) }
    var modelSearch by rememberSaveable(selectedKind) { mutableStateOf("") }
    var showModels by rememberSaveable { mutableStateOf(false) }
    var isDiscovering by remember { mutableStateOf(false) }
    var isValidating by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusOk by remember { mutableStateOf(false) }
    var statusProviderMessage by remember { mutableStateOf<String?>(null) }
    var keyConnectionStatuses by remember(selectedKind) {
        mutableStateOf<Map<String, KeyConnectionStatus>>(emptyMap())
    }
    // Antigravity model sheet state
    var showAntigravityModelSheet by rememberSaveable { mutableStateOf(false) }
    var antigravitySearch by rememberSaveable { mutableStateOf("") }
    var antigravityCode by rememberSaveable { mutableStateOf("") }

    var activeHubTab by rememberSaveable {
        mutableStateOf(
            when {
                state.agentKind == AgentKind.AIPASS -> ProvidersHubTab.AIPASS
                state.agentKind != AgentKind.ANTIGRAVITY && state.provider.kind == ProviderKind.CUSTOM -> ProvidersHubTab.CUSTOM
                else -> ProvidersHubTab.RECOMMENDED
            },
        )
    }
    var expandedEntryId by rememberSaveable {
        mutableStateOf<String?>(
            when {
                state.agentKind == AgentKind.ANTIGRAVITY -> ENTRY_ANTIGRAVITY
                state.provider.kind == ProviderKind.CUSTOM -> null
                else -> state.provider.kind.name
            },
        )
    }

    fun defaultEngineFor(kind: ProviderKind): AgentKind {
        if (kind == ProviderKind.CLAUDE) return AgentKind.CLAUDE_CODE
        if (state.agentKind != AgentKind.ANTIGRAVITY && kind in providersForAgent(state.agentKind)) {
            return state.agentKind
        }
        val installed = state.installedAgentVersions
        return when {
            kind == ProviderKind.DEEPSEEK && installed.containsKey(AgentKind.DEEPSEEK_HARNESS) -> AgentKind.DEEPSEEK_HARNESS
            kind == ProviderKind.CUSTOM && installed.containsKey(AgentKind.DEEPSEEK_HARNESS) -> AgentKind.DEEPSEEK_HARNESS
            installed.containsKey(AgentKind.CLAUDE_CODE) -> AgentKind.CLAUDE_CODE
            installed.containsKey(AgentKind.DEEPSEEK_HARNESS) -> AgentKind.DEEPSEEK_HARNESS
            kind == ProviderKind.DEEPSEEK || kind == ProviderKind.CUSTOM -> AgentKind.DEEPSEEK_HARNESS
            else -> AgentKind.CLAUDE_CODE
        }
    }

    var targetEngine by rememberSaveable {
        mutableStateOf(
            if (state.agentKind == AgentKind.ANTIGRAVITY) defaultEngineFor(selectedKind) else state.agentKind,
        )
    }

    fun selectProviderForEditing(kind: ProviderKind, preferredEngine: AgentKind? = null) {
        selectedKind = kind
        val isSavedKind = state.agentKind != AgentKind.ANTIGRAVITY && state.provider.kind == kind
        baseUrl = if (isSavedKind) state.provider.baseUrl else kind.defaultBaseUrl
        model = if (isSavedKind) state.provider.model else kind.defaultModel
        dshApi = if (isSavedKind) state.provider.dshApi else defaultDshApiForProvider(kind)
        openRouterProviderOrder = if (isSavedKind) state.provider.openRouterProviderOrder else ""
        openRouterAllowFallbacks = if (isSavedKind) state.provider.openRouterAllowFallbacks else true
        customHeaders = if (isSavedKind) state.provider.customHeaders else ""
        apiKey = getSavedApiKey(kind)
        savedKeys = getSavedApiKeys(kind)
        newKeyName = ""
        newApiKey = ""
        newKeyVisible = savedKeys.isEmpty()
        models = emptyList()
        modelSearch = ""
        showModels = false
        status = null
        statusProviderMessage = null
        keyConnectionStatuses = emptyMap()
        targetEngine = when {
            kind == ProviderKind.CLAUDE -> AgentKind.CLAUDE_CODE
            preferredEngine != null && preferredEngine != AgentKind.ANTIGRAVITY -> preferredEngine
            else -> defaultEngineFor(kind)
        }
    }

    fun validateAndActivateCurrentProvider() {
        val engine = if (selectedKind == ProviderKind.CLAUDE) AgentKind.CLAUDE_CODE else targetEngine
        if (!state.installedAgentVersions.containsKey(engine)) return
        if (state.isRunning && state.agentKind != engine) {
            onSelectAgent(engine)
            return
        }
        scope.launch {
            isValidating = true
            val kind = selectedKind
            // Auto-save inline API key if the user pasted one without tapping "Save key" separately
            if (newApiKey.isNotBlank()) {
                val keyName = newKeyName.trim().ifBlank {
                    context.getString(R.string.st_key_default_name, context.getString(kind.titleRes()))
                }
                savedKeys = onAddApiKey(kind, keyName, newApiKey.trim())
                apiKey = getSavedApiKey(kind)
                newKeyName = ""
                newApiKey = ""
                newKeyVisible = false
            }
            val effectiveKey = apiKey.trim()
            if (state.agentKind != engine) {
                onSelectAgent(engine)
            }
            val activeKeyId = savedKeys.firstOrNull { it.isActive }?.id
            if (activeKeyId != null) {
                keyConnectionStatuses = keyConnectionStatuses +
                    (activeKeyId to KeyConnectionStatus(context.getString(R.string.st_checking_connection)))
                status = null
            } else {
                status = context.getString(R.string.st_checking_connection)
                statusOk = true
            }
            val url = if (kind.fixedBaseUrl) kind.defaultBaseUrl else baseUrl.trim()
            val profile = ProviderProfile(
                kind,
                url,
                model.trim(),
                dshApi = dshApi,
                openRouterProviderOrder = openRouterProviderOrder,
                openRouterAllowFallbacks = openRouterAllowFallbacks,
                customHeaders = customHeaders,
            )
            if (kind == ProviderKind.CLAUDE) {
                onSaveProvider(profile, effectiveKey)
                status = context.getString(R.string.st_claude_token_saved_status)
                statusOk = true
                activeKeyId?.let {
                    keyConnectionStatuses = keyConnectionStatuses +
                        (it to KeyConnectionStatus(context.getString(R.string.st_subscription_token_saved), true, label = context.getString(R.string.st_saved)))
                }
            } else when (val result = onValidateProvider(profile, effectiveKey, models)) {
                is ConnectionValidation.Success -> {
                    onSaveProvider(profile, effectiveKey)
                    if (activeKeyId != null) {
                        keyConnectionStatuses = keyConnectionStatuses +
                            (activeKeyId to KeyConnectionStatus(selectedProviderVerifiedMessage, true, label = verifiedStatusLabel))
                    } else {
                        status = selectedProviderVerifiedMessage
                        statusOk = true
                    }
                }
                is ConnectionValidation.Failure -> {
                    if (activeKeyId != null) {
                        keyConnectionStatuses = keyConnectionStatuses +
                            (activeKeyId to KeyConnectionStatus(result.message, false, result.providerMessage, result.label))
                    } else {
                        status = result.message
                        statusOk = false
                        statusProviderMessage = result.providerMessage
                    }
                }
            }
            isValidating = false
        }
    }

    val providerSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val antigravitySheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val filteredModels = remember(models, modelSearch) {
        val q = modelSearch.trim()
        if (q.isBlank()) models else models.filter {
            it.id.contains(q, true) || it.displayName.contains(q, true)
        }
    }

    val antigravityModelList = remember(state.antigravityModels) {
        if (state.antigravityModels.isNotEmpty()) state.antigravityModels
        else listOf(
            "gemini-3.8-flash-high",
            "gemini-3.8-flash-medium",
            "gemini-3.6-flash-high",
            "gemini-3.6-flash-medium",
            "gemini-3.6-flash-low",
            "gemini-3.1-pro-high",
            "gemini-3.1-pro-low",
            "claude-sonnet-4-6",
            "claude-opus-4-6-thinking",
            "gpt-oss-120b-medium",
        )
    }

    val filteredAntigravityModels = remember(antigravityModelList, antigravitySearch) {
        val q = antigravitySearch.trim()
        if (q.isBlank()) antigravityModelList
        else antigravityModelList.filter {
            it.contains(q, true) || formatAntigravityModelName(it).contains(q, true)
        }
    }

    fun discoverModels() {
        val effectiveKey = apiKey.trim().ifBlank { newApiKey.trim() }
        val supportsPublicDiscovery = selectedKind == ProviderKind.LLM_ROUTER ||
            selectedKind == ProviderKind.OPENCODE_ZEN ||
            selectedKind == ProviderKind.OPENCODE_GO ||
            selectedKind == ProviderKind.CUSTOM // self-hosted servers often need no key
        if (effectiveKey.isBlank() && !supportsPublicDiscovery) {
            status = context.getString(R.string.st_discover_need_key)
            statusOk = false
            statusProviderMessage = null
            newKeyVisible = true
            showModels = true
            return
        }
        scope.launch {
            isDiscovering = true
            status = context.getString(R.string.st_discovering_models_from, context.getString(selectedKind.titleRes()))
            statusOk = true
            statusProviderMessage = null
            val kind = selectedKind
            val url = if (kind.fixedBaseUrl) kind.defaultBaseUrl else baseUrl.trim()
            val profile = ProviderProfile(
                kind,
                url,
                model.trim(),
                dshApi = dshApi,
                openRouterProviderOrder = openRouterProviderOrder,
                openRouterAllowFallbacks = openRouterAllowFallbacks,
                customHeaders = customHeaders,
            )
            when (val result = onDiscoverModels(profile, effectiveKey)) {
                is ModelDiscoveryResult.Success -> {
                    models = result.models
                    if (apiKey.isBlank() && newApiKey.isNotBlank()) {
                        val keyName = newKeyName.trim().ifBlank { context.getString(R.string.st_key_default_name, context.getString(kind.titleRes())) }
                        savedKeys = onAddApiKey(kind, keyName, newApiKey.trim())
                        apiKey = getSavedApiKey(kind)
                        newKeyName = ""
                        newApiKey = ""
                        newKeyVisible = false
                    }
                    status = context.getString(R.string.st_discovered_models_from, result.models.size, context.getString(selectedKind.titleRes()))
                    statusOk = true
                    statusProviderMessage = null
                    showModels = true
                }
                is ModelDiscoveryResult.Failure -> {
                    status = result.message
                    statusOk = false
                    statusProviderMessage = result.providerMessage
                }
            }
            isDiscovering = false
        }
    }

    // ── Live connection status calculations ──
    val isAntigravity = state.agentKind == AgentKind.ANTIGRAVITY
    val antigravityTesting = isAntigravity && state.apiPingStatus == ApiPingStatus.PINGING
    val antigravityHelloFailed = isAntigravity && state.apiPingStatus == ApiPingStatus.FAILED
    val pillLoading = antigravityTesting || (!isAntigravity && state.apiPingStatus == ApiPingStatus.PINGING)

    val (dot, label, pillBg) = if (isAntigravity) {
        when {
            antigravityTesting -> Triple(OrqenEmerald, stringResource(R.string.agent_status_testing), OrqenEmerald.copy(alpha = 0.13f))
            state.antigravityAuth.status != AntigravityAuthStatus.SIGNED_IN || antigravityHelloFailed ->
                Triple(MaterialTheme.colorScheme.error, stringResource(R.string.agent_status_attention), MaterialTheme.colorScheme.error.copy(alpha = 0.12f))
            else -> Triple(Color(0xFF58C9A3), stringResource(R.string.agent_status_online), Color(0xFF58C9A3).copy(alpha = 0.13f))
        }
    } else {
        when (state.apiPingStatus) {
            ApiPingStatus.OK -> Triple(Color(0xFF58C9A3), stringResource(R.string.agent_status_online), Color(0xFF58C9A3).copy(alpha = 0.13f))
            ApiPingStatus.FAILED -> Triple(MaterialTheme.colorScheme.error, stringResource(R.string.agent_status_attention), MaterialTheme.colorScheme.error.copy(alpha = 0.12f))
            ApiPingStatus.PINGING -> Triple(OrqenEmerald, stringResource(R.string.agent_status_testing), OrqenEmerald.copy(alpha = 0.13f))
            ApiPingStatus.IDLE -> Triple(MaterialTheme.colorScheme.onSurfaceVariant, stringResource(R.string.agent_status_not_tested), MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
        }
    }

    // ── Antigravity Model Modal Bottom Sheet ──
    if (showAntigravityModelSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAntigravityModelSheet = false },
            sheetState = antigravitySheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.82f)
                    .padding(horizontal = 20.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.st_select_model), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            stringResource(R.string.st_available_for_antigravity, filteredAntigravityModels.size),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onRefreshAntigravityModels, enabled = !state.antigravityModelsLoading) {
                        if (state.antigravityModelsLoading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.Refresh, stringResource(R.string.provider_refresh_models))
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = antigravitySearch,
                    onValueChange = { antigravitySearch = it },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    placeholder = { Text(stringResource(R.string.st_search_model_or_series)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                )
                Spacer(Modifier.height(12.dp))

                if (filteredAntigravityModels.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.st_no_matching_models_found), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(
                        Modifier.weight(1f),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(filteredAntigravityModels, key = { it }) { modelId ->
                            val isSelected = state.antigravityModel == modelId
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (isSelected) OrqenEmerald.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) OrqenEmerald.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSetAntigravityModel(modelId)
                                        showAntigravityModelSheet = false
                                    },
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                formatAntigravityModelName(modelId),
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 14.sp,
                                                color = if (isSelected) OrqenEmerald else MaterialTheme.colorScheme.onSurface,
                                            )
                                            val tier = formatAntigravityModelTier(modelId)
                                            if (tier.isNotEmpty()) {
                                                Spacer(Modifier.width(8.dp))
                                                Surface(
                                                    color = if (isSelected) OrqenEmerald.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant,
                                                    shape = RoundedCornerShape(4.dp),
                                                ) {
                                                    Text(
                                                        tier,
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = if (isSelected) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            modelId,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    AgentSelectionDot(selected = isSelected)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ── Provider Models Modal Bottom Sheet ──
    if (showModels) {
        ModalBottomSheet(
            onDismissRequest = { showModels = false },
            sheetState = providerSheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.82f)
                    .padding(horizontal = 20.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.provider_available_models), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            if (models.isEmpty()) selectedKind.localizedTitle() else stringResource(R.string.st_models_filtered_count, filteredModels.size, models.size),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = ::discoverModels, enabled = !isDiscovering) {
                        if (isDiscovering) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = OrqenEmerald)
                        } else {
                            Icon(Icons.Default.Refresh, stringResource(R.string.provider_refresh_models))
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = modelSearch,
                    onValueChange = { modelSearch = it },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    placeholder = { Text(stringResource(R.string.st_search_model_or_custom)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                )
                Spacer(Modifier.height(12.dp))

                if (status != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (statusOk) OrqenEmerald.copy(alpha = 0.09f)
                        else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                        border = BorderStroke(
                            1.dp,
                            if (statusOk) OrqenEmerald.copy(alpha = 0.28f)
                            else MaterialTheme.colorScheme.error.copy(alpha = 0.35f),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isDiscovering) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 1.6.dp,
                                    color = OrqenEmerald,
                                )
                            } else {
                                Icon(
                                    if (statusOk) Icons.Default.Info else Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = if (statusOk) OrqenEmerald else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                status.orEmpty(),
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = if (statusOk) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            }
                            statusProviderMessage?.let { providerMessage ->
                                Text(
                                    stringResource(R.string.st_provider_message, providerMessage),
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 23.dp, top = 5.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }

                if (isDiscovering) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(Modifier.size(32.dp), color = OrqenEmerald, strokeWidth = 3.dp)
                            Spacer(Modifier.height(14.dp))
                            Text(
                                stringResource(R.string.st_discovering_models_from, selectedKind.localizedTitle()),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else if (filteredModels.isEmpty()) {
                    Column(
                        Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (modelSearch.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = OrqenEmerald.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, OrqenEmerald.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        model = modelSearch.trim()
                                        modelSearch = ""
                                        showModels = false
                                    },
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Default.Check, null, tint = OrqenEmerald, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(stringResource(R.string.st_use_custom_model_id), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(modelSearch.trim(), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = OrqenEmerald)
                                    }
                                }
                            }
                        }


                        Button(
                            onClick = ::discoverModels,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.st_discover_models_from_api))
                        }

                        val recommended = remember(selectedKind, context) { defaultModelsForProvider(selectedKind, context) }
                        if (recommended.isNotEmpty()) {
                            Text(
                                stringResource(R.string.st_recommended_models),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            recommended.forEach { opt ->
                                val isSelected = model == opt.id
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isSelected) OrqenEmerald.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
                                    border = BorderStroke(
                                        1.dp,
                                        if (isSelected) OrqenEmerald.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            model = opt.id
                                            modelSearch = ""
                                            showModels = false
                                        },
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                opt.displayName,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 14.sp,
                                                color = if (isSelected) OrqenEmerald else MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                opt.id,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        AgentSelectionDot(selected = isSelected)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        Modifier.weight(1f),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (modelSearch.isNotBlank() && filteredModels.none { it.id.equals(modelSearch.trim(), ignoreCase = true) }) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = OrqenEmerald.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, OrqenEmerald.copy(alpha = 0.5f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            model = modelSearch.trim()
                                            modelSearch = ""
                                            showModels = false
                                        },
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(Icons.Default.Check, null, tint = OrqenEmerald, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(stringResource(R.string.st_use_custom_model_id), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text(modelSearch.trim(), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = OrqenEmerald)
                                        }
                                    }
                                }
                            }
                        }
                        items(filteredModels, key = { it.id }) { option ->
                            val isSelected = model == option.id
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (isSelected) OrqenEmerald.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) OrqenEmerald.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        model = option.id
                                        modelSearch = ""
                                        showModels = false
                                    },
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                option.displayName,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 14.sp,
                                                color = if (isSelected) OrqenEmerald else MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (option.isFree) {
                                                Spacer(Modifier.width(6.dp))
                                                Text(stringResource(R.string.st_free), color = Color(0xFF58C99C), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                        if (option.displayName != option.id) {
                                            Text(
                                                option.id,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    AgentSelectionDot(selected = isSelected)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                modifier = Modifier.padding(top = 4.dp),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                            modifier = Modifier.size(34.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.SmartToy,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(stringResource(R.string.agent_screen_title), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(
                                when (state.agentKind) {
                                    AgentKind.ANTIGRAVITY -> "Antigravity · ${formatAntigravityModelName(state.antigravityModel)}"
                                    AgentKind.AIPASS -> stringResource(R.string.aipass_active_route, state.aiPassConfig.executorDisplayLabel)
                                    else -> "${state.provider.kind.localizedTitle()} · ${state.provider.model.ifBlank { state.agentKind.localizedTitle() }}"
                                },
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    // Top Bar Live Status Pill
                    Surface(
                        color = pillBg,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, dot.copy(alpha = 0.35f)),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(6.5.dp).background(dot, CircleShape))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (pillLoading) stringResource(R.string.provider_checking) else label,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = dot,
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ── 1. Active AI Status Card ──
            item(key = "active-ai-card") {
                ActiveAiSummaryCard(
                    state = state,
                    dot = dot,
                    label = if (pillLoading) stringResource(R.string.provider_checking) else label,
                    pillBg = pillBg,
                    isTesting = pillLoading,
                    onTest = onPing,
                )
            }

            // ── 2. Tab Switcher (Recommended | Custom | AiPASS) ──
            item(key = "providers-hub-tabs") {
                ProvidersTwoTabBar(
                    activeTab = activeHubTab,
                    isCustomActive = !isAntigravity && state.agentKind != AgentKind.AIPASS && state.provider.kind == ProviderKind.CUSTOM,
                    isAiPassActive = state.agentKind == AgentKind.AIPASS,
                    onSelectTab = { tab ->
                        activeHubTab = tab
                        if (tab == ProvidersHubTab.CUSTOM) {
                            if (selectedKind != ProviderKind.CUSTOM) {
                                selectProviderForEditing(ProviderKind.CUSTOM)
                            }
                        } else if (tab == ProvidersHubTab.RECOMMENDED) {
                            if (selectedKind == ProviderKind.CUSTOM) {
                                val fallback = if (state.agentKind == AgentKind.ANTIGRAVITY || state.agentKind == AgentKind.AIPASS) null else state.provider.kind.takeUnless { it == ProviderKind.CUSTOM }
                                if (fallback != null) {
                                    selectProviderForEditing(fallback)
                                    expandedEntryId = fallback.name
                                } else {
                                    expandedEntryId = ENTRY_ANTIGRAVITY
                                }
                            }
                        }
                    },
                )
            }

            if (activeHubTab == ProvidersHubTab.RECOMMENDED) {
                // ── Category 1: Accounts & Subscriptions ──
                item(key = "cat-accounts") {
                    ProviderCategoryHeader(
                        title = stringResource(R.string.providers_cat_accounts),
                        icon = Icons.Default.AutoAwesome,
                    )
                }

                item(key = "entry-antigravity") {
                    val isExpanded = expandedEntryId == ENTRY_ANTIGRAVITY
                    val isActive = state.agentKind == AgentKind.ANTIGRAVITY
                    RecommendedAntigravityCard(
                        state = state,
                        isActive = isActive,
                        isExpanded = isExpanded,
                        code = antigravityCode,
                        onToggleExpand = {
                            expandedEntryId = if (isExpanded) null else ENTRY_ANTIGRAVITY
                        },
                        onActivate = { onSelectAgent(AgentKind.ANTIGRAVITY) },
                        onInstall = { onInstallAgent(AgentKind.ANTIGRAVITY) },
                        onCode = { antigravityCode = it },
                        onStartLogin = onStartAntigravityLogin,
                        onSubmitCode = { onSubmitAntigravityCode(antigravityCode); antigravityCode = "" },
                        onLogout = onLogoutAntigravity,
                        onRefreshModels = onRefreshAntigravityModels,
                        onOpenModelSheet = { showAntigravityModelSheet = true },
                        onSetEffort = onSetAntigravityEffort,
                        onTest = onPing,
                    )
                }

                item(key = "entry-claude") {
                    val kind = ProviderKind.CLAUDE
                    val isExpanded = expandedEntryId == kind.name
                    val isActive = state.agentKind != AgentKind.ANTIGRAVITY && state.provider.kind == kind
                    RecommendedApiProviderCard(
                        kind = kind,
                        badgeLabel = stringResource(R.string.providers_badge_subscription),
                        state = state,
                        isActive = isActive,
                        isExpanded = isExpanded,
                        hasSavedKey = getSavedApiKeys(kind).isNotEmpty(),
                        targetEngine = if (selectedKind == kind) targetEngine else AgentKind.CLAUDE_CODE,
                        baseUrl = if (selectedKind == kind) baseUrl else kind.defaultBaseUrl,
                        model = if (selectedKind == kind) model else kind.defaultModel,
                        openRouterProviderOrder = "",
                        openRouterAllowFallbacks = true,
                        apiKey = if (selectedKind == kind) apiKey else "",
                        models = if (selectedKind == kind) models else emptyList(),
                        isDiscovering = selectedKind == kind && isDiscovering,
                        isValidating = selectedKind == kind && isValidating,
                        status = if (selectedKind == kind) status else null,
                        statusOk = statusOk,
                        statusProviderMessage = if (selectedKind == kind) statusProviderMessage else null,
                        keyConnectionStatuses = if (selectedKind == kind) keyConnectionStatuses else emptyMap(),
                        savedKeys = if (selectedKind == kind) savedKeys else emptyList(),
                        newKeyName = if (selectedKind == kind) newKeyName else "",
                        newApiKey = if (selectedKind == kind) newApiKey else "",
                        newKeyVisible = newKeyVisible,
                        onToggleExpand = {
                            if (isExpanded) {
                                expandedEntryId = null
                            } else {
                                selectProviderForEditing(kind, AgentKind.CLAUDE_CODE)
                                expandedEntryId = kind.name
                            }
                        },
                        onSelectEngine = { targetEngine = it },
                        onInstallEngine = onInstallAgent,
                        onOpenRouterProviderOrder = {},
                        onOpenRouterAllowFallbacks = {},
                        onNewKeyName = { newKeyName = it },
                        onNewApiKey = { newApiKey = it },
                        onToggleNewKey = { newKeyVisible = !newKeyVisible },
                        onAddKey = {
                            savedKeys = onAddApiKey(kind, newKeyName, newApiKey.trim())
                            newKeyName = ""
                            newApiKey = ""
                            apiKey = getSavedApiKey(kind)
                            status = context.getString(R.string.st_api_key_added_for, context.getString(kind.titleRes()))
                            statusOk = true
                        },
                        onActivateKey = { keyId ->
                            savedKeys = onActivateApiKey(kind, keyId)
                            apiKey = getSavedApiKey(kind)
                            status = context.getString(R.string.st_active_key_changed_for, context.getString(kind.titleRes()))
                            statusOk = true
                        },
                        onRemoveKey = { keyId ->
                            savedKeys = onRemoveApiKey(kind, keyId)
                            apiKey = getSavedApiKey(kind)
                            keyConnectionStatuses = keyConnectionStatuses - keyId
                            status = context.getString(R.string.st_api_key_removed_from, context.getString(kind.titleRes()))
                            statusOk = true
                        },
                        onOpenModelSheet = { showModels = true },
                        onDiscover = ::discoverModels,
                        onActivate = ::validateAndActivateCurrentProvider,
                        onTestActive = onPing,
                    )
                }

                // ── Category 2: Direct API Providers ──
                item(key = "cat-direct-api") {
                    ProviderCategoryHeader(
                        title = stringResource(R.string.providers_cat_direct_api),
                        icon = Icons.Default.Cloud,
                    )
                }

                val directProviders = listOf(
                    ProviderKind.ANTHROPIC,
                    ProviderKind.DEEPSEEK,
                    ProviderKind.KIMI,
                    ProviderKind.NVIDIA_NIM,
                )
                items(directProviders, key = { "entry-${it.name}" }) { kind ->
                    val isExpanded = expandedEntryId == kind.name
                    val isActive = state.agentKind != AgentKind.ANTIGRAVITY && state.provider.kind == kind
                    RecommendedApiProviderCard(
                        kind = kind,
                        badgeLabel = stringResource(R.string.providers_badge_api_key),
                        state = state,
                        isActive = isActive,
                        isExpanded = isExpanded,
                        hasSavedKey = getSavedApiKeys(kind).isNotEmpty(),
                        targetEngine = if (selectedKind == kind) targetEngine else defaultEngineFor(kind),
                        baseUrl = if (selectedKind == kind) baseUrl else kind.defaultBaseUrl,
                        model = if (selectedKind == kind) model else kind.defaultModel,
                        openRouterProviderOrder = "",
                        openRouterAllowFallbacks = true,
                        apiKey = if (selectedKind == kind) apiKey else "",
                        models = if (selectedKind == kind) models else emptyList(),
                        isDiscovering = selectedKind == kind && isDiscovering,
                        isValidating = selectedKind == kind && isValidating,
                        status = if (selectedKind == kind) status else null,
                        statusOk = statusOk,
                        statusProviderMessage = if (selectedKind == kind) statusProviderMessage else null,
                        keyConnectionStatuses = if (selectedKind == kind) keyConnectionStatuses else emptyMap(),
                        savedKeys = if (selectedKind == kind) savedKeys else emptyList(),
                        newKeyName = if (selectedKind == kind) newKeyName else "",
                        newApiKey = if (selectedKind == kind) newApiKey else "",
                        newKeyVisible = newKeyVisible,
                        onToggleExpand = {
                            if (isExpanded) {
                                expandedEntryId = null
                            } else {
                                selectProviderForEditing(kind)
                                expandedEntryId = kind.name
                            }
                        },
                        onSelectEngine = { targetEngine = it },
                        onInstallEngine = onInstallAgent,
                        onOpenRouterProviderOrder = {},
                        onOpenRouterAllowFallbacks = {},
                        onNewKeyName = { newKeyName = it },
                        onNewApiKey = { newApiKey = it },
                        onToggleNewKey = { newKeyVisible = !newKeyVisible },
                        onAddKey = {
                            savedKeys = onAddApiKey(kind, newKeyName, newApiKey.trim())
                            newKeyName = ""
                            newApiKey = ""
                            apiKey = getSavedApiKey(kind)
                            status = context.getString(R.string.st_api_key_added_for, context.getString(kind.titleRes()))
                            statusOk = true
                        },
                        onActivateKey = { keyId ->
                            savedKeys = onActivateApiKey(kind, keyId)
                            apiKey = getSavedApiKey(kind)
                            status = context.getString(R.string.st_active_key_changed_for, context.getString(kind.titleRes()))
                            statusOk = true
                        },
                        onRemoveKey = { keyId ->
                            savedKeys = onRemoveApiKey(kind, keyId)
                            apiKey = getSavedApiKey(kind)
                            keyConnectionStatuses = keyConnectionStatuses - keyId
                            status = context.getString(R.string.st_api_key_removed_from, context.getString(kind.titleRes()))
                            statusOk = true
                        },
                        onOpenModelSheet = { showModels = true },
                        onDiscover = ::discoverModels,
                        onActivate = ::validateAndActivateCurrentProvider,
                        onTestActive = onPing,
                    )
                }

                // ── Category 3: Multi-Model Gateways ──
                item(key = "cat-gateways") {
                    ProviderCategoryHeader(
                        title = stringResource(R.string.providers_cat_gateways),
                        icon = Icons.Default.Dns,
                    )
                }

                val gatewayProviders = listOf(
                    ProviderKind.LLM_ROUTER,
                    ProviderKind.OPENCODE_GO,
                )
                items(gatewayProviders, key = { "entry-${it.name}" }) { kind ->
                    val isExpanded = expandedEntryId == kind.name
                    val isActive = state.agentKind != AgentKind.ANTIGRAVITY && state.provider.kind == kind
                    RecommendedApiProviderCard(
                        kind = kind,
                        badgeLabel = stringResource(R.string.providers_badge_gateway),
                        state = state,
                        isActive = isActive,
                        isExpanded = isExpanded,
                        hasSavedKey = getSavedApiKeys(kind).isNotEmpty(),
                        targetEngine = if (selectedKind == kind) targetEngine else defaultEngineFor(kind),
                        baseUrl = if (selectedKind == kind) baseUrl else kind.defaultBaseUrl,
                        model = if (selectedKind == kind) model else kind.defaultModel,
                        openRouterProviderOrder = if (selectedKind == kind) openRouterProviderOrder else "",
                        openRouterAllowFallbacks = if (selectedKind == kind) openRouterAllowFallbacks else true,
                        apiKey = if (selectedKind == kind) apiKey else "",
                        models = if (selectedKind == kind) models else emptyList(),
                        isDiscovering = selectedKind == kind && isDiscovering,
                        isValidating = selectedKind == kind && isValidating,
                        status = if (selectedKind == kind) status else null,
                        statusOk = statusOk,
                        statusProviderMessage = if (selectedKind == kind) statusProviderMessage else null,
                        keyConnectionStatuses = if (selectedKind == kind) keyConnectionStatuses else emptyMap(),
                        savedKeys = if (selectedKind == kind) savedKeys else emptyList(),
                        newKeyName = if (selectedKind == kind) newKeyName else "",
                        newApiKey = if (selectedKind == kind) newApiKey else "",
                        newKeyVisible = newKeyVisible,
                        onToggleExpand = {
                            if (isExpanded) {
                                expandedEntryId = null
                            } else {
                                selectProviderForEditing(kind)
                                expandedEntryId = kind.name
                            }
                        },
                        onSelectEngine = { targetEngine = it },
                        onInstallEngine = onInstallAgent,
                        onOpenRouterProviderOrder = {
                            openRouterProviderOrder = it
                            status = null
                            statusProviderMessage = null
                            keyConnectionStatuses = emptyMap()
                        },
                        onOpenRouterAllowFallbacks = {
                            openRouterAllowFallbacks = it
                            status = null
                            statusProviderMessage = null
                            keyConnectionStatuses = emptyMap()
                        },
                        onNewKeyName = { newKeyName = it },
                        onNewApiKey = { newApiKey = it },
                        onToggleNewKey = { newKeyVisible = !newKeyVisible },
                        onAddKey = {
                            savedKeys = onAddApiKey(kind, newKeyName, newApiKey.trim())
                            newKeyName = ""
                            newApiKey = ""
                            apiKey = getSavedApiKey(kind)
                            status = context.getString(R.string.st_api_key_added_for, context.getString(kind.titleRes()))
                            statusOk = true
                        },
                        onActivateKey = { keyId ->
                            savedKeys = onActivateApiKey(kind, keyId)
                            apiKey = getSavedApiKey(kind)
                            status = context.getString(R.string.st_active_key_changed_for, context.getString(kind.titleRes()))
                            statusOk = true
                        },
                        onRemoveKey = { keyId ->
                            savedKeys = onRemoveApiKey(kind, keyId)
                            apiKey = getSavedApiKey(kind)
                            keyConnectionStatuses = keyConnectionStatuses - keyId
                            status = context.getString(R.string.st_api_key_removed_from, context.getString(kind.titleRes()))
                            statusOk = true
                        },
                        onOpenModelSheet = { showModels = true },
                        onDiscover = ::discoverModels,
                        onActivate = ::validateAndActivateCurrentProvider,
                        onTestActive = onPing,
                    )
                }
            } else if (activeHubTab == ProvidersHubTab.AIPASS) {
                // ── Tab 3: Native AiPASS Composite Provider ──
                item(key = "aipass-settings") {
                    AiPassProviderSettingsCard(
                        state = state,
                        isActive = state.agentKind == AgentKind.AIPASS,
                        initialConfig = state.aiPassConfig,
                        hasSavedAiPassSecret = state.hasSavedAiPassSecret,
                        hasSavedExecutorKey = { kind -> getSavedApiKeys(kind).isNotEmpty() },
                        onSaveConfig = onSaveAiPassConfig,
                        onActivateAiPass = onActivateAiPass,
                        onTestConnection = onTestAiPassConnection,
                        onDiscoverModels = onDiscoverAiPassModels,
                        onOpenAiPassWeb = onOpenAiPassWeb,
                    )
                }
            } else {
                // ── Tab 2: Custom Endpoint Hub ──
                item(key = "custom-hub") {
                    val isActive = !isAntigravity && state.provider.kind == ProviderKind.CUSTOM
                    CustomProviderHubCard(
                        state = state,
                        isActive = isActive,
                        targetEngine = targetEngine,
                        baseUrl = baseUrl,
                        model = model,
                        dshApi = dshApi,
                        customHeaders = customHeaders,
                        apiKey = apiKey,
                        models = models,
                        isDiscovering = isDiscovering,
                        isValidating = isValidating,
                        status = status,
                        statusOk = statusOk,
                        statusProviderMessage = statusProviderMessage,
                        keyConnectionStatuses = keyConnectionStatuses,
                        savedKeys = savedKeys,
                        newKeyName = newKeyName,
                        newApiKey = newApiKey,
                        newKeyVisible = newKeyVisible,
                        onSelectEngine = { engine ->
                            targetEngine = engine
                            status = null
                            statusProviderMessage = null
                        },
                        onInstallEngine = onInstallAgent,
                        onApplyPreset = { presetUrl, presetApi, presetEngine ->
                            targetEngine = presetEngine
                            if (presetUrl.isNotEmpty()) baseUrl = presetUrl
                            dshApi = presetApi
                            models = emptyList()
                            status = null
                            statusProviderMessage = null
                            keyConnectionStatuses = emptyMap()
                        },
                        onBaseUrl = {
                            baseUrl = it
                            customHeaders = ""
                            if (targetEngine == AgentKind.DEEPSEEK_HARNESS) {
                                dshApi = inferredDshApiForUrl(it)
                            }
                            models = emptyList()
                            status = null
                            statusProviderMessage = null
                            keyConnectionStatuses = emptyMap()
                        },
                        onModel = {
                            model = it
                            status = null
                            statusProviderMessage = null
                            keyConnectionStatuses = emptyMap()
                        },
                        onDshApi = {
                            dshApi = it
                            status = null
                            statusProviderMessage = null
                            keyConnectionStatuses = emptyMap()
                        },
                        onCustomHeaders = {
                            customHeaders = it
                            models = emptyList()
                            status = null
                            statusProviderMessage = null
                            keyConnectionStatuses = emptyMap()
                        },
                        onNewKeyName = { newKeyName = it },
                        onNewApiKey = { newApiKey = it },
                        onToggleNewKey = { newKeyVisible = !newKeyVisible },
                        onAddKey = {
                            savedKeys = onAddApiKey(ProviderKind.CUSTOM, newKeyName, newApiKey.trim())
                            newKeyName = ""
                            newApiKey = ""
                            apiKey = getSavedApiKey(ProviderKind.CUSTOM)
                            status = context.getString(R.string.st_api_key_added_for, context.getString(ProviderKind.CUSTOM.titleRes()))
                            statusOk = true
                        },
                        onActivateKey = { keyId ->
                            savedKeys = onActivateApiKey(ProviderKind.CUSTOM, keyId)
                            apiKey = getSavedApiKey(ProviderKind.CUSTOM)
                            status = context.getString(R.string.st_active_key_changed_for, context.getString(ProviderKind.CUSTOM.titleRes()))
                            statusOk = true
                        },
                        onRemoveKey = { keyId ->
                            savedKeys = onRemoveApiKey(ProviderKind.CUSTOM, keyId)
                            apiKey = getSavedApiKey(ProviderKind.CUSTOM)
                            keyConnectionStatuses = keyConnectionStatuses - keyId
                            status = context.getString(R.string.st_api_key_removed_from, context.getString(ProviderKind.CUSTOM.titleRes()))
                            statusOk = true
                        },
                        onOpenModelSheet = { showModels = true },
                        onDiscover = ::discoverModels,
                        onActivate = ::validateAndActivateCurrentProvider,
                    )
                }
            }

            item(key = "mcp-servers") {
                OutlinedButton(onClick = onOpenMcpServers, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Link, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.mcp_title))
                }
            }

            // ── 3. Runtime Updates Card ──
            item {
                AgentUpdateBlock(
                    state = state,
                    onCheck = onCheckAgentUpdates,
                    onUpdate = onUpdateAgent,
                )
            }

            // ── 4. Subtle Footer ──
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp, bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(R.string.agent_security_footer),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        textAlign = TextAlign.Center,
                        lineHeight = 16.sp,
                    )
                }
            }
        }
    }
}

/**
 * Modern Antigravity Configuration Bento Card.
 */
@Composable
private fun AgentAntigravityCard(
    state: AppUiState,
    code: String,
    onCode: (String) -> Unit,
    onStartLogin: () -> Unit,
    onSubmitCode: () -> Unit,
    onLogout: () -> Unit,
    onRefreshModels: () -> Unit,
    onOpenModelSheet: () -> Unit,
    onSetEffort: (String) -> Unit,
    onTest: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val auth = state.antigravityAuth

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.st_google_account), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            // Google Account Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(Color(0xFF34A853).copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                        .border(1.dp, Color(0xFF34A853).copy(alpha = 0.3f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("G", color = Color(0xFF34A853), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    val email = auth.accountEmail
                    Text(
                        email ?: if (auth.status == AntigravityAuthStatus.SIGNED_IN) stringResource(R.string.st_connected) else stringResource(R.string.st_not_signed_in),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (auth.status == AntigravityAuthStatus.SIGNED_IN) stringResource(R.string.st_connected_with_google) else stringResource(R.string.st_required_for_antigravity),
                        fontSize = 11.sp,
                        color = if (auth.status == AntigravityAuthStatus.SIGNED_IN) Color(0xFF2E9D72) else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (auth.status == AntigravityAuthStatus.SIGNED_IN) {
                    Text(
                        stringResource(R.string.st_disconnect),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clickable { onLogout() }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }

            // Authentication actions if not signed in
            when (auth.status) {
                AntigravityAuthStatus.STARTING, AntigravityAuthStatus.COMPLETING -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                AntigravityAuthStatus.AWAITING_CODE -> {
                    auth.authorizationUrl?.let { url ->
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(url)) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(stringResource(R.string.st_copy_google_signin_url))
                        }
                    }
                    OutlinedTextField(
                        value = code,
                        onValueChange = onCode,
                        label = { Text(stringResource(R.string.st_one_time_auth_code)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    )
                    Button(
                        onClick = onSubmitCode,
                        enabled = code.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(stringResource(R.string.st_complete_signin))
                    }
                }
                AntigravityAuthStatus.SIGNED_OUT, AntigravityAuthStatus.ERROR -> {
                    Button(
                        onClick = onStartLogin,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(if (auth.status == AntigravityAuthStatus.ERROR) stringResource(R.string.st_reconnect_google) else stringResource(R.string.agent_google_signin))
                    }
                }
                AntigravityAuthStatus.SIGNED_IN -> {}
            }

            if (auth.status == AntigravityAuthStatus.SIGNED_IN) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                // Active Intelligence Model Tile
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.st_active_intelligence_model),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clickable(enabled = !state.antigravityModelsLoading) { onRefreshModels() }
                                .padding(start = 6.dp, top = 2.dp, bottom = 2.dp),
                        ) {
                            if (state.antigravityModelsLoading) {
                                CircularProgressIndicator(Modifier.size(11.dp), strokeWidth = 1.4.dp)
                                Spacer(Modifier.width(4.dp))
                            }
                            Text(
                                stringResource(R.string.st_sync),
                                fontSize = 11.sp,
                                color = OrqenEmerald,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenModelSheet() },
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .background(OrqenEmerald.copy(alpha = 0.12f), RoundedCornerShape(9.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = OrqenEmerald,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                val currentModel = state.antigravityModel.ifBlank { stringResource(R.string.st_select_model_placeholder) }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        formatAntigravityModelName(currentModel),
                                        modifier = Modifier.weight(1f),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    currentModel,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.st_choose_model),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                // Reasoning Depth (Effort) Segmented Capsule
                Column(modifier = Modifier.fillMaxWidth()) {
                    val effortCaption = when (state.antigravityEffort) {
                        "low" -> stringResource(R.string.st_effort_low_caption)
                        "medium" -> stringResource(R.string.st_effort_medium_caption)
                        "high" -> stringResource(R.string.st_effort_high_caption)
                        "xhigh" -> stringResource(R.string.st_effort_extra_high)
                        else -> stringResource(R.string.st_effort_medium_caption)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.st_reasoning_depth),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            effortCaption,
                            fontSize = 11.sp,
                            color = OrqenEmerald,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            val extraHigh = antigravityModelWithEffort(state.antigravityModel, "xhigh")
                            val efforts = if (extraHigh != null && extraHigh in state.antigravityModels) {
                                listOf("low", "medium", "high", "xhigh")
                            } else {
                                listOf("low", "medium", "high")
                            }
                            efforts.forEach { effort ->
                                val isSelected = state.antigravityEffort == effort
                                Surface(
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (isSelected) OrqenEmerald else Color.Transparent,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { onSetEffort(effort) },
                                ) {
                                    Box(
                                        modifier = Modifier.padding(vertical = 7.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            when (effort) {
                                                "low" -> stringResource(R.string.st_effort_low)
                                                "medium" -> stringResource(R.string.st_effort_medium)
                                                "high" -> stringResource(R.string.st_effort_high)
                                                "xhigh" -> stringResource(R.string.st_effort_extra_high)
                                                else -> effort
                                            },
                                            fontSize = 12.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) Color(0xFF241107) else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (auth.status == AntigravityAuthStatus.SIGNED_IN) {
                OutlinedButton(
                    onClick = onTest,
                    enabled = state.apiPingStatus != ApiPingStatus.PINGING,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(13.dp),
                    border = BorderStroke(1.dp, OrqenEmerald.copy(alpha = 0.7f)),
                ) {
                    if (state.apiPingStatus == ApiPingStatus.PINGING) {
                        CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 1.8.dp, color = OrqenEmerald)
                        Spacer(Modifier.width(8.dp))
                    } else {
                        Icon(Icons.Default.Refresh, null, Modifier.size(16.dp), tint = OrqenEmerald)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        if (state.apiPingStatus == ApiPingStatus.PINGING) stringResource(R.string.st_testing_connection) else stringResource(R.string.agent_test_connection),
                        color = OrqenEmerald,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                state.apiPingMessage?.takeIf { state.apiPingStatus != ApiPingStatus.IDLE }?.let { message ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (state.apiPingStatus == ApiPingStatus.FAILED) Icons.Default.Warning else Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = if (state.apiPingStatus == ApiPingStatus.FAILED) MaterialTheme.colorScheme.error else Color(0xFF2E9D72),
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            message,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            color = if (state.apiPingStatus == ApiPingStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            Text(
                stringResource(R.string.agent_approval_footer),
                fontSize = 10.sp,
                lineHeight = 14.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun CustomProviderHeadersField(value: String, onValueChange: (String) -> Unit) {
    val invalid = remember(value) { com.orqen.harness.model.parseCustomProviderHeaders(value) == null }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(stringResource(R.string.provider_custom_headers)) },
        supportingText = {
            Text(stringResource(if (invalid) R.string.provider_custom_headers_invalid else R.string.provider_custom_headers_help))
        },
        isError = invalid,
        minLines = 2,
        maxLines = 4,
        visualTransformation = VisualTransformation { text ->
            val masked = text.text.split('\n').joinToString("\n") { line ->
                val separator = line.indexOf(':')
                if (separator < 0) line else line.take(separator + 1) + "•".repeat(line.length - separator - 1)
            }
            TransformedText(AnnotatedString(masked), OffsetMapping.Identity)
        },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
    )
}

@Composable
private fun ActiveAiSummaryCard(
    state: AppUiState,
    dot: Color,
    label: String,
    pillBg: Color,
    isTesting: Boolean,
    onTest: () -> Unit,
) {
    val isAntigravity = state.agentKind == AgentKind.ANTIGRAVITY
    val isAiPass = state.agentKind == AgentKind.AIPASS
    val activeProviderTitle = when {
        isAntigravity -> "Antigravity"
        isAiPass -> stringResource(R.string.aipass_active_route, state.aiPassConfig.executorDisplayLabel)
        else -> state.provider.kind.localizedTitle()
    }
    val activeModelTitle = when {
        isAntigravity -> formatAntigravityModelName(state.antigravityModel)
        isAiPass -> state.aiPassConfig.executorModel.ifBlank { state.aiPassConfig.executorDisplayLabel }
        else -> state.provider.model.ifBlank { stringResource(R.string.agent_select_model) }
    }
    val engineTitle = state.agentKind.localizedTitle()

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = OrqenEmerald.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, OrqenEmerald.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(OrqenEmerald, CircleShape),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    stringResource(R.string.providers_active_label),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = OrqenEmerald,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                ) {
                    Text(
                        stringResource(R.string.providers_via_engine, engineTitle),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(OrqenEmerald.copy(alpha = 0.16f), RoundedCornerShape(12.dp))
                        .border(1.dp, OrqenEmerald.copy(alpha = 0.32f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isAntigravity) Icons.Default.AutoAwesome else Icons.Default.SmartToy,
                        contentDescription = null,
                        tint = OrqenEmerald,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        activeProviderTitle,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        activeModelTitle,
                        fontSize = 12.sp,
                        fontFamily = if (isAntigravity) FontFamily.Default else FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = pillBg,
                    border = BorderStroke(1.dp, dot.copy(alpha = 0.35f)),
                    modifier = Modifier.clickable(enabled = !isTesting, onClick = onTest),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.6.dp, color = dot)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = null, tint = dot, modifier = Modifier.size(13.dp))
                        }
                        Spacer(Modifier.width(5.dp))
                        Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = dot)
                    }
                }
            }

            state.apiPingMessage?.takeIf { state.apiPingStatus != ApiPingStatus.IDLE }?.let { message ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (state.apiPingStatus == ApiPingStatus.FAILED) Icons.Default.Warning else Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = if (state.apiPingStatus == ApiPingStatus.FAILED) MaterialTheme.colorScheme.error else Color(0xFF2E9D72),
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        message,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        color = if (state.apiPingStatus == ApiPingStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProvidersTwoTabBar(
    activeTab: ProvidersHubTab,
    isCustomActive: Boolean,
    isAiPassActive: Boolean = false,
    onSelectTab: (ProvidersHubTab) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val tabs = listOf(
                Triple(ProvidersHubTab.RECOMMENDED, stringResource(R.string.providers_tab_recommended), Icons.Default.AutoAwesome),
                Triple(ProvidersHubTab.CUSTOM, stringResource(R.string.providers_tab_custom), Icons.Default.Tune),
                Triple(ProvidersHubTab.AIPASS, stringResource(R.string.providers_tab_aipass), Icons.Default.Psychology),
            )
            tabs.forEach { (tab, title, icon) ->
                val selected = activeTab == tab
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) OrqenEmerald.copy(alpha = 0.14f) else Color.Transparent,
                    border = if (selected) BorderStroke(1.dp, OrqenEmerald.copy(alpha = 0.45f)) else null,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelectTab(tab) },
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 11.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (selected) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            title,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 12.sp,
                            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if ((tab == ProvidersHubTab.CUSTOM && isCustomActive) || (tab == ProvidersHubTab.AIPASS && isAiPassActive)) {
                            Spacer(Modifier.width(4.dp))
                            Box(Modifier.size(6.dp).background(OrqenEmerald, CircleShape))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderCategoryHeader(
    title: String,
    icon: ImageVector,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 0.dp, start = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = OrqenEmerald,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            title,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            letterSpacing = 0.3.sp,
        )
    }
}

@Composable
private fun ProviderStatusPill(
    text: String,
    accent: Color,
    filled: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (filled) accent else accent.copy(alpha = 0.12f),
        border = if (filled) null else BorderStroke(1.dp, accent.copy(alpha = 0.28f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (filled) {
                Icon(Icons.Default.Check, contentDescription = null, tint = Color(0xFF062016), modifier = Modifier.size(11.dp))
                Spacer(Modifier.width(3.dp))
            }
            Text(
                text,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = if (filled) Color(0xFF062016) else accent,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AgentInstallInlineBlock(
    agent: AgentKind,
    state: AppUiState,
    onInstall: () -> Unit,
) {
    val agentTitle = agent.localizedTitle()
    if (state.agentInstalling == agent) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.6.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        state.agentMessage?.let { localizeAgentInstallMessage(it) }
                            ?: stringResource(R.string.agent_installing_binary),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { state.agentProgress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                val downloaded = state.agentDownloadedBytes
                val total = state.agentTotalBytes
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        if (downloaded != null || total != null) {
                            buildString {
                                append(formatAgentBytes(downloaded ?: 0L))
                                total?.let { append(" / ${formatAgentBytes(it)}") }
                            }
                        } else {
                            stringResource(R.string.st_processing_files)
                        },
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        buildString {
                            append("${(state.agentProgress * 100).toInt()}%")
                            state.agentBytesPerSecond?.takeIf { it > 0L }?.let {
                                append(" · ${formatAgentBytes(it)}/s")
                            }
                        },
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    } else {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.providers_engine_install_needed, agentTitle),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    stringResource(R.string.agent_install_description, agent.downloadNote),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = onInstall,
                    enabled = state.agentInstalling == null,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(stringResource(R.string.agent_install_action, agentTitle), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun CodingEngineSelectorBlock(
    selectedEngine: AgentKind,
    allowedEngines: List<AgentKind>,
    state: AppUiState,
    onSelectEngine: (AgentKind) -> Unit,
    onInstallEngine: (AgentKind) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.providers_engine_label),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            allowedEngines.forEach { engine ->
                val isSelected = selectedEngine == engine
                val isInstalled = state.installedAgentVersions.containsKey(engine)
                Surface(
                    shape = RoundedCornerShape(11.dp),
                    color = if (isSelected) OrqenEmerald.copy(alpha = 0.13f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
                    border = BorderStroke(
                        1.dp,
                        if (isSelected) OrqenEmerald.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelectEngine(engine) },
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                engine.localizedTitle(),
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isSelected) {
                                Icon(Icons.Default.Check, null, tint = OrqenEmerald, modifier = Modifier.size(14.dp))
                            }
                        }
                        if (!isInstalled) {
                            Text(
                                stringResource(R.string.providers_engine_not_installed),
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
        if (!state.installedAgentVersions.containsKey(selectedEngine)) {
            AgentInstallInlineBlock(
                agent = selectedEngine,
                state = state,
                onInstall = { onInstallEngine(selectedEngine) },
            )
        }
    }
}

@Composable
private fun RecommendedAntigravityCard(
    state: AppUiState,
    isActive: Boolean,
    isExpanded: Boolean,
    code: String,
    onToggleExpand: () -> Unit,
    onActivate: () -> Unit,
    onInstall: () -> Unit,
    onCode: (String) -> Unit,
    onStartLogin: () -> Unit,
    onSubmitCode: () -> Unit,
    onLogout: () -> Unit,
    onRefreshModels: () -> Unit,
    onOpenModelSheet: () -> Unit,
    onSetEffort: (String) -> Unit,
    onTest: () -> Unit,
) {
    val isInstalled = state.installedAgentVersions.containsKey(AgentKind.ANTIGRAVITY)
    val signedIn = state.antigravityAuth.status == AntigravityAuthStatus.SIGNED_IN

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (isActive) 1.4.dp else 1.dp,
            color = if (isActive) OrqenEmerald.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(Color(0xFF34A853).copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                        .border(1.dp, Color(0xFF34A853).copy(alpha = 0.3f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("G", color = Color(0xFF34A853), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Antigravity", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        ProviderStatusPill(
                            text = stringResource(R.string.providers_badge_google),
                            accent = Color(0xFF34A853),
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        when {
                            !isInstalled -> stringResource(R.string.providers_engine_not_installed)
                            signedIn -> state.antigravityAuth.accountEmail ?: stringResource(R.string.providers_signed_in_short)
                            else -> stringResource(R.string.providers_not_signed_in_short)
                        },
                        fontSize = 11.sp,
                        color = if (signedIn) Color(0xFF2E9D72) else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (isActive) {
                    ProviderStatusPill(
                        text = stringResource(R.string.providers_active_badge),
                        accent = OrqenEmerald,
                        filled = true,
                    )
                } else {
                    Icon(
                        if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            AnimatedVisibility(isExpanded) {
                Column(
                    modifier = Modifier.padding(top = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    if (!isInstalled) {
                        AgentInstallInlineBlock(
                            agent = AgentKind.ANTIGRAVITY,
                            state = state,
                            onInstall = onInstall,
                        )
                    } else {
                        if (!isActive) {
                            Button(
                                onClick = onActivate,
                                enabled = state.agentInstalling == null,
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(Icons.Default.Check, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(7.dp))
                                Text(stringResource(R.string.providers_use_this_ai), fontWeight = FontWeight.Bold)
                            }
                        }
                        AgentAntigravityCard(
                            state = state,
                            code = code,
                            onCode = onCode,
                            onStartLogin = onStartLogin,
                            onSubmitCode = onSubmitCode,
                            onLogout = onLogout,
                            onRefreshModels = onRefreshModels,
                            onOpenModelSheet = onOpenModelSheet,
                            onSetEffort = onSetEffort,
                            onTest = onTest,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecommendedApiProviderCard(
    kind: ProviderKind,
    badgeLabel: String,
    state: AppUiState,
    isActive: Boolean,
    isExpanded: Boolean,
    hasSavedKey: Boolean,
    targetEngine: AgentKind,
    baseUrl: String,
    model: String,
    openRouterProviderOrder: String,
    openRouterAllowFallbacks: Boolean,
    apiKey: String,
    models: List<DiscoveredModel>,
    isDiscovering: Boolean,
    isValidating: Boolean,
    status: String?,
    statusOk: Boolean,
    statusProviderMessage: String?,
    keyConnectionStatuses: Map<String, KeyConnectionStatus>,
    savedKeys: List<ApiKeyInfo>,
    newKeyName: String,
    newApiKey: String,
    newKeyVisible: Boolean,
    onToggleExpand: () -> Unit,
    onSelectEngine: (AgentKind) -> Unit,
    onInstallEngine: (AgentKind) -> Unit,
    onOpenRouterProviderOrder: (String) -> Unit,
    onOpenRouterAllowFallbacks: (Boolean) -> Unit,
    onNewKeyName: (String) -> Unit,
    onNewApiKey: (String) -> Unit,
    onToggleNewKey: () -> Unit,
    onAddKey: () -> Unit,
    onActivateKey: (String) -> Unit,
    onRemoveKey: (String) -> Unit,
    onOpenModelSheet: () -> Unit,
    onDiscover: () -> Unit,
    onActivate: () -> Unit,
    onTestActive: () -> Unit,
) {
    val allowedEngines = remember(kind) {
        if (kind == ProviderKind.CLAUDE) listOf(AgentKind.CLAUDE_CODE)
        else listOf(AgentKind.CLAUDE_CODE, AgentKind.DEEPSEEK_HARNESS)
    }
    val engineInstalled = state.installedAgentVersions.containsKey(targetEngine)
    val effectiveKeyPresent = apiKey.isNotBlank() || newApiKey.isNotBlank()

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (isActive) 1.4.dp else 1.dp,
            color = if (isActive) OrqenEmerald.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(
                            if (isActive) OrqenEmerald.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            RoundedCornerShape(12.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when (kind) {
                            ProviderKind.CLAUDE -> Icons.Default.AutoAwesome
                            ProviderKind.LLM_ROUTER, ProviderKind.OPENCODE_GO -> Icons.Default.Dns
                            else -> Icons.Default.Cloud
                        },
                        contentDescription = null,
                        tint = if (isActive) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(kind.titleRes()),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        ProviderStatusPill(
                            text = badgeLabel,
                            accent = if (isActive) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        buildString {
                            append(stringResource(kind.subtitleRes()))
                            append(" · ")
                            append(
                                if (hasSavedKey) stringResource(R.string.providers_key_saved_short)
                                else stringResource(R.string.providers_no_key_short),
                            )
                        },
                        fontSize = 11.sp,
                        color = if (hasSavedKey) Color(0xFF2E9D72) else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (isActive) {
                    ProviderStatusPill(
                        text = stringResource(R.string.providers_active_badge),
                        accent = OrqenEmerald,
                        filled = true,
                    )
                } else {
                    Icon(
                        if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            AnimatedVisibility(isExpanded) {
                Column(
                    modifier = Modifier.padding(top = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                    // 1. Coding Engine selector
                    CodingEngineSelectorBlock(
                        selectedEngine = targetEngine,
                        allowedEngines = allowedEngines,
                        state = state,
                        onSelectEngine = onSelectEngine,
                        onInstallEngine = onInstallEngine,
                    )

                    if (kind == ProviderKind.CLAUDE) {
                        Text(
                            stringResource(R.string.st_claude_setup_token_hint),
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        // Endpoint display (read-only info for recommended providers)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.providers_endpoint_label),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                baseUrl.ifBlank { kind.defaultBaseUrl },
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.End,
                            )
                        }

                        // Model picker tile
                        ModelPickerTile(
                            model = model,
                            modelsCount = models.size,
                            isDiscovering = isDiscovering,
                            onOpenModelSheet = onOpenModelSheet,
                            onDiscover = onDiscover,
                        )

                        // OpenRouter specific routing controls
                        if (kind == ProviderKind.LLM_ROUTER) {
                            OutlinedTextField(
                                value = openRouterProviderOrder,
                                onValueChange = onOpenRouterProviderOrder,
                                label = { Text(stringResource(R.string.st_provider_order)) },
                                placeholder = { Text("exacto, together") },
                                supportingText = { Text(stringResource(R.string.st_provider_order_help)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(R.string.st_allow_provider_fallbacks), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                    Text(
                                        stringResource(R.string.st_allow_provider_fallbacks_help),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = openRouterAllowFallbacks,
                                    onCheckedChange = onOpenRouterAllowFallbacks,
                                    enabled = openRouterProviderOrder.isNotBlank(),
                                )
                            }
                        }
                    }

                    // 2. Inline API Key / Token section
                    ProviderKeysInlineSection(
                        kind = kind,
                        savedKeys = savedKeys,
                        keyConnectionStatuses = keyConnectionStatuses,
                        newKeyName = newKeyName,
                        newApiKey = newApiKey,
                        newKeyVisible = newKeyVisible,
                        optionalHint = null,
                        onNewKeyName = onNewKeyName,
                        onNewApiKey = onNewApiKey,
                        onToggleNewKey = onToggleNewKey,
                        onAddKey = onAddKey,
                        onActivateKey = onActivateKey,
                        onRemoveKey = onRemoveKey,
                    )

                    // Status message
                    StatusFeedbackBlock(status, statusOk, statusProviderMessage)

                    // 3. Primary Activate / Test button
                    Button(
                        onClick = onActivate,
                        enabled = engineInstalled && effectiveKeyPresent && !isDiscovering && !isValidating &&
                            (kind == ProviderKind.CLAUDE || (baseUrl.isNotBlank() && model.isNotBlank())),
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(13.dp),
                    ) {
                        if (isValidating) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            Spacer(Modifier.width(8.dp))
                        } else {
                            Icon(Icons.Default.Check, null, Modifier.size(17.dp))
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            when {
                                isValidating && kind == ProviderKind.CLAUDE -> stringResource(R.string.st_saving_token)
                                isValidating -> stringResource(R.string.st_testing_connection)
                                kind == ProviderKind.CLAUDE -> stringResource(R.string.providers_save_and_activate)
                                else -> stringResource(R.string.providers_test_and_activate)
                            },
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    if (kind == ProviderKind.CLAUDE && isActive && savedKeys.isNotEmpty()) {
                        OutlinedButton(
                            onClick = onTestActive,
                            enabled = state.apiPingStatus != ApiPingStatus.PINGING && !isValidating,
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, OrqenEmerald.copy(alpha = 0.6f)),
                        ) {
                            if (state.apiPingStatus == ApiPingStatus.PINGING) {
                                CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 1.8.dp, color = OrqenEmerald)
                            } else {
                                Icon(Icons.Default.Refresh, null, Modifier.size(16.dp), tint = OrqenEmerald)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                stringResource(if (state.apiPingStatus == ApiPingStatus.PINGING) R.string.st_testing_connection else R.string.agent_test_connection),
                                color = OrqenEmerald,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomProviderHubCard(
    state: AppUiState,
    isActive: Boolean,
    targetEngine: AgentKind,
    baseUrl: String,
    model: String,
    dshApi: String,
    customHeaders: String,
    apiKey: String,
    models: List<DiscoveredModel>,
    isDiscovering: Boolean,
    isValidating: Boolean,
    status: String?,
    statusOk: Boolean,
    statusProviderMessage: String?,
    keyConnectionStatuses: Map<String, KeyConnectionStatus>,
    savedKeys: List<ApiKeyInfo>,
    newKeyName: String,
    newApiKey: String,
    newKeyVisible: Boolean,
    onSelectEngine: (AgentKind) -> Unit,
    onInstallEngine: (AgentKind) -> Unit,
    onApplyPreset: (url: String, dshApi: String, engine: AgentKind) -> Unit,
    onBaseUrl: (String) -> Unit,
    onModel: (String) -> Unit,
    onDshApi: (String) -> Unit,
    onCustomHeaders: (String) -> Unit,
    onNewKeyName: (String) -> Unit,
    onNewApiKey: (String) -> Unit,
    onToggleNewKey: () -> Unit,
    onAddKey: () -> Unit,
    onActivateKey: (String) -> Unit,
    onRemoveKey: (String) -> Unit,
    onOpenModelSheet: () -> Unit,
    onDiscover: () -> Unit,
    onActivate: () -> Unit,
) {
    val engineInstalled = state.installedAgentVersions.containsKey(targetEngine)

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (isActive) 1.4.dp else 1.dp,
            color = if (isActive) OrqenEmerald.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(OrqenEmerald.copy(alpha = 0.14f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = OrqenEmerald, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.providers_custom_hero_title), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(
                        stringResource(R.string.providers_custom_hero_desc),
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isActive) {
                    Spacer(Modifier.width(8.dp))
                    ProviderStatusPill(
                        text = stringResource(R.string.providers_active_badge),
                        accent = OrqenEmerald,
                        filled = true,
                    )
                }
            }

            // Quick presets row
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.providers_custom_presets),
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
                    CustomPresetChip(stringResource(R.string.providers_preset_openai)) {
                        onApplyPreset("https://api.openai.com/v1", "openai-completions", AgentKind.DEEPSEEK_HARNESS)
                    }
                    CustomPresetChip(stringResource(R.string.providers_preset_anthropic)) {
                        onApplyPreset("", "anthropic-messages", AgentKind.CLAUDE_CODE)
                    }
                    CustomPresetChip(stringResource(R.string.providers_preset_ollama)) {
                        onApplyPreset("http://127.0.0.1:11434/v1", "openai-completions", AgentKind.DEEPSEEK_HARNESS)
                    }
                    CustomPresetChip(stringResource(R.string.providers_preset_lmstudio)) {
                        onApplyPreset("http://127.0.0.1:1234/v1", "openai-completions", AgentKind.DEEPSEEK_HARNESS)
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            // Coding Engine Selector
            CodingEngineSelectorBlock(
                selectedEngine = targetEngine,
                allowedEngines = listOf(AgentKind.DEEPSEEK_HARNESS, AgentKind.CLAUDE_CODE),
                state = state,
                onSelectEngine = onSelectEngine,
                onInstallEngine = onInstallEngine,
            )

            Text(
                stringResource(
                    if (targetEngine == AgentKind.DEEPSEEK_HARNESS) R.string.providers_dsh_protocol_note
                    else R.string.providers_claude_anthropic_note,
                ),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Protocol picker for DeepSeek Harness
            if (targetEngine == AgentKind.DEEPSEEK_HARNESS) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.provider_gateway_protocol),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val protocols = listOf(
                        "openai-completions" to stringResource(R.string.providers_protocol_openai_chat),
                        "openai-responses" to stringResource(R.string.providers_protocol_openai_responses),
                        "anthropic-messages" to stringResource(R.string.providers_protocol_anthropic),
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
                    ) {
                        Column {
                            protocols.forEachIndexed { idx, (value, labelText) ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable { onDshApi(value) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(labelText, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                                        Text(value, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    AgentSelectionDot(dshApi == value)
                                }
                                if (idx != protocols.lastIndex) {
                                    HorizontalDivider(Modifier.padding(start = 12.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            // Endpoint Base URL
            OutlinedTextField(
                value = baseUrl,
                onValueChange = onBaseUrl,
                label = { Text(stringResource(R.string.provider_base_url)) },
                placeholder = { Text("https://api.example.com/v1") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )

            // Model ID field + Discover
            ModelPickerTile(
                model = model,
                modelsCount = models.size,
                isDiscovering = isDiscovering,
                onOpenModelSheet = onOpenModelSheet,
                onDiscover = onDiscover,
            )

            OutlinedTextField(
                value = model,
                onValueChange = onModel,
                label = { Text(stringResource(R.string.agent_ai_model)) },
                placeholder = { Text(stringResource(R.string.agent_select_model)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )

            // Custom HTTP Headers (Claude Code)
            if (targetEngine == AgentKind.CLAUDE_CODE) {
                CustomProviderHeadersField(customHeaders, onCustomHeaders)
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            // API Keys (optional for local servers)
            ProviderKeysInlineSection(
                kind = ProviderKind.CUSTOM,
                savedKeys = savedKeys,
                keyConnectionStatuses = keyConnectionStatuses,
                newKeyName = newKeyName,
                newApiKey = newApiKey,
                newKeyVisible = newKeyVisible,
                optionalHint = stringResource(R.string.providers_custom_key_optional),
                onNewKeyName = onNewKeyName,
                onNewApiKey = onNewApiKey,
                onToggleNewKey = onToggleNewKey,
                onAddKey = onAddKey,
                onActivateKey = onActivateKey,
                onRemoveKey = onRemoveKey,
            )

            StatusFeedbackBlock(status, statusOk, statusProviderMessage)

            // Primary Test & Activate Button
            Button(
                onClick = onActivate,
                enabled = engineInstalled && !isDiscovering && !isValidating && baseUrl.isNotBlank() && model.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(13.dp),
            ) {
                if (isValidating) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(8.dp))
                } else {
                    Icon(Icons.Default.Check, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    if (isValidating) stringResource(R.string.st_testing_connection)
                    else stringResource(R.string.providers_test_and_activate),
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun CustomPresetChip(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun ModelPickerTile(
    model: String,
    modelsCount: Int,
    isDiscovering: Boolean,
    onOpenModelSheet: () -> Unit,
    onDiscover: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.agent_ai_model),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (isDiscovering) stringResource(R.string.agent_discovering)
                else if (modelsCount == 0) stringResource(R.string.agent_discover_models)
                else stringResource(R.string.agent_models_count, modelsCount),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = OrqenEmerald,
                modifier = Modifier
                    .clickable(enabled = !isDiscovering, onClick = onDiscover)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenModelSheet),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = OrqenEmerald, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    model.ifBlank { stringResource(R.string.agent_select_model) },
                    fontSize = 13.sp,
                    fontFamily = if (model.isBlank()) FontFamily.Default else FontFamily.Monospace,
                    fontWeight = if (model.isBlank()) FontWeight.Normal else FontWeight.Medium,
                    color = if (model.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ProviderKeysInlineSection(
    kind: ProviderKind,
    savedKeys: List<ApiKeyInfo>,
    keyConnectionStatuses: Map<String, KeyConnectionStatus>,
    newKeyName: String,
    newApiKey: String,
    newKeyVisible: Boolean,
    optionalHint: String?,
    onNewKeyName: (String) -> Unit,
    onNewApiKey: (String) -> Unit,
    onToggleNewKey: () -> Unit,
    onAddKey: () -> Unit,
    onActivateKey: (String) -> Unit,
    onRemoveKey: (String) -> Unit,
) {
    val context = LocalContext.current
    var addKeyExpanded by rememberSaveable(kind, savedKeys.isEmpty()) { mutableStateOf(savedKeys.isEmpty()) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Key, contentDescription = null, tint = OrqenEmerald, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(if (kind == ProviderKind.CLAUDE) R.string.agent_subscription_token else R.string.agent_credentials),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (savedKeys.isNotEmpty()) {
                Text(
                    if (addKeyExpanded) stringResource(R.string.action_cancel) else stringResource(R.string.st_add_key_plus),
                    fontSize = 11.sp,
                    color = OrqenEmerald,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { addKeyExpanded = !addKeyExpanded }.padding(4.dp),
                )
            }
        }

        if (optionalHint != null && savedKeys.isEmpty()) {
            Text(
                optionalHint,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        savedKeys.forEach { key ->
            val keyStatus = keyConnectionStatuses[key.id]
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (key.isActive) OrqenEmerald.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                border = BorderStroke(1.dp, if (key.isActive) OrqenEmerald.copy(alpha = 0.35f) else Color.Transparent),
            ) {
                Column {
                    Row(
                        Modifier.fillMaxWidth().clickable { onActivateKey(key.id) }.padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(key.name, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                            Text(
                                if (key.isActive) stringResource(R.string.st_active) else stringResource(R.string.st_tap_to_activate),
                                fontSize = 10.sp,
                                color = if (key.isActive) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        AgentSelectionDot(key.isActive)
                        IconButton(onClick = { onRemoveKey(key.id) }) {
                            Icon(Icons.Default.DeleteSweep, stringResource(R.string.action_remove), Modifier.size(17.dp))
                        }
                    }
                    keyStatus?.let {
                        Row(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (it.successful == null) CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.5.dp)
                            else Icon(
                                if (it.successful) Icons.Default.CheckCircle else Icons.Default.Warning,
                                null,
                                tint = if (it.successful) Color(0xFF2E9D72) else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(7.dp))
                            Column(Modifier.weight(1f)) {
                                Text(it.message, fontSize = 10.sp, lineHeight = 14.sp, color = if (it.successful == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                                it.providerMessage?.let { providerMessage ->
                                    Text(stringResource(R.string.st_provider_message, providerMessage), fontSize = 10.sp, lineHeight = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(addKeyExpanded) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newApiKey,
                    onValueChange = { input ->
                        onNewApiKey(input)
                        if (newKeyName.isBlank() && input.isNotBlank()) {
                            onNewKeyName(context.getString(R.string.st_key_default_name, context.getString(kind.titleRes())))
                        }
                    },
                    label = { Text(if (kind == ProviderKind.CLAUDE) stringResource(R.string.provider_claude_token) else stringResource(R.string.provider_api_key)) },
                    placeholder = { Text(stringResource(R.string.providers_quick_key_placeholder)) },
                    singleLine = true,
                    visualTransformation = if (newKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = onToggleNewKey) {
                            Icon(if (newKeyVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.st_toggle_visibility))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
                if (newApiKey.isNotBlank() || savedKeys.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = newKeyName,
                            onValueChange = onNewKeyName,
                            label = { Text(if (kind == ProviderKind.CLAUDE) stringResource(R.string.st_token_name) else stringResource(R.string.provider_key_name)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        )
                        OutlinedButton(
                            onClick = { onAddKey(); addKeyExpanded = false },
                            enabled = newKeyName.isNotBlank() && newApiKey.isNotBlank(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(stringResource(R.string.save), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusFeedbackBlock(
    status: String?,
    statusOk: Boolean,
    statusProviderMessage: String?,
) {
    if (status == null) return
    Surface(
        shape = RoundedCornerShape(11.dp),
        color = if (statusOk) OrqenEmerald.copy(alpha = 0.08f) else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, if (statusOk) OrqenEmerald.copy(alpha = 0.25f) else MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 11.dp, vertical = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (statusOk) Icons.Default.Info else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (statusOk) OrqenEmerald else MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    status,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = if (statusOk) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
            }
            statusProviderMessage?.let { providerMessage ->
                Text(
                    stringResource(R.string.st_provider_message, providerMessage),
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 21.dp, top = 4.dp),
                )
            }
        }
    }
}

/**
 * Compact Runtime Updates Card.
 */
@Composable
private fun AgentUpdateBlock(
    state: AppUiState,
    onCheck: () -> Unit,
    onUpdate: (AgentKind) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.agent_runtime_updates), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Text(
                    state.agentUpdateMessage ?: stringResource(R.string.agent_updates_current),
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val canCheck = !state.agentUpdatesChecking && state.agentUpdating == null && state.agentInstalling == null
            Row(
                modifier = Modifier
                    .clickable(enabled = canCheck, onClick = onCheck)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.agentUpdatesChecking) {
                    CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.6.dp)
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = null, tint = OrqenEmerald, modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.width(5.dp))
                Text(stringResource(R.string.agent_check_updates), color = OrqenEmerald, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        state.agentUpdates.forEach { (agent, update) ->
                val updating = state.agentUpdating == agent
                val downloaded = state.agentUpdateDownloadedBytes
                val total = state.agentUpdateTotalBytes
                val fraction = if (updating && downloaded != null && total != null && total > 0L) {
                    (downloaded.toFloat() / total).coerceIn(0f, 1f)
                } else state.agentUpdateProgress.coerceIn(0f, 1f)

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = OrqenEmerald.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, OrqenEmerald.copy(alpha = 0.28f)),
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(agent.localizedTitle(), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Text("v${update.installedVersion} → v${update.latestVersion}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(stringResource(R.string.st_update_badge), color = OrqenEmerald, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                        }
                        if (updating) {
                            state.agentUpdateMessage?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            if (state.agentUpdateIndeterminate) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            } else {
                                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (downloaded != null || total != null) {
                                        buildString {
                                            append(formatAgentBytes(downloaded ?: 0L))
                                            total?.let { append(" / ${formatAgentBytes(it)}") }
                                        }
                                    } else {
                                        stringResource(R.string.st_processing_files)
                                    },
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    buildString {
                                        append("${(fraction * 100).toInt()}%")
                                        state.agentUpdateBytesPerSecond?.takeIf { it > 0L }?.let {
                                            append(" · ${formatAgentBytes(it)}/s")
                                        }
                                    },
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            Button(
                                onClick = { onUpdate(agent) },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = state.agentUpdating == null && state.agentInstalling == null,
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text(stringResource(R.string.st_update_agent, agent.localizedTitle()), fontSize = 12.sp)
                            }
                        }
                    }
                }
        }
    }
}

private fun formatAgentBytes(bytes: Long): String = when {
    bytes >= 1_048_576L -> "%.1f MB".format(bytes / 1_048_576.0)
    bytes >= 1_024L -> "%.1f KB".format(bytes / 1_024.0)
    else -> "$bytes B"
}

/**
 * Fixed-size three-dot wave. All three dots are always laid out, only their
 * alpha animates — so surrounding text never shifts while loading.
 */
@Composable
private fun AgentTypingDots(
    color: Color,
    modifier: Modifier = Modifier,
    dotSize: androidx.compose.ui.unit.Dp = 6.dp,
    spacing: androidx.compose.ui.unit.Dp = 4.dp,
) {
    val transition = rememberInfiniteTransition(label = "agent-typing")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(900, easing = LinearEasing), repeatMode = RepeatMode.Restart),
        label = "wave",
    )
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing)) {
        repeat(3) { index ->
            val alpha = 0.25f + 0.75f * ((phase + index / 3f) % 1f)
            Box(Modifier.size(dotSize).background(color.copy(alpha = alpha), CircleShape))
        }
    }
}

@Composable
private fun AgentSelectionDot(selected: Boolean) {
    Box(
        Modifier.size(22.dp).border(if (selected) 2.dp else 1.5.dp, if (selected) OrqenEmerald else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.size(10.dp).background(OrqenEmerald, CircleShape))
    }
}

/** Provides popular default models for providers when discovery hasn't been run or is unavailable. */
private fun defaultModelsForProvider(kind: ProviderKind, context: android.content.Context): List<DiscoveredModel> = when (kind) {
    ProviderKind.DEEPSEEK -> listOf(
        DiscoveredModel("deepseek-v4-flash", "DeepSeek-V4 Flash"),
    )
    ProviderKind.OPENCODE_ZEN -> listOf(
        DiscoveredModel(ProviderKind.OPENCODE_ZEN.defaultModel, context.getString(R.string.md_model_opencode_default)),
    )
    ProviderKind.OPENCODE_GO -> listOf(
        DiscoveredModel("deepseek-v4.1-flash", "DeepSeek V4.1 Flash"),
        DiscoveredModel("kimi-k3.1-pro", "Kimi K3.1 Pro"),
        DiscoveredModel("gpt-6-luna", "GPT-6 Luna"),
        DiscoveredModel("claude-haiku-5-5", "Claude Haiku 5.5"),
    )
    ProviderKind.NVIDIA_NIM -> listOf(
        DiscoveredModel(ProviderKind.NVIDIA_NIM.defaultModel, "Qwen 2.5 Coder 32B"),
    )
    ProviderKind.ANTHROPIC -> listOf(
        DiscoveredModel("claude-3-7-sonnet-20250219", "Claude 3.7 Sonnet (Hybrid)"),
        DiscoveredModel("claude-3-5-sonnet-20241022", "Claude 3.5 Sonnet v2"),
        DiscoveredModel("claude-3-5-haiku-20241022", "Claude 3.5 Haiku"),
    )
    ProviderKind.LLM_ROUTER -> listOf(
        DiscoveredModel("deepseek/deepseek-r1", "DeepSeek R1 (via OpenRouter)"),
        DiscoveredModel("anthropic/claude-3.7-sonnet", "Claude 3.7 Sonnet"),
        DiscoveredModel("openai/gpt-4o", "GPT-4o"),
        DiscoveredModel("meta-llama/llama-3.3-70b-instruct", "Llama 3.3 70B"),
    )
    ProviderKind.KIMI -> listOf(
        DiscoveredModel("kimi-k2.6", "Kimi K2.6"),
        DiscoveredModel("moonshot-v1-8k", "Moonshot v1 8K"),
        DiscoveredModel("moonshot-v1-32k", "Moonshot v1 32K"),
    )
    else -> if (kind.defaultModel.isNotBlank()) listOf(
        DiscoveredModel(kind.defaultModel, context.getString(R.string.md_model_default, context.getString(kind.titleRes()), kind.defaultModel))
    ) else emptyList()
}

