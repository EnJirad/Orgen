package com.orqen.harness.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orqen.harness.R
import com.orqen.harness.cloud.CloudBuildRecord
import com.orqen.harness.cloud.CloudBuildStatus
import com.orqen.harness.cloud.ProjectRepository
import com.orqen.harness.ui.theme.OrqenEmerald
import androidx.compose.ui.res.stringResource

private fun cloudStatusLabel(status: CloudBuildStatus): Int = when (status) {
    CloudBuildStatus.IDLE -> R.string.cloud_status_idle
    CloudBuildStatus.PREPARING_REPOSITORY -> R.string.cloud_status_preparing_repository
    CloudBuildStatus.PUSHING_CHANGES -> R.string.cloud_status_pushing_changes
    CloudBuildStatus.WAITING_FOR_ACTIONS -> R.string.cloud_status_waiting_for_actions
    CloudBuildStatus.BUILDING_APK -> R.string.cloud_status_building_apk
    CloudBuildStatus.RUNNING_TESTS -> R.string.cloud_status_running_tests
    CloudBuildStatus.DOWNLOADING_APK -> R.string.cloud_status_downloading_apk
    CloudBuildStatus.SUCCEEDED -> R.string.cloud_status_succeeded
    CloudBuildStatus.FAILED -> R.string.cloud_status_failed
    CloudBuildStatus.ANALYZING_ERROR -> R.string.cloud_status_analyzing_error
    CloudBuildStatus.AI_FIXING -> R.string.cloud_status_ai_fixing
    CloudBuildStatus.BLOCKED -> R.string.cloud_status_blocked
}

/**
 * Status text in the language picked in the app. The record carries a stable key
 * and its arguments, so a build that finished in one language is re-rendered
 * correctly when the user switches language (or after a restart).
 */
@Composable
private fun cloudRecordMessage(record: CloudBuildRecord): String? {
    val key = record.messageKey ?: return record.message
    return stringResource(key.stringRes, *record.messageArgs.toTypedArray())
}

@Composable
private fun CloudStatusDot(status: CloudBuildStatus) {
    val color = when (status) {
        CloudBuildStatus.SUCCEEDED -> OrqenEmerald
        CloudBuildStatus.FAILED, CloudBuildStatus.BLOCKED -> MaterialTheme.colorScheme.error
        CloudBuildStatus.ANALYZING_ERROR, CloudBuildStatus.AI_FIXING -> MaterialTheme.colorScheme.tertiary
        CloudBuildStatus.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.primary
    }
    Box(Modifier.size(9.dp).background(color, CircleShape))
}

@Composable
private fun CloudSectionCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

/**
 * Content of the Settings → GitHub Actions Build Only section:
 * account connection, the global build-only toggle, and usage instructions.
 * Per-project builds are triggered automatically by the AI inside each project.
 */
