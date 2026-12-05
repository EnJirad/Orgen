package com.orqen.harness.cloud

/**
 * Central lifecycle of ONE user task, from the moment the agent starts thinking until the
 * Android completion notification has been sent.
 *
 * This is the single source of truth for "what is happening right now". Before it existed the
 * Top App Bar Android icon was derived from four unrelated booleans (`cloudBuildRunning`,
 * `isRunning`, `androidBuildPhase`, `latestApkVerified`) and there was no state that meant
 * "the agent is finished but the task is not", which is exactly how a turn could be reported
 * as completed while its APK was still being built.
 *
 * Ordering rules encoded here (they are the acceptance criteria of the task):
 *  1. An agent session that ends is NOT a completed task. [SUMMARIZING] covers the window in
 *     which the build/APK is done but the final summary has not been persisted yet.
 *  2. [COMPLETED] is only reachable once the summary has been persisted AND the APK (when the
 *     task needed one) has been verified.
 *  3. [FAILED] is reserved for states that cannot continue: a build that exhausted its repair
 *     budget, a blocked/unrecoverable error, or a cancelled task. A build failure that the
 *     agent is currently repairing stays in [REPAIRING], never [FAILED].
 */
enum class TaskLifecycleState {
    IDLE,
    THINKING,
    CODING,
    PUSHING,
    WAITING_FOR_BUILD,
    BUILDING,
    REPAIRING,
    DOWNLOADING,
    VERIFYING,
    SUMMARIZING,
    COMPLETED,
    FAILED,
    ;

    /** True while the task is still being worked on (spinner states). */
    val isActive: Boolean
        get() = this == THINKING || this == CODING || this == PUSHING ||
            this == WAITING_FOR_BUILD || this == BUILDING || this == REPAIRING ||
            this == DOWNLOADING || this == VERIFYING || this == SUMMARIZING

    /** True once nothing else will happen without user input. */
    val isTerminal: Boolean get() = this == COMPLETED || this == FAILED

    /** True when the agent is producing code/text (no APK work in flight). */
    val isAgentWorking: Boolean get() = this == THINKING || this == CODING
}

/**
 * Every signal the lifecycle needs, already reduced to plain booleans/enums so the resolver can
 * be exercised by JVM unit tests without Android, Compose or a running coroutine scope.
 */
data class TaskLifecycleSignals(
    /** An agent session is running right now. */
    val agentRunning: Boolean = false,
    /** The agent has started emitting reasoning / text for this turn. */
    val agentThinking: Boolean = false,
    /** This turn already touched code, ran tools or changed files. */
    val agentWroteCode: Boolean = false,
    /** Repository push / preparation is in flight. */
    val pushing: Boolean = false,
    /** A cloud build run is being tracked (its own status is [cloudStatus]). */
    val cloudBuildRunning: Boolean = false,
    val cloudStatus: CloudBuildStatus = CloudBuildStatus.IDLE,
    /** Local (device) Android build phase. */
    val localBuildPhase: LocalBuildPhase = LocalBuildPhase.IDLE,
    /** APK artifact is being downloaded from the successful workflow run. */
    val apkDownloadInProgress: Boolean = false,
    /** APK artifact finished downloading but has not been verified yet. */
    val apkDownloaded: Boolean = false,
    /** APK artifact passed the size / SHA-256 / archive checks. */
    val apkVerified: Boolean = false,
    /** A held summary exists for this task: the agent is done, the task is not. */
    val pendingSummary: Boolean = false,
    /** The final summary has been written to the chat and its persistent store. */
    val summaryPersisted: Boolean = false,
    /** The build ended in a way that cannot be retried automatically. */
    val unrecoverable: Boolean = false,
) {
    /** The task needed (or is producing) an APK. */
    val touchesApk: Boolean
        get() = pushing || cloudBuildRunning || apkDownloadInProgress || apkDownloaded ||
            apkVerified || localBuildPhase != LocalBuildPhase.IDLE ||
            cloudStatus != CloudBuildStatus.IDLE || pendingSummary
}

