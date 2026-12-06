package com.orqen.harness.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orqen.harness.R
import com.orqen.harness.runtime.RunDiagnostics
import com.orqen.harness.runtime.RuntimeDiagnosticsSnapshot
import com.orqen.harness.runtime.RuntimeSelfTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Runtime Diagnostics: proof of what a run really did, in the order it did it.
 *
 * Every number here is measured, not inferred: stage durations come from the same recorder the
 * bridges write to, so "the agent does not answer" can be attributed to one concrete step
 * (workspace scan, checkpoint, prompt size, process start, provider connect, first response)
 * instead of guessing. The Test runtime button is the only action that sends a real prompt, and
 * it only reports success when a response was actually received.
 */
@Composable
fun RuntimeDiagnosticsSection(state: AppUiState) {
    val snapshot = remember { mutableStateOf(RunDiagnostics.snapshot()) }
    val testing = remember { mutableStateOf(false) }
    val testResult = remember { mutableStateOf<RuntimeSelfTest.Result?>(null) }
    val scope = rememberCoroutineScope()

    // Live view while the page is open, so a running task can be watched step by step.
    LaunchedEffect(Unit) {
        while (true) {
            snapshot.value = RunDiagnostics.snapshot()
            delay(1_000L)
        }
    }

    val diagnostics = snapshot.value
    val installed = state.installedAgentVersions[state.agentKind]

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = { snapshot.value = RunDiagnostics.snapshot() }) {
            Icon(Icons.Default.Refresh, null, Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.rtdiag_refresh))
        }
    }

    DiagnosticsCard(stringResource(R.string.rtdiag_run)) {
        InfoRow(stringResource(R.string.rtdiag_agent), diagnostics.agent.ifBlank { state.agentKind.title })
        InfoRow(stringResource(R.string.rtdiag_provider), diagnostics.provider.ifBlank { state.provider.kind.title })
        InfoRow(stringResource(R.string.rtdiag_model), diagnostics.model.ifBlank { state.provider.model })
        InfoRow(stringResource(R.string.rtdiag_phase), diagnostics.phase.id)
        InfoRow(
            stringResource(R.string.rtdiag_installed),
            if (installed.isNullOrBlank()) stringResource(R.string.rtdiag_not_installed) else installed,
        )
        InfoRow(stringResource(R.string.rtdiag_session), diagnostics.sessionId.ifBlank { "-" })
    }

    DiagnosticsCard(stringResource(R.string.rtdiag_stages)) {
        if (diagnostics.stageTimings.isEmpty() && diagnostics.inFlightStage == null) {
            Text(
                stringResource(R.string.rtdiag_no_stages),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            diagnostics.stageTimings.forEach { timing ->
                InfoRow(
                    timing.stage.id,
                    "${timing.durationMillis} ms" + if (timing.ok) "" else " · failed" +
                        if (timing.detail.isNotBlank()) " · ${timing.detail}" else "",
                )
            }
            diagnostics.inFlightStage?.let { stage ->
                InfoRow(
                    stringResource(
                        R.string.rtdiag_in_flight,
                        stage.id,
                        diagnostics.inFlightMillis.toString(),
                    ),
                    "",
                )
            }
            diagnostics.slowestStage()?.let { slowest ->
                InfoRow(stringResource(R.string.rtdiag_slowest), "${slowest.stage.id} · ${slowest.durationMillis} ms")
            }
        }
    }

    DiagnosticsCard(stringResource(R.string.rtdiag_first_response)) {
        InfoRow(
            stringResource(R.string.rtdiag_first_response),
            diagnostics.firstResponseLatencyMillis?.let { "$it ms" }
                ?: stringResource(R.string.rtdiag_first_response_none),
        )
        InfoRow(stringResource(R.string.rtdiag_recovery), diagnostics.recoveryStage.id)
        InfoRow(
            stringResource(R.string.rtdiag_attempt),
            "${diagnostics.recoveryAttempt} / ${diagnostics.recoveryMaxAttempts}",
        )
    }

    DiagnosticsCard(stringResource(R.string.rtdiag_workspace)) {
        InfoRow(stringResource(R.string.rtdiag_workspace_files), diagnostics.workspaceFileCount.toString())
        InfoRow(stringResource(R.string.rtdiag_snapshot), "${diagnostics.workspaceSnapshotMillis} ms")
        InfoRow(stringResource(R.string.rtdiag_checkpoint), "${diagnostics.checkpointMillis} ms")
    }

    DiagnosticsCard(stringResource(R.string.rtdiag_context)) {
        InfoRow(
            stringResource(R.string.rtdiag_context_size),
            "${diagnostics.contextChars} chars · ${diagnostics.contextEstimatedTokens} ${stringResource(R.string.rtdiag_context_tokens)}",
        )
        InfoRow(
            stringResource(R.string.rtdiag_prompt_size),
            "${diagnostics.promptChars} chars · ${diagnostics.promptEstimatedTokens} ${stringResource(R.string.rtdiag_context_tokens)}",
        )
        Text(
            if (diagnostics.promptTrimmed) {
                stringResource(R.string.rtdiag_prompt_trimmed)
            } else {
                stringResource(R.string.rtdiag_prompt_fits)
            },
            fontSize = 11.sp,
            color = if (diagnostics.promptTrimmed) {
                MaterialTheme.colorScheme.tertiary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }

    DiagnosticsCard(stringResource(R.string.rtdiag_mcp)) {
        InfoRow(stringResource(R.string.rtdiag_mcp_init), "${diagnostics.mcpInitMillis} ms")
        if (diagnostics.mcpWarnings.isEmpty()) {
            Text(
                stringResource(R.string.rtdiag_mcp_no_warnings),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            diagnostics.mcpWarnings.forEach { warning ->
                Text("· $warning", fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary)
            }
        }
    }

    DiagnosticsCard(stringResource(R.string.rtdiag_last_error)) {
        val error = diagnostics.lastError
        if (error == null) {
            Text(
                stringResource(R.string.rtdiag_no_error),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            InfoRow(stringResource(R.string.rtdiag_error_class), error.exceptionClass.ifBlank { "-" })
            InfoRow(stringResource(R.string.rtdiag_error_root), error.rootCause.ifBlank { "-" })
            InfoRow(stringResource(R.string.rtdiag_error_http), error.httpStatus?.toString() ?: "-")
            InfoRow(stringResource(R.string.rtdiag_error_exit), error.runtimeExitCode?.toString() ?: "-")
            InfoRow(
                stringResource(R.string.rtdiag_error_network),
                if (error.networkOnline) stringResource(R.string.rtdiag_yes) else stringResource(R.string.rtdiag_no),
            )
        }
    }

    DiagnosticsCard(stringResource(R.string.rtdiag_logs)) {
        if (diagnostics.logs.isEmpty()) {
            Text(
                stringResource(R.string.rtdiag_no_logs),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            diagnostics.logs.takeLast(20).forEach { line ->
                Text(line, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }

    DiagnosticsCard(stringResource(R.string.rtdiag_test_runtime)) {
        val result = testResult.value
        Text(
            stringResource(R.string.rtdiag_subtitle),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = {
                if (testing.value) return@OutlinedButton
                testing.value = true
                testResult.value = null
                scope.launch {
                    // A real one-turn prompt: the result is only "ok" when a reply arrived.
                    testResult.value = RuntimeSelfTest.run(state.agentKind, state.provider)
                    testing.value = false
                    snapshot.value = RunDiagnostics.snapshot()
                }
            },
            enabled = !testing.value && !state.isRunning,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (testing.value) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(stringResource(if (testing.value) R.string.rtdiag_testing else R.string.rtdiag_test_runtime))
        }
        result?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                if (it.ok) {
                    stringResource(R.string.rtdiag_test_ok, it.latencyMillis.toString())
                } else {
                    stringResource(R.string.rtdiag_test_failed, it.error)
                },
                fontSize = 12.sp,
                color = if (it.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            if (it.ok && it.reply.isNotBlank()) {
                Text(
                    stringResource(R.string.rtdiag_test_reply, it.reply),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            value.ifBlank { "-" },
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun DiagnosticsCard(title: String, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
    ) {
        Column(
            Modifier
                .background(MaterialTheme.colorScheme.surface)
                .padding(16.dp),
        ) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}
