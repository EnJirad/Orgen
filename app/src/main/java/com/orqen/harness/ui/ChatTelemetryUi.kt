package com.orqen.harness.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orqen.harness.R
import com.orqen.harness.intelligence.ApiRequestTelemetry
import com.orqen.harness.intelligence.CacheStatus
import com.orqen.harness.intelligence.OrqenIntelligence
import com.orqen.harness.intelligence.SessionContextTelemetry
import com.orqen.harness.intelligence.TelemetryDisplayConfig
import com.orqen.harness.intelligence.TokenEstimator
import com.orqen.harness.intelligence.TurnTelemetry
import com.orqen.harness.intelligence.UsageDataSource
import com.orqen.harness.intelligence.UsageDisplayMode
import com.orqen.harness.model.ChatMessage
import com.orqen.harness.ui.theme.OrqenEmerald
import java.util.Locale

internal fun formatCompactTokens(tokens: Long): String = when {
    tokens >= 1_000_000L -> String.format(Locale.US, "%.1fM", tokens / 1_000_000.0)
    tokens >= 1_000L -> {
        val k = tokens / 1_000.0
        if (k >= 10.0) "${k.toInt()}K" else String.format(Locale.US, "%.1fK", k)
    }
    else -> tokens.toString()
}

internal fun formatDurationShort(ms: Long): String = when {
    ms <= 0L -> "0s"
    ms < 1_000L -> "${ms}ms"
    ms < 60_000L -> String.format(Locale.US, "%.1fs", ms / 1_000.0)
    else -> "${ms / 60_000L}m ${(ms % 60_000L) / 1_000L}s"
}

internal fun formatUsdShort(usd: Double): String = when {
    usd < 0.001 -> String.format(Locale.US, "$%.4f", usd)
    usd < 1.0 -> String.format(Locale.US, "$%.3f", usd)
    else -> String.format(Locale.US, "$%.2f", usd)
}

@Composable
internal fun usageDataSourceLabel(source: UsageDataSource): String = when (source) {
    UsageDataSource.PROVIDER_REPORTED -> stringResource(R.string.telemetry_source_provider)
    UsageDataSource.GATEWAY_REPORTED -> stringResource(R.string.telemetry_source_gateway)
    UsageDataSource.LOCAL_ESTIMATE -> stringResource(R.string.telemetry_source_estimate)
    UsageDataSource.HYBRID -> stringResource(R.string.telemetry_source_hybrid)
}

/**
 * Isolated host that observes live per-session telemetry so token updates recompose
 * ONLY the slim context indicator bar — never the chat message list.
 */
@Composable
fun SessionContextBarHost(
    sessionKey: String,
    provider: String,
    model: String,
    messages: List<ChatMessage>,
    modifier: Modifier = Modifier,
) {
    val sessions by OrqenIntelligence.telemetry.sessionUpdates.collectAsState()
    LaunchedEffect(sessionKey, messages.size, provider, model) {
        val estimatedTokens = messages.sumOf { TokenEstimator.estimate(it.text).toLong() }
        val turns = messages.mapNotNull { it.turnTelemetry }
        OrqenIntelligence.telemetry.seedFromHistory(
            sessionKey = sessionKey,
            provider = provider,
            model = model,
            messagesTextEstimateTokens = estimatedTokens,
            turns = turns,
        )
    }
    val telemetry = sessions[sessionKey] ?: SessionContextTelemetry(
        sessionKey = sessionKey,
        provider = provider,
        model = model,
        contextWindowTokens = com.orqen.harness.intelligence.TelemetryModelCatalog.contextWindowForModel(model),
        reservedOutputTokens = com.orqen.harness.intelligence.TelemetryModelCatalog.reservedOutputForModel(model),
    )
    CompactContextIndicatorBar(telemetry = telemetry, modifier = modifier)
}