/**
 * Device-side build phase, mirrored from `com.orqen.harness.runtime.AndroidBuildPhase` so this
 * file stays free of Android imports and remains unit-testable on a plain JVM.
 */
enum class LocalBuildPhase { IDLE, PREPARING, BUILDING, CANCELLING, SUCCEEDED, FAILED, CANCELLED }

/** Result of a single lifecycle evaluation: the state plus why it was chosen. */
data class TaskLifecycleSnapshot(
    val state: TaskLifecycleState,
    /** Short stable key for logs/diagnostics, never shown to the user verbatim. */
    val reason: String,
    val signals: TaskLifecycleSignals = TaskLifecycleSignals(),
) {
    val isActive: Boolean get() = state.isActive
    val isTerminal: Boolean get() = state.isTerminal
    val needsPopup: Boolean get() = ApkIconAppearance.resolve(state).popupEnabled
}

/**
 * Pure reducer that maps [TaskLifecycleSignals] to exactly one [TaskLifecycleState].
 *
 * Precedence (highest first) is deliberate:
 *  - a repair in progress beats a failed status (otherwise the icon would flash red while the
 *    agent is already fixing the build);
 *  - an in-flight download/verification beats "succeeded" (the run succeeds before the APK we
 *    hand to the user exists);
 *  - a persisted summary plus a verified APK is the only path to COMPLETED.
 */
object TaskLifecycle {

    fun resolve(signals: TaskLifecycleSignals): TaskLifecycleSnapshot = when {
        // 1. Agent is repairing a failed build: keep it active, never FAILED.
        isRepairing(signals) ->
            snapshot(TaskLifecycleState.REPAIRING, "agent-repairing-build", signals)

        // 2. Terminal failure with nothing running any more.
        (signals.cloudStatus == CloudBuildStatus.FAILED || signals.cloudStatus == CloudBuildStatus.BLOCKED) &&
            !signals.agentRunning && !signals.cloudBuildRunning ->
            snapshot(TaskLifecycleState.FAILED, "cloud-status-terminal:${signals.cloudStatus.name}", signals)
        signals.unrecoverable && !signals.agentRunning && !signals.cloudBuildRunning && !signals.pendingSummary ->
            snapshot(TaskLifecycleState.FAILED, "unrecoverable", signals)

        // 3. Terminal success requires BOTH the summary and (if needed) the APK.
        isCompleted(signals) ->
            snapshot(TaskLifecycleState.COMPLETED, "summary-persisted+apk-verified", signals)

        // 4. Summary is being written / the agent hands over to the build pipeline.
        signals.pendingSummary && (signals.apkVerified || !signals.touchesApk) ->
            snapshot(TaskLifecycleState.SUMMARIZING, "held-summary", signals)

        // 5. Artifact download + verification.
        signals.apkDownloadInProgress ->
            snapshot(TaskLifecycleState.DOWNLOADING, "apk-download", signals)
        signals.apkDownloaded && !signals.apkVerified ->
            snapshot(TaskLifecycleState.VERIFYING, "apk-verify", signals)

        // 6. Cloud build phases.
        signals.cloudBuildRunning || signals.cloudStatus == CloudBuildStatus.WAITING_FOR_ACTIONS ->
            snapshot(cloudState(signals), "cloud-status:${signals.cloudStatus.name}", signals)

        // 7. Push / local build.
        signals.pushing -> snapshot(TaskLifecycleState.PUSHING, "push", signals)
        signals.localBuildPhase == LocalBuildPhase.PREPARING ||
            signals.localBuildPhase == LocalBuildPhase.BUILDING ||
            signals.localBuildPhase == LocalBuildPhase.CANCELLING ->
            snapshot(TaskLifecycleState.BUILDING, "local-build:${signals.localBuildPhase.name}", signals)

        // 8. Local build finished.
        signals.localBuildPhase == LocalBuildPhase.SUCCEEDED && signals.summaryPersisted ->
            snapshot(TaskLifecycleState.COMPLETED, "local-build-succeeded", signals)
        signals.localBuildPhase == LocalBuildPhase.FAILED ||
            signals.localBuildPhase == LocalBuildPhase.CANCELLED ->
            snapshot(TaskLifecycleState.FAILED, "local-build-failed", signals)

        // 9. Agent work.
        signals.agentRunning && (signals.agentWroteCode || !signals.agentThinking) ->
            snapshot(TaskLifecycleState.CODING, "agent-coding", signals)
        signals.agentRunning ->
            snapshot(TaskLifecycleState.THINKING, "agent-thinking", signals)

        else -> snapshot(TaskLifecycleState.IDLE, "idle", signals)
    }

