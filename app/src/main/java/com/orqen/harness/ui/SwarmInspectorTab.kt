package com.orqen.harness.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orqen.harness.R
import com.orqen.harness.swarm.SwarmConfig
import com.orqen.harness.swarm.SwarmConfigEditor
import com.orqen.harness.swarm.SwarmMember
import com.orqen.harness.swarm.SwarmRunState
import com.orqen.harness.swarm.SwarmRunStatus
import com.orqen.harness.swarm.SwarmTask
import com.orqen.harness.swarm.SwarmTaskProgress
import com.orqen.harness.swarm.SwarmTeamUsage
import com.orqen.harness.swarm.SwarmWorkRole
import com.orqen.harness.swarm.SwarmWorkerResult
import com.orqen.harness.swarm.SwarmWorkerStatus
import com.orqen.harness.ui.theme.OrqenEmerald
import kotlinx.coroutines.delay

/**
 * The Swarms inspector: the one place that answers "who is on the team, what is each agent doing
 * right now, and how do I change that agent".
 *
 * Everything shown here is read from the coordinator's live [SwarmRunState] or the saved
 * [SwarmConfig]; nothing is guessed in the UI. A worker row turns amber the moment the coordinator
 * marks it RUNNING and shows the task title it was just handed.
 */
@Composable
fun SwarmInspectorTab(
    config: SwarmConfig,
    run: SwarmRunState?,
    models: List<SwarmModelChoice>,
    teamUsage: SwarmTeamUsage?,
    runInProgress: Boolean,
    onOpenSettings: () -> Unit,
    onSaveConfig: (SwarmConfig) -> Unit,
    onToggleEnabled: () -> Unit,
    onStopTeam: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var editingMemberId by rememberSaveable { mutableStateOf<String?>(null) }
    // A Set is not bundle-safe, so the expanded rows stay in memory only; that is the right scope
    // for a transient "which cards did I open" choice.
    var expandedMemberIds by remember { mutableStateOf(emptySet<String>()) }
    // One shared second clock drives every elapsed label, so a live run keeps counting without
    // recomposing the whole panel on each frame.
    val nowMillis = rememberSwarmClock()

    val members = config.members
    val activeRun = run?.takeIf { it.chatId == config.chatId || it.chatId.isBlank() || config.chatId.isBlank() }
    val isLive = runInProgress && activeRun != null && !activeRun.isTerminal

    editingMemberId?.let { id ->
        val member = members.firstOrNull { it.id == id }
        if (member == null) {
            editingMemberId = null
        } else {
            SwarmMemberEditorDialog(
                member = member,
                models = models,
                onDismiss = { editingMemberId = null },
                onSave = { updated ->
                    val next = config.copy(
                        members = config.members.map { if (it.id == updated.id) updated else it },
                    )
                    onSaveConfig(SwarmConfigEditor.normalize(next))
                    editingMemberId = null
                },
            )
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "swarm-overview") {
            SwarmOverviewCard(
                config = config,
                run = activeRun,
                isLive = isLive,
                nowMillis = nowMillis,
                onOpenSettings = onOpenSettings,
                onToggleEnabled = onToggleEnabled,
                onStopTeam = onStopTeam,
            )
        }
        if (!config.enabled) {
            item(key = "swarm-disabled") {
                SwarmEmptyCard(
                    title = stringResource(R.string.sw_disabled_title),
                    body = stringResource(R.string.sw_disabled_body),
                    actionLabel = stringResource(R.string.sw_enable),
                    onAction = onToggleEnabled,
                )
            }
        } else if (members.isEmpty()) {
            item(key = "swarm-no-team") {
                SwarmEmptyCard(
                    title = stringResource(R.string.sw_empty_title),
                    body = stringResource(R.string.sw_empty_body),
                    actionLabel = stringResource(R.string.sw_open_team_settings),
                    onAction = onOpenSettings,
                )
            }
        } else {
            item(key = "swarm-agents-header") {
                SectionHeader(
                    icon = Icons.Default.Groups,
                    title = stringResource(R.string.sw_agents_title),
                    trailing = stringResource(R.string.sw_agents_count, members.size),
                )
            }
            items(members, key = { "member-${it.id}" }) { member ->
                SwarmMemberCard(
                    member = member,
                    result = activeRun?.workers?.get(member.id),
                    runStatus = activeRun?.status,
                    nowMillis = nowMillis,
                    expanded = member.id in expandedMemberIds,
                    onToggleExpanded = {
                        expandedMemberIds = if (member.id in expandedMemberIds) {
                            expandedMemberIds - member.id
                        } else {
                            expandedMemberIds + member.id
                        }
                    },
                    onEdit = { editingMemberId = member.id },
                )
            }
            if (activeRun != null && activeRun.taskGraph.tasks.isNotEmpty()) {
                item(key = "swarm-queue-header") {
                    SectionHeader(
                        icon = Icons.Default.TaskAlt,
                        title = stringResource(R.string.sw_queue_title),
                        trailing = stringResource(
                            R.string.sw_queue_progress,
                            activeRun.doneTasks,
                            activeRun.totalTasks,
                        ),
                    )
                }
                items(activeRun.taskGraph.tasks, key = { "task-${it.id}" }) { task ->
                    SwarmTaskRow(
                        task = task,
                        progress = activeRun.taskProgress[task.id],
                        memberName = members.firstOrNull { it.id == task.assignedMemberId }?.name,
                    )
                }
            }
        }
        activeRun?.blockerReason?.takeIf { it.isNotBlank() }?.let { reason ->
            item(key = "swarm-blocker") {
                SwarmNoticeCard(
                    icon = Icons.Default.ErrorOutline,
                    title = stringResource(R.string.sw_blocker),
                    body = reason,
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
        if (activeRun != null && activeRun.gaps.isNotEmpty()) {
            item(key = "swarm-gaps") {
                SwarmNoticeCard(
                    icon = Icons.Default.HourglassEmpty,
                    title = stringResource(R.string.sw_gaps_title),
                    body = activeRun.gaps.joinToString("\n"),
                    tint = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
        activeRun?.plannerNotice?.takeIf { it.isNotBlank() }?.let { notice ->
            item(key = "swarm-planner-notice") {
                SwarmNoticeCard(
                    icon = Icons.Default.Tune,
                    title = stringResource(R.string.sw_planner_fallback),
                    body = notice,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        teamUsage?.takeIf { it.hasAgents }?.let { usage ->
            item(key = "swarm-usage") {
                SwarmUsageCard(usage)
            }
        }
        item(key = "swarm-footer") {
            Text(
                text = stringResource(R.string.sw_footer_hint),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/* ------------------------------------------------------------------------------------------------
 * Overview
 * ---------------------------------------------------------------------------------------------- */

@Composable
private fun SwarmOverviewCard(
    config: SwarmConfig,
    run: SwarmRunState?,
    isLive: Boolean,
    nowMillis: Long,
    onOpenSettings: () -> Unit,
    onToggleEnabled: () -> Unit,
    onStopTeam: () -> Unit,
) {
    val status = run?.status ?: SwarmRunStatus.IDLE
    val accent = swarmRunStatusColor(status, isLive)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = accent.copy(alpha = 0.16f),
                    modifier = Modifier.size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Hub, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.sw_title),
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    )
                    Text(
                        if (isLive) stringResource(R.string.sw_live_since, swarmElapsedLabel(run?.startedAtMillis, nowMillis)) else stringResource(R.string.sw_subtitle),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                SwarmStatusPill(status = status, isLive = isLive, accent = accent)
            }

            if (run != null) {
                if (run.totalTasks > 0) {
                    LinearProgressIndicator(
                        progress = { run.progressFraction },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                        color = accent,
                        trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    SwarmMetric(
                        icon = Icons.Default.Groups,
                        value = "${run.runningWorkers}/${run.totalWorkers}",
                        label = stringResource(R.string.sw_metric_agents),
                        tint = if (run.runningWorkers > 0) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SwarmMetric(
                        icon = Icons.Default.TaskAlt,
                        value = "${run.doneTasks}/${run.totalTasks}",
                        label = stringResource(R.string.sw_metric_tasks),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SwarmMetric(
                        icon = Icons.Default.Memory,
                        value = formatCompactTokens(run.totalInputTokens + run.totalOutputTokens),
                        label = stringResource(R.string.sw_metric_tokens),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Text(
                    stringResource(R.string.sw_no_run_yet),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = config.enabled,
                    onClick = onToggleEnabled,
                    label = { Text(stringResource(R.string.sw_mode_chip), fontSize = 11.sp) },
                    leadingIcon = {
                        Icon(
                            if (config.enabled) Icons.Default.CheckCircle else Icons.Default.Close,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                    },
                )
                AssistChip(
                    onClick = onOpenSettings,
                    label = { Text(stringResource(R.string.sw_open_team_settings), fontSize = 11.sp) },
                    leadingIcon = { Icon(Icons.Default.Settings, null, Modifier.size(14.dp)) },
                )
                if (isLive) {
                    AssistChip(
                        onClick = onStopTeam,
                        label = { Text(stringResource(R.string.sw_stop_team), fontSize = 11.sp) },
                        leadingIcon = { Icon(Icons.Default.Stop, null, Modifier.size(14.dp)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SwarmMetric(
    icon: ImageVector,
    value: String,
    label: String,
    tint: Color,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp), tint = tint)
        Column {
            Text(value, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = tint)
            Text(label, fontSize = 9.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SwarmStatusPill(status: SwarmRunStatus, isLive: Boolean, accent: Color) {
    Surface(color = accent.copy(alpha = 0.16f), shape = RoundedCornerShape(50)) {
        Row(
            Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (isLive) {
                CircularProgressIndicator(
                    modifier = Modifier.size(9.dp),
                    strokeWidth = 1.5.dp,
                    color = accent,
                )
            } else {
                Box(Modifier.size(6.dp).background(accent, CircleShape))
            }
            Text(
                swarmRunStatusLabel(status),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
            )
        }
    }
}

/* ------------------------------------------------------------------------------------------------
 * One agent
 * ---------------------------------------------------------------------------------------------- */

@Composable
private fun SwarmMemberCard(
    member: SwarmMember,
    result: SwarmWorkerResult?,
    runStatus: SwarmRunStatus?,
    nowMillis: Long,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onEdit: () -> Unit,
) {
    val context = LocalContext.current
    val workerStatus = result?.status
    val accent = swarmWorkerStatusColor(workerStatus, member.isLead)
    val live = workerStatus == SwarmWorkerStatus.RUNNING
    val currentTask = result?.currentTaskTitle.orEmpty()
    val lastUpdate = result?.updatedAtMillis ?: 0L

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (live) accent.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(shape = CircleShape, color = accent.copy(alpha = 0.16f), modifier = Modifier.size(34.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        if (live) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = accent,
                            )
                        } else {
                            Icon(
                                if (member.isLead) Icons.Default.PlayArrow else Icons.Default.Hub,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            member.name.ifBlank { member.model },
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        RoleBadge(member)
                    }
                    Text(
                        text = buildString {
                            append(member.providerLabel.ifBlank { member.providerKind })
                            if (member.model.isNotBlank()) append(" · ").append(member.model)
                        },
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        swarmWorkerStatusLabel(workerStatus, runStatus),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                    )
                    if (lastUpdate > 0L) {
                        Text(
                            stringResource(
                                R.string.sw_updated_ago,
                                relativeTimeLabel(context, lastUpdate, nowMillis),
                            ),
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = stringResource(
                        if (expanded) R.string.sw_collapse_agent else R.string.sw_expand_agent,
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }

            // What this agent is doing at this instant. This is the line the user asked for: a
            // live sentence per agent, straight from the coordinator's task assignment.
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                color = accent.copy(alpha = if (live) 0.12f else 0.06f),
                shape = RoundedCornerShape(10.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        if (live) Icons.Default.Schedule else Icons.Default.TaskAlt,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = when {
                            live && currentTask.isNotBlank() -> stringResource(R.string.sw_working_now, currentTask)
                            currentTask.isNotBlank() -> stringResource(R.string.sw_last_task, currentTask)
                            runStatus == SwarmRunStatus.PLANNING -> stringResource(R.string.sw_waiting_plan)
                            else -> stringResource(R.string.sw_no_task_yet)
                        },
                        fontSize = 11.sp,
                        color = if (live) accent else MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))

            if (expanded) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    DetailRow(stringResource(R.string.sw_field_role), member.workRole.displayName)
                    DetailRow(
                        stringResource(R.string.sw_field_tools),
                        member.effectiveTools.joinToString(", ").ifBlank { "—" },
                    )
                    DetailRow(
                        stringResource(R.string.sw_field_timeout),
                        if (member.timeoutMillis > 0L) {
                            stringResource(R.string.sw_minutes, (member.timeoutMillis / 60_000L).coerceAtLeast(1L))
                        } else {
                            stringResource(R.string.sw_default_value)
                        },
                    )
                    DetailRow(
                        stringResource(R.string.sw_field_attempts),
                        member.maxAttempts.toString(),
                    )
                    if (result != null) {
                        DetailRow(
                            stringResource(R.string.sw_field_tasks_done),
                            result.tasksCompleted.toString(),
                        )
                        if (result.inputTokens + result.outputTokens > 0L) {
                            DetailRow(
                                stringResource(R.string.sw_field_tokens),
                                formatCompactTokens(result.inputTokens + result.outputTokens),
                            )
                        }
                        if (result.durationMillis > 0L) {
                            DetailRow(
                                stringResource(R.string.sw_field_duration),
                                formatDurationShort(result.durationMillis),
                            )
                        }
                    }
                    if (member.brief.isNotBlank()) {
                        Text(
                            stringResource(R.string.sw_field_brief),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            member.brief,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    } else {
                        Text(
                            stringResource(R.string.sw_brief_empty),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    result?.error?.takeIf { it.isNotBlank() }?.let { error ->
                        Text(
                            error,
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(
                            onClick = onEdit,
                            label = { Text(stringResource(R.string.sw_edit_agent), fontSize = 11.sp) },
                            leadingIcon = { Icon(Icons.Default.Tune, null, Modifier.size(14.dp)) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(if (expanded) 12.dp else 10.dp))
        }
    }
}

@Composable
private fun RoleBadge(member: SwarmMember) {
    val isLead = member.isLead
    Surface(
        color = if (isLead) OrqenEmerald.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(50),
    ) {
        Text(
            stringResource(if (isLead) R.string.sw_role_lead else R.string.sw_role_worker),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            fontSize = 8.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (isLead) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            label,
            modifier = Modifier.width(110.dp),
            fontSize = 10.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            modifier = Modifier.weight(1f),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/* ------------------------------------------------------------------------------------------------
 * Task queue
 * ---------------------------------------------------------------------------------------------- */

@Composable
private fun SwarmTaskRow(task: SwarmTask, progress: SwarmTaskProgress?, memberName: String?) {
    val effective = progress ?: SwarmTaskProgress.QUEUED
    val accent = swarmTaskProgressColor(effective)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).background(accent, CircleShape))
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                task.title.ifBlank { task.id },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(
                    memberName?.takeIf { it.isNotBlank() },
                    swarmTaskProgressLabel(effective),
                    task.owns.takeIf { it.isNotEmpty() }?.joinToString(", "),
                ).joinToString(" · "),
                fontSize = 9.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (effective == SwarmTaskProgress.RUNNING) {
            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = accent)
        } else if (effective == SwarmTaskProgress.DONE) {
            Icon(Icons.Default.Check, null, Modifier.size(13.dp), tint = accent)
        }
    }
}

/* ------------------------------------------------------------------------------------------------
 * Usage
 * ---------------------------------------------------------------------------------------------- */

@Composable
private fun SwarmUsageCard(usage: SwarmTeamUsage) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.sw_usage_title), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SwarmMetric(
                    icon = Icons.Default.Memory,
                    value = formatCompactTokens(usage.totalInputTokens),
                    label = stringResource(R.string.sw_usage_input),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
                SwarmMetric(
                    icon = Icons.Default.Memory,
                    value = formatCompactTokens(usage.totalOutputTokens),
                    label = stringResource(R.string.sw_usage_output),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
                SwarmMetric(
                    icon = Icons.Default.Groups,
                    value = usage.agents.size.toString(),
                    label = stringResource(R.string.sw_usage_agents),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/* ------------------------------------------------------------------------------------------------
 * Small building blocks
 * ---------------------------------------------------------------------------------------------- */

@Composable
private fun SectionHeader(
    icon: ImageVector,
    title: String,
    trailing: String? = null,
) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = OrqenEmerald)
        Spacer(Modifier.width(7.dp))
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
        if (trailing != null) {
            Text(trailing, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SwarmEmptyCard(title: String, body: String, actionLabel: String, onAction: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Default.Hub, contentDescription = null, tint = OrqenEmerald, modifier = Modifier.size(34.dp))
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(
                body,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
private fun SwarmNoticeCard(
    icon: ImageVector,
    title: String,
    body: String,
    tint: Color,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = tint.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f)),
    ) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp, color = tint)
                Text(body, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

/* ------------------------------------------------------------------------------------------------
 * Per-agent editor
 * ---------------------------------------------------------------------------------------------- */

/**
 * Edits one agent without touching the rest of the team.
 *
 * Only fields the swarm really consumes are exposed; the model list is the same one the team sheet
 * uses, so an agent can never be pointed at a model the app cannot reach.
 */
@Composable
private fun SwarmMemberEditorDialog(
    member: SwarmMember,
    models: List<SwarmModelChoice>,
    onDismiss: () -> Unit,
    onSave: (SwarmMember) -> Unit,
) {
    var name by rememberSaveable(member.id) { mutableStateOf(member.name) }
    var brief by rememberSaveable(member.id) { mutableStateOf(member.brief) }
    var model by rememberSaveable(member.id) { mutableStateOf(member.model) }
    var providerLabel by rememberSaveable(member.id) { mutableStateOf(member.providerLabel) }
    var providerKind by rememberSaveable(member.id) { mutableStateOf(member.providerKind) }
    var workRole by rememberSaveable(member.id) { mutableStateOf(member.workRole.name) }
    var timeoutMinutes by rememberSaveable(member.id) {
        mutableStateOf((member.timeoutMillis / 60_000L).takeIf { it > 0L }?.toString().orEmpty())
    }
    var attempts by rememberSaveable(member.id) { mutableStateOf(member.maxAttempts.toString()) }
    val choices = remember(models) { models.filter { it.model.isNotBlank() } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.sw_editor_title, member.name.ifBlank { member.model }),
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
            )
        },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.sw_field_name), fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (choices.isNotEmpty()) {
                    Text(
                        stringResource(R.string.sw_field_model),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        choices.forEach { choice ->
                            FilterChip(
                                selected = choice.model == model && choice.providerKind == providerKind,
                                onClick = {
                                    model = choice.model
                                    providerLabel = choice.providerLabel
                                    providerKind = choice.providerKind
                                },
                                label = {
                                    Text(
                                        "${choice.providerLabel} · ${choice.model.substringAfterLast('/')}",
                                        fontSize = 9.5.sp,
                                        maxLines = 1,
                                    )
                                },
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.sw_field_role),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SwarmWorkRole.entries.forEach { role ->
                        FilterChip(
                            selected = workRole == role.name,
                            onClick = { workRole = role.name },
                            label = { Text(role.displayName, fontSize = 9.5.sp) },
                        )
                    }
                }
                OutlinedTextField(
                    value = brief,
                    onValueChange = { brief = it },
                    label = { Text(stringResource(R.string.sw_field_brief), fontSize = 11.sp) },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = timeoutMinutes,
                        onValueChange = { timeoutMinutes = it.filter(Char::isDigit).take(4) },
                        label = { Text(stringResource(R.string.sw_field_timeout_minutes), fontSize = 10.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = attempts,
                        onValueChange = { attempts = it.filter(Char::isDigit).take(2) },
                        label = { Text(stringResource(R.string.sw_field_attempts), fontSize = 10.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    stringResource(R.string.sw_editor_note),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        member.copy(
                            name = name.trim().ifBlank { member.name },
                            brief = brief,
                            model = model,
                            providerLabel = providerLabel,
                            providerKind = providerKind,
                            workRole = SwarmWorkRole.entries.firstOrNull { it.name == workRole } ?: member.workRole,
                            timeoutMillis = timeoutMinutes.toLongOrNull()
                                ?.times(60_000L)
                                ?.coerceAtLeast(0L)
                                ?: 0L,
                            maxAttempts = attempts.toIntOrNull()
                                ?.coerceIn(1, 5)
                                ?: SwarmMember.DEFAULT_MAX_ATTEMPTS,
                        ),
                    )
                },
            ) { Text(stringResource(R.string.sw_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/* ------------------------------------------------------------------------------------------------
 * Labels, colours and the shared clock
 * ---------------------------------------------------------------------------------------------- */

/** Ticks once a second while the panel is on screen so live timers stay honest. */
@Composable
private fun rememberSwarmClock(intervalMillis: Long = 1_000L): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(intervalMillis) {
        while (true) {
            delay(intervalMillis)
            now = System.currentTimeMillis()
        }
    }
    return now
}

private fun swarmElapsedLabel(startedAtMillis: Long?, nowMillis: Long): String {
    if (startedAtMillis == null || startedAtMillis <= 0L) return "0s"
    return formatDurationShort((nowMillis - startedAtMillis).coerceAtLeast(0L))
}

@Composable
private fun swarmRunStatusLabel(status: SwarmRunStatus): String = stringResource(
    when (status) {
        SwarmRunStatus.IDLE -> R.string.sw_status_idle
        SwarmRunStatus.PLANNING -> R.string.sw_status_planning
        SwarmRunStatus.RUNNING -> R.string.sw_status_running
        SwarmRunStatus.MERGING -> R.string.sw_status_merging
        SwarmRunStatus.COMPLETED -> R.string.sw_status_completed
        SwarmRunStatus.FAILED -> R.string.sw_status_failed
        SwarmRunStatus.CANCELLED -> R.string.sw_status_cancelled
    },
)

@Composable
private fun swarmWorkerStatusLabel(status: SwarmWorkerStatus?, runStatus: SwarmRunStatus?): String {
    if (status == null) {
        return when (runStatus) {
            SwarmRunStatus.PLANNING -> stringResource(R.string.sw_status_planning)
            SwarmRunStatus.MERGING -> stringResource(R.string.sw_status_merging)
            null, SwarmRunStatus.IDLE -> stringResource(R.string.sw_status_idle)
            else -> stringResource(R.string.sw_status_done)
        }
    }
    return stringResource(
        when (status) {
            SwarmWorkerStatus.PENDING -> R.string.sw_worker_pending
            SwarmWorkerStatus.RUNNING -> R.string.sw_worker_running
            SwarmWorkerStatus.COMPLETED -> R.string.sw_worker_completed
            SwarmWorkerStatus.FAILED -> R.string.sw_worker_failed
            SwarmWorkerStatus.CANCELLED -> R.string.sw_worker_cancelled
        },
    )
}

@Composable
private fun swarmTaskProgressLabel(progress: SwarmTaskProgress): String = stringResource(
    when (progress) {
        SwarmTaskProgress.QUEUED -> R.string.sw_task_queued
        SwarmTaskProgress.RUNNING -> R.string.sw_task_running
        SwarmTaskProgress.DONE -> R.string.sw_task_done
        SwarmTaskProgress.FAILED -> R.string.sw_task_failed
    },
)

private fun swarmRunStatusColor(status: SwarmRunStatus, isLive: Boolean): Color = when {
    isLive -> OrqenEmerald
    status == SwarmRunStatus.COMPLETED -> OrqenEmerald
    status == SwarmRunStatus.FAILED -> Color(0xFFEF4444)
    status == SwarmRunStatus.CANCELLED -> Color(0xFFF97316)
    status == SwarmRunStatus.MERGING || status == SwarmRunStatus.PLANNING -> Color(0xFFEAB308)
    else -> Color(0xFF9CA3AF)
}

private fun swarmWorkerStatusColor(status: SwarmWorkerStatus?, isLead: Boolean): Color = when (status) {
    SwarmWorkerStatus.RUNNING -> OrqenEmerald
    SwarmWorkerStatus.COMPLETED -> Color(0xFF22C55E)
    SwarmWorkerStatus.FAILED -> Color(0xFFEF4444)
    SwarmWorkerStatus.CANCELLED -> Color(0xFFF97316)
    SwarmWorkerStatus.PENDING -> Color(0xFFEAB308)
    null -> if (isLead) OrqenEmerald else Color(0xFF9CA3AF)
}

private fun swarmTaskProgressColor(progress: SwarmTaskProgress): Color = when (progress) {
    SwarmTaskProgress.QUEUED -> Color(0xFF9CA3AF)
    SwarmTaskProgress.RUNNING -> OrqenEmerald
    SwarmTaskProgress.DONE -> Color(0xFF22C55E)
    SwarmTaskProgress.FAILED -> Color(0xFFEF4444)
}