/**
 * Slim, single-line Context Indicator at the top of each Chat session.
 * Uses a thin progress bar instead of a bulky card; tapping opens [ContextInspectorSheet].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompactContextIndicatorBar(
    telemetry: SessionContextTelemetry,
    modifier: Modifier = Modifier,
) {
    var showInspector by rememberSaveable(telemetry.sessionKey) { mutableStateOf(false) }
    val percent = telemetry.contextUsagePercent
    val progress = (percent / 100f).coerceIn(0f, 1f)
    val barColor = when {
        percent >= 85 -> MaterialTheme.colorScheme.error
        percent >= 65 -> Color(0xFFE09F3E)
        else -> OrqenEmerald
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable { showInspector = true }
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    R.string.telemetry_context_label,
                    formatCompactTokens(telemetry.usedContextTokens),
                    formatCompactTokens(telemetry.contextWindowTokens),
                    percent,
                ),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = stringResource(R.string.telemetry_inspector_title),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = barColor,
            trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        )
    }

    if (showInspector) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showInspector = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            ContextInspectorContent(telemetry)
        }
    }
}

@Composable
private fun ContextInspectorContent(telemetry: SessionContextTelemetry) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(R.string.telemetry_inspector_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (telemetry.provider.isNotBlank() || telemetry.model.isNotBlank()) {
                    Text(
                        listOf(telemetry.provider, telemetry.model).filter(String::isNotBlank).joinToString(" · "),
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Context breakdown
        item {
            TelemetryDetailCard(title = stringResource(R.string.telemetry_section_context)) {
                TelemetryMetricRow(stringResource(R.string.telemetry_used_context), "${formatCompactTokens(telemetry.usedContextTokens)} (${telemetry.contextUsagePercent}%)")
                TelemetryMetricRow(stringResource(R.string.telemetry_available_context), formatCompactTokens(telemetry.availableContextTokens))
                TelemetryMetricRow(stringResource(R.string.telemetry_reserved_output), formatCompactTokens(telemetry.reservedOutputTokens))
            }
        }

        // Session token usage
        item {
            TelemetryDetailCard(title = stringResource(R.string.telemetry_section_session_usage)) {
                TelemetryMetricRow(stringResource(R.string.telemetry_input_tokens), formatCompactTokens(telemetry.sessionInputTokens))
                TelemetryMetricRow(stringResource(R.string.telemetry_output_tokens), formatCompactTokens(telemetry.sessionOutputTokens))
                if (telemetry.sessionReasoningTokens > 0L) {
                    TelemetryMetricRow(stringResource(R.string.telemetry_reasoning_tokens), formatCompactTokens(telemetry.sessionReasoningTokens))
                }
                TelemetryMetricRow(stringResource(R.string.telemetry_total_tokens), formatCompactTokens(telemetry.sessionTotalTokens))
                TelemetryMetricRow(stringResource(R.string.telemetry_request_count), telemetry.sessionRequestCount.toString())
                TelemetryMetricRow(
                    stringResource(R.string.telemetry_estimated_cost),
                    telemetry.sessionEstimatedCostUsd?.let(::formatUsdShort) ?: stringResource(R.string.telemetry_not_available),
                )
                TelemetryMetricRow(stringResource(R.string.telemetry_data_source), usageDataSourceLabel(telemetry.dataSource))
            }
        }

        // Cache statistics
        item {
            TelemetryDetailCard(title = stringResource(R.string.telemetry_section_cache)) {
                TelemetryMetricRow(
                    stringResource(R.string.telemetry_cache_hit_rate),
                    telemetry.sessionCacheHitRate?.let { "$it%" } ?: stringResource(R.string.telemetry_not_available),
                )
                TelemetryMetricRow(stringResource(R.string.telemetry_cache_read), formatCompactTokens(telemetry.sessionCacheReadTokens))
                TelemetryMetricRow(stringResource(R.string.telemetry_cache_write), formatCompactTokens(telemetry.sessionCacheWriteTokens))
                TelemetryMetricRow(
                    stringResource(R.string.telemetry_cache_hits_misses),
                    "${telemetry.sessionCacheHits} / ${telemetry.sessionCacheMisses}",
                )
                TelemetryMetricRow(
                    stringResource(R.string.telemetry_provider_quota),
                    telemetry.providerQuotaNote ?: stringResource(R.string.telemetry_provider_quota_none),
                )
            }
        }

        // Compaction history
        item {
            Text(
                stringResource(R.string.telemetry_compaction_history),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (telemetry.compactionHistory.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.telemetry_compaction_empty),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                )
            }
        } else {
            items(telemetry.compactionHistory) { event ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(event.note, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    Text("-${formatCompactTokens(event.savedTokensEstimate)}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = OrqenEmerald)
                }
            }
        }
    }
}

/**
 * Compact, single-line Turn Usage Footer rendered beneath the final assistant message of a turn.
 *
 * Hierarchy:
 * Chat Message -> Compact Turn Usage Footer -> Expanded Turn Details -> API Request List -> Individual Request Inspector
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompactTurnUsageFooter(
    telemetry: TurnTelemetry,
    config: TelemetryDisplayConfig,
    modifier: Modifier = Modifier,
) {
    if (config.mode == UsageDisplayMode.MINIMAL) return

    val defaultExpanded = config.mode == UsageDisplayMode.DETAILED || config.mode == UsageDisplayMode.DEVELOPER
    var detailsExpanded by rememberSaveable(telemetry.turnId, config.mode) { mutableStateOf(defaultExpanded) }
    var requestsExpanded by rememberSaveable(telemetry.turnId) { mutableStateOf(false) }
    var inspectedRequest by remember { mutableStateOf<ApiRequestTelemetry?>(null) }

    val footerSummary = buildFooterLine(telemetry, config)
    if (footerSummary.isBlank() && !detailsExpanded) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
    ) {
        // Level 1: Compact 1-line Turn Usage Footer
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { detailsExpanded = !detailsExpanded }
                .padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = footerSummary.ifBlank { stringResource(R.string.telemetry_api_requests_count, telemetry.requestCount) },
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (detailsExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(14.dp),
            )
        }

        // Level 2: Expandable Turn Details
        AnimatedVisibility(visible = detailsExpanded) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    TelemetryMetricRow(stringResource(R.string.telemetry_input_tokens), formatCompactTokens(telemetry.inputTokens))
                    TelemetryMetricRow(stringResource(R.string.telemetry_output_tokens), formatCompactTokens(telemetry.outputTokens))
                    if (telemetry.reasoningTokens > 0L) {
                        TelemetryMetricRow(stringResource(R.string.telemetry_reasoning_tokens), formatCompactTokens(telemetry.reasoningTokens))
                    }
                    if (telemetry.cacheReadTokens > 0L || telemetry.cacheWriteTokens > 0L) {
                        TelemetryMetricRow(stringResource(R.string.telemetry_cache_read), formatCompactTokens(telemetry.cacheReadTokens))
                        TelemetryMetricRow(stringResource(R.string.telemetry_cache_write), formatCompactTokens(telemetry.cacheWriteTokens))
                        telemetry.cacheHitRate?.let { rate ->
                            TelemetryMetricRow(stringResource(R.string.telemetry_cache_hit_rate), "$rate%")
                        }
                    }
                    telemetry.estimatedCostUsd?.let { cost ->
                        TelemetryMetricRow(stringResource(R.string.telemetry_estimated_cost), formatUsdShort(cost))
                    }
                    TelemetryMetricRow(stringResource(R.string.telemetry_request_count), telemetry.requestCount.toString())
                    telemetry.tokensPerSecond?.let { speed ->
                        TelemetryMetricRow(stringResource(R.string.telemetry_generation_speed), "$speed tok/s")
                    }
                    telemetry.timeToFirstTokenMs?.let { ttft ->
                        TelemetryMetricRow(stringResource(R.string.telemetry_ttft), formatDurationShort(ttft))
                    }
                    TelemetryMetricRow(stringResource(R.string.telemetry_total_duration), formatDurationShort(telemetry.durationMs))
                    TelemetryMetricRow(stringResource(R.string.telemetry_data_source), usageDataSourceLabel(telemetry.dataSource))
                    if (telemetry.provider.isNotBlank() || telemetry.model.isNotBlank()) {
                        TelemetryMetricRow(
                            stringResource(R.string.telemetry_provider_model),
                            listOf(telemetry.provider, telemetry.model).filter(String::isNotBlank).joinToString(" · "),
                        )
                    }

                    // Level 3: Nested API Request List (collapsed by default)
                    if (telemetry.requests.isNotEmpty()) {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 4.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { requestsExpanded = !requestsExpanded }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.telemetry_api_requests_count, telemetry.requests.size),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = OrqenEmerald,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = if (requestsExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = OrqenEmerald,
                                modifier = Modifier.size(15.dp),
                            )
                        }

                        AnimatedVisibility(visible = requestsExpanded) {
                            // Lazy rendering ensures 100+ requests stay smooth without bloating composition.
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                items(telemetry.requests, key = { it.requestIndex }) { req ->
                                    val cacheSummary = when (req.cacheStatus) {
                                        CacheStatus.HIT -> req.cacheHitRate?.let {
                                            stringResource(R.string.telemetry_cache_hit_pct, it.toString())
                                        } ?: stringResource(R.string.telemetry_cache_hit_rate)
                                        CacheStatus.MISS_WRITE -> stringResource(R.string.telemetry_cache_miss_write)
                                        CacheStatus.MISS -> stringResource(R.string.telemetry_cache_miss)
                                        CacheStatus.NONE -> "${formatCompactTokens(req.totalTokens)} tok"
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                                            .clickable { inspectedRequest = req }
                                            .padding(horizontal = 9.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "${stringResource(R.string.telemetry_request_item, req.requestIndex)} · $cacheSummary",
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (req.durationMs > 0L) {
                                            Text(
                                                text = formatDurationShort(req.durationMs),
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Level 4: Individual Request Inspector Modal Sheet
    inspectedRequest?.let { req ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { inspectedRequest = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.telemetry_request_inspector_title, req.requestIndex),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                TelemetryDetailCard(title = stringResource(R.string.telemetry_provider_model)) {
                    TelemetryMetricRow(
                        stringResource(R.string.telemetry_provider_model),
                        listOf(req.provider, req.model).filter(String::isNotBlank).joinToString(" · ")
                            .ifBlank { stringResource(R.string.telemetry_not_available) },
                    )
                    req.httpStatus?.let { code ->
                        TelemetryMetricRow(stringResource(R.string.telemetry_http_status), code.toString())
                    }
                    TelemetryMetricRow(stringResource(R.string.telemetry_input_tokens), formatCompactTokens(req.inputTokens))
                    TelemetryMetricRow(stringResource(R.string.telemetry_output_tokens), formatCompactTokens(req.outputTokens))
                    if (req.reasoningTokens > 0L) {
                        TelemetryMetricRow(stringResource(R.string.telemetry_reasoning_tokens), formatCompactTokens(req.reasoningTokens))
                    }
                    TelemetryMetricRow(stringResource(R.string.telemetry_cache_read), formatCompactTokens(req.cacheReadTokens))
                    TelemetryMetricRow(stringResource(R.string.telemetry_cache_write), formatCompactTokens(req.cacheWriteTokens))
                    req.cacheHitRate?.let { rate ->
                        TelemetryMetricRow(stringResource(R.string.telemetry_cache_hit_rate), "$rate%")
                    }
                    req.estimatedCostUsd?.let { cost ->
                        TelemetryMetricRow(stringResource(R.string.telemetry_estimated_cost), formatUsdShort(cost))
                    }
                    TelemetryMetricRow(stringResource(R.string.telemetry_total_duration), formatDurationShort(req.durationMs))
                    TelemetryMetricRow(stringResource(R.string.telemetry_data_source), usageDataSourceLabel(req.dataSource))
                    req.recoveredError?.let { err ->
                        TelemetryMetricRow(stringResource(R.string.telemetry_recovered_error), err)
                    }
                    if (config.mode == UsageDisplayMode.DEVELOPER && !req.sanitizedNote.isNullOrBlank()) {
                        TelemetryMetricRow(stringResource(R.string.telemetry_sanitized_note), req.sanitizedNote)
                    }
                }
            }
        }
    }
}

@Composable
private fun buildFooterLine(telemetry: TurnTelemetry, config: TelemetryDisplayConfig): String {
    val parts = mutableListOf<String>()
    if (telemetry.provider.startsWith("AiPASS", ignoreCase = true)) {
        parts += stringResource(R.string.aipass_two_agents_badge)
    }
    if (config.showCachePercentage) {
        telemetry.cacheHitRate?.let { rate ->
            parts += stringResource(R.string.telemetry_cache_hit_pct, rate.toString())
        }
    }
    if (config.showTokenUsage && (telemetry.totalPromptTokens > 0L || telemetry.outputTokens > 0L)) {
        parts += "↑${formatCompactTokens(telemetry.totalPromptTokens)}"
        parts += "↓${formatCompactTokens(telemetry.outputTokens)}"
    }
    if (config.showEstimatedCost) {
        telemetry.estimatedCostUsd?.let { cost ->
            parts += formatUsdShort(cost)
        }
    }
    if (config.showGenerationSpeed) {
        telemetry.tokensPerSecond?.let { speed ->
            parts += "${speed}t/s"
        }
    }
    if (config.showRequestDuration && telemetry.durationMs > 0L) {
        parts += formatDurationShort(telemetry.durationMs)
    }
    return parts.joinToString(" · ")
}

@Composable
private fun TelemetryDetailCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                title,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            content()
        }
    }
}

@Composable
private fun TelemetryMetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            fontSize = 11.5.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Settings section for Usage Display Modes (Minimal / Compact / Detailed / Developer)
 * and individual metric toggles.
 */
