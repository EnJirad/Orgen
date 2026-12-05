package com.orqen.harness.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orqen.harness.R
import com.orqen.harness.swarm.SwarmBudget
import com.orqen.harness.swarm.SwarmCapabilities
import com.orqen.harness.swarm.SwarmConfig
import com.orqen.harness.swarm.SwarmConfigEditor
import com.orqen.harness.swarm.SwarmMember
import com.orqen.harness.swarm.SwarmModelMode
import com.orqen.harness.swarm.SwarmRole
import com.orqen.harness.swarm.SwarmTaskAssignment

/** A provider/model pair the sheet may assign to a swarm member. */
data class SwarmModelChoice(
    val providerLabel: String,
    val providerKind: String,
    val model: String,
)

/**
 * Team setup for Swarms mode.
 *
 * Everything here is real settings state: the lead, the worker count, each worker's model and
 * brief, the concurrency ceiling and the budget. The capability banner states plainly how much
 * parallelism the chosen runtimes can actually deliver, so nobody is promised fake concurrency.
 */
@Composable
fun SwarmSettingsDialog(
    config: SwarmConfig,
    models: List<SwarmModelChoice>,
    providerSupported: Boolean,
    onDismiss: () -> Unit,
    onSave: (SwarmConfig) -> Unit,
) {
    var draft by remember(config.chatId) { mutableStateOf(config) }
    val choices = remember(models) { models.filter { it.model.isNotBlank() } }
    val template = choices.firstOrNull()

    val effectiveParallelism = SwarmCapabilities.effectiveParallelism(
        draft.members,
        draft.budget.maxParallelism,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.swarm_settings_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.swarm_enabled),
                        modifier = Modifier.weight(1f),
                        fontSize = 13.sp,
                    )
                    Switch(
                        checked = draft.enabled,
                        onCheckedChange = { enabled ->
                            draft = if (enabled && draft.members.isEmpty() && template != null) {
                                SwarmConfigEditor.withWorkerCount(
                                    draft.copy(enabled = true),
                                    workerCount = 2,
                                    template = SwarmMember(
                                        role = SwarmRole.WORKER,
                                        name = template.model.substringAfterLast('/'),
                                        providerLabel = template.providerLabel,
                                        providerKind = template.providerKind,
                                        model = template.model,
                                    ),
                                )
                            } else {
                                draft.copy(enabled = enabled)
                            }
                        },
                    )
                }

                if (!providerSupported) {
                    Text(
                        stringResource(R.string.swarm_provider_unavailable),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                // How the team is divided.
                Text(stringResource(R.string.swarm_assignment), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = draft.assignment == SwarmTaskAssignment.LEAD_PLANNED,
                        onClick = { draft = draft.copy(assignment = SwarmTaskAssignment.LEAD_PLANNED) },
                        label = { Text(stringResource(R.string.swarm_assignment_lead), fontSize = 11.sp) },
                    )
                    FilterChip(
                        selected = draft.assignment == SwarmTaskAssignment.USER_DEFINED,
                        onClick = { draft = draft.copy(assignment = SwarmTaskAssignment.USER_DEFINED) },
                        label = { Text(stringResource(R.string.swarm_assignment_user), fontSize = 11.sp) },
                    )
                }

                // Model strategy.
                Text(stringResource(R.string.swarm_model_mode), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = draft.modelMode == SwarmModelMode.SHARED,
                        onClick = {
                            val shared = draft.members.firstOrNull()?.model
                            draft = if (shared != null) {
                                draft.copy(
                                    modelMode = SwarmModelMode.SHARED,
                                    members = draft.members.map { it.copy(model = shared) },
                                )
                            } else {
                                draft.copy(modelMode = SwarmModelMode.SHARED)
                            }
                        },
                        label = { Text(stringResource(R.string.swarm_model_shared), fontSize = 11.sp) },
                    )
                    FilterChip(
                        selected = draft.modelMode == SwarmModelMode.PER_WORKER,
                        onClick = { draft = draft.copy(modelMode = SwarmModelMode.PER_WORKER) },
                        label = { Text(stringResource(R.string.swarm_model_per_worker), fontSize = 11.sp) },
                    )
                }

                // Worker count.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.swarm_worker_count),
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                    )
                    IconButton(
                        onClick = {
                            if (draft.workerCount > 1 && template != null) {
                                draft = SwarmConfigEditor.withWorkerCount(
                                    draft,
                                    workerCount = draft.workerCount - 1,
                                    template = draft.workers.lastOrNull() ?: SwarmMember(
                                        role = SwarmRole.WORKER,
                                        name = template.model,
                                        providerLabel = template.providerLabel,
                                        providerKind = template.providerKind,
                                        model = template.model,
                                    ),
                                )
                            }
                        },
                        enabled = draft.workerCount > 1,
                    ) { Icon(Icons.Default.Remove, null, Modifier.size(16.dp)) }
                    Text(draft.workerCount.toString(), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    IconButton(
                        onClick = {
                            if (draft.workerCount < SwarmBudget.MAX_PARALLELISM && template != null) {
                                draft = SwarmConfigEditor.withWorkerCount(
                                    draft,
                                    workerCount = draft.workerCount + 1,
                                    template = SwarmMember(
                                        role = SwarmRole.WORKER,
                                        name = template.model,
                                        providerLabel = template.providerLabel,
                                        providerKind = template.providerKind,
                                        model = template.model,
                                    ),
                                )
                            }
                        },
                        enabled = draft.workerCount < SwarmBudget.MAX_PARALLELISM && template != null,
                    ) { Icon(Icons.Default.Add, null, Modifier.size(16.dp)) }
                }

                // Members: lead + workers, each with its own model.
                draft.members.forEach { member ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = member.id == draft.leadMemberId || (draft.leadMemberId == null && member.isLead),
                            onClick = {
                                draft = draft.copy(
                                    leadMemberId = member.id,
                                    members = draft.members.map {
                                        it.copy(
                                            role = when {
                                                it.id == member.id -> SwarmRole.LEAD
                                                else -> SwarmRole.WORKER
                                            },
                                        )
                                    },
                                )
                            },
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (member.isLead) {
                                    stringResource(R.string.swarm_lead_agent)
                                } else {
                                    stringResource(R.string.swarm_worker_agent, member.name)
                                },
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            if (draft.modelMode == SwarmModelMode.PER_WORKER && choices.isNotEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    choices.take(4).forEach { choice ->
                                        AssistChip(
                                            onClick = {
                                                draft = draft.copy(
                                                    members = draft.members.map {
                                                        if (it.id == member.id) {
                                                            it.copy(
                                                                model = choice.model,
                                                                providerLabel = choice.providerLabel,
                                                                providerKind = choice.providerKind,
                                                            )
                                                        } else {
                                                            it
                                                        }
                                                    },
                                                )
                                            },
                                            label = {
                                                Text(choice.model.substringAfterLast('/'), fontSize = 9.5.sp, maxLines = 1)
                                            },
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    member.model.ifBlank { stringResource(R.string.swarm_model_unset) },
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                // Concurrency, honestly labelled.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.swarm_parallelism, effectiveParallelism),
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                    )
                    IconButton(
                        onClick = {
                            draft = draft.copy(
                                budget = draft.budget.copy(
                                    maxParallelism = (draft.budget.maxParallelism - 1).coerceAtLeast(1),
                                ),
                            )
                        },
                        enabled = draft.budget.maxParallelism > 1,
                    ) { Icon(Icons.Default.Remove, null, Modifier.size(16.dp)) }
                    Text(draft.budget.maxParallelism.toString(), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    IconButton(
                        onClick = {
                            draft = draft.copy(
                                budget = draft.budget.copy(
                                    maxParallelism = (draft.budget.maxParallelism + 1)
                                        .coerceAtMost(SwarmBudget.MAX_PARALLELISM),
                                ),
                            )
                        },
                        enabled = draft.budget.maxParallelism < SwarmBudget.MAX_PARALLELISM,
                    ) { Icon(Icons.Default.Add, null, Modifier.size(16.dp)) }
                }
                if (effectiveParallelism < draft.budget.maxParallelism) {
                    Text(
                        stringResource(R.string.swarm_parallelism_limited, effectiveParallelism),
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                // Budgets.
                var tokenBudget by remember(draft.chatId) {
                    mutableStateOf(draft.budget.maxTokenBudget?.toString().orEmpty())
                }
                OutlinedTextField(
                    value = tokenBudget,
                    onValueChange = { value ->
                        tokenBudget = value.filter(Char::isDigit)
                        draft = draft.copy(
                            budget = draft.budget.copy(
                                maxTokenBudget = tokenBudget.toLongOrNull(),
                            ),
                        )
                    },
                    label = { Text(stringResource(R.string.swarm_token_budget), fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                var costBudget by remember(draft.chatId) {
                    mutableStateOf(draft.budget.maxCostUsdBudget?.toString().orEmpty())
                }
                OutlinedTextField(
                    value = costBudget,
                    onValueChange = { value ->
                        costBudget = value.filter { it.isDigit() || it == '.' }
                        draft = draft.copy(
                            budget = draft.budget.copy(
                                maxCostUsdBudget = costBudget.toDoubleOrNull(),
                            ),
                        )
                    },
                    label = { Text(stringResource(R.string.swarm_cost_budget), fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.swarm_budget_note),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(SwarmConfigEditor.normalize(draft)) }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** Small chip above the composer showing the team size and letting the user leave swarms mode. */
@Composable
fun SwarmStatusChip(
    workerCount: Int,
    running: Boolean,
    onOpenSettings: () -> Unit,
    onDisable: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AssistChip(
        modifier = modifier,
        onClick = onOpenSettings,
        leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(13.dp)) },
        label = {
            Text(
                text = if (running) {
                    stringResource(R.string.swarm_chip_running, workerCount)
                } else {
                    stringResource(R.string.swarm_chip_idle, workerCount)
                },
                fontSize = 10.5.sp,
            )
        },
        trailingIcon = {
            IconButton(onClick = onDisable, modifier = Modifier.size(18.dp)) {
                Icon(Icons.Default.Remove, stringResource(R.string.swarm_disable), Modifier.size(12.dp))
            }
        },
    )
}
