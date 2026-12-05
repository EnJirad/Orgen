package com.orqen.harness.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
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
import androidx.compose.material.icons.filled.Check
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import android.content.Context
import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orqen.harness.R
import com.orqen.harness.cloud.ApkIconAppearance
import com.orqen.harness.cloud.ApkIconColor
import com.orqen.harness.cloud.ApkIconMotion
import com.orqen.harness.cloud.ApkIdentity
import com.orqen.harness.cloud.CloudBuildRecord
import com.orqen.harness.cloud.CloudBuildStatus
import com.orqen.harness.cloud.LocalBuildPhase
import com.orqen.harness.cloud.ProjectRepository
import com.orqen.harness.cloud.TaskLifecycle
import com.orqen.harness.cloud.TaskLifecycleSignals
import com.orqen.harness.cloud.TaskLifecycleSnapshot
import com.orqen.harness.cloud.TaskLifecycleState
import com.orqen.harness.cloud.TopBarApkPopupContent
import com.orqen.harness.cloud.apkIdentityMatches
import com.orqen.harness.cloud.resolveTopBarApkPopupContent
import com.orqen.harness.runtime.AndroidAppInstaller
import com.orqen.harness.runtime.AndroidBuildPhase
import com.orqen.harness.ui.theme.OrqenEmerald
import androidx.compose.ui.res.stringResource
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun cloudStatusLabel(status: CloudBuildStatus): Int = when (status) {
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
 * Status line for the popup header, derived from the central lifecycle so the header never says
 * "idle" while the agent is writing code or the summary is still being produced.
 */
private fun lifecycleStatusLabelRes(state: TaskLifecycleState, cloudStatus: CloudBuildStatus): Int = when (state) {
    TaskLifecycleState.THINKING -> R.string.cloud_lifecycle_thinking
    TaskLifecycleState.CODING -> R.string.cloud_lifecycle_coding
    TaskLifecycleState.SUMMARIZING -> R.string.cloud_lifecycle_summarizing
    TaskLifecycleState.IDLE -> R.string.cloud_status_idle
    TaskLifecycleState.COMPLETED -> R.string.cloud_status_succeeded
    else -> cloudStatusLabel(cloudStatus)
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

/** Install sync status comparing the APK built in Orqen against what is installed on the device. */
enum class ApkInstallSyncStatus {
    NOT_INSTALLED,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    UNKNOWN,
}

data class ApkVersionSnapshot(
    val packageName: String? = null,
    val builtVersionName: String? = null,
    val builtVersionCode: Long? = null,
    val builtRunNumber: Int? = null,
    val builtCommitSha: String? = null,
    val builtAtMillis: Long? = null,
    val installedOnDevice: Boolean = false,
    val installedVersionName: String? = null,
    val installedVersionCode: Long? = null,
    val installedAtMillis: Long? = null,
    val exactFingerprintMatch: Boolean = false,
    val syncStatus: ApkInstallSyncStatus = ApkInstallSyncStatus.UNKNOWN,
    /** Identity of the APK Orqen built, from the artifact itself. */
    val builtIdentity: ApkIdentity? = null,
    /** Identity of the copy installed on this device. */
    val installedIdentity: ApkIdentity? = null,
    /**
     * True only when package name, version code, version name, signing certificate AND APK
     * fingerprint agree. Timestamps are never used to decide this.
     */
    val identityMatchesInstalled: Boolean = false,
) {
    /** True when the device already runs exactly the APK this record produced. */
    val upToDate: Boolean get() = installedOnDevice && identityMatchesInstalled
}

/**
 * Pure, unit-testable comparison between the latest built APK and the version
 * currently installed on this Android device.
 */
fun resolveApkInstallSyncStatus(
    builtApkExists: Boolean,
    installedOnDevice: Boolean,
    exactFingerprintMatch: Boolean,
    builtVersionCode: Long?,
    installedVersionCode: Long?,
    builtVersionName: String?,
    installedVersionName: String?,
    builtAtMillis: Long?,
    installedAtMillis: Long?,
): ApkInstallSyncStatus {
    if (!builtApkExists) return ApkInstallSyncStatus.UNKNOWN
    if (!installedOnDevice) return ApkInstallSyncStatus.NOT_INSTALLED
    if (exactFingerprintMatch) return ApkInstallSyncStatus.UP_TO_DATE
    if (builtVersionCode != null && installedVersionCode != null) {
        if (builtVersionCode > installedVersionCode) return ApkInstallSyncStatus.UPDATE_AVAILABLE
        if (builtVersionCode < installedVersionCode) return ApkInstallSyncStatus.UP_TO_DATE
    }
    if (!builtVersionName.isNullOrBlank() && !installedVersionName.isNullOrBlank() && builtVersionName != installedVersionName) {
        return ApkInstallSyncStatus.UPDATE_AVAILABLE
    }
    if (installedAtMillis != null && builtAtMillis != null) {
        // If the APK was built AFTER the currently installed app was last updated, it is a newer build.
        return if (builtAtMillis > installedAtMillis + 5_000L) {
            ApkInstallSyncStatus.UPDATE_AVAILABLE
        } else {
            ApkInstallSyncStatus.UP_TO_DATE
        }
    }
    return ApkInstallSyncStatus.UPDATE_AVAILABLE
}

/**
 * Signature certificate SHA-256 of a package / archived APK.
 *
 * The signing certificate is part of the APK's identity: an APK signed by a different key can
 * never be an "update" of the installed app even when package name, version code and version
 * name all agree, so it must be part of the same-version decision.
 */
private fun signatureSha256Of(info: android.content.pm.PackageInfo?): String? = runCatching {
    if (info == null) return null
    val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        info.signingInfo?.apkContentsSigners
    } else {
        @Suppress("DEPRECATION")
        info.signatures
    }
    signers?.firstOrNull()?.toByteArray()?.let { sha256OfBytes(it) }
}.getOrNull()

private fun inspectApkVersionSnapshot(context: Context, record: CloudBuildRecord?): ApkVersionSnapshot? {
    val apkPath = record?.apkPath?.takeIf { it.isNotBlank() } ?: return null
    val apkFile = File(apkPath).takeIf { it.isFile && it.length() > 0L } ?: return null
    return runCatching {
        val pm = context.packageManager
        val archiveFlags = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(apkFile.absolutePath, archiveFlags)
        val packageName = archive?.packageName ?: AndroidAppInstaller.packageName(context, apkFile)
        val builtVersionName = archive?.versionName
        val builtVersionCode = archive?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
        }
        val builtAtMillis = record.finishedAtMillis ?: apkFile.lastModified().takeIf { it > 0L }

        val installedPkg = packageName?.let { pkg ->
            runCatching { pm.getPackageInfo(pkg, archiveFlags) }.getOrNull()
        }
        val installedOnDevice = installedPkg != null
        val installedVersionName = installedPkg?.versionName
        val installedVersionCode = installedPkg?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
        }
        val installedAtMillis = installedPkg?.lastUpdateTime?.takeIf { it > 0L }
        val exactMatch = installedOnDevice && runCatching { AndroidAppInstaller.installedMatches(context, apkFile) }.getOrDefault(false)

        // Identity of what Orqen built ...
        val builtIdentity = ApkIdentity(
            packageName = packageName,
            versionCode = builtVersionCode,
            versionName = builtVersionName,
            certificateSha256 = signatureSha256Of(archive),
            fingerprintSha256 = record.apkSha256?.takeIf(String::isNotBlank) ?: sha256OfFile(apkFile),
        )
        // ... against the identity of what is actually installed on the device.
        val installedIdentity = installedPkg?.let { info ->
            val source = info.applicationInfo?.sourceDir?.takeIf(String::isNotBlank)?.let(::File)
            ApkIdentity(
                packageName = info.packageName,
                versionCode = installedVersionCode,
                versionName = installedVersionName,
                certificateSha256 = signatureSha256Of(info),
                fingerprintSha256 = sha256OfFile(source),
            )
        }
        val identityMatches = installedOnDevice &&
            (apkIdentityMatches(installedIdentity, builtIdentity) ||
                // Fallback: the fingerprint Orqen recorded when it installed this exact APK.
                exactMatch)

        val syncStatus = resolveApkInstallSyncStatus(
            builtApkExists = true,
            installedOnDevice = installedOnDevice,
            exactFingerprintMatch = identityMatches,
            builtVersionCode = builtVersionCode,
            installedVersionCode = installedVersionCode,
            builtVersionName = builtVersionName,
            installedVersionName = installedVersionName,
            builtAtMillis = builtAtMillis,
            installedAtMillis = installedAtMillis,
        )
        ApkVersionSnapshot(
            packageName = packageName,
            builtVersionName = builtVersionName,
            builtVersionCode = builtVersionCode,
            builtRunNumber = record.runNumber,
            builtCommitSha = record.headSha?.take(7)?.takeIf { it.isNotBlank() },
            builtAtMillis = builtAtMillis,
            installedOnDevice = installedOnDevice,
            installedVersionName = installedVersionName,
            installedVersionCode = installedVersionCode,
            installedAtMillis = installedAtMillis,
            exactFingerprintMatch = identityMatches,
            syncStatus = syncStatus,
            builtIdentity = builtIdentity,
            installedIdentity = installedIdentity,
            identityMatchesInstalled = identityMatches,
        )
    }.getOrNull()
}

