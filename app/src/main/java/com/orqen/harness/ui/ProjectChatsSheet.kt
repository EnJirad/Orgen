package com.orqen.harness.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.orqen.harness.R
import com.orqen.harness.model.ProjectChat

/** Chats untouched for this long are offered by the "delete old chats" action. */
internal const val CHAT_STALE_AFTER_DAYS = 7
internal const val CHAT_STALE_AFTER_MS = CHAT_STALE_AFTER_DAYS * 24L * 60L * 60L * 1_000L

/**
 * Ids of chats that have not been opened for [staleAfterMs], never including the chat that is
 * currently open. Pure so the "delete old chats" count can be unit-tested without Compose.
 */
internal fun staleChatIds(
    chats: List<ProjectChat>,
    nowMillis: Long,
    activeChatId: String?,
    staleAfterMs: Long = CHAT_STALE_AFTER_MS,
): List<String> = chats.asSequence()
    .filter { it.id != activeChatId }
    .filter { it.updatedAtMillis > 0L && nowMillis - it.updatedAtMillis >= staleAfterMs }
    .map { it.id }
    .toList()

@Composable
internal fun ProjectChatsButton(onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp),
    ) {
        Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.ws_chats), maxLines = 1)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectChatsSheet(
    chats: List<ProjectChat>,
    activeChatId: String?,
    switchingEnabled: Boolean,
    onDismiss: () -> Unit,
    onCreate: () -> Unit,
    onSwitch: (String) -> Unit,
    allowCreate: Boolean = true,
    onDelete: (String) -> Unit = {},
    onDeleteMany: (Set<String>) -> Unit = { ids -> ids.forEach(onDelete) },
    allowDelete: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val stackedActions = configuration.screenWidthDp < 340 || configuration.fontScale >= 1.3f
    val freshnessClock = rememberFreshnessClock()
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var menuOpen by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<ProjectChat?>(null) }
    var pendingBulkDelete by remember { mutableStateOf<List<String>?>(null) }
    var pendingOldChats by remember { mutableStateOf<List<String>?>(null) }

    val deletable = allowDelete && chats.size > 1
    val oldChatIds = remember(chats, activeChatId, freshnessClock) {
        staleChatIds(chats, freshnessClock, activeChatId)
    }
    val orderedChats = remember(chats, activeChatId, selectionMode) {
        if (selectionMode) chats.sortedByDescending { it.updatedAtMillis } else chats.sortedBy { it.id != activeChatId }
    }
    // A chat that disappeared (deleted here or elsewhere) must not stay selected.
    LaunchedEffect(chats) {
        val existing = chats.mapTo(HashSet()) { it.id }
        if (selectedIds.any { it !in existing }) selectedIds = selectedIds.filter { it in existing }
        if (chats.size <= 1) selectionMode = false
    }

    fun toggleSelection(chatId: String) {
        selectedIds = if (chatId in selectedIds) selectedIds - chatId else selectedIds + chatId
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        dragHandle = null,
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            val insets = WindowCompat.getInsetsController(window, view)
            insets.isAppearanceLightStatusBars = colors.background.luminance() > 0.5f
            insets.isAppearanceLightNavigationBars = colors.surface.luminance() > 0.5f
        }
        Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).padding(top = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (selectionMode) {
                        stringResource(R.string.ws_chats_selected_count, selectedIds.size)
                    } else {
                        stringResource(R.string.ws_project_chats)
                    },
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selectionMode) {
                    TextButton(
                        onClick = {
                            selectionMode = false
                            selectedIds = emptyList()
                        },
                    ) { Text(stringResource(R.string.action_cancel)) }
                } else {
                    if (deletable) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.ws_chat_actions),
                                )
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.ws_select_chats)) },
                                    onClick = {
                                        menuOpen = false
                                        selectionMode = true
                                        selectedIds = emptyList()
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(R.string.ws_delete_old_chats, oldChatIds.size),
                                            color = if (oldChatIds.isEmpty()) colors.onSurfaceVariant else colors.error,
                                        )
                                    },
                                    trailingIcon = {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                            tint = if (oldChatIds.isEmpty()) colors.onSurfaceVariant else colors.error,
                                        )
                                    },
                                    enabled = oldChatIds.isNotEmpty() && switchingEnabled,
                                    onClick = {
                                        menuOpen = false
                                        pendingOldChats = oldChatIds
                                    },
                                )
                            }
                        }
                    }
                    if (allowCreate && !stackedActions) {
                        NewProjectChatButton(switchingEnabled, onCreate)
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, stringResource(R.string.action_close))
                }
            }
            if (!selectionMode && allowCreate && stackedActions) {
                NewProjectChatButton(switchingEnabled, onCreate, Modifier.padding(horizontal = 12.dp))
            }
            if (!switchingEnabled) {
                Text(
                    stringResource(R.string.ws_finish_task_before_switch),
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                    style = typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            HorizontalDivider(Modifier.padding(horizontal = 20.dp))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false).selectableGroup(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 12.dp),
            ) {
                items(orderedChats, key = { it.id }) { chat ->
                    val selected = chat.id == activeChatId
                    val checked = chat.id in selectedIds
                    val tier = freshnessTier(chat.updatedAtMillis, freshnessClock)
                    val relative = relativeTimeLabel(context, chat.updatedAtMillis, freshnessClock)
                    val subtitle = if (selected) {
                        stringResource(R.string.ws_current_chat) + " · " + relative
                    } else {
                        relative
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                when {
                                    selectionMode && checked -> colors.error.copy(alpha = 0.10f)
                                    selected -> colors.primary.copy(alpha = 0.10f)
                                    else -> Color.Transparent
                                },
                            )
                            .selectable(
                                selected = if (selectionMode) checked else selected,
                                enabled = if (selectionMode) true else switchingEnabled,
                                role = if (selectionMode) Role.Checkbox else Role.Button,
                                onClick = {
                                    if (selectionMode) toggleSelection(chat.id) else onSwitch(chat.id)
                                },
                            )
                            .heightIn(min = 56.dp)
                            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selectionMode) {
                            Checkbox(checked = checked, onCheckedChange = { toggleSelection(chat.id) })
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                chat.localizedTitle(),
                                style = typography.bodyLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = colors.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(freshnessColor(tier)))
                                Text(
                                    subtitle,
                                    style = typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (selected && !selectionMode) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = colors.primary)
                        }
                        if (allowDelete && !selectionMode) {
                            IconButton(
                                onClick = { pendingDelete = chat },
                                enabled = switchingEnabled,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.ws_delete_chat),
                                    modifier = Modifier.size(18.dp),
                                    tint = if (switchingEnabled) colors.error else colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            if (selectionMode && deletable) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = { pendingBulkDelete = selectedIds },
                        enabled = selectedIds.isNotEmpty() && switchingEnabled,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.error,
                            contentColor = colors.onError,
                        ),
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.ws_delete_selected, selectedIds.size))
                    }
                    TextButton(
                        onClick = { selectedIds = orderedChats.map { it.id }.filter { it != activeChatId } },
                        enabled = switchingEnabled,
                    ) { Text(stringResource(R.string.select_all)) }
                }
            }
        }
    }

    pendingDelete?.let { chat ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.ws_delete_chat_title, chat.localizedTitle())) },
            text = { Text(stringResource(R.string.ws_delete_chat_desc)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        onDelete(chat.id)
                    },
                ) {
                    Text(stringResource(R.string.ws_delete_chat_confirm), color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    pendingBulkDelete?.let { ids ->
        AlertDialog(
            onDismissRequest = { pendingBulkDelete = null },
            title = { Text(stringResource(R.string.ws_delete_selected_title, ids.size)) },
            text = { Text(stringResource(R.string.ws_delete_selected_desc)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingBulkDelete = null
                        selectionMode = false
                        selectedIds = emptyList()
                        onDeleteMany(ids.toSet())
                    },
                ) {
                    Text(stringResource(R.string.ws_delete_chat_confirm), color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingBulkDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    pendingOldChats?.let { ids ->
        AlertDialog(
            onDismissRequest = { pendingOldChats = null },
            title = { Text(stringResource(R.string.ws_delete_old_chats_title, ids.size)) },
            text = { Text(stringResource(R.string.ws_delete_old_chats_desc, CHAT_STALE_AFTER_DAYS)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingOldChats = null
                        onDeleteMany(ids.toSet())
                    },
                ) {
                    Text(stringResource(R.string.ws_delete_chat_confirm), color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingOldChats = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun NewProjectChatButton(enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 10.dp),
    ) {
        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.ws_new_chat))
    }
}
