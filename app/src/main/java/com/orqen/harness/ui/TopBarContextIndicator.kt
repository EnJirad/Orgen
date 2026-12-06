package com.orqen.harness.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orqen.harness.R
import com.orqen.harness.intelligence.OrqenIntelligence
import com.orqen.harness.intelligence.SessionContextTelemetry
import com.orqen.harness.intelligence.TelemetryModelCatalog
import com.orqen.harness.intelligence.TokenEstimator
import com.orqen.harness.intelligence.UsageDataSource
import com.orqen.harness.model.ChatMessage
import com.orqen.harness.swarm.SwarmAgentUsage
import com.orqen.harness.swarm.SwarmTeamUsage
import com.orqen.harness.ui.theme.OrqenEmerald
import java.util.Locale

/** Context-window pressure bands. Thresholds are part of the UI contract, so they are tested. */
enum class ContextPressureLevel { LOW, MODERATE, HIGH, CRITICAL }

/**
 * Maps the used-context percentage onto a pressure band:
 * below 70% healthy, 70–79% watch, 80–89% high, 90%+ critical.
 */
object ContextUsagePolicy {
    fun levelFor(percent: Int): ContextPressureLevel = when {
        percent >= 90 -> ContextPressureLevel.CRITICAL
        percent >= 80 -> ContextPressureLevel.HIGH
        percent >= 70 -> ContextPressureLevel.MODERATE
        else -> ContextPressureLevel.LOW
    }

    fun colorFor(level: ContextPressureLevel): Color = when (level) {
        ContextPressureLevel.LOW -> OrqenEmerald
        ContextPressureLevel.MODERATE -> Color(0xFFE0C341)
        ContextPressureLevel.HIGH -> Color(0xFFE09F3E)
        ContextPressureLevel.CRITICAL -> Color(0xFFEF4444)
    }
}

/**
 * Top App Bar "Context & Usage" indicator.
 *
 * A text glyph (`T`) with a circular ring showing how much of *that model's* context window is in
 * use, plus an anchored inspector popup. In swarms mode the popup lists every agent separately and
 * then team totals; the ring never averages or sums several models' context windows.
 */