private fun formatShortTime(millis: Long?): String? {
    if (millis == null || millis <= 0L) return null
    return runCatching {
        SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(millis))
    }.getOrNull()
}

/**
 * Formats an APK/app version into a clean numeric-only string (e.g. "1.0.48")
 * with no English letters or prefixes like "v", "+ci", or "code".
 */
fun formatNumericVersionLabel(versionName: String?, versionCode: Long?): String {
    val raw = versionName?.trim().orEmpty()
    if (raw.isNotEmpty()) {
        // Convert legacy "1.0.0+ci47" -> "1.0.47" and strip any non-numeric letters cleanly.
        val legacyCiMatch = Regex("""^(\d+\.\d+)(?:\.\d+)?\+ci(\d+)$""", RegexOption.IGNORE_CASE).matchEntire(raw)
        if (legacyCiMatch != null) {
            return "${legacyCiMatch.groupValues[1]}.${legacyCiMatch.groupValues[2]}"
        }
        val numericOnly = raw
            .replace(Regex("""^[vV]+"""), "")
            .replace(Regex("""[^0-9.]"""), "")
            .trim('.')
        if (numericOnly.isNotEmpty()) return numericOnly
    }
    return versionCode?.toString() ?: "—"
}

internal val OrqenBuildOrange = Color(0xFFF97316)
internal val OrqenBuildRed = Color(0xFFEF4444)