    /**
     * True when the agent is running because it is fixing a failed build. A repair always wins
     * over the failure status: the build record still says FAILED while the agent is already
     * working on it, and the icon must not flash red in that window.
     */
    private fun isRepairing(signals: TaskLifecycleSignals): Boolean =
        signals.agentRunning &&
            (signals.cloudStatus == CloudBuildStatus.AI_FIXING || signals.cloudStatus == CloudBuildStatus.ANALYZING_ERROR)

    /**
     * COMPLETED requires a persisted summary; when the task produced an APK the artifact must
     * also be verified. A task with an APK still downloading can never read as completed.
     */
    private fun isCompleted(signals: TaskLifecycleSignals): Boolean {
        if (!signals.summaryPersisted) return false
        if (signals.agentRunning || signals.cloudBuildRunning || signals.pushing) return false
        if (signals.apkDownloadInProgress || (signals.apkDownloaded && !signals.apkVerified)) return false
        if (signals.pendingSummary) return false
        if (signals.unrecoverable) return false
        if (signals.cloudStatus == CloudBuildStatus.FAILED || signals.cloudStatus == CloudBuildStatus.BLOCKED) return false
        return true
    }

    private fun cloudState(signals: TaskLifecycleSignals): TaskLifecycleState = when (signals.cloudStatus) {
        CloudBuildStatus.PREPARING_REPOSITORY, CloudBuildStatus.PUSHING_CHANGES -> TaskLifecycleState.PUSHING
        CloudBuildStatus.WAITING_FOR_ACTIONS -> TaskLifecycleState.WAITING_FOR_BUILD
        CloudBuildStatus.BUILDING_APK, CloudBuildStatus.RUNNING_TESTS -> TaskLifecycleState.BUILDING
        CloudBuildStatus.DOWNLOADING_APK -> TaskLifecycleState.DOWNLOADING
        CloudBuildStatus.ANALYZING_ERROR, CloudBuildStatus.AI_FIXING -> TaskLifecycleState.REPAIRING
        CloudBuildStatus.SUCCEEDED -> if (signals.pendingSummary) TaskLifecycleState.SUMMARIZING else TaskLifecycleState.COMPLETED
        CloudBuildStatus.FAILED, CloudBuildStatus.BLOCKED -> TaskLifecycleState.FAILED
        CloudBuildStatus.IDLE -> TaskLifecycleState.IDLE
    }

    private fun snapshot(state: TaskLifecycleState, reason: String, signals: TaskLifecycleSignals) =
        TaskLifecycleSnapshot(state = state, reason = reason, signals = signals)
}

/** Colour token for the Top App Bar Android icon (mapped to a Compose `Color` by the UI). */
enum class ApkIconColor { NEUTRAL, ORANGE, GREEN, RED }

/** Motion applied to the Top App Bar Android icon. */
enum class ApkIconMotion {
    /** Static icon, no animation at all. */
    NONE,
    /** Slow breathing scale + travelling dots: the agent is thinking. */
    BREATHING_WITH_DOTS,
    /** Faster pulse plus an orbiting dot: the agent is writing code or pushing. */
    WORKING,
    /** Continuous rotating ring around the icon: a build is running. */
    SPINNER,
    /** Gentle opacity pulse while the artifact is transferred/verified or the summary is written. */
    TRANSFER,
    /** One-shot pop: the task just completed. */
    COMPLETE,
}

