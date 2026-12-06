package com.orqen.harness.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.orqen.harness.R

/**
 * Top-right overflow menu for the workspace.
 *
 * Every entry is wired to an existing screen, sheet or persisted setting by the host — there is no
 * decorative item that does nothing when tapped.
 */
@Composable
fun ChatOverflowMenu(
    aiActivityVisible: Boolean,
    swarmsActive: Boolean,
    onChatSettings: () -> Unit,
    onModelsAndProviders: () -> Unit,
    onSwarmSettings: () -> Unit,
    onToggleAiActivity: () -> Unit,
    onContextUsage: () -> Unit,
    onSummaryLanguage: () -> Unit,
    onWorkHistory: () -> Unit,
    onExportChat: () -> Unit,
    permissionMode: com.orqen.harness.runtime.PermissionMode = com.orqen.harness.runtime.PermissionMode.FULL_AUTO,
    permissionModeIsSessionOverride: Boolean = false,
    onSetSessionPermissionMode: (com.orqen.harness.runtime.PermissionMode?) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { open = true }) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = stringResource(R.string.more_options),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.overflow_chat_settings)) },
                leadingIcon = { Icon(Icons.Default.Settings, null) },
                onClick = { open = false; onChatSettings() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.overflow_models_providers)) },
                leadingIcon = { Icon(Icons.Default.SmartToy, null) },
                onClick = { open = false; onModelsAndProviders() },
            )
            HorizontalDivider()
            // The permission mode for this chat only; the global default stays in Settings.
            listOf(
                com.orqen.harness.runtime.PermissionMode.CONFIRM_ALL to R.string.perm_mode_confirm_all,
                com.orqen.harness.runtime.PermissionMode.CONFIRM_RISKY to R.string.perm_mode_confirm_risky,
                com.orqen.harness.runtime.PermissionMode.FULL_AUTO to R.string.perm_mode_full_auto,
                com.orqen.harness.runtime.PermissionMode.FULL_ACCESS to R.string.perm_mode_full_access,
            ).forEach { (mode, label) ->
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    trailingIcon = {
                        if (permissionMode == mode) Icon(Icons.Default.Check, null)
                    },
                    onClick = {
                        open = false
                        onSetSessionPermissionMode(mode)
                    },
                )
            }
            if (permissionModeIsSessionOverride) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.perm_mode_use_default)) },
                    onClick = {
                        open = false
                        onSetSessionPermissionMode(null)
                    },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.overflow_swarm_settings)) },
                leadingIcon = { Icon(Icons.Default.Groups, null) },
                trailingIcon = if (swarmsActive) {
                    { Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary) }
                } else {
                    null
                },
                onClick = { open = false; onSwarmSettings() },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.overflow_ai_activity)) },
                leadingIcon = { Icon(Icons.Default.History, null) },
                trailingIcon = if (aiActivityVisible) {
                    { Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary) }
                } else {
                    null
                },
                onClick = { open = false; onToggleAiActivity() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.overflow_context_usage)) },
                leadingIcon = { Icon(Icons.Default.BarChart, null) },
                onClick = { open = false; onContextUsage() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.overflow_summary_language)) },
                leadingIcon = { Icon(Icons.Default.Translate, null) },
                onClick = { open = false; onSummaryLanguage() },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.overflow_work_history)) },
                leadingIcon = { Icon(Icons.Default.History, null) },
                onClick = { open = false; onWorkHistory() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.overflow_export_chat)) },
                leadingIcon = { Icon(Icons.Default.IosShare, null) },
                onClick = { open = false; onExportChat() },
            )
        }
    }
}