/** Maps the device build phase onto the Android-free lifecycle mirror. */
private fun AndroidBuildPhase.toLifecyclePhase(): LocalBuildPhase = when (this) {
    AndroidBuildPhase.IDLE -> LocalBuildPhase.IDLE
    AndroidBuildPhase.PREPARING -> LocalBuildPhase.PREPARING
    AndroidBuildPhase.BUILDING -> LocalBuildPhase.BUILDING
    AndroidBuildPhase.CANCELLING -> LocalBuildPhase.CANCELLING
    AndroidBuildPhase.SUCCEEDED -> LocalBuildPhase.SUCCEEDED
    AndroidBuildPhase.FAILED -> LocalBuildPhase.FAILED
    AndroidBuildPhase.CANCELLED -> LocalBuildPhase.CANCELLED
}

/**
 * Reduces the whole [AppUiState] into the central [TaskLifecycleSnapshot].
 *
 * This is the ONLY place the Top App Bar icon, the popup header and the chat cards should ask
 * "what is happening": it funnels the agent state, the held summary and the cloud/local build
 * state through [TaskLifecycle], so a turn whose build is still running can never be rendered
 * as a finished task.
 */
fun resolveTopBarTaskLifecycle(
    state: AppUiState,
    record: CloudBuildRecord?,
    installedMatchesLatest: Boolean? = null,
): TaskLifecycleSnapshot {
    val activeProjectId = state.activeProject?.id
    val pending = state.pendingCloudCompletion?.takeIf { it.projectId == activeProjectId }
    val status = when {
        state.cloudBuildRunning -> state.cloudBuildStatus
        record != null -> record.status
        else -> CloudBuildStatus.IDLE
    }
    val apkPath = record?.apkPath
    val apkOnDisk = !apkPath.isNullOrBlank() && runCatching {
        File(apkPath).let { it.isFile && it.length() > 0L }
    }.getOrDefault(false)
    val apkVerified = apkOnDisk && (record?.status == CloudBuildStatus.SUCCEEDED)
    val signals = TaskLifecycleSignals(
        agentRunning = state.isRunning,
        agentThinking = state.liveThinking,
        agentWroteCode = state.liveProcess.isNotEmpty() || state.liveAnswer.isNotEmpty() || state.changes.isNotEmpty(),
        pushing = status == CloudBuildStatus.PUSHING_CHANGES || status == CloudBuildStatus.PREPARING_REPOSITORY ||
            state.cloudPushRunning,
        cloudBuildRunning = state.cloudBuildRunning,
        cloudStatus = status,
        localBuildPhase = state.androidBuildPhase.toLifecyclePhase(),
        apkDownloadInProgress = status == CloudBuildStatus.DOWNLOADING_APK,
        apkDownloaded = apkVerified,
        apkVerified = apkVerified,
        pendingSummary = pending != null && !pending.published,
        // No held summary means the final summary has already been written and persisted (the
        // pending record is cleared exactly when the summary is published).
        summaryPersisted = pending == null,
        unrecoverable = status == CloudBuildStatus.FAILED || status == CloudBuildStatus.BLOCKED,
    )
    return TaskLifecycle.resolve(signals)
}