@Composable
fun GitHubBuildSettingsSection(
    state: AppUiState,
    onSetBuildOnly: (Boolean) -> Unit,
    onConnectGitHub: () -> Unit,
    onDisconnectGitHub: () -> Unit,
    onRefreshRepository: () -> Unit = {},
    onShowCreateRepository: () -> Unit = {},
    onStartBuild: () -> Unit = {},
    onCancelBuild: () -> Unit = {},
    onOpenRun: (String) -> Unit = {},
    onInstallApk: () -> Unit = {},
    onDownloadApk: () -> Unit = {},
    onOpenLogs: () -> Unit = {},
    onPushRepository: () -> Unit = {},
    onOpenRepository: () -> Unit = {},
) {
    val connected = state.githubLogin != null && state.githubAuthStatus == GitHubAuthStatus.CONNECTED

    // 1. GitHub Account Connection
    CloudSectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Cloud, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (connected) stringResource(R.string.settings_github_connected_as, state.githubLogin.orEmpty())
                    else stringResource(R.string.settings_github_not_connected),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (connected) state.githubMessage.orEmpty() else stringResource(R.string.settings_github_build_summary),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (connected) {
                OutlinedButton(onClick = onDisconnectGitHub) { Text(stringResource(R.string.cloud_disconnect_github), fontSize = 11.sp) }
            } else {
                Button(onClick = onConnectGitHub) { Text(stringResource(R.string.cloud_connect_github), fontSize = 11.sp) }
            }
        }
    }

    // 2. Global Toggle: Build with GitHub Actions Only
    CloudSectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Build, null, Modifier.size(20.dp), tint = OrqenEmerald)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.cloud_build_only_title), fontWeight = FontWeight.SemiBold)
                Text(
                    stringResource(R.string.cloud_build_only_desc),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = state.githubActionsBuildOnly,
                onCheckedChange = onSetBuildOnly,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.cloud_build_method), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(
                if (state.githubActionsBuildOnly) stringResource(R.string.cloud_build_method_actions)
                else stringResource(R.string.cloud_build_method_local),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (state.githubActionsBuildOnly) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    // 3. Description & How-to Guide
    CloudSectionCard {
        Text(
            stringResource(R.string.cloud_guide_title),
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            stringResource(R.string.cloud_guide_step_1),
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.cloud_guide_step_2),
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.cloud_guide_step_3),
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.cloud_guide_step_4),
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Shows which GitHub repository the open project is linked to.
 *
 * The link is read from the project's own Git remote, so it is shown even when
 * Orqen did not create the repository. Pushing is only offered once the signed-in
 * account has been confirmed to have write access.
 */