@Composable
fun TopBarContextIndicator(
    sessionKey: String,
    provider: String,
    model: String,
    messages: List<ChatMessage>,
    teamUsage: SwarmTeamUsage? = null,
    onOpenSettings: () -> Unit = {},
    /** Set by the overflow menu's "Context and usage" entry to open this inspector from outside. */
    forceOpen: Boolean = false,
    onForceOpenHandled: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val sessions by OrqenIntelligence.telemetry.sessionUpdates.collectAsState()

    // Opening from the overflow menu uses the very same popup, so there is one inspector.
    LaunchedEffect(forceOpen) {
        if (forceOpen) {
            open = true
            onForceOpenHandled()
        }
    }

    // Same seeding path as the (now removed) in-chat bar, so numbers stay identical.
    LaunchedEffect(sessionKey, messages.size, provider, model) {
        if (sessionKey.isBlank()) return@LaunchedEffect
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
        contextWindowTokens = TelemetryModelCatalog.contextWindowForModel(model),
        reservedOutputTokens = TelemetryModelCatalog.reservedOutputForModel(model),
    )

    // In swarms mode the ring must reflect the most loaded agent, not an invented average.
    val percent = if (teamUsage?.hasAgents == true) teamUsage.peakAgentUsagePercent else telemetry.contextUsagePercent
    val level = ContextUsagePolicy.levelFor(percent)
    val ringColor = ContextUsagePolicy.colorFor(level)

    Box(modifier) {
        IconButton(onClick = { open = !open }) {
            ContextRingGlyph(percent = percent, color = ringColor)
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.width(330.dp),
        ) {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    stringResource(R.string.context_usage_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    listOf(provider, model).filter(String::isNotBlank).joinToString(" · "),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(Modifier.padding(vertical = 4.dp))

                if (teamUsage?.hasAgents == true) {
                    Text(
                        stringResource(R.string.context_team_section),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    teamUsage.agents.forEach { agent ->
                        AgentUsageBlock(agent)
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    MetricLine(
                        stringResource(R.string.context_team_tokens),
                        "${formatCompactTokens(teamUsage.totalInputTokens)} / ${formatCompactTokens(teamUsage.totalOutputTokens)}",
                    )
                    MetricLine(
                        stringResource(R.string.telemetry_request_count),
                        teamUsage.totalRequests.toString(),
                    )
                    MetricLine(
                        stringResource(R.string.context_team_peak),
                        "${teamUsage.peakAgentUsagePercent}%",
                    )
                    Text(
                        stringResource(R.string.context_swarm_context_note),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                }

                MetricLine(
                    stringResource(R.string.context_row_window),
                    formatCompactTokens(telemetry.contextWindowTokens),
                )
                MetricLine(
                    stringResource(R.string.telemetry_used_context),
                    "${formatCompactTokens(telemetry.usedContextTokens)} (${telemetry.contextUsagePercent}%)",
                )
                MetricLine(
                    stringResource(R.string.context_row_remaining),
                    formatCompactTokens(
                        (telemetry.contextWindowTokens - telemetry.usedContextTokens).coerceAtLeast(0L),
                    ),
                )
                MetricLine(
                    stringResource(R.string.telemetry_reserved_output),
                    formatCompactTokens(telemetry.reservedOutputTokens),
                )
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                MetricLine(
                    stringResource(R.string.telemetry_input_tokens),
                    formatCompactTokens(telemetry.sessionInputTokens),
                )
                MetricLine(
                    stringResource(R.string.telemetry_output_tokens),
                    formatCompactTokens(telemetry.sessionOutputTokens),
                )
                MetricLine(
                    stringResource(R.string.context_row_cached),
                    formatCompactTokens(telemetry.sessionCacheReadTokens + telemetry.sessionCacheWriteTokens),
                )
                MetricLine(
                    stringResource(R.string.telemetry_cache_hit_rate),
                    telemetry.sessionCacheHitRate?.let { String.format(Locale.US, "%.1f%%", it) }
                        ?: stringResource(R.string.telemetry_not_available),
                )
                MetricLine(
                    stringResource(R.string.telemetry_request_count),
                    telemetry.sessionRequestCount.toString(),
                )
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                MetricLine(
                    stringResource(R.string.telemetry_provider_model),
                    listOf(telemetry.provider, telemetry.model).filter(String::isNotBlank).joinToString(" · "),
                )
                MetricLine(
                    stringResource(R.string.telemetry_provider_quota),
                    telemetry.providerQuotaNote ?: stringResource(R.string.telemetry_provider_quota_none),
                )
                MetricLine(
                    stringResource(R.string.telemetry_estimated_cost),
                    telemetry.sessionEstimatedCostUsd?.let(::formatUsdShort)
                        ?: stringResource(R.string.telemetry_not_available),
                )
                MetricLine(
                    stringResource(R.string.telemetry_data_source),
                    dataSourceLabel(telemetry.dataSource),
                )
                // Cost and window come from a local table, never from provider billing.
                Text(
                    stringResource(R.string.context_estimate_note),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            open = false
                            onOpenSettings()
                        }
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.context_open_settings),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** Plain data-sourced label; localized only where the app owns the wording. */
@Composable
private fun dataSourceLabel(source: UsageDataSource): String = when (source) {
    UsageDataSource.PROVIDER_REPORTED -> stringResource(R.string.telemetry_source_provider)
    UsageDataSource.GATEWAY_REPORTED -> stringResource(R.string.telemetry_source_gateway)
    UsageDataSource.LOCAL_ESTIMATE -> stringResource(R.string.telemetry_source_estimate)
    UsageDataSource.HYBRID -> stringResource(R.string.telemetry_source_hybrid)
}

@Composable
private fun MetricLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(
            value,
            fontSize = 11.5.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun AgentUsageBlock(agent: SwarmAgentUsage) {
    val level = ContextUsagePolicy.levelFor(agent.usagePercent)
    Column(Modifier.padding(start = 4.dp, top = 2.dp, bottom = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(9.dp)) {
                drawCircle(color = ContextUsagePolicy.colorFor(level))
            }
            Text(
                text = agent.label,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 6.dp),
                maxLines = 1,
            )
        }
        Text(
            listOf(agent.provider, agent.model).filter(String::isNotBlank).joinToString(" · "),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 15.dp),
        )
        MetricLine(
            stringResource(R.string.context_agent_context),
            "${formatCompactTokens(agent.usedContextTokens)} / ${formatCompactTokens(agent.contextWindowTokens)} (${agent.usagePercent}%)",
        )
        MetricLine(
            stringResource(R.string.telemetry_request_count),
            agent.requests.toString(),
        )
    }
}

/** Small text glyph ringed by the context gauge. */
@Composable
private fun ContextRingGlyph(percent: Int, color: Color) {
    Box(
        modifier = Modifier.size(34.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(32.dp)) {
            val stroke = 2.2.dp.toPx()
            val inset = stroke / 2f
            val ringSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = Color(0xFF6B7280).copy(alpha = 0.28f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = ringSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            if (percent > 0) {
                drawArc(
                    color = color,
                    startAngle = -90f,
                    sweepAngle = 360f * (percent.coerceIn(0, 100) / 100f),
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = ringSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
        Icon(
            imageVector = Icons.Outlined.TextFields,
            contentDescription = stringResource(R.string.context_usage_cd),
            tint = color,
            modifier = Modifier.size(15.dp),
        )
    }
}