/** SHA-256 of a file, lower-case hex, or null when it cannot be read. */
internal fun sha256OfFile(file: File?): String? {
    if (file == null || !file.isFile) return null
    return runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }.getOrNull()
}

/** SHA-256 of the signing certificate bytes, lower-case hex. */
internal fun sha256OfBytes(bytes: ByteArray?): String? {
    if (bytes == null || bytes.isEmpty()) return null
    return runCatching {
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }.getOrNull()
}

/** Shared breathing/working pulse used by the Top Bar icon. */
@Composable
private fun infiniteIconScale(label: String, durationMillis: Int, from: Float, to: Float): Float {
    val transition = rememberInfiniteTransition(label = "apk_icon_$label")
    val value by transition.animateFloat(
        initialValue = from,
        targetValue = to,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = durationMillis, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "apk_icon_${label}_scale",
    )
    return value
}

@Composable
private fun rememberApkIconScale(motion: ApkIconMotion): Float = when (motion) {
    ApkIconMotion.BREATHING_WITH_DOTS -> infiniteIconScale("breath", 1500, 0.90f, 1.05f)
    ApkIconMotion.WORKING -> infiniteIconScale("work", 700, 0.94f, 1.07f)
    ApkIconMotion.TRANSFER -> infiniteIconScale("transfer", 950, 0.96f, 1.04f)
    else -> 1f
}

/** One-shot pop when a task reaches COMPLETED. */
@Composable
private fun rememberCompletePop(motion: ApkIconMotion): Float {
    if (motion != ApkIconMotion.COMPLETE) return 1f
    val scale = remember { Animatable(0.72f) }
    LaunchedEffect(Unit) {
        scale.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
        )
    }
    return scale.value
}