/**
 * Visual description of the Top App Bar Android icon for one lifecycle state.
 *
 * Kept as a pure value object so the exact behaviour demanded by the specification can be unit
 * tested without Compose:
 *  - IDLE / up-to-date  -> NEUTRAL, NONE, popup enabled
 *  - THINKING           -> NEUTRAL, BREATHING_WITH_DOTS, popup DISABLED, click swallowed
 *  - CODING / PUSHING   -> ORANGE, WORKING
 *  - BUILDING / REPAIRING -> ORANGE, SPINNER (rotating ring)
 *  - DOWNLOADING / VERIFYING -> ORANGE, TRANSFER
 *  - SUMMARIZING        -> ORANGE, TRANSFER
 *  - COMPLETED          -> GREEN, COMPLETE, check badge
 *  - FAILED             -> RED, NONE
 */
data class ApkIconAppearance(
    val color: ApkIconColor,
    val motion: ApkIconMotion,
    /** Renders the three travelling dots inside the icon. */
    val thinkingDots: Boolean,
    /** Renders the rotating ring around the icon. */
    val spinningRing: Boolean,
    /** Renders a check badge in the icon corner. */
    val checkBadge: Boolean,
    /** Tapping the icon opens the APK Build Manager popup. */
    val popupEnabled: Boolean,
    /** The icon reacts to taps at all. THINKING deliberately does not. */
    val clickable: Boolean,
) {
    companion object {
        fun resolve(state: TaskLifecycleState): ApkIconAppearance = when (state) {
            TaskLifecycleState.IDLE -> ApkIconAppearance(
                color = ApkIconColor.NEUTRAL,
                motion = ApkIconMotion.NONE,
                thinkingDots = false,
                spinningRing = false,
                checkBadge = false,
                popupEnabled = true,
                clickable = true,
            )
            TaskLifecycleState.THINKING -> ApkIconAppearance(
                color = ApkIconColor.NEUTRAL,
                motion = ApkIconMotion.BREATHING_WITH_DOTS,
                thinkingDots = true,
                spinningRing = false,
                checkBadge = false,
                // The specification is explicit: while the agent is thinking, tapping the icon
                // must NOT open the build popup.
                popupEnabled = false,
                clickable = false,
            )
            TaskLifecycleState.CODING, TaskLifecycleState.PUSHING -> ApkIconAppearance(
                color = ApkIconColor.ORANGE,
                motion = ApkIconMotion.WORKING,
                thinkingDots = true,
                spinningRing = false,
                checkBadge = false,
                popupEnabled = true,
                clickable = true,
            )
            TaskLifecycleState.WAITING_FOR_BUILD, TaskLifecycleState.BUILDING, TaskLifecycleState.REPAIRING -> ApkIconAppearance(
                color = ApkIconColor.ORANGE,
                motion = ApkIconMotion.SPINNER,
                thinkingDots = false,
                spinningRing = true,
                checkBadge = false,
                popupEnabled = true,
                clickable = true,
            )
            TaskLifecycleState.DOWNLOADING, TaskLifecycleState.VERIFYING, TaskLifecycleState.SUMMARIZING -> ApkIconAppearance(
                color = ApkIconColor.ORANGE,
                motion = ApkIconMotion.TRANSFER,
                thinkingDots = false,
                spinningRing = false,
                checkBadge = false,
                popupEnabled = true,
                clickable = true,
            )
            TaskLifecycleState.COMPLETED -> ApkIconAppearance(
                color = ApkIconColor.GREEN,
                motion = ApkIconMotion.COMPLETE,
                thinkingDots = false,
                spinningRing = false,
                checkBadge = true,
                popupEnabled = true,
                clickable = true,
            )
            TaskLifecycleState.FAILED -> ApkIconAppearance(
                color = ApkIconColor.RED,
                motion = ApkIconMotion.NONE,
                thinkingDots = false,
                spinningRing = false,
                checkBadge = false,
                popupEnabled = true,
                clickable = true,
            )
        }
    }
}

/**
 * What the Top App Bar popup is allowed to show.
 *
 * When the APK installed on this device is byte-identical to the newest verified build, the card
 * must collapse to a single "you are on the latest version" line: no install button, no stale
 * build details, no leftover progress. [APK_UP_TO_DATE] is the only state that does that.
 */
enum class TopBarApkPopupContent {
    /** Nothing has been built yet for this project. */
    EMPTY,

