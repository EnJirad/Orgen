package com.enjirad.orqen.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enjirad.orqen.R
import com.enjirad.orqen.intelligence.IntelligenceConfig
import com.enjirad.orqen.intelligence.MetricsSnapshot
import com.enjirad.orqen.intelligence.OutputLevel
import com.enjirad.orqen.intelligence.TokenEstimator
import kotlinx.coroutines.delay
import java.text.NumberFormat

/**
 * Settings and measurements for the native intelligence engine.
 *
 * The screen states plainly which numbers are local estimates and which came from
 * the provider, because the two are not interchangeable evidence of savings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IntelligenceScreen(
    config: IntelligenceConfig,
    snapshotProvider: () -> MetricsSnapshot,
    onSetConfig: (IntelligenceConfig) -> Unit,
    onReset: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler { onBack() }
    var snapshot by remember { mutableStateOf(snapshotProvider()) }

    // Refresh while the screen is visible so a running agent turn shows up here.
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000)
            snapshot = snapshotProvider()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                    shape = RoundedCornerShape(9.dp),
                                )
                                .border(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.32f),
                                    shape = RoundedCornerShape(9.dp),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(R.string.intelligence_screen_title), fontWeight = FontWeight.Bold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { IntelligenceIntro() }
            item {
                IntelligenceBlock(title = stringResource(R.string.settings_intelligence_summary)) {
                    IntelligenceSwitchRow(
                        title = stringResource(R.string.intelligence_enabled),
                        description = stringResource(R.string.intelligence_enabled_desc),
                        checked = config.enabled,
                        onCheckedChange = { onSetConfig(config.copy(enabled = it)) },
                    )
                }
            }
            item {
                IntelligenceBlock(title = stringResource(R.string.intelligence_level)) {
                    OutputLevel.entries.forEach { level ->
                        IntelligenceChoiceRow(
                            title = stringResource(levelTitle(level)),
                            description = stringResource(levelDescription(level)),
                            selected = config.level == level,
                            onClick = { onSetConfig(config.copy(level = level)) },
                        )
                    }
                }
            }
            item {
                IntelligenceBlock(title = stringResource(R.string.intelligence_dedupe)) {
                    IntelligenceSwitchRow(
                        title = stringResource(R.string.intelligence_dedupe),
                        description = stringResource(R.string.intelligence_dedupe_desc),
                        checked = config.deduplicateIdenticalResults,
                        onCheckedChange = { onSetConfig(config.copy(deduplicateIdenticalResults = it)) },
                    )
                }
            }
            item {
                if (snapshot.requests == 0L && snapshot.originalBytes == 0L) {
                    IntelligenceBlock(title = stringResource(R.string.intelligence_measured_estimate)) {
                        Text(
                            stringResource(R.string.intelligence_empty),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    IntelligenceBlock(title = stringResource(R.string.intelligence_measured_estimate)) {
                        MetricRow(stringResource(R.string.intelligence_metric_original), formatBytes(snapshot.originalBytes))
                        MetricRow(stringResource(R.string.intelligence_metric_optimized), formatBytes(snapshot.optimizedBytes))
                        MetricRow(stringResource(R.string.intelligence_metric_reduction), "${snapshot.reductionPercent}%")
                        MetricRow(stringResource(R.string.intelligence_metric_saved_tokens), formatCount(snapshot.estimatedTokensSaved))
                        MetricRow(stringResource(R.string.intelligence_metric_requests), formatCount(snapshot.requests))
                        MetricRow(stringResource(R.string.intelligence_metric_cache_hits), formatCount(snapshot.cacheHits))
                        MetricRow(stringResource(R.string.intelligence_metric_cache_misses), formatCount(snapshot.cacheMisses))
                        MetricRow(stringResource(R.string.intelligence_metric_deduped), formatCount(snapshot.deduplicatedResults))
                        MetricRow(stringResource(R.string.intelligence_metric_fallbacks), formatCount(snapshot.fullFallbacks))
                        MetricRow(stringResource(R.string.intelligence_metric_failures), formatCount(snapshot.failures))
                    }
                }
            }
            item {
                IntelligenceBlock(title = stringResource(R.string.intelligence_measured_provider)) {
                    if (snapshot.hasProviderUsage) {
                        MetricRow(stringResource(R.string.intelligence_metric_provider_input), formatCount(snapshot.providerReportedInputTokens))
                        MetricRow(stringResource(R.string.intelligence_metric_provider_output), formatCount(snapshot.providerReportedOutputTokens))
                    } else {
                        Text(
                            stringResource(R.string.intelligence_provider_none),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                Text(
                    stringResource(R.string.intelligence_estimator_note, TokenEstimator.METHOD),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                OutlinedButton(
                    onClick = {
                        onReset()
                        snapshot = snapshotProvider()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.intelligence_reset)) }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun IntelligenceIntro() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Text(
            stringResource(R.string.intelligence_intro),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun IntelligenceBlock(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
private fun IntelligenceSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun IntelligenceChoiceRow(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(10.dp),
            )
            .border(
                width = 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outline,
                shape = RoundedCornerShape(10.dp),
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Text(description, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (selected) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

private fun levelTitle(level: OutputLevel): Int = when (level) {
    OutputLevel.COMPACT -> R.string.intelligence_compact
    OutputLevel.BALANCED -> R.string.intelligence_balanced
    OutputLevel.FULL -> R.string.intelligence_full
}

private fun levelDescription(level: OutputLevel): Int = when (level) {
    OutputLevel.COMPACT -> R.string.intelligence_compact_desc
    OutputLevel.BALANCED -> R.string.intelligence_balanced_desc
    OutputLevel.FULL -> R.string.intelligence_full_desc
}

private val numberFormat: NumberFormat = NumberFormat.getIntegerInstance()

private fun formatCount(value: Long): String = numberFormat.format(value)

private fun formatBytes(bytes: Long): String = when {
    bytes < 1_024 -> "$bytes B"
    bytes < 1_048_576 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1_048_576.0)
}