@Composable
fun TelemetryDisplaySettingsContent(
    config: TelemetryDisplayConfig,
    onUpdate: (TelemetryDisplayConfig) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val modes = listOf(
            Triple(UsageDisplayMode.MINIMAL, R.string.telemetry_mode_minimal, R.string.telemetry_mode_minimal_desc),
            Triple(UsageDisplayMode.COMPACT, R.string.telemetry_mode_compact, R.string.telemetry_mode_compact_desc),
            Triple(UsageDisplayMode.DETAILED, R.string.telemetry_mode_detailed, R.string.telemetry_mode_detailed_desc),
            Triple(UsageDisplayMode.DEVELOPER, R.string.telemetry_mode_developer, R.string.telemetry_mode_developer_desc),
        )
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                modes.forEachIndexed { index, (mode, titleRes, descRes) ->
                    val selected = config.mode == mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onUpdate(config.copy(mode = mode)) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(titleRes),
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) OrqenEmerald else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                stringResource(descRes),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (selected) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .background(OrqenEmerald, RoundedCornerShape(50)),
                            )
                        }
                    }
                    if (index != modes.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    }
                }
            }
        }

        TelemetryToggleRow(stringResource(R.string.telemetry_toggle_context), config.showContextIndicator) {
            onUpdate(config.copy(showContextIndicator = it))
        }
        TelemetryToggleRow(stringResource(R.string.telemetry_toggle_tokens), config.showTokenUsage) {
            onUpdate(config.copy(showTokenUsage = it))
        }
        TelemetryToggleRow(stringResource(R.string.telemetry_toggle_cache), config.showCachePercentage) {
            onUpdate(config.copy(showCachePercentage = it))
        }
        TelemetryToggleRow(stringResource(R.string.telemetry_toggle_cost), config.showEstimatedCost) {
            onUpdate(config.copy(showEstimatedCost = it))
        }
        TelemetryToggleRow(stringResource(R.string.telemetry_toggle_speed), config.showGenerationSpeed) {
            onUpdate(config.copy(showGenerationSpeed = it))
        }
        TelemetryToggleRow(stringResource(R.string.telemetry_toggle_duration), config.showRequestDuration) {
            onUpdate(config.copy(showRequestDuration = it))
        }
        TelemetryToggleRow(stringResource(R.string.telemetry_toggle_activity), config.showAgentActivity) {
            onUpdate(config.copy(showAgentActivity = it))
        }
    }
}

@Composable
private fun TelemetryToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