/** Three travelling dots: the agent is thinking. */
@Composable
private fun ThinkingDots(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "apk_thinking_dots")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "apk_thinking_dots_phase",
    )
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { index ->
            val distance = ((phase - index + 3f) % 3f)
            val alpha = (1f - distance / 3f).coerceIn(0.22f, 1f)
            Box(
                modifier = Modifier
                    .size(2.5.dp)
                    .background(color.copy(alpha = alpha), CircleShape),
            )
        }
    }
}

/** Small dot orbiting the Android icon: the agent is working on code. */
@Composable
private fun OrbitingDot(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "apk_orbiting_dot")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "apk_orbiting_dot_angle",
    )
    Box(
        modifier = modifier.graphicsLayer { rotationZ = angle },
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier
                .size(3.5.dp)
                .background(color, CircleShape),
        )
    }
}

/**
 * Permanent Top App Bar Android APK Build Manager button + anchored popup.
 *
 * The icon is now a pure function of the central [TaskLifecycleState] produced by
 * [resolveTopBarTaskLifecycle], so the header can never disagree with the chat/build pipeline:
 *
 *  - IDLE / up-to-date          neutral, static, popup opens
 *  - THINKING                   neutral, breathing + travelling dots, tap does NOT open popup
 *  - CODING / PUSHING           orange, working pulse + orbiting dot
 *  - WAITING_FOR_BUILD / BUILDING / REPAIRING   orange + rotating ring
 *  - DOWNLOADING / VERIFYING / SUMMARIZING      orange + transfer pulse with the real status
 *  - COMPLETED                  green + check badge
 *  - FAILED                     red (only for states that cannot continue)
 */
