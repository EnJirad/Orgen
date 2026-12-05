package com.orqen.harness.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orqen.harness.R
import com.orqen.harness.model.ActivityItem
import com.orqen.harness.ui.theme.OrqenEmerald

/** Coarse phase of a running task, derived from the newest activity items. */
enum class ActivityPhaseKind { THINKING, ANALYZING, READING, WRITING, COMMAND, TOOL, CHECKING, TESTING, STOPPED, DONE }

/**
 * Classifies activity text into a phase.
 *
 * This reads only what the runtime already reports (tool names, file paths, commands). It never
 * infers or displays the model's private reasoning.
 */
object ActivityPhasePolicy {

    fun classify(title: String, detail: String, isCommand: Boolean = false): ActivityPhaseKind {
        val text = "$title $detail".lowercase()
        return when {
            text.contains("stopped") -> ActivityPhaseKind.STOPPED
            isCommand || text.contains("command") || text.contains("terminal") -> ActivityPhaseKind.COMMAND
            text.contains("test") -> ActivityPhaseKind.TESTING
            text.contains("build") || text.contains("compile") || text.contains("gradle") -> ActivityPhaseKind.TESTING
            text.contains("error") || text.contains("fix") || text.contains("verif") -> ActivityPhaseKind.CHECKING
            text.contains("write") || text.contains("edit") || text.contains("create") || text.contains("patch") -> ActivityPhaseKind.WRITING
            text.contains("read") || text.contains("open") || text.contains("view") || text.contains("list") -> ActivityPhaseKind.READING
            text.contains("think") || text.contains("plan") || text.contains("analy") || text.contains("understand") -> ActivityPhaseKind.ANALYZING
            title.isNotBlank() -> ActivityPhaseKind.TOOL
            else -> ActivityPhaseKind.ANALYZING
        }
    }

    /** Phase of the whole card: the newest unfinished item wins, else the newest item. */
    fun forCard(items: List<ActivityItem>, isRunning: Boolean): ActivityPhaseKind {
        if (items.isEmpty()) return ActivityPhaseKind.THINKING
        if (!isRunning) {
            val stopped = items.lastOrNull()?.let { classify(it.title, it.detail, it.isCommand) }
            if (stopped == ActivityPhaseKind.STOPPED) return ActivityPhaseKind.STOPPED
            return ActivityPhaseKind.DONE
        }
        val newest = items.lastOrNull { !it.isComplete } ?: items.last()
        return classify(newest.title, newest.detail, newest.isCommand)
    }
}

/** One agent's slice of the activity card (lead or a worker) in swarms mode. */
data class ActivityAgentGroup(
    val agentId: String,
    val label: String,
    val items: List<ActivityItem>,
    val isRunning: Boolean = false,
)

/** Compact duration used on the card header. */
internal fun formatActivityDuration(millis: Long): String {
    val totalSeconds = (millis / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return if (minutes > 0) "${minutes}m ${seconds}s" else "${seconds}s"
}

/**
 * The single, collapsible activity card for one task.
 *
 * Replaces the previous stack of per-item rows and separate tool messages: the card is collapsed
 * by default, the header keeps updating with the live phase, and expanding reveals the real
 * runtime events. Rendering is windowed so a long run cannot monopolise the UI thread.
 */
@Composable
fun CollapsibleActivityCard(
    taskId: String,
    items: List<ActivityItem>,
    isRunning: Boolean,
    durationMillis: Long,
    modifier: Modifier = Modifier,
    agentGroups: List<ActivityAgentGroup> = emptyList(),
    expandedByDefault: Boolean = false,
) {
    var expanded by rememberSaveable(taskId) { mutableStateOf(expandedByDefault) }
    val grouped = agentGroups.isNotEmpty()
    val totalItems = if (grouped) agentGroups.sumOf { it.items.size } else items.size
    val phase = ActivityPhasePolicy.forCard(if (grouped) agentGroups.flatMap { it.items } else items, isRunning)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 1.8.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(
                                color = if (phase == ActivityPhaseKind.STOPPED) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    OrqenEmerald
                                },
                                shape = CircleShape,
                            ),
                    )
                }
                Text(
                    text = phaseLabel(phase),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.activity_summary_line, totalItems, formatActivityDuration(durationMillis)),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(
                        if (expanded) R.string.activity_collapse else R.string.activity_expand,
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    if (grouped) {
                        agentGroups.forEach { group ->
                            AgentActivitySection(group)
                        }
                    } else {
                        ActivityEventList(taskId = taskId, items = items, isRunning = isRunning)
                    }
                    Text(
                        text = stringResource(R.string.activity_no_cot_note),
                        fontSize = 9.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentActivitySection(group: ActivityAgentGroup) {
    var open by rememberSaveable(group.agentId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { open = !open }
                .padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier
                    .size(6.dp)
                    .background(
                        if (group.isRunning) MaterialTheme.colorScheme.primary else OrqenEmerald,
                        CircleShape,
                    ),
            )
            Text(
                group.label,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                group.items.size.toString(),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                imageVector = if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
        AnimatedVisibility(visible = open) {
            ActivityEventList(taskId = group.agentId, items = group.items, isRunning = group.isRunning)
        }
    }
}

/**
 * Windowed event list: only a bounded slice is composed, and the window grows on demand, so a run
 * with hundreds of tool calls stays responsive.
 */
@Composable
private fun ActivityEventList(taskId: String, items: List<ActivityItem>, isRunning: Boolean) {
    var window by rememberSaveable(taskId) { mutableStateOf(INITIAL_ACTIVITY_WINDOW) }
    val visible = if (items.size <= window) items else items.takeLast(window)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (items.size > window) {
            TextButton(onClick = { window += ACTIVITY_WINDOW_STEP }) {
                Text(
                    stringResource(R.string.activity_show_earlier, items.size - window),
                    fontSize = 11.sp,
                )
            }
        }
        visible.forEach { item ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier
                        .padding(top = 5.dp)
                        .size(5.dp)
                        .background(
                            if (item.isComplete) OrqenEmerald else MaterialTheme.colorScheme.primary,
                            CircleShape,
                        ),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.detail.isNotBlank()) {
                        Text(
                            text = item.detail,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (isRunning && visible.isEmpty()) {
            Text(
                stringResource(R.string.ws_activity_analyzing_request),
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun phaseLabel(phase: ActivityPhaseKind): String = when (phase) {
    ActivityPhaseKind.THINKING -> stringResource(R.string.activity_phase_thinking)
    ActivityPhaseKind.ANALYZING -> stringResource(R.string.activity_phase_analyzing)
    ActivityPhaseKind.READING -> stringResource(R.string.activity_phase_reading)
    ActivityPhaseKind.WRITING -> stringResource(R.string.activity_phase_writing)
    ActivityPhaseKind.COMMAND -> stringResource(R.string.activity_phase_command)
    ActivityPhaseKind.TOOL -> stringResource(R.string.activity_phase_tool)
    ActivityPhaseKind.CHECKING -> stringResource(R.string.activity_phase_checking)
    ActivityPhaseKind.TESTING -> stringResource(R.string.activity_phase_testing)
    ActivityPhaseKind.STOPPED -> stringResource(R.string.ws_task_stopped)
    ActivityPhaseKind.DONE -> stringResource(R.string.activity_phase_done)
}

private const val INITIAL_ACTIVITY_WINDOW = 20
private const val ACTIVITY_WINDOW_STEP = 40