    /** Installed APK == newest verified APK: only the "latest version" line is shown. */
    APK_UP_TO_DATE,

    /** A new APK exists and the installed app is older / not installed: full details + install. */
    APK_AVAILABLE,

    /** Work is in flight: progress, real status and (when available) the install button. */
    BUILDING,

    /** The task failed in a way that needs the user: error + retry. */
    FAILED_BLOCKED,
    ;

    val showsInstallAction: Boolean get() = this == APK_AVAILABLE || this == BUILDING
}

/**
 * Decides the popup content from the lifecycle state and the APK identity comparison.
 *
 * [identityMatches] must be a real identity comparison (package name, version code, version name,
 * signing certificate and APK fingerprint) — never a timestamp comparison.
 */
fun resolveTopBarApkPopupContent(
    state: TaskLifecycleState,
    hasRecord: Boolean,
    hasApk: Boolean,
    identityMatches: Boolean,
): TopBarApkPopupContent = when {
    state.isActive && (state == TaskLifecycleState.BUILDING || state == TaskLifecycleState.REPAIRING ||
        state == TaskLifecycleState.WAITING_FOR_BUILD || state == TaskLifecycleState.PUSHING ||
        state == TaskLifecycleState.DOWNLOADING || state == TaskLifecycleState.VERIFYING ||
        state == TaskLifecycleState.SUMMARIZING) -> TopBarApkPopupContent.BUILDING
    state == TaskLifecycleState.THINKING || state == TaskLifecycleState.CODING -> TopBarApkPopupContent.EMPTY
    state == TaskLifecycleState.FAILED -> TopBarApkPopupContent.FAILED_BLOCKED
    !hasRecord && !hasApk -> TopBarApkPopupContent.EMPTY
    hasApk && identityMatches -> TopBarApkPopupContent.APK_UP_TO_DATE
    hasApk -> TopBarApkPopupContent.APK_AVAILABLE
    else -> TopBarApkPopupContent.BUILDING
}

/**
 * Identity of one APK, independent of when it was built.
 *
 * The specification forbids deciding "same version" from a build timestamp. Two APKs are the same
 * version only when the package name, version code, version name, signing certificate and the
 * APK fingerprint (SHA-256 of the file bytes) all agree.
 */
data class ApkIdentity(
    val packageName: String? = null,
    val versionCode: Long? = null,
    val versionName: String? = null,
    /** SHA-256 of the signing certificate, lower-case hex, no separators. */
    val certificateSha256: String? = null,
    /** SHA-256 of the APK file bytes, lower-case hex. */
    val fingerprintSha256: String? = null,
) {
    val isUsable: Boolean get() = !packageName.isNullOrBlank() && versionCode != null
}

/**
 * True when the APK installed on the device IS the APK Orqen last built.
 *
 * Every field that is available on both sides must match. A missing value on either side makes
 * the comparison inconclusive and therefore NOT a match — reporting "up to date" by default
 * would hide a genuinely newer build from the user.
 */
fun apkIdentityMatches(installed: ApkIdentity?, built: ApkIdentity?): Boolean {
    if (installed == null || built == null) return false
    if (!installed.isUsable || !built.isUsable) return false
    if (installed.packageName != built.packageName) return false
    if (installed.versionCode != built.versionCode) return false
    if (!installed.versionName.isNullOrBlank() && !built.versionName.isNullOrBlank() &&
        installed.versionName != built.versionName
    ) {
        return false
    }
    val installedCert = installed.certificateSha256?.takeIf(String::isNotBlank)
    val builtCert = built.certificateSha256?.takeIf(String::isNotBlank)
    if (installedCert != null && builtCert != null && !installedCert.equals(builtCert, ignoreCase = true)) {
        return false
    }
    val installedFingerprint = installed.fingerprintSha256?.takeIf(String::isNotBlank)
    val builtFingerprint = built.fingerprintSha256?.takeIf(String::isNotBlank)
    if (installedFingerprint != null && builtFingerprint != null) {
        return installedFingerprint.equals(builtFingerprint, ignoreCase = true)
    }
    // Without a fingerprint we can only trust an exact version match.
    return true
}