@Composable
private fun CloudRepositoryCard(
    repository: ProjectRepository?,
    detected: Boolean,
    canPush: Boolean,
    checking: Boolean,
    pushRunning: Boolean,
    message: String?,
    onRefresh: () -> Unit,
    onCreate: () -> Unit,
    onPush: () -> Unit,
    onOpen: () -> Unit,
) {
    CloudSectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Storage, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.cloud_repository_title), fontWeight = FontWeight.SemiBold)
                Text(
                    repository?.let { stringResource(R.string.cloud_repository_connected, it.fullName) }
                        ?: stringResource(R.string.cloud_repository_none),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (repository != null && detected) {
                    Text(
                        stringResource(R.string.cloud_repository_linked_badge),
                        fontSize = 10.sp,
                        color = OrqenEmerald,
                    )
                }
            }
            if (checking) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                OutlinedButton(onClick = onRefresh) { Text(stringResource(R.string.cloud_refresh), fontSize = 11.sp) }
            }
        }
        if (repository != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.cloud_repository_branch), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(repository.defaultBranch, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.cloud_repository_last_commit), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(repository.lastPushedSha?.take(7) ?: "—", fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onPush, enabled = canPush && !pushRunning, modifier = Modifier.weight(1f)) {
                    if (pushRunning) {
                        CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(7.dp))
                    } else {
                        Icon(Icons.Default.Cloud, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(7.dp))
                    }
                    Text(stringResource(R.string.cloud_repository_push), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(onClick = onOpen) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.cloud_repository_open), fontSize = 11.sp)
                }
            }
        } else if (checking) {
            Text(
                stringResource(R.string.cloud_repository_detecting),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            OutlinedButton(onClick = onCreate, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.cloud_create_repository), fontSize = 12.sp)
            }
        }
        message?.takeIf(String::isNotBlank)?.let {
            Text(
                it,
                fontSize = 11.sp,
                color = if (repository != null && !canPush) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Compact live status card used in the project workspace and in settings. */
@Composable
fun CloudBuildStatusCard(
    record: CloudBuildRecord,
    onOpenRun: (String) -> Unit,
    onInstall: () -> Unit,
    onDownload: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    CloudSectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CloudStatusDot(record.status)
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(cloudStatusLabel(record.status)), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                cloudRecordMessage(record)?.let {
                    Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (record.status.isActive) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }
        if (record.status.isActive) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        if (record.status == CloudBuildStatus.SUCCEEDED && record.apkPath != null) {
            CloudApkSummary(record)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onInstall, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.InstallMobile, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.cloud_install_apk), fontSize = 12.sp)
                }
                OutlinedButton(onClick = onDownload, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Download, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.cloud_download_apk), fontSize = 12.sp)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            record.runHtmlUrl?.takeIf { it.isNotBlank() }?.let { url ->
                TextButton(onClick = { onOpenRun(url) }) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.cloud_open_run), fontSize = 11.sp)
                }
            }
            if (record.logTail.isNotBlank() || record.logFile != null) {
                TextButton(onClick = onOpenLogs) {
                    Text(stringResource(R.string.cloud_view_logs), fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun CloudApkSummary(record: CloudBuildRecord) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        record.runNumber?.let { build ->
            Text(stringResource(R.string.cloud_result_build_number, build), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        record.headSha?.let { sha ->
            Text(stringResource(R.string.cloud_result_commit, sha.take(7)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace)
        }
    }
    record.apkSizeBytes?.let { bytes ->
        Text(
            stringResource(R.string.cloud_result_size, formatCloudBuildBytes(bytes)),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (record.apkSha256 != null) {
        Text(stringResource(R.string.cloud_result_verified), fontSize = 11.sp, color = OrqenEmerald, fontWeight = FontWeight.Medium)
    }
}

/** The dedicated build result card posted into the project chat. */
@Composable
fun CloudBuildChatResultCard(
    record: CloudBuildRecord,
    onInstall: () -> Unit,
    onDownload: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenRun: (String) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = OrqenEmerald.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, OrqenEmerald.copy(alpha = 0.4f)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CheckCircle, null, Modifier.size(20.dp), tint = OrqenEmerald)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.cloud_result_title), fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                record.runNumber?.let {
                    Text(stringResource(R.string.cloud_result_build_number, it), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                record.headSha?.let {
                    Text(stringResource(R.string.cloud_result_commit, it.take(7)), fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                record.apkSizeBytes?.let {
                    Text(stringResource(R.string.cloud_result_size, formatCloudBuildBytes(it)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val duration = record.finishedAtMillis?.let { finish ->
                    record.startedAtMillis?.let { start -> (finish - start).coerceAtLeast(0L) / 1_000L }
                }
                duration?.let {
                    Text(stringResource(R.string.cloud_result_duration, formatCloudBuildDuration(it)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (record.apkSha256 != null) {
                Text(stringResource(R.string.cloud_result_verified), fontSize = 10.sp, color = OrqenEmerald)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onInstall, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.InstallMobile, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.cloud_install_apk), fontSize = 12.sp)
                }
                OutlinedButton(onClick = onDownload, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Download, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.cloud_download_apk), fontSize = 12.sp)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onOpenLogs) { Text(stringResource(R.string.cloud_view_logs), fontSize = 11.sp) }
                record.runHtmlUrl?.takeIf(String::isNotBlank)?.let { url ->
                    TextButton(onClick = { onOpenRun(url) }) { Text(stringResource(R.string.cloud_open_run), fontSize = 11.sp) }
                }
            }
        }
    }
}

/**
 * Shown in chat when an AI turn completed its code edits and is waiting on Cloud Build APK,
 * and the Cloud Build failed. Never claims task completion; gives failure details + Retry button.
 */
@Composable
fun CloudBuildFailedRetryCard(
    failureMessage: String,
    onRetry: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.ErrorOutline, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.cloud_build_failed_title),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 14.sp,
                )
            }
            Text(
                failureMessage,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Button(onClick = onRetry, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(11.dp)) {
                Icon(Icons.Default.Refresh, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.cloud_start_build), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** Explains why GitHub must be connected before cloud builds can be enabled. */
@Composable
fun CloudBuildConnectDialog(
    onConnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cloud_connect_dialog_title)) },
        text = { Text(stringResource(R.string.cloud_connect_dialog_body)) },
        confirmButton = {
            Button(onClick = onConnect) { Text(stringResource(R.string.cloud_connect_github)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cloud_cancel)) }
        },
    )
}

/** Repository name + visibility dialog shown when a project has no GitHub remote. */
@Composable
fun CreateCloudRepositoryDialog(
    suggestedName: String,
    busy: Boolean,
    errorMessage: String?,
    onCreate: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(suggestedName) { mutableStateOf(suggestedName) }
    var private by rememberSaveable { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.cloud_repository_create_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.cloud_repository_create_body), fontSize = 13.sp)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.cloud_repository_name)) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.cloud_repository_visibility), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VisibilityChoice(
                        label = stringResource(R.string.cloud_repository_private),
                        selected = private,
                        enabled = !busy,
                        onClick = { private = true },
                        modifier = Modifier.weight(1f),
                    )
                    VisibilityChoice(
                        label = stringResource(R.string.cloud_repository_public),
                        selected = !private,
                        enabled = !busy,
                        onClick = { private = false },
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(stringResource(R.string.cloud_repository_default_branch), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                errorMessage?.let {
                    Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.cloud_creating_repository), fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name, private) },
                enabled = !busy && name.isNotBlank(),
            ) { Text(stringResource(R.string.cloud_create_repository)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cloud_cancel)) }
        },
    )
}

