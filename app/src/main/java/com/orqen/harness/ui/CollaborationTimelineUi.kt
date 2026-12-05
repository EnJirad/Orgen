package com.orqen.harness.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orqen.harness.R
import com.orqen.harness.aipass.CollaborationActor
import com.orqen.harness.aipass.CollaborationPhase
import com.orqen.harness.aipass.CollaborationRoleUsage
import com.orqen.harness.aipass.CollaborationWorkflowSnapshot
import com.orqen.harness.ui.theme.OrqenEmerald

@Composable
fun collaborationPhaseLabel(phase: CollaborationPhase): String = stringResource(
    when (phase) {
        CollaborationPhase.ANALYZING -> R.string.aipass_phase_analyzing
        CollaborationPhase.PLANNING -> R.string.aipass_phase_planning
        CollaborationPhase.EXECUTING -> R.string.aipass_phase_executing
        CollaborationPhase.EXECUTOR_ASKING -> R.string.aipass_phase_executor_asking
        CollaborationPhase.REVIEWING -> R.string.aipass_phase_reviewing
        CollaborationPhase.PAUSED -> R.string.aipass_phase_paused
        CollaborationPhase.COMPLETED -> R.string.aipass_phase_completed
        CollaborationPhase.BLOCKED -> R.string.aipass_phase_blocked
        CollaborationPhase.CANCELLED -> R.string.aipass_phase_cancelled
    },
)

/**
 * Collapsible Collaboration Timeline (collapsed by default) keeping the main chat clean.
 * Shows Planner <-> Executor bidirectional messages and honest role-separated usage breakdown.
 */
@Composable
fun CollapsibleCollaborationTimeline(
    snapshot: CollaborationWorkflowSnapshot,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(snapshot.workflowId) { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Psychology, null, tint = OrqenEmerald, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        R.string.aipass_timeline_header,
                        snapshot.round,
                        snapshot.messages.size,
                    ),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = collaborationPhaseLabel(snapshot.phase),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                    snapshot.messages.forEach { msg ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "${actorLabel(msg.sender)} → ${actorLabel(msg.receiver)} · ${msg.messageType.name}",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = OrqenEmerald,
                            )
                            Text(
                                text = msg.content.take(360),
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    Text(
                        text = stringResource(R.string.aipass_usage_breakdown_title),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    RoleUsageRow("AiPASS Planner", snapshot.usage.planner)
                    RoleUsageRow("AiPASS Reviewer", snapshot.usage.reviewer)
                    RoleUsageRow("Executor", snapshot.usage.executor)
                }
            }
        }
    }
}

@Composable
private fun RoleUsageRow(label: String, usage: CollaborationRoleUsage) {
    val tokensText = if (usage.inputTokens == null && usage.outputTokens == null) {
        stringResource(R.string.aipass_usage_unknown)
    } else {
        "${usage.inputTokens ?: 0} in / ${usage.outputTokens ?: 0} out"
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(
            text = "${usage.requests} req · $tokensText",
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun actorLabel(actor: CollaborationActor): String = when (actor) {
    CollaborationActor.USER -> "User"
    CollaborationActor.AIPASS_PLANNER -> "AiPASS Planner"
    CollaborationActor.AIPASS_REVIEWER -> "AiPASS Reviewer"
    CollaborationActor.EXECUTOR -> "Executor"
    CollaborationActor.COORDINATOR -> "Coordinator"
}
