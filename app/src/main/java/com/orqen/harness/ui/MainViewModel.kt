package com.orqen.harness.ui

import android.app.Application
import android.app.ActivityManager
import android.Manifest
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import android.os.SystemClock
import android.os.Build
import android.os.StatFs
import android.os.Debug
import android.system.Os
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.orqen.harness.BuildConfig
import com.orqen.harness.R
import com.orqen.harness.data.ApiKeyRotation
import com.orqen.harness.data.ApiKeyVault
import com.orqen.harness.data.ApiKeyInfo
import com.orqen.harness.data.AppPreferences
import com.orqen.harness.data.FileCheckpointStorage
import com.orqen.harness.data.ResumeAction
import com.orqen.harness.data.ResumeContext
import com.orqen.harness.data.ResumeInput
import com.orqen.harness.data.TaskCheckpoint
import com.orqen.harness.data.TaskCheckpointStore
import com.orqen.harness.data.TaskPhase
import com.orqen.harness.data.TaskResumePlanner
import com.orqen.harness.model.ActivityItem
import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.ChangeItem
import com.orqen.harness.model.ChatMessage
import com.orqen.harness.model.ChatAttachment
import com.orqen.harness.model.DevStack
import com.orqen.harness.model.Project
import com.orqen.harness.model.ProjectKind
import com.orqen.harness.model.ProjectType
import com.orqen.harness.model.AndroidTemplate
import com.orqen.harness.model.ProjectChat
import com.orqen.harness.model.ProviderKind
import com.orqen.harness.model.ProviderProfile
import com.orqen.harness.model.RecoveryStage
import com.orqen.harness.model.RunPhase
import com.orqen.harness.model.RuntimeEvent
import com.orqen.harness.model.ToolRequest
import com.orqen.harness.model.WorkspaceEntry
import com.orqen.harness.model.WorkReport
import com.orqen.harness.model.WorkReportBuilder
import com.orqen.harness.model.WorkReportStep
import com.orqen.harness.model.projectSlug
import com.orqen.harness.model.generateQuickChatIdentity
import com.orqen.harness.model.providerProtocolForAgent
import com.orqen.harness.network.ConnectionValidation
import com.orqen.harness.network.ModelDiscoveryResult
import com.orqen.harness.network.ProviderApiClient
import com.orqen.harness.network.GitHubRepository
import com.orqen.harness.runtime.AgentRunHost
import com.orqen.harness.runtime.ClaudeRuntimeBridge
import com.orqen.harness.runtime.DshRuntimeBridge
import com.orqen.harness.runtime.AgentRegistry
import com.orqen.harness.runtime.AgentUpdateInfo
import com.orqen.harness.runtime.AntigravityAuthController
import com.orqen.harness.runtime.AntigravityAuthState
import com.orqen.harness.runtime.AntigravityAuthStatus
import com.orqen.harness.runtime.AntigravityRuntimeBridge
import com.orqen.harness.runtime.RunFailureClassifier
import com.orqen.harness.runtime.RunFailureKind
import com.orqen.harness.runtime.NativeSpawnProcess
import com.orqen.harness.runtime.WorkspaceGit
import com.orqen.harness.runtime.WorkspaceGitDiff
import com.orqen.harness.runtime.WorkspaceGitStatus
import com.orqen.harness.runtime.GitClonePlan
import com.orqen.harness.runtime.GitFailureClassifier
import com.orqen.harness.runtime.GitOperation
import com.orqen.harness.runtime.GitProgressParser
import com.orqen.harness.runtime.GitSyncLocks
import com.orqen.harness.runtime.TEARDOWN_TIMEOUT_MILLIS
import com.orqen.harness.runtime.awaitExitBlocking
import com.orqen.harness.runtime.awaitExitBounded
import com.orqen.harness.runtime.RuntimeInstallProgress
import com.orqen.harness.runtime.RuntimeInstaller
import com.orqen.harness.runtime.RuntimeSetupController
import com.orqen.harness.runtime.RuntimeSetupService
import com.orqen.harness.runtime.RuntimeSetupSnapshot
import com.orqen.harness.runtime.RuntimeSetupStatus
import com.orqen.harness.runtime.readHeadBytes
import com.orqen.harness.runtime.readTailText
import com.orqen.harness.runtime.supportsArm64Runtime
import com.orqen.harness.runtime.AndroidAppInstaller
import com.orqen.harness.runtime.AndroidBuildPhase
import com.orqen.harness.runtime.AndroidBuildRecord
import com.orqen.harness.runtime.AndroidAction
import com.orqen.harness.runtime.AndroidApkInfo
import com.orqen.harness.runtime.AndroidBuildIssue
import com.orqen.harness.runtime.AndroidBuildStage
import com.orqen.harness.runtime.AndroidHealthCheck
import com.orqen.harness.runtime.AndroidHealthFix
import com.orqen.harness.runtime.AndroidHealthStatus
import com.orqen.harness.runtime.AndroidLogLevel
import com.orqen.harness.runtime.AndroidLogLine
import com.orqen.harness.runtime.AndroidLogcatState
import com.orqen.harness.runtime.AndroidProjectTemplateGenerator
import com.orqen.harness.runtime.RuntimeExecutionService
import com.orqen.harness.runtime.RuntimeTaskController
import com.orqen.harness.runtime.androidGradleCommand
import com.orqen.harness.runtime.diagnoseAndroidBuildFailure
import com.orqen.harness.runtime.findAndroidProjectRoot
import com.orqen.harness.runtime.findDebugApk
import com.orqen.harness.runtime.findReusableDebugApk
import com.orqen.harness.runtime.inferAndroidBuildStage
import com.orqen.harness.runtime.isDebugApkStale
import com.orqen.harness.runtime.parseAndroidBuildIssues
import com.orqen.harness.update.AppUpdateInfo
import com.orqen.harness.update.AppUpdater
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.net.UnknownHostException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.UUID
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import com.orqen.harness.cloud.AndroidWorkflowTemplate
import com.orqen.harness.cloud.CloudBuildEngine
import com.orqen.harness.cloud.CloudBuildOutcome
import com.orqen.harness.cloud.CloudBuildProgress
import com.orqen.harness.cloud.CloudBuildRecord
import com.orqen.harness.cloud.CloudBuildStatus
import com.orqen.harness.cloud.CloudBuildStore
import com.orqen.harness.cloud.GitCommandResult
import com.orqen.harness.cloud.GitHubApi
import com.orqen.harness.cloud.CloudMessageKey
import com.orqen.harness.cloud.GitHubCliTokenProvider
import com.orqen.harness.cloud.GitHubRemote
import com.orqen.harness.cloud.GitHubRestApi
import com.orqen.harness.cloud.GitRunner
import com.orqen.harness.cloud.ProcessGitRunner
import com.orqen.harness.cloud.ProjectPublisher
import com.orqen.harness.cloud.ProjectRepository
import com.orqen.harness.cloud.RepositoryCreation
import com.orqen.harness.cloud.UnrecoverableBuildReason
import org.json.JSONArray
import org.json.JSONObject

enum class StartupStage { CHECKING, SETUP_REQUIRED, INSTALLING, MODEL_SETUP, INITIALIZING, READY, ERROR }

private val ANTIGRAVITY_IDLE_AUTH_STATES = setOf(
    AntigravityAuthStatus.SIGNED_IN,
    AntigravityAuthStatus.SIGNED_OUT,
    AntigravityAuthStatus.ERROR,
)

enum class ApiPingStatus { IDLE, PINGING, OK, FAILED }
enum class AppUpdateStatus { AVAILABLE, PERMISSION_REQUIRED, DOWNLOADING, INSTALLING, ERROR }
enum class GitHubAuthStatus { DISCONNECTED, STARTING, AWAITING_USER, CONNECTED, ERROR }

data class ExportSelection(
    val defaultIncluded: Boolean = true,
    val overrides: Map<String, Boolean> = emptyMap(),
) {
    fun includes(path: String): Boolean {
        val normalized = path.trim('/')
        return overrides.entries
            .asSequence()
            .filter { (rule, _) -> normalized == rule || normalized.startsWith("$rule/") }
            .maxByOrNull { it.key.length }
            ?.value ?: defaultIncluded
    }

    fun canContainIncluded(path: String): Boolean {
        val normalized = path.trim('/')
        return includes(normalized) || overrides.any { (rule, included) ->
            included && rule.startsWith("$normalized/")
        }
    }

    fun toggled(path: String, directory: Boolean): ExportSelection {
        val normalized = path.trim('/')
        val nextValue = !includes(normalized)
        val next = overrides.toMutableMap()
        if (directory) next.keys.filter { it.startsWith("$normalized/") }.forEach(next::remove)
        next[normalized] = nextValue
        return copy(overrides = next)
    }
}

/**
 * The one recovery state shown for the running task.
 *
 * [stage] is the real step of the state machine; [terminal] tells the card to stop animating, so
 * the UI can never show a spinner for a recovery that already ended.
 */
data class RunRecoveryState(
    val stage: RecoveryStage,
    val title: String,
    val detail: String = "",
    val attempt: Int = 0,
    val maxAttempts: Int = 0,
    val errorClass: String = "",
    val redactedError: String = "",
    val terminal: Boolean = false,
)

data class DeveloperDiagnostics(
    val loading: Boolean = false,
    val appPssBytes: Long = 0L,
    val javaHeapBytes: Long = 0L,
    val javaHeapMaxBytes: Long = 0L,
    val activeProcesses: List<String> = emptyList(),
    val messageCount: Int = 0,
    val liveActivityCount: Int = 0,
    val terminalBufferBytes: Long = 0L,
    val buildLogBytes: Long = 0L,
    val logcatLines: Int = 0,
    val fileEntries: Int = 0,
    val runtimeCacheBytes: Long = 0L,
    val recentExit: String? = null,
    val refreshedAtMillis: Long? = null,
)

/** Counts UTF-8 storage without allocating a second byte array for large logs. */
internal fun utf8SizeInBytes(value: String): Long {
    var bytes = 0L
    var index = 0
    while (index < value.length) {
        val char = value[index]
        when {
            char.code < 0x80 -> bytes += 1
            char.code < 0x800 -> bytes += 2
            char.isHighSurrogate() && index + 1 < value.length && value[index + 1].isLowSurrogate() -> {
                bytes += 4
                index += 1
            }
            else -> bytes += 3
        }
        index += 1
    }
    return bytes
}

enum class FileReadOnlyReason { TOO_LARGE, BINARY, INVALID_UTF8, UNSAFE, READ_ERROR }

data class OpenedFileState(
    val path: String,
    val content: String? = null,
    val draft: String = "",
    val loading: Boolean = true,
    val editing: Boolean = false,
    val saving: Boolean = false,
    val dirty: Boolean = false,
    val conflict: Boolean = false,
    val readOnlyReason: FileReadOnlyReason? = null,
    val originalFingerprint: String? = null,
    val lineEnding: String = "\n",
    val hadTrailingNewline: Boolean = false,
    val targetLine: Int? = null,
    val targetColumn: Int? = null,
)

data class TerminalOutputLine(
    val id: String = java.util.UUID.randomUUID().toString(),
    val command: String,
    val output: String,
    val exitCode: Int = 0,
)

private val ANSI_TERMINAL_SEQUENCE = Regex("\\u001B(?:\\][^\\u0007]*(?:\\u0007|\\u001B\\\\)|\\[[0-?]*[ -/]*[@-~]|[()][A-Z0-9])")

internal fun sanitizeTerminalOutput(text: String): String = text
    .replace(ANSI_TERMINAL_SEQUENCE, "")
    .filter { it == '\n' || it == '\r' || it == '\t' || it.code >= 0x20 }

private val ANTIGRAVITY_MODEL_EFFORT = Regex("^(.*)-(low|medium|high|xhigh)$")

private fun antigravityEffortFromModel(model: String): String? =
    ANTIGRAVITY_MODEL_EFFORT.matchEntire(model)?.groupValues?.get(2)

internal fun antigravityModelWithEffort(model: String, effort: String): String? {
    val match = ANTIGRAVITY_MODEL_EFFORT.matchEntire(model) ?: return null
    return "${match.groupValues[1]}-$effort"
}

private data class ProjectTerminalSnapshot(
    val lines: List<TerminalOutputLine> = emptyList(),
    val cwd: String = "/workspace",
)

private data class ProjectTerminalResult(
    val output: String,
    val exitCode: Int,
    val cwd: String,
)

private data class RuntimeRetryRequest(
    val runtime: com.orqen.harness.runtime.RuntimeBridge,
    val project: Project,
    val prompt: String,
    val history: List<ChatMessage>,
    val provider: ProviderProfile,
    val selectedSkill: String?,
)

data class QueuedFollowUp(
    val id: String = UUID.randomUUID().toString(),
    val projectId: String,
    val prompt: String,
    val attachments: List<ChatAttachment>,
    val selectedSkill: String? = null,
)

/**
 * An instruction the user typed while the agent was already working.
 *
 * It is deliberately not a [QueuedFollowUp]: a follow-up waits for the whole task to end, while an
 * interjection is folded into the task that is running right now, so the agent can connect it to
 * the work it is in the middle of.
 */
data class LiveInterjection(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val createdAtMillis: Long = System.currentTimeMillis(),
)

private data class TranscriptWrite(
    val projectId: String,
    val chatId: String,
    val messages: List<ChatMessage>,
)

private data class ImportedZipProject(
    val project: Project,
    val sourceAttachment: ChatAttachment,
)

/**
 * An action waiting for the user's approval.
 *
 * [onApprove] runs only after the user allows it, so a denied action never
 * executes — the policy gate returns before the work is started.
 */
data class PendingPermission(
    val request: com.orqen.harness.runtime.PermissionRequest,
    val reason: com.orqen.harness.runtime.PermissionReason,
    val canRemember: Boolean,
    val onApprove: () -> Unit,
)

data class AppUiState(
    val startupStage: StartupStage = StartupStage.CHECKING,
    val startupProgress: Float = 0f,
    val startupMessage: String = "Checking this device…",
    val startupBytes: Pair<Long, Long>? = null,
    val startupLogs: List<String> = emptyList(),
    val startupIndeterminate: Boolean = false,
    val startupError: String? = null,
    val startupErrorIsOffline: Boolean = false,
    val showDetailedSetupProgress: Boolean = false,
    val onboardingComplete: Boolean = false,
    val backgroundSetupComplete: Boolean = false,
    val initialLanguageSelected: Boolean = false,
    val provider: ProviderProfile = ProviderProfile(ProviderKind.ANTHROPIC),
    val activeApiKeyName: String? = null,
    val themeMode: com.orqen.harness.ui.theme.AppThemeMode = com.orqen.harness.ui.theme.AppThemeMode.DARK,
    val languageCode: String = "system",
    /** Empty means the agent chooses its own reply language. */
    val aiReplyLanguage: String = "",
    val apiPingStatus: ApiPingStatus = ApiPingStatus.IDLE,
    val apiPingMessage: String? = null,
    val projects: List<Project> = emptyList(),
    val projectImporting: Boolean = false,
    val projectImportMessage: String? = null,
    val gitCloneRunning: Boolean = false,
    val gitCloneMessage: String? = null,
    val githubAuthStatus: GitHubAuthStatus = GitHubAuthStatus.DISCONNECTED,
    val githubLogin: String? = null,
    val githubUserCode: String? = null,
    val githubVerificationUri: String? = null,
    val githubMessage: String? = null,
    val githubRepositories: List<GitHubRepository> = emptyList(),
    val githubRepositoriesLoading: Boolean = false,
    val activeProject: Project? = null,
    val workspaceVisible: Boolean = false,
    val readOnlyProject: Project? = null,
    val readOnlyProjectChats: List<ProjectChat> = emptyList(),
    val readOnlyChatId: String? = null,
    val readOnlyMessages: List<ChatMessage> = emptyList(),
    val projectChats: List<ProjectChat> = emptyList(),
    val activeChatId: String? = null,
    val workspaceFiles: List<WorkspaceEntry> = emptyList(),
    val workspaceGitStatus: Map<String, WorkspaceGitStatus> = emptyMap(),
    val workspaceGitDiff: WorkspaceGitDiff? = null,
    val androidProjectDetected: Boolean = false,
    /** The open project's workspace is a Git repository (has a .git folder). */
    val activeProjectIsGitRepo: Boolean = false,
    val filesLoading: Boolean = false,
    val diagnostics: DeveloperDiagnostics = DeveloperDiagnostics(),
    val openedFile: OpenedFileState? = null,
    val projectExportRunning: Boolean = false,
    val projectExportSucceededAtMillis: Long? = null,
    val messages: List<ChatMessage> = listOf(
        ChatMessage(fromUser = false, text = "Hi! Tell me what you want to build or change."),
    ),
    val pendingAttachments: List<ChatAttachment> = emptyList(),
    /**
     * Unsent composer text for [activeChatId]. Loaded from disk when the chat opens and written
     * back as the user types, so a draft survives leaving the app, swiping it away or a restart.
     */
    val chatDraft: String = "",
    val pendingApproval: ToolRequest? = null,
    val changes: List<ChangeItem> = emptyList(),
    val activity: List<ActivityItem> = emptyList(),
    val liveProcess: List<ActivityItem> = emptyList(),
    val liveThinking: Boolean = false,
    /**
     * Phase the run has really reached, as reported by the bridge.
     *
     * The screen uses it to decide whether it may present the run as "thinking": only a phase
     * with provider evidence ([RunPhase.hasProviderEvidence]) may. Before that the run is
     * preparing, spawning or connecting, and saying so is the honest thing to show.
     */
    val runPhase: RunPhase = RunPhase.PREPARING_RUNTIME,
    /**
     * Single recovery status for the running task.
     *
     * Replaces the stream of "reconnecting" log lines: there is exactly one card, it shows a real
     * state, and it always ends (resumed or unrecoverable) instead of spinning for ever.
     */
    val recovery: RunRecoveryState? = null,
    /**
     * Title of the single status row created by [RuntimeEvent.RunStatus].
     *
     * Tracked so the next status replaces the previous one instead of stacking a row per phase:
     * the screen must show one current state, not a growing list of them.
     */
    val statusRowTitle: String = "",
    /**
     * Text of the answer that is still arriving. It is deliberately kept out of [messages]:
     * appending every token to the timeline copied the whole conversation per token and made
     * the list recompose end to end. Only the live row reads these two fields, so a delta
     * costs one string copy and one row.
     */
    val liveAnswer: String = "",
    /** Identity of [liveAnswer]; reused verbatim when the answer is committed, so the row never flickers. */
    val liveAnswerId: String = "",
    val activeThinkingBlockId: Long? = null,
    val lastFinishedThinkingBlockId: Long? = null,
    val taskStartedAtMillis: Long? = null,
    val taskFinishedAtMillis: Long? = null,
    val workSegmentStartedAtMillis: Long? = null,
    val currentTaskRequest: String? = null,
    val previewReady: Boolean = false,
    val previewUrl: String? = null,
    val isRunning: Boolean = false,
    val queuedFollowUps: List<QueuedFollowUp> = emptyList(),
    /** Instructions added while the run was already working; shown above the composer. */
    val interjections: List<LiveInterjection> = emptyList(),
    /** Per-chat swarm settings; `enabled` stays on until the user turns it off. */
    val swarmConfig: com.orqen.harness.swarm.SwarmConfig = com.orqen.harness.swarm.SwarmConfig(chatId = ""),
    /** Live team run, rendered by the swarm activity groups and the context inspector. */
    val swarmRun: com.orqen.harness.swarm.SwarmRunState? = null,
    /** Provider/model pairs the team sheet can assign, built from connected providers only. */
    val swarmModelChoices: List<SwarmModelChoice> = emptyList(),
    /** Context limit settings persisted for every scope. */
    val contextSettings: com.orqen.harness.intelligence.ContextSettingsSnapshot =
        com.orqen.harness.intelligence.ContextSettingsSnapshot.DEFAULT,
    /** The limits actually in force for the current model in the current chat. */
    val effectiveContext: com.orqen.harness.intelligence.EffectiveContextLimits =
        com.orqen.harness.intelligence.ContextLimitResolver.resolve(
            "",
            com.orqen.harness.intelligence.ContextSettingsSnapshot.DEFAULT,
        ),
    /** Permission mode in force for the active chat. */
    val permissionMode: com.orqen.harness.runtime.PermissionMode =
        com.orqen.harness.runtime.PermissionMode.FULL_AUTO,
    /** True when this chat overrides the global permission mode. */
    val permissionModeIsSessionOverride: Boolean = false,
    /** Approvals remembered for the active project. */
    val rememberedApprovals: List<com.orqen.harness.runtime.RememberedApproval> = emptyList(),
    /** An action waiting for the user's approval, if any. */
    val pendingPermission: PendingPermission? = null,
    /** Resume prompt in force for the active chat. */
    val resumePrompt: String = com.orqen.harness.data.ResumePromptDefaults.BUILT_IN,
    /** True when a custom resume prompt is configured. */
    val resumePromptIsCustom: Boolean = false,
    /** Per-agent usage of the last run; never aggregated into a single context window. */
    val swarmTeamUsage: com.orqen.harness.swarm.SwarmTeamUsage? = null,
    /** Incremented when the workspace asks to jump to Settings (models & providers). */
    val settingsOpenRequest: Int = 0,
    /** Settings section to expand when the user jumps straight to it, e.g. CONTEXT. */
    val settingsSectionRequest: String? = null,
    val activeSessionId: String? = null,
    val toastMessage: String? = null,
    val projectTerminalLines: List<TerminalOutputLine> = emptyList(),
    val projectTerminalLiveOutput: String = "",
    val projectTerminalRunning: Boolean = false,
    val projectTerminalCwd: String = "/workspace",
    val projectTerminalCommand: String? = null,
    val projectTerminalDraft: String? = null,
    val pendingTerminalCommand: String? = null,
    val suggestedProjectRoot: String? = null,
    val selectedDevStacks: Set<DevStack> = emptySet(),
    val installedDevStacks: Set<DevStack> = emptySet(),
    val devStackInstalling: DevStack? = null,
    val devStackRemoving: Boolean = false,
    val devStackMessage: String? = null,
    val devStackProgress: Float = 0f,
    val devStackBytes: Pair<Long, Long>? = null,
    val devStackBytesPerSecond: Long? = null,
    val agentKind: AgentKind = AgentKind.CLAUDE_CODE,
    val primaryAgentKind: AgentKind = AgentKind.CLAUDE_CODE,
    val installedAgentVersions: Map<AgentKind, String> = emptyMap(),
    val agentInstalling: AgentKind? = null,
    val agentMessage: String? = null,
    val agentProgress: Float = 0f,
    val agentDownloadedBytes: Long? = null,
    val agentTotalBytes: Long? = null,
    val agentBytesPerSecond: Long? = null,
    val agentUpdates: Map<AgentKind, AgentUpdateInfo> = emptyMap(),
    val agentUpdatesChecking: Boolean = false,
    val agentUpdating: AgentKind? = null,
    val agentUpdateMessage: String? = null,
    val agentUpdateProgress: Float = 0f,
    val agentUpdateIndeterminate: Boolean = false,
    val agentUpdateDownloadedBytes: Long? = null,
    val agentUpdateTotalBytes: Long? = null,
    val agentUpdateBytesPerSecond: Long? = null,
    val antigravityAuth: AntigravityAuthState = AntigravityAuthState(),
    val antigravityModel: String = "",
    val antigravityEffort: String = "high",
    val antigravityModels: List<String> = emptyList(),
    val antigravityModelsLoading: Boolean = false,
    val androidBuildRunning: Boolean = false,
    val androidBuildMessage: String? = null,
    val androidBuildPhase: AndroidBuildPhase = AndroidBuildPhase.IDLE,
    val androidBuildAction: AndroidAction = AndroidAction.NONE,
    val androidBuildStage: AndroidBuildStage = AndroidBuildStage.IDLE,
    val androidBuildIssues: List<AndroidBuildIssue> = emptyList(),
    val androidBuildLog: String = "",
    val androidBuildStartedAtMillis: Long? = null,
    val androidBuildFinishedAtMillis: Long? = null,
    val androidBuildApkPath: String? = null,
    val androidBuildApkSizeBytes: Long? = null,
    val androidBuildRecentDurationsMillis: List<Long> = emptyList(),
    val androidApkInfo: AndroidApkInfo? = null,
    val androidHealthChecks: List<AndroidHealthCheck> = emptyList(),
    val androidHealthRunning: Boolean = false,
    val androidLogcat: AndroidLogcatState = AndroidLogcatState(),
    /** When true every Android APK build runs on GitHub Actions, never local Gradle. */
    val githubActionsBuildOnly: Boolean = false,
    val cloudRepository: ProjectRepository? = null,
    val cloudBuild: CloudBuildRecord? = null,
    val allCloudBuilds: List<CloudBuildRecord> = emptyList(),
    val cloudBuildRunning: Boolean = false,
    val cloudBuildStatus: CloudBuildStatus = CloudBuildStatus.IDLE,
    val cloudBuildMessage: String? = null,
    val cloudBuildLogTail: String = "",
    val cloudBuildConnectDialogVisible: Boolean = false,
    val cloudRepositoryDialogVisible: Boolean = false,
    val cloudRepositoryActionRunning: Boolean = false,
    val cloudRepositoryDialogMessage: String? = null,
    /** True when the repository came from the project's own Git remote instead of a build. */
    val cloudRepositoryDetected: Boolean = false,
    /** True when the connected GitHub account may push to [cloudRepository]. */
    val cloudRepositoryCanPush: Boolean = false,
    /** Repository detection or access verification is in flight. */
    val cloudRepositoryChecking: Boolean = false,
    val cloudPushRunning: Boolean = false,
    val cloudPushMessage: String? = null,
    val cloudAccountMessage: String? = null,
    val appUpdate: AppUpdateInfo? = null,
    val appUpdateStatus: AppUpdateStatus? = null,
    val appUpdateDownloadedBytes: Long = 0L,
    val appUpdateTotalBytes: Long = -1L,
    val appUpdateError: String? = null,
    val showWhatsNew: Boolean = false,
    val backupFeatureSeen: Boolean = true,
    /** Orqen intelligence engine configuration currently applied to the live pipeline. */
    val intelligenceConfig: com.orqen.harness.intelligence.IntelligenceConfig =
        com.orqen.harness.intelligence.IntelligenceConfig.DEFAULT,
    /** Persisted display preferences for minimal chat & collapsible telemetry. */
    val telemetryDisplayConfig: com.orqen.harness.intelligence.TelemetryDisplayConfig =
        com.orqen.harness.intelligence.TelemetryDisplayConfig.DEFAULT,
    /** Pending AI summary waiting for Cloud Build APK before unified publication & notification. */
    val pendingCloudCompletion: com.orqen.harness.cloud.PendingCloudCompletion? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    /** Resolves a user-visible string in the language selected in the app. */
    private fun str(@StringRes id: Int, vararg args: Any): String = AppStrings.get(getApplication(), id, *args)

    private fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String =
        AppStrings.context(getApplication()).resources.getQuantityString(id, count, *args)
    /**
     * [modifiedAtMillis] is the directory's own mtime (it only moves when entries are added or
     * removed); [newestModifiedAtMillis] is the newest mtime of anything inside it, which is what
     * the file panel shows for a folder.
     */
    private data class FolderMetadata(
        val modifiedAtMillis: Long,
        val childCount: Int,
        val newestModifiedAtMillis: Long = modifiedAtMillis,
    )

    private val vault = ApiKeyVault(application)
    private val preferences = AppPreferences(application)

    init {
        // A device that still has the retired AiPASS provider selected must be repaired before
        // initialAgentKind and the first UI state are built.
        preferences.migrateRemovedAiPass()
        com.orqen.harness.data.LegacyAiPassState.vaultProviderIds().forEach { vault.remove(it) }
    }

    /** Context limits, permission modes, remembered approvals and resume prompts. */
    private val agentSettings by lazy { com.orqen.harness.data.AgentSettingsStore(preferences) }

    /** Operation ledger used to resume interrupted work without repeating it. */
    private val resumeCheckpoints by lazy { com.orqen.harness.data.ResumeCheckpointStore(preferences) }
    /**
     * The bridges live in [AgentRunHost] for the whole process, so a run keeps going when the
     * screen (and this view model) is destroyed.
     */
    private val claudeRuntime: com.orqen.harness.runtime.ClaudeRuntimeBridge get() = AgentRunHost.claude
    private val dshRuntime: com.orqen.harness.runtime.DshRuntimeBridge get() = AgentRunHost.deepSeek
    private val installer = RuntimeInstaller(application)
    private val cloudStore = CloudBuildStore.create(application)
    private val cloudGitHubApi: GitHubApi = GitHubRestApi()
    private val cloudTokenProvider = GitHubCliTokenProvider { arguments -> runGitHubCli(arguments) }
    private var cloudBuildJob: Job? = null

    /**
     * True only while the cloud build job is genuinely advancing.
     *
     * A job that still reports active but has not persisted a build transition within
     * [com.orqen.harness.cloud.JobLivenessPolicy.DEFAULT_STALL_MILLIS] is cancelled so
     * `syncLatestCloudBuild()` / `resumePendingCloudCompletion()` are not blocked forever
     * by a coroutine that is waiting on an event nobody will deliver.
     */
    private fun cloudBuildJobAlive(): Boolean {
        val job = cloudBuildJob ?: return false
        if (!job.isActive) return false
        // The persisted record's timestamp is the real progress signal: the engine writes
        // it on every transition it reports.
        val lastProgress = _state.value.cloudBuild?.updatedAtMillis ?: 0L
        val stalled = com.orqen.harness.cloud.JobLivenessPolicy.isStalled(
            active = true,
            lastProgressAtMillis = lastProgress,
            nowMillis = System.currentTimeMillis(),
        )
        if (stalled) {
            job.cancel()
            cloudBuildJob = null
            return false
        }
        return true
    }
    @Volatile private var autoFixRepairInFlight: Boolean = false
    @Volatile private var turnHadCodeOrToolWork: Boolean = false
    @Volatile private var activeAutoFixRepairDone: kotlinx.coroutines.CompletableDeferred<Boolean>? = null
    private var pendingBuildOnlyAfterConnect = false
    @Volatile private var gitHubCredentialsReady = false
    private val workspaceGit = WorkspaceGit(installer, application.cacheDir)
    private var workspaceGitRefresh = 0L
    private val antigravityRuntime: com.orqen.harness.runtime.AntigravityRuntimeBridge get() = AgentRunHost.antigravity
    private val agentRegistry: com.orqen.harness.runtime.AgentRegistry get() = AgentRunHost.registry
    /** Batches provider deltas so a long answer does not recompose once per token. */
    private val streamCoalescer = StreamCoalescer()
    private var idleProcessCleanupJob: Job? = null
    /** The running swarm team, so it can be cancelled independently of the single-agent run. */
    private var swarmJob: Job? = null
    private var activeSwarmCoordinator: com.orqen.harness.swarm.SwarmCoordinator? = null
    private var streamFlushJob: Job? = null
    /** Coalesces composer-draft writes so typing does not hit the disk on every keystroke. */
    private var draftWriteJob: Job? = null
    private var streamingSessionId: String? = null
    private fun activeRuntime(): com.orqen.harness.runtime.RuntimeBridge = agentRegistry.require(_state.value.agentKind).runtime
    private val providerApi = ProviderApiClient(application)
    private fun appUpdater(): AppUpdater = AppUpdater(
        getApplication(),
        if (BuildConfig.DEBUG) preferences.debugUpdateManifestUrl else "",
    )
    @Volatile private var projectTerminalProcess: Process? = null
    @Volatile private var terminalProcess: Process? = null
    @Volatile private var projectTerminalProjectId: String? = null
    @Volatile private var projectTerminalStopRequested: Boolean = false
    @Volatile private var androidBuildProcess: Process? = null
    @Volatile private var androidBuildStopRequested: Boolean = false
    @Volatile private var androidLogcatProcess: Process? = null
    private var androidLogcatJob: kotlinx.coroutines.Job? = null
    private var diagnosticsJob: kotlinx.coroutines.Job? = null
    private var lastDiagnosticsRefreshAtElapsedMillis = 0L
    private var cachedRecentExitSummary: String? = null
    private var recentExitLoadedAtElapsedMillis = 0L
    private var pendingAndroidInstallId: String? = null
    private var pendingAndroidInstallLaunch = false
    private var androidLaunchAtMillis: Long? = null
    @Volatile private var setupCompletionHandled: Boolean = false
    @Volatile private var githubAuthProcess: Process? = null
    private var githubAuthJob: kotlinx.coroutines.Job? = null
    @Volatile private var lastOpenedAntigravityAuthUrl: String? = null
    private var activeRuntimeRequest: RuntimeRetryRequest? = null
    private val pendingFollowUps = java.util.ArrayDeque<QueuedFollowUp>()
    private val pendingInterjections = java.util.ArrayDeque<LiveInterjection>()
    @Volatile private var steeringToFollowUp: Boolean = false
    private val failedApiKeyIds = mutableSetOf<String>()
    private val folderMetadataCache = java.util.concurrent.ConcurrentHashMap<String, FolderMetadata>()
    private val folderCountsInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    // Writes are drained into a per-chat batch below so rapid activity frames do not
    // serialize hundreds of obsolete snapshots.
    private val transcriptWrites = Channel<TranscriptWrite>(Channel.UNLIMITED)
    private val initialAgentKind = AgentKind.fromStored(preferences.agentKind)
    private val initialPrimaryAgentKind = preferences.primaryAgentKind
        .takeIf(String::isNotBlank)
        ?.let(AgentKind::fromStored)
        ?: initialAgentKind
    private var antigravityModelRefresh: kotlinx.coroutines.Job? = null
    private var attemptedAntigravityUpgrade = false
    private val antigravityAuthController = AntigravityAuthController(
        application,
        preferences.antigravitySignedIn,
        preferences.antigravityAccountEmail,
    ) { signedIn, email ->
        if (!signedIn || preferences.antigravityAccountEmail != email.orEmpty()) {
            preferences.clearAntigravityModelCache()
        }
        preferences.antigravitySignedIn = signedIn
        preferences.antigravityAccountEmail = email.orEmpty()
        if (!signedIn) preferences.clearAgentConversations(AgentKind.ANTIGRAVITY)
    }
    private val _state = MutableStateFlow(
        AppUiState(
            startupMessage = str(R.string.vm_checking_device),
            onboardingComplete = preferences.onboardingComplete,
            backgroundSetupComplete = preferences.backgroundSetupComplete,
            initialLanguageSelected = preferences.initialLanguageSelected,
            agentKind = initialAgentKind,
            primaryAgentKind = initialPrimaryAgentKind,
            provider = preferences.loadProvider(vault, initialAgentKind),
            activeApiKeyName = vault.list(preferences.loadProvider(vault, initialAgentKind).kind.name)
                .firstOrNull(ApiKeyInfo::isActive)?.name,
            antigravityAuth = AntigravityAuthState(
                status = if (preferences.antigravitySignedIn) AntigravityAuthStatus.SIGNED_IN else AntigravityAuthStatus.SIGNED_OUT,
                message = preferences.antigravityAccountEmail.takeIf(String::isNotBlank)?.let { str(R.string.vm_connected_as, it) },
                accountEmail = preferences.antigravityAccountEmail.takeIf(String::isNotBlank),
            ),
            antigravityModel = preferences.antigravityModel,
            antigravityModels = preferences.antigravityModels,
            antigravityEffort = preferences.antigravityEffort,
            themeMode = runCatching { com.orqen.harness.ui.theme.AppThemeMode.valueOf(preferences.themeMode.uppercase()) }
                .getOrDefault(com.orqen.harness.ui.theme.AppThemeMode.DARK),
            languageCode = preferences.languageCode,
            aiReplyLanguage = preferences.aiReplyLanguage,
            projects = preferences.loadProjects(),
            githubAuthStatus = GitHubAuthStatus.DISCONNECTED,
            githubLogin = preferences.githubLogin.takeIf(String::isNotBlank),
            selectedDevStacks = preferences.selectedDevStacks.mapNotNull { name ->
                runCatching { DevStack.valueOf(name) }.getOrNull()
            }.toSet() + DevStack.WEB,
            // Only people updating from an earlier version get the dialog; a new install has nothing "new".
            showWhatsNew = preferences.onboardingComplete && preferences.whatsNewSeenVersionCode < BuildConfig.VERSION_CODE,
            backupFeatureSeen = preferences.backupFeatureSeen,
            intelligenceConfig = preferences.loadIntelligenceConfig(),
            telemetryDisplayConfig = preferences.loadTelemetryDisplayConfig(),
            allCloudBuilds = cloudStore.records().sortedByDescending { it.updatedAtMillis },
            githubActionsBuildOnly = cloudStore.buildOnlyEnabled,
        ),
    ).also {
        if (!preferences.onboardingComplete) preferences.whatsNewSeenVersionCode = BuildConfig.VERSION_CODE
        // Publish the stored engine configuration at startup so the very first agent
        // turn is already optimized, before the user opens settings.
        com.orqen.harness.intelligence.OrqenIntelligence.config = preferences.loadIntelligenceConfig()
    }

    fun dismissWhatsNew() {
        preferences.whatsNewSeenVersionCode = BuildConfig.VERSION_CODE
        _state.update { it.copy(showWhatsNew = false) }
    }

    fun markBackupFeatureSeen() {
        if (_state.value.backupFeatureSeen) return
        preferences.backupFeatureSeen = true
        _state.update { it.copy(backupFeatureSeen = true) }
    }

    init {
        viewModelScope.launch {
            AndroidAppInstaller.events.collect { event ->
                if (event.operationId != pendingAndroidInstallId) return@collect
                val project = _state.value.activeProject
                val launchRequested = pendingAndroidInstallLaunch
                pendingAndroidInstallId = null
                pendingAndroidInstallLaunch = false
                if (event.success) {
                    if (event.launched) androidLaunchAtMillis = System.currentTimeMillis()
                    val message = when {
                        event.launched -> str(R.string.an_app_installed_launched)
                        launchRequested -> str(R.string.an_app_installed_no_launcher)
                        else -> str(R.string.an_apk_installed)
                    }
                    _state.update {
                        it.copy(
                            androidBuildRunning = false,
                            androidBuildPhase = AndroidBuildPhase.SUCCEEDED,
                            androidBuildStage = AndroidBuildStage.COMPLETE,
                            androidBuildMessage = message,
                            androidBuildFinishedAtMillis = System.currentTimeMillis(),
                            toastMessage = message,
                        )
                    }
                    project?.let { saveAndroidBuildRecord(it.id) }
                    refreshAndroidApkInfo()
                } else {
                    val message = event.message ?: str(R.string.an_apk_install_failed)
                    _state.update {
                        it.copy(
                            androidBuildRunning = false,
                            androidBuildPhase = AndroidBuildPhase.FAILED,
                            androidBuildStage = AndroidBuildStage.FAILED,
                            androidBuildMessage = message,
                            androidBuildIssues = listOf(AndroidBuildIssue(title = str(R.string.rt_apk_install_failed), detail = message)),
                            androidBuildFinishedAtMillis = System.currentTimeMillis(),
                            toastMessage = message,
                        )
                    }
                    project?.let { saveAndroidBuildRecord(it.id) }
                }
            }
        }
        // GitHub's official CLI owns its OAuth credential. Remove credentials from
        // the retired custom OAuth implementation and discover the real CLI status.
        vault.remove(LEGACY_GITHUB_TOKEN_KEY)
        viewModelScope.launch { refreshGitHubConnection() }
        RuntimeSetupController.restore(application)
        viewModelScope.launch(Dispatchers.IO) {
            for (pending in transcriptWrites) {
                delay(TRANSCRIPT_WRITE_DEBOUNCE_MS)
                val latestByChat = linkedMapOf((pending.projectId to pending.chatId) to pending)
                while (true) {
                    val next = transcriptWrites.tryReceive().getOrNull() ?: break
                    latestByChat[next.projectId to next.chatId] = next
                }
                latestByChat.values.forEach { latest ->
                    preferences.saveMessages(latest.projectId, latest.chatId, latest.messages)
                }
            }
        }
        AgentRunHost.attachClient()
        viewModelScope.launch { AgentRunHost.events.collect(::onRuntimeEvent) }
        viewModelScope.launch {
            antigravityAuthController.state.collect { auth ->
                val previous = _state.value.antigravityAuth
                val signedIn = auth.status == AntigravityAuthStatus.SIGNED_IN
                val accountChanged = previous.accountEmail != auth.accountEmail
                if (!signedIn || accountChanged) antigravityModelRefresh?.cancel()
                _state.update { current ->
                    val updated = current.copy(antigravityAuth = auth)
                    if (signedIn && !accountChanged && previous.status == AntigravityAuthStatus.SIGNED_IN) {
                        updated
                    } else {
                        updated.copy(
                            antigravityModelsLoading = false,
                            antigravityModels = if (signedIn) preferences.antigravityModels else emptyList(),
                            antigravityModel = if (signedIn) preferences.antigravityModel else "",
                        )
                    }
                }
                if (signedIn && (accountChanged || previous.status != AntigravityAuthStatus.SIGNED_IN)) {
                    refreshAntigravityModels(quiet = true)
                }
                auth.authorizationUrl?.takeIf { it != lastOpenedAntigravityAuthUrl }?.let { url ->
                    lastOpenedAntigravityAuthUrl = url
                    runCatching {
                        getApplication<Application>().startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }.onFailure {
                        _state.update { state -> state.copy(toastMessage = str(R.string.vm_browser_open_failed_signin)) }
                    }
                }
            }
        }
        if (!preferences.antigravitySignedIn && antigravityAuthController.hasOfficialCredential() &&
            installer.requiredAntigravityUpdate() == null
        ) {
            viewModelScope.launch { antigravityAuthController.beginLogin() }
        }
        if (!preferences.legacySeededCredentialRemoved) {
            vault.remove(ProviderKind.CUSTOM.name)
            preferences.legacySeededCredentialRemoved = true
            _state.update { current ->
                if (current.provider.kind == ProviderKind.CUSTOM) {
                    current.copy(provider = current.provider.copy(hasSecret = false))
                } else current
            }
        }
        if (
            BuildConfig.TEST_OPENROUTER_API_KEY.isNotBlank() &&
            preferences.testProviderDefaultsVersion < TEST_PROVIDER_DEFAULTS_VERSION
        ) {
            val testProvider = ProviderProfile(
                kind = ProviderKind.CUSTOM,
                baseUrl = TEST_OPENROUTER_BASE_URL,
                model = TEST_OPENROUTER_MODEL,
                hasSecret = true,
            )
            vault.put(ProviderKind.CUSTOM.name, BuildConfig.TEST_OPENROUTER_API_KEY)
            preferences.saveProvider(testProvider, _state.value.agentKind)
            preferences.testProviderDefaultsVersion = TEST_PROVIDER_DEFAULTS_VERSION
            _state.update { it.copy(provider = testProvider) }
        }

        // Remove empty quick projects in the background. Reading every transcript and walking
        // every workspace on the main thread froze startup on a white screen for large projects (#85).
        viewModelScope.launch(Dispatchers.IO) {
            val removedIds = runCatching {
                preferences.loadProjects().filter { project ->
                    project.kind == ProjectKind.QUICK_PROJECT && isEmptyQuickProject(project.id)
                }.map { it.id }.toSet()
            }.getOrDefault(emptySet())
            if (removedIds.isEmpty()) return@launch
            withContext(Dispatchers.Main) {
                val openIds = setOfNotNull(_state.value.activeProject?.id)
                val toRemove = removedIds - openIds
                if (toRemove.isEmpty()) return@withContext
                _state.update { current -> current.copy(projects = current.projects.filterNot { it.id in toRemove }) }
                preferences.saveProjects(_state.value.projects)
                withContext(Dispatchers.IO) {
                    toRemove.forEach { id ->
                        File(application.filesDir, "workspaces/$id").deleteRecursively()
                        terminalHistoryFile(id).delete()
                        preferences.deleteProjectChats(id)
                    }
                }
            }
        }
    }

    init {
        viewModelScope.launch {
            _state.map { current ->
                current.startupStage == StartupStage.READY &&
                    current.agentKind == AgentKind.ANTIGRAVITY &&
                    current.agentInstalling == null && current.agentUpdating == null &&
                    !current.agentUpdatesChecking && !current.isRunning &&
                    current.apiPingStatus != ApiPingStatus.PINGING &&
                    current.antigravityAuth.status in ANTIGRAVITY_IDLE_AUTH_STATES
            }.distinctUntilChanged().collect { eligible ->
                if (eligible && !attemptedAntigravityUpgrade) {
                    attemptedAntigravityUpgrade = true
                    installer.requiredAntigravityUpdate()?.let { update ->
                        _state.update { it.copy(agentUpdates = it.agentUpdates + (AgentKind.ANTIGRAVITY to update)) }
                        updateAgent(AgentKind.ANTIGRAVITY)
                    }
                }
            }
        }
        viewModelScope.launch {
            delay(3_000)
            refreshAntigravityModelsIfStale()
        }
    }

    /** Cheap check: stops at the first chat transcript or user file instead of scanning everything. */
    private fun isEmptyQuickProject(projectId: String): Boolean {
        if (preferences.hasChatContent(projectId)) return false
        val workspaceDir = File(getApplication<Application>().filesDir, "workspaces/$projectId")
        if (!workspaceDir.isDirectory) return true
        return workspaceDir.walkTopDown().none { file ->
                file.isFile && !file.name.startsWith(".claude") && file.name != ".pocket-dev-stacks.json"
            }
    }

    val state: StateFlow<AppUiState> = _state.asStateFlow()

    init {
        // Context limits, permission mode and resume prompt exist before the first screen,
        // so the top-bar ring never starts from a wrong default.
        refreshAgentSettings()
        // The run host applies interjections at a session boundary; the transcript cards have to
        // leave the composer at that moment, not when the whole task ends.
        AgentRunHost.onSteeringApplied = { applied -> onInterjectionsApplied(applied) }
    }

    private val _terminalLines = MutableStateFlow<List<TerminalOutputLine>>(emptyList())
    val terminalLines: StateFlow<List<TerminalOutputLine>> = _terminalLines.asStateFlow()

    private val _isTerminalRunning = MutableStateFlow(false)
    val isTerminalRunning: StateFlow<Boolean> = _isTerminalRunning.asStateFlow()

    private val _terminalLiveOutput = MutableStateFlow("")
    val terminalLiveOutput: StateFlow<String> = _terminalLiveOutput.asStateFlow()

    private val _terminalCurrentCommand = MutableStateFlow<String?>(null)
    val terminalCurrentCommand: StateFlow<String?> = _terminalCurrentCommand.asStateFlow()

    fun runTerminalCommand(cmd: String) {
        val command = cmd.trim()
        if (command.isBlank() || _isTerminalRunning.value) return
        if (command == "clear") {
            _terminalLines.value = emptyList()
            return
        }
        // The permission policy runs before anything is executed.
        val category = com.orqen.harness.runtime.PermissionPolicy.categoriseCommand(command)
        val allowed = permissionAllows(
            category = category,
            detail = command.take(MAX_PERMISSION_DETAIL_CHARS),
            scopeKey = command.take(MAX_PERMISSION_SCOPE_CHARS),
        ) { runTerminalCommand(command) }
        if (!allowed) return
        executeTerminalCommand(command)
    }

    /** Runs an approved terminal command. */
    private fun executeTerminalCommand(command: String) {
        _isTerminalRunning.value = true
        _terminalCurrentCommand.value = command
        _terminalLiveOutput.value = ""
        viewModelScope.launch {
            val (output, exitCode) = withContext(Dispatchers.IO) {
                runCatching {
                    if (!installer.isInstalled()) {
                        return@runCatching str(R.string.vm_linux_not_ready) to 1
                    }
                    val runtime = installer.installedRuntime()
                    val workspace = File(getApplication<Application>().filesDir, "workspaces/terminal").apply { mkdirs() }
                    val preparedCommand = prepareInteractiveShellCommand(command)
                    val proc = installer.process(
                        proot = runtime.proot,
                        rootfs = runtime.rootfs,
                        workspace = workspace,
                        environment = emptyMap(),
                        guestCommand = listOf("/usr/bin/bash", "-c", preparedCommand),
                    )
                    terminalProcess = proc
                    val native = proc as? NativeSpawnProcess
                    var offset = 0L
                    val streamed = StringBuilder()
                    var autoConfirmed = false
                    while (proc.isAlive || (native?.outputFile?.length() ?: 0L) > offset) {
                        val file = native?.outputFile
                        val available = (file?.length() ?: 0L) - offset
                        if (file == null || available <= 0) {
                            Thread.sleep(50)
                            continue
                        }
                        val bytes = ByteArray(minOf(available, 16L * 1024).toInt())
                        val count = RandomAccessFile(file, "r").use { input ->
                            input.seek(offset)
                            input.read(bytes)
                        }
                        if (count > 0) {
                            offset += count
                            streamed.append(bytes.decodeToString(0, count))
                            _terminalLiveOutput.value = sanitizeTerminalOutput(streamed.toString())
                                .trimEnd()
                                .takeLast(MAX_PROJECT_TERMINAL_OUTPUT)
                            if (!autoConfirmed && shouldAutoConfirmPackageCommand(command, streamed.toString())) {
                                proc.outputStream.write("y\n".toByteArray())
                                proc.outputStream.flush()
                                autoConfirmed = true
                            }
                        }
                    }
                    val exit = proc.waitFor()
                    runCatching { proc.outputStream.close() }
                    val out = sanitizeTerminalOutput(streamed.toString()).trim()
                    val finalOut = if (out.isNotEmpty() || exit == 0) out else str(R.string.vm_process_exited_code, exit)
                    finalOut to exit
                }.getOrElse { str(R.string.vm_error_with_message, it.message.orEmpty()) to 1 }
            }
            _terminalLines.update { it + TerminalOutputLine(command = command, output = output, exitCode = exitCode) }
            _terminalLiveOutput.value = ""
            _terminalCurrentCommand.value = null
            _isTerminalRunning.value = false
            terminalProcess = null
        }
    }

    fun sendTerminalInput(text: String) {
        sendProcessInput(terminalProcess, text)
    }

    fun interruptTerminalCommand() {
        interruptProcess(terminalProcess)
    }

    fun clearTerminal() {
        _terminalLines.value = emptyList()
    }

    fun requestProjectTerminalCommand(command: String) {
        val normalized = command.trim()
        if (normalized.isBlank() || _state.value.projectTerminalRunning || _state.value.androidBuildRunning || projectTerminalProcess?.isAlive == true) return
        if (requiresAndroidToolchain(normalized) && !installer.isStackInstalled(DevStack.ANDROID)) {
            _state.update {
                it.copy(toastMessage = str(R.string.vm_android_tools_missing))
            }
            return
        }
        if (isDestructiveTerminalCommand(normalized)) {
            _state.update { it.copy(pendingTerminalCommand = normalized) }
        } else {
            runProjectTerminalCommand(normalized)
        }
    }

    fun prepareProjectTerminalCommand(command: String) {
        val project = _state.value.activeProject ?: return
        if (command.isBlank() || _state.value.projectTerminalRunning || _state.value.androidBuildRunning) return
        _state.update {
            it.copy(
                projectTerminalCwd = projectGuestRoot(project),
                projectTerminalDraft = command.trim(),
            )
        }
    }

    fun consumeProjectTerminalDraft() {
        _state.update { it.copy(projectTerminalDraft = null) }
    }

    fun openProjectTerminal() {
        val project = _state.value.activeProject ?: return
        if (_state.value.projectTerminalRunning || _state.value.androidBuildRunning) return
        _state.update { it.copy(projectTerminalCwd = projectGuestRoot(project)) }
    }

    /**
     * Stages everything, commits with [message] and pushes the current branch (#57, #79).
     * Runs in the project terminal so the user sees git's own output. Uses the GitHub account
     * connected in Settings (through gh's credential helper) when there is one.
     */
    fun commitAndPushProject(message: String) {
        val allowed = permissionAllows(
            category = com.orqen.harness.runtime.PermissionCategory.GIT_OPERATION,
            detail = "git commit and push",
            scopeKey = message.take(MAX_PERMISSION_SCOPE_CHARS),
        ) { commitAndPushProject(message) }
        if (!allowed) return
        val project = _state.value.activeProject ?: return
        if (_state.value.projectTerminalRunning || _state.value.androidBuildRunning || _state.value.isRunning) return
        val commitMessage = message.trim().ifBlank { str(R.string.git_default_commit_message) }
        val scriptPath = "/tmp/orqen-git-push.sh"
        val written = runCatching {
            val hostScript = File(installer.installedRuntime().rootfs, scriptPath.removePrefix("/"))
            hostScript.parentFile?.mkdirs()
            hostScript.writeText(gitCommitAndPushScript(commitMessage, RuntimeInstaller.GITHUB_CLI_GUEST_PATH))
        }.isSuccess
        if (!written) {
            _state.update { it.copy(toastMessage = str(R.string.vm_linux_not_ready)) }
            return
        }
        _state.update { it.copy(projectTerminalCwd = projectGuestRoot(project), toastMessage = str(R.string.git_push_started)) }
        // Git moves received objects out of quarantine, so they must be real hard links.
        runProjectTerminalCommand("bash $scriptPath", emulateHardLinks = false) { exitCode ->
            _state.update {
                it.copy(toastMessage = if (exitCode == 0) str(R.string.git_push_done) else str(R.string.git_push_failed))
            }
        }
    }

    fun confirmProjectTerminalCommand() {
        val command = _state.value.pendingTerminalCommand ?: return
        _state.update { it.copy(pendingTerminalCommand = null) }
        runProjectTerminalCommand(command)
    }

    fun cancelProjectTerminalCommand() {
        _state.update { it.copy(pendingTerminalCommand = null) }
    }

    private fun runProjectTerminalCommand(
        command: String,
        emulateHardLinks: Boolean = true,
        onFinished: ((Int) -> Unit)? = null,
    ) {
        val project = _state.value.activeProject ?: return
        if (_state.value.projectTerminalRunning || _state.value.androidBuildRunning) return
        val startingCwd = _state.value.projectTerminalCwd
        val existingLines = _state.value.projectTerminalLines
        projectTerminalStopRequested = false
        val requestedPreviewUrl = detectServerUrl(command)
        _state.update {
            it.copy(
                projectTerminalRunning = true,
                projectTerminalLiveOutput = "",
                projectTerminalCommand = command,
                pendingTerminalCommand = null,
                previewReady = it.previewReady || requestedPreviewUrl != null,
                previewUrl = requestedPreviewUrl ?: it.previewUrl,
            )
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { runProjectTerminalProcess(project.id, command, startingCwd, emulateHardLinks) }
                    .getOrElse { error ->
                        ProjectTerminalResult(
                            output = str(R.string.vm_terminal_error, error.message ?: error::class.java.simpleName),
                            exitCode = 1,
                            cwd = startingCwd,
                        )
                    }
            }
            val completedLine = TerminalOutputLine(
                command = command,
                output = result.output.ifBlank {
                    if (result.exitCode == 0) "" else str(R.string.vm_process_exited_code, result.exitCode)
                },
                exitCode = result.exitCode,
            )
            val updatedLines = (existingLines + completedLine).takeLast(MAX_PROJECT_TERMINAL_HISTORY)
            saveProjectTerminal(project.id, result.cwd, updatedLines)
            if (_state.value.activeProject?.id == project.id) {
                _state.update {
                    it.copy(
                        projectTerminalLines = updatedLines,
                        projectTerminalLiveOutput = "",
                        projectTerminalRunning = false,
                        projectTerminalCwd = result.cwd,
                        projectTerminalCommand = null,
                    )
                }
                refreshProjectFiles()
            }
            projectTerminalProcess = null
            projectTerminalProjectId = null
            projectTerminalStopRequested = false
            onFinished?.invoke(result.exitCode)
        }
    }

    fun stopProjectTerminalCommand() {
        if (!_state.value.projectTerminalRunning) return
        projectTerminalStopRequested = true
        viewModelScope.launch(Dispatchers.IO) {
            projectTerminalProcess?.destroy()
            delay(400)
            if (projectTerminalProcess?.isAlive == true) projectTerminalProcess?.destroyForcibly()
        }
    }

    fun sendProjectTerminalInput(text: String) {
        sendProcessInput(projectTerminalProcess, text)
    }

    fun interruptProjectTerminalCommand() {
        interruptProcess(projectTerminalProcess)
    }

    fun clearProjectTerminal() {
        val project = _state.value.activeProject ?: return
        if (_state.value.projectTerminalRunning) return
        _state.update { it.copy(projectTerminalLines = emptyList(), projectTerminalLiveOutput = "") }
        saveProjectTerminal(project.id, _state.value.projectTerminalCwd, emptyList())
    }

    fun refreshDeveloperDiagnostics() {
        if (diagnosticsJob?.isActive == true) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastDiagnosticsRefreshAtElapsedMillis < DIAGNOSTICS_REFRESH_COOLDOWN_MS) return
        _state.update { it.copy(diagnostics = it.diagnostics.copy(loading = true)) }
        diagnosticsJob = viewModelScope.launch {
            try {
                val snapshot = withContext(Dispatchers.IO) { collectDeveloperDiagnostics() }
                lastDiagnosticsRefreshAtElapsedMillis = SystemClock.elapsedRealtime()
                _state.update { it.copy(diagnostics = snapshot) }
            } finally {
                diagnosticsJob = null
            }
        }
    }

    private fun scheduleIdleProcessCleanup() {
        idleProcessCleanupJob?.cancel()
        idleProcessCleanupJob = viewModelScope.launch(Dispatchers.IO) {
            delay(IDLE_PROCESS_CLEANUP_DELAY_MS)
            val current = _state.value
            if (!current.isRunning && !current.projectTerminalRunning && !current.androidBuildRunning && !current.cloudBuildRunning) {
                runCatching { claudeRuntime.stopActiveSession() }
                runCatching { dshRuntime.stopActiveSession() }
                runCatching { antigravityRuntime.stopActiveSession() }
            }
        }
    }

    fun stopInactiveDeveloperProcesses() {
        viewModelScope.launch(Dispatchers.IO) {
            val current = _state.value
            if (!current.isRunning) {
                runCatching { claudeRuntime.stopActiveSession() }
                runCatching { dshRuntime.stopActiveSession() }
                runCatching { antigravityRuntime.stopActiveSession() }
            }
            if (!current.projectTerminalRunning) {
                projectTerminalProcess?.takeIf(Process::isAlive)?.destroyForcibly()
                projectTerminalProcess = null
            }
            if (!current.androidBuildRunning) {
                androidBuildProcess?.takeIf(Process::isAlive)?.destroyForcibly()
                androidBuildProcess = null
            }
            withContext(Dispatchers.Main) {
                _state.update { it.copy(toastMessage = str(R.string.diagnostics_inactive_stopped)) }
                lastDiagnosticsRefreshAtElapsedMillis = 0L
                refreshDeveloperDiagnostics()
            }
        }
    }

    fun clearDeveloperRuntimeCache() {
        val current = _state.value
        if (current.isRunning || current.projectTerminalRunning || current.androidBuildRunning) {
            _state.update { it.copy(toastMessage = str(R.string.diagnostics_cache_busy)) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            getApplication<Application>().cacheDir.listFiles().orEmpty()
                .filter { it.isFile && it.name.startsWith("runtime-output-") }
                .forEach { runCatching { it.delete() } }
            withContext(Dispatchers.Main) {
                _state.update { it.copy(toastMessage = str(R.string.diagnostics_cache_cleared)) }
                lastDiagnosticsRefreshAtElapsedMillis = 0L
                refreshDeveloperDiagnostics()
            }
        }
    }

    /** Drops only rebuildable or already-persisted data when Android reports memory pressure. */
    fun releaseMemoryCaches() {
        folderMetadataCache.clear()
        cachedRecentExitSummary = null
        _state.update { current ->
            current.copy(
                projectTerminalLines = current.projectTerminalLines.takeLast(MEMORY_PRESSURE_TERMINAL_LINES),
                projectTerminalLiveOutput = current.projectTerminalLiveOutput.takeLast(MEMORY_PRESSURE_TEXT_CHARS),
                androidBuildLog = current.androidBuildLog.takeLast(MEMORY_PRESSURE_TEXT_CHARS),
                androidLogcat = current.androidLogcat.copy(
                    lines = current.androidLogcat.lines.takeLast(MEMORY_PRESSURE_LOGCAT_LINES),
                ),
            )
        }
    }

    private fun collectDeveloperDiagnostics(): DeveloperDiagnostics {
        val current = _state.value
        val memory = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        val runtime = Runtime.getRuntime()
        val active = buildList {
            if (current.isRunning) add(current.agentKind.title)
            if (current.projectTerminalRunning || projectTerminalProcess?.isAlive == true) add(str(R.string.an_process_project_terminal))
            if (terminalProcess?.isAlive == true) add(str(R.string.an_process_quick_terminal))
            if (current.androidBuildRunning || androidBuildProcess?.isAlive == true) add(str(R.string.an_android_build))
            if (current.androidLogcat.running || androidLogcatProcess?.isAlive == true) add(str(R.string.android_logcat_tab))
        }
        val runtimeCache = getApplication<Application>().cacheDir.listFiles().orEmpty()
            .asSequence()
            .filter { it.isFile && it.name.startsWith("runtime-output-") }
            .sumOf(File::length)
        return DeveloperDiagnostics(
            appPssBytes = memory.totalPss.toLong() * 1_024L,
            javaHeapBytes = runtime.totalMemory() - runtime.freeMemory(),
            javaHeapMaxBytes = runtime.maxMemory(),
            activeProcesses = active,
            messageCount = current.messages.size,
            liveActivityCount = current.liveProcess.size,
            terminalBufferBytes = utf8SizeInBytes(current.projectTerminalLiveOutput) +
                current.projectTerminalLines.sumOf { utf8SizeInBytes(it.output) },
            buildLogBytes = utf8SizeInBytes(current.androidBuildLog),
            logcatLines = current.androidLogcat.lines.size,
            fileEntries = current.workspaceFiles.size,
            runtimeCacheBytes = runtimeCache,
            recentExit = recentAppExitSummary(),
            refreshedAtMillis = System.currentTimeMillis(),
        )
    }

    private fun recentAppExitSummary(): String? {
        val now = SystemClock.elapsedRealtime()
        if (now - recentExitLoadedAtElapsedMillis < RECENT_EXIT_CACHE_MS) return cachedRecentExitSummary
        recentExitLoadedAtElapsedMillis = now
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val manager = getApplication<Application>().getSystemService(ActivityManager::class.java)
        val exit = manager.getHistoricalProcessExitReasons(getApplication<Application>().packageName, 0, 8)
            .firstOrNull { info ->
                info.reason == android.app.ApplicationExitInfo.REASON_ANR ||
                    info.reason == android.app.ApplicationExitInfo.REASON_CRASH ||
                    info.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE ||
                    info.reason == android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ||
                    info.reason == android.app.ApplicationExitInfo.REASON_LOW_MEMORY
            } ?: run {
                cachedRecentExitSummary = null
                return null
            }
        val reason = when (exit.reason) {
            android.app.ApplicationExitInfo.REASON_ANR -> "ANR"
            android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> str(R.string.an_exit_low_memory)
            android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> str(R.string.an_exit_excessive_resources)
            android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> str(R.string.an_exit_native_crash)
            else -> str(R.string.an_exit_crash)
        }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(exit.timestamp))
        return ("$reason · $time" + exit.description?.takeIf(String::isNotBlank)?.let { " · ${it.take(160)}" }.orEmpty())
            .also { cachedRecentExitSummary = it }
    }

    private fun runProjectTerminalProcess(
        projectId: String,
        command: String,
        cwd: String,
        emulateHardLinks: Boolean,
    ): ProjectTerminalResult {
        if (!installer.isInstalled()) return ProjectTerminalResult(str(R.string.vm_linux_not_ready), 1, cwd)
        val installed = installer.installedRuntime()
        val project = _state.value.projects.firstOrNull { it.id == projectId }
            ?: _state.value.activeProject?.takeIf { it.id == projectId }
            ?: return ProjectTerminalResult(str(R.string.vm_project_unavailable), 1, cwd)
        val workspace = projectWorkspaceRoot(project)
        val guestWorkspacePath = projectGuestRoot(project)
        val marker = "__ORQEN_CWD_${UUID.randomUUID()}__"
        val preparedCommand = prepareInteractiveShellCommand(command)
        val script = """
            cd -- ${shellQuote(cwd)} || exit 1
            $preparedCommand
            orqen_status=${'$'}?
            printf '\n$marker%s\n' "${'$'}PWD"
            exit ${'$'}orqen_status
        """.trimIndent()
        val process = installer.process(
            proot = installed.proot,
            rootfs = installed.rootfs,
            workspace = workspace,
            environment = emptyMap(),
            guestCommand = listOf("/usr/bin/bash", "-lc", script),
            guestWorkspacePath = guestWorkspacePath,
            emulateHardLinks = emulateHardLinks,
        )
        projectTerminalProcess = process
        projectTerminalProjectId = projectId
        if (projectTerminalStopRequested) process.destroy()
        val native = process as? NativeSpawnProcess
            ?: return ProjectTerminalResult(str(R.string.vm_unsupported_terminal_process), 1, cwd)
        var offset = 0L
        val output = StringBuilder()
        var autoConfirmed = false
        while (process.isAlive || native.outputFile.length() > offset) {
            val available = native.outputFile.length() - offset
            if (available <= 0) {
                Thread.sleep(50)
                continue
            }
            val bytes = ByteArray(minOf(available, 16L * 1024).toInt())
            val count = RandomAccessFile(native.outputFile, "r").use { file ->
                file.seek(offset)
                file.read(bytes)
            }
            if (count > 0) {
                offset += count
                output.append(bytes.decodeToString(0, count))
                val visible = sanitizeTerminalOutput(output.toString().substringBefore(marker))
                    .takeLast(MAX_PROJECT_TERMINAL_OUTPUT)
                if (!autoConfirmed && shouldAutoConfirmPackageCommand(command, visible)) {
                    process.outputStream.write("y\n".toByteArray())
                    process.outputStream.flush()
                    autoConfirmed = true
                }
                val detectedPreviewUrl = detectPreviewUrl(visible)
                _state.update { current ->
                    if (current.activeProject?.id == projectId) {
                        current.copy(
                            projectTerminalLiveOutput = visible,
                            previewReady = current.previewReady || detectedPreviewUrl != null,
                            previewUrl = detectedPreviewUrl ?: current.previewUrl,
                        )
                    } else current
                }
            }
        }
        val exitCode = process.waitFor()
        runCatching { process.outputStream.close() }
        val raw = output.toString()
        val cwdAfter = raw.substringAfter(marker, "")
            .lineSequence()
            .firstOrNull()
            ?.trim()
            ?.takeIf { it == guestWorkspacePath || it.startsWith("$guestWorkspacePath/") }
            ?: cwd
        val cleanOutput = sanitizeTerminalOutput(raw.substringBefore(marker))
            .trim()
            .takeLast(MAX_PROJECT_TERMINAL_OUTPUT)
        return ProjectTerminalResult(cleanOutput, exitCode, cwdAfter)
    }

    private fun sendProcessInput(process: Process?, text: String) {
        if (process?.isAlive != true || text.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                process.outputStream.write((text + "\n").toByteArray())
                process.outputStream.flush()
            }.onFailure {
                _state.update { current -> current.copy(toastMessage = str(R.string.vm_process_not_accepting_input)) }
            }
        }
    }

    private fun interruptProcess(process: Process?) {
        if (process?.isAlive != true) return
        viewModelScope.launch(Dispatchers.IO) {
            (process as? NativeSpawnProcess)?.interrupt() ?: process.destroy()
        }
    }

    /**
     * Package management must never block on Y/N, locale, timezone, service-restart,
     * or config-file dialogs in the phone UI. Other commands remain interactive and
     * can receive input through [sendProcessInput].
     */
    private fun prepareInteractiveShellCommand(command: String): String {
        val normalizedApt = command
            .replace(Regex("(?<![\\w-])sudo\\s+apt(?:-get)?\\s+"), "apt-get ")
            .replace(Regex("(?<![\\w-])apt\\s+"), "apt-get ")
            .replace(
                Regex("(?<![\\w-])apt-get\\s+(install|upgrade|full-upgrade|dist-upgrade|remove|autoremove|fix-broken)\\b"),
                "apt-get -y -o Dpkg::Options::=--force-confold $1",
            )
        return "export DEBIAN_FRONTEND=noninteractive APT_LISTCHANGES_FRONTEND=none UCF_FORCE_CONFFOLD=1 NEEDRESTART_MODE=a TZ=Etc/UTC LC_ALL=C.UTF-8; $normalizedApt"
    }

    private fun shouldAutoConfirmPackageCommand(command: String, output: String): Boolean {
        val packageCommand = Regex("(?i)(^|[;&|]\\s*)(sudo\\s+)?(apt|apt-get|dpkg)\\b").containsMatchIn(command)
        if (!packageCommand) return false
        val tail = output.takeLast(500)
        return Regex("(?i)(do you want to continue|continue\\?)\\s*\\[[Yy]/[Nn]\\]").containsMatchIn(tail)
    }

    private fun isDestructiveTerminalCommand(command: String): Boolean {
        val normalized = command.lowercase().replace(Regex("\\s+"), " ")
        return listOf(
            "rm -rf", "rm -fr", "git reset --hard", "git clean -f", "git push --force",
            "mkfs", "dd if=", "chmod -r 777", "shutdown", "reboot", ":(){", "kill \$(pgrep", "pkill -f",
        ).any(normalized::contains) || Regex("(curl|wget).*(\\||>)\\s*(sh|bash)").containsMatchIn(normalized)
    }

    private fun detectPreviewUrl(output: String): String? {
        val match = Regex("https?://(?:localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0):(\\d{2,5})(?:/[^\\s]*)?")
            .findAll(output)
            .lastOrNull()
            ?: return null
        val port = match.groupValues[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return "http://127.0.0.1:$port/"
    }

    private fun detectServerUrl(command: String): String? {
        val match = Regex("""python(?:3)?\s+-m\s+http\.server(?:\s+(\d{2,5}))?""")
            .find(command)
            ?: return null
        val port = match.groupValues.getOrNull(1)?.toIntOrNull() ?: 8000
        return port.takeIf { it in 1..65535 }?.let { "http://127.0.0.1:$it/" }
    }

    private fun shellQuote(value: String): String = "'${value.replace("'", "'\\''")}'"

    private fun terminalHistoryFile(projectId: String): File =
        File(getApplication<Application>().filesDir, "terminal-history/$projectId.json")

    private fun loadProjectTerminal(project: Project): ProjectTerminalSnapshot {
        val file = terminalHistoryFile(project.id)
        val guestRoot = projectGuestRoot(project)
        if (!file.isFile) return ProjectTerminalSnapshot(cwd = guestRoot)
        return runCatching {
            val root = JSONObject(file.readText())
            val array = root.optJSONArray("lines") ?: JSONArray()
            val lines = (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                TerminalOutputLine(
                    id = item.optString("id").ifBlank { UUID.randomUUID().toString() },
                    command = item.optString("command"),
                    output = item.optString("output"),
                    exitCode = item.optInt("exitCode"),
                )
            }
            ProjectTerminalSnapshot(
                lines = lines.takeLast(MAX_PROJECT_TERMINAL_HISTORY),
                cwd = root.optString("cwd", guestRoot).takeIf {
                    it == guestRoot || it.startsWith("$guestRoot/")
                } ?: guestRoot,
            )
        }.getOrDefault(ProjectTerminalSnapshot(cwd = guestRoot))
    }

    private fun saveProjectTerminal(projectId: String, cwd: String, lines: List<TerminalOutputLine>) {
        runCatching {
            val file = terminalHistoryFile(projectId)
            file.parentFile?.mkdirs()
            val array = JSONArray()
            lines.takeLast(MAX_PROJECT_TERMINAL_HISTORY).forEach { line ->
                array.put(
                    JSONObject()
                        .put("id", line.id)
                        .put("command", line.command)
                        .put("output", line.output.takeLast(MAX_PROJECT_TERMINAL_OUTPUT))
                        .put("exitCode", line.exitCode),
                )
            }
            file.writeText(JSONObject().put("cwd", cwd).put("lines", array).toString())
        }
    }

    private fun projectGuestRoot(project: Project): String = "/workspace/${project.slug}"

    private fun projectWorkspaceRoot(project: Project): File {
        val base = File(getApplication<Application>().filesDir, "workspaces/${project.id}")
            .apply { mkdirs() }
            .canonicalFile
        if (project.rootPath.isBlank()) return base
        val selected = File(base, project.rootPath).canonicalFile
        require(selected.toPath().startsWith(base.toPath())) { str(R.string.vm_unsafe_project_root) }
        return selected.apply { mkdirs() }
    }

    fun buildAndRunAndroidApp() {
        performAndroidAction(AndroidAction.BUILD_AND_RUN)
    }

    fun performAndroidAction(action: AndroidAction) {
        // GitHub Actions Build Only: never compile an APK on the device.
        if (cloudStore.buildOnlyEnabled &&
            action in setOf(AndroidAction.BUILD, AndroidAction.FORCE_BUILD, AndroidAction.BUILD_AND_RUN)
        ) {
            startCloudBuildOrAskRepository()
            return
        }
        when (action) {
            AndroidAction.BUILD -> {
                if (!completeFromReusableApk(action, launch = false)) startAndroidGradleTask("assembleDebug", action)
            }
            AndroidAction.FORCE_BUILD -> startAndroidGradleTask("assembleDebug", action)
            AndroidAction.INSTALL -> installLatestAndroidApk(launch = false, action = action)
            AndroidAction.RUN -> runLatestAndroidApk()
            AndroidAction.BUILD_AND_RUN -> {
                if (!completeFromReusableApk(action, launch = true)) startAndroidGradleTask("assembleDebug", action)
            }
            AndroidAction.CLEAN -> startAndroidGradleTask("clean", action)
            AndroidAction.NONE -> Unit
        }
    }

    private fun completeFromReusableApk(action: AndroidAction, launch: Boolean): Boolean {
        val current = _state.value
        val project = current.activeProject ?: return false
        if (current.isRunning || current.projectTerminalRunning || current.androidBuildRunning) return false
        val workspace = findAndroidProjectRoot(projectWorkspaceRoot(project)) ?: return false
        val apk = findReusableDebugApk(workspace) ?: return false
        if (launch) {
            if (AndroidAppInstaller.openIfAlreadyInstalled(getApplication(), apk)) {
                androidLaunchAtMillis = System.currentTimeMillis()
            } else {
                beginAndroidInstall(apk, launch = true, action = action)
                return true
            }
        }
        val now = System.currentTimeMillis()
        val message = if (launch) str(R.string.an_no_changes_opened_app) else str(R.string.an_apk_already_current)
        _state.update {
            it.copy(
                androidBuildRunning = false,
                androidBuildPhase = AndroidBuildPhase.SUCCEEDED,
                androidBuildAction = action,
                androidBuildStage = AndroidBuildStage.COMPLETE,
                androidBuildIssues = emptyList(),
                androidBuildMessage = message,
                androidBuildLog = "Gradle skipped: project files have not changed since the last successful build.\n",
                androidBuildStartedAtMillis = now,
                androidBuildFinishedAtMillis = now,
                androidBuildApkPath = apk.absolutePath,
                androidBuildApkSizeBytes = apk.length(),
                toastMessage = message,
            )
        }
        saveAndroidBuildRecord(project.id)
        refreshAndroidApkInfo()
        return true
    }

    fun cleanAndroidProject() {
        performAndroidAction(AndroidAction.CLEAN)
    }

    private fun runLatestAndroidApk() {
        val project = _state.value.activeProject ?: return
        val root = findAndroidProjectRoot(projectWorkspaceRoot(project))
        val apk = root?.let(::findDebugApk)
        if (apk == null) {
            _state.update { it.copy(toastMessage = str(R.string.an_build_apk_before_run)) }
            return
        }
        if (AndroidAppInstaller.openIfAlreadyInstalled(getApplication(), apk)) {
            androidLaunchAtMillis = System.currentTimeMillis()
            val now = System.currentTimeMillis()
            _state.update {
                it.copy(
                    androidBuildAction = AndroidAction.RUN,
                    androidBuildStage = AndroidBuildStage.COMPLETE,
                    androidBuildPhase = AndroidBuildPhase.SUCCEEDED,
                    androidBuildMessage = str(R.string.an_app_launched_without_rebuild),
                    androidBuildStartedAtMillis = now,
                    androidBuildFinishedAtMillis = now,
                    toastMessage = str(R.string.an_app_launched),
                )
            }
        } else {
            beginAndroidInstall(apk, launch = true, action = AndroidAction.RUN)
        }
    }

    private fun installLatestAndroidApk(launch: Boolean, action: AndroidAction) {
        val project = _state.value.activeProject ?: return
        val root = findAndroidProjectRoot(projectWorkspaceRoot(project))
        val apk = root?.let(::findDebugApk)
        if (apk == null) {
            _state.update { it.copy(toastMessage = str(R.string.an_build_apk_before_install)) }
            return
        }
        beginAndroidInstall(apk, launch, action)
    }

    private fun beginAndroidInstall(apk: File, launch: Boolean, action: AndroidAction) {
        if (_state.value.androidBuildRunning && pendingAndroidInstallId != null) return
        val operationId = UUID.randomUUID().toString()
        pendingAndroidInstallId = operationId
        pendingAndroidInstallLaunch = launch
        val now = System.currentTimeMillis()
        _state.update {
            it.copy(
                androidBuildRunning = true,
                androidBuildAction = action,
                androidBuildStage = AndroidBuildStage.INSTALLING,
                androidBuildPhase = AndroidBuildPhase.BUILDING,
                androidBuildMessage = if (launch) str(R.string.an_installing_apk_before_launch) else str(R.string.an_installing_apk),
                androidBuildIssues = emptyList(),
                androidBuildStartedAtMillis = it.androidBuildStartedAtMillis ?: now,
                androidBuildFinishedAtMillis = null,
                androidBuildApkPath = apk.absolutePath,
                androidBuildApkSizeBytes = apk.length(),
            )
        }
        runCatching {
            AndroidAppInstaller.install(getApplication(), apk, launchAfterInstall = launch, operationId = operationId)
        }.onFailure { error ->
            pendingAndroidInstallId = null
            pendingAndroidInstallLaunch = false
            _state.update {
                it.copy(
                    androidBuildRunning = false,
                    androidBuildPhase = AndroidBuildPhase.FAILED,
                    androidBuildStage = AndroidBuildStage.FAILED,
                    androidBuildMessage = error.message ?: str(R.string.an_could_not_start_install),
                    androidBuildIssues = listOf(AndroidBuildIssue(title = str(R.string.rt_apk_install_failed), detail = error.message ?: str(R.string.an_could_not_start_installer))),
                )
            }
        }
    }

    fun cancelAndroidBuild() {
        if (!_state.value.androidBuildRunning) return
        androidBuildStopRequested = true
        _state.update {
            it.copy(
                androidBuildPhase = AndroidBuildPhase.CANCELLING,
                androidBuildStage = AndroidBuildStage.CANCELLING,
                androidBuildMessage = str(R.string.an_stopping_gradle),
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            androidBuildProcess?.destroy()
            delay(500)
            if (androidBuildProcess?.isAlive == true) androidBuildProcess?.destroyForcibly()
        }
    }

    private fun startAndroidGradleTask(task: String, action: AndroidAction) {
        val project = _state.value.activeProject ?: return
        if (_state.value.androidBuildRunning) return
        if (task != "clean" && cloudStore.buildOnlyEnabled) {
            startCloudBuildOrAskRepository()
            return
        }
        if (!installer.isStackInstalled(DevStack.ANDROID)) {
            _state.update {
                it.copy(toastMessage = str(R.string.vm_android_tools_missing))
            }
            return
        }
        if (_state.value.isRunning) {
            _state.update { it.copy(toastMessage = str(R.string.vm_wait_agent_before_build)) }
            return
        }
        if (_state.value.projectTerminalRunning) {
            _state.update { it.copy(toastMessage = str(R.string.vm_wait_terminal_before_build)) }
            return
        }
        val startedAt = System.currentTimeMillis()
        androidBuildStopRequested = false
        _state.update {
            it.copy(
                androidBuildRunning = true,
                androidBuildPhase = AndroidBuildPhase.PREPARING,
                androidBuildAction = action,
                androidBuildStage = AndroidBuildStage.PREPARING,
                androidBuildIssues = emptyList(),
                androidBuildMessage = if (task == "clean") str(R.string.an_preparing_clean) else str(R.string.an_preparing_build),
                androidBuildLog = "",
                androidBuildStartedAtMillis = startedAt,
                androidBuildFinishedAtMillis = null,
                androidBuildApkPath = null,
                androidBuildApkSizeBytes = null,
                toastMessage = null,
            )
        }
        saveAndroidBuildRecord(project.id)
        startAndroidBuildForegroundService(project, task)
        viewModelScope.launch(Dispatchers.IO) {
            var buildWorkspace: File? = null
            var finalOutput = ""
            var finalExitCode = -1
            runCatching {
                val installed = installer.installedRuntime()
                val workspace = findAndroidProjectRoot(projectWorkspaceRoot(project))
                    ?: error(str(R.string.vm_no_android_project))
                buildWorkspace = workspace
                val command = androidGradleCommand(workspace, task)
                _state.update {
                    it.copy(
                        androidBuildPhase = AndroidBuildPhase.BUILDING,
                        androidBuildStage = AndroidBuildStage.RESOLVING,
                        androidBuildMessage = if (task == "clean") str(R.string.an_cleaning_project) else str(R.string.an_running_assemble),
                        androidBuildLog = "$ $command\n",
                    )
                }
                val process = installer.process(
                    installed.proot, installed.rootfs, workspace, emptyMap(),
                    listOf("/usr/bin/bash", "-lc", command),
                    projectGuestRoot(project),
                )
                androidBuildProcess = process
                RuntimeTaskController.stopAction = ::cancelAndroidBuild
                val native = process as? NativeSpawnProcess ?: error(str(R.string.an_unsupported_build_process))
                var offset = 0L
                while (process.isAlive || native.outputFile.length() > offset) {
                    val available = native.outputFile.length() - offset
                    if (available <= 0L) {
                        Thread.sleep(75)
                        continue
                    }
                    val bytes = ByteArray(minOf(available, 16L * 1024).toInt())
                    val count = RandomAccessFile(native.outputFile, "r").use { file ->
                        file.seek(offset)
                        file.read(bytes)
                    }
                    if (count > 0) {
                        offset += count
                        val chunk = sanitizeTerminalOutput(bytes.decodeToString(0, count))
                        _state.update { current ->
                            val nextStage = inferAndroidBuildStage(chunk, current.androidBuildStage)
                            current.copy(
                                androidBuildLog = (current.androidBuildLog + chunk).takeLast(MAX_ANDROID_BUILD_LOG),
                                androidBuildStage = nextStage,
                                androidBuildMessage = androidStageMessage(nextStage),
                            )
                        }
                    }
                }
                val exitCode = process.waitFor()
                val buildOutput = sanitizeTerminalOutput(native.outputFile.readTailText(MAX_PROCESS_OUTPUT_BYTES))
                finalExitCode = exitCode
                finalOutput = buildOutput
                if (androidBuildStopRequested) throw java.util.concurrent.CancellationException("Build cancelled")
                check(exitCode == 0) {
                    diagnoseAndroidBuildFailure(buildOutput, exitCode)
                }
                if (task == "clean") null else {
                    _state.update { it.copy(androidBuildStage = AndroidBuildStage.FINDING_APK, androidBuildMessage = str(R.string.an_finding_apk)) }
                    findDebugApk(workspace) ?: error(str(R.string.an_no_debug_apk_found))
                }
            }.onSuccess { apk ->
                val shouldInstallAndRun = apk != null && action == AndroidAction.BUILD_AND_RUN
                val message = if (apk == null) str(R.string.an_project_cleaned) else str(R.string.an_debug_apk_built)
                val buildCompletedAt = System.currentTimeMillis()
                withContext(Dispatchers.Main) {
                    _state.update { current ->
                        val duration = (buildCompletedAt - startedAt).coerceAtLeast(1L)
                        val recentDurations = if (apk != null) {
                            (current.androidBuildRecentDurationsMillis + duration).takeLast(5)
                        } else current.androidBuildRecentDurationsMillis
                        current.copy(
                            androidBuildRunning = shouldInstallAndRun,
                            androidBuildPhase = AndroidBuildPhase.SUCCEEDED,
                            androidBuildStage = if (shouldInstallAndRun) AndroidBuildStage.INSTALLING else AndroidBuildStage.COMPLETE,
                            androidBuildMessage = message,
                            androidBuildIssues = emptyList(),
                            androidBuildFinishedAtMillis = buildCompletedAt,
                            androidBuildApkPath = apk?.absolutePath,
                            androidBuildApkSizeBytes = apk?.length(),
                            androidBuildRecentDurationsMillis = recentDurations,
                            toastMessage = message,
                        )
                    }
                    saveAndroidBuildRecord(project.id)
                    refreshAndroidApkInfo()
                }
                finishAndroidBuildForegroundService(project, message, failed = false)
                if (shouldInstallAndRun) beginAndroidInstall(apk!!, launch = true, action = action)
            }.onFailure { error ->
                val cancelled = error is java.util.concurrent.CancellationException || androidBuildStopRequested
                val message = if (cancelled) str(R.string.an_build_cancelled) else error.message?.let { localizedAndroidBuildText(AppStrings.context(getApplication()), it) } ?: str(R.string.an_could_not_build_apk)
                val issues = if (cancelled) emptyList() else buildWorkspace?.let {
                    parseAndroidBuildIssues(finalOutput.ifBlank { message }, it, finalExitCode)
                }.orEmpty().ifEmpty { listOf(AndroidBuildIssue(title = str(R.string.android_build_failed_title), detail = message)) }
                withContext(Dispatchers.Main) {
                    _state.update {
                        it.copy(
                            androidBuildRunning = false,
                            androidBuildPhase = if (cancelled) AndroidBuildPhase.CANCELLED else AndroidBuildPhase.FAILED,
                            androidBuildStage = if (cancelled) AndroidBuildStage.CANCELLED else AndroidBuildStage.FAILED,
                            androidBuildMessage = message,
                            androidBuildIssues = issues,
                            androidBuildFinishedAtMillis = System.currentTimeMillis(),
                            toastMessage = message,
                        )
                    }
                    saveAndroidBuildRecord(project.id)
                }
                finishAndroidBuildForegroundService(project, message, failed = !cancelled, cancelled = cancelled)
            }.also {
                androidBuildProcess = null
                androidBuildStopRequested = false
                RuntimeTaskController.stopAction = null
                steeringToFollowUp = false
                if (pendingFollowUps.isNotEmpty()) {
                    viewModelScope.launch {
                        delay(150)
                        if (!_state.value.isRunning && !_state.value.androidBuildRunning && !_state.value.projectTerminalRunning) {
                            startNextFollowUp()
                        }
                    }
                }
            }
        }
    }

    private fun requiresAndroidToolchain(command: String): Boolean =
        Regex("(?m)(^|[;&|]\\s*)(?:\\./)?gradle(?:w)?(?:\\s|$)", RegexOption.IGNORE_CASE).containsMatchIn(command)

    private fun androidStageMessage(stage: AndroidBuildStage): String = when (stage) {
        AndroidBuildStage.PREPARING -> str(R.string.an_preparing_build)
        AndroidBuildStage.RESOLVING -> str(R.string.an_resolving_dependencies)
        AndroidBuildStage.COMPILING -> str(R.string.an_compiling_source)
        AndroidBuildStage.RESOURCES -> str(R.string.an_processing_resources)
        AndroidBuildStage.PACKAGING -> str(R.string.an_packaging_apk)
        AndroidBuildStage.FINDING_APK -> str(R.string.an_finding_apk)
        AndroidBuildStage.INSTALLING -> str(R.string.an_installing_apk)
        AndroidBuildStage.LAUNCHING -> str(R.string.an_launching_app)
        AndroidBuildStage.COMPLETE -> str(R.string.android_stage_complete)
        AndroidBuildStage.CANCELLING -> str(R.string.an_stopping_gradle)
        AndroidBuildStage.CANCELLED -> str(R.string.an_build_cancelled)
        AndroidBuildStage.FAILED -> str(R.string.an_operation_failed)
        AndroidBuildStage.IDLE -> str(R.string.android_stage_idle)
    }

    private fun startAndroidBuildForegroundService(project: Project, task: String) {
        ContextCompat.startForegroundService(
            getApplication(),
            Intent(getApplication(), RuntimeExecutionService::class.java)
                .setAction(RuntimeExecutionService.ACTION_START)
                .putExtra(RuntimeExecutionService.EXTRA_PROJECT_NAME, project.name)
                .putExtra(RuntimeExecutionService.EXTRA_TITLE, if (task == "clean") str(R.string.an_notif_cleaning_title) else str(R.string.an_notif_building_title))
                .putExtra(RuntimeExecutionService.EXTRA_DETAIL, if (task == "clean") str(R.string.an_notif_cleaning_detail) else str(R.string.an_notif_building_detail))
                .putExtra(RuntimeExecutionService.EXTRA_CAN_STOP, true),
        )
    }

    /**
     * Keeps an agent run alive once the task leaves the screen.
     *
     * The session itself is driven by [AgentRunHost]; this foreground service is what stops
     * Android from reclaiming the process — and with it the agent's child process — as soon as
     * the user swipes the app away. The notification's stop action cancels the run itself.
     */
    private fun startAgentRunForegroundService(project: Project) {
        // The action must outlive this view model: point it at the process-scoped host.
        RuntimeTaskController.stopAction = { AgentRunHost.stopRunning() }
        // Not wrapped in runCatching: a foreground service that refuses to start is exactly the
        // case where Android will reclaim the process and kill the run, so it is reported
        // instead of being swallowed and blamed on the model later.
        try {
            ContextCompat.startForegroundService(
                getApplication(),
                Intent(getApplication(), RuntimeExecutionService::class.java)
                    .setAction(RuntimeExecutionService.ACTION_START)
                    .putExtra(RuntimeExecutionService.EXTRA_PROJECT_NAME, project.name)
                    .putExtra(RuntimeExecutionService.EXTRA_TITLE, str(R.string.rt_exec_default_title))
                    .putExtra(RuntimeExecutionService.EXTRA_DETAIL, str(R.string.rt_exec_working_in, project.name))
                    .putExtra(RuntimeExecutionService.EXTRA_CAN_STOP, true),
            )
        } catch (error: RuntimeException) {
            // Recorded and surfaced: the task still runs while the app is in front, but the user
            // is told that it will not survive leaving the app.
            backgroundRunRefused = true
            _state.update {
                it.copy(toastMessage = str(R.string.vm_background_service_refused))
            }
        }
    }

    private fun finishAgentRunForegroundService(
        detail: String,
        failed: Boolean,
        cancelled: Boolean = false,
    ) {
        RuntimeTaskController.stopAction = null
        runCatching {
            getApplication<Application>().startService(
                Intent(getApplication(), RuntimeExecutionService::class.java)
                    .setAction(
                        when {
                            cancelled -> RuntimeExecutionService.ACTION_CANCELLED
                            failed -> RuntimeExecutionService.ACTION_FAILED
                            else -> RuntimeExecutionService.ACTION_COMPLETE
                        },
                    )
                    .putExtra(RuntimeExecutionService.EXTRA_DETAIL, detail),
            )
        }
    }

    private fun finishAndroidBuildForegroundService(
        project: Project,
        detail: String,
        failed: Boolean,
        cancelled: Boolean = false,
    ) {
        runCatching {
            getApplication<Application>().startService(
                Intent(getApplication(), RuntimeExecutionService::class.java)
                    .setAction(
                        when {
                            cancelled -> RuntimeExecutionService.ACTION_CANCELLED
                            failed -> RuntimeExecutionService.ACTION_FAILED
                            else -> RuntimeExecutionService.ACTION_COMPLETE
                        },
                    )
                    .putExtra(RuntimeExecutionService.EXTRA_PROJECT_NAME, project.name)
                    .putExtra(RuntimeExecutionService.EXTRA_DETAIL, detail),
            )
        }
    }

    private fun androidBuildRecordFile(projectId: String): File =
        File(getApplication<Application>().filesDir, "android-builds/$projectId.json")

    private fun saveAndroidBuildRecord(projectId: String) {
        val state = _state.value
        runCatching {
            androidBuildRecordFile(projectId).apply {
                parentFile?.mkdirs()
                writeText(
                    JSONObject()
                        .put("phase", state.androidBuildPhase.name)
                        .put("message", state.androidBuildMessage)
                        .put("log", state.androidBuildLog.takeLast(MAX_ANDROID_BUILD_LOG))
                        .put("startedAtMillis", state.androidBuildStartedAtMillis)
                        .put("finishedAtMillis", state.androidBuildFinishedAtMillis)
                        .put("apkPath", state.androidBuildApkPath)
                        .put("apkSizeBytes", state.androidBuildApkSizeBytes)
                        .put("action", state.androidBuildAction.name)
                        .put("stage", state.androidBuildStage.name)
                        .put("recentDurationsMillis", JSONArray(state.androidBuildRecentDurationsMillis))
                        .put("issues", JSONArray().apply {
                            state.androidBuildIssues.forEach { issue ->
                                put(JSONObject()
                                    .put("severity", issue.severity.name)
                                    .put("title", issue.title)
                                    .put("detail", issue.detail)
                                    .put("suggestion", issue.suggestion)
                                    .put("filePath", issue.filePath)
                                    .put("line", issue.line)
                                    .put("column", issue.column))
                            }
                        })
                        .toString(),
                )
            }
        }
    }

    private fun loadAndroidBuildRecord(projectId: String): AndroidBuildRecord {
        val file = androidBuildRecordFile(projectId)
        if (!file.isFile) return AndroidBuildRecord()
        return runCatching {
            val json = JSONObject(file.readText())
            val phase = runCatching { AndroidBuildPhase.valueOf(json.optString("phase")) }
                .getOrDefault(AndroidBuildPhase.IDLE)
                .let { if (it in setOf(AndroidBuildPhase.PREPARING, AndroidBuildPhase.BUILDING, AndroidBuildPhase.CANCELLING)) AndroidBuildPhase.CANCELLED else it }
            AndroidBuildRecord(
                phase = phase,
                message = if (phase == AndroidBuildPhase.CANCELLED) str(R.string.an_previous_build_interrupted) else json.optString("message").takeIf(String::isNotBlank),
                log = json.optString("log"),
                startedAtMillis = json.optLong("startedAtMillis").takeIf { it > 0L },
                finishedAtMillis = json.optLong("finishedAtMillis").takeIf { it > 0L },
                apkPath = json.optString("apkPath").takeIf { it.isNotBlank() && File(it).isFile },
                apkSizeBytes = json.optLong("apkSizeBytes").takeIf { it > 0L },
                action = runCatching { AndroidAction.valueOf(json.optString("action")) }.getOrDefault(AndroidAction.NONE),
                recentDurationsMillis = json.optJSONArray("recentDurationsMillis")?.let { array ->
                    (0 until array.length()).mapNotNull { index -> array.optLong(index).takeIf { it > 0L } }
                }.orEmpty(),
                stage = runCatching { AndroidBuildStage.valueOf(json.optString("stage")) }.getOrDefault(
                    when (phase) {
                        AndroidBuildPhase.SUCCEEDED -> AndroidBuildStage.COMPLETE
                        AndroidBuildPhase.FAILED -> AndroidBuildStage.FAILED
                        AndroidBuildPhase.CANCELLED -> AndroidBuildStage.CANCELLED
                        else -> AndroidBuildStage.IDLE
                    },
                ),
                issues = json.optJSONArray("issues")?.let { array ->
                    (0 until array.length()).mapNotNull { index ->
                        array.optJSONObject(index)?.let { item ->
                            AndroidBuildIssue(
                                severity = runCatching { com.orqen.harness.runtime.AndroidIssueSeverity.valueOf(item.optString("severity")) }
                                    .getOrDefault(com.orqen.harness.runtime.AndroidIssueSeverity.ERROR),
                                title = item.optString("title"),
                                detail = item.optString("detail"),
                                suggestion = item.optString("suggestion").takeIf(String::isNotBlank),
                                filePath = item.optString("filePath").takeIf(String::isNotBlank),
                                line = item.optInt("line").takeIf { it > 0 },
                                column = item.optInt("column").takeIf { it > 0 },
                            )
                        }
                    }
                }.orEmpty(),
            )
        }.getOrDefault(AndroidBuildRecord())
    }

    fun refreshAndroidDashboard() {
        refreshAndroidApkInfo()
        refreshAndroidHealth()
    }

    fun refreshAndroidApkInfo() {
        val project = _state.value.activeProject ?: return
        viewModelScope.launch {
            refreshAndroidApkInfoSuspending(project)
        }
    }

    private suspend fun refreshAndroidApkInfoSuspending(project: Project) {
        val info = withContext(Dispatchers.IO) {
            runCatching {
                val projectRoot = findAndroidProjectRoot(projectWorkspaceRoot(project)) ?: return@runCatching null
                val apk = findDebugApk(projectRoot) ?: return@runCatching null
                val app = getApplication<Application>()
                @Suppress("DEPRECATION")
                val archive = app.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
                val packageName = archive?.packageName ?: AndroidAppInstaller.packageName(app, apk)
                AndroidApkInfo(
                    path = apk.absolutePath,
                    fileName = apk.name,
                    sizeBytes = apk.length(),
                    builtAtMillis = apk.lastModified(),
                    packageName = packageName,
                    versionName = archive?.versionName,
                    versionCode = archive?.let {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
                    },
                    minSdk = archive?.applicationInfo?.minSdkVersion,
                    targetSdk = archive?.applicationInfo?.targetSdkVersion,
                    stale = isDebugApkStale(projectRoot, apk),
                    installed = packageName?.let { AndroidAppInstaller.isInstalled(app, it) } == true,
                    installedMatches = AndroidAppInstaller.installedMatches(app, apk),
                )
            }.getOrNull()
        }
        _state.update { it.copy(androidApkInfo = info) }
    }

    fun shareAndroidApk() {
        val info = _state.value.androidApkInfo ?: return
        val file = File(info.path).takeIf(File::isFile) ?: return
        runCatching {
            val app = getApplication<Application>()
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
            app.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.android.package-archive"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }, str(R.string.an_share_apk)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { error -> _state.update { it.copy(toastMessage = error.message ?: str(R.string.an_could_not_share_apk)) } }
    }

    fun saveAndroidApk(uri: Uri) {
        val info = _state.value.androidApkInfo ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val source = File(info.path).takeIf(File::isFile) ?: error(str(R.string.an_apk_unavailable))
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { output ->
                    source.inputStream().buffered().use { it.copyTo(output) }
                } ?: error(str(R.string.an_location_unavailable))
            }
            _state.update { it.copy(toastMessage = if (result.isSuccess) str(R.string.an_apk_saved) else result.exceptionOrNull()?.message ?: str(R.string.an_could_not_save_apk)) }
        }
    }

    fun openInstalledAndroidAppDetails() {
        val packageName = _state.value.androidApkInfo?.packageName ?: return
        getApplication<Application>().startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun uninstallAndroidApp() {
        val packageName = _state.value.androidApkInfo?.packageName ?: return
        getApplication<Application>().startActivity(
            Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun openAndroidIssue(issue: AndroidBuildIssue) {
        val project = _state.value.activeProject ?: return
        val path = issue.filePath ?: return
        val root = projectWorkspaceRoot(project)
        val candidate = File(root, path)
        val resolved = when {
            candidate.isFile -> candidate
            else -> root.walkTopDown().firstOrNull { it.isFile && it.name == File(path).name }
        } ?: return
        val relative = resolved.relativeTo(root).invariantSeparatorsPath
        _state.update { it.copy(openedFile = OpenedFileState(path = relative, targetLine = issue.line, targetColumn = issue.column)) }
        loadOpenedFile(project, relative, issue.line, issue.column)
    }

    fun refreshAndroidHealth() {
        val project = _state.value.activeProject ?: return
        if (_state.value.androidHealthRunning) return
        _state.update { it.copy(androidHealthRunning = true, androidHealthChecks = emptyList()) }
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val checks = mutableListOf<AndroidHealthCheck>()
            val toolsInstalled = installer.isStackInstalled(DevStack.ANDROID)
            checks += AndroidHealthCheck(
                "tools", str(R.string.an_health_tools_title),
                if (toolsInstalled) str(R.string.an_health_tools_ok) else str(R.string.an_health_tools_missing),
                if (toolsInstalled) AndroidHealthStatus.PASSED else AndroidHealthStatus.FAILED,
                if (toolsInstalled) AndroidHealthFix.NONE else AndroidHealthFix.INSTALL_TOOLS,
            )
            val root = findAndroidProjectRoot(projectWorkspaceRoot(project))
            checks += AndroidHealthCheck(
                "project", str(R.string.an_health_project_title),
                root?.let { str(R.string.an_health_project_ok, it.name) } ?: str(R.string.an_health_project_missing),
                if (root != null) AndroidHealthStatus.PASSED else AndroidHealthStatus.FAILED,
            )
            val launcher = root?.let { File(it, "gradlew").isFile || File(it, "build.gradle").isFile || File(it, "build.gradle.kts").isFile } == true
            checks += AndroidHealthCheck(
                "gradle", str(R.string.an_health_gradle_title),
                if (launcher) str(R.string.an_health_gradle_ok) else str(R.string.an_health_gradle_missing),
                if (launcher) AndroidHealthStatus.PASSED else AndroidHealthStatus.FAILED,
            )
            if (toolsInstalled && root != null) {
                val (toolchainExit, output) = runAndroidGuestCommand(
                    project,
                    "java -version 2>&1 | grep -E '\"17\\.|version 17' >/dev/null && " +
                        "gradle --version >/dev/null && " +
                        "/root/android-sdk/build-tools/35.0.0/aapt2 version >/dev/null && " +
                        "printf ORQEN_TOOLCHAIN_OK",
                )
                val ok = toolchainExit == 0 && "ORQEN_TOOLCHAIN_OK" in output
                checks += AndroidHealthCheck(
                    "toolchain", str(R.string.an_health_toolchain_title),
                    if (ok) str(R.string.an_health_toolchain_ok) else str(R.string.an_health_toolchain_failed),
                    if (ok) AndroidHealthStatus.PASSED else AndroidHealthStatus.FAILED,
                    if (ok) AndroidHealthFix.NONE else AndroidHealthFix.INSTALL_TOOLS,
                )
                val compileSdk = root.walkTopDown().maxDepth(3).filter { it.isFile && it.name in setOf("build.gradle", "build.gradle.kts") }
                    .mapNotNull { Regex("compileSdk(?:Version)?\\s*(?:=|\\s)\\s*(\\d+)").find(it.readText())?.groupValues?.get(1)?.toIntOrNull() }
                    .maxOrNull()
                val platformAvailable = compileSdk == null || File(installer.installedRuntime().rootfs, "root/android-sdk/platforms/android-$compileSdk/android.jar").isFile
                checks += AndroidHealthCheck(
                    "sdk", str(R.string.an_health_sdk_title),
                    when { compileSdk == null -> str(R.string.an_health_sdk_unknown); platformAvailable -> str(R.string.an_health_sdk_ok, compileSdk); else -> str(R.string.an_health_sdk_missing, compileSdk) },
                    when { compileSdk == null -> AndroidHealthStatus.WARNING; platformAvailable -> AndroidHealthStatus.PASSED; else -> AndroidHealthStatus.FAILED },
                    if (!platformAvailable) AndroidHealthFix.INSTALL_TOOLS else AndroidHealthFix.NONE,
                )
            }
            val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
            val online = network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            checks += AndroidHealthCheck(
                "network", str(R.string.an_health_network_title),
                if (online) str(R.string.an_health_network_ok) else str(R.string.an_health_network_offline),
                if (online) AndroidHealthStatus.PASSED else AndroidHealthStatus.WARNING,
                if (online) AndroidHealthFix.NONE else AndroidHealthFix.OPEN_NETWORK_SETTINGS,
            )
            val freeBytes = StatFs(app.filesDir.absolutePath).availableBytes
            val enoughStorage = freeBytes >= 1_500L * 1024L * 1024L
            checks += AndroidHealthCheck(
                "storage", str(R.string.an_health_storage_title),
                str(R.string.an_health_storage_detail, freeBytes / 1024 / 1024),
                if (enoughStorage) AndroidHealthStatus.PASSED else AndroidHealthStatus.WARNING,
                if (enoughStorage) AndroidHealthFix.NONE else AndroidHealthFix.OPEN_STORAGE_SETTINGS,
            )
            val installAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || app.packageManager.canRequestPackageInstalls()
            checks += AndroidHealthCheck(
                "install", str(R.string.an_health_install_title),
                if (installAllowed) str(R.string.an_health_install_ok) else str(R.string.an_health_install_missing),
                if (installAllowed) AndroidHealthStatus.PASSED else AndroidHealthStatus.FAILED,
                if (installAllowed) AndroidHealthFix.NONE else AndroidHealthFix.OPEN_INSTALL_SETTINGS,
            )
            val apk = root?.let(::findDebugApk)
            checks += AndroidHealthCheck(
                "apk", str(R.string.an_health_apk_title),
                when { apk == null -> str(R.string.an_health_apk_missing); isDebugApkStale(root, apk) -> str(R.string.an_health_apk_stale); else -> str(R.string.an_health_apk_ok) },
                when { apk == null -> AndroidHealthStatus.WARNING; isDebugApkStale(root, apk) -> AndroidHealthStatus.WARNING; else -> AndroidHealthStatus.PASSED },
            )
            _state.update { it.copy(androidHealthRunning = false, androidHealthChecks = checks) }
        }
    }

    fun performAndroidHealthFix(fix: AndroidHealthFix) {
        val app = getApplication<Application>()
        when (fix) {
            AndroidHealthFix.INSTALL_TOOLS -> {
                _state.update { current ->
                    current.copy(
                        androidHealthRunning = true,
                        androidHealthChecks = current.androidHealthChecks.map { check ->
                            if (check.fix == AndroidHealthFix.INSTALL_TOOLS) {
                                check.copy(
                                    detail = str(R.string.an_repairing_tools),
                                    status = AndroidHealthStatus.RUNNING,
                                    fix = AndroidHealthFix.NONE,
                                )
                            } else check
                        },
                    )
                }
                installDevStack(DevStack.ANDROID, refreshAndroidHealthAfter = true)
            }
            AndroidHealthFix.OPEN_INSTALL_SETTINGS -> app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            AndroidHealthFix.OPEN_NETWORK_SETTINGS -> app.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            AndroidHealthFix.OPEN_STORAGE_SETTINGS -> app.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            AndroidHealthFix.CLEAN -> cleanAndroidProject()
            AndroidHealthFix.REFRESH -> refreshAndroidHealth()
            AndroidHealthFix.COPY_LOGCAT_COMMAND, AndroidHealthFix.NONE -> Unit
        }
    }

    private fun runAndroidGuestCommand(project: Project, command: String): Pair<Int, String> {
        return runCatching {
            val runtime = installer.installedRuntime()
            val workspace = projectWorkspaceRoot(project)
            val outputFile = File(getApplication<Application>().cacheDir, "android-health-${System.nanoTime()}.log")
            try {
                val process = installer.process(
                    runtime.proot, runtime.rootfs, workspace, emptyMap(),
                    listOf("/usr/bin/bash", "-lc", command), projectGuestRoot(project), outputFile = outputFile,
                )
                val exit = process.waitFor()
                exit to sanitizeTerminalOutput(outputFile.readTailText(64 * 1024)).trim()
            } finally { outputFile.delete() }
        }.getOrElse { -1 to (it.message ?: "Command failed") }
    }

    private fun hasLogcatAccess(): Boolean {
        val app = getApplication<Application>()
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED) return true
        return runCatching {
            val process = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val finished = process.waitFor(800, TimeUnit.MILLISECONDS)
            if (!finished) process.destroyForcibly()
            finished && process.exitValue() == 0
        }.getOrDefault(false)
    }

    fun startAndroidLogcat() {
        if (androidLogcatJob?.isActive == true) return
        val info = _state.value.androidApkInfo
        val packageName = info?.packageName
        if (packageName.isNullOrBlank() || info.installed.not()) {
            _state.update { it.copy(androidLogcat = it.androidLogcat.copy(available = false, message = str(R.string.an_install_apk_before_logcat))) }
            return
        }
        if (!hasLogcatAccess()) {
            _state.update { it.copy(androidLogcat = it.androidLogcat.copy(available = false, message = LOGCAT_GRANT_COMMAND, packageName = packageName)) }
            return
        }
        val app = getApplication<Application>()
        val uid = runCatching { app.packageManager.getApplicationInfo(packageName, 0).uid }.getOrNull()
        if (uid == null) {
            _state.update { it.copy(androidLogcat = it.androidLogcat.copy(available = false, message = str(R.string.an_installed_app_not_found))) }
            return
        }
        androidLogcatJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val root = ContextCompat.checkSelfPermission(app, Manifest.permission.READ_LOGS) != PackageManager.PERMISSION_GRANTED
                val since = androidLaunchAtMillis?.let {
                    SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(it))
                } ?: "1"
                val logCommand = "/system/bin/logcat --uid=$uid -v threadtime -T '$since'"
                val process = if (root) ProcessBuilder("su", "-c", logCommand).redirectErrorStream(true).start()
                    else ProcessBuilder("/system/bin/logcat", "--uid=$uid", "-v", "threadtime", "-T", since).redirectErrorStream(true).start()
                androidLogcatProcess = process
                _state.update { it.copy(androidLogcat = it.androidLogcat.copy(available = true, running = true, paused = false, message = null, packageName = packageName)) }
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { raw ->
                        if (!_state.value.androidLogcat.paused) appendAndroidLogLine(raw)
                    }
                }
            }.onFailure { error ->
                _state.update { it.copy(androidLogcat = it.androidLogcat.copy(running = false, message = error.message ?: str(R.string.an_logcat_stopped))) }
            }
            androidLogcatProcess = null
            _state.update { it.copy(androidLogcat = it.androidLogcat.copy(running = false)) }
        }
    }

    private fun appendAndroidLogLine(raw: String) {
        val levelChar = Regex("\\s([VDIWEF])\\s").find(raw)?.groupValues?.getOrNull(1)
        val level = when (levelChar) {
            "D" -> AndroidLogLevel.DEBUG; "I" -> AndroidLogLevel.INFO; "W" -> AndroidLogLevel.WARNING
            "E" -> AndroidLogLevel.ERROR; "F" -> AndroidLogLevel.FATAL; else -> AndroidLogLevel.VERBOSE
        }
        val location = Regex("([A-Za-z0-9_]+\\.(?:kt|java)):(\\d+)").find(raw)
        _state.update { current ->
            val line = AndroidLogLine(
                id = System.nanoTime(), text = raw, level = level,
                filePath = location?.groupValues?.getOrNull(1), line = location?.groupValues?.getOrNull(2)?.toIntOrNull(),
            )
            current.copy(androidLogcat = current.androidLogcat.copy(lines = (current.androidLogcat.lines + line).takeLast(MAX_LOGCAT_LINES)))
        }
    }

    fun stopAndroidLogcat() {
        androidLogcatProcess?.destroy()
        androidLogcatJob?.cancel()
        androidLogcatJob = null
        _state.update { it.copy(androidLogcat = it.androidLogcat.copy(running = false)) }
    }

    fun toggleAndroidLogcatPause() = _state.update { it.copy(androidLogcat = it.androidLogcat.copy(paused = !it.androidLogcat.paused)) }
    fun clearAndroidLogcat() = _state.update { it.copy(androidLogcat = it.androidLogcat.copy(lines = emptyList())) }
    fun setAndroidLogcatQuery(value: String) = _state.update { it.copy(androidLogcat = it.androidLogcat.copy(query = value)) }
    fun setAndroidLogcatLevel(value: AndroidLogLevel) = _state.update { it.copy(androidLogcat = it.androidLogcat.copy(minimumLevel = value)) }

    fun openAndroidLogLine(line: AndroidLogLine) {
        val fileName = line.filePath ?: return
        openAndroidIssue(AndroidBuildIssue(title = "Logcat", detail = line.text, filePath = fileName, line = line.line))
    }


    fun toggleTheme() {
        val next = if (_state.value.themeMode == com.orqen.harness.ui.theme.AppThemeMode.DARK) {
            com.orqen.harness.ui.theme.AppThemeMode.LIGHT
        } else {
            com.orqen.harness.ui.theme.AppThemeMode.DARK
        }
        setThemeMode(next)
    }

    fun setThemeMode(mode: com.orqen.harness.ui.theme.AppThemeMode) {
        preferences.themeMode = mode.name.lowercase()
        _state.update { it.copy(themeMode = mode) }
    }

    fun setLanguage(code: String) {
        preferences.languageCode = code
        _state.update { it.copy(languageCode = code) }
    }

    /**
     * Sets the language the agent must answer in. An empty [code] restores the
     * automatic behaviour where the model decides for itself.
     */
    fun setAiReplyLanguage(code: String) {
        preferences.aiReplyLanguage = code
        _state.update { it.copy(aiReplyLanguage = code) }
    }

    /** Applies a new intelligence configuration to storage, UI state and the live engine. */
    fun setIntelligenceConfig(config: com.orqen.harness.intelligence.IntelligenceConfig) {
        preferences.saveIntelligenceConfig(config)
        _state.update { it.copy(intelligenceConfig = config) }
    }

    /** Persists minimal chat & telemetry display preferences. */
    fun setTelemetryDisplayConfig(config: com.orqen.harness.intelligence.TelemetryDisplayConfig) {
        preferences.saveTelemetryDisplayConfig(config)
        _state.update { it.copy(telemetryDisplayConfig = config) }
    }

    // ---------------------------------------------------------------------------------------
    // Context limits, permissions and resume
    // ---------------------------------------------------------------------------------------

    /**
     * Set while an approval dialog has already been answered for the action that is
     * about to re-enter its own function. Prevents a second prompt for one action.
     */
    private var permissionApprovedForReentry = false

    /**
     * Returns true when [category] may run now.
     *
     * When a decision is needed, the dialog is shown and [retry] is remembered; the
     * caller returns immediately so nothing runs before approval.
     */
    private fun permissionAllows(
        category: com.orqen.harness.runtime.PermissionCategory,
        detail: String,
        scopeKey: String = "",
        retry: () -> Unit,
    ): Boolean {
        if (permissionApprovedForReentry) {
            permissionApprovedForReentry = false
            return true
        }
        return gatePermission(category, detail, scopeKey) {
            permissionApprovedForReentry = true
            retry()
        }
    }

    /** Stable key for the active chat, used by per-chat overrides and checkpoints. */
    private fun chatKeyFor(projectId: String?, chatId: String?): String =
        if (projectId.isNullOrBlank() || chatId.isNullOrBlank()) "" else "$projectId/$chatId"

    /** The model whose context window is currently in force. */
    private fun currentModelName(): String {
        val current = _state.value
        return when (current.agentKind) {
            AgentKind.ANTIGRAVITY -> current.antigravityModel.ifBlank { current.provider.model }
            else -> current.provider.model
        }
    }

    /** Provider key used for provider-scoped context settings. */
    private fun currentProviderKey(): String {
        val current = _state.value
        return when (current.agentKind) {
            AgentKind.ANTIGRAVITY -> "ANTIGRAVITY"
            else -> current.provider.kind.name
        }
    }

    /**
     * Recomputes the limits, mode and resume prompt in force and publishes them.
     *
     * Called whenever the project, chat or model changes and after any settings
     * edit, so the UI and telemetry never describe stale values.
     */
    private fun refreshAgentSettings() {
        val current = _state.value
        val chatKey = chatKeyFor(current.activeProject?.id, current.activeChatId)
        val providerKey = currentProviderKey()
        val snapshot = agentSettings.contextSettings()
        val model = currentModelName()
        com.orqen.harness.intelligence.EffectiveContextLimitsRegistry.update(snapshot, providerKey, chatKey)
        // The runtime bridges read this when they prepare the next session.
        com.orqen.harness.runtime.RuntimePermissionMode.mode = agentSettings.effectivePermissionMode(chatKey)
        val effective = com.orqen.harness.intelligence.EffectiveContextLimitsRegistry.resolve(model)
        val projectId = current.activeProject?.id.orEmpty()
        _state.update {
            it.copy(
                contextSettings = snapshot,
                effectiveContext = effective,
                permissionMode = agentSettings.effectivePermissionMode(chatKey),
                permissionModeIsSessionOverride = agentSettings.sessionPermissionMode(chatKey) != null,
                rememberedApprovals = agentSettings.approvalsFor(projectId),
                resumePrompt = agentSettings.resumePromptFor(chatKey),
                resumePromptIsCustom = agentSettings.chatResumePrompt(chatKey) != null ||
                    agentSettings.resumePrompt.isNotBlank(),
            )
        }
    }

    /** Persists context limits for one scope and applies them immediately. */
    fun saveContextSettings(
        scope: com.orqen.harness.intelligence.ContextSettingsScope,
        key: String,
        settings: com.orqen.harness.intelligence.ContextLimitSettings,
    ) {
        val current = agentSettings.contextSettings()
        agentSettings.saveContextSettings(current.withScope(scope, key, settings))
        refreshAgentSettings()
    }

    /** Clears the override for one scope so it inherits again. */
    fun resetContextSettings(scope: com.orqen.harness.intelligence.ContextSettingsScope, key: String) {
        val current = agentSettings.contextSettings()
        agentSettings.saveContextSettings(
            current.withScope(scope, key, com.orqen.harness.intelligence.ContextLimitSettings.DEFAULT),
        )
        refreshAgentSettings()
    }

    /** Provider/model/chat key the settings UI should edit for [scope]. */
    fun contextScopeKey(scope: com.orqen.harness.intelligence.ContextSettingsScope): String {
        val current = _state.value
        return when (scope) {
            com.orqen.harness.intelligence.ContextSettingsScope.GLOBAL -> ""
            com.orqen.harness.intelligence.ContextSettingsScope.PROVIDER -> currentProviderKey()
            com.orqen.harness.intelligence.ContextSettingsScope.MODEL -> currentModelName()
            com.orqen.harness.intelligence.ContextSettingsScope.CHAT ->
                chatKeyFor(current.activeProject?.id, current.activeChatId)
        }
    }

    /**
     * Compacts the active chat on request.
     *
     * Older turns are replaced by one summary message built from their real text
     * (truncated), so the prompt fits the budget without inventing content.
     */
    fun compactActiveContext(keepRecentMessages: Int = KEEP_RECENT_MESSAGES_AFTER_COMPACTION) {
        val current = _state.value
        val project = current.activeProject
        if (project == null || current.activeChatId.isNullOrBlank()) return
        val messages = current.messages
        if (messages.size <= keepRecentMessages + 1) {
            _state.update { it.copy(toastMessage = getApplication<Application>().getString(com.orqen.harness.R.string.ctx_compact_nothing)) }
            return
        }
        val dropped = messages.dropLast(keepRecentMessages)
        val kept = messages.takeLast(keepRecentMessages)
        val summaryText = dropped.joinToString("\n\n") { message ->
            (if (message.fromUser) "User: " else "Assistant: ") + message.text
        }.take(MAX_COMPACT_SUMMARY_CHARS)
        val summary = ChatMessage(
            fromUser = false,
            text = "**Compacted context** — ${dropped.size} earlier messages summarised below.\n\n$summaryText",
        )
        _state.update { it.copy(messages = listOf(summary) + kept, toastMessage = null) }
        persistMessages()
        refreshAgentSettings()
    }

    /** Sets the global default permission mode. */
    fun setPermissionMode(mode: com.orqen.harness.runtime.PermissionMode) {
        agentSettings.defaultPermissionMode = mode
        refreshAgentSettings()
    }

    /** Sets (or clears with null) the permission mode for the active chat only. */
    fun setSessionPermissionMode(mode: com.orqen.harness.runtime.PermissionMode?) {
        val current = _state.value
        val chatKey = chatKeyFor(current.activeProject?.id, current.activeChatId)
        if (chatKey.isBlank()) return
        agentSettings.setSessionPermissionMode(chatKey, mode)
        refreshAgentSettings()
    }

    /** Saves the global resume prompt. */
    fun setResumePrompt(prompt: String) {
        agentSettings.resumePrompt = prompt
        refreshAgentSettings()
    }

    /** Saves a resume prompt for the active chat only. */
    fun setSessionResumePrompt(prompt: String?) {
        val current = _state.value
        val chatKey = chatKeyFor(current.activeProject?.id, current.activeChatId)
        if (chatKey.isBlank()) return
        agentSettings.setChatResumePrompt(chatKey, prompt)
        refreshAgentSettings()
    }

    /** Restores the built-in resume prompt for the active scope. */
    fun resetResumePrompt(chatOnly: Boolean = false) {
        if (chatOnly) setSessionResumePrompt(null) else setResumePrompt("")
        refreshAgentSettings()
    }

    /** Approves the pending action, optionally remembering it for this project. */
    fun approvePendingPermission(remember: Boolean) {
        val pending = _state.value.pendingPermission ?: return
        if (remember && pending.canRemember) {
            agentSettings.rememberApproval(
                projectId = pending.request.projectId,
                category = pending.request.category,
                scopeKey = pending.request.scopeKey,
            )
        }
        _state.update { it.copy(pendingPermission = null) }
        refreshAgentSettings()
        pending.onApprove()
    }

    /** Rejects the pending action; it never runs. */
    fun denyPendingPermission() {
        val pending = _state.value.pendingPermission ?: return
        _state.update {
            it.copy(
                pendingPermission = null,
                toastMessage = getApplication<Application>().getString(com.orqen.harness.R.string.perm_denied),
            )
        }
    }

    /** Revokes one remembered approval. */
    fun revokeRememberedApproval(approval: com.orqen.harness.runtime.RememberedApproval) {
        agentSettings.revokeApproval(approval.projectId, approval.category, approval.scopeKey)
        refreshAgentSettings()
    }

    /** Revokes every approval remembered for the active project. */
    fun clearProjectApprovals() {
        val projectId = _state.value.activeProject?.id.orEmpty()
        if (projectId.isNotBlank()) agentSettings.clearProjectApprovals(projectId)
        refreshAgentSettings()
    }

    /**
     * Asks the centralized policy whether an action may run.
     *
     * Returns true when the action already ran (or was allowed and executed
     * immediately). Returns false when a dialog is pending or the action was
     * denied, so callers must not continue.
     */
    private fun gatePermission(
        category: com.orqen.harness.runtime.PermissionCategory,
        detail: String,
        scopeKey: String = "",
        onAllow: () -> Unit,
    ): Boolean {
        val current = _state.value
        val projectId = current.activeProject?.id.orEmpty()
        val chatKey = chatKeyFor(current.activeProject?.id, current.activeChatId)
        val request = com.orqen.harness.runtime.PermissionRequest(category, projectId, scopeKey, detail)
        return when (val decision = agentSettings.policyFor(chatKey, projectId).decide(request)) {
            com.orqen.harness.runtime.PermissionDecision.Allow -> {
                onAllow()
                true
            }
            is com.orqen.harness.runtime.PermissionDecision.Ask -> {
                _state.update {
                    it.copy(
                        pendingPermission = PendingPermission(
                            request = request,
                            reason = decision.reason,
                            canRemember = category != com.orqen.harness.runtime.PermissionCategory.PACKAGE_INSTALL,
                            onApprove = onAllow,
                        ),
                    )
                }
                false
            }
        }
    }

    /**
     * Records an operation in the resume ledger before it runs.
     *
     * The returned call id is used to mark the operation completed, failed or
     * uncertain once the outcome is known.
     */
    private fun beginOperation(
        operation: com.orqen.harness.data.CheckpointOperation,
        summary: String,
    ): String {
        val current = _state.value
        val chatKey = chatKeyFor(current.activeProject?.id, current.activeChatId)
        if (chatKey.isBlank()) return ""
        val entry = com.orqen.harness.data.ResumeCheckpoint(
            operation = operation,
            status = com.orqen.harness.data.CheckpointStatus.RUNNING,
            summary = summary.take(200),
        )
        resumeCheckpoints.record(chatKey, entry)
        return entry.callId
    }

    private fun finishOperation(
        callId: String,
        status: com.orqen.harness.data.CheckpointStatus,
        resultDigest: String = "",
    ) {
        if (callId.isBlank()) return
        val current = _state.value
        val chatKey = chatKeyFor(current.activeProject?.id, current.activeChatId)
        if (chatKey.isBlank()) return
        resumeCheckpoints.complete(chatKey, callId, status, resultDigest)
    }

    /**
     * Prompt suffix for resumed work: the configured resume prompt plus the
     * operation ledger, so a resumed agent does not repeat completed work.
     */
    private fun resumePromptSuffix(): String {
        val current = _state.value
        val chatKey = chatKeyFor(current.activeProject?.id, current.activeChatId)
        if (chatKey.isBlank()) return ""
        val ledger = resumeCheckpoints.resumeContext(chatKey)
        val hasInterrupted = resumeCheckpoints.load(chatKey).any {
            it.status == com.orqen.harness.data.CheckpointStatus.UNCERTAIN ||
                it.status == com.orqen.harness.data.CheckpointStatus.FAILED ||
                it.status == com.orqen.harness.data.CheckpointStatus.RUNNING
        }
        if (ledger.isBlank() || !hasInterrupted) return ""
        val prompt = agentSettings.resumePromptFor(chatKey)
        return "\n\n## Resume instructions\n$prompt\n\n$ledger"
    }

    /**
     * Leaves the workspace and opens the Settings tab.
     *
     * Used by the workspace overflow menu's "Models and providers" entry: it is real navigation to
     * the existing Settings screen, not a second settings implementation.
     */
    fun requestOpenSettings(section: String? = null) {
        closeProject()
        _state.update {
            it.copy(
                settingsOpenRequest = it.settingsOpenRequest + 1,
                settingsSectionRequest = section,
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Swarms
    // ---------------------------------------------------------------------------------------

    /**
     * Model choices the team sheet may assign.
     *
     * Only providers the app can really speak to over HTTPS are listed, and only when a key is
     * stored, so the sheet can never offer a worker that would fail on its first request.
     */
    private fun swarmChoices(): List<SwarmModelChoice> {
        val choices = mutableListOf<SwarmModelChoice>()
        val savedProfile by lazy { preferences.loadProvider(vault) }
        ProviderKind.entries.forEach { kind ->
            // Only the two wire shapes the swarm client can actually speak.
            when (kind.protocol) {
                com.orqen.harness.model.ProviderProtocol.ANTHROPIC,
                com.orqen.harness.model.ProviderProtocol.ANTHROPIC_GATEWAY,
                com.orqen.harness.model.ProviderProtocol.CLAUDE_LOGIN,
                com.orqen.harness.model.ProviderProtocol.OPENAI_CHAT,
                com.orqen.harness.model.ProviderProtocol.OPENROUTER,
                -> Unit
                else -> return@forEach
            }
            if (vault.get(kind.name).orEmpty().isBlank()) return@forEach
            val model = if (savedProfile.kind == kind) savedProfile.model else kind.defaultModel
            if (model.isBlank()) return@forEach
            // Without a reachable endpoint a member can never run; do not offer it.
            val baseUrl = if (savedProfile.kind == kind) savedProfile.resolvedBaseUrl else kind.defaultBaseUrl
            if (baseUrl.isBlank()) return@forEach
            choices += SwarmModelChoice(
                providerLabel = kind.title,
                providerKind = com.orqen.harness.swarm.SwarmProviderIds.of(kind.name),
                model = model,
            )
        }
        return choices
    }

    /** Recomputes the assignable models, e.g. after a provider key changes. */
    fun refreshSwarmChoices() {
        _state.update { it.copy(swarmModelChoices = swarmChoices()) }
    }

    /** Loads the saved team settings for [chatId] so each chat keeps its own swarm. */
    private fun loadSwarmForChat(chatId: String?) {
        if (chatId.isNullOrBlank()) {
            _state.update { it.copy(swarmConfig = com.orqen.harness.swarm.SwarmConfig(chatId = ""), swarmRun = null) }
            return
        }
        val saved = preferences.loadSwarmConfig(chatId)
        _state.update {
            it.copy(
                swarmConfig = saved ?: com.orqen.harness.swarm.SwarmConfig(chatId = chatId),
                swarmRun = null,
                swarmTeamUsage = null,
            )
        }
    }

    /** Turns swarms on/off for the active chat. The setting stays on until the user stops it. */
    fun toggleSwarm() {
        val chatId = _state.value.activeChatId
        if (chatId.isNullOrBlank()) return
        val current = _state.value.swarmConfig
        val enabled = !current.enabled
        var next = current.copy(chatId = chatId, enabled = enabled)
        // Turning the mode on should produce a team that can actually run, not an empty shell.
        if (enabled && next.members.isEmpty()) {
            val seeded = seedSwarmTeam(next)
            if (seeded == null) {
                _state.update { it.copy(toastMessage = str(R.string.swarm_no_models)) }
                return
            }
            next = seeded
            _state.update { it.copy(toastMessage = str(R.string.swarm_seeded_team)) }
        }
        saveSwarmConfig(next)
    }

    /**
     * Builds a usable default team from the connected providers: one lead and two workers.
     *
     * Returns null when no provider has a key, because a team with no models can never run.
     */
    private fun seedSwarmTeam(config: com.orqen.harness.swarm.SwarmConfig): com.orqen.harness.swarm.SwarmConfig? {
        val choice = _state.value.swarmModelChoices.firstOrNull() ?: return null
        val lead = com.orqen.harness.swarm.SwarmMember(
            role = com.orqen.harness.swarm.SwarmRole.LEAD,
            name = "Lead",
            providerLabel = choice.providerLabel,
            providerKind = choice.providerKind,
            model = choice.model,
        )
        val withLead = config.copy(members = listOf(lead))
        val workerTemplate = lead.copy(role = com.orqen.harness.swarm.SwarmRole.WORKER, name = "Worker")
        return com.orqen.harness.swarm.SwarmConfigEditor.withWorkerCount(withLead, 2, workerTemplate)
    }

    /** Persists a team configuration. Disabling it never cancels a run that is already going. */
    fun saveSwarmConfig(config: com.orqen.harness.swarm.SwarmConfig) {
        val chatId = config.chatId.ifBlank { _state.value.activeChatId.orEmpty() }
        val normalized = com.orqen.harness.swarm.SwarmConfigEditor.normalize(config.copy(chatId = chatId))
        preferences.saveSwarmConfig(normalized)
        _state.update { it.copy(swarmConfig = normalized) }
    }

    /**
     * Cancels the running team; workers are cancelled through the coordinator's coroutine.
     *
     * The turn's live fields are cleared with it, so canceling a team can never leave the chat
     * stuck on a running spinner with no session behind it.
     */
    fun cancelSwarmRun() {
        activeSwarmCoordinator?.cancel()
        activeSwarmCoordinator = null
        swarmJob?.cancel()
        swarmJob = null
        _state.update { current ->
            clearedRunState(finishWorkSegment(current, System.currentTimeMillis())).copy(
                swarmRun = null,
                isRunning = false,
                liveThinking = false,
            )
        }
    }

    /** Live per-session context telemetry map; observed only by the compact context indicator. */
    val telemetrySessions: kotlinx.coroutines.flow.StateFlow<Map<String, com.orqen.harness.intelligence.SessionContextTelemetry>>
        get() = com.orqen.harness.intelligence.OrqenIntelligence.telemetry.sessionUpdates

    fun ensureSessionTelemetry(projectId: String, chatId: String, messages: List<ChatMessage>): com.orqen.harness.intelligence.SessionContextTelemetry {
        val key = "$projectId/$chatId"
        val current = _state.value
        val providerName = if (current.agentKind == AgentKind.ANTIGRAVITY) "Antigravity" else current.provider.kind.title
        val modelName = if (current.agentKind == AgentKind.ANTIGRAVITY) current.antigravityModel else current.provider.model
        val estimatedTokens = messages.sumOf { com.orqen.harness.intelligence.TokenEstimator.estimate(it.text).toLong() }
        val turns = messages.mapNotNull { it.turnTelemetry }
        return com.orqen.harness.intelligence.OrqenIntelligence.telemetry.seedFromHistory(
            sessionKey = key,
            provider = providerName,
            model = modelName,
            messagesTextEstimateTokens = estimatedTokens,
            turns = turns,
        )
    }

    private fun activeTelemetrySessionKey(
        project: Project? = _state.value.activeProject,
        chatId: String? = _state.value.activeChatId,
    ): String = "${project?.id.orEmpty()}/${chatId.orEmpty()}"

    /** Snapshot of what the engine has measured since app start. Never persisted. */
    fun intelligenceSnapshot(): com.orqen.harness.intelligence.MetricsSnapshot =
        com.orqen.harness.intelligence.OrqenIntelligence.snapshot()

    fun resetIntelligenceMetrics() {
        com.orqen.harness.intelligence.OrqenIntelligence.metrics.reset()
        com.orqen.harness.intelligence.OrqenIntelligence.memory.clear()
    }

    fun finishInitialLanguageSetup() {
        preferences.initialLanguageSelected = true
        _state.update { it.copy(initialLanguageSelected = true) }
    }

    fun reopenInitialLanguageSetup() {
        preferences.initialLanguageSelected = false
        _state.update { it.copy(initialLanguageSelected = false) }
    }

    fun getSavedApiKey(kind: ProviderKind): String = vault.get(kind.name).orEmpty()

    fun getSavedApiKeys(kind: ProviderKind): List<ApiKeyInfo> = vault.list(kind.name)

    fun addApiKey(kind: ProviderKind, name: String, secret: String): List<ApiKeyInfo> {
        vault.add(kind.name, name, secret)
        val keys = vault.list(kind.name)
        refreshActiveApiKey(kind)
        return keys
    }

    fun activateApiKey(kind: ProviderKind, keyId: String): List<ApiKeyInfo> {
        vault.activate(kind.name, keyId)
        refreshActiveApiKey(kind)
        return vault.list(kind.name)
    }

    fun removeApiKey(kind: ProviderKind, keyId: String): List<ApiKeyInfo> {
        vault.remove(kind.name, keyId)
        refreshActiveApiKey(kind)
        return vault.list(kind.name)
    }

    private fun refreshActiveApiKey(kind: ProviderKind) {
        if (_state.value.provider.kind != kind) return
        val keys = vault.list(kind.name)
        _state.update { current ->
            current.copy(
                activeApiKeyName = keys.firstOrNull(ApiKeyInfo::isActive)?.name,
                provider = current.provider.copy(hasSecret = keys.isNotEmpty()),
            )
        }
    }

    /** Keeps both agent bridges mapped to the same workspace root; the active one is used. */
    private fun configureBridgeRoots(projectId: String, rootPath: String) {
        claudeRuntime.configureProjectRoot(projectId, rootPath)
        dshRuntime.configureProjectRoot(projectId, rootPath)
        antigravityRuntime.configureProjectRoot(projectId, rootPath)
    }

    init {
        viewModelScope.launch { RuntimeSetupController.snapshot.collect(::onSetupSnapshot) }
        viewModelScope.launch { bootstrap() }
    }

    private suspend fun bootstrap() {
        if (!supportsArm64Runtime(android.os.Build.SUPPORTED_ABIS, System.getProperty("os.arch"))) {
            _state.update {
                it.copy(
                    startupStage = StartupStage.SETUP_REQUIRED,
                    startupMessage = str(R.string.vm_arm64_required),
                    startupError = null,
                    startupErrorIsOffline = false,
                )
            }
            return
        }
        val setupSnapshot = RuntimeSetupController.snapshot.value
        if (setupSnapshot.status == RuntimeSetupStatus.RUNNING) {
            onSetupSnapshot(setupSnapshot)
            resumeRuntimeSetupService()
            return
        }
        val installed = withContext(Dispatchers.IO) {
            // Upgrades from the old single-bundle layout keep every already-installed tool.
            installer.migrateLegacyToolMarkers()
            installer.isInstalled().also { ready ->
                if (ready) {
                    installer.cleanupLegacyWorkspaceScaffolding()
                    runCatching { com.orqen.harness.backup.BackupManager.applyPendingHome(getApplication<Application>().filesDir) }
                }
            }
        }
        _state.update { current ->
            current.copy(
                installedDevStacks = if (installed) installer.installedStacks() else current.installedDevStacks,
                installedAgentVersions = if (installed) installer.installedAgentVersions() else emptyMap(),
            )
        }
        when {
            !installed && setupSnapshot.status == RuntimeSetupStatus.ERROR -> onSetupSnapshot(setupSnapshot)
            !installed -> _state.update { it.copy(startupStage = StartupStage.SETUP_REQUIRED, startupProgress = 0f) }
            !preferences.onboardingComplete -> {
                preferences.runtimeSetupComplete = true
                _state.update { it.copy(startupStage = StartupStage.MODEL_SETUP, startupProgress = 1f) }
            }
            else -> initializeRuntime()
        }
    }

    fun startRuntimeSetup() {
        if (state.value.startupStage == StartupStage.INSTALLING) return
        setupCompletionHandled = false
        _state.update {
            it.copy(
                startupStage = StartupStage.INSTALLING,
                startupProgress = 0.01f,
                startupMessage = str(R.string.vm_preparing_workspace),
                startupBytes = null,
                startupLogs = listOf("\$ " + str(R.string.vm_preparing_workspace)),
                startupIndeterminate = false,
                startupError = null,
                startupErrorIsOffline = false,
                showDetailedSetupProgress = true,
            )
        }
        resumeRuntimeSetupService()
    }

    fun retryStartup() {
        if (installer.isInstalled()) viewModelScope.launch { initializeRuntime() } else {
            _state.update { it.copy(startupStage = StartupStage.SETUP_REQUIRED, startupError = null) }
            startRuntimeSetup()
        }
    }

    private fun resumeRuntimeSetupService() {
        val stacks = _state.value.selectedDevStacks.joinToString(",") { it.name }
        ContextCompat.startForegroundService(
            getApplication(),
            Intent(getApplication(), RuntimeSetupService::class.java)
                .setAction(RuntimeSetupService.ACTION_START)
                .putExtra(RuntimeSetupService.EXTRA_STACKS, stacks)
                .putExtra(RuntimeSetupService.EXTRA_AGENT, _state.value.agentKind.name),
        )
    }

    private fun onSetupSnapshot(snapshot: RuntimeSetupSnapshot) {
        when (snapshot.status) {
            RuntimeSetupStatus.RUNNING -> _state.update {
                it.copy(
                    startupStage = StartupStage.INSTALLING,
                    startupProgress = snapshot.progress,
                    startupMessage = snapshot.message,
                    startupBytes = snapshot.totalBytes?.let { total -> (snapshot.downloadedBytes ?: 0L) to total },
                    startupLogs = snapshot.logs,
                    startupIndeterminate = snapshot.indeterminate,
                    startupError = null,
                    startupErrorIsOffline = false,
                )
            }
            RuntimeSetupStatus.COMPLETE -> {
                if (setupCompletionHandled) return
                setupCompletionHandled = true
                preferences.runtimeSetupComplete = true
                viewModelScope.launch {
                    val (installedStacks, installedAgents) = withContext(Dispatchers.IO) {
                        installer.installedStacks() to installer.installedAgentVersions()
                    }
                    _state.update {
                        it.copy(
                            installedDevStacks = installedStacks,
                            installedAgentVersions = installedAgents,
                        )
                    }
                    if (preferences.onboardingComplete) {
                        initializeRuntime()
                    } else {
                        _state.update {
                            it.copy(
                                startupStage = StartupStage.MODEL_SETUP,
                                startupProgress = 1f,
                                startupBytes = null,
                                startupIndeterminate = false,
                            )
                        }
                    }
                }
            }
            RuntimeSetupStatus.ERROR -> _state.update {
                it.copy(
                    startupStage = StartupStage.ERROR,
                    startupMessage = snapshot.message,
                    startupProgress = snapshot.progress,
                    startupLogs = snapshot.logs,
                    startupIndeterminate = false,
                    startupError = snapshot.errorMessage,
                    startupErrorIsOffline = snapshot.offline,
                )
            }
            RuntimeSetupStatus.CANCELLED -> _state.update {
                it.copy(
                    startupStage = StartupStage.SETUP_REQUIRED,
                    startupMessage = str(R.string.vm_setup_paused),
                    startupProgress = snapshot.progress,
                    startupLogs = snapshot.logs,
                    startupIndeterminate = false,
                )
            }
            RuntimeSetupStatus.IDLE -> Unit
        }
    }

    private suspend fun initializeRuntime() {
        val startedAt = SystemClock.elapsedRealtime()
        _state.update {
            it.copy(
                startupStage = StartupStage.INITIALIZING,
                startupProgress = 0.05f,
                startupMessage = str(R.string.vm_opening_workspace),
                startupBytes = null,
                startupLogs = listOf("\$ " + str(R.string.vm_opening_workspace)),
                startupIndeterminate = false,
                startupError = null,
                startupErrorIsOffline = false,
            )
        }
        val result = runCatching {
            withContext(Dispatchers.IO) {
                installer.initializeExisting { progress ->
                    _state.update { current ->
                        current.copy(
                            startupProgress = 0.05f + progress.fraction * 0.95f,
                            startupMessage = progress.message,
                            startupBytes = null,
                            startupLogs = mergeStartupLog(current.startupLogs, progress),
                        )
                    }
                }
            }
        }
        if (result.isSuccess) {
            // The real version probe can finish in a fraction of a second on fast phones.
            // Keep the successful loading state visible long enough to be understandable.
            val remaining = MINIMUM_INITIALIZATION_SCREEN_MS - (SystemClock.elapsedRealtime() - startedAt)
            if (remaining > 0) delay(remaining)
            _state.update {
                it.copy(
                    startupStage = StartupStage.READY,
                    startupProgress = 1f,
                    installedDevStacks = installer.installedStacks(),
                    installedAgentVersions = installer.installedAgentVersions(),
                )
            }
            autoPingApi()
            checkForAppUpdate()
        } else {
            showStartupError(result.exceptionOrNull() ?: IllegalStateException(str(R.string.vm_initialization_failed)))
        }
    }

    fun checkForAppUpdate(force: Boolean = false) {
        if (!force && System.currentTimeMillis() - preferences.lastAppUpdateCheckMillis < 24L * 60L * 60L * 1000L) return
        viewModelScope.launch(Dispatchers.IO) {
            val update = runCatching { appUpdater().check() }.getOrNull()
            preferences.lastAppUpdateCheckMillis = System.currentTimeMillis()
            if (update != null) {
                _state.update {
                    it.copy(appUpdate = update, appUpdateStatus = AppUpdateStatus.AVAILABLE, appUpdateError = null)
                }
            }
        }
    }

    /** Debug builds only: persist a manifest URL override and re-check immediately. */
    fun setDebugUpdateManifestUrl(url: String) {
        if (!BuildConfig.DEBUG) return
        preferences.debugUpdateManifestUrl = url.trim()
        preferences.lastAppUpdateCheckMillis = 0L
        checkForAppUpdate(force = true)
    }

    /** Debug builds only: clear the manifest URL override and re-check the default channel. */
    fun clearDebugUpdateManifestUrl() {
        if (!BuildConfig.DEBUG) return
        preferences.debugUpdateManifestUrl = ""
        preferences.lastAppUpdateCheckMillis = 0L
        checkForAppUpdate(force = true)
    }

    /** Debug builds only: the currently-active manifest URL override (empty = default). */
    fun debugUpdateManifestUrl(): String = if (BuildConfig.DEBUG) preferences.debugUpdateManifestUrl else ""

    fun installAppUpdate() {
        val info = _state.value.appUpdate ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !getApplication<Application>().packageManager.canRequestPackageInstalls()) {
            _state.update { it.copy(appUpdateStatus = AppUpdateStatus.PERMISSION_REQUIRED) }
            return
        }
        if (_state.value.appUpdateStatus == AppUpdateStatus.DOWNLOADING) return
        _state.update {
            it.copy(appUpdateStatus = AppUpdateStatus.DOWNLOADING, appUpdateDownloadedBytes = 0L, appUpdateTotalBytes = info.sizeBytes, appUpdateError = null)
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                appUpdater().download(info) { downloaded, total ->
                    _state.update { current -> current.copy(appUpdateDownloadedBytes = downloaded, appUpdateTotalBytes = total) }
                }
            }.onSuccess { apk ->
                _state.update { it.copy(appUpdateStatus = AppUpdateStatus.INSTALLING) }
                runCatching { AndroidAppInstaller.install(getApplication(), apk) }.onFailure { error ->
                    _state.update { it.copy(appUpdateStatus = AppUpdateStatus.ERROR, appUpdateError = error.message ?: str(R.string.vm_installer_start_failed)) }
                }
            }.onFailure { error ->
                _state.update { it.copy(appUpdateStatus = AppUpdateStatus.ERROR, appUpdateError = error.message ?: str(R.string.vm_update_download_failed)) }
            }
        }
    }

    fun dismissAppUpdateError() {
        _state.update { it.copy(appUpdateStatus = AppUpdateStatus.AVAILABLE, appUpdateError = null) }
    }

    private fun mergeStartupLog(
        existing: List<String>,
        progress: RuntimeInstallProgress,
    ): List<String> {
        val prefix = "\$ ${progress.message}"
        val bytes = progress.totalBytes?.let { total ->
            val downloaded = progress.downloadedBytes ?: 0L
            " — %.1f / %.1f MB".format(downloaded / 1_048_576.0, total / 1_048_576.0)
        }.orEmpty()
        val nextLine = prefix + bytes
        val updated = if (existing.lastOrNull()?.startsWith(prefix) == true) {
            existing.dropLast(1) + nextLine
        } else {
            existing + nextLine
        }
        return updated.takeLast(80)
    }

    private fun showStartupError(error: Throwable) {
        val isOffline = generateSequence(error as Throwable?) { it.cause }
            .any { cause ->
                cause is UnknownHostException ||
                    cause.message.orEmpty().contains("unable to resolve host", ignoreCase = true) ||
                    cause.message.orEmpty().contains("no address associated with hostname", ignoreCase = true)
            }
        val message = if (isOffline) {
            str(R.string.vm_setup_offline)
        } else {
            error.message?.take(300) ?: str(R.string.vm_setup_generic_error)
        }
        _state.update {
            it.copy(
                startupStage = StartupStage.ERROR,
                startupError = message,
                startupErrorIsOffline = isOffline,
            )
        }
    }

    fun finishOnboarding(profile: ProviderProfile, secret: String) {
        if (_state.value.agentKind == AgentKind.CLAUDE_CODE && profile.kind == ProviderKind.CUSTOM) {
            preferences.saveClaudeCustomHeaders(vault, profile)
        }
        vault.put(profile.kind.name, secret)
        val saved = profile.copy(
            hasSecret = secret.isNotBlank() || vault.contains(profile.kind.name),
        )
        preferences.saveProvider(saved, _state.value.agentKind)
        preferences.onboardingComplete = true
        _state.update { it.copy(onboardingComplete = true, provider = saved, startupStage = StartupStage.READY) }
        refreshActiveApiKey(profile.kind)
        // The team sheet offers exactly the providers that now have a working key.
        refreshSwarmChoices()
        autoPingApi()
    }

    fun finishAntigravityOnboarding() {
        check(_state.value.antigravityAuth.status == AntigravityAuthStatus.SIGNED_IN) {
            str(R.string.vm_antigravity_sign_in_first)
        }
        preferences.onboardingComplete = true
        _state.update { it.copy(onboardingComplete = true, startupStage = StartupStage.READY) }
    }

    /** Finishes first run without a provider so it can be configured later from Settings. */
    fun skipOnboarding() {
        preferences.onboardingComplete = true
        _state.update { it.copy(onboardingComplete = true, startupStage = StartupStage.READY) }
    }

    /** Lets first-run users escape a provider/login failure without losing saved credentials. */
    fun chooseOnboardingAgent(kind: AgentKind) {
        selectAgent(kind)
        _state.update {
            it.copy(
                startupStage = if (installer.isAgentInstalled(kind)) {
                    StartupStage.MODEL_SETUP
                } else {
                    StartupStage.SETUP_REQUIRED
                },
                startupError = null,
                startupErrorIsOffline = false,
            )
        }
    }

    fun updateProvider(profile: ProviderProfile, secret: String) = finishOnboarding(profile, secret)

    fun finishBackgroundSetup() {
        preferences.backgroundSetupComplete = true
        _state.update { it.copy(backgroundSetupComplete = true) }
    }

    /** Called from the first-launch setup screen; persists the agent choice for setup and Settings. */
    fun selectAgent(kind: AgentKind) {
        if (_state.value.agentKind == kind) return
        if (_state.value.isRunning) {
            _state.update { it.copy(toastMessage = str(R.string.vm_stop_agent_before_switching)) }
            return
        }
        if (kind == AgentKind.ANTIGRAVITY) attemptedAntigravityUpgrade = false
        val selectingInitialAgent = !preferences.runtimeSetupComplete
        preferences.agentKind = kind.stableId
        if (selectingInitialAgent) preferences.primaryAgentKind = kind.stableId
        _state.update { current ->
            preferences.saveProvider(current.provider, current.agentKind)
            val provider = preferences.loadProvider(vault, kind)
            current.copy(
                agentKind = kind,
                primaryAgentKind = if (selectingInitialAgent) kind else current.primaryAgentKind,
                provider = provider,
                activeApiKeyName = vault.list(provider.kind.name).firstOrNull(ApiKeyInfo::isActive)?.name,
                // Ping results belong to the previous agent; never leak them across.
                apiPingStatus = ApiPingStatus.IDLE,
                apiPingMessage = null,
            )
        }
    }

    /** Installs the other agent on demand (Settings) with live progress, then switches to it. */
    fun installAgent(kind: AgentKind) {
        val allowed = permissionAllows(
            category = com.orqen.harness.runtime.PermissionCategory.PACKAGE_INSTALL,
            detail = kind.title,
            scopeKey = kind.stableId,
        ) { installAgent(kind) }
        if (!allowed) return
        if (_state.value.agentInstalling != null || _state.value.agentUpdating != null) return
        if (_state.value.isRunning) {
            _state.update { it.copy(toastMessage = str(R.string.vm_stop_agent_before_switching)) }
            return
        }
        if (installer.isAgentInstalled(kind)) {
            selectAgent(kind)
            return
        }
        _state.update {
            it.copy(
                agentInstalling = kind,
                agentMessage = str(R.string.vm_preparing_named, kind.localizedTitle(getApplication())),
                agentProgress = 0f,
                agentDownloadedBytes = null,
                agentTotalBytes = null,
                agentBytesPerSecond = null,
            )
        }
        viewModelScope.launch {
            var sampleBytes = 0L
            var sampleAt = SystemClock.elapsedRealtime()
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    agentRegistry.require(kind).install(installer) { progress ->
                        val now = SystemClock.elapsedRealtime()
                        val bytes = progress.downloadedBytes
                        val elapsed = now - sampleAt
                        val speed = if (bytes != null && elapsed >= 500L) {
                            ((bytes - sampleBytes).coerceAtLeast(0L) * 1_000L / elapsed.coerceAtLeast(1L)).also {
                                sampleBytes = bytes
                                sampleAt = now
                            }
                        } else _state.value.agentBytesPerSecond
                        _state.update { current ->
                            current.copy(
                                agentMessage = progress.message,
                                agentProgress = progress.fraction.coerceIn(0f, 1f),
                                agentDownloadedBytes = bytes ?: current.agentDownloadedBytes,
                                agentTotalBytes = progress.totalBytes ?: current.agentTotalBytes,
                                agentBytesPerSecond = speed,
                            )
                        }
                    }
                }
            }
            result.onSuccess {
                if (kind == AgentKind.DEEPSEEK_HARNESS) preferences.dshVersion = installer.dshVersion
                selectAgent(kind)
            }
            _state.update { current ->
                current.copy(
                    installedAgentVersions = installer.installedAgentVersions(),
                    agentInstalling = null,
                    agentProgress = 0f,
                    agentDownloadedBytes = null,
                    agentTotalBytes = null,
                    agentBytesPerSecond = null,
                    agentMessage = result.fold(
                        onSuccess = { str(R.string.vm_agent_ready, kind.localizedTitle(getApplication())) },
                        onFailure = { _ -> result.exceptionOrNull()?.message?.take(200) ?: str(R.string.vm_install_failed_named, kind.localizedTitle(getApplication())) },
                    ),
                )
            }
        }
    }

    fun checkAgentUpdates() {
        if (_state.value.agentUpdatesChecking || _state.value.agentUpdating != null || _state.value.isRunning) return
        _state.update { it.copy(agentUpdatesChecking = true, agentUpdateMessage = str(R.string.vm_checking_agent_releases)) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { installer.checkAgentUpdates() } }
            _state.update {
                it.copy(
                    agentUpdates = result.getOrDefault(emptyMap()),
                    agentUpdatesChecking = false,
                    agentUpdateMessage = result.fold(
                        onSuccess = { updates -> if (updates.isEmpty()) str(R.string.vm_agents_up_to_date) else plural(R.plurals.vm_agent_updates_available, updates.size, updates.size) },
                        onFailure = { error -> error.message?.take(200) ?: str(R.string.vm_agent_update_check_failed) },
                    ),
                )
            }
        }
    }

    fun updateAgent(kind: AgentKind) {
        val current = _state.value
        val update = current.agentUpdates[kind] ?: return
        if (current.agentUpdating != null || current.agentInstalling != null || current.isRunning) return
        if (kind == AgentKind.ANTIGRAVITY) {
            if (current.antigravityAuth.status !in ANTIGRAVITY_IDLE_AUTH_STATES ||
                (current.agentKind == kind && current.apiPingStatus == ApiPingStatus.PINGING)
            ) return
            antigravityModelRefresh?.cancel()
        }
        _state.update {
            it.copy(
                agentUpdating = kind,
                antigravityModelsLoading = if (kind == AgentKind.ANTIGRAVITY) false else it.antigravityModelsLoading,
                agentUpdateMessage = str(R.string.vm_preparing_version, kind.localizedTitle(getApplication()), update.latestVersion),
                agentUpdateProgress = 0f,
                agentUpdateIndeterminate = false,
                agentUpdateDownloadedBytes = null,
                agentUpdateTotalBytes = null,
                agentUpdateBytesPerSecond = null,
            )
        }
        viewModelScope.launch {
            var sampleBytes = 0L
            var sampleAt = SystemClock.elapsedRealtime()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    installer.updateAgent(kind, update.latestVersion) { progress ->
                        val now = SystemClock.elapsedRealtime()
                        val bytes = progress.downloadedBytes
                        val elapsed = now - sampleAt
                        val speed = if (bytes != null && elapsed >= 500L) {
                            ((bytes - sampleBytes).coerceAtLeast(0L) * 1_000L / elapsed.coerceAtLeast(1L)).also {
                                sampleBytes = bytes
                                sampleAt = now
                            }
                        } else _state.value.agentUpdateBytesPerSecond
                        _state.update {
                            it.copy(
                                agentUpdateMessage = progress.message,
                                agentUpdateProgress = progress.fraction.coerceIn(0f, 1f),
                                agentUpdateIndeterminate = progress.indeterminate,
                                agentUpdateDownloadedBytes = bytes ?: it.agentUpdateDownloadedBytes,
                                agentUpdateTotalBytes = progress.totalBytes ?: it.agentUpdateTotalBytes,
                                agentUpdateBytesPerSecond = speed,
                            )
                        }
                    }
                }
            }
            _state.update { current ->
                current.copy(
                    installedAgentVersions = installer.installedAgentVersions(),
                    agentUpdates = if (result.isSuccess) current.agentUpdates - kind else current.agentUpdates,
                    agentUpdating = null,
                    agentUpdateMessage = result.fold(
                        onSuccess = { str(R.string.vm_agent_updated_to, kind.localizedTitle(getApplication()), update.latestVersion) },
                        onFailure = { error -> error.message?.take(220) ?: str(R.string.vm_update_failed_named, kind.localizedTitle(getApplication())) },
                    ),
                    agentUpdateProgress = if (result.isSuccess) 1f else 0f,
                    agentUpdateIndeterminate = false,
                    agentUpdateDownloadedBytes = null,
                    agentUpdateTotalBytes = null,
                    agentUpdateBytesPerSecond = null,
                )
            }
            if (result.isSuccess && kind == AgentKind.ANTIGRAVITY) {
                preferences.antigravityModelsRefreshedMillis = 0L
                antigravityModelRefresh?.cancel()
                _state.update { it.copy(antigravityModelsLoading = false) }
                refreshAntigravityModels(quiet = true)
            }
        }
    }

    fun startAntigravityLogin() {
        if (_state.value.agentInstalling != null || _state.value.agentUpdating == AgentKind.ANTIGRAVITY ||
            _state.value.isRunning
        ) return
        lastOpenedAntigravityAuthUrl = null
        viewModelScope.launch { antigravityAuthController.beginLogin() }
    }

    fun submitAntigravityCode(code: String) {
        runCatching { antigravityAuthController.submitCode(code) }
            .onFailure { error -> _state.update { it.copy(toastMessage = error.message ?: str(R.string.vm_submit_code_failed)) } }
    }

    fun logoutAntigravity() {
        viewModelScope.launch {
            runCatching { antigravityAuthController.logout() }
                .onFailure { error -> _state.update { it.copy(toastMessage = error.message ?: str(R.string.vm_sign_out_failed)) } }
        }
    }

    fun setAntigravityModel(model: String) {
        preferences.antigravityModel = model
        val modelEffort = antigravityEffortFromModel(model)
        if (modelEffort != null) preferences.antigravityEffort = modelEffort
        _state.update {
            it.copy(
                antigravityModel = model,
                antigravityEffort = modelEffort ?: it.antigravityEffort,
            )
        }
    }

    fun setAntigravityEffort(effort: String) {
        if (effort !in setOf("low", "medium", "high", "xhigh")) return
        val current = _state.value
        val matchingModel = antigravityModelWithEffort(current.antigravityModel, effort)
            ?.takeIf { candidate -> current.antigravityModels.isEmpty() || candidate in current.antigravityModels }
        if (current.antigravityModel.isNotBlank() &&
            antigravityEffortFromModel(current.antigravityModel) != null &&
            matchingModel == null
        ) {
            _state.update { it.copy(toastMessage = str(
                R.string.vm_model_no_effort,
                str(
                    when (effort) {
                        "low" -> R.string.vm_effort_low
                        "medium" -> R.string.vm_effort_medium
                        else -> R.string.vm_effort_high
                    },
                ),
            )) }
            return
        }
        preferences.antigravityEffort = effort
        matchingModel?.let { preferences.antigravityModel = it }
        _state.update {
            it.copy(
                antigravityEffort = effort,
                antigravityModel = matchingModel ?: it.antigravityModel,
            )
        }
    }

    fun refreshAntigravityModels(quiet: Boolean = false) {
        val auth = _state.value.antigravityAuth
        if (auth.status != AntigravityAuthStatus.SIGNED_IN || _state.value.antigravityModelsLoading ||
            _state.value.agentUpdating == AgentKind.ANTIGRAVITY || !installer.isAgentInstalled(AgentKind.ANTIGRAVITY)
        ) return
        _state.update { it.copy(antigravityModelsLoading = true) }
        antigravityModelRefresh = viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val runtime = installer.installedRuntime()
                val workspace = File(getApplication<Application>().filesDir, "workspaces/antigravity-models").apply { mkdirs() }
                val process = installer.process(
                    runtime.proot,
                    runtime.rootfs,
                    workspace,
                    emptyMap(),
                    listOf(com.orqen.harness.runtime.RuntimeInstaller.AGY_GUEST_PATH, "models"),
                    guestWorkspacePath = "/workspace/antigravity-models",
                    emulateHardLinks = false,
                )
                try {
                    val finished = kotlinx.coroutines.withTimeoutOrNull(ANTIGRAVITY_MODELS_TIMEOUT_MS) {
                        while (process.isAlive) delay(50)
                        true
                    } ?: false
                    check(finished) { str(R.string.vm_antigravity_list_models_failed) }
                } finally {
                    if (process.isAlive) process.destroyForcibly()
                }
                val exitCode = process.waitFor()
                val output = (process as? NativeSpawnProcess)?.outputFile?.readTailText(MAX_PROCESS_OUTPUT_BYTES).orEmpty()
                if (com.orqen.harness.runtime.antigravitySignInCheck(output, exitCode) ==
                    com.orqen.harness.runtime.AntigravitySignInCheck.SIGNED_OUT
                ) {
                    error(str(R.string.vm_antigravity_reconnect))
                }
                check(exitCode == 0) { str(R.string.vm_antigravity_list_models_failed) }
                parseAntigravityModelList(output.lineSequence().map { sanitizeTerminalOutput(it) })
                    .also { check(it.isNotEmpty()) { str(R.string.vm_antigravity_no_models) } }
            }
            withContext(Dispatchers.Main) {
                val currentAuth = _state.value.antigravityAuth
                if (!preferences.antigravitySignedIn || currentAuth.status != AntigravityAuthStatus.SIGNED_IN ||
                    currentAuth.accountEmail != auth.accountEmail
                ) return@withContext
                _state.update { current ->
                    result.fold(
                        onSuccess = { models ->
                            val preferred = antigravityModelWithEffort(
                                current.antigravityModel,
                                current.antigravityEffort,
                            )?.takeIf(models::contains)
                            val selected = preferred
                                ?: current.antigravityModel.takeIf(models::contains)
                                ?: models.first()
                            val selectedEffort = antigravityEffortFromModel(selected) ?: current.antigravityEffort
                            preferences.antigravityModel = selected
                            preferences.antigravityEffort = selectedEffort
                            preferences.antigravityModels = models
                            preferences.antigravityModelsRefreshedMillis = System.currentTimeMillis()
                            current.copy(
                                antigravityModelsLoading = false,
                                antigravityModels = models,
                                antigravityModel = selected,
                                antigravityEffort = selectedEffort,
                            )
                        },
                        onFailure = { error -> current.copy(
                            antigravityModelsLoading = false,
                            toastMessage = if (quiet) current.toastMessage
                            else error.message ?: str(R.string.vm_antigravity_models_load_failed),
                        ) },
                    )
                }
            }
        }
    }



    /** Refreshes the account's Antigravity models at most once a day in the background. */
    private fun refreshAntigravityModelsIfStale() {
        if (!preferences.antigravitySignedIn) return
        val age = System.currentTimeMillis() - preferences.antigravityModelsRefreshedMillis
        if (preferences.antigravityModels.isEmpty() || age > ANTIGRAVITY_MODELS_MAX_AGE_MS) {
            refreshAntigravityModels(quiet = true)
        }
    }

    /** Called from the first-launch tool picker; persists the choice for setup and Settings. */
    fun toggleDevStack(stack: DevStack) {
        if (stack == DevStack.WEB) return
        val updated = _state.value.selectedDevStacks.toMutableSet().apply {
            if (!add(stack)) remove(stack)
        }
        preferences.selectedDevStacks = updated.map { it.name }.toSet()
        _state.update { it.copy(selectedDevStacks = updated) }
    }

    /** Installs one development stack on demand (Settings) with live progress. */
    fun installDevStack(stack: DevStack, refreshAndroidHealthAfter: Boolean = false) {
        // Installing software changes the device, so it is approved in every mode.
        val allowed = permissionAllows(
            category = com.orqen.harness.runtime.PermissionCategory.PACKAGE_INSTALL,
            detail = stack.localizedLabel(getApplication<Application>()),
            scopeKey = stack.name,
        ) { installDevStack(stack, refreshAndroidHealthAfter) }
        if (!allowed) return
        if (_state.value.devStackInstalling != null) return
        _state.update {
            it.copy(
                devStackInstalling = stack,
                devStackRemoving = false,
                devStackMessage = str(R.string.vm_preparing_named, stack.localizedLabel(getApplication())),
                devStackProgress = 0f,
                devStackBytes = null,
                devStackBytesPerSecond = null,
            )
        }
        viewModelScope.launch {
            var sampleBytes = 0L
            var sampleTime = android.os.SystemClock.elapsedRealtime()
            var latestSpeed: Long? = null
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    installer.ensureStackInstalled(stack) { progress ->
                        val transfer = progress.totalBytes?.let { total ->
                            (progress.downloadedBytes ?: 0L) to total
                        }
                        if (transfer != null) {
                            val now = android.os.SystemClock.elapsedRealtime()
                            val elapsed = now - sampleTime
                            val delta = transfer.first - sampleBytes
                            if (delta < 0L) {
                                sampleBytes = transfer.first
                                sampleTime = now
                                latestSpeed = null
                            } else if (elapsed >= 500L) {
                                latestSpeed = (delta * 1_000L / elapsed).coerceAtLeast(0L)
                                sampleBytes = transfer.first
                                sampleTime = now
                            }
                        } else {
                            sampleBytes = 0L
                            sampleTime = android.os.SystemClock.elapsedRealtime()
                            latestSpeed = null
                        }
                        _state.update { current ->
                            current.copy(
                                devStackMessage = progress.message,
                                devStackProgress = progress.fraction.coerceIn(0f, 1f),
                                devStackBytes = transfer,
                                devStackBytesPerSecond = latestSpeed,
                            )
                        }
                    }
                }
            }
            _state.update { current ->
                current.copy(
                    devStackInstalling = null,
                    devStackRemoving = false,
                    installedDevStacks = if (result.isSuccess) current.installedDevStacks + stack else current.installedDevStacks,
                    devStackProgress = 0f,
                    devStackBytes = null,
                    devStackBytesPerSecond = null,
                    devStackMessage = result.fold(
                        onSuccess = { str(R.string.vm_stack_tools_ready, stack.localizedLabel(getApplication())) },
                        onFailure = { _ -> result.exceptionOrNull()?.message?.take(200) ?: str(R.string.vm_install_failed_named, stack.localizedLabel(getApplication())) },
                    ),
                    androidHealthRunning = if (refreshAndroidHealthAfter) false else current.androidHealthRunning,
                )
            }
            if (refreshAndroidHealthAfter) refreshAndroidHealth()
        }
    }

    /** Removes an optional toolchain after the Settings confirmation dialog. */
    fun removeDevStack(stack: DevStack) {
        if (_state.value.devStackInstalling != null || stack == DevStack.WEB) return
        if (_state.value.isRunning || _state.value.projectTerminalRunning) {
            _state.update { it.copy(toastMessage = str(R.string.vm_stop_before_removing_tools)) }
            return
        }
        _state.update {
            it.copy(
                devStackInstalling = stack,
                devStackRemoving = true,
                devStackMessage = str(R.string.vm_removing_named, stack.localizedLabel(getApplication())),
                devStackProgress = 0.1f,
                devStackBytes = null,
                devStackBytesPerSecond = null,
            )
        }
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    installer.removeStack(stack) { progress ->
                        _state.update { current ->
                            current.copy(
                                devStackMessage = progress.message,
                                devStackProgress = progress.fraction.coerceIn(0f, 1f),
                            )
                        }
                    }
                }
            }
            if (result.isSuccess) {
                val selected = _state.value.selectedDevStacks - stack
                preferences.selectedDevStacks = selected.map { it.name }.toSet()
            }
            _state.update { current ->
                current.copy(
                    selectedDevStacks = if (result.isSuccess) current.selectedDevStacks - stack else current.selectedDevStacks,
                    installedDevStacks = if (result.isSuccess) current.installedDevStacks - stack else current.installedDevStacks,
                    devStackInstalling = null,
                    devStackRemoving = false,
                    devStackProgress = 0f,
                    devStackMessage = result.fold(
                        onSuccess = { str(R.string.vm_removed_named, stack.localizedLabel(getApplication())) },
                        onFailure = { result.exceptionOrNull()?.message?.take(200) ?: str(R.string.vm_remove_failed_named, stack.localizedLabel(getApplication())) },
                    ),
                    toastMessage = result.fold(
                        onSuccess = { str(R.string.vm_removed_named, stack.localizedLabel(getApplication())) },
                        onFailure = { str(R.string.vm_remove_failed_named, stack.localizedLabel(getApplication())) },
                    ),
                )
            }
        }
    }

    suspend fun discoverModels(profile: ProviderProfile, secret: String): ModelDiscoveryResult {
        val key = secret.ifBlank { vault.get(profile.kind.name).orEmpty() }
        val headers = com.orqen.harness.model.parseCustomProviderHeaders(profile.customHeaders)
            ?: return ModelDiscoveryResult.Failure(str(R.string.provider_custom_headers_invalid))
        return providerApi.discoverModels(
            profile.resolvedBaseUrl, key, providerProtocolForAgent(profile, _state.value.agentKind), headers,
        )
    }

    suspend fun validateProvider(
        profile: ProviderProfile,
        secret: String,
        models: List<com.orqen.harness.network.DiscoveredModel>,
    ): ConnectionValidation {
        val key = secret.ifBlank { vault.get(profile.kind.name).orEmpty() }
        val headers = com.orqen.harness.model.parseCustomProviderHeaders(profile.customHeaders)
            ?: return ConnectionValidation.Failure(str(R.string.provider_custom_headers_invalid))
        return providerApi.validate(
            profile.resolvedBaseUrl,
            profile.model,
            key,
            providerProtocolForAgent(profile, _state.value.agentKind),
            models,
            profile.openRouterProviderOrder,
            profile.openRouterAllowFallbacks,
            headers,
        )
    }

    /**
     * Background check at startup/after setup. Skips Claude subscriptions: their test boots Claude
     * Code (about a minute of heavy work on older phones), so it only runs when the user taps Test.
     */
    private fun autoPingApi() {
        val profile = _state.value.provider
        if (_state.value.agentKind == AgentKind.CLAUDE_CODE && profile.kind == ProviderKind.CLAUDE) return
        if (_state.value.agentKind == AgentKind.ANTIGRAVITY && installer.requiredAntigravityUpdate() != null) return
        pingApi()
    }

    fun pingApi() {
        if (_state.value.agentKind == AgentKind.ANTIGRAVITY) {
            testAntigravityConnection()
            return
        }
        val profile = _state.value.provider
        if (_state.value.agentKind == AgentKind.CLAUDE_CODE && profile.kind == ProviderKind.CLAUDE) {
            testClaudeSubscription(profile)
            return
        }
        if (profile.resolvedBaseUrl.isBlank() || profile.model.isBlank()) return
        if (_state.value.apiPingStatus == ApiPingStatus.PINGING) return
        _state.update { it.copy(apiPingStatus = ApiPingStatus.PINGING, apiPingMessage = str(R.string.vm_ping_sending)) }
        viewModelScope.launch {
            val key = vault.get(profile.kind.name).orEmpty()
            val result = providerApi.validate(
                profile.resolvedBaseUrl,
                profile.model,
                key,
                providerProtocolForAgent(profile, _state.value.agentKind),
                emptyList(),
                profile.openRouterProviderOrder,
                profile.openRouterAllowFallbacks,
                com.orqen.harness.model.parseCustomProviderHeaders(profile.customHeaders).orEmpty(),
            )
            when (result) {
                is ConnectionValidation.Success -> _state.update {
                    it.copy(apiPingStatus = ApiPingStatus.OK, apiPingMessage = str(R.string.vm_ping_success))
                }
                is ConnectionValidation.Failure -> _state.update {
                    it.copy(apiPingStatus = ApiPingStatus.FAILED, apiPingMessage = result.message)
                }
            }
        }
    }

    /** Claude subscriptions have no HTTP endpoint to ping, so ask Claude Code itself for a one-word reply. */
    private fun testClaudeSubscription(profile: ProviderProfile) {
        if (_state.value.apiPingStatus == ApiPingStatus.PINGING) return
        _state.update { it.copy(apiPingStatus = ApiPingStatus.PINGING, apiPingMessage = str(R.string.vm_claude_hello)) }
        viewModelScope.launch {
            runCatching { claudeRuntime.hello(profile) }
                .onSuccess {
                    _state.update { it.copy(apiPingStatus = ApiPingStatus.OK, apiPingMessage = str(R.string.vm_claude_working)) }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            apiPingStatus = ApiPingStatus.FAILED,
                            apiPingMessage = error.message?.replace(Regex("\\s+"), " ")?.trim()?.take(240)
                                ?: str(R.string.vm_unknown_error),
                        )
                    }
                }
        }
    }

    /** Sends a tiny hello to the agy CLI to prove it actually answers. Silent timeout inside. */
    fun testAntigravityConnection() {
        if (_state.value.agentKind != AgentKind.ANTIGRAVITY || _state.value.agentUpdating == AgentKind.ANTIGRAVITY) return
        if (_state.value.apiPingStatus == ApiPingStatus.PINGING) return
        if (_state.value.antigravityAuth.status != AntigravityAuthStatus.SIGNED_IN) {
            _state.update {
                it.copy(
                    apiPingStatus = ApiPingStatus.FAILED,
                    apiPingMessage = str(R.string.vm_antigravity_needs_signin),
                )
            }
            return
        }
        _state.update { it.copy(apiPingStatus = ApiPingStatus.PINGING, apiPingMessage = str(R.string.vm_antigravity_hello)) }
        viewModelScope.launch {
            val result = runCatching { antigravityRuntime.hello() }
            result.onSuccess {
                _state.update {
                    it.copy(
                        apiPingStatus = ApiPingStatus.OK,
                        apiPingMessage = str(R.string.vm_antigravity_working),
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(apiPingStatus = ApiPingStatus.FAILED, apiPingMessage = helloFailureMessage(error.message.orEmpty()))
                }
            }
        }
    }

    private fun helloFailureMessage(raw: String): String {
        val value = raw.replace(Regex("\\s+"), " ").trim()
        return when {
            value.contains("not installed", true) -> str(R.string.vm_antigravity_cli_missing)
            value.contains("sign-in", true) || value.contains("not signed in", true) ||
                value.contains("authentication", true) -> str(R.string.vm_antigravity_reconnect)
            value.contains("did not answer", true) -> str(R.string.vm_antigravity_no_answer)
            value.isBlank() -> str(R.string.vm_antigravity_no_answer)
            else -> value.take(200)
        }
    }

    fun openProject(project: Project) {
        workspaceGitRefresh++
        _state.update { it.copy(workspaceGitStatus = emptyMap(), workspaceGitDiff = null) }
        val current = _state.value
        if (current.activeProject?.id == project.id) {
            _state.update {
                it.copy(
                    workspaceVisible = true,
                    readOnlyProject = null,
                    readOnlyProjectChats = emptyList(),
                    readOnlyChatId = null,
                    readOnlyMessages = emptyList(),
                )
            }
            return
        }
        if (current.isRunning || current.projectTerminalRunning || current.androidBuildRunning) {
            val chats = preferences.loadProjectChats(project.id).ifEmpty {
                listOf(ProjectChat(title = str(R.string.vm_main_chat)))
            }
            val chat = chats.first()
            _state.update {
                it.copy(
                    readOnlyProject = project,
                    readOnlyProjectChats = chats,
                    readOnlyChatId = chat.id,
                    readOnlyMessages = preferences.loadMessages(project.id, chat.id),
                )
            }
            return
        }
        configureBridgeRoots(project.id, project.rootPath)
        val terminal = loadProjectTerminal(project)
        val suggestedRoot = if (project.rootPath.isBlank()) detectNestedProjectRoot(project) else null
        val chats = preferences.loadProjectChats(project.id).ifEmpty {
            listOf(ProjectChat(title = str(R.string.vm_main_chat))).also { preferences.saveProjectChats(project.id, it) }
        }
        val activeChat = chats.first()
        val saved = preferences.loadMessages(project.id, activeChat.id)
        val msgs = saved.ifEmpty { listOf(ChatMessage(fromUser = false, text = "Hi! Tell me what you want to build or change.")) }
        val androidBuild = loadAndroidBuildRecord(project.id)
        val cloudRepository = cloudStore.loadRepository(project.id)
        val cloudRecord = cloudStore.loadRecord(project.id)?.let { recoverInterruptedCloudBuild(it) }
        val cloudMessage = cloudRecord?.let {
            localizedCloudMessage(it.message, it.messageKey, it.messageArgs)
        }
        _state.update {
            // The previous conversation's run state must not survive into this project: the live
            // answer is shared by every project, and a leftover partial answer used to show up
            // as a message of the project that was just opened.
            clearedRunState(it).copy(
                activeProject = project,
                workspaceVisible = true,
                readOnlyProject = null,
                readOnlyProjectChats = emptyList(),
                readOnlyChatId = null,
                readOnlyMessages = emptyList(),
                projectChats = chats,
                activeChatId = activeChat.id,
                chatDraft = preferences.loadChatDraft(project.id, activeChat.id),
                pendingCloudCompletion = cloudStore.loadPendingCompletion(project.id, activeChat.id),
                messages = msgs,
                liveProcess = emptyList(),
                liveThinking = false,
                taskStartedAtMillis = null,
                taskFinishedAtMillis = null,
                changes = emptyList(),
                workspaceFiles = emptyList(),
                androidProjectDetected = false,
                filesLoading = true,
                projectTerminalLines = terminal.lines,
                projectTerminalLiveOutput = "",
                projectTerminalRunning = false,
                projectTerminalCwd = terminal.cwd,
                projectTerminalCommand = null,
                projectTerminalDraft = null,
                pendingTerminalCommand = null,
                suggestedProjectRoot = suggestedRoot,
                previewReady = false,
                previewUrl = null,
                pendingAttachments = emptyList(),
                androidBuildRunning = false,
                androidBuildPhase = androidBuild.phase,
                androidBuildAction = androidBuild.action,
                androidBuildStage = androidBuild.stage,
                androidBuildIssues = androidBuild.issues,
                androidBuildMessage = androidBuild.message,
                androidBuildLog = androidBuild.log,
                androidBuildStartedAtMillis = androidBuild.startedAtMillis,
                androidBuildFinishedAtMillis = androidBuild.finishedAtMillis,
                androidBuildApkPath = androidBuild.apkPath,
                androidBuildApkSizeBytes = androidBuild.apkSizeBytes,
                androidBuildRecentDurationsMillis = androidBuild.recentDurationsMillis,
                cloudRepository = cloudRepository,
                cloudBuild = cloudRecord,
                cloudBuildStatus = cloudRecord?.status ?: CloudBuildStatus.IDLE,
                cloudBuildMessage = cloudMessage,
                cloudBuildLogTail = cloudRecord?.logTail.orEmpty(),
                cloudBuildRunning = false,
            )
        }
        // Each chat keeps its own swarm team, loaded before the composer renders.
        loadSwarmForChat(activeChat.id)
        refreshSwarmChoices()
        // Context limits, permission mode and resume prompt are per chat as well.
        refreshAgentSettings()
        refreshProjectFiles()
        // Opening a project re-checks which GitHub repository it belongs to, so the
        // user always sees the real remote before pushing or building.
        refreshCloudRepository()
        syncLatestCloudBuild()
        // A held summary that was waiting for a build when the app was closed must be picked up
        // here, otherwise the chat looks frozen until the project is reopened a few times.
        resumePendingCloudCompletion()
        viewModelScope.launch {
            val pending = activeRuntime().loadPendingChanges(project.id)
            if (_state.value.activeProject?.id == project.id) _state.update { it.copy(changes = pending) }
        }
        restoreAgentRun(project)
    }

    /**
     * On-disk record of the run in flight.
     *
     * It exists for the case the process itself died (the system reclaimed it, the user forced
     * a stop, the phone rebooted): memory is gone, so the marker is what lets the next start
     * notice the run was interrupted and pick it up again.
     */
    private fun agentRunMarkerFile(projectId: String): File =
        File(File(getApplication<Application>().filesDir, "agent-runs"), "$projectId.json")

    /** Per-task checkpoint storage, keyed by task id so a chat can hold several tasks safely. */
    private val taskCheckpoints: TaskCheckpointStore by lazy {
        TaskCheckpointStore(
            FileCheckpointStorage(File(getApplication<Application>().filesDir, "task-checkpoints")),
        )
    }

    /**
     * The task currently owned by this view model.
     *
     * Held in memory so the frequent updates (partial answer, phase) do not have to re-read the
     * store, and so a stale event from an older task can be recognised and ignored.
     */
    @Volatile
    private var currentTaskId: String? = null

    /**
     * True when Android refused the foreground service for the run in flight.
     *
     * The task still executes while the app is in front, but it will not survive the user leaving
     * it. Remembered so the final report can say so instead of silently losing the work.
     */
    @Volatile
    private var backgroundRunRefused: Boolean = false

    private fun newTaskId(): String = UUID.randomUUID().toString().also { currentTaskId = it }

    /**
     * Drops every piece of per-conversation run state held in memory.
     *
     * This view model outlives the project and the chat it is showing, but the live answer, the
     * work rows and the session id are single fields shared by every conversation. A run that
     * was stopped, failed or recovered left its text behind in them, and the next project the
     * user opened rendered that text as its own: a brand-new project appeared to contain an old
     * conversation. Any place that swaps the conversation — opening, creating or closing a
     * project, switching or deleting a chat, starting or stopping a task — clears them here.
     *
     * A run that is still alive is not harmed by this: the host keeps its own copy of the answer
     * and of the project it belongs to, so [restoreAgentRun] puts it back when its project is
     * opened again.
     */
    private fun clearedRunState(current: AppUiState): AppUiState {
        // Batching is part of the conversation too: text held by the coalescer would otherwise be
        // flushed into the next answer with the session id of the run that produced it.
        streamFlushJob?.cancel()
        streamFlushJob = null
        streamCoalescer.reset()
        streamingSessionId = null
        return ConversationRunState.cleared(current)
    }

    /** Writes the checkpoint for the task the run currently owns. */
    private fun saveTaskCheckpoint(checkpoint: TaskCheckpoint) {
        currentTaskId = checkpoint.taskId
        runCatching { taskCheckpoints.save(checkpoint) }
    }

    /**
     * Updates the checkpoint of the task in flight.
     *
     * [taskId] guards against a late event from an older session rewriting the state of the task
     * that replaced it: a mismatch is dropped instead of applied.
     */
    private fun updateTaskCheckpoint(
        taskId: String? = currentTaskId,
        transform: (TaskCheckpoint) -> TaskCheckpoint,
    ) {
        val id = taskId ?: return
        if (currentTaskId != id) return
        val existing = runCatching { taskCheckpoints.load(id) }.getOrNull() ?: return
        saveTaskCheckpoint(transform(existing).copy(lastCheckpointAtMillis = System.currentTimeMillis()))
    }

    private fun clearAgentRunMarker(projectId: String) {
        runCatching { agentRunMarkerFile(projectId).delete() }
        currentTaskId?.let { runCatching { taskCheckpoints.clear(it) } }
        currentTaskId = null
    }

    /**
     * Marks the task in flight as finished and stops tracking it, keeping the record on disk.
     *
     * The checkpoint is left in a terminal phase rather than deleted so the store can answer
     * "this task is over" — a deleted checkpoint and an unknown one are indistinguishable, and
     * only the phase tells recovery that a cancelled task must never come back.
     */
    private fun closeTaskCheckpoint(projectId: String, phase: TaskPhase) {
        updateTaskCheckpoint { it.copy(phase = phase) }
        runCatching { agentRunMarkerFile(projectId).delete() }
        currentTaskId = null
    }

    /**
     * Re-runs a task whose process died underneath it, as many times as the saved budget
     * allows, so a crash cannot loop but a task still finishes.
     *
     * The original prompt is replayed against the transcript that is already on disk *through
     * [resumeExistingTask]*, so the agent continues the same conversation and the same task
     * instead of starting a new one: no duplicate user message, no reset retry budget and no
     * second task id.
     */
    private fun resumeInterruptedRun(project: Project) {
        val legacy = runCatching { JSONObject(agentRunMarkerFile(project.id).readText()) }.getOrNull()
        val chatId = legacy?.optString("chatId")?.takeIf(String::isNotEmpty) ?: _state.value.activeChatId
        val checkpoint = taskCheckpoints.activeForProject(project.id)
            ?: taskCheckpoints.activeForChat(project.id, chatId)
        // The legacy marker only carried an attempt counter; the checkpoint carries the task.
        val maxAttempts = agentSettings.runRecoveryMaxAttempts.coerceIn(0, 20)
        val decision = TaskResumePlanner.decide(
            ResumeInput(
                checkpoint = checkpoint,
                runtimeLive = AgentRunHost.isRunning || AgentRunHost.isResuming,
                runtimeFinished = AgentRunHost.peekOutcome(project.id) != null,
                providerSupportsNativeResume = activeRuntime().supportsNativeSessionResume,
                maxAttempts = maxAttempts,
            ),
        )
        when (decision.action) {
            ResumeAction.NONE, ResumeAction.CANCELLED -> {
                if (legacy != null) clearAgentRunMarker(project.id)
            }
            ResumeAction.BLOCKED -> {
                clearAgentRunMarker(project.id)
                _state.update {
                    clearedRunState(it).copy(
                        isRunning = false,
                        liveThinking = false,
                        toastMessage = str(R.string.run_recovery_gave_up, decision.reason),
                    )
                }
            }
            ResumeAction.REATTACH_LIVE, ResumeAction.LOAD_SAVED_RESULT -> {
                // [restoreAgentRun] already handled both of these before delegating here. Getting
                // this far means the live run or the saved outcome belongs to another project, so
                // there is nothing to resume — and re-entering restore would recurse forever.
                return
            }
            ResumeAction.CONTINUE_CI_TRACKING, ResumeAction.CONTINUE_APK_DOWNLOAD, ResumeAction.FINALIZE -> {
                // The commit is already pushed. Asking the model to work again here is what made
                // the app rewrite and re-commit finished work, so the pipeline is picked up from
                // the saved run id instead of from a new runtime session.
                val target = checkpoint ?: return
                _state.update { it.copy(toastMessage = str(R.string.vm_task_continues_background)) }
                saveTaskCheckpoint(
                    target.copy(
                        attempts = target.attempts + 1,
                        lastCheckpointAtMillis = System.currentTimeMillis(),
                    ),
                )
                syncLatestCloudBuild()
                resumePendingCloudCompletion()
            }
            ResumeAction.RESUME_NATIVE_SESSION, ResumeAction.NEW_ATTEMPT_SAME_TASK -> {
                val target = checkpoint ?: return
                _state.update { it.copy(toastMessage = str(R.string.vm_task_continues_background)) }
                resumeExistingTask(project, target)
            }
        }
    }

    /**
     * Re-attaches to a run that outlived the previous screen.
     *
     * Two cases matter: the run is still streaming (restore the partial answer so it keeps
     * growing instead of vanishing), or it finished while the app was in the background (commit
     * the answer the host kept for us).
     */
    private fun restoreAgentRun(project: Project) {
        val live = AgentRunHost.currentRun()?.takeIf { it.projectId == project.id && it.running }
        if (live != null) {
            _state.update { current ->
                current.copy(
                    isRunning = true,
                    liveAnswer = live.text,
                    liveAnswerId = current.liveAnswerId.ifEmpty { UUID.randomUUID().toString() },
                    liveThinking = live.text.isEmpty(),
                    taskStartedAtMillis = current.taskStartedAtMillis ?: System.currentTimeMillis(),
                )
            }
            return
        }
        val outcome = AgentRunHost.takeOutcome(project.id)
        if (outcome == null) {
            resumeInterruptedRun(project)
            return
        }
        val chatId = outcome.chatId ?: _state.value.activeChatId ?: return
        if (chatId != _state.value.activeChatId) {
            // The run belongs to another chat of this project: keep its answer with that chat.
            val existing = preferences.loadMessages(project.id, chatId)
            preferences.saveMessages(
                project.id,
                chatId,
                existing + ChatMessage(fromUser = false, text = outcome.text),
            )
            return
        }
        _state.update { current ->
            clearedRunState(current).copy(
                messages = current.messages + ChatMessage(fromUser = false, text = outcome.text),
                isRunning = false,
                liveThinking = false,
            )
        }
        persistMessages()
    }

    fun closeProject() {
        workspaceGitRefresh++
        _state.update { it.copy(workspaceGitStatus = emptyMap(), workspaceGitDiff = null) }
        val active = _state.value.activeProject
        persistMessages()
        if (_state.value.isRunning || _state.value.projectTerminalRunning || _state.value.androidBuildRunning) {
            _state.update {
                it.copy(
                    workspaceVisible = false,
                    toastMessage = when {
                        it.isRunning -> str(R.string.vm_task_continues_background)
                        it.androidBuildRunning -> str(R.string.an_build_continues_background)
                        projectTerminalStopRequested -> null
                        else -> str(R.string.vm_terminal_continues_background)
                    },
                )
            }
            return
        }

        if (active != null) {
            val chats = preferences.loadProjectChats(active.id)
            val userMessages = chats.sumOf { preferences.loadMessages(active.id, it.id).count { m -> m.fromUser } }
            val workspaceDir = File(getApplication<Application>().filesDir, "workspaces/${active.id}")
            val userFiles = if (workspaceDir.isDirectory) {
                workspaceDir.walkTopDown().filter { file ->
                    file.isFile && !file.name.startsWith(".claude") && file.name != ".pocket-dev-stacks.json"
                }.count()
            } else 0

            if (userMessages == 0 && userFiles == 0 && !_state.value.isRunning && !_state.value.projectTerminalRunning) {
                // Unused empty project; delete immediately so it does not clutter the project list.
                _state.update { current -> current.copy(projects = current.projects.filterNot { it.id == active.id }) }
                preferences.saveProjects(_state.value.projects)
                viewModelScope.launch(Dispatchers.IO) {
                    workspaceDir.deleteRecursively()
                    terminalHistoryFile(active.id).delete()
                    preferences.deleteProjectChats(active.id)
                }
            }
        }

        _state.update {
            clearedRunState(it).copy(
                activeProject = null,
                workspaceVisible = false,
                projectChats = emptyList(),
                activeChatId = null,
                changes = emptyList(),
                workspaceFiles = emptyList(),
                androidProjectDetected = false,
                filesLoading = false,
                isRunning = false,
                activeSessionId = null,
                pendingApproval = null,
                projectTerminalLines = emptyList(),
                projectTerminalLiveOutput = "",
                projectTerminalRunning = false,
                projectTerminalCwd = "/workspace",
                projectTerminalCommand = null,
                projectTerminalDraft = null,
                pendingTerminalCommand = null,
                suggestedProjectRoot = null,
                previewReady = false,
                previewUrl = null,
                pendingAttachments = emptyList(),
                cloudRepositoryChecking = false,
                cloudPushRunning = false,
                cloudPushMessage = null,
            )
        }
    }

    fun closeReadOnlyProject() {
        _state.update {
            it.copy(
                readOnlyProject = null,
                readOnlyProjectChats = emptyList(),
                readOnlyChatId = null,
                readOnlyMessages = emptyList(),
            )
        }
    }

    fun switchReadOnlyChat(chatId: String) {
        val project = _state.value.readOnlyProject ?: return
        if (_state.value.readOnlyProjectChats.none { it.id == chatId }) return
        _state.update {
            it.copy(
                readOnlyChatId = chatId,
                readOnlyMessages = preferences.loadMessages(project.id, chatId),
            )
        }
    }

    fun activateReadOnlyProject() {
        if (_state.value.isRunning || _state.value.projectTerminalRunning || _state.value.androidBuildRunning) return
        val project = _state.value.readOnlyProject ?: return
        closeReadOnlyProject()
        openProject(project)
    }

    fun consumeToast() = _state.update { it.copy(toastMessage = null) }

    fun createProject(name: String) {
        if (name.isBlank()) return
        if (_state.value.isRunning || _state.value.projectTerminalRunning || _state.value.androidBuildRunning) {
            _state.update { it.copy(toastMessage = str(R.string.vm_stop_before_new_project)) }
            return
        }
        val baseSlug = projectSlug(name)
        val usedSlugs = _state.value.projects.mapTo(mutableSetOf()) { it.slug }
        val slug = generateSequence(1) { it + 1 }
            .map { number -> if (number == 1) baseSlug else "$baseSlug-$number" }
            .first { it !in usedSlugs }
        val project = Project(
            name = name.trim(),
            description = str(R.string.vm_starter_web_project),
            language = "TypeScript",
            slug = slug,
        )
        configureBridgeRoots(project.id, project.rootPath)
        val guestRoot = projectGuestRoot(project)
        _state.update {
            clearedRunState(it).copy(
                projects = listOf(project) + it.projects,
                activeProject = project,
                workspaceVisible = true,
                messages = listOf(ChatMessage(fromUser = false, text = "Hi! Tell me what you want to build or change.")),
                liveProcess = emptyList(),
                liveThinking = false,
                taskStartedAtMillis = null,
                taskFinishedAtMillis = null,
                changes = emptyList(),
                workspaceFiles = emptyList(),
                androidProjectDetected = false,
                filesLoading = true,
                projectTerminalLines = emptyList(),
                projectTerminalLiveOutput = "",
                projectTerminalRunning = false,
                projectTerminalCwd = guestRoot,
                projectTerminalCommand = null,
                projectTerminalDraft = null,
                pendingTerminalCommand = null,
                suggestedProjectRoot = null,
                previewReady = false,
                previewUrl = null,
            )
        }
        preferences.saveProjects(_state.value.projects)
        File(getApplication<Application>().filesDir, "workspaces/${project.id}").mkdirs()
        val firstChat = ProjectChat(title = str(R.string.vm_new_chat))
        preferences.saveProjectChats(project.id, listOf(firstChat))
        _state.update { it.copy(projectChats = listOf(firstChat), activeChatId = firstChat.id) }
        refreshProjectFiles()
        promptForRepositoryIfNeeded(project)
    }

    fun createAndroidProject(name: String, template: AndroidTemplate) {
        if (name.isBlank()) return
        if (_state.value.isRunning || _state.value.projectTerminalRunning || _state.value.androidBuildRunning) {
            _state.update { it.copy(toastMessage = str(R.string.an_stop_before_new_project)) }
            return
        }
        val cleanName = name.replace(Regex("\\s+"), " ").trim().take(60)
        val baseSlug = projectSlug(cleanName)
        val usedSlugs = _state.value.projects.mapTo(mutableSetOf()) { it.slug }
        val slug = generateSequence(1) { it + 1 }
            .map { number -> if (number == 1) baseSlug else "$baseSlug-$number" }
            .first { it !in usedSlugs }
        val project = Project(
            name = cleanName,
            description = if (template == AndroidTemplate.COMPOSE) "Android · Jetpack Compose" else "Android · Kotlin + XML",
            language = "Kotlin",
            slug = slug,
            type = ProjectType.ANDROID,
            androidTemplate = template,
        )
        val workspace = File(getApplication<Application>().filesDir, "workspaces/${project.id}")
        runCatching { AndroidProjectTemplateGenerator.generate(workspace, cleanName, template) }
            .onFailure { error ->
                _state.update { it.copy(toastMessage = str(R.string.an_could_not_create_android_project)) }
                return
            }
        val firstChat = ProjectChat(title = str(R.string.vm_new_chat))
        preferences.saveProjectChats(project.id, listOf(firstChat))
        _state.update { it.copy(projects = listOf(project) + it.projects) }
        preferences.saveProjects(_state.value.projects)
        openProject(project)
        if (!installer.isStackInstalled(DevStack.ANDROID)) {
            _state.update { it.copy(toastMessage = str(R.string.an_android_project_created_install_tools)) }
        }
        promptForRepositoryIfNeeded(project)
    }

    fun createQuickProject() {
        if (_state.value.isRunning || _state.value.projectTerminalRunning || _state.value.androidBuildRunning) {
            _state.update { it.copy(toastMessage = str(R.string.vm_stop_before_new_project)) }
            return
        }
        val identity = generateQuickChatIdentity(_state.value.projects.mapTo(mutableSetOf()) { it.slug })
        val project = Project(
            name = identity.displayName,
            description = "Quick project workspace",
            language = str(R.string.vm_language_general),
            slug = identity.slug,
            kind = ProjectKind.QUICK_PROJECT,
        )
        val firstChat = ProjectChat(title = str(R.string.vm_new_chat))
        File(getApplication<Application>().filesDir, "workspaces/${project.id}").mkdirs()
        preferences.saveProjectChats(project.id, listOf(firstChat))
        _state.update { it.copy(projects = listOf(project) + it.projects) }
        preferences.saveProjects(_state.value.projects)
        openProject(project)
        promptForRepositoryIfNeeded(project)
    }

    fun importZipProject(uri: Uri) {
        if (_state.value.projectImporting || _state.value.isRunning || _state.value.projectTerminalRunning || _state.value.androidBuildRunning) return
        _state.update { it.copy(projectImporting = true, projectImportMessage = str(R.string.vm_reading_archive)) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { extractImportedProject(uri) } }
            result.onSuccess { imported ->
                val project = imported.project
                val firstChat = ProjectChat(title = str(R.string.vm_new_chat))
                preferences.saveProjectChats(project.id, listOf(firstChat))
                _state.update { current ->
                    current.copy(
                        projects = listOf(project) + current.projects,
                        projectImporting = false,
                        projectImportMessage = null,
                        toastMessage = str(R.string.vm_project_imported, project.name),
                    )
                }
                preferences.saveProjects(_state.value.projects)
                openProject(project)
                _state.update { it.copy(pendingAttachments = listOf(imported.sourceAttachment)) }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        projectImporting = false,
                        projectImportMessage = null,
                        toastMessage = str(R.string.vm_import_failed, error.message?.take(180) ?: str(R.string.vm_invalid_zip)),
                    )
                }
            }
        }
    }

    private fun extractImportedProject(uri: Uri): ImportedZipProject {
        val app = getApplication<Application>()
        val resolver = app.contentResolver
        var archiveName = "Imported project.zip"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { index ->
                    archiveName = cursor.getString(index) ?: archiveName
                }
            }
        }
        val identity = generateQuickChatIdentity(_state.value.projects.mapTo(mutableSetOf()) { it.slug })
        val projectId = UUID.randomUUID().toString()
        val destination = File(app.filesDir, "workspaces/$projectId")
        destination.mkdirs()
        val destinationPath = destination.canonicalFile.toPath()
        val availableLimit = (destination.usableSpace * 8L / 10L).coerceAtMost(MAX_IMPORTED_PROJECT_BYTES)
        var extractedBytes = 0L
        var entries = 0
        try {
            val source = resolver.openInputStream(uri) ?: error(str(R.string.vm_zip_open_failed))
            source.buffered().use { input ->
                ZipInputStream(input).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        entries++
                        require(entries <= MAX_IMPORTED_ZIP_ENTRIES) { str(R.string.vm_zip_too_many_files) }
                        val entryName = entry.name.replace('\\', '/').trimStart('/')
                        require(entryName.isNotBlank() && '\u0000' !in entryName) { str(R.string.vm_zip_invalid_path) }
                        if (entryName.startsWith("__MACOSX/") || entryName.endsWith("/.DS_Store") || entryName == ".DS_Store") {
                            zip.closeEntry()
                            continue
                        }
                        val target = File(destination, entryName).canonicalFile
                        require(target.toPath().startsWith(destinationPath)) { str(R.string.vm_zip_unsafe_path) }
                        if (entry.isDirectory) {
                            target.mkdirs()
                        } else {
                            target.parentFile?.mkdirs()
                            target.outputStream().buffered().use { output ->
                                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                while (true) {
                                    val count = zip.read(buffer)
                                    if (count < 0) break
                                    extractedBytes += count
                                    require(extractedBytes <= availableLimit) { str(R.string.vm_zip_too_large) }
                                    output.write(buffer, 0, count)
                                }
                            }
                            if (entry.time > 0) target.setLastModified(entry.time)
                        }
                        zip.closeEntry()
                    }
                }
            }
            require(entries > 0 && destination.walkTopDown().any { it.isFile }) { str(R.string.vm_zip_no_files) }
            val preliminary = Project(
                id = projectId,
                name = identity.displayName,
                description = "Imported project workspace",
                language = str(R.string.vm_language_general),
                slug = identity.slug,
                kind = ProjectKind.QUICK_PROJECT,
            )
            val nestedRoot = detectNestedProjectRoot(preliminary)
            val projectRoot = nestedRoot?.let { File(destination, it) } ?: destination
            val metadata = detectImportedProjectMetadata(projectRoot)
            val safeArchiveName = sanitizeAttachmentName(archiveName).let { name ->
                if (name.endsWith(".zip", ignoreCase = true)) name else "$name.zip"
            }
            val archiveFolder = File(projectRoot, ".orqen/imports").apply { mkdirs() }
            val archivedSource = File(archiveFolder, safeArchiveName)
            var sourceBytes = 0L
            resolver.openInputStream(uri)?.buffered()?.use { input ->
                archivedSource.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        sourceBytes += count
                        require(extractedBytes + sourceBytes <= availableLimit) { str(R.string.vm_import_too_large) }
                        output.write(buffer, 0, count)
                    }
                }
            } ?: error(str(R.string.vm_zip_preserve_failed))
            val project = preliminary.copy(
                description = metadata.first,
                language = metadata.second,
                rootPath = nestedRoot.orEmpty(),
            )
            return ImportedZipProject(
                project = project,
                sourceAttachment = ChatAttachment(
                    displayName = archiveName.take(120),
                    relativePath = archivedSource.relativeTo(projectRoot).invariantSeparatorsPath,
                    mimeType = "application/zip",
                    sizeBytes = sourceBytes,
                ),
            )
        } catch (error: Throwable) {
            destination.deleteRecursively()
            throw error
        }
    }

    private fun detectImportedProjectMetadata(root: File): Pair<String, String> {
        val names = root.walkTopDown().maxDepth(3).filter(File::isFile).map { it.name.lowercase() }.toSet()
        return when {
            names.any { it == "settings.gradle.kts" || it == "build.gradle.kts" } -> "Imported Gradle project" to "Kotlin"
            names.any { it == "settings.gradle" || it == "build.gradle" } -> "Imported Gradle project" to "Java"
            "package.json" in names && names.any { it == "tsconfig.json" || it.endsWith(".ts") || it.endsWith(".tsx") } -> "Imported web project" to "TypeScript"
            "package.json" in names -> "Imported web project" to "JavaScript"
            names.any { it == "pyproject.toml" || it == "requirements.txt" || it.endsWith(".py") } -> "Imported Python project" to "Python"
            names.any { it == "cargo.toml" || it.endsWith(".rs") } -> "Imported Rust project" to "Rust"
            names.any { it == "go.mod" || it.endsWith(".go") } -> "Imported Go project" to "Go"
            else -> "Imported ZIP project" to str(R.string.vm_language_general)
        }
    }

    fun clonePublicGitRepository(url: String) {
        cloneGitRepository(url = url, repositoryName = null, branch = null, useGitHubCli = false)
    }

    fun cloneGitHubRepository(repository: GitHubRepository) {
        if (_state.value.githubAuthStatus != GitHubAuthStatus.CONNECTED) {
            _state.update { it.copy(githubAuthStatus = GitHubAuthStatus.DISCONNECTED, githubMessage = str(R.string.vm_github_connect_again)) }
            return
        }
        cloneGitRepository(repository.cloneUrl, repository.fullName, repository.defaultBranch, useGitHubCli = true)
    }

    private fun cloneGitRepository(url: String, repositoryName: String?, branch: String?, useGitHubCli: Boolean) {
        if (_state.value.gitCloneRunning || _state.value.projectImporting || _state.value.isRunning || _state.value.projectTerminalRunning || _state.value.androidBuildRunning) return
        val normalized = runCatching { validateGitUrl(url) }.getOrElse { error ->
            _state.update { it.copy(toastMessage = error.message ?: str(R.string.vm_invalid_git_url)) }
            return
        }
        _state.update { it.copy(gitCloneRunning = true, gitCloneMessage = str(R.string.vm_connecting_git)) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val identity = generateQuickChatIdentity(_state.value.projects.mapTo(mutableSetOf()) { it.slug })
                    val projectId = UUID.randomUUID().toString()
                    val workspace = File(getApplication<Application>().filesDir, "workspaces/$projectId").apply { mkdirs() }
                    // One git operation per workspace. The lock is bounded, so a stuck holder is
                    // reported instead of freezing the UI on a second clone of the same tree.
                    GitSyncLocks.global.withLock(workspace) {
                        val output = File(getApplication<Application>().cacheDir, "git-clone-${System.nanoTime()}.log")
                        try {
                            val label = repositoryName ?: normalized.substringAfterLast('/').removeSuffix(".git")
                            _state.update { it.copy(gitCloneMessage = str(R.string.vm_cloning_named, label)) }
                            cloneInto(workspace, normalized, repositoryName, branch, useGitHubCli, identity.slug, output)
                            val metadata = detectImportedProjectMetadata(workspace)
                            Project(
                                id = projectId,
                                name = identity.displayName,
                                description = repositoryName?.let { "GitHub · $it" } ?: "Imported Git repository",
                                language = metadata.second,
                                slug = identity.slug,
                                kind = ProjectKind.QUICK_PROJECT,
                            )
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            workspace.deleteRecursively()
                            throw cancelled
                        } catch (error: Throwable) {
                            workspace.deleteRecursively()
                            throw error
                        } finally {
                            output.delete()
                        }
                    }
                }
            }
            result.onSuccess { project ->
                val chat = ProjectChat(title = str(R.string.vm_new_chat))
                preferences.saveProjectChats(project.id, listOf(chat))
                _state.update { current -> current.copy(projects = listOf(project) + current.projects) }
                preferences.saveProjects(_state.value.projects)
                openProject(project)
                _state.update { it.copy(gitCloneRunning = false, gitCloneMessage = null, toastMessage = str(R.string.vm_repository_cloned)) }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        gitCloneRunning = false,
                        gitCloneMessage = null,
                        toastMessage = str(R.string.vm_clone_failed, error.message?.lineSequence()?.lastOrNull()?.take(180) ?: str(R.string.vm_unknown_error)),
                    )
                }
            }
        }
    }

    /**
     * Clones [url] into [workspace] using a shallow, single-branch, blob-filtered fetch.
     *
     * Three separate problems are fixed here, all of which showed up as "the AI hangs on Git":
     *
     *  - the clone used to be a full-history copy of a repository that had committed ~100 MB of
     *    generated APKs, so the first fetch downloaded every one of those versions;
     *  - `process.waitFor()` had no ceiling, so a stalled HTTPS read blocked the coroutine for
     *    ever and no failure was ever reported;
     *  - every non-zero exit became the same opaque message, hiding auth vs network vs missing
     *    branch.
     *
     * The wait below polls with a deadline and calls `ensureActive()` on every tick, so Cancel
     * really cancels and the process is always killed before this function returns.
     */
    private suspend fun cloneInto(
        workspace: File,
        url: String,
        repositoryName: String?,
        branch: String?,
        useGitHubCli: Boolean,
        guestSlug: String,
        output: File,
    ) {
        val environment = mutableMapOf(
            "GIT_TERMINAL_PROMPT" to "0",
            "GIT_LFS_SKIP_SMUDGE" to "1",
            "GH_PROMPT_DISABLED" to "1",
            "GH_NO_UPDATE_NOTIFIER" to "1",
        )
        val installed = installer.installedRuntime()
        var plan = GitClonePlan(url = url, branch = branch)
        var lastFailure: com.orqen.harness.runtime.GitFailure? = null

        // A remote that does not support partial clone or shallow history answers with an
        // explicit error; retry once with fewer advanced options instead of failing the import.
        for (attempt in 0..1) {
            val command = if (useGitHubCli && repositoryName != null) {
                buildList {
                    addAll(
                        listOf(
                            RuntimeInstaller.GITHUB_CLI_GUEST_PATH,
                            "repo", "clone", repositoryName, ".",
                            "--", "--progress", "--single-branch", "--no-tags",
                        ),
                    )
                    plan.depth?.let { addAll(listOf("--depth", it.toString())) }
                    if (plan.partial) add("--filter=blob:none")
                    plan.branch?.takeIf(String::isNotBlank)?.let { addAll(listOf("--branch", it)) }
                }
            } else {
                listOf("/usr/bin/git", "--literal-pathspecs") + plan.arguments()
            }

            val process = installer.process(
                installed.proot,
                installed.rootfs,
                workspace,
                environment,
                command,
                guestWorkspacePath = "/workspace/$guestSlug",
                outputFile = output,
            )
            runCatching { process.outputStream.close() }

            val exit = awaitClone(process, output)
            if (exit == 0) return

            val details = output.readTailText(MAX_PROCESS_OUTPUT_BYTES).trim()
            val failure = GitFailureClassifier.classify(exit, details, timedOut = exit == CLONE_TIMEOUT_EXIT)
            lastFailure = failure
            val unsupported = attempt == 0 &&
                ("filter" in failure.detail.lowercase() || "shallow" in failure.detail.lowercase() ||
                    "depth" in failure.detail.lowercase() || "partial" in failure.detail.lowercase())
            if (!unsupported) break
            // The degraded attempt starts from a clean directory: git refuses to clone into one
            // that already has a half-written `.git`.
            workspace.listFiles()?.forEach { child -> child.deleteRecursively() }
            plan = plan.degraded(failure.detail)
        }

        throw IllegalStateException(
            lastFailure?.message ?: str(R.string.vm_git_clone_failed_exit, CLONE_TIMEOUT_EXIT),
        )
    }

    /**
     * Waits for the clone with a hard ceiling, reporting git's own progress while it runs.
     *
     * Returns the exit code, or [CLONE_TIMEOUT_EXIT] when the process had to be killed.
     */
    private suspend fun awaitClone(process: Process, output: File): Int {
        val deadline = System.nanoTime() + GitOperation.CLONE.ceilingMillis * 1_000_000L
        try {
            while (true) {
                // Short slice so cancellation and progress are observed promptly.
                awaitExitBounded(process, 1_000L)?.let { return it }
                currentCoroutineContext().ensureActive()
                GitProgressParser.latest(output.readTailText(64 * 1024))?.let { progress ->
                    _state.update {
                        it.copy(gitCloneMessage = str(R.string.vm_git_clone_progress, progress.phase, progress.percent))
                    }
                }
                if (System.nanoTime() >= deadline) return CLONE_TIMEOUT_EXIT
            }
        } finally {
            if (process.isAlive) {
                runCatching { process.destroyForcibly() }
                awaitExitBounded(process, TEARDOWN_TIMEOUT_MILLIS)
            }
        }
    }

    private fun validateGitUrl(value: String): String {
        val clean = value.trim()
        val uri = URI(clean)
        require(uri.scheme.equals("https", ignoreCase = true)) { str(R.string.vm_git_https_only) }
        require(uri.userInfo == null && uri.fragment == null && uri.host?.isNotBlank() == true) { str(R.string.vm_git_no_credentials) }
        require(uri.host != "localhost" && uri.host != "127.0.0.1" && uri.host != "::1") { str(R.string.vm_git_local_unsupported) }
        require(uri.path.count { it == '/' } >= 2) { str(R.string.vm_git_url_not_repo) }
        return uri.toASCIIString()
    }

    fun startGitHubLogin() {
        if (_state.value.githubAuthStatus == GitHubAuthStatus.STARTING || _state.value.githubAuthStatus == GitHubAuthStatus.AWAITING_USER) return
        _state.update { it.copy(githubAuthStatus = GitHubAuthStatus.STARTING, githubMessage = str(R.string.vm_github_preparing_signin)) }
        startGitHubForegroundOperation()
        githubAuthJob = viewModelScope.launch {
            try {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    installer.ensureGitHubCliInstalled { progress ->
                        _state.update { it.copy(githubMessage = progress.message) }
                    }
                    val runtime = installer.installedRuntime()
                    val outputFile = File(getApplication<Application>().cacheDir, "github-auth-${System.nanoTime()}.log")
                    val workspace = File(getApplication<Application>().filesDir, "workspaces/github-auth").apply { mkdirs() }
                    val process = installer.process(
                        runtime.proot,
                        runtime.rootfs,
                        workspace,
                        githubCliEnvironment(),
                        listOf(
                            RuntimeInstaller.GITHUB_CLI_GUEST_PATH,
                            "auth", "login",
                            "--hostname", "github.com",
                            "--git-protocol", "https",
                            "--web",
                            "--insecure-storage",
                        ),
                        guestWorkspacePath = "/workspace/github-auth",
                        outputFile = outputFile,
                    )
                    githubAuthProcess = process
                    var offset = 0L
                    val captured = StringBuilder()
                    var browserOpened = false
                    try {
                        while (process.isAlive || outputFile.length() > offset) {
                            if (outputFile.length() > offset) {
                                val count = (outputFile.length() - offset).coerceAtMost(16L * 1024).toInt()
                                val bytes = ByteArray(count)
                                RandomAccessFile(outputFile, "r").use { file -> file.seek(offset); file.readFully(bytes) }
                                offset += count
                                captured.append(bytes.toString(Charsets.UTF_8))
                                val clean = sanitizeTerminalOutput(captured.toString()).takeLast(20_000)
                                val code = GITHUB_DEVICE_CODE.find(clean)?.value
                                if (code != null && !browserOpened) {
                                    browserOpened = true
                                    _state.update {
                                        it.copy(
                                            githubAuthStatus = GitHubAuthStatus.AWAITING_USER,
                                            githubUserCode = code,
                                            githubVerificationUri = GITHUB_DEVICE_URL,
                                            githubMessage = str(R.string.vm_github_enter_code),
                                            toastMessage = str(R.string.vm_github_code_copied, code),
                                        )
                                    }
                                    // The browser covers the dialog, so put the code on the clipboard
                                    // and give the user a moment to see it before GitHub asks for it.
                                    copyToClipboard("GitHub code", code)
                                    delay(1_500)
                                    openExternalUrl(GITHUB_DEVICE_URL)
                                }
                            } else {
                                delay(100)
                            }
                        }
                        val exit = process.waitFor()
                        check(exit == 0) {
                            sanitizeTerminalOutput(captured.toString()).lineSequence().lastOrNull { it.isNotBlank() }
                                ?: str(R.string.vm_github_signin_failed_exit, exit)
                        }
                    } finally {
                        githubAuthProcess = null
                        outputFile.delete()
                    }
                    githubAccountLogin() ?: error(str(R.string.vm_github_account_unknown))
                }
            }
            result.onSuccess { login ->
                preferences.githubLogin = login
                gitHubCredentialsReady = false
                viewModelScope.launch(Dispatchers.IO) { ensureGitHubGitCredentials() }
                _state.update {
                    it.copy(
                        githubAuthStatus = GitHubAuthStatus.CONNECTED,
                        githubLogin = login,
                        githubUserCode = null,
                        githubVerificationUri = null,
                        githubMessage = str(R.string.vm_github_connected_as, login),
                    )
                }
                refreshGitHubRepositories()
                if (pendingBuildOnlyAfterConnect) verifyAccountAndEnableBuildOnly()
            }.onFailure { error ->
                pendingBuildOnlyAfterConnect = false
                _state.update {
                    it.copy(
                        githubAuthStatus = GitHubAuthStatus.ERROR,
                        githubUserCode = null,
                        githubVerificationUri = null,
                        githubMessage = error.message?.take(240) ?: str(R.string.vm_github_signin_failed),
                    )
                }
            }
            } finally {
                stopGitHubForegroundOperation()
                githubAuthJob = null
            }
        }
    }

    // --- GitHub Actions Build Only ------------------------------------------

    /**
     * Enables/disables "GitHub Actions Build Only".
     *
     * Enabling requires an authenticated GitHub account. When GitHub is not
     * connected the request is parked and the workspace shows an explanation
     * dialog; the preference is only persisted after authentication succeeds.
     */
    fun setGitHubActionsBuildOnly(enabled: Boolean) {
        if (!enabled) {
            cloudStore.buildOnlyEnabled = false
            pendingBuildOnlyAfterConnect = false
            _state.update {
                it.copy(
                    githubActionsBuildOnly = false,
                    cloudBuildConnectDialogVisible = false,
                    cloudAccountMessage = null,
                )
            }
            return
        }
        if (_state.value.githubLogin.isNullOrBlank() || _state.value.githubAuthStatus != GitHubAuthStatus.CONNECTED) {
            _state.update { it.copy(cloudBuildConnectDialogVisible = true) }
            return
        }
        verifyAccountAndEnableBuildOnly()
    }

    fun dismissCloudBuildConnectDialog() {
        pendingBuildOnlyAfterConnect = false
        _state.update { it.copy(cloudBuildConnectDialogVisible = false) }
    }

    /** Reuses the existing GitHub device sign-in, then verifies and enables the setting. */
    fun connectGitHubForCloudBuild() {
        pendingBuildOnlyAfterConnect = true
        _state.update { it.copy(cloudBuildConnectDialogVisible = false, cloudAccountMessage = null) }
        startGitHubLogin()
    }

    private fun verifyAccountAndEnableBuildOnly() {
        viewModelScope.launch {
            _state.update { it.copy(cloudAccountMessage = str(R.string.cloud_verifying_account)) }
            val verified = withContext(Dispatchers.IO) {
                runCatching {
                    cloudTokenProvider.token()
                    cloudGitHubApi.account(cloudTokenProvider.token())
                    true
                }.getOrDefault(false)
            }
            pendingBuildOnlyAfterConnect = false
            if (!verified) {
                cloudTokenProvider.invalidate()
                cloudStore.buildOnlyEnabled = false
                _state.update {
                    it.copy(
                        githubActionsBuildOnly = false,
                        cloudAccountMessage = str(R.string.cloud_github_unverified),
                        toastMessage = str(R.string.cloud_github_unverified),
                    )
                }
                return@launch
            }
            cloudStore.buildOnlyEnabled = true
            _state.update {
                it.copy(
                    githubActionsBuildOnly = true,
                    cloudAccountMessage = null,
                    cloudBuildConnectDialogVisible = false,
                    toastMessage = str(R.string.cloud_build_only_enabled),
                )
            }
            refreshCloudRepository()
        }
    }

    /**
     * Resolves which GitHub repository the open project is linked to.
     *
     * The project's own `origin` remote wins, because that is where a push really
     * lands. When it is a GitHub repository it is adopted (and persisted) even if
     * Orqen did not create it, so the card shows the real repository instead of
     * asking the user to create a new one. Write access is verified with the
     * signed-in account so the push action is only offered when it can succeed.
     */
    fun refreshCloudRepository() {
        val project = _state.value.activeProject ?: return
        val stored = cloudStore.loadRepository(project.id)
        _state.update {
            it.copy(
                cloudRepository = stored ?: it.cloudRepository.takeIf { current -> current?.projectId == project.id },
                cloudRepositoryChecking = true,
            )
        }
        viewModelScope.launch {
            val resolved = withContext(Dispatchers.IO) { resolveProjectRepository(project, stored) }
            if (_state.value.activeProject?.id != project.id) return@launch
            _state.update {
                it.copy(
                    cloudRepository = resolved.repository,
                    cloudRepositoryDetected = resolved.detected,
                    cloudRepositoryCanPush = resolved.canPush,
                    cloudRepositoryChecking = false,
                    cloudAccountMessage = resolved.message,
                    toastMessage = resolved.toast ?: it.toastMessage,
                )
            }
        }
    }

    private data class ResolvedRepository(
        val repository: ProjectRepository?,
        val detected: Boolean = false,
        val canPush: Boolean = false,
        val message: String? = null,
        val toast: String? = null,
    )

    private suspend fun resolveProjectRepository(
        project: Project,
        stored: ProjectRepository?,
    ): ResolvedRepository {
        val root = runCatching { projectWorkspaceRoot(project) }.getOrNull()
            ?: return ResolvedRepository(stored)
        val remote = runCatching {
            ProjectPublisher(root, projectGuestRoot(project), cloudGitRunner()).remoteUrl()
        }.getOrNull()
        val remoteRepository = GitHubRemote.fullName(remote)
        if (stored == null && remote == null) return ResolvedRepository(null)

        var linked = stored
        var mismatchMessage: String? = null
        if (remoteRepository != null && remoteRepository != linked?.fullName) {
            val previous = linked?.fullName
            linked = ProjectRepository(
                projectId = project.id,
                fullName = remoteRepository,
                htmlUrl = GitHubRemote.htmlUrl(remoteRepository),
                cloneUrl = remote.orEmpty(),
                defaultBranch = linked?.defaultBranch ?: ProjectRepository.DEFAULT_BRANCH,
                private = linked?.private ?: true,
                createdAtMillis = linked?.createdAtMillis?.takeIf { it > 0L } ?: System.currentTimeMillis(),
            )
            if (previous != null) {
                mismatchMessage = str(R.string.cloud_repository_remote_mismatch, remoteRepository, previous)
            }
        }
        val repository = linked ?: return ResolvedRepository(
            repository = null,
            message = remote?.let { str(R.string.cloud_repository_not_github, it) },
        )
        val detected = remoteRepository != null && remoteRepository == repository.fullName
        val newlyLinked = stored?.fullName != repository.fullName

        if (_state.value.githubLogin.isNullOrBlank() ||
            _state.value.githubAuthStatus != GitHubAuthStatus.CONNECTED
        ) {
            return ResolvedRepository(
                repository = repository,
                detected = detected,
                canPush = false,
                message = mismatchMessage ?: str(R.string.cloud_repository_signin_verify, repository.fullName),
            )
        }
        val info = runCatching {
            cloudGitHubApi.repository(cloudTokenProvider.token(), repository.fullName)
        }.getOrNull()
        if (info == null) {
            return ResolvedRepository(
                repository = repository,
                detected = detected,
                canPush = false,
                message = str(R.string.cloud_repository_unreachable),
            )
        }
        val verified = repository.copy(
            fullName = info.fullName,
            htmlUrl = info.htmlUrl,
            cloneUrl = if (remoteRepository != null) repository.cloneUrl else info.cloneUrl,
            defaultBranch = info.defaultBranch,
            private = info.private,
        )
        cloudStore.saveRepository(verified)
        return ResolvedRepository(
            repository = verified,
            detected = detected,
            canPush = info.canPush,
            message = if (info.canPush) mismatchMessage else str(R.string.cloud_repository_no_access, verified.fullName),
            toast = if (info.canPush && newlyLinked) str(R.string.cloud_repository_connected, verified.fullName) else null,
        )
    }

    /**
     * Commits the open project and pushes it to the linked GitHub repository.
     *
     * Only offered with a verified write permission: pushing with a read-only
     * account would fail halfway with a raw git error instead of an explanation.
     */
    fun pushProjectToRepository() {
        val project = _state.value.activeProject ?: return
        if (_state.value.cloudPushRunning) return
        if (_state.value.isRunning || _state.value.projectTerminalRunning || _state.value.androidBuildRunning) {
            _state.update { it.copy(toastMessage = str(R.string.cloud_repository_push_busy)) }
            return
        }
        if (_state.value.githubLogin.isNullOrBlank()) {
            _state.update { it.copy(cloudBuildConnectDialogVisible = true) }
            return
        }
        val repository = _state.value.cloudRepository ?: cloudStore.loadRepository(project.id)
        if (repository == null) {
            _state.update { it.copy(toastMessage = str(R.string.cloud_project_repository_unavailable)) }
            return
        }
        if (!_state.value.cloudRepositoryCanPush) {
            _state.update { it.copy(toastMessage = str(R.string.cloud_repository_no_access, repository.fullName)) }
            return
        }
        val root = runCatching { projectWorkspaceRoot(project) }.getOrNull()
        if (root == null) {
            _state.update { it.copy(toastMessage = str(R.string.cloud_repository_push_failed, str(R.string.cloud_repository_not_git))) }
            return
        }
        _state.update {
            it.copy(
                cloudPushRunning = true,
                cloudPushMessage = str(R.string.cloud_repository_pushing, repository.fullName),
            )
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ensureGitHubGitCredentials()
                    ProjectPublisher(root, projectGuestRoot(project), cloudGitRunner())
                        .publish(cloudCommitMessage(project), repository.defaultBranch)
                }
            }
            result.onSuccess { (sha, pushed) ->
                val updated = repository.copy(lastPushedSha = sha)
                cloudStore.saveRepository(updated)
                _state.update {
                    it.copy(
                        cloudRepository = updated,
                        cloudPushRunning = false,
                        cloudPushMessage = null,
                        toastMessage = if (pushed) {
                            str(R.string.cloud_repository_pushed, repository.fullName)
                        } else {
                            str(R.string.cloud_repository_push_nothing)
                        },
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        cloudPushRunning = false,
                        cloudPushMessage = null,
                        toastMessage = str(
                            R.string.cloud_repository_push_failed,
                            error.message?.take(200) ?: str(R.string.cloud_build_failed_title),
                        ),
                    )
                }
            }
        }
    }

    /** Opens the linked repository in the browser. */
    fun openCloudRepository() {
        val url = _state.value.cloudRepository?.htmlUrl?.takeIf(String::isNotBlank) ?: return
        openExternalUrl(url)
    }

    /**
     * Asks for a repository name right after a project is created, when the user builds on
     * GitHub Actions and this project did not come from one of their repositories.
     *
     * Imported projects already have an `origin` remote, so they are adopted instead of being
     * asked about; only brand-new local projects reach the dialog.
     */
    private fun promptForRepositoryIfNeeded(project: Project) {
        if (!cloudStore.buildOnlyEnabled) return
        if (_state.value.githubLogin.isNullOrBlank() ||
            _state.value.githubAuthStatus != GitHubAuthStatus.CONNECTED
        ) {
            return
        }
        if (cloudStore.loadRepository(project.id) != null) return
        viewModelScope.launch {
            val remote = withContext(Dispatchers.IO) {
                val root = runCatching { projectWorkspaceRoot(project) }.getOrNull() ?: return@withContext null
                runCatching { ProjectPublisher(root, projectGuestRoot(project), cloudGitRunner()).remoteUrl() }.getOrNull()
            }
            // A GitHub remote means the project already belongs to a repository: adopt it.
            val alreadyLinked = GitHubRemote.fullName(remote) != null
            if (_state.value.activeProject?.id != project.id) return@launch
            if (alreadyLinked) {
                refreshCloudRepository()
                return@launch
            }
            _state.update {
                it.copy(cloudRepositoryDialogVisible = true, cloudRepositoryDialogMessage = null)
            }
        }
    }

    fun showCloudRepositoryDialog() {
        if (_state.value.activeProject == null) return
        _state.update { it.copy(cloudRepositoryDialogVisible = true, cloudRepositoryDialogMessage = null) }
    }

    fun dismissCloudRepositoryDialog() {
        if (_state.value.cloudRepositoryActionRunning) return
        _state.update { it.copy(cloudRepositoryDialogVisible = false, cloudRepositoryDialogMessage = null) }
    }

    /** Creates the project's GitHub repository and starts the first cloud build. */
    fun createCloudRepository(name: String, private: Boolean) {
        val project = _state.value.activeProject ?: return
        if (_state.value.cloudRepositoryActionRunning) return
        if (_state.value.githubLogin.isNullOrBlank()) {
            _state.update { it.copy(cloudRepositoryDialogVisible = false, cloudBuildConnectDialogVisible = true) }
            return
        }
        _state.update { it.copy(cloudRepositoryActionRunning = true, cloudRepositoryDialogMessage = null) }
        viewModelScope.launch {
            val creation = withContext(Dispatchers.IO) {
                cloudEngine(project).createRepository(project.id, project.name, name, private)
            }
            when (creation) {
                is RepositoryCreation.Created -> {
                    _state.update {
                        it.copy(
                            cloudRepository = creation.repository,
                            cloudRepositoryCanPush = true,
                            cloudRepositoryDetected = false,
                            cloudRepositoryDialogVisible = false,
                            cloudRepositoryActionRunning = false,
                            cloudRepositoryDialogMessage = null,
                            toastMessage = str(R.string.cloud_repository_created, creation.repository.fullName),
                        )
                    }
                    // The creator always has write access, so publish the fresh project at once:
                    // an empty repository would make the very first cloud build fail.
                    val root = runCatching { projectWorkspaceRoot(project) }.getOrNull()
                    val isAndroid = root != null && AndroidWorkflowTemplate.detect(root) != null
                    if (isAndroid) {
                        startCloudBuild(project, creation.repository)
                    } else if (root != null) {
                        pushProjectToRepository()
                    }
                }
                is RepositoryCreation.Failed -> _state.update {
                    it.copy(
                        cloudRepositoryActionRunning = false,
                        cloudRepositoryDialogMessage = creation.message,
                    )
                }
            }
        }
    }

    /** Entry point used by the workspace and by local build actions. */
    fun startCloudBuildOrAskRepository() {
        val project = _state.value.activeProject ?: return
        if (!cloudStore.buildOnlyEnabled) return
        if (_state.value.githubLogin.isNullOrBlank()) {
            _state.update { it.copy(cloudBuildConnectDialogVisible = true) }
            return
        }
        if (cloudBuildJob?.isActive == true) {
            _state.update { it.copy(toastMessage = str(R.string.cloud_build_already_running)) }
            return
        }
        val repository = _state.value.cloudRepository ?: cloudStore.loadRepository(project.id)
        if (repository == null) {
            _state.update { it.copy(cloudRepositoryDialogVisible = true, cloudRepositoryDialogMessage = null) }
            return
        }
        startCloudBuild(project, repository)
    }

    private fun startCloudBuild(
        project: Project,
        repository: ProjectRepository,
        taskId: String? = null,
        targetChatId: String? = null,
        /**
         * True when the build belongs to the turn that is still marked Running on purpose
         * (the summary is being held until the APK is ready). Without this the deferred build
         * refused to start because the agent appeared busy — the turn then hung forever.
         */
        allowWhileRunning: Boolean = false,
    ) {
        if (cloudBuildJob?.isActive == true) {
            _state.update { it.copy(toastMessage = str(R.string.cloud_build_already_running)) }
            return
        }
        if (_state.value.isRunning && !allowWhileRunning) {
            _state.update { it.copy(toastMessage = str(R.string.cloud_wait_for_agent)) }
            return
        }
        val root = runCatching { projectWorkspaceRoot(project) }.getOrNull()
        if (root == null || AndroidWorkflowTemplate.detect(root) == null) {
            _state.update { it.copy(toastMessage = str(R.string.cloud_not_an_android_project)) }
            return
        }
        val chatId = targetChatId ?: _state.value.activeChatId
        val activePending = chatId?.let { cloudStore.loadPendingCompletion(project.id, it) }
        val effectiveTaskId = taskId ?: activePending?.taskId ?: UUID.randomUUID().toString()
        val startedAt = System.currentTimeMillis()
        // Immediately replace any previous failed/older record with a fresh active record so the
        // Top App Bar APK Build Manager always reflects the latest build from the very first frame.
        val freshRecord = CloudBuildRecord(
            projectId = project.id,
            chatId = chatId,
            taskId = effectiveTaskId,
            status = CloudBuildStatus.PREPARING_REPOSITORY,
            message = str(R.string.cloud_preparing_repository),
            messageKey = CloudMessageKey.PREPARING_REPOSITORY,
            repositoryFullName = repository.fullName,
            branch = repository.defaultBranch,
            startedAtMillis = startedAt,
            retryBudget = cloudStore.retryBudget,
            updatedAtMillis = startedAt,
        )
        cloudStore.saveRecord(freshRecord)
        _state.update {
            it.copy(
                cloudBuild = freshRecord,
                allCloudBuilds = cloudStore.records().sortedByDescending { rec -> rec.updatedAtMillis },
                cloudBuildRunning = true,
                cloudBuildStatus = CloudBuildStatus.PREPARING_REPOSITORY,
                cloudBuildMessage = str(R.string.cloud_preparing_repository),
                cloudBuildLogTail = "",
                cloudRepository = repository,
                androidBuildRunning = false,
                androidBuildPhase = AndroidBuildPhase.PREPARING,
                androidBuildAction = AndroidAction.FORCE_BUILD,
                androidBuildStage = AndroidBuildStage.PREPARING,
                androidBuildMessage = str(R.string.cloud_preparing_repository),
                androidBuildIssues = emptyList(),
                androidBuildLog = "",
                androidBuildStartedAtMillis = startedAt,
                androidBuildFinishedAtMillis = null,
                androidBuildApkPath = null,
                androidBuildApkSizeBytes = null,
                toastMessage = null,
            )
        }
        startAndroidBuildForegroundService(project, "assembleDebug")
        cloudBuildJob = viewModelScope.launch {
            var succeeded = false
            try {
                withContext(Dispatchers.IO) { ensureGitHubGitCredentials() }
                val engine = cloudEngine(project) { progress ->
                    // Status text follows the in-app language: the engine emits stable
                    // keys and the arguments, so a record keeps switching language.
                    val localized = localizedCloudMessage(
                        message = progress.message,
                        key = progress.messageKey,
                        args = progress.messageArgs,
                    )
                    _state.update { current ->
                        current.copy(
                            cloudBuildStatus = progress.status,
                            cloudBuildMessage = localized ?: current.cloudBuildMessage,
                            cloudBuildLogTail = progress.logTail,
                            cloudBuildRunning = progress.status.isActive,
                            cloudBuild = progress.record ?: current.cloudBuild,
                            allCloudBuilds = cloudStore.records().sortedByDescending { it.updatedAtMillis },
                            androidBuildStage = cloudStatusToStage(progress.status),
                            androidBuildMessage = localized ?: current.androidBuildMessage,
                        )
                    }
                }
                val outcome = withContext(Dispatchers.IO) {
                    engine.run(
                        projectId = project.id,
                        projectName = project.name,
                        repository = repository,
                        root = root,
                        guestPath = projectGuestRoot(project),
                        plan = requireNotNull(AndroidWorkflowTemplate.detect(root)),
                        commitMessage = cloudCommitMessage(project),
                        taskId = effectiveTaskId,
                        chatId = chatId,
                        fixer = { _, prompt, _ -> repairBuildWithAgent(project, prompt) },
                    )
                }
                when (outcome) {
                    is CloudBuildOutcome.Success -> {
                        val verifiedApk = outcome.record.apkPath?.let(::File)
                        if (verifiedApk == null || !verifiedApk.isFile || verifiedApk.length() <= 0L) {
                            val missingMsg = str(R.string.cloud_apk_missing)
                            markPendingCloudBuildFailed(project.id, chatId, missingMsg)
                            _state.update {
                                it.copy(
                                    isRunning = false,
                                    activeSessionId = null,
                                    cloudBuildRunning = false,
                                    cloudBuildStatus = CloudBuildStatus.BLOCKED,
                                    cloudBuildMessage = missingMsg,
                                    androidBuildRunning = false,
                                    androidBuildPhase = AndroidBuildPhase.FAILED,
                                    androidBuildStage = AndroidBuildStage.FAILED,
                                    androidBuildMessage = missingMsg,
                                    toastMessage = missingMsg,
                                )
                            }
                        } else {
                            succeeded = true
                            // Strict ordering:
                            // 1) APK build & download verified (done above)
                            // 2) Refresh installed vs built APK metadata & save build record FIRST
                            //    so the Top App Bar Android icon reflects the NEW version immediately
                            saveAndroidBuildRecord(project.id)
                            refreshAndroidApkInfoSuspending(project)
                            // 3) Write & persist the complete final summary in chat
                            val saved = attachCloudBuildResult(project, outcome.record, chatId)
                            val finishedAt = System.currentTimeMillis()
                            val message = str(R.string.cloud_build_succeeded)
                            // 4) Stop running state & turn Top Bar Android icon green (notification fires after in finally)
                            _state.update {
                                it.copy(
                                    isRunning = false,
                                    activeSessionId = null,
                                    taskFinishedAtMillis = finishedAt,
                                    currentTaskRequest = null,
                                    cloudBuildRunning = false,
                                    cloudBuildStatus = CloudBuildStatus.SUCCEEDED,
                                    cloudBuildMessage = message,
                                    cloudBuild = saved,
                                    allCloudBuilds = cloudStore.records().sortedByDescending { it.updatedAtMillis },
                                    pendingCloudCompletion = null,
                                    cloudRepository = cloudStore.loadRepository(project.id) ?: it.cloudRepository,
                                    androidBuildRunning = false,
                                    androidBuildPhase = AndroidBuildPhase.SUCCEEDED,
                                    androidBuildStage = AndroidBuildStage.COMPLETE,
                                    androidBuildMessage = message,
                                    androidBuildIssues = emptyList(),
                                    androidBuildLog = outcome.record.logTail,
                                    androidBuildFinishedAtMillis = finishedAt,
                                    androidBuildApkPath = saved.apkPath,
                                    androidBuildApkSizeBytes = saved.apkSizeBytes,
                                    toastMessage = message,
                                )
                            }
                            saveAndroidBuildRecord(project.id)
                            persistMessages(includeLiveProcess = false)
                        }
                    }
                    is CloudBuildOutcome.Failure -> {
                        val message = cloudFailureMessage(outcome)
                        markPendingCloudBuildFailed(project.id, chatId, message, outcome.reason)
                        _state.update {
                            it.copy(
                                isRunning = false,
                                activeSessionId = null,
                                taskFinishedAtMillis = System.currentTimeMillis(),
                                currentTaskRequest = null,
                                cloudBuildRunning = false,
                                cloudBuildStatus = outcome.record.status,
                                cloudBuildMessage = message,
                                cloudBuild = outcome.record,
                                allCloudBuilds = cloudStore.records().sortedByDescending { it.updatedAtMillis },
                                cloudRepository = cloudStore.loadRepository(project.id) ?: it.cloudRepository,
                                androidBuildRunning = false,
                                androidBuildPhase = AndroidBuildPhase.FAILED,
                                androidBuildStage = AndroidBuildStage.FAILED,
                                androidBuildMessage = message,
                                androidBuildIssues = listOf(
                                    AndroidBuildIssue(title = str(R.string.cloud_build_failed_title), detail = message),
                                ),
                                androidBuildLog = outcome.record.logTail.ifBlank { message },
                                androidBuildFinishedAtMillis = System.currentTimeMillis(),
                                toastMessage = message,
                            )
                        }
                        saveAndroidBuildRecord(project.id)
                    }
                }
            } catch (cancelled: CancellationException) {
                markPendingCloudBuildFailed(project.id, chatId, str(R.string.cloud_cancelled), UnrecoverableBuildReason.CANCELLED)
                _state.update {
                    it.copy(
                        isRunning = false,
                        activeSessionId = null,
                        cloudBuildRunning = false,
                        cloudBuildStatus = CloudBuildStatus.FAILED,
                        cloudBuildMessage = str(R.string.cloud_cancelled),
                        androidBuildRunning = false,
                        androidBuildPhase = AndroidBuildPhase.CANCELLED,
                        androidBuildStage = AndroidBuildStage.CANCELLED,
                        androidBuildMessage = str(R.string.cloud_cancelled),
                        androidBuildFinishedAtMillis = System.currentTimeMillis(),
                    )
                }
                throw cancelled
            } catch (error: Throwable) {
                val message = error.message?.take(300) ?: str(R.string.cloud_build_failed_title)
                markPendingCloudBuildFailed(project.id, chatId, message)
                _state.update {
                    it.copy(
                        isRunning = false,
                        activeSessionId = null,
                        cloudBuildRunning = false,
                        cloudBuildStatus = CloudBuildStatus.BLOCKED,
                        cloudBuildMessage = message,
                        androidBuildRunning = false,
                        androidBuildPhase = AndroidBuildPhase.FAILED,
                        androidBuildStage = AndroidBuildStage.FAILED,
                        androidBuildMessage = message,
                        androidBuildFinishedAtMillis = System.currentTimeMillis(),
                        toastMessage = message,
                    )
                }
            } finally {
                cloudBuildJob = null
                val runId = _state.value.cloudBuild?.runId
                val alreadyNotified = succeeded && runId != null && cloudStore.hasNotified(project.id, runId)
                if (succeeded && runId != null && !alreadyNotified) {
                    cloudStore.markNotified(project.id, runId)
                }
                // The summary is already written & persisted above (success: APK downloaded,
                // version synced, card attached; failure: summary published with the failure
                // note). Only now may Android be told the task finished — exactly once.
                val token = "${if (succeeded) "run" else "failed"}:${runId ?: 0}:${chatId.orEmpty()}"
                val claimChat = chatId ?: _state.value.activeChatId
                val claimed = claimChat == null ||
                    cloudStore.claimCompletionNotification(project.id, claimChat, token)
                if (!alreadyNotified && claimed) {
                    finishAndroidBuildForegroundService(
                        project,
                        _state.value.cloudBuildMessage ?: str(R.string.cloud_build_failed_title),
                        failed = !succeeded,
                    )
                }
            }
        }
    }

    fun cancelCloudBuild() {
        autoFixRepairInFlight = false
        activeAutoFixRepairDone?.complete(false)
        activeAutoFixRepairDone = null
        if (cloudBuildJob == null) return
        cloudBuildJob?.cancel()
        cloudBuildJob = null
        _state.update {
            it.copy(
                isRunning = false,
                activeSessionId = null,
                cloudBuildRunning = false,
                cloudBuildStatus = CloudBuildStatus.FAILED,
                cloudBuildMessage = str(R.string.cloud_cancelled),
                androidBuildRunning = false,
                androidBuildPhase = AndroidBuildPhase.CANCELLED,
                androidBuildStage = AndroidBuildStage.CANCELLED,
                androidBuildMessage = str(R.string.cloud_cancelled),
                androidBuildFinishedAtMillis = System.currentTimeMillis(),
            )
        }
    }

    /** Installs a specific versioned cloud APK (or the latest one if [apkPath] is null). */
    fun installCloudBuiltApk(launch: Boolean = false, apkPath: String? = null) {
        val apk = apkPath?.let(::File)?.takeIf { it.isFile && it.length() > 0L } ?: currentCloudApk()
        if (apk == null) {
            _state.update { it.copy(toastMessage = str(R.string.cloud_apk_missing)) }
            return
        }
        beginAndroidInstall(apk, launch, AndroidAction.INSTALL)
    }

    /** Workspace-relative path of the verified APK, for the "Download" action. */
    fun cloudBuiltApkRelativePath(): String? {
        val project = _state.value.activeProject ?: return null
        val apk = currentCloudApk() ?: return null
        return runCatching {
            apk.canonicalFile.toRelativeString(projectWorkspaceRoot(project).canonicalFile)
        }.getOrNull()
    }

    /** Saves a specific versioned cloud APK (or the latest one if [apkPath] is null) into Downloads. */
    fun downloadCloudApk(apkPath: String? = null) {
        val apk = apkPath?.let(::File)?.takeIf { it.isFile && it.length() > 0L } ?: currentCloudApk()
        if (apk == null) {
            _state.update { it.copy(toastMessage = str(R.string.cloud_apk_missing)) }
            return
        }
        viewModelScope.launch {
            val exported = withContext(Dispatchers.IO) {
                runCatching { exportCloudApk(apk) }
            }
            exported.onSuccess { location ->
                _state.update { it.copy(toastMessage = str(R.string.cloud_apk_saved, location)) }
            }.onFailure { error ->
                _state.update { it.copy(toastMessage = error.message ?: str(R.string.cloud_apk_export_failed)) }
            }
        }
    }

    /**
     * Syncs the active project's APK Build Manager with the latest GitHub Actions run.
     * Prevents getting stuck on an old failed/interrupted build after cancelling or
     * updating the app mid-build.
     *
     * A held completion is deliberately left alone here: [resumePendingCloudCompletion] owns it
     * and applies [com.orqen.harness.cloud.CloudCompletionPolicy] to decide whether the stored APK
     * belongs to the current HEAD. Running both at once could also download into the same `apk/`
     * folder concurrently and leave the record pointing at a file the other writer just deleted.
     */
    fun syncLatestCloudBuild() {
        val project = _state.value.activeProject ?: return
        // A stalled job must not block the sync forever.
        if (cloudBuildJobAlive()) return
        val pendingChatId = _state.value.activeChatId
        if (pendingChatId != null && cloudStore.loadPendingCompletion(project.id, pendingChatId) != null) return
        viewModelScope.launch {
            val root = runCatching { projectWorkspaceRoot(project) }.getOrNull() ?: return@launch
            val repository = _state.value.cloudRepository ?: cloudStore.loadRepository(project.id) ?: return@launch
            val synced = withContext(Dispatchers.IO) {
                runCatching {
                    cloudEngine(project).syncLatestRun(project.id, repository, root)
                }.getOrNull()
            } ?: return@launch
            if (_state.value.activeProject?.id != project.id || cloudBuildJob?.isActive == true) return@launch
            val localized = localizedCloudMessage(synced.message, synced.messageKey, synced.messageArgs)
            _state.update { current ->
                current.copy(
                    cloudBuild = synced,
                    allCloudBuilds = cloudStore.records().sortedByDescending { it.updatedAtMillis },
                    cloudBuildStatus = synced.status,
                    cloudBuildMessage = localized ?: synced.message,
                    cloudBuildLogTail = synced.logTail,
                    cloudBuildRunning = synced.status.isActive,
                )
            }
            if (synced.status == CloudBuildStatus.SUCCEEDED && !synced.apkPath.isNullOrBlank()) {
                // Refresh the installed-vs-built comparison for the Top Bar APK Build Manager.
                // Publishing a held summary stays with the resume path, which verifies the commit.
                refreshAndroidApkInfoSuspending(project)
            }
        }
    }

    /** Retries a failed Cloud Build while preserving the held Pending Summary. */
    fun retryPendingCloudBuild() {
        val project = _state.value.activeProject ?: return
        val chatId = _state.value.activeChatId
        if (chatId != null) {
            cloudStore.loadPendingCompletion(project.id, chatId)?.let { pending ->
                // An explicit user retry starts with a fresh automatic-retry budget; otherwise a
                // held turn whose interrupted builds exhausted the budget could never be retried.
                val retrying = pending.copy(
                    buildStatus = CloudBuildStatus.PREPARING_REPOSITORY,
                    failureMessage = null,
                    attemptsUsed = 0,
                )
                cloudStore.savePendingCompletion(retrying)
                _state.update { it.copy(pendingCloudCompletion = retrying) }
            }
        }
        startCloudBuildOrAskRepository()
    }

    /**
     * Publishes the held summary and clears the pending record when a build fails/cancels.
     *
     * The AI's summary is NEVER dropped: it is written into the chat together with the failure
     * note. No notification is sent here — the build job's own `finally` block reports the
     * failure after this has run, so the user always sees the summary before being told.
     */
    private fun markPendingCloudBuildFailed(
        projectId: String,
        chatId: String?,
        failureMessage: String,
        reason: UnrecoverableBuildReason? = null,
    ) {
        if (chatId.isNullOrBlank()) return
        val existing = cloudStore.loadPendingCompletion(projectId, chatId) ?: return
        if (!existing.published) {
            publishPendingSummary(
                projectId = projectId,
                chatId = chatId,
                pending = existing,
                extraText = failureNote(failureMessage),
            )
        }
        cloudStore.savePendingCompletion(
            existing.copy(
                published = true,
                buildStatus = CloudBuildStatus.FAILED,
                failureMessage = failureMessage,
                blockedReason = reason,
            ),
        )
        cloudStore.clearPendingCompletion(projectId, chatId)
        if (_state.value.activeProject?.id == projectId && _state.value.activeChatId == chatId) {
            _state.update { it.copy(pendingCloudCompletion = null) }
        }
    }

    /** Human-readable suffix appended to a held summary when the APK build did not succeed. */
    private fun failureNote(failureMessage: String): String = buildString {
        append("\n\n---\n\n")
        append(str(R.string.cloud_chat_build_failed_note))
        append('\n')
        append(failureMessage.trim())
    }

    /**
     * Writes a held summary into its own chat (active or not) exactly once, identified by the
     * pending `messageId`, and removes it from the pending store.
     */
    private fun publishPendingSummary(
        projectId: String,
        chatId: String,
        pending: com.orqen.harness.cloud.PendingCloudCompletion,
        extraText: String? = null,
        fixedIssues: List<String> = emptyList(),
    ) {
        val messageId = pending.messageId.ifBlank { UUID.randomUUID().toString() }
        val restoredTelemetry = pending.turnTelemetryJson?.let { raw ->
            runCatching { com.orqen.harness.intelligence.TurnTelemetry.fromJson(org.json.JSONObject(raw)) }.getOrNull()
        }
        // The AI narrative was written before the pipeline ran, so the authoritative post-build
        // facts (run, commit, APK, verification, repairs) are always merged in afterwards. An old
        // pre-build summary is never published as the final summary.
        val postBuild = postBuildSection(runCatching { cloudStore.loadRecord(projectId) }.getOrNull())
        val body = buildString {
            append(pending.summaryText.trim())
            if (!postBuild.isNullOrBlank()) {
                append("\n\n")
                append(postBuild)
            }
            if (fixedIssues.isNotEmpty()) {
                append("\n\n")
                append(str(R.string.cloud_summary_autofix_heading, fixedIssues.size))
                fixedIssues.forEach { append("\n- ").append(it.take(180)) }
            }
            if (!extraText.isNullOrBlank()) append(extraText)
        }
        val message = ChatMessage(
            id = messageId,
            fromUser = false,
            text = body,
            turnTelemetry = restoredTelemetry,
            cloudBuildResult = null,
        )
        val isActiveChat = _state.value.activeProject?.id == projectId && _state.value.activeChatId == chatId
        if (isActiveChat) {
            _state.update { current ->
                if (current.messages.any { it.id == messageId }) {
                    current.copy(
                        messages = current.messages.map {
                            if (it.id == messageId) it.copy(text = body, turnTelemetry = restoredTelemetry) else it
                        },
                    )
                } else {
                    current.copy(messages = current.messages + message)
                }
            }
            persistMessages(includeLiveProcess = false)
        } else {
            val saved = preferences.loadMessages(projectId, chatId)
            val index = saved.indexOfFirst { it.id == messageId }
            val merged = if (index >= 0) {
                saved.toMutableList().also { it[index] = saved[index].copy(text = body, turnTelemetry = restoredTelemetry) }
            } else {
                saved + message
            }
            preferences.saveMessages(projectId, chatId, merged)
        }
    }

    /**
     * Decides whether the held summary really needs a new APK build.
     *
     * Called right after a turn finishes while "Build with GitHub Actions only" is enabled.
     * Pure conversational turns (clean worktree, an APK already built) must not sit in a fake
     * "building" state, so the worktree is inspected first:
     * - uncommitted changes  -> run the full push + Auto Build cycle;
     * - clean worktree, APK built from the current HEAD -> reuse it and finish now;
     * - clean worktree, APK from another commit -> run the build cycle, which publishes nothing
     *   and waits for the GitHub Actions run of the current HEAD instead of dispatching a
     *   duplicate build (the agent frequently commits and pushes itself);
     * - no repository yet    -> ask the user to link one instead of faking a build.
     */
    private fun runDeferredCloudCompletion(
        project: Project,
        pending: com.orqen.harness.cloud.PendingCloudCompletion,
    ) {
        viewModelScope.launch {
            if (cloudBuildJob?.isActive == true) return@launch
            val current = cloudStore.loadPendingCompletion(project.id, pending.chatId) ?: pending
            val root = runCatching { projectWorkspaceRoot(project) }.getOrNull()
            val repository = _state.value.cloudRepository ?: cloudStore.loadRepository(project.id)
            val changed = if (root == null) {
                false
            } else {
                withContext(Dispatchers.IO) {
                    runCatching { workspaceGit.status(root, projectGuestRoot(project)).isNotEmpty() }
                        .getOrDefault(true)
                }
            }

            /** Publishes the held summary without an APK so a turn can never hang in Running. */
            fun finishWithoutBuild(note: String?, failed: Boolean) {
                publishPendingSummary(project.id, current.chatId, current, extraText = note)
                cloudStore.clearPendingCompletion(project.id, current.chatId)
                markDeferredTurnFinished(project)
                notifyCompletionOnce(
                    project,
                    current.chatId,
                    failed = failed,
                    taskId = current.taskId.ifBlank { current.messageId },
                )
            }

            if (changed) {
                if (repository == null) {
                    // Nothing can be published without a repository: keep the summary and tell
                    // the user honestly instead of waiting for a build that cannot start.
                    _state.update { it.copy(toastMessage = str(R.string.cloud_connect_github_first)) }
                    finishWithoutBuild(failureNote(str(R.string.cloud_no_repository_note)), failed = true)
                    return@launch
                }
                startCloudBuild(
                    project,
                    repository,
                    taskId = current.taskId,
                    targetChatId = current.chatId,
                    allowWhileRunning = true,
                )
                if (cloudBuildJob?.isActive != true) {
                    finishWithoutBuild(failureNote(str(R.string.cloud_build_failed_title)), failed = true)
                }
                return@launch
            }

            val record = cloudStore.loadRecord(project.id)
            val localHead = localHeadSha(project, root)
            when {
                com.orqen.harness.cloud.CloudCompletionPolicy.canReuseApk(record, current, localHead) -> {
                    // The stored APK was produced from the commit that is checked out right now, so
                    // nothing has to be rebuilt and this turn finishes with that APK immediately.
                    finishPendingFromExistingBuild(project, current, requireNotNull(record))
                }
                repository != null -> {
                    // The worktree is clean but the stored APK does not belong to HEAD (the agent
                    // committed and pushed itself, or a stale build was left behind). The build
                    // cycle publishes nothing new and then waits for the workflow run of the
                    // current HEAD, so the APK still contains this turn's changes.
                    startCloudBuild(
                        project,
                        repository,
                        taskId = current.taskId,
                        targetChatId = current.chatId,
                        allowWhileRunning = true,
                    )
                    if (cloudBuildJob?.isActive != true) {
                        finishWithoutBuild(failureNote(str(R.string.cloud_build_failed_title)), failed = true)
                    }
                }
                else -> {
                    // No repository, nothing to build: publish the summary honestly, no APK.
                    finishWithoutBuild(null, failed = false)
                }
            }
        }
    }

    /**
     * The project worktree's current `HEAD`, used to prove that a stored APK was built from the
     * code that is checked out now. Returns null when git or the runtime is not available yet;
     * [com.orqen.harness.cloud.CloudCompletionPolicy] then falls back to the record timestamp.
     */
    private suspend fun localHeadSha(project: Project, root: File?): String? {
        if (root == null) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                ProjectPublisher(root, projectGuestRoot(project), cloudGitRunner()).currentHead()
            }.getOrNull()
        }
    }

    /** Finishes a held turn using an APK that was already built and verified earlier. */
    private fun finishPendingFromExistingBuild(
        project: Project,
        pending: com.orqen.harness.cloud.PendingCloudCompletion,
        record: CloudBuildRecord,
    ) {
        viewModelScope.launch {
            refreshAndroidApkInfoSuspending(project)
            val saved = attachCloudBuildResult(project, record, pending.chatId)
            markDeferredTurnFinished(project, saved.apkPath)
            notifyCompletionOnce(
                project,
                pending.chatId,
                failed = false,
                taskId = pending.taskId.ifBlank { pending.messageId },
            )
        }
    }

    /** Stops the Running state for a held turn and leaves the Top Bar icon in a consistent state. */
    private fun markDeferredTurnFinished(project: Project, apkPath: String? = null) {
        val finishedAt = System.currentTimeMillis()
        saveAndroidBuildRecord(project.id)
        _state.update {
            it.copy(
                isRunning = false,
                activeSessionId = null,
                taskFinishedAtMillis = finishedAt,
                currentTaskRequest = null,
                cloudBuildRunning = false,
                pendingCloudCompletion = null,
                androidBuildApkPath = apkPath ?: it.androidBuildApkPath,
            )
        }
    }

    /**
     * Sends the one Android completion notification for a finished turn.
     *
     * [token] identifies the terminal state (build run id / message id) so the live build job and
     * the recovery pass can never both notify for the same turn.
     */
    /**
     * Sends the one completion notification a task is allowed to produce.
     *
     * The deduplication key is the **Task ID**, not the run id: a task that is repaired, resumed
     * after a process death or finished by the recovery worker must still notify exactly once, and
     * every path (live build, reused APK, failure, abandonment) goes through this one gate.
     */
    private fun notifyCompletionOnce(project: Project, chatId: String, failed: Boolean, taskId: String) {
        if (!cloudStore.claimCompletionNotification(project.id, chatId, "task:$taskId")) return
        finishAgentRunForegroundService(
            detail = if (failed) {
                str(R.string.rt_exec_could_not_finish)
            } else {
                str(R.string.rt_exec_finished_in, project.name)
            },
            failed = failed,
        )
    }

    /**
     * Resumes a held summary after a restart, a process death or a return to the foreground.
     *
     * Without this the chat stayed stale until the user left and re-entered the project several
     * times, because nothing re-checked the pending record once the coroutine that owned the
     * build was gone.
     */
    fun resumePendingCloudCompletion() {
        val project = _state.value.activeProject ?: return
        val chatId = _state.value.activeChatId ?: return
        // A stalled job must not leave the held completion without an owner.
        if (cloudBuildJobAlive()) return
        val pending = cloudStore.loadPendingCompletion(project.id, chatId) ?: return
        val record = cloudStore.loadRecord(project.id)
        viewModelScope.launch {
            if (cloudBuildJobAlive()) return@launch
            when {
                record == null || record.status == CloudBuildStatus.IDLE -> {
                    runDeferredCloudCompletion(project, pending)
                }
                record.status == CloudBuildStatus.SUCCEEDED -> {
                    // A restart must never publish an APK that predates this turn, so the stored
                    // record is only reused when it really was built from the current HEAD.
                    val root = runCatching { projectWorkspaceRoot(project) }.getOrNull()
                    val localHead = localHeadSha(project, root)
                    if (com.orqen.harness.cloud.CloudCompletionPolicy.canReuseApk(record, pending, localHead)) {
                        finishPendingFromExistingBuild(project, pending, record)
                    } else {
                        runDeferredCloudCompletion(project, pending)
                    }
                }
                record.status == CloudBuildStatus.FAILED || record.status == CloudBuildStatus.BLOCKED -> {
                    val message = record.message ?: str(R.string.cloud_build_failed_title)
                    markPendingCloudBuildFailed(project.id, chatId, message, record.blockedReason)
                    markDeferredTurnFinished(project)
                    notifyCompletionOnce(project, chatId, failed = true, taskId = pending.taskId.ifBlank { pending.messageId })
                }
                else -> {
                    // The build was interrupted (process death / app update). Nothing is running
                    // in this process, so the record is inconsistent. Retry only while the
                    // persisted budget lasts: the counter used to be read but never incremented,
                    // so a turn whose build kept dying relaunched a GitHub Actions run on every
                    // app resume, forever.
                    recoverInterruptedCloudBuild(record)
                    val retry = pending.copy(
                        attemptsUsed = pending.attemptsUsed + 1,
                        buildStatus = CloudBuildStatus.PREPARING_REPOSITORY,
                    )
                    if (retry.attemptsUsed <= retry.retryBudget) {
                        cloudStore.savePendingCompletion(retry)
                        if (_state.value.activeChatId == chatId) {
                            _state.update { it.copy(pendingCloudCompletion = retry) }
                        }
                        runDeferredCloudCompletion(project, retry)
                    } else {
                        val message = str(R.string.cloud_unrecoverable_max_attempts)
                        markPendingCloudBuildFailed(
                            project.id,
                            chatId,
                            message,
                            UnrecoverableBuildReason.MAX_ATTEMPTS,
                        )
                        markDeferredTurnFinished(project)
                        notifyCompletionOnce(project, chatId, failed = true, taskId = pending.taskId.ifBlank { pending.messageId })
                    }
                }
            }
        }
    }

    /**
     * Called whenever Orqen returns to the foreground.
     *
     * Re-reads the chat from disk (a build that finished while the screen was detached writes its
     * summary there), then resumes any held completion and re-syncs the APK Build Manager so the
     * UI is current immediately instead of only after leaving and re-entering the project.
     */
    fun onAppForeground() {
        val project = _state.value.activeProject ?: return
        val chatId = _state.value.activeChatId ?: return
        if (!_state.value.isRunning && !_state.value.cloudBuildRunning) {
            val saved = preferences.loadMessages(project.id, chatId)
            val merged = mergePersistedMessages(_state.value.messages, saved)
            if (merged !== _state.value.messages) {
                _state.update { it.copy(messages = merged) }
            }
        }
        resumePendingCloudCompletion()
        syncLatestCloudBuild()
    }

    /**
     * True when this turn must stay Running until the GitHub Actions APK cycle finishes.
     *
     * Deliberately conservative: as soon as "Build with GitHub Actions only" is enabled and the
     * project is an Android project linked to a repository, the final summary, the Completed
     * state AND the Android notification are all held back. Whether a real build is required is
     * decided afterwards by [runDeferredCloudCompletion] from the worktree state.
     *
     * This closes the race that used to notify "task completed" first and only then start a
     * build because of files left uncommitted by an earlier turn — the user saw "done" while the
     * APK was still being downloaded and no summary had been written yet.
     */
    private fun shouldDeferCompletionForCloudBuild(project: Project?): Boolean {
        if ((!cloudStore.buildOnlyEnabled && !_state.value.githubActionsBuildOnly) || project == null) return false
        val root = runCatching { projectWorkspaceRoot(project) }.getOrNull() ?: return false
        if (!_state.value.androidProjectDetected && AndroidWorkflowTemplate.detect(root) == null) return false
        val repository = _state.value.cloudRepository ?: cloudStore.loadRepository(project.id)
        return repository != null
    }

    private fun exportCloudApk(apk: File): String {
        val application = getApplication<Application>()
        val fileName = apk.name
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = application.contentResolver
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                put(
                    android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.os.Environment.DIRECTORY_DOWNLOADS + "/Orqen",
                )
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error(str(R.string.cloud_apk_export_failed))
            try {
                resolver.openOutputStream(uri)?.use { output ->
                    apk.inputStream().use { input -> input.copyTo(output) }
                } ?: error(str(R.string.cloud_apk_export_failed))
                values.clear()
                values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (error: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw error
            }
            return android.os.Environment.DIRECTORY_DOWNLOADS + "/Orqen/" + fileName
        }
        val directory = application.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)
            ?: error(str(R.string.cloud_apk_export_failed))
        directory.mkdirs()
        val destination = File(directory, fileName)
        apk.copyTo(destination, overwrite = true)
        return destination.absolutePath
    }

    fun openCloudRun(url: String) {
        if (!url.startsWith("https://github.com/")) return
        openExternalUrl(url)
    }

    private fun currentCloudApk(): File? {
        val record = _state.value.cloudBuild ?: return null
        val path = record.apkPath ?: return null
        val file = File(path)
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    private suspend fun repairBuildWithAgent(project: Project, prompt: String): Boolean {
        val current = _state.value
        val provider = current.provider
        val history = current.messages.takeLast(8)
        val completion = kotlinx.coroutines.CompletableDeferred<Boolean>()
        autoFixRepairInFlight = true
        activeAutoFixRepairDone = completion
        return try {
            withContext(Dispatchers.Main) {
                _state.update {
                    it.copy(
                        isRunning = true,
                        liveThinking = true,
                        toastMessage = str(R.string.cloud_ai_fixing),
                    )
                }
            }
            val sessionId = activeRuntime().startSession(
                projectId = project.id,
                projectSlug = project.slug,
                projectKind = project.kind,
                prompt = prompt,
                conversationHistory = history,
                provider = provider,
                selectedSkill = null,
            )
            withContext(Dispatchers.Main) {
                _state.update { it.copy(activeSessionId = sessionId) }
            }
            withTimeoutOrNull(30 * 60_000L) { completion.await() } == true
        } catch (cancelled: CancellationException) {
            runCatching { activeRuntime().stopActiveSession() }
            throw cancelled
        } catch (_: Throwable) {
            false
        } finally {
            autoFixRepairInFlight = false
            activeAutoFixRepairDone = null
        }
    }

    /**
     * Publishes any completed Android project when "Build with GitHub Actions only"
     * is enabled and files really changed. Applies to EVERY project (regardless of
     * how it was created) as long as an Android Gradle app module is detected.
     */
    private fun maybeAutoPublishAndroidProject() {
        if (!cloudStore.buildOnlyEnabled) return
        val project = _state.value.activeProject ?: return
        if (cloudBuildJob?.isActive == true || _state.value.isRunning) return
        val root = runCatching { projectWorkspaceRoot(project) }.getOrNull() ?: return
        if (AndroidWorkflowTemplate.detect(root) == null) return
        val repository = _state.value.cloudRepository ?: cloudStore.loadRepository(project.id)
        viewModelScope.launch {
            delay(700)
            if (_state.value.isRunning || cloudBuildJob?.isActive == true) return@launch
            val changed = withContext(Dispatchers.IO) {
                runCatching {
                    workspaceGit.status(root, projectGuestRoot(project)).isNotEmpty()
                }.getOrDefault(false)
            }
            if (changed && cloudBuildJob?.isActive != true && !_state.value.isRunning) {
                if (repository != null) {
                    startCloudBuild(project, repository)
                } else {
                    startCloudBuildOrAskRepository()
                }
            }
        }
    }

    private fun attachCloudBuildResult(
        project: Project,
        record: CloudBuildRecord,
        chatId: String?,
    ): CloudBuildRecord {
        val targetChatId = chatId ?: record.chatId ?: _state.value.activeChatId
        val pending = targetChatId?.let { cloudStore.loadPendingCompletion(project.id, it) }
        val boundMessageId = pending?.messageId ?: record.messageId ?: UUID.randomUUID().toString()
        val withChat = record.copy(chatId = targetChatId, messageId = boundMessageId)
        cloudStore.saveRecord(withChat)
        if (targetChatId.isNullOrBlank()) return withChat
        if (pending?.published == true) return withChat

        val duration = withChat.finishedAtMillis?.let { finish ->
            withChat.startedAtMillis?.let { start -> (finish - start).coerceAtLeast(0L) / 1_000L }
        } ?: 0L
        val fallbackSummary = buildString {
            append(str(R.string.cloud_chat_result_heading))
            append('\n')
            append(str(R.string.cloud_chat_result_project, project.name))
            append('\n')
            append(str(R.string.cloud_chat_result_build, withChat.runNumber ?: 0))
            append('\n')
            append(str(R.string.cloud_chat_result_commit, withChat.headSha?.take(7) ?: "—"))
            append('\n')
            append(str(R.string.cloud_chat_result_size, formatCloudBytes(withChat.apkSizeBytes ?: 0L)))
            append('\n')
            append(str(R.string.cloud_chat_result_duration, formatCloudDuration(duration)))
            append('\n')
            append(str(R.string.cloud_chat_result_time, formatCloudTimestamp(withChat.finishedAtMillis ?: System.currentTimeMillis())))
        }
        val baseText = pending?.summaryText?.takeIf(String::isNotBlank) ?: fallbackSummary
        // Re-compiled after the build so the published summary states the real outcome, the real
        // commit/run, the verified APK fingerprint and every repair round — never a pre-build guess.
        val postBuild = postBuildSection(withChat)
        val finalText = if (!postBuild.isNullOrBlank()) {
            buildString {
                append(baseText)
                append("\n\n")
                append(postBuild)
            }
        } else {
            baseText
        }
        val restoredTelemetry = pending?.turnTelemetryJson?.let { raw ->
            runCatching { com.orqen.harness.intelligence.TurnTelemetry.fromJson(org.json.JSONObject(raw)) }.getOrNull()
        }
        val unifiedMessage = ChatMessage(
            id = boundMessageId,
            fromUser = false,
            text = finalText,
            turnTelemetry = restoredTelemetry,
            cloudBuildResult = null,
        )

        // Persist directly to the target chat even if the user switched chats during build,
        // and prevent duplicate messages or duplicate APK cards via messageId deduplication.
        val isActiveChat = _state.value.activeProject?.id == project.id && _state.value.activeChatId == targetChatId
        if (isActiveChat) {
            _state.update { current ->
                val alreadyExists = current.messages.any { it.id == boundMessageId && it.text.isNotBlank() }
                current.copy(
                    messages = if (alreadyExists) current.messages else current.messages + unifiedMessage,
                    cloudBuild = withChat,
                    pendingCloudCompletion = null,
                )
            }
            persistMessages()
        } else {
            val savedMessages = preferences.loadMessages(project.id, targetChatId)
            val alreadyExists = savedMessages.any { it.id == boundMessageId && it.text.isNotBlank() }
            if (!alreadyExists) {
                preferences.saveMessages(project.id, targetChatId, savedMessages + unifiedMessage)
            }
        }
        cloudStore.clearPendingCompletion(project.id, targetChatId)
        return withChat
    }

    /**
     * Builds the localized labels for the authoritative post-build block.
     *
     * Every sentence comes from a string resource in the language picked in Settings, so the
     * post-build section is never an English fallback and never a hardcoded literal.
     */
    private fun postBuildLabels(): com.orqen.harness.cloud.PostBuildLabels =
        com.orqen.harness.cloud.PostBuildLabels(
            heading = str(R.string.cloud_summary_postbuild_heading),
            runLabel = { str(R.string.cloud_chat_result_build, it) },
            commitLabel = { str(R.string.cloud_chat_result_commit, it) },
            sizeLabel = { str(R.string.cloud_chat_result_size, formatCloudBytes(it)) },
            verifiedLabel = { str(R.string.cloud_summary_postbuild_verified, it) },
            failedLabel = { status -> str(R.string.cloud_summary_postbuild_failed, str(cloudStatusLabel(status))) },
            repairHeading = { str(R.string.cloud_summary_autofix_heading, it) },
        )

    /**
     * Renders the post-build block for a record, in the current UI language.
     *
     * Returns null when the record carries nothing the pre-build text could not already say, so
     * conversational turns are never decorated with an empty "Build" section.
     */
    private fun postBuildSection(record: CloudBuildRecord?): String? =
        com.orqen.harness.cloud.TaskSummaryPolicy.composePostBuildSection(
            record?.let(com.orqen.harness.cloud.TaskSummaryPolicy::factsFrom),
            postBuildLabels(),
        )

    /** Resolves an engine message key to text in the language picked in the app. */
    private fun localizedCloudMessage(message: String?, key: CloudMessageKey?, args: List<String>): String? {
        if (key == null) return message
        return runCatching { str(key.stringRes, *args.toTypedArray()) }.getOrElse { message }
    }

    private fun cloudFailureMessage(outcome: CloudBuildOutcome.Failure): String = when (outcome.reason) {
        UnrecoverableBuildReason.GITHUB_AUTHENTICATION -> str(R.string.cloud_unrecoverable_auth)
        UnrecoverableBuildReason.MISSING_PERMISSIONS -> str(R.string.cloud_unrecoverable_permissions)
        UnrecoverableBuildReason.EXHAUSTED_QUOTA -> str(R.string.cloud_unrecoverable_quota)
        UnrecoverableBuildReason.MISSING_SECRETS -> str(R.string.cloud_unrecoverable_secrets)
        UnrecoverableBuildReason.GITHUB_SERVICE_UNAVAILABLE -> str(R.string.cloud_unrecoverable_service)
        UnrecoverableBuildReason.NETWORK_UNAVAILABLE -> str(R.string.cloud_unrecoverable_network)
        UnrecoverableBuildReason.BUILD_TIMEOUT -> str(R.string.cloud_unrecoverable_timeout)
        UnrecoverableBuildReason.REPEATED_FAILURE -> str(R.string.cloud_unrecoverable_repeated)
        UnrecoverableBuildReason.MAX_ATTEMPTS -> str(R.string.cloud_unrecoverable_max_attempts)
        UnrecoverableBuildReason.CANCELLED -> str(R.string.cloud_cancelled)
        UnrecoverableBuildReason.NON_ACTIONABLE_FAILURE -> outcome.message
    }

    private fun recoverInterruptedCloudBuild(record: CloudBuildRecord): CloudBuildRecord {
        if (!record.status.isActive) return record
        val interrupted = record.copy(
            status = CloudBuildStatus.FAILED,
            message = str(R.string.cloud_interrupted),
            finishedAtMillis = System.currentTimeMillis(),
            updatedAtMillis = System.currentTimeMillis(),
        )
        cloudStore.saveRecord(interrupted)
        return interrupted
    }

    private fun cloudCommitMessage(project: Project): String =
        "feat(android): publish ${project.name} from Orqen"

    private fun cloudStatusToStage(status: CloudBuildStatus): AndroidBuildStage = when (status) {
        CloudBuildStatus.PREPARING_REPOSITORY -> AndroidBuildStage.PREPARING
        CloudBuildStatus.PUSHING_CHANGES -> AndroidBuildStage.PREPARING
        CloudBuildStatus.WAITING_FOR_ACTIONS -> AndroidBuildStage.RESOLVING
        CloudBuildStatus.BUILDING_APK -> AndroidBuildStage.COMPILING
        CloudBuildStatus.RUNNING_TESTS -> AndroidBuildStage.COMPILING
        CloudBuildStatus.DOWNLOADING_APK -> AndroidBuildStage.PACKAGING
        CloudBuildStatus.ANALYZING_ERROR -> AndroidBuildStage.COMPILING
        CloudBuildStatus.AI_FIXING -> AndroidBuildStage.COMPILING
        CloudBuildStatus.SUCCEEDED -> AndroidBuildStage.COMPLETE
        CloudBuildStatus.FAILED, CloudBuildStatus.BLOCKED -> AndroidBuildStage.FAILED
        CloudBuildStatus.IDLE -> AndroidBuildStage.IDLE
    }

    private fun cloudEngine(
        project: Project,
        onProgress: (CloudBuildProgress) -> Unit = {},
    ): CloudBuildEngine = CloudBuildEngine(
        api = cloudGitHubApi,
        tokenProvider = cloudTokenProvider,
        store = cloudStore,
        publisherFactory = { root, guestPath -> ProjectPublisher(root, guestPath, cloudGitRunner()) },
        config = com.orqen.harness.cloud.CloudBuildConfig(maxRepairAttempts = cloudStore.retryBudget),
        onProgress = onProgress,
    )

    private fun cloudGitRunner(): GitRunner = ProcessGitRunner { root, guestPath, arguments, environment ->
        val runtime = installer.installedRuntime()
        val outputFile = File(getApplication<Application>().cacheDir, "orqen-git-${System.nanoTime()}.log")
        try {
            val process = installer.process(
                runtime.proot,
                runtime.rootfs,
                root,
                environment + mapOf("GIT_TERMINAL_PROMPT" to "0"),
                listOf("/usr/bin/git", "--literal-pathspecs", "-c", "core.fsmonitor=false") + arguments,
                guestWorkspacePath = guestPath,
                outputFile = outputFile,
            )
            process.outputStream.close()
            // Bounded: this runner performs fetch/rebase/push. An unbounded `waitFor()` here is
            // what made the agent appear to hang during Git synchronisation.
            val operation = GitOperation.forArguments(arguments)
            val exit = awaitExitBlocking(process, operation.ceilingMillis)
            if (exit == null) {
                runCatching { process.destroyForcibly() }
                awaitExitBlocking(process, TEARDOWN_TIMEOUT_MILLIS)
                val failure = GitFailureClassifier.classify(
                    exitCode = -1,
                    output = sanitizeTerminalOutput(outputFile.readTailText(MAX_PROCESS_OUTPUT_BYTES)),
                    timedOut = true,
                )
                return@ProcessGitRunner GitCommandResult(-1, failure.message + "\n" + failure.detail)
            }
            GitCommandResult(exit, sanitizeTerminalOutput(outputFile.readTailText(MAX_PROCESS_OUTPUT_BYTES)))
        } finally {
            outputFile.delete()
        }
    }

    /**
     * Makes `git push` and `git commit` inside PRoot (for AI agents, terminal, and
     * cloud builds) automatically use the connected GitHub account via `gh auth setup-git`.
     */
    private fun ensureGitHubGitCredentials() {
        if (gitHubCredentialsReady) return
        if (!installer.isGitHubCliInstalled()) return
        val runtime = installer.installedRuntime()
        val output = File(getApplication<Application>().cacheDir, "orqen-gh-setup-${System.nanoTime()}.log")
        val workspace = File(getApplication<Application>().filesDir, "workspaces/github-auth").apply { mkdirs() }
        val login = (_state.value.githubLogin ?: preferences.githubLogin).trim()
        try {
            val setupExit = installer.process(
                runtime.proot,
                runtime.rootfs,
                workspace,
                githubCliEnvironment(),
                listOf(RuntimeInstaller.GITHUB_CLI_GUEST_PATH, "auth", "setup-git"),
                guestWorkspacePath = "/workspace/github-auth",
                outputFile = output,
            ).waitFor()
            if (login.isNotBlank()) {
                val safeLogin = login.replace("'", "")
                installer.process(
                    runtime.proot,
                    runtime.rootfs,
                    workspace,
                    githubCliEnvironment(),
                    listOf(
                        "/bin/sh",
                        "-lc",
                        "git config --global user.name >/dev/null 2>&1 || git config --global user.name '$safeLogin'; " +
                            "git config --global user.email >/dev/null 2>&1 || git config --global user.email '$safeLogin@users.noreply.github.com'",
                    ),
                    guestWorkspacePath = "/workspace/github-auth",
                    outputFile = output,
                ).waitFor()
            }
            if (setupExit == 0) {
                gitHubCredentialsReady = true
            }
        } finally {
            output.delete()
        }
    }

    private fun formatCloudBytes(bytes: Long): String = when {
        bytes >= 1_048_576L -> "%.1f MB".format(bytes / 1_048_576.0)
        bytes >= 1_024L -> "%.1f KB".format(bytes / 1_024.0)
        else -> "$bytes B"
    }

    private fun formatCloudDuration(seconds: Long): String = when {
        seconds >= 3_600L -> "%dh %dm".format(seconds / 3_600L, (seconds % 3_600L) / 60L)
        seconds >= 60L -> "%dm %ds".format(seconds / 60L, seconds % 60L)
        else -> "${seconds}s"
    }

    private fun formatCloudTimestamp(millis: Long): String =
        java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault()).format(java.util.Date(millis))

    fun generateNewGitHubCode() {
        githubAuthProcess?.destroy()
        githubAuthJob?.cancel()
        githubAuthProcess = null
        githubAuthJob = null
        stopGitHubForegroundOperation()
        _state.update {
            it.copy(
                githubAuthStatus = GitHubAuthStatus.DISCONNECTED,
                githubUserCode = null,
                githubVerificationUri = null,
                githubMessage = str(R.string.vm_github_new_code),
            )
        }
        startGitHubLogin()
    }

    fun refreshGitHubRepositories() {
        if (_state.value.githubAuthStatus != GitHubAuthStatus.CONNECTED) return
        if (_state.value.githubRepositoriesLoading) return
        _state.update { it.copy(githubRepositoriesLoading = true, githubMessage = str(R.string.vm_loading_repositories)) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { githubRepositoriesFromCli() } }
            result.onSuccess { repositories ->
                _state.update {
                    it.copy(
                        githubRepositories = repositories,
                        githubRepositoriesLoading = false,
                        githubMessage = plural(R.plurals.vm_repositories_available, repositories.size, repositories.size),
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        githubRepositoriesLoading = false,
                        githubMessage = error.message ?: str(R.string.vm_github_repos_failed),
                    )
                }
            }
        }
    }

    fun disconnectGitHub() {
        if (_state.value.githubAuthStatus == GitHubAuthStatus.STARTING) return
        val login = _state.value.githubLogin
        _state.update { it.copy(githubAuthStatus = GitHubAuthStatus.STARTING, githubMessage = str(R.string.vm_github_signing_out)) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val command = buildList {
                        addAll(listOf("auth", "logout", "--hostname", "github.com"))
                        login?.takeIf(String::isNotBlank)?.let { addAll(listOf("--user", it)) }
                    }
                    val output = runGitHubCli(command)
                    check(output.first == 0) { output.second.lineSequence().lastOrNull { it.isNotBlank() } ?: str(R.string.vm_github_logout_failed) }
                }
            }
            result.onSuccess {
                preferences.githubLogin = ""
                cloudStore.buildOnlyEnabled = false
                cloudTokenProvider.invalidate()
                gitHubCredentialsReady = false
                pendingBuildOnlyAfterConnect = false
                _state.update { it.copy(githubActionsBuildOnly = false, cloudBuildConnectDialogVisible = false) }
                _state.update {
                    it.copy(
                        githubAuthStatus = GitHubAuthStatus.DISCONNECTED,
                        githubLogin = null,
                        githubUserCode = null,
                        githubVerificationUri = null,
                        githubRepositories = emptyList(),
                        githubMessage = str(R.string.vm_signed_out),
                        cloudRepositoryCanPush = false,
                        cloudRepositoryChecking = false,
                    )
                }
            }.onFailure { error ->
                _state.update { it.copy(githubAuthStatus = GitHubAuthStatus.ERROR, githubMessage = error.message ?: str(R.string.vm_sign_out_failed)) }
            }
        }
    }

    private suspend fun refreshGitHubConnection() = withContext(Dispatchers.IO) {
        if (!installer.isGitHubCliInstalled()) return@withContext
        val login = runCatching { githubAccountLogin() }.getOrNull()
        if (login.isNullOrBlank()) {
            preferences.githubLogin = ""
            _state.update { it.copy(githubAuthStatus = GitHubAuthStatus.DISCONNECTED, githubLogin = null) }
        } else {
            preferences.githubLogin = login
            _state.update {
                it.copy(
                    githubAuthStatus = GitHubAuthStatus.CONNECTED,
                    githubLogin = login,
                    githubMessage = str(R.string.vm_github_connected_as, login),
                )
            }
        }
    }

    private fun githubCliEnvironment(): Map<String, String> = mapOf(
        "GH_PROMPT_DISABLED" to "1",
        "GH_NO_UPDATE_NOTIFIER" to "1",
        // Android PRoot has no Secret Service. This keeps the official gh-owned
        // credential in Orqen's private Linux home instead of exporting it.
        "BROWSER" to "/bin/false",
    )

    private fun runGitHubCli(arguments: List<String>): Pair<Int, String> {
        check(installer.isGitHubCliInstalled()) { str(R.string.vm_github_cli_missing) }
        val runtime = installer.installedRuntime()
        val outputFile = File(getApplication<Application>().cacheDir, "github-cli-${System.nanoTime()}.log")
        val workspace = File(getApplication<Application>().filesDir, "workspaces/github-auth").apply { mkdirs() }
        return try {
            val process = installer.process(
                runtime.proot,
                runtime.rootfs,
                workspace,
                githubCliEnvironment(),
                listOf(RuntimeInstaller.GITHUB_CLI_GUEST_PATH) + arguments,
                guestWorkspacePath = "/workspace/github-auth",
                outputFile = outputFile,
            )
            val exit = process.waitFor()
            exit to sanitizeTerminalOutput(outputFile.readTailText(MAX_PROCESS_OUTPUT_BYTES)).trim()
        } finally {
            outputFile.delete()
        }
    }

    private fun githubAccountLogin(): String? {
        val (exit, output) = runGitHubCli(listOf("api", "user", "--jq", ".login"))
        return output.lineSequence().lastOrNull { it.isNotBlank() }?.trim().takeIf { exit == 0 && !it.isNullOrBlank() }
    }

    private fun githubRepositoriesFromCli(): List<GitHubRepository> {
        val endpoint = "user/repos?visibility=all&affiliation=owner,collaborator,organization_member&sort=updated&per_page=100"
        val (exit, output) = runGitHubCli(listOf("api", "--paginate", "--slurp", endpoint))
        check(exit == 0) { output.lineSequence().lastOrNull { it.isNotBlank() } ?: str(R.string.vm_github_repos_failed) }
        val pages = JSONArray(output)
        val repositories = LinkedHashMap<String, GitHubRepository>()
        for (pageIndex in 0 until pages.length()) {
            val page = pages.optJSONArray(pageIndex) ?: continue
            for (index in 0 until page.length()) {
                val item = page.optJSONObject(index) ?: continue
                val fullName = item.optString("full_name").takeIf(String::isNotBlank) ?: continue
                repositories[fullName] = GitHubRepository(
                    fullName = fullName,
                    cloneUrl = item.optString("clone_url", "https://github.com/$fullName.git"),
                    private = item.optBoolean("private"),
                    defaultBranch = item.optString("default_branch", "main"),
                    description = item.optString("description"),
                    updatedAt = item.optString("updated_at"),
                )
            }
        }
        return repositories.values.toList()
    }

    private fun copyToClipboard(label: String, text: String) {
        runCatching {
            val clipboard = getApplication<Application>().getSystemService(android.content.ClipboardManager::class.java)
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        }
    }

    private fun openExternalUrl(url: String) {
        runCatching {
            getApplication<Application>().startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            _state.update { state -> state.copy(toastMessage = str(R.string.vm_browser_open_failed_url)) }
        }
    }

    private fun startGitHubForegroundOperation() {
        ContextCompat.startForegroundService(
            getApplication(),
            Intent(getApplication(), com.orqen.harness.runtime.RuntimeExecutionService::class.java)
                .setAction(com.orqen.harness.runtime.RuntimeExecutionService.ACTION_START)
                .putExtra(com.orqen.harness.runtime.RuntimeExecutionService.EXTRA_PROJECT_NAME, str(R.string.vm_notif_github_signin))
                .putExtra(com.orqen.harness.runtime.RuntimeExecutionService.EXTRA_TITLE, str(R.string.vm_notif_connecting_github))
                .putExtra(com.orqen.harness.runtime.RuntimeExecutionService.EXTRA_CAN_STOP, false),
        )
    }

    private fun stopGitHubForegroundOperation() {
        runCatching {
            getApplication<Application>().startService(
                Intent(getApplication(), com.orqen.harness.runtime.RuntimeExecutionService::class.java)
                    .setAction(com.orqen.harness.runtime.RuntimeExecutionService.ACTION_CANCELLED),
            )
        }.onFailure {
            getApplication<Application>().stopService(
                Intent(getApplication(), com.orqen.harness.runtime.RuntimeExecutionService::class.java),
            )
        }
    }

    fun renameProject(projectId: String, newName: String) {
        val clean = newName.replace(Regex("\\s+"), " ").trim().take(60)
        if (clean.isBlank()) return
        _state.update { current ->
            val projects = current.projects.map { project ->
                if (project.id == projectId) project.copy(name = clean) else project
            }
            val active = current.activeProject?.let { project ->
                if (project.id == projectId) project.copy(name = clean) else project
            }
            current.copy(projects = projects, activeProject = active)
        }
        preferences.saveProjects(_state.value.projects)
    }

    fun deleteProject(projectId: String) {
        val project = _state.value.projects.firstOrNull { it.id == projectId } ?: return
        if (_state.value.activeProject?.id == projectId || _state.value.isRunning || _state.value.projectTerminalRunning || _state.value.androidBuildRunning) return
        _state.update { current -> current.copy(projects = current.projects.filterNot { it.id == projectId }) }
        preferences.saveProjects(_state.value.projects)
        folderMetadataCache.keys.removeAll { it.startsWith("$projectId:") }
        viewModelScope.launch(Dispatchers.IO) {
            val filesDir = getApplication<Application>().filesDir
            File(filesDir, "workspaces/${project.id}").deleteRecursively()
            terminalHistoryFile(project.id).delete()
            androidBuildRecordFile(project.id).delete()
            preferences.deleteProjectChats(project.id)
        }
    }

    private fun detectNestedProjectRoot(project: Project): String? {
        val base = File(getApplication<Application>().filesDir, "workspaces/${project.id}")
        if (!base.isDirectory) return null
        val visible = base.listFiles().orEmpty().filterNot { file ->
            file.name == ".claude" || file.name == ".claude.json"
        }
        val onlyDirectory = visible.singleOrNull()?.takeIf(File::isDirectory) ?: return null
        val containsProjectFiles = onlyDirectory.walkTopDown()
            .maxDepth(2)
            .any { it.isFile && it.name !in setOf(".DS_Store", ".claude.json") }
        return onlyDirectory.name.takeIf { containsProjectFiles && !it.contains("..") }
    }

    fun useSuggestedProjectRoot() {
        val current = _state.value
        val project = current.activeProject ?: return
        val root = current.suggestedProjectRoot ?: return
        if (current.isRunning || current.projectTerminalRunning) return
        val updated = project.copy(rootPath = root)
        configureBridgeRoots(updated.id, updated.rootPath)
        val projects = current.projects.map { if (it.id == updated.id) updated else it }
        val guestRoot = projectGuestRoot(updated)
        preferences.saveProjects(projects)
        saveProjectTerminal(updated.id, guestRoot, current.projectTerminalLines)
        _state.update {
            it.copy(
                projects = projects,
                activeProject = updated,
                suggestedProjectRoot = null,
                projectTerminalCwd = guestRoot,
                changes = emptyList(),
                toastMessage = str(R.string.vm_project_root_set, root),
            )
        }
        refreshProjectFiles()
    }

    fun exportActiveProject(uri: Uri, selection: ExportSelection) {
        val current = _state.value
        val project = current.activeProject ?: return
        if (current.isRunning || current.projectTerminalRunning || current.androidBuildRunning ||
            current.projectExportRunning || current.openedFile?.saving == true
        ) {
            _state.update { it.copy(toastMessage = str(R.string.export_busy)) }
            return
        }
        _state.update { it.copy(projectExportRunning = true) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val root = projectWorkspaceRoot(project)
                    val rootPath = root.canonicalFile.toPath()
                    val output = getApplication<Application>().contentResolver.openOutputStream(uri)
                        ?: error(str(R.string.vm_export_location_failed))
                    output.buffered().use { stream ->
                        ZipOutputStream(stream).use { zip ->
                            zip.putNextEntry(ZipEntry("${project.slug}/"))
                            zip.closeEntry()
                            root.walkTopDown()
                                .onEnter { directory ->
                                    if (directory == root) {
                                        true
                                    } else {
                                        val relative = directory.relativeTo(root).invariantSeparatorsPath
                                        selection.canContainIncluded(relative) &&
                                            !isClaudeRuntimeMetadata(relative) &&
                                            !Files.isSymbolicLink(directory.toPath()) &&
                                            runCatching { directory.canonicalFile.toPath().startsWith(rootPath) }.getOrDefault(false)
                                    }
                                }
                                .drop(1)
                                .filter { file ->
                                    !Files.isSymbolicLink(file.toPath()) &&
                                        runCatching { file.canonicalFile.toPath().startsWith(rootPath) }.getOrDefault(false) &&
                                        !isClaudeRuntimeMetadata(file.relativeTo(root).invariantSeparatorsPath) &&
                                        if (file.isDirectory) {
                                            selection.canContainIncluded(file.relativeTo(root).invariantSeparatorsPath)
                                        } else {
                                            selection.includes(file.relativeTo(root).invariantSeparatorsPath)
                                        }
                                }
                                .forEach { file ->
                                    val relative = file.relativeTo(root).invariantSeparatorsPath
                                    val entryName = "${project.slug}/$relative" + if (file.isDirectory) "/" else ""
                                    zip.putNextEntry(ZipEntry(entryName).apply { time = file.lastModified() })
                                    if (file.isFile) file.inputStream().buffered().use { it.copyTo(zip) }
                                    zip.closeEntry()
                                }
                        }
                    }
                }
            }
            _state.update {
                it.copy(
                    projectExportRunning = false,
                    projectExportSucceededAtMillis = result.getOrNull()?.let { System.currentTimeMillis() },
                    toastMessage = result.fold(
                        onSuccess = { str(R.string.export_success, "${project.slug}.zip") },
                        onFailure = { error -> str(R.string.export_failed, error.message ?: str(R.string.unknown_error)) },
                    ),
                )
            }
        }
    }

    fun createChat() {
        val project = _state.value.activeProject ?: return
        if (_state.value.isRunning) return
        persistMessages()
        val chat = ProjectChat(title = str(R.string.vm_new_chat))
        val chats = listOf(chat) + _state.value.projectChats
        preferences.saveProjectChats(project.id, chats)
        _state.update {
            clearedRunState(it).copy(
                projectChats = chats,
                activeChatId = chat.id,
                chatDraft = "",
                messages = listOf(ChatMessage(fromUser = false, text = "Hi! Tell me what you want to build or change.")),
                liveProcess = emptyList(),
                liveThinking = false,
                taskStartedAtMillis = null,
                taskFinishedAtMillis = null,
                pendingApproval = null,
                pendingAttachments = emptyList(),
            )
        }
    }

    fun switchChat(chatId: String) {
        val current = _state.value
        val project = current.activeProject ?: return
        if (current.isRunning || current.activeChatId == chatId) return
        val chat = current.projectChats.firstOrNull { it.id == chatId } ?: return
        persistMessages()
        val saved = preferences.loadMessages(project.id, chat.id)
        _state.update {
            clearedRunState(it).copy(
                activeChatId = chat.id,
                chatDraft = preferences.loadChatDraft(project.id, chat.id),
                pendingCloudCompletion = cloudStore.loadPendingCompletion(project.id, chat.id),
                messages = saved.ifEmpty { listOf(ChatMessage(fromUser = false, text = "Hi! Tell me what you want to build or change.")) },
                liveProcess = emptyList(),
                liveThinking = false,
                taskStartedAtMillis = null,
                taskFinishedAtMillis = null,
                pendingApproval = null,
                pendingAttachments = emptyList(),
            )
        }
        // Swarm settings are per chat and stay enabled until the user turns them off.
        loadSwarmForChat(chat.id)
    }

    /**
     * Deletes one chat transcript and drops it from the list. When the open chat is the one being
     * removed the newest remaining chat takes over, and a single empty chat is kept if nothing is
     * left so the workspace never ends up without a conversation to type into.
     */
    fun deleteChat(chatId: String) = deleteChats(setOf(chatId))

    /**
     * Bulk variant used by the chat sheet's multi-select and "delete old chats" actions. One
     * replacement chat is created when every chat would otherwise disappear.
     */
    fun deleteChats(chatIds: Set<String>) {
        val current = _state.value
        val project = current.activeProject ?: return
        if (chatIds.isEmpty()) return
        if (current.isRunning) {
            _state.update { it.copy(toastMessage = str(R.string.ws_chat_delete_blocked)) }
            return
        }
        val targets = current.projectChats.filter { it.id in chatIds }
        if (targets.isEmpty()) return
        val remaining = current.projectChats
            .filterNot { it.id in chatIds }
            .sortedByDescending { it.updatedAtMillis }
        val deletingActive = current.activeChatId in chatIds
        val replacement = if (remaining.isEmpty()) ProjectChat(title = str(R.string.vm_new_chat)) else null
        val chats = if (replacement != null) remaining + replacement else remaining
        val nextChat = replacement ?: remaining.first()

        // Save the chat that stays open, but never write the chat that is about to be deleted.
        if (!deletingActive) persistMessages()
        if (deletingActive) {
            draftWriteJob?.cancel()
            draftWriteJob = null
        }
        val welcome = listOf(ChatMessage(fromUser = false, text = "Hi! Tell me what you want to build or change."))
        val nextMessages = if (deletingActive) {
            if (replacement != null) welcome else preferences.loadMessages(project.id, nextChat.id).ifEmpty { welcome }
        } else {
            current.messages
        }
        val nextDraft = if (deletingActive) preferences.loadChatDraft(project.id, nextChat.id) else current.chatDraft

        _state.update {
            // Only the chat that is going away forces this conversation to be dropped; deleting
            // another chat leaves the open one — and its run — exactly as it was.
            val base = if (deletingActive) clearedRunState(it) else it
            base.copy(
                projectChats = chats,
                activeChatId = if (deletingActive) nextChat.id else it.activeChatId,
                messages = nextMessages,
                chatDraft = nextDraft,
                pendingCloudCompletion = if (deletingActive) {
                    cloudStore.loadPendingCompletion(project.id, nextChat.id)
                } else {
                    it.pendingCloudCompletion
                },
                liveProcess = if (deletingActive) emptyList() else it.liveProcess,
                liveThinking = if (deletingActive) false else it.liveThinking,
                taskStartedAtMillis = if (deletingActive) null else it.taskStartedAtMillis,
                taskFinishedAtMillis = if (deletingActive) null else it.taskFinishedAtMillis,
                pendingApproval = if (deletingActive) null else it.pendingApproval,
                pendingAttachments = if (deletingActive) emptyList() else it.pendingAttachments,
                toastMessage = if (targets.size == 1) {
                    str(R.string.ws_chat_deleted)
                } else {
                    str(R.string.ws_chats_deleted, targets.size)
                },
            )
        }
        preferences.saveProjectChats(project.id, _state.value.projectChats)
        targets.forEach { target ->
            preferences.deleteProjectChat(project.id, target.id)
            preferences.clearSwarmConfig(target.id)
            cloudStore.clearPendingCompletion(project.id, target.id)
        }
        if (deletingActive) loadSwarmForChat(nextChat.id)
    }

    /**
     * Deletes chats from a project that is only being browsed (the read-only history screen), where
     * no run is active. Files are never touched, only the transcripts and their index entries.
     */
    fun deleteReadOnlyChat(chatId: String) = deleteReadOnlyChats(setOf(chatId))

    fun deleteReadOnlyChats(chatIds: Set<String>) {
        val current = _state.value
        val project = current.readOnlyProject ?: return
        if (chatIds.isEmpty()) return
        val targets = current.readOnlyProjectChats.filter { it.id in chatIds }
        if (targets.isEmpty()) return
        val remaining = current.readOnlyProjectChats
            .filterNot { it.id in chatIds }
            .sortedByDescending { it.updatedAtMillis }
        val replacement = if (remaining.isEmpty()) ProjectChat(title = str(R.string.vm_new_chat)) else null
        val chats = if (replacement != null) remaining + replacement else remaining
        val activeDeleted = current.readOnlyChatId in chatIds || replacement != null
        val nextChat = if (activeDeleted) chats.first() else chats.firstOrNull { it.id == current.readOnlyChatId } ?: chats.first()
        val nextMessages = if (activeDeleted) {
            if (replacement != null) {
                listOf(ChatMessage(fromUser = false, text = "Hi! Tell me what you want to build or change."))
            } else {
                preferences.loadMessages(project.id, nextChat.id)
            }
        } else {
            current.readOnlyMessages
        }

        preferences.saveProjectChats(project.id, chats)
        targets.forEach { target ->
            preferences.deleteProjectChat(project.id, target.id)
            preferences.clearSwarmConfig(target.id)
            cloudStore.clearPendingCompletion(project.id, target.id)
        }
        _state.update {
            it.copy(
                readOnlyProjectChats = chats,
                readOnlyChatId = if (activeDeleted) nextChat.id else it.readOnlyChatId,
                readOnlyMessages = nextMessages,
                toastMessage = if (targets.size == 1) {
                    str(R.string.ws_chat_deleted)
                } else {
                    str(R.string.ws_chats_deleted, targets.size)
                },
            )
        }
    }

    /** Stores the unsent composer text and writes it to disk so it outlives the process. */
    fun updateChatDraft(text: String) {
        val project = _state.value.activeProject ?: return
        val chatId = _state.value.activeChatId ?: return
        if (_state.value.chatDraft == text) return
        _state.update { it.copy(chatDraft = text) }
        draftWriteJob?.cancel()
        draftWriteJob = viewModelScope.launch(Dispatchers.IO) {
            delay(DRAFT_WRITE_DEBOUNCE_MS)
            preferences.saveChatDraft(project.id, chatId, text)
        }
    }

    /** The prompt was sent, so its draft must not come back the next time the chat opens. */
    private fun clearChatDraft() {
        val project = _state.value.activeProject
        val chatId = _state.value.activeChatId
        _state.update { it.copy(chatDraft = "") }
        if (project == null || chatId == null) return
        draftWriteJob?.cancel()
        draftWriteJob = viewModelScope.launch(Dispatchers.IO) {
            preferences.saveChatDraft(project.id, chatId, "")
        }
    }

    fun refreshProjectFiles() {
        val project = _state.value.activeProject ?: return
        val request = ++workspaceGitRefresh
        _state.update { it.copy(filesLoading = true, workspaceGitStatus = emptyMap()) }
        viewModelScope.launch {
            val (entries, suggestedRoot, androidProjectDetected) = withContext(Dispatchers.IO) {
                Triple(
                    readWorkspaceDirectory(project, ""),
                    if (project.rootPath.isBlank()) detectNestedProjectRoot(project) else null,
                    findAndroidProjectRoot(projectWorkspaceRoot(project)) != null,
                )
            }
            val isGitRepo = withContext(Dispatchers.IO) {
                runCatching { File(projectWorkspaceRoot(project), ".git").exists() }.getOrDefault(false)
            }
            if (_state.value.activeProject?.id == project.id) {
                _state.update {
                    it.copy(
                        workspaceFiles = entries,
                        filesLoading = false,
                        suggestedProjectRoot = suggestedRoot,
                        androidProjectDetected = androidProjectDetected,
                        activeProjectIsGitRepo = isGitRepo,
                    )
                }
                loadMissingFolderCounts(project, entries)
            }
            if (isGitRepo && request == workspaceGitRefresh) {
                val status = withContext(Dispatchers.IO) {
                    runCatching { workspaceGit.status(projectWorkspaceRoot(project), projectGuestRoot(project)) }
                        .getOrDefault(emptyMap())
                }
                if (request == workspaceGitRefresh && _state.value.activeProject?.id == project.id &&
                    _state.value.activeProject?.rootPath == project.rootPath
                ) {
                    _state.update { it.copy(workspaceGitStatus = status) }
                }
            }
        }
    }

    fun reviewWorkspaceGitDiff(path: String) {
        val project = _state.value.activeProject ?: return
        val pending = WorkspaceGitDiff(path)
        _state.update { it.copy(workspaceGitDiff = pending) }
        viewModelScope.launch {
            val diff = withContext(Dispatchers.IO) {
                runCatching {
                    checkNotNull(safeWorkspaceFile(project, path))
                    val folder = projectWorkspaceRoot(project)
                    val guest = projectGuestRoot(project)
                    val status = workspaceGit.status(folder, guest)[path]
                    if (status == null) pending.copy(loading = false)
                    else workspaceGit.diff(folder, guest, path, status)
                }.getOrElse { pending.copy(loading = false, failed = true) }
            }
            if (_state.value.activeProject?.id == project.id && _state.value.workspaceGitDiff === pending) {
                _state.update { it.copy(workspaceGitDiff = diff) }
            }
        }
    }

    fun closeWorkspaceGitDiff() {
        _state.update { it.copy(workspaceGitDiff = null) }
    }

    fun loadProjectDirectory(relativePath: String) {
        val project = _state.value.activeProject ?: return
        val existingEntries = _state.value.workspaceFiles
        viewModelScope.launch {
            val (children, updatedEntries, parentNewestModifiedAt) = withContext(Dispatchers.IO) {
                val loadedChildren = readWorkspaceDirectory(project, relativePath)
                val prefix = relativePath.trim('/').let { if (it.isBlank()) "" else "$it/" }
                val retained = existingEntries.filterNot { entry ->
                    entry.path.startsWith(prefix) && entry.path.removePrefix(prefix).let { !it.contains('/') }
                }
                val parentNewest = safeWorkspaceDirectory(project, relativePath)?.let(::newestModifiedAt)
                val sorted = sortWorkspaceEntries((retained + loadedChildren).distinctBy { it.path }).map { entry ->
                    if (entry.path == relativePath) {
                        entry.copy(
                            childCount = loadedChildren.size,
                            modifiedAtMillis = parentNewest ?: entry.modifiedAtMillis,
                        )
                    } else {
                        entry
                    }
                }
                Triple(loadedChildren, sorted, parentNewest)
            }
            if (_state.value.activeProject?.id != project.id) return@launch
            _state.update { current -> current.copy(workspaceFiles = updatedEntries) }
            updateFolderMetadata(project, relativePath, children.size, parentNewestModifiedAt)
            loadMissingFolderCounts(project, children)
        }
    }

    fun openFile(entry: WorkspaceEntry) {
        if (entry.isDirectory) return
        val project = _state.value.activeProject ?: return
        _state.update { it.copy(openedFile = OpenedFileState(path = entry.path)) }
        loadOpenedFile(project, entry.path)
    }

    private fun loadOpenedFile(project: Project, path: String, targetLine: Int? = null, targetColumn: Int? = null) {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val file = safeWorkspaceFile(project, path)
                    ?: return@withContext OpenedFileState(path = path, loading = false, readOnlyReason = FileReadOnlyReason.UNSAFE)
                runCatching {
                    val tooLarge = file.length() > MAX_EDITABLE_FILE_BYTES
                    val bytes = if (tooLarge) file.readHeadBytes(MAX_EDITABLE_FILE_BYTES.toInt()) else file.readBytes()
                    if (bytes.any { it == 0.toByte() }) {
                        OpenedFileState(path = path, loading = false, readOnlyReason = FileReadOnlyReason.BINARY)
                    } else {
                        val decoder = Charsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                        val decoded = runCatching { decoder.decode(ByteBuffer.wrap(bytes)).toString() }.getOrNull()
                        if (decoded == null) {
                            OpenedFileState(path = path, loading = false, readOnlyReason = FileReadOnlyReason.INVALID_UTF8)
                        } else {
                            val content = if (tooLarge) decoded + "\n\n…" else decoded
                            OpenedFileState(
                                path = path,
                                content = content,
                                draft = content,
                                loading = false,
                                readOnlyReason = FileReadOnlyReason.TOO_LARGE.takeIf { tooLarge },
                                originalFingerprint = if (tooLarge) null else fingerprint(file),
                                lineEnding = if (decoded.contains("\r\n")) "\r\n" else "\n",
                                hadTrailingNewline = decoded.endsWith("\n") || decoded.endsWith("\r"),
                            )
                        }
                    }
                }.getOrElse {
                    OpenedFileState(path = path, loading = false, readOnlyReason = FileReadOnlyReason.READ_ERROR)
                }
            }
            if (_state.value.openedFile?.path == path) {
                _state.update { it.copy(openedFile = loaded.copy(targetLine = targetLine, targetColumn = targetColumn)) }
            }
        }
    }

    fun closeFile() {
        _state.update { it.copy(openedFile = null) }
    }

    fun beginFileEdit() {
        val current = _state.value
        val opened = current.openedFile ?: return
        if (opened.loading || opened.readOnlyReason != null || opened.content == null ||
            current.isRunning || current.projectTerminalRunning || current.androidBuildRunning
        ) return
        _state.update { it.copy(openedFile = opened.copy(editing = true, draft = opened.content, dirty = false, conflict = false)) }
    }

    fun updateFileDraft(value: String) {
        val opened = _state.value.openedFile ?: return
        if (!opened.editing || opened.saving) return
        _state.update { it.copy(openedFile = opened.copy(draft = value, dirty = value != opened.content, conflict = false)) }
    }

    fun cancelFileEdit() {
        val opened = _state.value.openedFile ?: return
        _state.update { it.copy(openedFile = opened.copy(editing = false, draft = opened.content.orEmpty(), dirty = false, conflict = false)) }
    }

    fun reloadOpenedFile() {
        val project = _state.value.activeProject ?: return
        val path = _state.value.openedFile?.path ?: return
        _state.update { it.copy(openedFile = OpenedFileState(path = path)) }
        loadOpenedFile(project, path)
    }

    fun dismissFileConflict() {
        val opened = _state.value.openedFile ?: return
        _state.update { it.copy(openedFile = opened.copy(conflict = false, saving = false)) }
    }

    fun saveOpenedFile() {
        val current = _state.value
        val project = current.activeProject ?: return
        val opened = current.openedFile ?: return
        if (!opened.editing || opened.saving || !opened.dirty || current.isRunning ||
            current.projectTerminalRunning || current.androidBuildRunning
        ) return
        _state.update { it.copy(openedFile = opened.copy(saving = true, conflict = false)) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val file = safeWorkspaceFile(project, opened.path) ?: error("unsafe_path")
                    if (opened.originalFingerprint == null || fingerprint(file) != opened.originalFingerprint) {
                        return@runCatching false
                    }
                    var normalized = opened.draft.replace("\r\n", "\n").replace('\r', '\n')
                    normalized = normalized.trimEnd('\n') + if (opened.hadTrailingNewline) "\n" else ""
                    if (opened.lineEnding == "\r\n") normalized = normalized.replace("\n", "\r\n")
                    val temporary = File(file.parentFile, ".${file.name}.${UUID.randomUUID()}.tmp")
                    try {
                        temporary.writeText(normalized, Charsets.UTF_8)
                        if (file.canExecute()) temporary.setExecutable(true, false)
                        runCatching {
                            Files.move(
                                temporary.toPath(), file.toPath(),
                                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                            )
                        }.getOrElse {
                            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                        }
                    } finally {
                        temporary.delete()
                    }
                    true
                }
            }
            when {
                result.getOrNull() == false -> _state.update {
                    it.copy(openedFile = it.openedFile?.copy(saving = false, conflict = true))
                }
                result.isSuccess -> {
                    // Mark the file and every folder above it as changed right now, so the panel
                    // turns green in the same frame the save lands instead of waiting for the
                    // rescan below.
                    markWorkspaceChanged(project.id, listOf(opened.path), System.currentTimeMillis())
                    _state.update { it.copy(toastMessage = str(R.string.file_saved)) }
                    invalidateFolderMetadata(project.id, listOf(opened.path))
                    refreshProjectFiles()
                    loadOpenedFile(project, opened.path)
                }
                else -> _state.update {
                    it.copy(
                        openedFile = it.openedFile?.copy(saving = false),
                        toastMessage = str(R.string.file_save_failed),
                    )
                }
            }
        }
    }


    private fun readWorkspaceDirectory(project: Project, relativePath: String): List<WorkspaceEntry> {
        val root = projectWorkspaceRoot(project)
        if (!root.isDirectory) return emptyList()
        val rootPath = root.canonicalFile.toPath()
        val directory = if (relativePath.isBlank()) root else File(root, relativePath)
        if (!directory.isDirectory || Files.isSymbolicLink(directory.toPath()) ||
            !runCatching { directory.canonicalFile.toPath().startsWith(rootPath) }.getOrDefault(false)
        ) return emptyList()
        fun isVisibleSafeEntry(file: File): Boolean {
            val relative = file.relativeTo(root).invariantSeparatorsPath
            return !isClaudeRuntimeMetadata(relative) &&
                !Files.isSymbolicLink(file.toPath()) &&
                runCatching { file.canonicalFile.toPath().startsWith(rootPath) }.getOrDefault(false)
        }
        // Folders aggregate the newest change below them, but that aggregate only lives in the
        // cache. When the cache entry was just invalidated by a save, re-reading the folder's own
        // mtime would briefly show the folder as stale (red) until the rescan lands. Keeping the
        // last value the list already displayed avoids that flash; the rescan still overwrites it
        // with the real newest timestamp a moment later.
        val previousTimes = if (_state.value.activeProject?.id == project.id) {
            _state.value.workspaceFiles.associate { it.path to it.modifiedAtMillis }
        } else {
            emptyMap()
        }
        return directory.listFiles().orEmpty()
            .asSequence()
            .filter(::isVisibleSafeEntry)
            .map { file ->
                val relative = file.relativeTo(root).invariantSeparatorsPath
                val cached = if (file.isDirectory) {
                    folderMetadataCache[folderMetadataKey(project.id, relative)]
                        ?.takeIf { it.modifiedAtMillis == file.lastModified() }
                } else {
                    null
                }
                WorkspaceEntry(
                    path = relative,
                    name = file.name,
                    isDirectory = file.isDirectory,
                    depth = relative.count { it == '/' },
                    sizeBytes = if (file.isFile) file.length() else 0,
                    childCount = cached?.childCount,
                    // A folder's own mtime only moves when entries are added or removed, so fall
                    // back to the deepest change the cached scan already found.
                    modifiedAtMillis = cached?.newestModifiedAtMillis
                        ?: if (file.isDirectory) {
                            maxOf(file.lastModified(), previousTimes[relative] ?: 0L)
                        } else {
                            file.lastModified()
                        },
                )
            }
            .sortedWith(com.orqen.harness.model.WorkspaceEntryOrder.siblingComparator)
            .toList()
    }

    private fun loadMissingFolderCounts(project: Project, entries: List<WorkspaceEntry>) {
        entries.asSequence()
            .filter { it.isDirectory && it.childCount == null && !isDeferredMetadataPath(it.path) }
            .forEach { entry ->
                val key = folderMetadataKey(project.id, entry.path)
                if (!folderCountsInFlight.add(key)) return@forEach
                viewModelScope.launch {
                    val metadata = withContext(Dispatchers.IO) {
                        val directory = safeWorkspaceDirectory(project, entry.path)
                        directory?.let {
                            FolderMetadata(
                                modifiedAtMillis = it.lastModified(),
                                childCount = countVisibleChildren(project, it),
                                newestModifiedAtMillis = newestModifiedAt(it),
                            )
                        }
                    }
                    folderCountsInFlight.remove(key)
                    if (metadata == null || _state.value.activeProject?.id != project.id) return@launch
                    folderMetadataCache[key] = metadata
                    _state.update { current ->
                        current.copy(
                            workspaceFiles = current.workspaceFiles.map { item ->
                                if (item.path == entry.path) {
                                    item.copy(
                                        childCount = metadata.childCount,
                                        modifiedAtMillis = metadata.newestModifiedAtMillis,
                                    )
                                } else {
                                    item
                                }
                            },
                        )
                    }
                }
            }
    }

    private fun updateFolderMetadata(
        project: Project,
        relativePath: String,
        count: Int,
        newestModifiedAtMillis: Long? = null,
    ): Long? {
        val directory = safeWorkspaceDirectory(project, relativePath) ?: return null
        val newest = newestModifiedAtMillis ?: newestModifiedAt(directory)
        folderMetadataCache[folderMetadataKey(project.id, relativePath)] = FolderMetadata(
            modifiedAtMillis = directory.lastModified(),
            childCount = count,
            newestModifiedAtMillis = newest,
        )
        return newest
    }

    /**
     * Newest mtime anywhere below [directory]. Bounded so a huge tree (a browser bundle, a Rust
     * target folder) cannot stall the refresh: the scan stops after [FOLDER_SCAN_BUDGET] entries
     * and [FOLDER_SCAN_MAX_DEPTH] levels, which is enough to answer "was this touched recently?".
     */
    private fun newestModifiedAt(directory: File): Long {
        val remaining = intArrayOf(FOLDER_SCAN_BUDGET)
        fun scan(current: File, depth: Int): Long {
            var newest = current.lastModified()
            if (depth >= FOLDER_SCAN_MAX_DEPTH) return newest
            current.listFiles().orEmpty().forEach { child ->
                if (remaining[0] <= 0) return newest
                remaining[0]--
                if (child.name in DEFERRED_FOLDER_METADATA_NAMES) return@forEach
                if (Files.isSymbolicLink(child.toPath())) return@forEach
                newest = maxOf(newest, child.lastModified())
                if (child.isDirectory) newest = maxOf(newest, scan(child, depth + 1))
            }
            return newest
        }
        return runCatching { scan(directory, 0) }.getOrDefault(directory.lastModified())
    }


    private fun countVisibleChildren(project: Project, directory: File): Int {
        val root = projectWorkspaceRoot(project).canonicalFile.toPath()
        return directory.listFiles().orEmpty().count { file ->
            val relative = runCatching { file.relativeTo(projectWorkspaceRoot(project)).invariantSeparatorsPath }
                .getOrNull() ?: return@count false
            !isClaudeRuntimeMetadata(relative) &&
                !Files.isSymbolicLink(file.toPath()) &&
                runCatching { file.canonicalFile.toPath().startsWith(root) }.getOrDefault(false)
        }
    }

    private fun safeWorkspaceDirectory(project: Project, relativePath: String): File? {
        val root = projectWorkspaceRoot(project).canonicalFile
        if (relativePath.isBlank()) return root.takeIf(File::isDirectory)
        return safeWorkspacePath(project, relativePath)?.takeIf(File::isDirectory)
    }

    private fun folderMetadataKey(projectId: String, path: String): String = "$projectId:${path.trim('/')}"

    /**
     * Stamps [paths] — and every folder above them — with a fresh change time, so the file panel
     * shows "อัปเดตล่าสุด เมื่อสักครู่" the moment a save lands. The rescan that follows replaces the
     * optimistic value with the real newest mtime found on disk.
     */
    private fun markWorkspaceChanged(projectId: String, paths: List<String>, changedAtMillis: Long) {
        if (paths.isEmpty()) return
        val changed = paths.map { it.replace('\\', '/').trim('/') }.toSet()
        val ancestors = HashSet<String>()
        changed.forEach { path ->
            var current = path
            while (true) {
                val parent = current.substringBeforeLast('/', "")
                ancestors += parent
                if (parent.isEmpty()) break
                current = parent
            }
        }
        _state.update { current ->
            if (current.activeProject?.id != projectId) return@update current
            current.copy(
                workspaceFiles = current.workspaceFiles.map { entry ->
                    val touched = entry.path in changed || (entry.isDirectory && entry.path in ancestors)
                    if (touched) entry.copy(modifiedAtMillis = maxOf(entry.modifiedAtMillis, changedAtMillis)) else entry
                },
            )
        }
    }

    private fun invalidateFolderMetadata(projectId: String, paths: List<String>) {
        paths.forEach { changedPath ->
            var normalized = changedPath.trim('/')
            // Every ancestor folder aggregates the newest change below it, so all of them (not
            // just the direct parent) have to be rescanned after an edit.
            folderMetadataCache.remove(folderMetadataKey(projectId, normalized))
            while (true) {
                val parent = normalized.substringBeforeLast('/', "")
                folderMetadataCache.remove(folderMetadataKey(projectId, parent))
                if (parent.isEmpty()) break
                normalized = parent
            }
        }
    }

    private fun isDeferredMetadataPath(path: String): Boolean {
        val segments = path.split('/')
        return segments.any { it in DEFERRED_FOLDER_METADATA_NAMES }
    }

    private fun sortWorkspaceEntries(entries: List<WorkspaceEntry>): List<WorkspaceEntry> =
        com.orqen.harness.model.WorkspaceEntryOrder.sortTree(entries)

    private fun isClaudeRuntimeMetadata(relativePath: String): Boolean {
        return relativePath == ".claude" ||
            relativePath == ".claude.json" ||
            relativePath.startsWith(".claude/")
    }

    private fun safeWorkspaceFile(project: Project, relativePath: String): File? {
        if (relativePath.isBlank() || isClaudeRuntimeMetadata(relativePath)) return null
        val root = projectWorkspaceRoot(project).canonicalFile
        var cursor = root
        for (segment in relativePath.replace('\\', '/').split('/')) {
            if (segment.isBlank() || segment == "." || segment == "..") return null
            cursor = File(cursor, segment)
            if (Files.isSymbolicLink(cursor.toPath())) return null
        }
        val canonical = runCatching { cursor.canonicalFile }.getOrNull() ?: return null
        return canonical.takeIf { it.toPath().startsWith(root.toPath()) && it.isFile }
    }

    private fun fingerprint(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // ---- Manual file management (Files tab) ----

    /** Resolves a workspace path (file or folder) inside the project root, rejecting symlinks and traversal. */
    private fun safeWorkspacePath(project: Project, relativePath: String): File? {
        val root = projectWorkspaceRoot(project).canonicalFile
        val clean = relativePath.replace('\\', '/').trim('/')
        if (clean.isBlank()) return root
        if (isClaudeRuntimeMetadata(clean)) return null
        var cursor = root
        for (segment in clean.split('/')) {
            if (segment.isBlank() || segment == "." || segment == "..") return null
            cursor = File(cursor, segment)
            if (Files.isSymbolicLink(cursor.toPath())) return null
        }
        val canonical = runCatching { cursor.canonicalFile }.getOrNull() ?: return null
        return canonical.takeIf { it.toPath().startsWith(root.toPath()) }
    }

    private fun isValidEntryName(name: String): Boolean =
        name.isNotBlank() && name != "." && name != ".." && name.length <= 255 &&
            name.none { it == '/' || it == '\\' || it == '\u0000' } &&
            !isClaudeRuntimeMetadata(name)

    private fun fileOpsBlocked(): Boolean {
        val current = _state.value
        val busy = current.isRunning || current.projectTerminalRunning || current.androidBuildRunning ||
            current.projectExportRunning
        if (busy) _state.update { it.copy(toastMessage = str(R.string.fm_busy)) }
        return busy
    }

    private fun parentPathOf(path: String): String = path.trim('/').substringBeforeLast('/', "")

    private fun childPath(parent: String, name: String): String =
        parent.trim('/').let { if (it.isBlank()) name else "$it/$name" }

    /** Reloads one folder after a change; drops stale entries under a removed path first. */
    private fun reloadWorkspaceFolder(project: Project, parent: String, removedPath: String? = null) {
        invalidateFolderMetadata(project.id, listOfNotNull(parent, removedPath))
        if (removedPath != null) {
            _state.update { current ->
                current.copy(
                    workspaceFiles = current.workspaceFiles.filterNot {
                        it.path == removedPath || it.path.startsWith("$removedPath/")
                    },
                )
            }
        }
        loadProjectDirectory(parent)
        if (parent.isNotBlank()) {
            val grandParent = parentPathOf(parent)
            invalidateFolderMetadata(project.id, listOf(grandParent))
            loadProjectDirectory(grandParent)
        }
    }

    private fun runFileOperation(
        project: Project,
        reloadParent: String,
        removedPath: String? = null,
        operation: () -> String,
    ) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(operation) }
            if (_state.value.activeProject?.id != project.id) return@launch
            result
                .onSuccess { message -> _state.update { it.copy(toastMessage = message) } }
                .onFailure { error ->
                    _state.update {
                        it.copy(toastMessage = str(R.string.fm_failed, error.message ?: str(R.string.vm_unknown_error)))
                    }
                }
            reloadWorkspaceFolder(project, reloadParent, removedPath.takeIf { result.isSuccess })
        }
    }

    fun createWorkspaceEntry(parentPath: String, name: String, isDirectory: Boolean) {
        val project = _state.value.activeProject ?: return
        val trimmed = name.trim()
        if (!isValidEntryName(trimmed)) {
            _state.update { it.copy(toastMessage = str(R.string.fm_invalid_name)) }
            return
        }
        if (fileOpsBlocked()) return
        runFileOperation(project, parentPath) {
            val parent = safeWorkspacePath(project, parentPath)?.takeIf(File::isDirectory)
                ?: error(str(R.string.fm_protected))
            val target = File(parent, trimmed)
            check(!target.exists()) { str(R.string.fm_exists, trimmed) }
            val created = if (isDirectory) target.mkdir() else target.createNewFile()
            check(created) { str(R.string.fm_protected) }
            str(R.string.fm_created, trimmed)
        }
    }

    fun renameWorkspaceEntry(path: String, newName: String) {
        val project = _state.value.activeProject ?: return
        val trimmed = newName.trim()
        if (!isValidEntryName(trimmed)) {
            _state.update { it.copy(toastMessage = str(R.string.fm_invalid_name)) }
            return
        }
        if (trimmed == path.substringAfterLast('/')) return
        if (fileOpsBlocked()) return
        val parentPath = parentPathOf(path)
        runFileOperation(project, parentPath, removedPath = path) {
            val source = safeWorkspacePath(project, path)?.takeIf { it.exists() && path.isNotBlank() }
                ?: error(str(R.string.fm_protected))
            val target = File(source.parentFile, trimmed)
            // Allow case-only renames on case-insensitive storage.
            check(!target.exists() || target.canonicalPath.equals(source.canonicalPath, ignoreCase = true)) {
                str(R.string.fm_exists, trimmed)
            }
            Files.move(source.toPath(), target.toPath())
            str(R.string.fm_renamed, trimmed)
        }
    }

    fun deleteWorkspaceEntry(path: String) {
        val project = _state.value.activeProject ?: return
        if (path.isBlank() || fileOpsBlocked()) return
        val name = path.substringAfterLast('/')
        runFileOperation(project, parentPathOf(path), removedPath = path) {
            val target = safeWorkspacePath(project, path)?.takeIf(File::exists) ?: error(str(R.string.fm_protected))
            check(target != projectWorkspaceRoot(project).canonicalFile) { str(R.string.fm_protected) }
            // deleteRecursively does not follow symlinks out of the folder; it deletes the link itself.
            check(target.deleteRecursively()) { str(R.string.fm_protected) }
            str(R.string.fm_deleted, name)
        }
    }

    fun uploadToWorkspace(parentPath: String, uris: List<Uri>) {
        val project = _state.value.activeProject ?: return
        if (uris.isEmpty() || fileOpsBlocked()) return
        val resolver = getApplication<Application>().contentResolver
        runFileOperation(project, parentPath) {
            val parent = safeWorkspacePath(project, parentPath)?.takeIf(File::isDirectory)
                ?: error(str(R.string.fm_protected))
            var uploaded = 0
            uris.forEach { uri ->
                var displayName = "upload"
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }
                            ?.let { displayName = cursor.getString(it) ?: displayName }
                    }
                }
                val safeName = sanitizeAttachmentName(displayName)
                val stem = safeName.substringBeforeLast('.', safeName)
                val extension = safeName.substringAfterLast('.', "").let { if (it.isBlank()) "" else ".$it" }
                var destination = File(parent, safeName)
                var suffix = 2
                while (destination.exists()) destination = File(parent, "$stem-${suffix++}$extension")
                var copied = 0L
                // Uploads stream straight to disk, so the only real limit is free storage.
                val uploadLimit = (parent.usableSpace * 8L / 10L).coerceAtMost(MAX_UPLOAD_BYTES)
                val uploadLimitText = android.text.format.Formatter.formatShortFileSize(getApplication(), uploadLimit)
                try {
                    resolver.openInputStream(uri)?.buffered()?.use { input ->
                        destination.outputStream().buffered().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                copied += count
                                check(copied <= uploadLimit) { str(R.string.fm_too_large, displayName, uploadLimitText) }
                                output.write(buffer, 0, count)
                            }
                        }
                    } ?: error(str(R.string.vm_read_named_failed, displayName))
                } catch (error: Throwable) {
                    destination.delete()
                    throw error
                }
                uploaded++
            }
            AppStrings.context(getApplication()).resources.getQuantityString(R.plurals.fm_uploaded, uploaded, uploaded)
        }
    }

    internal fun reaTarget(path: String): com.orqen.harness.network.ReaTarget? {
        val project = _state.value.activeProject ?: return null
        val file = safeWorkspaceFile(project, path) ?: return null
        val app = getApplication<Application>()
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        return com.orqen.harness.network.ReaTarget(uri, file.name)
    }

    fun shareWorkspaceFile(path: String) {
        val project = _state.value.activeProject ?: return
        runCatching {
            val file = safeWorkspaceFile(project, path) ?: error(str(R.string.fm_protected))
            val app = getApplication<Application>()
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
            val mimeType = android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(file.extension.lowercase())
                ?: "application/octet-stream"
            app.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }, str(R.string.fm_share_title, file.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { error ->
            _state.update { it.copy(toastMessage = str(R.string.fm_failed, error.message ?: str(R.string.vm_unknown_error))) }
        }
    }

    fun saveWorkspaceFileCopy(path: String, destination: Uri) {
        val project = _state.value.activeProject ?: return
        val resolver = getApplication<Application>().contentResolver
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val file = safeWorkspaceFile(project, path) ?: error(str(R.string.fm_protected))
                    resolver.openOutputStream(destination, "wt")?.use { output ->
                        file.inputStream().buffered().use { it.copyTo(output) }
                    } ?: error(str(R.string.fm_protected))
                    file.name
                }
            }
            _state.update {
                it.copy(
                    toastMessage = result.fold(
                        onSuccess = { name -> str(R.string.fm_saved_copy, name) },
                        onFailure = { error -> str(R.string.fm_failed, error.message ?: str(R.string.vm_unknown_error)) },
                    ),
                )
            }
        }
    }

    fun addChatAttachments(uris: List<Uri>) {
        val current = _state.value
        val project = current.activeProject ?: return
        val chatId = current.activeChatId ?: return
        if (uris.isEmpty()) return
        val remaining = (MAX_ATTACHMENTS_PER_MESSAGE - current.pendingAttachments.size).coerceAtLeast(0)
        if (remaining == 0) {
            _state.update { it.copy(toastMessage = str(R.string.vm_max_attachments, MAX_ATTACHMENTS_PER_MESSAGE)) }
            return
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val added = mutableListOf<ChatAttachment>()
                val errors = mutableListOf<String>()
                uris.take(remaining).forEach { uri ->
                    runCatching { copyChatAttachment(project, chatId, uri) }
                        .onSuccess(added::add)
                        .onFailure { errors += (it.message ?: str(R.string.vm_attach_failed)) }
                }
                added to errors
            }
            val (added, errors) = result
            _state.update { state ->
                state.copy(
                    pendingAttachments = state.pendingAttachments + added,
                    toastMessage = errors.firstOrNull() ?: if (uris.size > remaining) plural(R.plurals.vm_more_files_can_be_added, remaining, remaining) else null,
                )
            }
            if (added.isNotEmpty()) refreshProjectFiles()
        }
    }

    fun removePendingAttachment(attachmentId: String) {
        val current = _state.value
        val project = current.activeProject ?: return
        val attachment = current.pendingAttachments.firstOrNull { it.id == attachmentId } ?: return
        _state.update { it.copy(pendingAttachments = it.pendingAttachments.filterNot { item -> item.id == attachmentId }) }
        viewModelScope.launch(Dispatchers.IO) {
            val root = projectWorkspaceRoot(project)
            val file = File(root, attachment.relativePath).canonicalFile
            if (file.toPath().startsWith(root.canonicalFile.toPath())) file.delete()
        }
    }

    fun openChatAttachment(attachment: ChatAttachment) {
        val project = _state.value.activeProject ?: return
        runCatching {
            val root = projectWorkspaceRoot(project).canonicalFile
            val file = File(root, attachment.relativePath).canonicalFile
            require(file.isFile && file.toPath().startsWith(root.toPath())) { str(R.string.vm_attachment_unavailable) }
            val app = getApplication<Application>()
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, attachment.mimeType.ifBlank { "application/octet-stream" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(intent)
        }.onFailure { error ->
            _state.update { it.copy(toastMessage = error.message ?: str(R.string.vm_no_app_for_attachment)) }
        }
    }

    private fun copyChatAttachment(project: Project, chatId: String, uri: Uri): ChatAttachment {
        val resolver = getApplication<Application>().contentResolver
        var displayName = "attachment"
        var declaredSize = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { displayName = cursor.getString(it) ?: displayName }
                cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { declaredSize = cursor.getLong(it) }
            }
        }
        val mimeType = resolver.getType(uri).orEmpty().ifBlank { "application/octet-stream" }
        val extension = displayName.substringAfterLast('.', "").lowercase()
        val supportedTextExtensions = setOf(
            "txt", "md", "markdown", "json", "jsonl", "csv", "tsv", "xml", "yaml", "yml", "log",
            "kt", "kts", "java", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx", "html", "htm",
            "css", "scss", "sass", "less", "c", "cc", "cpp", "h", "hpp", "sh", "bash", "zsh",
            "gradle", "properties", "toml", "ini", "conf", "sql",
        )
        val supported = mimeType.startsWith("image/") ||
            mimeType.startsWith("text/") || mimeType == "application/json" || mimeType == "application/xml" ||
            mimeType.endsWith("+json") || mimeType.endsWith("+xml") || extension in supportedTextExtensions
        require(supported) { str(R.string.vm_attachment_unsupported_type) }
        require(declaredSize <= MAX_ATTACHMENT_BYTES || declaredSize < 0) { str(R.string.vm_attachment_too_large, displayName) }
        val safeName = sanitizeAttachmentName(displayName)
        val root = projectWorkspaceRoot(project).canonicalFile
        val folder = File(root, "attachments/$chatId").apply { mkdirs() }.canonicalFile
        require(folder.toPath().startsWith(root.toPath())) { str(R.string.vm_unsafe_attachment_folder) }
        val stem = safeName.substringBeforeLast('.', safeName)
        val safeExtension = safeName.substringAfterLast('.', "").let { if (it.isBlank()) "" else ".$it" }
        var destination = File(folder, safeName)
        var suffix = 2
        while (destination.exists()) destination = File(folder, "$stem-${suffix++}$safeExtension")
        var copied = 0L
        try {
            resolver.openInputStream(uri)?.buffered()?.use { input ->
                destination.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        require(copied <= MAX_ATTACHMENT_BYTES) { str(R.string.vm_attachment_too_large, displayName) }
                        output.write(buffer, 0, count)
                    }
                }
            } ?: error(str(R.string.vm_read_named_failed, displayName))
        } catch (error: Throwable) {
            destination.delete()
            throw error
        }
        return ChatAttachment(
            displayName = displayName.take(120),
            relativePath = destination.relativeTo(root).invariantSeparatorsPath,
            mimeType = mimeType,
            sizeBytes = copied,
        )
    }

    private fun sanitizeAttachmentName(name: String): String {
        val clean = name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().trim('.').take(100)
        return clean.ifBlank { "attachment-${UUID.randomUUID().toString().take(8)}" }
    }

    fun sendPrompt(prompt: String, selectedSkill: String?) {
        val project = state.value.activeProject ?: return
        if (_state.value.agentKind == AgentKind.ANTIGRAVITY && _state.value.agentUpdating == AgentKind.ANTIGRAVITY) {
            _state.update { it.copy(toastMessage = it.agentUpdateMessage) }
            return
        }
        if (_state.value.agentKind == AgentKind.ANTIGRAVITY &&
            _state.value.antigravityAuth.status != AntigravityAuthStatus.SIGNED_IN) {
            _state.update { it.copy(toastMessage = str(R.string.vm_antigravity_signin_before_task)) }
            return
        }
        if (_state.value.agentKind == AgentKind.DEEPSEEK_HARNESS && _state.value.provider.kind == ProviderKind.CLAUDE) {
            _state.update { it.copy(toastMessage = str(R.string.vm_dsh_claude_unsupported)) }
            return
        }
        val attachments = state.value.pendingAttachments
        if (prompt.isBlank() && attachments.isEmpty()) return
        // The typed text is being consumed, so its draft must not be restored later.
        clearChatDraft()
        if (state.value.isRunning || state.value.androidBuildRunning) {
            // Files still need a real turn of their own, so they keep the follow-up queue.
            // Plain text is folded into the running task instead, which is what the user means
            // by "add this as well".
            if (attachments.isEmpty() && prompt.isNotBlank() && state.value.isRunning) {
                interjectPrompt(prompt)
            } else {
                queueFollowUp(project, prompt, attachments, selectedSkill)
            }
            return
        }
        if (state.value.projectTerminalRunning) {
            _state.update { it.copy(toastMessage = str(R.string.an_wait_terminal_then_send)) }
            return
        }
        // Swarms mode for this chat hands the request to the team first; the merged lead brief is
        // then executed by the normal single-agent runtime, so files really change.
        val swarm = state.value.swarmConfig
        if (swarm.isRunnable && swarm.chatId == state.value.activeChatId) {
            startSwarmPrompt(project, prompt, attachments, selectedSkill, swarm)
            return
        }
        startPrompt(project, prompt, attachments, selectedSkill)
    }

    /**
     * Folds a newly typed instruction into the task that is already running.
     *
     * The run is never cancelled for this. The text is queued on [AgentRunHost], acknowledged in
     * the transcript so the user can see it was taken, and applied the moment the current session
     * finishes: the continuation carries both the answer produced so far and the new instruction,
     * so the agent links them instead of starting over.
     */
    fun interjectPrompt(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val project = _state.value.activeProject
        if (!_state.value.isRunning || project == null) {
            // Nothing is running, so there is no work to fold this into: it becomes the next turn.
            if (project != null) queueFollowUp(project, clean, emptyList(), null)
            return
        }
        val item = LiveInterjection(text = clean)
        synchronized(pendingInterjections) { pendingInterjections.addLast(item) }
        AgentRunHost.submitSteering(clean)
        val acknowledgement = str(R.string.an_interjection_ack, clean.take(160))
        _state.update {
            it.copy(
                interjections = currentInterjections(),
                messages = it.messages + ChatMessage(fromUser = false, text = acknowledgement),
                toastMessage = str(R.string.an_interjection_queued),
            )
        }
        persistMessages()
    }

    /** Removes an interjection that has not been applied yet. */
    fun removeInterjection(id: String) {
        val removed = synchronized(pendingInterjections) {
            pendingInterjections.firstOrNull { it.id == id }?.also { pendingInterjections.remove(it) }
        } ?: return
        AgentRunHost.clearSteering()
        currentInterjections().forEach { AgentRunHost.submitSteering(it.text) }
        _state.update {
            it.copy(
                interjections = currentInterjections(),
                toastMessage = str(R.string.an_interjection_pending),
            )
        }
    }

    private fun currentInterjections(): List<LiveInterjection> =
        synchronized(pendingInterjections) { pendingInterjections.toList() }

    private fun clearInterjections() {
        synchronized(pendingInterjections) { pendingInterjections.clear() }
        AgentRunHost.clearSteering()
        _state.update { it.copy(interjections = emptyList()) }
    }

    /**
     * Drops the cards for interjections the run host has just applied.
     *
     * Matching is by text and in order, because the host stores plain strings: the same wording
     * typed twice has to remove two cards, not both at once.
     */
    private fun onInterjectionsApplied(applied: List<String>) {
        if (applied.isEmpty()) return
        val before = currentInterjections()
        val remaining = synchronized(pendingInterjections) {
            applied.forEach { text ->
                pendingInterjections.firstOrNull { it.text == text }?.let { pendingInterjections.remove(it) }
            }
            pendingInterjections.toList()
        }
        if (remaining.size == before.size) return
        _state.update { it.copy(interjections = remaining) }
    }

    /**
     * Wraps instructions typed mid-run so the agent folds them into the work in progress.
     *
     * Used on the hand-off paths (a swarm finishing, or a recovered run) where the host could not
     * apply the interjection itself.
     */
    private fun interjectionBlock(instructions: List<String>): String =
        com.orqen.harness.runtime.InterjectionPrompt.block(instructions)

    private fun queueFollowUp(project: Project, prompt: String, attachments: List<ChatAttachment>, selectedSkill: String?) {
        val requestText = prompt.trim().ifBlank { "Please review the attached files." }
        pendingFollowUps.addLast(QueuedFollowUp(projectId = project.id, prompt = requestText, attachments = attachments, selectedSkill = selectedSkill))
        _state.update {
            it.copy(
                pendingAttachments = emptyList(),
                queuedFollowUps = pendingFollowUps.toList(),
                toastMessage = str(R.string.an_follow_up_queued),
            )
        }
    }

    fun steerQueuedFollowUp(id: String) {
        if (steeringToFollowUp) return
        val selected = pendingFollowUps.firstOrNull { it.id == id } ?: return
        pendingFollowUps.remove(selected)
        pendingFollowUps.addFirst(selected)
        _state.update {
            it.copy(
                queuedFollowUps = pendingFollowUps.toList(),
                toastMessage = str(R.string.an_steering_to_follow_up),
            )
        }
        when {
            _state.value.isRunning -> {
                steeringToFollowUp = true
                viewModelScope.launch { activeRuntime().stopActiveSession() }
            }
            _state.value.androidBuildRunning -> {
                steeringToFollowUp = true
                cancelAndroidBuild()
            }
            else -> startNextFollowUp()
        }
    }

    fun removeQueuedFollowUp(id: String) {
        val selected = pendingFollowUps.firstOrNull { it.id == id } ?: return
        pendingFollowUps.remove(selected)
        _state.update { it.copy(queuedFollowUps = pendingFollowUps.toList()) }
    }

    /**
     * Resolves the credential a swarm member needs.
     *
     * Members are addressed by the stable `provider:<KIND>` id, so a team can mix providers. A
     * member whose provider has no stored key is skipped: the coordinator then fails that task
     * honestly instead of pretending the worker ran.
     */
    private fun credentialFor(
        member: com.orqen.harness.swarm.SwarmMember,
        runSessionSeed: String,
    ): com.orqen.harness.swarm.SwarmApiCredential? {
        val name = com.orqen.harness.swarm.SwarmProviderIds.providerName(member.providerKind)
        val kind = ProviderKind.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
        val key = vault.get(kind.name).orEmpty()
        if (key.isBlank()) return null
        val protocol = when (kind.protocol) {
            com.orqen.harness.model.ProviderProtocol.ANTHROPIC,
            com.orqen.harness.model.ProviderProtocol.ANTHROPIC_GATEWAY,
            com.orqen.harness.model.ProviderProtocol.CLAUDE_LOGIN,
            -> "anthropic"
            com.orqen.harness.model.ProviderProtocol.OPENAI_CHAT,
            com.orqen.harness.model.ProviderProtocol.OPENROUTER,
            -> "openai"
            else -> return null
        }
        val profile = preferences.loadProvider(vault)
        val baseUrl = if (profile.kind == kind) profile.resolvedBaseUrl else kind.defaultBaseUrl
        // A member with no reachable endpoint would fail mid-run; skip it up front instead.
        if (baseUrl.isBlank()) return null
        return com.orqen.harness.swarm.SwarmApiCredential(
            baseUrl = baseUrl,
            apiKey = key,
            protocol = protocol,
            // Stable per worker: OpenCode Go needs it to route, and keeps caching warm per member.
            sessionId = runSessionSeed + member.id,
        )
    }

    /** A bounded file outline so workers can reason about the real project without huge prompts. */
    private fun workspaceOutlineForSwarm(project: Project): String = runCatching {
        val root = projectWorkspaceRoot(project)
        if (!root.isDirectory) return@runCatching ""
        root.walkTopDown()
            .onEnter { dir -> dir.name != ".git" && dir.name != "node_modules" && dir.name != "build" }
            .filter { it.isFile }
            .take(200)
            .joinToString("\n") { file -> file.relativeTo(root).invariantSeparatorsPath }
    }.getOrDefault("")

    /** Turns the coordinator's live state into the single activity card's rows. */
    private fun swarmActivity(
        run: com.orqen.harness.swarm.SwarmRunState,
        config: com.orqen.harness.swarm.SwarmConfig,
    ): List<ActivityItem> = buildList {
        // A fallback plan is stated plainly instead of looking like the lead's own work.
        run.plannerNotice?.let { notice ->
            add(ActivityItem(title = "Planner fallback", detail = notice, isComplete = true))
        }
        config.members.forEach { member ->
            val worker = run.workers[member.id]
            add(
                ActivityItem(
                    title = member.name,
                    detail = worker?.error ?: (worker?.status ?: com.orqen.harness.swarm.SwarmWorkerStatus.PENDING).name,
                    isComplete = worker != null &&
                        worker.status != com.orqen.harness.swarm.SwarmWorkerStatus.RUNNING &&
                        worker.status != com.orqen.harness.swarm.SwarmWorkerStatus.PENDING,
                ),
            )
        }
    }

    private fun swarmBrief(requestText: String, leadSummary: String): String = buildString {
        appendLine("<swarm_result>")
        appendLine("A parallel team of agents analysed the request below and produced this merged plan.")
        appendLine("Implement it in the workspace now. Verify it builds. Do not re-plan from scratch.")
        appendLine()
        appendLine("<user_request>")
        appendLine(requestText)
        appendLine("</user_request>")
        appendLine()
        appendLine("<merged_lead_brief>")
        appendLine(leadSummary)
        appendLine("</merged_lead_brief>")
        append("</swarm_result>")
    }

    /**
     * Runs the chat's swarm team, then hands the lead agent's merged brief to the normal runtime.
     *
     * Workers are independent provider sessions that the scheduler launches concurrently; the lead
     * plans first and merges last. Only the coordinator decides the run finished, and only a
     * completed run proceeds to the single-agent execution step.
     */
    private fun startSwarmPrompt(
        project: Project,
        prompt: String,
        attachments: List<ChatAttachment>,
        selectedSkill: String?,
        config: com.orqen.harness.swarm.SwarmConfig,
    ) {
        // Team members are real provider sessions, so the policy gates the whole dispatch.
        val allowed = permissionAllows(
            category = com.orqen.harness.runtime.PermissionCategory.SWARM_WORKER_ACTION,
            detail = "swarm team with ${config.members.size} workers",
            scopeKey = config.chatId,
        ) { startSwarmPrompt(project, prompt, attachments, selectedSkill, config) }
        if (!allowed) return
        val requestText = prompt.trim().ifBlank { "Please review the attached files." }
        updateActiveChatTitle(prompt.trim().ifBlank { str(R.string.md_chat_title_attachments) })
        val startedAt = System.currentTimeMillis()
        _state.update {
            it.copy(
                messages = it.messages + ChatMessage(fromUser = true, text = prompt.trim(), attachments = attachments),
                pendingAttachments = emptyList(),
                isRunning = true,
                liveProcess = listOf(ActivityItem(str(R.string.activity_phase_thinking), "", false)),
                liveThinking = true,
                taskStartedAtMillis = startedAt,
                taskFinishedAtMillis = null,
                workSegmentStartedAtMillis = startedAt,
                currentTaskRequest = requestText,
                swarmRun = com.orqen.harness.swarm.SwarmRunState(chatId = config.chatId),
            )
        }
        touchProject(project.id)
        persistMessages()
        startAgentRunForegroundService(project)
        swarmJob?.cancel()
        swarmJob = viewModelScope.launch {
            // Stable per chat, so a member's provider session survives across turns (routing + caching).
            val runSessionSeed = config.chatId.ifBlank { project.id }
            val credentials = config.members
                .mapNotNull { member ->
                    credentialFor(member, runSessionSeed)?.let { member.providerKind to it }
                }
                .toMap()
            val executor = com.orqen.harness.swarm.ProviderSwarmExecutor(
                credentials = credentials,
                workspaceOutline = workspaceOutlineForSwarm(project),
            )
            val coordinator = com.orqen.harness.swarm.SwarmCoordinator(config, executor)
            activeSwarmCoordinator = coordinator
            val observer = launch {
                coordinator.state.collect { run ->
                    _state.update { current ->
                        current.copy(swarmRun = run, liveProcess = swarmActivity(run, config))
                    }
                }
            }
            val result = try {
                coordinator.run(requestText)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                observer.cancel()
                throw cancelled
            } catch (error: Throwable) {
                observer.cancel()
                fallBackToSingleAgent(project, prompt, attachments, selectedSkill, error.message.orEmpty())
                return@launch
            } finally {
                if (activeSwarmCoordinator === coordinator) {
                    activeSwarmCoordinator = null
                }
            }
            observer.cancel()
            if (result.status != com.orqen.harness.swarm.SwarmRunStatus.COMPLETED) {
                val reason = result.blockerReason ?: "the team could not finish"
                fallBackToSingleAgent(project, prompt, attachments, selectedSkill, reason)
                return@launch
            }
            _state.update { current ->
                current.copy(
                    swarmTeamUsage = com.orqen.harness.swarm.SwarmTeamUsage(
                        agents = result.workers.values.map { worker ->
                            val member = config.members.firstOrNull { it.id == worker.memberId }
                            val model = member?.model.orEmpty()
                            com.orqen.harness.swarm.SwarmAgentUsage(
                                memberId = worker.memberId,
                                label = member?.name ?: worker.memberId,
                                provider = member?.providerLabel.orEmpty(),
                                model = model,
                                contextWindowTokens =
                                    com.orqen.harness.intelligence.TelemetryModelCatalog.contextWindowForModel(model),
                                usedContextTokens = worker.inputTokens + worker.outputTokens,
                                inputTokens = worker.inputTokens,
                                outputTokens = worker.outputTokens,
                                requests = worker.tasksCompleted.coerceAtLeast(1),
                            )
                        },
                    ),
                )
            }
            // The team planned; the normal runtime now applies that plan to the workspace.
            startPrompt(
                project = project,
                prompt = prompt,
                attachments = attachments,
                selectedSkill = selectedSkill,
                userMessageAlreadyAdded = true,
                agentPrompt = swarmBrief(requestText, result.leadSummary),
            )
        }
    }

    /**
     * Keeps the user's request alive when the team cannot finish.
     *
     * A swarm that cannot plan or run must not eat the prompt: the same request continues on the
     * single-agent runtime, and the reason stays visible in the chat instead of being swallowed.
     */
    private fun fallBackToSingleAgent(
        project: Project,
        prompt: String,
        attachments: List<ChatAttachment>,
        selectedSkill: String?,
        reason: String,
    ) {
        val notice = str(R.string.swarm_fallback_notice, reason.ifBlank { "the team could not finish" })
        _state.update {
            clearedRunState(it).copy(
                isRunning = false,
                liveThinking = false,
                liveProcess = emptyList(),
                swarmRun = null,
                messages = it.messages + ChatMessage(fromUser = false, text = notice),
                toastMessage = notice,
            )
        }
        persistMessages()
        startPrompt(
            project = project,
            prompt = prompt,
            attachments = attachments,
            selectedSkill = selectedSkill,
            userMessageAlreadyAdded = true,
        )
    }

    /**
     * Starts a brand-new task: new task id, new user message, fresh attempt budget.
     *
     * Everything that must *not* happen on recovery lives here on purpose, so the resume path
     * cannot inherit it by accident: the user message is posted, the start clock is reset and
     * the persisted attempt budget goes back to zero.
     */
    private fun startPrompt(
        project: Project,
        prompt: String,
        attachments: List<ChatAttachment>,
        selectedSkill: String?,
        /** The user's message was already posted (swarms pre-flight), so it is not added twice. */
        userMessageAlreadyAdded: Boolean = false,
        /** Replaces the text sent to the runtime, e.g. the lead agent's merged brief. */
        agentPrompt: String? = null,
    ) {
        turnHadCodeOrToolWork = false
        // requestText is sent to the agent, so it stays English; the chat title is user-facing.
        val requestText = prompt.trim().ifBlank { "Please review the attached files." }
        updateActiveChatTitle(prompt.trim().ifBlank { str(R.string.md_chat_title_attachments) })
        val startedAt = System.currentTimeMillis()
        _state.update {
            it.copy(
                messages = if (userMessageAlreadyAdded) {
                    it.messages
                } else {
                    it.messages + ChatMessage(fromUser = true, text = prompt.trim(), attachments = attachments)
                },
                pendingAttachments = emptyList(),
                isRunning = true,
                // A new task starts with an empty answer. Deltas are appended, so any text left
                // in this field would be prepended to the new reply.
                liveAnswer = "",
                liveAnswerId = "",
                activity = listOf(ActivityItem(str(R.string.vm_understanding_request), str(R.string.vm_preparing_safe_plan), false)) + it.activity,
                // The request has not left the device yet, so nothing may claim the model is
                // thinking. The row reports the real stage and is replaced as the run advances.
                liveProcess = listOf(
                    ActivityItem(
                        str(R.string.rt_bridge_starting, it.agentKind.title),
                        requestPlanningSummary(requestText, it.agentKind),
                        false,
                    ),
                ),
                liveThinking = false,
                runPhase = RunPhase.PREPARING_RUNTIME,
                recovery = null,
                statusRowTitle = str(R.string.rt_bridge_starting, it.agentKind.title),
                activeThinkingBlockId = null,
                lastFinishedThinkingBlockId = null,
                taskStartedAtMillis = startedAt,
                taskFinishedAtMillis = null,
                workSegmentStartedAtMillis = startedAt,
                currentTaskRequest = requestText,
            )
        }
        touchProject(project.id)
        persistMessages()
        // From here on the run must survive the screen going away.
        startAgentRunForegroundService(project)
        // One checkpoint per task, written before the runtime starts so a kill during startup is
        // recoverable in the same chat under the same task id.
        saveTaskCheckpoint(
            TaskCheckpoint(
                taskId = newTaskId(),
                projectId = project.id,
                chatId = _state.value.activeChatId,
                providerId = state.value.agentKind.name,
                model = state.value.provider.model,
                originalPrompt = requestText,
                phase = TaskPhase.AI_RUNNING,
                startedAtMillis = startedAt,
                lastCheckpointAtMillis = startedAt,
            ),
        )
        val basePrompt = agentPrompt ?: if (attachments.isEmpty()) requestText else buildString {
            appendLine(requestText)
            appendLine()
            appendLine("<attached_files>")
            attachments.forEach { attachment ->
                appendLine("- ${attachment.displayName}: ${projectGuestRoot(project)}/${attachment.relativePath} (${attachment.mimeType})")
            }
            appendLine("These files were explicitly attached by the user. Inspect them only as needed for the request.")
            appendLine("</attached_files>")
        }
        launchAgentSession(
            project = project,
            requestText = requestText,
            basePrompt = basePrompt,
            selectedSkill = selectedSkill,
        )
    }

    /**
     * Continues a task that was interrupted, under its own task id.
     *
     * The differences from [startPrompt] are the whole point: no second user message is posted,
     * the task id is reused, the attempt/retry counters are carried forward rather than reset,
     * the original start clock is preserved, and the model receives [ResumeContext] with the
     * original request instead of being handed a bare instruction that looks brand new.
     */
    private fun resumeExistingTask(project: Project, checkpoint: TaskCheckpoint) {
        // A live runtime already owns this task; starting a second session would duplicate work.
        if (_state.value.isRunning || AgentRunHost.isRunning || AgentRunHost.isResuming) return
        // Bring the user back to the chat the interrupted task belongs to.
        val chatId = checkpoint.chatId
        if (chatId != null && chatId != _state.value.activeChatId) {
            switchChat(chatId)
        }
        if (_state.value.activeProject?.id != project.id) return

        val now = System.currentTimeMillis()
        val resumed = checkpoint.copy(
            attempts = checkpoint.attempts + 1,
            // The retry counter is deliberately untouched: a restart is not a fresh budget.
            phase = TaskPhase.AI_RUNNING,
            lastCheckpointAtMillis = now,
        )
        saveTaskCheckpoint(resumed)
        _state.update {
            it.copy(
                // No message is appended: the original instruction is already in the transcript.
                isRunning = true,
                liveThinking = true,
                activity = listOf(
                    ActivityItem(
                        str(R.string.run_resuming_task),
                        str(R.string.run_resuming_task_detail, checkpoint.phase.id),
                        false,
                    ),
                ) + it.activity,
                liveProcess = listOf(
                    ActivityItem(str(R.string.run_resuming_task), checkpoint.originalPrompt.take(180), false),
                ),
                runPhase = RunPhase.PREPARING_RUNTIME,
                recovery = null,
                statusRowTitle = str(R.string.run_resuming_task),
                activeThinkingBlockId = null,
                lastFinishedThinkingBlockId = null,
                // The clock keeps running across restarts, so elapsed time is not reset by a resume.
                taskStartedAtMillis = it.taskStartedAtMillis ?: checkpoint.startedAtMillis.coerceAtLeast(1L),
                taskFinishedAtMillis = null,
                workSegmentStartedAtMillis = it.workSegmentStartedAtMillis ?: now,
                currentTaskRequest = checkpoint.originalPrompt,
            )
        }
        persistMessages()
        startAgentRunForegroundService(project)
        launchAgentSession(
            project = project,
            requestText = checkpoint.originalPrompt,
            basePrompt = ResumeContext.build(resumed) +
                "\n\n## Original request (already in progress)\n" +
                checkpoint.originalPrompt,
            selectedSkill = null,
        )
    }

    /**
     * The half both entry points share: build the runtime request and open the session.
     *
     * Kept in one place so a fix to session launch (steering hand-off, telemetry, the fallback
     * when the host is not installed) cannot land on only one of the two paths.
     */
    private fun launchAgentSession(
        project: Project,
        requestText: String,
        basePrompt: String,
        selectedSkill: String?,
    ) {
        val history = state.value.messages // includes all messages up to now
        // A swarm run keeps the chat "running" while no bridge session exists, so an interjection
        // typed during the team could not be applied by the host. It is carried into the prompt
        // the follow-up runtime is about to send, so the hand-off can never swallow it.
        val carriedInterjections = AgentRunHost.drainSteeringForHandoff()
        if (carriedInterjections.isNotEmpty()) clearInterjections()
        val runtimePrompt = basePrompt + interjectionBlock(carriedInterjections)
        failedApiKeyIds.clear()
        activeRuntimeRequest = RuntimeRetryRequest(
            runtime = activeRuntime(),
            project = project,
            // Resumed work carries the configured resume prompt and the operation ledger,
            // so the agent inspects uncertain outcomes instead of repeating them.
            prompt = runtimePrompt + resumePromptSuffix(),
            history = history,
            provider = state.value.provider,
            selectedSkill = selectedSkill,
        )
        idleProcessCleanupJob?.cancel()
        idleProcessCleanupJob = null
        if (!gitHubCredentialsReady && (!_state.value.githubLogin.isNullOrBlank() || preferences.githubLogin.isNotBlank())) {
            viewModelScope.launch(Dispatchers.IO) { ensureGitHubGitCredentials() }
        }
        val request = activeRuntimeRequest ?: return
        val telemetryKey = activeTelemetrySessionKey(request.project, state.value.activeChatId)
        val providerLabel = if (state.value.agentKind == AgentKind.ANTIGRAVITY) "Antigravity" else request.provider.kind.title
        val modelLabel = if (state.value.agentKind == AgentKind.ANTIGRAVITY) state.value.antigravityModel else request.provider.model
        com.orqen.harness.intelligence.OrqenIntelligence.telemetry.beginTurn(
            sessionKey = telemetryKey,
            provider = providerLabel,
            model = modelLabel,
        )
        val started = AgentRunHost.startSession(
            kind = state.value.agentKind,
            chatId = state.value.activeChatId,
            projectId = request.project.id,
            projectSlug = request.project.slug,
            projectKind = request.project.kind,
            prompt = request.prompt,
            conversationHistory = request.history,
            provider = request.provider,
            selectedSkill = request.selectedSkill,
        ) { error ->
            // Surface a launch failure instead of leaving the chat spinning forever.
            _state.update {
                clearedRunState(it).copy(
                    toastMessage = error.message ?: str(R.string.cloud_build_failed_title),
                )
            }
        }
        if (!started) {
            // The host was not installed (should not happen); fall back to the screen scope.
            viewModelScope.launch {
                request.runtime.startSession(
                    request.project.id,
                    request.project.slug,
                    request.project.kind,
                    request.prompt,
                    request.history,
                    request.provider,
                    request.selectedSkill,
                )
            }
        }
    }

    fun answerApproval(approved: Boolean) {
        val request = state.value.pendingApproval ?: return
        viewModelScope.launch { activeRuntime().respondToApproval(request, approved) }
    }

    fun stopTask() {
        val buildActive = cloudBuildJob?.isActive == true
        // A running team is stopped by the same button: otherwise the panel would show a stopped
        // chat while swarm workers kept burning tokens in the background.
        val swarmActive = swarmJob?.isActive == true
        // The host is consulted as well as the screen state: the two can disagree — a task that
        // is reconnecting has no screen state of its own, and a stop that returns early here is
        // a stop button that does nothing.
        val hostBusy = AgentRunHost.isRunning || AgentRunHost.isResuming
        if (!_state.value.isRunning && !buildActive && !hostBusy && !swarmActive) return
        var cancelledSwarmRun: com.orqen.harness.swarm.SwarmRunState? = null
        if (swarmActive) {
            activeSwarmCoordinator?.let { coordinator ->
                coordinator.cancel()
                cancelledSwarmRun = coordinator.state.value
            }
            activeSwarmCoordinator = null
            swarmJob?.cancel()
            swarmJob = null
        }
        steeringToFollowUp = false
        pendingFollowUps.clear()
        _state.update { current ->
            // The part of the answer that already arrived is kept in the transcript, then every
            // live field is dropped. Leaving the partial text in `liveAnswer` is what made a
            // stopped answer reappear inside the next project the user opened, because that
            // field is shared by every conversation.
            clearedRunState(finishWorkSegment(current, System.currentTimeMillis())).copy(
                queuedFollowUps = emptyList(),
                swarmRun = cancelledSwarmRun ?: current.swarmRun,
                // Clearing this here, not only on the terminal event, is what makes the button
                // take effect on a task whose session never answers. The terminal event still
                // arrives and is ignored while `isRunning` is false, so no duplicate message.
                isRunning = false,
                liveThinking = false,
            )
        }
        persistMessages()
        if (buildActive) cancelCloudBuild()
        AgentRunHost.stop(_state.value.agentKind)
        // Cancelled means cancelled: the checkpoint is closed so a later start never revives it.
        _state.value.activeProject?.let { closeTaskCheckpoint(it.id, TaskPhase.CANCELLED) }
        viewModelScope.launch { activeRuntime().stopActiveSession() }
    }

    private fun startNextFollowUp() {
        val next = if (pendingFollowUps.isEmpty()) null else pendingFollowUps.removeFirst()
        if (next == null) {
            _state.update { it.copy(queuedFollowUps = emptyList()) }
            return
        }
        val project = _state.value.activeProject
        if (project == null || project.id != next.projectId) {
            pendingFollowUps.clear()
            _state.update { it.copy(queuedFollowUps = emptyList()) }
            return
        }
        _state.update { it.copy(queuedFollowUps = pendingFollowUps.toList()) }
        startPrompt(project, next.prompt, next.attachments, next.selectedSkill)
    }

    fun undoLastChanges() {
        val project = _state.value.activeProject ?: return
        viewModelScope.launch {
            val restored = activeRuntime().undoLastChanges(project.id)
            _state.update { current ->
                current.copy(
                    changes = if (restored) emptyList() else current.changes,
                    activity = listOf(
                        ActivityItem(
                            if (restored) str(R.string.vm_changes_undone) else str(R.string.vm_undo_unavailable),
                            if (restored) str(R.string.vm_files_restored) else str(R.string.vm_no_checkpoint),
                        ),
                    ) + current.activity,
                )
            }
            if (restored) refreshProjectFiles()
        }
    }

    fun keepLastChanges() {
        val project = _state.value.activeProject ?: return
        viewModelScope.launch {
            activeRuntime().acceptLastChanges(project.id)
            _state.update {
                it.copy(
                    changes = emptyList(),
                    activity = listOf(ActivityItem(str(R.string.vm_changes_kept), str(R.string.vm_changes_kept_detail))) + it.activity,
                )
            }
        }
    }

    fun undoFileChange(path: String) {
        val project = _state.value.activeProject ?: return
        viewModelScope.launch {
            if (activeRuntime().undoFileChange(project.id, path)) {
                _state.update { current -> current.copy(changes = current.changes.filterNot { it.path == path }) }
                refreshProjectFiles()
            }
        }
    }

    fun keepFileChange(path: String) {
        val project = _state.value.activeProject ?: return
        viewModelScope.launch {
            if (activeRuntime().acceptFileChange(project.id, path)) {
                _state.update { current -> current.copy(changes = current.changes.filterNot { it.path == path }) }
            }
        }
    }

    private fun isNoisyRuntimeItem(item: ActivityItem): Boolean {
        // Never allocate or scan an entire command/result just to classify the row.
        val combined = "${item.title} ${item.detail.take(NOISY_ITEM_SCAN_CHARS)}"
        return combined.contains("Starting Claude Code", true) ||
            combined.contains("Agent process started", true) ||
            combined.contains("Claude Code connected", true) ||
            combined.contains("Runtime warning", true) ||
            combined.contains("unrecognized_model", true) ||
            combined.contains("Writing response", true) ||
            combined.contains("Claude Code finished", true) ||
            combined.contains("Task completed", true) ||
            combined.contains(str(R.string.vm_task_completed), true)
    }

    private fun toolPlanSummary(toolName: String, detail: String): String {
        val clean = detail.replace(Regex("\\s+"), " ").trim()
        val short = clean.take(90).ifBlank { str(R.string.vm_plan_current_project) }
        return when (toolName) {
            "Write" -> str(R.string.vm_plan_create, clean.substringAfterLast('/').ifBlank { str(R.string.vm_plan_a_project_file) })
            "Edit", "NotebookEdit" -> str(R.string.vm_plan_update, clean.substringAfterLast('/').ifBlank { str(R.string.vm_plan_a_project_file) })
            "Read" -> str(R.string.vm_plan_inspect, clean.substringAfterLast('/').ifBlank { str(R.string.vm_plan_a_project_file) })
            "Glob" -> str(R.string.vm_plan_find)
            "Grep" -> str(R.string.vm_plan_search, short)
            "Bash" -> if (clean.contains("cat ", true) || clean.contains("printf ", true) || clean.contains(" >")) {
                str(R.string.vm_plan_bash_files)
            } else {
                str(R.string.vm_plan_run, short)
            }
            else -> str(R.string.vm_plan_use_tool, toolName)
        }
    }

    private fun requestPlanningSummary(
        request: String,
        agentKind: AgentKind,
        toolName: String? = null,
        detail: String = "",
    ): String {
        val agentName = agentKind.localizedTitle(getApplication())
        val cleanRequest = request.replace(Regex("\\s+"), " ").trim().take(110)
        val requestPart = if (cleanRequest.isBlank()) {
            str(R.string.vm_plan_agent_reviewing, agentName)
        } else {
            str(R.string.vm_plan_user_asking, cleanRequest)
        }
        return if (toolName == null) {
            str(R.string.vm_plan_deciding, requestPart, agentName)
        } else {
            str(R.string.vm_plan_with_tool, requestPart, toolPlanSummary(toolName, detail))
        }
    }

    /**
     * Appends the buffered live answer to the timeline under the id it streamed with, then
     * clears the live fields. Committing before the work card keeps the reading order the
     * agent actually produced: answer, then what it did next.
     */
    private fun commitLiveAnswer(current: AppUiState): AppUiState {
        if (current.liveAnswer.isBlank()) {
            return if (current.liveAnswer.isEmpty() && current.liveAnswerId.isEmpty()) {
                current
            } else {
                current.copy(liveAnswer = "", liveAnswerId = "")
            }
        }
        val message = ChatMessage(id = current.liveAnswerId, fromUser = false, text = current.liveAnswer)
        // The host keeps its own copy for re-attaching; drop the part that is now committed.
        AgentRunHost.clearLiveText()
        return current.copy(
            messages = current.messages + message,
            liveAnswer = "",
            liveAnswerId = "",
        )
    }

    /** Grows the live answer; starts a fresh stream id when none is open. */
    private fun appendLiveAnswer(current: AppUiState, text: String): AppUiState =
        current.copy(
            liveAnswer = current.liveAnswer + text,
            liveAnswerId = current.liveAnswerId.ifEmpty { UUID.randomUUID().toString() },
        )

    /**
     * Applies a delta to the live answer. The coalescer decides whether this delta is written
     * now or batched; the first delta of an answer is always written immediately.
     */
    private fun queueAnswerDelta(sessionId: String, text: String) {
        com.orqen.harness.intelligence.OrqenIntelligence.telemetry.recordFirstToken(activeTelemetrySessionKey())
        streamingSessionId = sessionId
        val chunk = streamCoalescer.append(text) ?: run {
            scheduleStreamFlush()
            return
        }
        applyAnswerChunk(sessionId, chunk)
        // Anything still buffered keeps its own deadline.
        if (streamCoalescer.hasPending()) scheduleStreamFlush()
    }

    private fun applyAnswerChunk(sessionId: String, chunk: String) {
        if (chunk.isEmpty()) return
        _state.update { current ->
            if (!current.isRunning) return@update current
            if (current.activeSessionId != null && current.activeSessionId != sessionId) return@update current
            val timeline = if (current.liveThinking || current.liveProcess.any { !isNoisyRuntimeItem(it) }) {
                finishWorkSegment(current)
            } else {
                current
            }
            appendLiveAnswer(timeline, chunk)
        }
    }

    private fun scheduleStreamFlush() {
        if (streamFlushJob?.isActive == true) return
        val wait = streamCoalescer.millisUntilDue() ?: return
        streamFlushJob = viewModelScope.launch {
            delay(wait)
            flushAnswerNow()
        }
    }

    /** Writes whatever the coalescer still holds, in order, right now. */
    private fun flushAnswerNow() {
        streamFlushJob?.cancel()
        streamFlushJob = null
        if (!streamCoalescer.hasPending()) return
        val chunk = streamCoalescer.drain()
        streamingSessionId?.let { applyAnswerChunk(it, chunk) }
    }

    private fun finishWorkSegment(current: AppUiState, finishedAt: Long = System.currentTimeMillis()): AppUiState {
        val withAnswer = commitLiveAnswer(current)
        val meaningfulItems = withAnswer.liveProcess.filterNot(::isNoisyRuntimeItem)
            .map(::boundedActivityItem)
            .map { if (it.isComplete) it else it.copy(isComplete = true) }
            .takeLast(MAX_VISIBLE_WORK_ITEMS)
        if (!withAnswer.liveThinking && meaningfulItems.isEmpty()) {
            return withAnswer.copy(liveProcess = emptyList(), workSegmentStartedAtMillis = null)
        }
        val startedAt = withAnswer.workSegmentStartedAtMillis ?: withAnswer.taskStartedAtMillis ?: finishedAt
        val block = ChatMessage(
            fromUser = false,
            text = "",
            workItems = meaningfulItems,
            workedMillis = (finishedAt - startedAt).coerceAtLeast(0L),
        )
        return withAnswer.copy(
            messages = withAnswer.messages + block,
            liveProcess = emptyList(),
            liveThinking = false,
            activeThinkingBlockId = null,
            workSegmentStartedAtMillis = null,
        )
    }

    /** Adds the complete request duration to the response produced after the latest user message. */
    private fun attachTaskDuration(current: AppUiState, finishedAt: Long): AppUiState {
        val startedAt = current.taskStartedAtMillis ?: return current
        val lastUserIndex = current.messages.indexOfLast { it.fromUser }
        val responseIndex = current.messages.indices.lastOrNull { index ->
            index > lastUserIndex && !current.messages[index].fromUser && current.messages[index].text.isNotBlank()
        } ?: return current
        val updated = current.messages.toMutableList()
        updated[responseIndex] = updated[responseIndex].copy(
            workedMillis = (finishedAt - startedAt).coerceAtLeast(1L),
            // The answer is complete now: this is what the caption under the bubble shows as
            // "finished at", next to the time the user pressed send.
            completedAt = Instant.ofEpochMilli(finishedAt),
        )
        return current.copy(messages = updated)
    }

    /**
     * Summarises a finished run from what actually changed on disk plus the commands that ran.
     * The activity list already scrolls past while the agent works; this survives in the chat as
     * a readable account of every part that was touched.
     */
    private fun buildWorkReport(current: AppUiState, finishedAtMillis: Long): WorkReport {
        val startedAt = current.taskStartedAtMillis
        val duration = startedAt?.let { (finishedAtMillis - it).coerceAtLeast(0L) } ?: 0L
        val commands = current.liveProcess
            .filter { it.isCommand }
            .mapNotNull { item -> workReportCommand(item.detail) }
        return WorkReportBuilder.build(
            changes = current.changes,
            commands = commands,
            durationMillis = duration,
            createdAtMillis = finishedAtMillis,
        )
    }

    /** Reduced to the first meaningful line so a multiline shell script stays readable. */
    private fun workReportCommand(detail: String): WorkReportStep? {
        val command = detail.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("…") }
            ?.removePrefix("\$")
            ?.trim()
            .orEmpty()
        return command.takeIf(String::isNotBlank)?.let { WorkReportStep(it) }
    }

    private fun attachTurnTelemetry(current: AppUiState, telemetry: com.orqen.harness.intelligence.TurnTelemetry?): AppUiState {
        if (telemetry == null) return current
        val responseIndex = current.messages.indexOfLast { !it.fromUser && it.workItems.isEmpty() }
        if (responseIndex < 0) return current
        val updated = current.messages.toMutableList()
        updated[responseIndex] = updated[responseIndex].copy(turnTelemetry = telemetry)
        return current.copy(messages = updated)
    }

    private fun attachWorkReport(current: AppUiState, report: WorkReport): AppUiState {
        if (report.isEmpty) return current
        val lastUserIndex = current.messages.indexOfLast { it.fromUser }
        val responseIndex = current.messages.indices.lastOrNull { index ->
            index > lastUserIndex && !current.messages[index].fromUser && current.messages[index].text.isNotBlank()
        }
        if (responseIndex == null) {
            return current.copy(
                messages = current.messages + ChatMessage(fromUser = false, text = "", workReport = report),
            )
        }
        val updated = current.messages.toMutableList()
        updated[responseIndex] = updated[responseIndex].copy(workReport = report)
        return current.copy(messages = updated)
    }

    /** The one-line confirmation that tells the user how much the finished run changed. */
    private fun taskCompletedDetail(current: AppUiState, report: WorkReport): String {
        val agent = current.agentKind.localizedTitle(getApplication())
        if (report.fileCount == 0) return str(R.string.vm_agent_finished, agent)
        return str(
            R.string.wr_finished_with_changes,
            agent,
            report.fileCount,
            report.additions,
            report.deletions,
        )
    }

    private fun appendWorkItem(current: AppUiState, item: ActivityItem): AppUiState {
        val boundedItem = boundedActivityItem(item)
        if (isNoisyRuntimeItem(boundedItem)) return current
        return current.copy(
            liveProcess = (current.liveProcess
                .map { if (!it.isComplete) it.copy(isComplete = true) else it } + boundedItem)
                .takeLast(MAX_VISIBLE_WORK_ITEMS),
            liveThinking = false,
            workSegmentStartedAtMillis = current.workSegmentStartedAtMillis ?: System.currentTimeMillis(),
        )
    }

    private fun onRuntimeEvent(event: RuntimeEvent) {
        if (event is RuntimeEvent.ToolStarted || event is RuntimeEvent.ToolCompleted || event is RuntimeEvent.FilesChanged) {
            turnHadCodeOrToolWork = true
        }
        if (autoFixRepairInFlight && (event is RuntimeEvent.SessionCompleted || event is RuntimeEvent.SessionFailed)) {
            // Intermediate AI auto-fix round inside the self-healing build loop:
            // keep Agent in Running state, suppress premature summary & notification,
            // and hand control straight back to CloudBuildEngine to rebuild.
            val repairSucceeded = event is RuntimeEvent.SessionCompleted
            streamCoalescer.reset()
            streamingSessionId = null
            _state.update { it.copy(liveAnswer = "", liveAnswerId = "", activeSessionId = null, liveThinking = false) }
            activeAutoFixRepairDone?.complete(repairSucceeded)
            return
        }
        val deferCompletionForCloudBuild =
            event is RuntimeEvent.SessionCompleted && shouldDeferCompletionForCloudBuild(_state.value.activeProject)
        var deferredBuildTarget: Pair<Project, com.orqen.harness.cloud.PendingCloudCompletion>? = null
        // Ownership is decided BEFORE anything is torn down. A terminal event can arrive late
        // for a session the user already replaced (a stopped bridge reports its exit under
        // NonCancellable); acting on it first used to clear the host's running kind and the
        // run marker of the task that was actually working, which is what left the UI spinning
        // on "Reconnecting" for a run that no longer existed.
        val terminalEvent = event is RuntimeEvent.SessionCompleted || event is RuntimeEvent.SessionFailed
        val stateBeforeEvent = _state.value
        val belongsToActiveSession = terminalEvent && stateBeforeEvent.isRunning &&
            (stateBeforeEvent.activeSessionId == null || stateBeforeEvent.activeSessionId == event.sessionId)
        if (belongsToActiveSession) {
            // The agent turn is over, so the host no longer owns an agent process.
            // Hold the Android completion notification until AFTER the final summary is flushed
            // & persisted AND any required APK build has finished!
            AgentRunHost.markStopped(event.sessionId)
        }
        // A stale event must not clear the marker of a task that is still working; with no run
        // in flight there is nothing to protect, so a leftover marker is still cleaned up.
        if (belongsToActiveSession || !stateBeforeEvent.isRunning) {
            stateBeforeEvent.activeProject?.let { closeTaskCheckpoint(it.id, TaskPhase.DONE) }
        }
        val terminalEventForActiveSession = belongsToActiveSession
        if (event is RuntimeEvent.SessionFailed && _state.value.agentKind == AgentKind.ANTIGRAVITY &&
            belongsToActiveSession &&
            event.reason == com.orqen.harness.runtime.ANTIGRAVITY_SIGN_IN_MESSAGE) {
            // Only a confirmed sign-in failure clears the saved account; quota or model
            // errors that merely mention authentication no longer sign the user out (#95).
            // A late failure from a replaced session must not sign the user out of the run
            // that just started.
            antigravityAuthController.invalidateSession(event.reason)
        }
        if (event is RuntimeEvent.SessionFailed && retryWithNextApiKey(event)) return
        if (event is RuntimeEvent.AssistantDelta) {
            // Ownership is checked before the text reaches the coalescer, not only where it is
            // applied. A run keeps streaming in the host after the user leaves its project, and
            // its deltas used to be batched here and then flushed as part of whatever
            // conversation was on screen — including the first token of a brand-new task.
            if (!ConversationRunState.acceptsDelta(_state.value, event.sessionId)) return
            queueAnswerDelta(event.sessionId, event.text)
            return
        }
        // Every other event must observe the text that has already arrived, in order.
        flushAnswerNow()
        _state.update { current ->
            if (!current.isRunning) {
                current
            } else if (current.activeSessionId != null && current.activeSessionId != event.sessionId) {
                current
            } else when (event) {
                // A precise phase from the bridge or the supervisor. It drives the single
                // recovery card and stops the UI from claiming the agent is "thinking" before
                // anything has been sent to a provider.
                is RuntimeEvent.RunStatus -> {
                    val recoveryItem = ActivityItem(
                        title = event.title,
                        detail = event.detail,
                        isComplete = event.terminal,
                    )
                    val recoveryState = event.recovery?.let { stage ->
                        RunRecoveryState(
                            stage = stage,
                            title = event.title,
                            detail = event.detail,
                            attempt = event.attempt,
                            maxAttempts = event.maxAttempts,
                            errorClass = event.errorClass,
                            redactedError = event.redactedError,
                            terminal = stage.isTerminal || event.terminal,
                        )
                    } ?: current.recovery
                    // Exactly one row: the previous status row is replaced, not accumulated.
                    val previousTitle = current.statusRowTitle
                    val withoutOldStatus = current.liveProcess.filterNot { item ->
                        item.title == event.title || (previousTitle.isNotEmpty() && item.title == previousTitle)
                    }
                    // A tool row that is still "in progress" describes a session that has already
                    // been torn down. Leaving it open made the card read "calling a tool, 7m 9s"
                    // long after the tool was gone, which is exactly what a stuck task looked
                    // like. The row is closed so the card follows the real phase.
                    val settled = if (event.phase.hasProviderEvidence) {
                        withoutOldStatus
                    } else {
                        withoutOldStatus.map { item ->
                            if (item.isComplete) item else item.copy(isComplete = true)
                        }
                    }
                    current.copy(
                        runPhase = event.phase,
                        recovery = recoveryState,
                        liveProcess = listOf(recoveryItem) + settled,
                        // Only a phase with real provider evidence may look busy, and only
                        // while that phase is still running. `terminal` is about the recovery
                        // card (a resumed run is terminal for recovery, not for the answer).
                        liveThinking = event.phase.hasProviderEvidence && !event.phase.isTerminal,
                        statusRowTitle = event.title,
                    )
                }
                is RuntimeEvent.SessionStarted -> current.copy(
                    activeSessionId = event.sessionId,
                    activity = current.activity.mapIndexed { index, item -> if (index == 0) item.copy(isComplete = true) else item },
                )
                is RuntimeEvent.AssistantDelta -> {
                    // A tool call between two answers closes the current segment: the work it
                    // did is committed as its own card, and the next delta starts a new answer.
                    val timeline = if (current.liveThinking || current.liveProcess.any { !isNoisyRuntimeItem(it) }) {
                        finishWorkSegment(current)
                    } else {
                        current
                    }
                    appendLiveAnswer(timeline, event.text)
                }
                is RuntimeEvent.ReasoningProgress -> {
                    val existingIndex = current.liveProcess.indexOfLast { it.title == "Think" }
                    // The request-level Think summary is seeded once in sendPrompt.
                    // After that segment has been committed to the timeline, later
                    // agent turns must not repeat the same request summary.
                    if (existingIndex < 0) return@update current
                    val reasoning = ActivityItem(
                        title = "Think",
                        detail = current.liveProcess.getOrNull(existingIndex)?.detail
                            ?: requestPlanningSummary(current.currentTaskRequest.orEmpty(), current.agentKind),
                        isComplete = false,
                    )
                    val process = if (existingIndex >= 0) {
                        current.liveProcess.toMutableList().also { it[existingIndex] = reasoning }
                    } else {
                        current.liveProcess + reasoning
                    }
                    current.copy(
                        liveProcess = process,
                        liveThinking = true,
                        workSegmentStartedAtMillis = current.workSegmentStartedAtMillis ?: System.currentTimeMillis(),
                    )
                }
                is RuntimeEvent.ReasoningSummary -> {
                    val summary = event.summary.trim()
                    val process = current.liveProcess.toMutableList()
                    val existingIndex = process.indexOfLast { !it.isComplete && it.title == "Think" }
                    if (event.startsNewBlock) {
                        process.indices.forEach { index ->
                            if (!process[index].isComplete) process[index] = process[index].copy(isComplete = true)
                        }
                        val initial = summary.ifBlank { str(R.string.vm_thinking) }
                        val replaceFallback = current.activeThinkingBlockId == null &&
                            process.size == 1 && process.first().title == "Think"
                        if (replaceFallback) {
                            process[0] = ActivityItem("Think", initial, event.isFinal)
                        } else {
                            process += ActivityItem("Think", initial, event.isFinal)
                        }
                    } else if (current.activeThinkingBlockId == event.blockId && existingIndex >= 0 && summary.isNotBlank()) {
                        process[existingIndex] = process[existingIndex].copy(
                            detail = summary,
                            isComplete = event.isFinal,
                        )
                    } else if (summary.isNotBlank() && event.blockId != current.lastFinishedThinkingBlockId) {
                        // The block's opening frame was lost or throttled away. Show the
                        // thinking anyway instead of dropping every update (#88).
                        process.indices.forEach { index ->
                            if (!process[index].isComplete) process[index] = process[index].copy(isComplete = true)
                        }
                        process += ActivityItem("Think", summary, event.isFinal)
                    } else if (event.isFinal && existingIndex >= 0 && current.activeThinkingBlockId == event.blockId) {
                        process[existingIndex] = process[existingIndex].copy(isComplete = true)
                    } else {
                        return@update current
                    }
                    current.copy(
                        liveProcess = process,
                        liveThinking = !event.isFinal,
                        activeThinkingBlockId = if (event.isFinal) null else event.blockId,
                        lastFinishedThinkingBlockId = if (event.isFinal) event.blockId else current.lastFinishedThinkingBlockId,
                        workSegmentStartedAtMillis = current.workSegmentStartedAtMillis ?: System.currentTimeMillis(),
                    )
                }
                is RuntimeEvent.ToolStarted -> {
                    val planned = current.copy(
                        liveProcess = current.liveProcess.map { item ->
                            if (!item.isComplete) item.copy(isComplete = true) else item
                        },
                        liveThinking = false,
                        activeThinkingBlockId = null,
                        activity = (listOf(
                            ActivityItem("Running ${event.toolName}", event.detail, false, isCommand = event.toolName == "Bash"),
                        ) + current.activity.map { if (!it.isComplete) it.copy(isComplete = true) else it })
                            .take(MAX_VISIBLE_WORK_ITEMS),
                    )
                    appendWorkItem(
                        planned,
                        ActivityItem("Running ${event.toolName}", event.detail, false, isCommand = event.toolName == "Bash"),
                    )
                }
                is RuntimeEvent.ToolProgress -> {
                    val runningIndex = current.liveProcess.indexOfLast {
                        !it.isComplete && it.title == "Running ${event.toolName}"
                    }
                    if (runningIndex < 0) current else current.copy(
                        liveProcess = current.liveProcess.toMutableList().also { items ->
                            items[runningIndex] = boundedActivityItem(
                                items[runningIndex].copy(detail = event.detail),
                            )
                        },
                    )
                }
                is RuntimeEvent.RuntimeLog -> appendWorkItem(
                    current.copy(activity = listOf(ActivityItem(event.title, event.detail)) + current.activity),
                    ActivityItem(event.title, event.detail),
                )
                is RuntimeEvent.ToolRequested -> appendWorkItem(current.copy(
                    pendingApproval = event.request,
                    activity = listOf(ActivityItem(str(R.string.vm_waiting_approval), event.request.explanation, false)) + current.activity,
                ), ActivityItem(str(R.string.vm_waiting_approval), event.request.explanation, false))
                is RuntimeEvent.ToolApproved -> appendWorkItem(current.copy(
                    pendingApproval = null,
                    activity = listOf(ActivityItem(str(R.string.vm_applying_approved), str(R.string.vm_editing_project_files), false)) + current.activity,
                ), ActivityItem(str(R.string.vm_action_approved), str(R.string.vm_agent_continuing, current.agentKind.localizedTitle(getApplication())), false))
                is RuntimeEvent.ToolRejected -> appendWorkItem(current.copy(
                    pendingApproval = null,
                ), ActivityItem(str(R.string.vm_action_rejected), str(R.string.vm_agent_continue_without, current.agentKind.localizedTitle(getApplication()))))
                is RuntimeEvent.ToolCompleted -> {
                    // Bridges fill empty tool results with English placeholders; translate for display.
                    val summary = when (event.summary) {
                        "Tool failed" -> str(R.string.md_tool_failed)
                        "Completed successfully" -> str(R.string.md_tool_completed_successfully)
                        else -> event.summary
                    }
                    val runningIndex = current.liveProcess.indexOfLast {
                        !it.isComplete && it.title == "Running ${event.toolName}"
                    }
                    val process = if (runningIndex >= 0) {
                        current.liveProcess.toMutableList().also { items ->
                            val runningItem = items[runningIndex]
                            items[runningIndex] = ActivityItem(
                                "${event.toolName} completed",
                                runningItem.detail.ifBlank { summary },
                                isCommand = event.toolName == "Bash",
                            ).let(::boundedActivityItem)
                        }
                    } else {
                        current.liveProcess + boundedActivityItem(ActivityItem(
                            "${event.toolName} completed",
                            summary,
                            isCommand = event.toolName == "Bash",
                        ))
                    }
                    current.copy(
                        activity = (listOf(ActivityItem(summary, event.toolName)) + current.activity)
                            .take(MAX_VISIBLE_WORK_ITEMS),
                        liveProcess = process.takeLast(MAX_VISIBLE_WORK_ITEMS),
                        liveThinking = false,
                        workSegmentStartedAtMillis = current.workSegmentStartedAtMillis ?: System.currentTimeMillis(),
                    )
                }
                is RuntimeEvent.FilesChanged -> current.copy(
                    changes = event.changes,
                    liveThinking = false,
                    liveProcess = if (event.paths.isEmpty()) current.liveProcess else current.liveProcess +
                        ActivityItem(
                            str(R.string.vm_files_changed),
                            event.paths.take(4).joinToString(", ") + if (event.paths.size > 4) " " + str(R.string.vm_files_more, event.paths.size - 4) else "",
                        ),
                    workSegmentStartedAtMillis = current.workSegmentStartedAtMillis ?: System.currentTimeMillis(),
                )
                is RuntimeEvent.PreviewStarted -> current.copy(
                    previewReady = true,
                    previewUrl = event.url,
                    activity = listOf(ActivityItem(str(R.string.vm_preview_ready), event.url)) + current.activity,
                    liveProcess = current.liveProcess + ActivityItem(str(R.string.vm_preview_ready), event.url),
                    liveThinking = false,
                    workSegmentStartedAtMillis = current.workSegmentStartedAtMillis ?: System.currentTimeMillis(),
                )
                is RuntimeEvent.SessionCompleted -> {
                    val finishedAt = System.currentTimeMillis()
                    // The card must never spin after a terminal event.
                    val settledRecovery = current.recovery?.copy(terminal = true)
                    val report = buildWorkReport(current, finishedAt)
                    val telemetryKey = activeTelemetrySessionKey(current.activeProject, current.activeChatId)
                    val pendingSummaryText = current.liveAnswer.trim()
                    val conversationEstimate = current.messages.sumOf {
                        com.orqen.harness.intelligence.TokenEstimator.estimate(it.text).toLong()
                    } + com.orqen.harness.intelligence.TokenEstimator.estimate(pendingSummaryText).toLong()
                    val turnTelemetry = com.orqen.harness.intelligence.OrqenIntelligence.telemetry.completeTurn(
                        sessionKey = telemetryKey,
                        promptText = current.currentTaskRequest.orEmpty(),
                        answerText = pendingSummaryText,
                        conversationEstimateTokens = conversationEstimate,
                        nowMillis = finishedAt,
                    )
                    val canLaunchDeferredBuild = deferCompletionForCloudBuild &&
                        current.activeProject != null &&
                        current.activeChatId != null &&
                        cloudBuildJob?.isActive != true &&
                        (_state.value.cloudRepository ?: cloudStore.loadRepository(current.activeProject.id)) != null
                    if (canLaunchDeferredBuild) {
                        // Hold final summary & completion notification and KEEP Agent Running
                        // until GitHub Actions finishes AND the installable APK is downloaded & verified!
                        val withoutLiveAnswer = finishWorkSegment(current.copy(liveAnswer = "", liveAnswerId = ""), finishedAt)
                        val msgId = current.liveAnswerId.ifBlank { UUID.randomUUID().toString() }
                        val pending = com.orqen.harness.cloud.PendingCloudCompletion(
                            projectId = current.activeProject.id,
                            chatId = current.activeChatId,
                            messageId = msgId,
                            taskId = msgId,
                            summaryText = pendingSummaryText,
                            turnTelemetryJson = turnTelemetry?.toJson()?.toString(),
                            createdAtMillis = finishedAt,
                            buildStatus = CloudBuildStatus.PREPARING_REPOSITORY,
                            retryBudget = cloudStore.retryBudget,
                        )
                        cloudStore.savePendingCompletion(pending)
                        deferredBuildTarget = current.activeProject to pending
                        withoutLiveAnswer.copy(
                            isRunning = true,
                            activeSessionId = null,
                            pendingCloudCompletion = pending,
                            activity = listOf(
                                ActivityItem(
                                    str(R.string.cloud_status_building_apk),
                                    str(R.string.cloud_preparing_repository),
                                    isComplete = false,
                                ),
                            ) + current.activity.map { if (!it.isComplete) it.copy(isComplete = true) else it },
                            taskFinishedAtMillis = null,
                        )
                    } else {
                        val committed = attachWorkReport(
                            attachTaskDuration(finishWorkSegment(current, finishedAt), finishedAt),
                            report,
                        )
                        attachTurnTelemetry(committed, turnTelemetry).copy(
                            isRunning = false,
                            activeSessionId = null,
                            activity = listOf(
                                ActivityItem(
                                    str(R.string.vm_task_completed),
                                    taskCompletedDetail(current, report),
                                ),
                            ) + current.activity.map { if (!it.isComplete) it.copy(isComplete = true) else it },
                            taskFinishedAtMillis = finishedAt,
                            currentTaskRequest = null,
                            runPhase = RunPhase.COMPLETED,
                            recovery = settledRecovery,
                            liveThinking = false,
                        )
                    }
                }
                is RuntimeEvent.SessionFailed -> {
                    val finishedAt = System.currentTimeMillis()
                    val displayReason = localizedFailureReason(event.reason)
                    attachTaskDuration(
                        finishWorkSegment(
                            appendWorkItem(current, ActivityItem("Task stopped", displayReason)),
                            finishedAt,
                        ),
                        finishedAt,
                    ).copy(
                        isRunning = false,
                        activeSessionId = null,
                        pendingApproval = null,
                        runPhase = RunPhase.FAILED,
                        liveThinking = false,
                        toastMessage = displayReason.takeIf {
                            event.reason.contains("user not found", true) ||
                                event.reason.contains("API key", true) ||
                                event.reason.contains("authentication", true)
                        },
                        activity = listOf(ActivityItem("Task stopped", displayReason)) + current.activity,
                        taskFinishedAtMillis = finishedAt,
                        currentTaskRequest = null,
                    )
                }
            }
        }
        if (terminalEventForActiveSession) {
            activeRuntimeRequest = null
            failedApiKeyIds.clear()
            steeringToFollowUp = false
            // The task is over, so anything still queued has been applied or dropped.
            clearInterjections()
            // The buffer has already been flushed into the timeline; drop the batching
            // deadline too, so the next run's first token is written immediately.
            streamCoalescer.reset()
            streamingSessionId = null
            if (pendingFollowUps.isNotEmpty()) {
                viewModelScope.launch {
                    delay(150)
                    if (!_state.value.isRunning) startNextFollowUp()
                }
            } else {
                scheduleIdleProcessCleanup()
            }
        }
        if (event is RuntimeEvent.FilesChanged || event is RuntimeEvent.SessionCompleted) {
            _state.value.activeProject?.id?.let { projectId ->
                if (event is RuntimeEvent.FilesChanged) invalidateFolderMetadata(projectId, event.paths)
                touchProject(projectId)
            }
            refreshProjectFiles()
        }
        // Save every visible reasoning/tool transition, not only assistant text and
        // final results. If Android kills the process, the last displayed timeline
        // is restored as an interrupted work block rather than disappearing.
        persistMessages(includeLiveProcess = true)
        val pendingLaunch = deferredBuildTarget
        if (pendingLaunch != null) {
            val (proj, pending) = pendingLaunch
            runDeferredCloudCompletion(proj, pending)
        } else if (event is RuntimeEvent.SessionCompleted) {
            maybeAutoPublishAndroidProject()
        }
        // Strictly notify Android ONLY AFTER:
        // 1) Final summary has been completely flushed, committed to chat, and persisted, AND
        // 2) No Cloud/APK build is running or waiting to finish!
        if (event is RuntimeEvent.SessionCompleted || event is RuntimeEvent.SessionFailed) {
            turnHadCodeOrToolWork = false
            val buildStillInProgress = deferCompletionForCloudBuild ||
                _state.value.cloudBuildRunning ||
                _state.value.pendingCloudCompletion != null ||
                cloudBuildJob?.isActive == true
            if (!buildStillInProgress) {
                val projectName = _state.value.activeProject?.name.orEmpty()
                finishAgentRunForegroundService(
                    detail = if (event is RuntimeEvent.SessionFailed) {
                        str(R.string.rt_exec_could_not_finish)
                    } else {
                        str(R.string.rt_exec_finished_in, projectName)
                    },
                    failed = event is RuntimeEvent.SessionFailed,
                )
            }
        }
    }

    private fun retryWithNextApiKey(event: RuntimeEvent.SessionFailed): Boolean {
        val current = _state.value
        if (current.agentKind == AgentKind.ANTIGRAVITY) return false
        if (!current.isRunning || current.activeSessionId != event.sessionId) return false
        // A rate limit is the supervisor's to retry (it honours Retry-After); only a failure of the
        // key itself rotates. ApiKeyRotation owns that classification.
        if (!ApiKeyRotation.isRotationCandidate(event.reason)) return false
        val request = activeRuntimeRequest ?: return false
        val credentials = vault.credentials(request.provider.kind.name)
        val active = ApiKeyRotation.activeKey(credentials) ?: return false
        failedApiKeyIds += active.id
        val next = ApiKeyRotation.selectNext(credentials, failedApiKeyIds) ?: return false
        if (!vault.activate(request.provider.kind.name, next.id)) return false
        _state.update {
            it.copy(
                activeSessionId = null,
                activeApiKeyName = next.name,
                toastMessage = str(R.string.vm_key_switched_toast, active.name, next.name),
                liveProcess = it.liveProcess + ActivityItem(str(R.string.vm_api_key_switched), str(R.string.vm_using_key, next.name), true),
            )
        }
        viewModelScope.launch {
            kotlinx.coroutines.delay(300)
            // Rotate through the same supervisor that owns every other run. Starting the
            // bridge directly here used to create a second, unsupervised session: no watchdog
            // was armed for it, so a rotated key that then stalled waited for ever. The host
            // also keeps the current task's request intact, so the work continues rather than
            // starting from nothing.
            val started = AgentRunHost.startSession(
                kind = current.agentKind,
                chatId = current.activeChatId,
                projectId = request.project.id,
                projectSlug = request.project.slug,
                projectKind = request.project.kind,
                prompt = request.prompt,
                conversationHistory = request.history,
                provider = request.provider,
                selectedSkill = request.selectedSkill,
            ) { error ->
                _state.update {
                    clearedRunState(it).copy(
                        toastMessage = error.message ?: str(R.string.cloud_build_failed_title),
                    )
                }
            }
            if (!started) {
                // The host was not installed (should not happen); fall back to the bridge.
                request.runtime.startSession(
                    request.project.id,
                    request.project.slug,
                    request.project.kind,
                    request.prompt,
                    request.history,
                    request.provider,
                    request.selectedSkill,
                )
            }
        }
        return true
    }

    /**
     * Runtime bridges report failures in English (matched by [ApiKeyRotation.isRotationCandidate]
     * and the toast check), so known reasons are translated only for display.
     */
    private fun localizedFailureReason(reason: String): String {
        val trimmed = reason.trim()
        Regex("^No API key is saved for (.+)\\.$").matchEntire(trimmed)?.let { match ->
            val name = match.groupValues[1]
            val kind = ProviderKind.entries.firstOrNull { it.title == name }
            return str(R.string.md_reason_no_api_key, kind?.localizedTitle(getApplication()) ?: name)
        }
        Regex("^(Claude Code|DeepSeek Harness) stopped with exit code (-?\\d+)$").matchEntire(trimmed)?.let { match ->
            return str(R.string.md_reason_agent_exit_code, match.groupValues[1], match.groupValues[2].toInt())
        }
        Regex("^Antigravity exited with code (-?\\d+)$").matchEntire(trimmed)?.let { match ->
            return str(R.string.md_reason_antigravity_exit_code, match.groupValues[1].toInt())
        }
        return when (trimmed) {
            "Stopped by user" -> str(R.string.md_reason_stopped_by_user)
            "User not found. Check the API key and provider account." -> str(R.string.md_reason_user_not_found)
            "The provider rejected the saved API key." -> str(R.string.md_reason_key_rejected)
            "Runtime verification failed. Nothing unverified was executed." -> str(R.string.md_reason_verification_failed)
            "The real Claude Code runtime could not start." -> str(R.string.md_reason_claude_could_not_start)
            "Claude Code reported an error" -> str(R.string.md_reason_claude_reported_error)
            "Antigravity CLI is not installed." -> str(R.string.md_reason_antigravity_cli_missing_short)
            "Antigravity needs Google sign-in. Open Settings → Coding agent." -> str(R.string.md_reason_antigravity_signin)
            "Your Antigravity account is out of credits. Check the account plan or wait for credits to reset." -> str(R.string.md_reason_antigravity_no_credits)
            "Antigravity reached the 60-minute task limit. Your files were kept." -> str(R.string.md_reason_antigravity_time_limit)
            "The selected Antigravity model is unavailable. Refresh models in Settings." -> str(R.string.md_reason_antigravity_model_unavailable)
            "Antigravity could not complete the task." -> str(R.string.md_reason_antigravity_failed)
            "Claude subscription login is not supported by DeepSeek Harness. Pick a key-based provider in Settings." -> str(R.string.vm_dsh_claude_unsupported)
            "DeepSeek Harness stopped before processing the prompt" -> str(R.string.md_reason_dsh_stopped_before_prompt)
            "No API key reached DeepSeek Harness. Re-save the provider key in Settings." -> str(R.string.md_reason_dsh_no_key)
            "DeepSeek Harness could not start." -> str(R.string.md_reason_dsh_could_not_start)
            "DeepSeek Harness reported an unspecified error" -> str(R.string.md_reason_dsh_unspecified)
            "DeepSeek Harness turn failed" -> str(R.string.md_reason_dsh_turn_failed)
            "DeepSeek Harness was blocked from completing the task" -> str(R.string.md_reason_dsh_blocked)
            "No Claude subscription token is saved. Add one from Agent → AI provider." -> str(R.string.md_reason_no_claude_token)
            "DeepSeek Harness is not installed. Open Settings → Coding agent to install it." -> str(R.string.md_reason_dsh_not_installed)
            "Antigravity CLI is not installed. Open Settings → Coding agent to install it." -> str(R.string.md_reason_antigravity_not_installed)
            "Antigravity did not answer. Try again." -> str(R.string.vm_antigravity_no_answer)
            else -> describedFailure(trimmed)
        }
    }

    /**
     * Turns a raw runtime message into a stated cause the user can act on.
     *
     * Anything the exact matches above did not recognise used to be shown verbatim, which meant an
     * English sentence like "read ECONNRESET" or "429 Too Many Requests" appeared untranslated and
     * with no explanation. A cause is attached instead — authentication, network, rate limit,
     * provider error or runtime error — and the original text is kept after it, so the screen
     * always names the failure class without hiding the detail that makes it diagnosable.
     */
    private fun describedFailure(reason: String): String {
        if (reason.isBlank()) return str(R.string.run_failure_unknown)
        if (reason == com.orqen.harness.runtime.EMPTY_ANSWER_REASON) {
            return str(R.string.run_failure_empty_answer)
        }
        val category = when (RunFailureClassifier.classify(reason)) {
            RunFailureKind.AUTHENTICATION -> R.string.run_failure_authentication
            RunFailureKind.CONFIGURATION -> R.string.run_failure_runtime
            RunFailureKind.USER_CANCELLED -> R.string.run_failure_cancelled
            RunFailureKind.TRANSIENT -> if (looksLikeRateLimit(reason)) {
                R.string.run_failure_rate_limit
            } else {
                R.string.run_failure_network
            }
            RunFailureKind.UNKNOWN -> R.string.run_failure_unknown
        }
        return str(R.string.run_failure_with_detail, str(category), reason.take(400))
    }

    private fun looksLikeRateLimit(reason: String): Boolean {
        val text = reason.lowercase()
        return "429" in text || "rate limit" in text || "rate_limit" in text ||
            "too many requests" in text || "overloaded" in text
    }

    private fun touchProject(projectId: String) {
        val now = System.currentTimeMillis()
        _state.update { current ->
            val updatedProjects = current.projects.map { p ->
                if (p.id == projectId) p.copy(updatedAtMillis = now) else p
            }
            val active = if (current.activeProject?.id == projectId) current.activeProject?.copy(updatedAtMillis = now) else current.activeProject
            current.copy(projects = updatedProjects, activeProject = active)
        }
        preferences.saveProjects(_state.value.projects)
    }

    private fun persistMessages(includeLiveProcess: Boolean = true) {
        val current = _state.value
        val project = current.activeProject ?: return
        val chatId = current.activeChatId ?: return
        val liveItems = if (includeLiveProcess) {
            current.liveProcess.takeLast(MAX_VISIBLE_WORK_ITEMS)
                .map(::boundedActivityItem)
                .filterNot(::isNoisyRuntimeItem)
        } else {
            emptyList()
        }
        val messages = if (liveItems.isEmpty() && !current.liveThinking) {
            current.messages
        } else {
            val startedAt = current.workSegmentStartedAtMillis ?: current.taskStartedAtMillis ?: System.currentTimeMillis()
            current.messages + ChatMessage(
                id = "interrupted-${current.activeSessionId ?: chatId}",
                fromUser = false,
                text = "",
                workItems = liveItems.map { it.copy(isComplete = true) } + ActivityItem(
                    str(R.string.vm_task_interrupted),
                    str(R.string.vm_task_interrupted_detail),
                ),
                workedMillis = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L),
            )
        }
        transcriptWrites.trySend(TranscriptWrite(project.id, chatId, messages))
        // The partial answer is checkpointed alongside the transcript, so a restart can pick up
        // the sentence the model was in the middle of instead of starting the reply over. Only
        // while a task is actually in flight, so ordinary browsing does not write every time.
        if (!current.isRunning) return
        val partial = current.liveAnswer.takeLast(MAX_CHECKPOINT_PARTIAL_CHARS)
        updateTaskCheckpoint { checkpoint ->
            val changedFiles = current.activity
                .map { it.title }
                .filter { it.isNotBlank() }
                .takeLast(MAX_CHECKPOINT_STEPS)
            checkpoint.copy(
                partialAssistantResponse = partial,
                completedSteps = (checkpoint.completedSteps + changedFiles)
                    .distinct()
                    .takeLast(MAX_CHECKPOINT_STEPS),
            )
        }
    }

    private fun boundedActivityItem(item: ActivityItem): ActivityItem {
        if (item.detail.length <= MAX_ACTIVITY_DETAIL_CHARS) return item
        return item.copy(
            detail = "… Earlier output omitted …\n" + item.detail.takeLast(MAX_ACTIVITY_DETAIL_CHARS),
        )
    }

    private fun updateActiveChatTitle(prompt: String) {
        val project = _state.value.activeProject ?: return
        val chatId = _state.value.activeChatId ?: return
        val now = System.currentTimeMillis()
        val newChatTitle = str(R.string.vm_new_chat)
        val title = prompt.replace(Regex("\\s+"), " ").trim().let {
            if (it.length <= 42) it else it.take(39).trimEnd() + "…"
        }
        _state.update { current ->
            val chats = current.projectChats.map { chat ->
                if (chat.id == chatId) {
                    chat.copy(
                        title = if (chat.title == "New chat" || chat.title == newChatTitle) title else chat.title,
                        updatedAtMillis = now,
                    )
                } else chat
            }.sortedByDescending { it.updatedAtMillis }
            current.copy(projectChats = chats)
        }
        preferences.saveProjectChats(project.id, _state.value.projectChats)
    }

    override fun onCleared() {
        stopAndroidLogcat()
        // The run keeps going in the host; detaching lets it keep the answer for the next screen.
        AgentRunHost.detachClient()
        super.onCleared()
    }

    companion object {
        /**
         * Exit code reported when a git operation had to be killed at its ceiling.
         *
         * Kept distinct from a real exit status so the classifier can say "timed out" instead of
         * blaming the repository.
         */
        private const val CLONE_TIMEOUT_EXIT = -2

        private const val KEEP_RECENT_MESSAGES_AFTER_COMPACTION = 6
        private const val MAX_PERMISSION_DETAIL_CHARS = 160
        private const val MAX_PERMISSION_SCOPE_CHARS = 120
        private const val MAX_COMPACT_SUMMARY_CHARS = 6_000

        /** A long-running agent can poll a managed command hundreds of times. Keep the chat
         * responsive by retaining the latest useful steps instead of composing an unbounded list. */
        private const val MAX_VISIBLE_WORK_ITEMS = 32
        private val DEFERRED_FOLDER_METADATA_NAMES = setOf(".git", ".gradle", "build", "node_modules")
        /** Upper bound on entries visited while looking for a folder's newest change. */
        private const val FOLDER_SCAN_BUDGET = 2_000
        private const val FOLDER_SCAN_MAX_DEPTH = 6
        private const val MAX_ACTIVITY_DETAIL_CHARS = 8_000

        /** How much of the streaming answer is kept in the checkpoint for a resume. */
        private const val MAX_CHECKPOINT_PARTIAL_CHARS = 4_000

        /** How many finished steps the checkpoint carries, newest last. */
        private const val MAX_CHECKPOINT_STEPS = 40
        private const val NOISY_ITEM_SCAN_CHARS = 320
        private const val TRANSCRIPT_WRITE_DEBOUNCE_MS = 500L
        private const val DRAFT_WRITE_DEBOUNCE_MS = 350L
        private const val DIAGNOSTICS_REFRESH_COOLDOWN_MS = 1_000L
        private const val RECENT_EXIT_CACHE_MS = 60_000L
        private const val MINIMUM_INITIALIZATION_SCREEN_MS = 3_000L
        private const val MAX_EDITABLE_FILE_BYTES = 512_000L
        private const val MAX_PROJECT_TERMINAL_HISTORY = 100
        private const val MAX_PROJECT_TERMINAL_OUTPUT = 200_000
        private const val MAX_ANDROID_BUILD_LOG = 300_000
        private const val MAX_LOGCAT_LINES = 5_000
        private const val MEMORY_PRESSURE_TERMINAL_LINES = 20
        private const val MEMORY_PRESSURE_LOGCAT_LINES = 500
        private const val MEMORY_PRESSURE_TEXT_CHARS = 64 * 1024
        const val LOGCAT_GRANT_COMMAND = "adb shell pm grant com.orqen.harness android.permission.READ_LOGS"
        private const val MAX_ATTACHMENTS_PER_MESSAGE = 5
        private const val MAX_PROCESS_OUTPUT_BYTES = 512 * 1024
        private const val ANTIGRAVITY_MODELS_TIMEOUT_MS = 90_000L
        private const val ANTIGRAVITY_MODELS_MAX_AGE_MS = 24 * 60 * 60_000L
        private const val MAX_ATTACHMENT_BYTES = 25L * 1024L * 1024L
        private const val MAX_UPLOAD_BYTES = 8L * 1024L * 1024L * 1024L
        private const val MAX_IMPORTED_PROJECT_BYTES = 8L * 1024L * 1024L * 1024L
        private const val MAX_IMPORTED_ZIP_ENTRIES = 100_000
        private const val LEGACY_GITHUB_TOKEN_KEY = "GITHUB_APP"
        private const val IDLE_PROCESS_CLEANUP_DELAY_MS = 3 * 60_000L
        private const val GITHUB_DEVICE_URL = "https://github.com/login/device"
        private val GITHUB_DEVICE_CODE = Regex("\\b[A-Z0-9]{4}-[A-Z0-9]{4}\\b")
        private const val TEST_PROVIDER_DEFAULTS_VERSION = 1
        private const val TEST_OPENROUTER_BASE_URL = "https://openrouter.ai/api"
        private const val TEST_OPENROUTER_MODEL = "stealth/ox-alpha"
    }

    /**
     * Long-press → "Edit" on a user message: puts that text back into the composer, replacing the
     * unsent draft, so the user can change it and send it again. Chat history is untouched.
     */
    fun editComposerText(text: String) {
        if (_state.value.activeProject != null && _state.value.activeChatId != null) {
            updateChatDraft(text)
        } else {
            _state.update { it.copy(chatDraft = text) }
        }
    }

    /**
     * Long-press → "Edit" on an assistant message: swaps the displayed text for an edited copy that
     * keeps the same id and position. It never starts an agent session and never runs a tool — the
     * transcript is simply persisted with the new text.
     */
    fun editAssistantMessageCopy(messageId: String, newText: String) {
        if (messageId.isBlank()) return
        val existing = _state.value.messages.firstOrNull { !it.fromUser && it.id == messageId } ?: return
        if (existing.text == newText) return
        _state.update { current ->
            current.copy(
                messages = current.messages.map { message ->
                    if (!message.fromUser && message.id == messageId) {
                        message.copy(
                            text = newText,
                            edited = true,
                            // Keep the answer exactly as the agent wrote it the first time.
                            originalText = message.originalText ?: message.text,
                        )
                    } else {
                        message
                    }
                },
            )
        }
        persistMessages()
    }
}

/**
 * Pulls model ids out of `agy models` output. Tolerates bullets ("*", "-", "•", ">"), a header
 * line, and "Display Name (model-id)" rows so new model families appear as agy lists them.
 */
internal fun parseAntigravityModelList(lines: Sequence<String>): List<String> {
    val id = Regex("[a-z0-9][a-z0-9._-]*[a-z0-9]")
    val inParentheses = Regex("\\(([a-z0-9][a-z0-9._-]*[a-z0-9])\\)")
    return lines.mapNotNull { raw ->
        val line = raw.trim().trimStart('*', '-', '•', '>', '·', ' ', '\t').trim()
        if (line.isEmpty() || line.endsWith(":") || line.startsWith("error", ignoreCase = true)) return@mapNotNull null
        inParentheses.find(line)?.groupValues?.get(1)?.takeIf { it.contains('-') }
            ?: line.split(Regex("\\s+"), limit = 2).first().takeIf { token ->
                id.matches(token) && token.contains('-')
            }
    }.distinct().toList()
}

/** Bash script for the Files tab's "Commit & push" action. [message] is quoted safely. */
internal fun gitCommitAndPushScript(message: String, ghPath: String): String {
    val quotedMessage = "'" + message.replace("'", "'\\''") + "'"
    return """
        set -u
        gh=${'$'}{MH_GH:-$ghPath}
        if ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
          echo "This project is not a Git repository."; exit 1
        fi
        login=""
        if [ -x "${'$'}gh" ] && "${'$'}gh" auth status >/dev/null 2>&1; then
          "${'$'}gh" auth setup-git >/dev/null 2>&1 || true
          login=${'$'}("${'$'}gh" api user --jq .login 2>/dev/null || true)
        fi
        git config user.name >/dev/null 2>&1 || git config user.name "${'$'}{login:-Orqen}"
        git config user.email >/dev/null 2>&1 || git config user.email "${'$'}{login:-orqen}@users.noreply.github.com"
        git add -A || exit 1
        if git diff --cached --quiet; then
          echo "Nothing new to commit."
        else
          git commit -m $quotedMessage || exit 1
        fi
        if ! git remote get-url origin >/dev/null 2>&1; then
          echo "No 'origin' remote is set. Add one with: git remote add origin <url>"; exit 1
        fi
        GIT_TERMINAL_PROMPT=0 git push -u origin HEAD
    """.trimIndent() + "\n"
}