@Composable
private fun VisibilityChoice(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) OrqenEmerald.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) OrqenEmerald else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            label,
            Modifier.padding(vertical = 10.dp),
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/** Full build log dialog opened from the workspace and the chat card. */
@Composable
fun CloudBuildLogDialog(
    record: CloudBuildRecord,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cloud_build_logs_title)) },
        text = {
            Column(Modifier.height(320.dp)) {
                Text(
                    record.logTail.ifBlank { record.message.orEmpty() },
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cloud_close)) }
        },
    )
}

/** Compact build-method indicator for the project workspace header. */
@Composable
fun CloudBuildMethodBadge(state: AppUiState) {
    val active = state.cloudBuildRunning || state.cloudBuild?.status?.isActive == true
    val repositoryName = state.cloudRepository?.fullName?.takeIf { state.githubActionsBuildOnly }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (state.githubActionsBuildOnly) Icons.Default.Cloud else Icons.Default.Build,
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = if (state.githubActionsBuildOnly) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = listOfNotNull(
                repositoryName,
                if (state.githubActionsBuildOnly) {
                    if (active) stringResource(R.string.cloud_status_building_apk) else stringResource(R.string.cloud_build_method_actions)
                } else {
                    stringResource(R.string.cloud_build_method_local)
                },
            ).joinToString(" · "),
            fontSize = 10.sp,
            color = if (state.githubActionsBuildOnly) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun formatCloudBuildBytes(bytes: Long): String = when {
    bytes >= 1_048_576L -> "%.1f MB".format(bytes / 1_048_576.0)
    bytes >= 1_024L -> "%.1f KB".format(bytes / 1_024.0)
    else -> "$bytes B"
}

private fun formatCloudBuildDuration(seconds: Long): String = when {
    seconds >= 3_600L -> "%dh %dm".format(seconds / 3_600L, (seconds % 3_600L) / 60L)
    seconds >= 60L -> "%dm %ds".format(seconds / 60L, seconds % 60L)
    else -> "${seconds}s"
}

/**
 * Permanent Top App Bar Android APK Build Manager button + anchored popup.
 *
 * - Always displays the real Android robot vector icon on the top-right of the Top App Bar,
 *   even when no project is open or no build history exists.
 * - Shows a spinning ring AROUND the Android icon during Build, Error Analysis, AI Auto-Fix,
 *   and Rebuild; stops animation when idle or APK is ready.
 * - Opens an anchored DropdownMenu directly below the icon (never fullscreen) showing
 *   per-project APK builds, real status, Build Logs, Download, Install, and Open GitHub Run.
 */
@Composable
fun TopBarApkBuildManager(
    state: AppUiState,
    onBuildNow: (() -> Unit)? = null,
    onCancelBuild: (() -> Unit)? = null,
    onInstallApkPath: (String?) -> Unit,
    onDownloadApkPath: (String?) -> Unit,
    onOpenRun: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var expandedLogProjectId by remember { mutableStateOf<String?>(null) }

    val activeRecord = state.cloudBuild
    val allRecords = remember(state.allCloudBuilds, activeRecord) {
        val merged = linkedMapOf<String, CloudBuildRecord>()
        // Always keep the newest record per project (by updatedAtMillis) so a fresh rebuild
        // immediately supersedes any older failed or stale record.
        (state.allCloudBuilds + listOfNotNull(activeRecord)).forEach { rec ->
            val existing = merged[rec.projectId]
            if (existing == null || rec.updatedAtMillis >= existing.updatedAtMillis) {
                merged[rec.projectId] = rec
            }
        }
        merged.values
            .filter { it.status != CloudBuildStatus.IDLE || !it.apkPath.isNullOrBlank() || it.runId != null }
            .sortedByDescending { it.updatedAtMillis }
    }

    // Focus the Top App Bar icon state strictly on the latest build (active project if open,
    // otherwise the most recently updated project build).
    val latestRecord = remember(state.activeProject?.id, allRecords, activeRecord) {
        val activeProjectId = state.activeProject?.id
        if (activeProjectId != null) {
            allRecords.firstOrNull { it.projectId == activeProjectId } ?: activeRecord
        } else {
            allRecords.firstOrNull()
        }
    }

    val activeStatus = when {
        state.cloudBuildRunning -> state.cloudBuildStatus
        latestRecord != null -> latestRecord.status
        else -> CloudBuildStatus.IDLE
    }
    val isActive = state.cloudBuildRunning || activeStatus.isActive || allRecords.any { it.status.isActive }
    val latestApkVerified = latestRecord?.status == CloudBuildStatus.SUCCEEDED &&
        !latestRecord.apkPath.isNullOrBlank() &&
        java.io.File(latestRecord.apkPath).let { it.isFile && it.length() > 0L }
    val apkReady = !isActive && latestApkVerified
    val isBlockedOrFailed = !isActive && !apkReady &&
        (activeStatus == CloudBuildStatus.BLOCKED || activeStatus == CloudBuildStatus.FAILED)

    val projectNames = remember(state.projects, state.activeProject) {
        buildMap {
            state.projects.forEach { put(it.id, it.name) }
            state.activeProject?.let { put(it.id, it.name) }
        }
    }

    val badgeColor = when {
        isActive -> MaterialTheme.colorScheme.primary
        apkReady -> OrqenEmerald
        isBlockedOrFailed -> MaterialTheme.colorScheme.error
        else -> Color.Transparent
    }

    Box {
        IconButton(onClick = { expanded = !expanded }) {
            Box(
                modifier = Modifier.size(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                // Spinning ring AROUND the upright Android icon while Building / Analyzing / Auto-Fixing
                if (isActive) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(30.dp),
                        strokeWidth = 2.2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Icon(
                    imageVector = Icons.Default.Android,
                    contentDescription = stringResource(R.string.cloud_build_manager_title),
                    tint = when {
                        isActive -> MaterialTheme.colorScheme.primary
                        apkReady -> OrqenEmerald
                        isBlockedOrFailed -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.size(20.dp),
                )
                if (!isActive && badgeColor != Color.Transparent) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(7.dp)
                            .background(badgeColor, CircleShape),
                    )
                }
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier
                .widthIn(min = 310.dp, max = 356.dp)
                .background(MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Header
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Android,
                        contentDescription = null,
                        tint = if (apkReady) OrqenEmerald else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.cloud_build_manager_title),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                        Text(
                            text = stringResource(cloudStatusLabel(activeStatus)),
                            fontSize = 11.sp,
                            color = when {
                                apkReady -> OrqenEmerald
                                isBlockedOrFailed -> MaterialTheme.colorScheme.error
                                isActive -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    IconButton(onClick = { expanded = false }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                }

                if (isActive) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (allRecords.isEmpty()) {
                    Text(
                        text = stringResource(R.string.cloud_build_manager_empty),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    allRecords.forEachIndexed { index, record ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                        }
                        val projectName = projectNames[record.projectId]
                            ?: record.repositoryFullName?.substringAfter('/')
                            ?: record.projectId
                        val recordActive = record.status.isActive || (state.cloudBuildRunning && state.activeProject?.id == record.projectId)
                        val recordReady = record.status == CloudBuildStatus.SUCCEEDED &&
                            !record.apkPath.isNullOrBlank() &&
                            java.io.File(record.apkPath).let { it.isFile && it.length() > 0L }
                        val recordBlocked = record.status == CloudBuildStatus.BLOCKED || record.status == CloudBuildStatus.FAILED
                        val showLogs = expandedLogProjectId == record.projectId || (allRecords.size == 1 && (recordActive || recordBlocked))

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CloudStatusDot(record.status)
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = projectName,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = stringResource(cloudStatusLabel(record.status)),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when {
                                        recordReady -> OrqenEmerald
                                        recordBlocked -> MaterialTheme.colorScheme.error
                                        recordActive -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }

                            val detail = if (state.activeProject?.id == record.projectId && !state.cloudBuildMessage.isNullOrBlank()) {
                                state.cloudBuildMessage
                            } else {
                                cloudRecordMessage(record) ?: record.lastError
                            }
                            if (!detail.isNullOrBlank()) {
                                Text(
                                    text = detail,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = if (recordBlocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            val metaParts = buildList {
                                record.runNumber?.let { add("#$it") }
                                record.headSha?.take(7)?.takeIf { it.isNotBlank() }?.let { add(it) }
                                add(stringResource(R.string.cloud_build_manager_attempts, record.attempt + 1, record.retryBudget + 1))
                            }
                            Text(
                                text = metaParts.joinToString(" · "),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            if (record.repairAttempts.isNotEmpty()) {
                                Text(
                                    text = stringResource(R.string.cloud_build_manager_repair_history, record.repairAttempts.size),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                record.repairAttempts.takeLast(2).forEach { fix ->
                                    Text(
                                        text = "#${fix.attempt}: ${fix.summary}",
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            val logText = if (state.activeProject?.id == record.projectId && state.cloudBuildLogTail.isNotBlank()) {
                                state.cloudBuildLogTail
                            } else {
                                record.logTail.ifBlank { record.lastError.orEmpty() }
                            }
                            if (logText.isNotBlank() && showLogs) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .heightIn(max = 120.dp)
                                            .verticalScroll(rememberScrollState())
                                            .padding(8.dp),
                                    ) {
                                        Text(
                                            text = logText.takeLast(2_000),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            lineHeight = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }

                            if (recordReady) {
                                CloudApkSummary(record)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { expanded = false; onInstallApkPath(record.apkPath) },
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
                                    ) {
                                        Icon(Icons.Default.InstallMobile, null, Modifier.size(15.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(stringResource(R.string.cloud_install_apk), fontSize = 11.sp)
                                    }
                                    OutlinedButton(
                                        onClick = { expanded = false; onDownloadApkPath(record.apkPath) },
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
                                    ) {
                                        Icon(Icons.Default.Download, null, Modifier.size(15.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(stringResource(R.string.cloud_download_apk), fontSize = 11.sp)
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (logText.isNotBlank() && allRecords.size > 1) {
                                    TextButton(
                                        onClick = {
                                            expandedLogProjectId = if (expandedLogProjectId == record.projectId) null else record.projectId
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(stringResource(R.string.cloud_view_logs), fontSize = 11.sp)
                                    }
                                }
                                record.runHtmlUrl?.takeIf { it.isNotBlank() }?.let { url ->
                                    TextButton(
                                        onClick = { onOpenRun(url) },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(13.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.cloud_open_run), fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                // Bottom control row for active project (Build / Cancel)
                if (onBuildNow != null || (isActive && onCancelBuild != null)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (isActive && onCancelBuild != null) {
                            OutlinedButton(
                                onClick = { onCancelBuild() },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(stringResource(R.string.action_cancel), fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                            }
                        } else if (!isActive && onBuildNow != null) {
                            OutlinedButton(
                                onClick = { onBuildNow() },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Default.Refresh, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(stringResource(R.string.cloud_build_now), fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