@Composable
fun TopBarApkBuildManager(
    state: AppUiState,
    onBuildNow: (() -> Unit)? = null,
    onCancelBuild: (() -> Unit)? = null,
    onSyncLatest: () -> Unit = {},
    onInstallApkPath: (String?) -> Unit,
    onDownloadApkPath: (String?) -> Unit,
    onOpenRun: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val context = LocalContext.current

    // Scoped STRICTLY to the currently open project — never mixes builds from other projects.
    val activeProjectId = state.activeProject?.id
    val record = remember(state.cloudBuild, state.allCloudBuilds, activeProjectId) {
        if (activeProjectId == null) null
        else {
            val candidates = listOfNotNull(
                state.cloudBuild?.takeIf { it.projectId == activeProjectId },
                state.allCloudBuilds.firstOrNull { it.projectId == activeProjectId },
            )
            candidates.maxByOrNull { it.updatedAtMillis }
                ?.takeIf { it.status != CloudBuildStatus.IDLE || !it.apkPath.isNullOrBlank() || it.runId != null }
        }
    }

    val activeStatus = when {
        state.cloudBuildRunning -> state.cloudBuildStatus
        record != null -> record.status
        else -> CloudBuildStatus.IDLE
    }
    val latestApkVerified = record?.status == CloudBuildStatus.SUCCEEDED &&
        !record.apkPath.isNullOrBlank() &&
        java.io.File(record.apkPath).let { it.isFile && it.length() > 0L }

    // Central lifecycle — the single source of truth for the icon and the popup.
    val lifecycle = resolveTopBarTaskLifecycle(state, record)
    val appearance = ApkIconAppearance.resolve(lifecycle.state)

    val isActive = lifecycle.state.isActive
    val apkReady = latestApkVerified && !isActive
    val isBlockedOrFailed = lifecycle.state == TaskLifecycleState.FAILED

    val projectName = state.activeProject?.name
        ?: record?.repositoryFullName?.substringAfter('/')
        ?: ""

    val iconTint = when (appearance.color) {
        ApkIconColor.ORANGE -> OrqenBuildOrange
        ApkIconColor.GREEN -> OrqenEmerald
        ApkIconColor.RED -> OrqenBuildRed
        ApkIconColor.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val badgeColor = when (appearance.color) {
        ApkIconColor.ORANGE -> OrqenBuildOrange
        ApkIconColor.GREEN -> OrqenEmerald
        ApkIconColor.RED -> OrqenBuildRed
        ApkIconColor.NEUTRAL -> Color.Transparent
    }

    // While the agent is thinking the popup must not open; close it if it already was.
    LaunchedEffect(appearance.popupEnabled) {
        if (!appearance.popupEnabled) expanded = false
    }

    val pulseScale = rememberApkIconScale(appearance.motion)
    val completePop = rememberCompletePop(appearance.motion)

    Box {
        IconButton(
            enabled = appearance.clickable,
            onClick = {
                if (!appearance.popupEnabled) return@IconButton
                expanded = !expanded
                if (expanded) onSyncLatest()
            },
        ) {
            Box(
                modifier = Modifier.size(34.dp),
                contentAlignment = Alignment.Center,
            ) {
                // Rotating ring AROUND the Android icon: a build / repair is running.
                if (appearance.spinningRing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(32.dp),
                        strokeWidth = 2.4.dp,
                        color = iconTint,
                        trackColor = iconTint.copy(alpha = 0.22f),
                    )
                } else if (appearance.motion == ApkIconMotion.TRANSFER) {
                    // Artifact transfer / summary: a thin ring so the real status stays visible.
                    CircularProgressIndicator(
                        modifier = Modifier.size(31.dp),
                        strokeWidth = 1.6.dp,
                        color = iconTint.copy(alpha = 0.55f),
                        trackColor = Color.Transparent,
                    )
                }
                if (appearance.motion == ApkIconMotion.WORKING) {
                    OrbitingDot(color = iconTint, modifier = Modifier.size(28.dp))
                }
                Icon(
                    imageVector = Icons.Default.Android,
                    contentDescription = stringResource(R.string.cloud_build_manager_title),
                    tint = iconTint,
                    modifier = Modifier
                        .size(if (appearance.thinkingDots) 16.dp else 20.dp)
                        .graphicsLayer {
                            val scale = pulseScale * completePop
                            scaleX = scale
                            scaleY = scale
                            alpha = if (appearance.motion == ApkIconMotion.TRANSFER) 0.92f else 1f
                        },
                )
                if (appearance.thinkingDots) {
                    ThinkingDots(
                        color = iconTint,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 5.dp),
                    )
                }
                if (appearance.checkBadge) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(11.dp)
                            .background(iconTint, CircleShape)
                            .border(1.dp, MaterialTheme.colorScheme.surface, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(7.dp),
                        )
                    }
                } else if (!isActive && badgeColor != Color.Transparent && !appearance.thinkingDots) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(7.dp)
                            .background(badgeColor, CircleShape),
                    )
                }
            }
        }


        val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
        val popupContainerColor = if (isDarkTheme) Color(0xFF1F2726) else Color(0xFFFFFFFF)
        val popupBorderColor = if (isDarkTheme) Color(0xFF42524E) else Color(0xFFBDC7C1)

        // Identity comparison (package / version code / version name / signing certificate /
        // APK fingerprint) is expensive, so it only runs while the popup is open.
        val versionSnapshot = remember(record?.apkPath, record?.updatedAtMillis, record?.headSha, expanded) {
            if (expanded && record != null && latestApkVerified) inspectApkVersionSnapshot(context, record) else null
        }
        val popupContent = resolveTopBarApkPopupContent(
            state = lifecycle.state,
            hasRecord = record != null,
            hasApk = latestApkVerified,
            identityMatches = versionSnapshot?.identityMatchesInstalled == true,
        )

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(14.dp),
            containerColor = popupContainerColor,
            shadowElevation = 14.dp,
            border = BorderStroke(1.2.dp, popupBorderColor),
            modifier = Modifier.widthIn(min = 310.dp, max = 356.dp),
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
                        tint = iconTint,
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
                            text = stringResource(lifecycleStatusLabelRes(lifecycle.state, activeStatus)),
                            fontSize = 11.sp,
                            color = when (appearance.color) {
                                ApkIconColor.ORANGE -> OrqenBuildOrange
                                ApkIconColor.GREEN -> OrqenEmerald
                                ApkIconColor.RED -> OrqenBuildRed
                                ApkIconColor.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    IconButton(onClick = onSyncLatest, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.refresh), modifier = Modifier.size(16.dp))
                    }
                    IconButton(onClick = { expanded = false }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                }

                if (isActive) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = OrqenBuildOrange,
                        trackColor = OrqenBuildOrange.copy(alpha = 0.22f),
                    )
                }

                if (popupContent == TopBarApkPopupContent.APK_UP_TO_DATE) {
                    // The device already runs exactly the newest verified APK: every stale build
                    // detail, progress bar and install button is removed and only this remains.
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = OrqenEmerald.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, OrqenEmerald.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = OrqenEmerald,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(R.string.cloud_apk_latest_version_in_use),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = OrqenEmerald,
                                )
                                Text(
                                    text = stringResource(R.string.cloud_apk_latest_version_hint),
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else if (record == null) {
                    Text(
                        text = stringResource(R.string.cloud_build_manager_empty),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    val recordActive = isActive
                    val recordReady = apkReady
                    val recordBlocked = isBlockedOrFailed

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CloudStatusDot(activeStatus)
                            Spacer(Modifier.width(7.dp))
                            Text(
                                text = projectName.ifBlank { record.projectId },
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = stringResource(cloudStatusLabel(activeStatus)),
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

                        val detail = state.cloudBuildMessage?.takeIf(String::isNotBlank)
                            ?: cloudRecordMessage(record)
                            ?: record.lastError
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

                        // Clear Installed Version vs Latest Built APK comparison card.
                        // The snapshot is computed once per popup opening, above the DropdownMenu.
                        if (versionSnapshot != null) {
                            val (syncLabelRes, syncColor) = when (versionSnapshot.syncStatus) {
                                ApkInstallSyncStatus.UP_TO_DATE ->
                                    R.string.cloud_apk_status_up_to_date to OrqenEmerald
                                ApkInstallSyncStatus.UPDATE_AVAILABLE ->
                                    R.string.cloud_apk_status_update_available to OrqenBuildOrange
                                ApkInstallSyncStatus.NOT_INSTALLED ->
                                    R.string.cloud_apk_status_not_installed to MaterialTheme.colorScheme.secondary
                                ApkInstallSyncStatus.UNKNOWN ->
                                    R.string.cloud_status_succeeded to MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = syncColor.copy(alpha = 0.10f),
                                border = BorderStroke(1.dp, syncColor.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .background(syncColor, CircleShape),
                                        )
                                        Text(
                                            text = stringResource(syncLabelRes),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = syncColor,
                                        )
                                    }
                                    val installedText = if (versionSnapshot.installedOnDevice) {
                                        listOfNotNull(
                                            formatNumericVersionLabel(versionSnapshot.installedVersionName, versionSnapshot.installedVersionCode),
                                            formatShortTime(versionSnapshot.installedAtMillis),
                                        ).joinToString(" · ")
                                    } else {
                                        stringResource(R.string.cloud_apk_not_installed_value)
                                    }
                                    val builtText = listOfNotNull(
                                        formatNumericVersionLabel(versionSnapshot.builtVersionName, versionSnapshot.builtVersionCode),
                                        formatShortTime(versionSnapshot.builtAtMillis),
                                    ).joinToString(" · ")
                                    Text(
                                        text = "${stringResource(R.string.cloud_apk_installed_version_label)}: $installedText",
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "${stringResource(R.string.cloud_apk_latest_built_label)}: $builtText",
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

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

                        val logText = state.cloudBuildLogTail.ifBlank { record.logTail }.ifBlank { record.lastError.orEmpty() }
                        if (logText.isNotBlank() && (recordActive || recordBlocked)) {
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

                // Bottom control row for active project (Build / Cancel).
                // Hidden when the installed APK already IS the newest build: nothing to do.
                if (popupContent != TopBarApkPopupContent.APK_UP_TO_DATE &&
                    (onBuildNow != null || (isActive && onCancelBuild != null))
                ) {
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
