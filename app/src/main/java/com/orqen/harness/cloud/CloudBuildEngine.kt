package com.orqen.harness.cloud

import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

data class CloudBuildConfig(
    val maxRepairAttempts: Int = DEFAULT_MAX_REPAIR_ATTEMPTS,
    val runTimeoutMs: Long = 30 * 60_000L,
    val workflowDiscoveryTimeoutMs: Long = 5 * 60_000L,
    /** How long a push is given to queue a run before the workflow is dispatched. */
    val runDiscoveryGraceMs: Long = 90_000L,
    val initialPollMs: Long = 5_000L,
    val maxPollMs: Long = 60_000L,
    val maxIdenticalFailures: Int = 2,
    val artifactDirectory: String = ".orqen/artifacts/apk",
) {
    companion object {
        const val DEFAULT_MAX_REPAIR_ATTEMPTS = 5
    }
}

sealed interface CloudBuildOutcome {
    data class Success(val record: CloudBuildRecord, val apk: DownloadedApk) : CloudBuildOutcome
    data class Failure(
        val record: CloudBuildRecord,
        val reason: UnrecoverableBuildReason,
        val message: String,
    ) : CloudBuildOutcome
}

sealed interface RepositoryCreation {
    data class Created(val repository: ProjectRepository) : RepositoryCreation
    data class Failed(val message: String) : RepositoryCreation
}

/**
 * End-to-end GitHub Actions build orchestrator:
 * publish → monitor the exact run → repair with AI → download and verify the APK.
 *
 * All dependencies are injected so the whole flow is unit-testable without a
 * network, a device or a real GitHub account.
 */
class CloudBuildEngine(
    private val api: GitHubApi,
    private val tokenProvider: GitHubTokenProvider,
    private val store: CloudBuildStore,
    private val publisherFactory: (root: File, guestPath: String) -> ProjectPublisher,
    private val config: CloudBuildConfig = CloudBuildConfig(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val onProgress: (CloudBuildProgress) -> Unit = {},
) {

    // --- repository management ----------------------------------------------

    suspend fun createRepository(
        projectId: String,
        projectName: String,
        repositoryName: String,
        private: Boolean,
    ): RepositoryCreation {
        val token = try {
            tokenProvider.token()
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            return RepositoryCreation.Failed(error.message ?: "GitHub is not connected")
        }
        val name = sanitizeRepositoryName(repositoryName)
        if (name.isBlank()) return RepositoryCreation.Failed("Enter a valid repository name")
        return try {
            val created = api.createRepository(
                token = token,
                name = name,
                private = private,
                description = "Created by Orqen for $projectName",
            )
            val repository = ProjectRepository(
                projectId = projectId,
                fullName = created.fullName,
                htmlUrl = created.htmlUrl,
                cloneUrl = created.cloneUrl,
                defaultBranch = created.defaultBranch.ifBlank { ProjectRepository.DEFAULT_BRANCH },
                private = created.private,
                createdAtMillis = clock(),
            )
            store.saveRepository(repository)
            RepositoryCreation.Created(repository)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            val message = when {
                error is GitHubApiException && (error.unauthorized || error.forbidden) ->
                    "GitHub rejected repository creation. Reconnect GitHub and grant repository access."
                error is GitHubApiException && error.conflict ->
                    "A repository named \"$name\" already exists. Choose another name."
                error is GitHubApiException -> error.apiMessage
                else -> error.message ?: "Could not create the repository"
            }
            RepositoryCreation.Failed(message)
        }
    }

    suspend fun verifyRepositoryAccess(repository: ProjectRepository): Boolean = runCatching {
        api.repository(tokenProvider.token(), repository.fullName) != null
    }.getOrDefault(false)

    /**
     * Fetches the real latest GitHub Actions run for [projectId] so cancelling a build
     * or updating/restarting the app mid-build NEVER leaves the Build Manager stuck on an
     * old failed/interrupted run. Automatically downloads & verifies the latest succeeded APK.
     */
    suspend fun syncLatestRun(
        projectId: String,
        repository: ProjectRepository,
        root: File,
    ): CloudBuildRecord? {
        val token = runCatching { tokenProvider.token() }.getOrNull() ?: return store.loadRecord(projectId)
        val current = store.loadRecord(projectId)
        val polledAt = clock()
        val triggerInfo = WorkflowTriggerInspector.inspect(root, repository.workflowFile)
        val workflowId = runCatching { api.workflowId(token, repository.fullName, triggerInfo.workflowPath) }.getOrNull()

        val runsResult = runCatching {
            api.latestWorkflowRuns(token, repository.fullName, workflowId, repository.defaultBranch)
        }
        val syncFailure = runsResult.exceptionOrNull()
        if (syncFailure != null) {
            if (syncFailure is CancellationException) throw syncFailure
            // Never keep a spinner turning when GitHub could not be reached: record the
            // real reason so the Build Manager can say the status could not be synced.
            return persistSyncFailure(projectId, repository, current, syncFailure, polledAt)
        }

        val runs = runsResult.getOrThrow()
        val confirmed = (current ?: CloudBuildRecord(projectId = projectId, status = CloudBuildStatus.IDLE)).copy(
            repositoryFullName = current?.repositoryFullName ?: repository.fullName,
            branch = current?.branch ?: repository.defaultBranch,
            lastPollAtMillis = polledAt,
            lastSuccessfulSyncAtMillis = polledAt,
            syncError = null,
            syncRetryCount = 0,
        )
        if (runs.isEmpty()) {
            store.saveRecord(confirmed)
            return confirmed
        }

        // Bind the decision to the commit Orqen actually pushed; fall back to the
        // branch listing only while that commit has no run of its own.
        val preferredSha = current?.headSha?.takeIf(String::isNotBlank) ?: repository.lastPushedSha
        val selection = WorkflowRunSelector.select(runs, preferredSha, current?.runId)

        // 1. A run for this commit is still going: reflect it live.
        val inFlight = selection.inFlight
        if (inFlight != null) {
            val synced = confirmed.copy(
                status = if (inFlight.inProgress) CloudBuildStatus.BUILDING_APK else CloudBuildStatus.WAITING_FOR_ACTIONS,
                message = "GitHub Actions run #${inFlight.runNumber} is building",
                messageKey = if (inFlight.inProgress) CloudMessageKey.BUILDING_RUN else CloudMessageKey.WAITING_FOR_ACTIONS,
                messageArgs = if (inFlight.inProgress) listOf(inFlight.runNumber.toString()) else emptyList(),
                repositoryFullName = repository.fullName,
                branch = repository.defaultBranch,
                runId = inFlight.id,
                workflowId = inFlight.workflowId.takeIf { it > 0L } ?: workflowId,
                headSha = inFlight.headSha,
                runNumber = inFlight.runNumber,
                runHtmlUrl = inFlight.htmlUrl,
                startedAtMillis = current?.startedAtMillis?.takeIf { current.runId == inFlight.id } ?: polledAt,
                finishedAtMillis = null,
                lastError = null,
                blockedReason = null,
                updatedAtMillis = polledAt,
            )
            store.saveRecord(synced)
            onProgress(
                CloudBuildProgress(
                    projectId = projectId,
                    status = synced.status,
                    message = synced.message,
                    messageKey = synced.messageKey,
                    messageArgs = synced.messageArgs,
                    runId = synced.runId,
                    headSha = synced.headSha,
                    runNumber = synced.runNumber,
                    runHtmlUrl = synced.runHtmlUrl,
                    record = synced,
                ),
            )
            return synced
        }

        val finished = selection.finished
        // 2. The newest finished run for this commit did not succeed: report the real
        //    conclusion. Never fall back to an older commit's success.
        if (finished != null && !finished.succeeded) {
            val synced = confirmed.copy(
                status = CloudBuildStatus.FAILED,
                message = "GitHub Actions run #${finished.runNumber} ${finished.conclusionLabel}",
                messageKey = CloudMessageKey.RUN_FAILED,
                messageArgs = listOf(finished.runNumber.toString()),
                repositoryFullName = repository.fullName,
                branch = repository.defaultBranch,
                runId = finished.id,
                workflowId = finished.workflowId.takeIf { it > 0L } ?: workflowId,
                headSha = finished.headSha,
                runNumber = finished.runNumber,
                runHtmlUrl = finished.htmlUrl,
                finishedAtMillis = polledAt,
                lastError = null,
                updatedAtMillis = polledAt,
            )
            store.saveRecord(synced)
            return synced
        }

        // 3. The run succeeded: only report SUCCEEDED once the APK is on disk and verified.
        if (finished != null && finished.succeeded) {
            val alreadyVerified = current != null &&
                current.status == CloudBuildStatus.SUCCEEDED &&
                current.runId == finished.id &&
                current.apkFileExists
            if (alreadyVerified) {
                store.saveRecord(confirmed)
                return confirmed
            }
            val base = confirmed.copy(
                status = CloudBuildStatus.DOWNLOADING_APK,
                message = "Downloading the APK from run #${finished.runNumber}",
                messageKey = CloudMessageKey.DOWNLOADING_APK,
                messageArgs = listOf(finished.runNumber.toString()),
                repositoryFullName = repository.fullName,
                branch = repository.defaultBranch,
                runId = finished.id,
                workflowId = finished.workflowId.takeIf { it > 0L } ?: workflowId,
                headSha = finished.headSha,
                runNumber = finished.runNumber,
                runHtmlUrl = finished.htmlUrl,
                finishedAtMillis = polledAt,
                updatedAtMillis = polledAt,
            )
            val downloaded = downloadApk(token, repository, finished, current ?: base, root)
            val synced = if (downloaded != null) {
                base.copy(
                    status = CloudBuildStatus.SUCCEEDED,
                    message = "APK built successfully",
                    messageKey = CloudMessageKey.SUCCEEDED,
                    messageArgs = emptyList(),
                    apkPath = downloaded.file.absolutePath,
                    apkSha256 = downloaded.sha256,
                    apkSizeBytes = downloaded.sizeBytes,
                    apkPackageName = downloaded.packageName,
                    apkVersionName = downloaded.versionName,
                    lastError = null,
                    blockedReason = null,
                    updatedAtMillis = clock(),
                )
            } else {
                // GitHub finished the build but the artifact is not downloadable yet.
                // Stay in the download step so the next poll retries the same run.
                base.copy(
                    message = "Build #${finished.runNumber} succeeded; waiting for the APK artifact",
                    messageKey = CloudMessageKey.DOWNLOADING_APK,
                    lastError = "APK artifact not available yet",
                    updatedAtMillis = clock(),
                )
            }
            store.saveRecord(synced)
            return synced
        }

        store.saveRecord(confirmed)
        return confirmed
    }

    /**
     * Persists a failed status sync without pretending the build is still running.
     *
     * The last known status is kept (an in-flight build may still be advancing) but
     * [CloudBuildRecord.syncError] records why it could not be confirmed, so the UI
     * can stop the animation and offer a retry instead of spinning forever.
     */
    private fun persistSyncFailure(
        projectId: String,
        repository: ProjectRepository,
        current: CloudBuildRecord?,
        error: Throwable,
        polledAt: Long,
    ): CloudBuildRecord {
        val reason = describeSyncFailure(error)
        val base = current ?: CloudBuildRecord(projectId = projectId, status = CloudBuildStatus.IDLE)
        val next = base.copy(
            repositoryFullName = base.repositoryFullName ?: repository.fullName,
            branch = base.branch ?: repository.defaultBranch,
            lastPollAtMillis = polledAt,
            syncError = reason,
            syncRetryCount = base.syncRetryCount + 1,
            updatedAtMillis = polledAt,
        )
        store.saveRecord(next)
        return next
    }

    /** Maps a GitHub/network failure onto a cause the user and the AI can both act on. */
    internal fun describeSyncFailure(error: Throwable): String = when {
        error is GitHubApiException && error.unauthorized ->
            "GitHub rejected the token (401). Reconnect GitHub."
        error is GitHubApiException && error.rateLimited ->
            "GitHub rate limit reached. The next poll will retry."
        error is GitHubApiException && error.forbidden ->
            "GitHub denied access to this repository (403). Check the token's permissions."
        error is GitHubApiException && error.notFound ->
            "Repository or workflow not found (404). Check the repository and workflow path."
        error is GitHubApiException && error.statusCode >= 500 ->
            "GitHub is unavailable (${error.statusCode}). The next poll will retry."
        error is GitHubApiException -> error.apiMessage
        error is java.net.UnknownHostException -> "Cannot reach GitHub. Check the network connection."
        error is java.net.SocketTimeoutException -> "GitHub did not answer in time."
        error is java.io.IOException -> error.message ?: "Network error while reading GitHub Actions status."
        else -> error.message ?: "Could not read the GitHub Actions status."
    }

    // --- full build flow -----------------------------------------------------

    /**
     * Publishes [root] and keeps building until GitHub Actions succeeds, the
     * failure is not something the AI can fix, or the repair budget is spent.
     *
     * [fixer] receives the diagnostics and a prompt, edits the project, and
     * returns true when it made changes worth publishing.
     */
    suspend fun run(
        projectId: String,
        projectName: String,
        repository: ProjectRepository,
        root: File,
        guestPath: String,
        plan: AndroidBuildPlan,
        commitMessage: String,
        taskId: String? = null,
        chatId: String? = null,
        fixer: (suspend (diagnostics: List<BuildDiagnostic>, prompt: String, attempt: Int) -> Boolean)? = null,
    ): CloudBuildOutcome {
        val startedAt = clock()
        val previousRecord = store.loadRecord(projectId)
        // Always start a brand-new build record so stale run IDs, logs, errors, or old APK
        // paths from a previous failed or older build can NEVER bleed into the new build.
        var record = CloudBuildRecord(
            projectId = projectId,
            chatId = chatId,
            taskId = taskId,
            status = CloudBuildStatus.PREPARING_REPOSITORY,
            message = "Preparing the Git repository",
            messageKey = CloudMessageKey.PREPARING_REPOSITORY,
            repositoryFullName = repository.fullName,
            branch = repository.defaultBranch,
            startedAtMillis = startedAt,
            finishedAtMillis = null,
            attempt = 0,
            retryBudget = config.maxRepairAttempts,
            blockedReason = null,
            lastError = null,
            logTail = "",
            logFile = null,
            apkPath = null,
            apkSha256 = null,
            apkSizeBytes = null,
            apkPackageName = null,
            apkVersionName = null,
            repairAttempts = emptyList(),
            updatedAtMillis = startedAt,
        ).also(::publishRecord)

        try {
            val workflow = AndroidWorkflowTemplate.render(plan)
            val workflowProblems = AndroidWorkflowTemplate.validate(workflow)
            if (workflowProblems.isNotEmpty()) {
                return fail(
                    record,
                    UnrecoverableBuildReason.NON_ACTIONABLE_FAILURE,
                    "The Android build workflow is invalid: ${workflowProblems.joinToString("; ")}",
                )
            }
            val publisher = publisherFactory(root, guestPath)
            publisher.prepareRepository(repository.cloneUrl, repository.defaultBranch, workflow)
            val triggerInfo = WorkflowTriggerInspector.inspect(root, repository.workflowFile)

            record = record.copy(
                status = CloudBuildStatus.PUSHING_CHANGES,
                message = "Pushing the project to ${repository.fullName}",
                messageKey = CloudMessageKey.PUSHING_TO_REPOSITORY,
                messageArgs = listOf(repository.fullName),
                branch = repository.defaultBranch,
                updatedAtMillis = clock(),
            ).also(::publishRecord)

            var repositoryState = repository.copy(workflowFile = triggerInfo.workflowPath)
            var (sha, pushed) = publisher.publish(commitMessage, repository.defaultBranch)
            repositoryState = repositoryState.copy(lastPushedSha = sha)
            store.saveRepository(repositoryState)
            record = record.copy(
                status = CloudBuildStatus.WAITING_FOR_ACTIONS,
                message = if (pushed) "Waiting for GitHub Actions to start" else "No changes to publish; waiting for the existing build",
                messageKey = if (pushed) CloudMessageKey.WAITING_FOR_ACTIONS else CloudMessageKey.NO_CHANGES_TO_PUBLISH,
                branch = repositoryState.defaultBranch,
                headSha = sha,
                updatedAtMillis = clock(),
            ).also(::publishRecord)

            val token = tokenProvider.token()
            val workflowId = discoverWorkflowId(token, repositoryState)
            record = record.copy(workflowId = workflowId).also(::publishRecord)

            var attempt = 0
            var lastFailureSignature: String? = null
            var identicalFailures = 0

            while (true) {
                val run = startOrFindRun(
                    token = token,
                    repository = repositoryState,
                    workflowId = workflowId,
                    sha = sha,
                    projectId = projectId,
                    pushed = pushed,
                    triggerInfo = triggerInfo,
                )
                    ?: return fail(
                        record,
                        UnrecoverableBuildReason.BUILD_TIMEOUT,
                        "GitHub Actions did not start a workflow run for commit ${sha.take(7)}. " +
                            "Open ${triggerInfo.workflowPath} in the repository and verify its push/workflow_dispatch trigger.",
                    )
                record = record.copy(
                    status = CloudBuildStatus.BUILDING_APK,
                    message = "GitHub Actions run #${run.runNumber} is building",
                    messageKey = CloudMessageKey.BUILDING_RUN,
                    messageArgs = listOf(run.runNumber.toString()),
                    runId = run.id,
                    workflowId = if (run.workflowId > 0L) run.workflowId else workflowId,
                    runNumber = run.runNumber,
                    runHtmlUrl = run.htmlUrl,
                    headSha = sha,
                    updatedAtMillis = clock(),
                ).also(::publishRecord)
                onProgress(
                    CloudBuildProgress(
                        projectId = projectId,
                        status = CloudBuildStatus.BUILDING_APK,
                        message = record.message,
                        messageKey = record.messageKey,
                        messageArgs = record.messageArgs,
                        runId = run.id,
                        headSha = sha,
                        runNumber = run.runNumber,
                        runHtmlUrl = run.htmlUrl,
                        attempt = attempt,
                        logTail = record.logTail,
                        record = record,
                    ),
                )

                val completed = awaitCompletion(token, repositoryState, run, projectId)
                    ?: return fail(
                        record,
                        UnrecoverableBuildReason.BUILD_TIMEOUT,
                        "GitHub Actions did not finish within ${config.runTimeoutMs / 60_000} minutes.",
                    )

                if (completed.succeeded) {
                    if (completed.headSha.isNotBlank() && completed.headSha != sha) {
                        return fail(
                            record,
                            UnrecoverableBuildReason.NON_ACTIONABLE_FAILURE,
                            "Completed workflow run #${completed.runNumber} built commit ${completed.headSha.take(7)} instead of ${sha.take(7)}; refusing stale APK.",
                        )
                    }
                    record = record.copy(
                        status = CloudBuildStatus.DOWNLOADING_APK,
                        message = "Downloading and verifying the APK",
                        messageKey = CloudMessageKey.DOWNLOADING_APK,
                        finishedAtMillis = clock(),
                        updatedAtMillis = clock(),
                    ).also(::publishRecord)
                    val downloaded = downloadApk(token, repositoryState, completed, previousRecord ?: record, root)
                        ?: return fail(
                            record,
                            UnrecoverableBuildReason.NON_ACTIONABLE_FAILURE,
                            "The build succeeded but its APK artifact could not be downloaded or verified.",
                        )
                    record = record.copy(
                        status = CloudBuildStatus.SUCCEEDED,
                        message = "APK built successfully",
                        messageKey = CloudMessageKey.SUCCEEDED,
                        runId = completed.id,
                        runNumber = completed.runNumber,
                        runHtmlUrl = completed.htmlUrl,
                        headSha = completed.headSha,
                        apkPath = downloaded.file.absolutePath,
                        apkSha256 = downloaded.sha256,
                        apkSizeBytes = downloaded.sizeBytes,
                        apkPackageName = downloaded.packageName,
                        apkVersionName = downloaded.versionName,
                        finishedAtMillis = clock(),
                        lastError = null,
                        updatedAtMillis = clock(),
                    ).also(::publishRecord)
                    return CloudBuildOutcome.Success(record, downloaded)
                }

                // --- failure path: analyze error logs before deciding fix vs blocked ---
                record = record.copy(
                    status = CloudBuildStatus.ANALYZING_ERROR,
                    message = "Analyzing build error logs from run #${completed.runNumber}",
                    messageKey = CloudMessageKey.RUN_FAILED,
                    messageArgs = listOf(completed.runNumber.toString()),
                    updatedAtMillis = clock(),
                ).also(::publishRecord)
                onProgress(
                    CloudBuildProgress(
                        projectId = projectId,
                        status = CloudBuildStatus.ANALYZING_ERROR,
                        message = record.message,
                        messageKey = record.messageKey,
                        messageArgs = record.messageArgs,
                        runId = completed.id,
                        headSha = completed.headSha,
                        runNumber = completed.runNumber,
                        runHtmlUrl = completed.htmlUrl,
                        attempt = attempt,
                        logTail = record.logTail,
                        record = record,
                    ),
                )
                val failureLog = collectFailureLog(token, repositoryState, completed)
                val diagnostics = BuildLogParser.extract(failureLog)
                val signature = BuildLogParser.failureSignature(diagnostics, failureLog)
                identicalFailures = if (signature == lastFailureSignature) identicalFailures + 1 else 1
                lastFailureSignature = signature

                val logFile = persistLog(root, completed, failureLog)
                record = record.copy(
                    status = CloudBuildStatus.ANALYZING_ERROR,
                    message = "GitHub Actions run #${completed.runNumber} failed",
                    messageKey = CloudMessageKey.RUN_FAILED,
                    messageArgs = listOf(completed.runNumber.toString()),
                    lastError = BuildLogParser.excerpt(failureLog, 4_000),
                    logTail = BuildLogParser.excerpt(failureLog, 12_000),
                    logFile = logFile?.absolutePath,
                    updatedAtMillis = clock(),
                ).also(::publishRecord)

                val infrastructure = BuildLogParser.unrecoverableReason(failureLog)
                if (infrastructure != null) {
                    return fail(record, infrastructure, BuildLogParser.excerpt(failureLog, 1_500))
                }
                if (identityFailuresExceeded(identicalFailures)) {
                    return fail(
                        record,
                        UnrecoverableBuildReason.REPEATED_FAILURE,
                        "The same build error repeated $identicalFailures times; automatic repair was stopped.",
                    )
                }
                if (fixer == null) {
                    return fail(record, UnrecoverableBuildReason.NON_ACTIONABLE_FAILURE, "The build failed and automatic repair is unavailable.")
                }
                if (BuildLogParser.actionable(diagnostics).isEmpty() && failureLog.isBlank()) {
                    return fail(
                        record,
                        UnrecoverableBuildReason.NON_ACTIONABLE_FAILURE,
                        "The build failed without a source location that the AI can fix.",
                    )
                }
                if (attempt >= config.maxRepairAttempts) {
                    return fail(
                        record,
                        UnrecoverableBuildReason.MAX_ATTEMPTS,
                        "Automatic repair stopped after ${config.maxRepairAttempts} attempts.",
                    )
                }

                attempt += 1
                val prompt = BuildLogParser.repairPrompt(
                    projectName = projectName,
                    branch = repositoryState.defaultBranch,
                    commitSha = completed.headSha,
                    diagnostics = diagnostics,
                    logExcerpt = BuildLogParser.excerpt(failureLog, 8_000),
                    attempt = attempt,
                )
                record = record.copy(
                    status = CloudBuildStatus.AI_FIXING,
                    message = "AI is fixing the build error (attempt $attempt)",
                    messageKey = CloudMessageKey.AI_FIXING,
                    messageArgs = listOf(attempt.toString()),
                    attempt = attempt,
                    repairAttempts = record.repairAttempts + BuildRepairAttempt(
                        attempt = attempt,
                        sha = completed.headSha,
                        summary = diagnostics.firstOrNull()?.message?.take(200) ?: "Build failed",
                        diagnostics = diagnostics.take(12),
                        atMillis = clock(),
                    ),
                    updatedAtMillis = clock(),
                ).also(::publishRecord)
                onProgress(
                    CloudBuildProgress(
                        projectId = projectId,
                        status = CloudBuildStatus.AI_FIXING,
                        message = record.message,
                        messageKey = record.messageKey,
                        messageArgs = record.messageArgs,
                        runId = completed.id,
                        headSha = completed.headSha,
                        runNumber = completed.runNumber,
                        runHtmlUrl = completed.htmlUrl,
                        attempt = attempt,
                        logTail = record.logTail,
                        record = record,
                    ),
                )

                val fixed = try {
                    fixer(diagnostics, prompt, attempt)
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    false
                }
                if (!fixed) {
                    return fail(record, UnrecoverableBuildReason.NON_ACTIONABLE_FAILURE, "The AI could not produce a verified fix for this failure.")
                }

                record = record.copy(
                    status = CloudBuildStatus.PUSHING_CHANGES,
                    message = "Pushing the AI fix",
                    messageKey = CloudMessageKey.PUSHING_FIX,
                    updatedAtMillis = clock(),
                ).also(::publishRecord)
                val fixMessage = "fix(android): repair GitHub Actions build failure\n\n" +
                    "Attempt $attempt: " + (diagnostics.firstOrNull()?.message ?: "build failure").take(180)
                sha = try {
                    val (resultSha, didPush) = publisher.publish(fixMessage, repositoryState.defaultBranch)
                    pushed = didPush || resultSha != completed.headSha
                    resultSha
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    return fail(
                        record.copy(lastError = error.message),
                        UnrecoverableBuildReason.NON_ACTIONABLE_FAILURE,
                        error.message ?: "Could not push the AI fix",
                    )
                }
                if (sha == completed.headSha) {
                    return fail(
                        record,
                        UnrecoverableBuildReason.NON_ACTIONABLE_FAILURE,
                        "The AI reported a fix but no project files changed, so the failed build was not retried.",
                    )
                }
                repositoryState = repositoryState.copy(lastPushedSha = sha)
                store.saveRepository(repositoryState)
                record = record.copy(
                    status = CloudBuildStatus.WAITING_FOR_ACTIONS,
                    message = "Waiting for GitHub Actions to build the fix",
                    messageKey = CloudMessageKey.WAITING_FOR_FIX,
                    headSha = sha,
                    updatedAtMillis = clock(),
                ).also(::publishRecord)
            }
        } catch (error: CancellationException) {
            store.saveRecord(
                record.copy(
                    status = CloudBuildStatus.FAILED,
                    message = "Cloud build cancelled",
                    messageKey = CloudMessageKey.CANCELLED,
                    finishedAtMillis = clock(),
                    updatedAtMillis = clock(),
                ),
            )
            throw error
        } catch (error: Throwable) {
            return fail(
                record,
                classificationFor(error),
                error.message ?: "Cloud build failed",
            )
        }
    }

    // --- monitoring ----------------------------------------------------------

    private suspend fun discoverWorkflowId(token: String, repository: ProjectRepository): Long? {
        val targetPath = repository.workflowFile.ifBlank { AndroidWorkflowTemplate.WORKFLOW_PATH }
        val deadline = clock() + config.workflowDiscoveryTimeoutMs
        var delayMs = config.initialPollMs
        while (clock() < deadline) {
            runCatching { api.workflowId(token, repository.fullName, targetPath) }
                .getOrNull()?.let { return it }
            sleeper(delayMs)
            delayMs = nextDelay(delayMs)
        }
        return null
    }

    /**
     * Reuses GitHub Actions' automatic `event=push` workflow run whenever the repository
     * already auto-builds on push, polling with backoff to handle GitHub's run creation delay.
     *
     * NEVER calls `workflow_dispatch` redundantly after a push that triggers an auto-build,
     * and NEVER auto-dispatches when workflow trigger inspection failed or the same commit
     * SHA was already dispatched (persistent idempotency).
     */
    private suspend fun startOrFindRun(
        token: String,
        repository: ProjectRepository,
        workflowId: Long?,
        sha: String,
        projectId: String,
        pushed: Boolean = true,
        triggerInfo: WorkflowTriggerInfo = WorkflowTriggerInfo(
            workflowPath = repository.workflowFile,
            hasPushTrigger = true,
            hasManualDispatch = true,
            inspectionSucceeded = true,
        ),
    ): GitHubWorkflowRun? {
        val branch = repository.defaultBranch.ifBlank { ProjectRepository.DEFAULT_BRANCH }
        val reusePushAutoBuild = triggerInfo.shouldReusePushAutoBuild(branch, pushed)
        val allowManualFallback = triggerInfo.canFallbackToManualDispatch(branch, pushed)

        // When a push auto-build is expected without path filters, wait for the full discovery
        // window with backoff and NEVER trigger a duplicate workflow_dispatch.
        val waitWindowMs = if (reusePushAutoBuild && !triggerInfo.hasPathFilters) {
            config.workflowDiscoveryTimeoutMs
        } else {
            config.runDiscoveryGraceMs
        }
        awaitRun(
            token = token,
            repository = repository,
            workflowId = workflowId,
            sha = sha,
            timeoutMs = waitWindowMs,
            preferPushEvent = pushed,
        )?.let { return it }

        if (workflowId == null) {
            return awaitRun(
                token = token,
                repository = repository,
                workflowId = null,
                sha = sha,
                timeoutMs = config.workflowDiscoveryTimeoutMs,
                preferPushEvent = pushed,
            )
        }

        // Strict guard: do NOT call workflow_dispatch when push auto-build should handle it,
        // when trigger inspection failed, or when this exact commit SHA was already dispatched.
        if (!allowManualFallback || store.hasDispatched(projectId, sha)) {
            return null
        }

        onProgress(
            CloudBuildProgress(
                projectId = projectId,
                status = CloudBuildStatus.WAITING_FOR_ACTIONS,
                message = "Starting the GitHub Actions workflow",
                messageKey = CloudMessageKey.DISPATCHING_WORKFLOW,
            ),
        )
        val dispatched = runCatching {
            api.dispatchWorkflow(token, repository.fullName, workflowId, branch)
        }
        if (dispatched.isSuccess) {
            // Persist the idempotency marker only after GitHub accepted the dispatch. Marking it
            // before meant a transient rejection (network drop, 5xx, revoked token) left the commit
            // permanently marked as "already dispatched", so every retry polled for a run that was
            // never started and eventually timed out instead of trying again.
            store.markDispatched(projectId, sha)
        }
        val run = awaitRun(
            token = token,
            repository = repository,
            workflowId = workflowId,
            sha = sha,
            timeoutMs = config.workflowDiscoveryTimeoutMs,
            preferPushEvent = false,
        )
        if (run == null) {
            val failure = dispatched.exceptionOrNull()
            if (failure != null) {
                throw IllegalStateException(
                    "GitHub did not start a build for this commit. " + dispatchFailureReason(failure),
                )
            }
        }
        return run
    }

    /** Turns a dispatch failure into something the user can act on. */
    private fun dispatchFailureReason(error: Throwable): String = when {
        error is GitHubApiException && error.notFound ->
            "The repository workflow has no workflow_dispatch trigger, so Orqen cannot start it manually. " +
                "Allow Orqen to install its own workflow, or push a change that the workflow builds automatically."
        error is GitHubApiException && (error.forbidden || error.unauthorized) ->
            "The connected GitHub account may not run this workflow. Reconnect GitHub and grant Actions access."
        error is GitHubApiException && error.conflict ->
            "GitHub rejected the build request for this branch. Check that the repository's default branch exists and matches the project."
        else -> error.message?.take(300) ?: "The workflow could not be started."
    }

    private suspend fun awaitRun(
        token: String,
        repository: ProjectRepository,
        workflowId: Long?,
        sha: String,
        timeoutMs: Long = config.workflowDiscoveryTimeoutMs,
        preferPushEvent: Boolean = true,
    ): GitHubWorkflowRun? {
        val deadline = clock() + timeoutMs
        var delayMs = config.initialPollMs
        while (clock() < deadline) {
            val runs = runCatching { api.workflowRuns(token, repository.fullName, workflowId, sha) }
                .getOrElse { error ->
                    if (error is GitHubApiException && (error.unauthorized || error.forbidden)) throw error
                    emptyList()
                }
            val matchingSha = runs
                .filter { it.headSha == sha }
                .filter { workflowId == null || it.workflowId == workflowId }
            val match = if (preferPushEvent) {
                matchingSha.filter { it.event.equals("push", ignoreCase = true) }.maxByOrNull { it.id }
                    ?: matchingSha.maxByOrNull { it.id }
            } else {
                matchingSha.maxByOrNull { it.id }
            }
            if (match != null) return match
            sleeper(delayMs)
            delayMs = nextDelay(delayMs)
        }
        return null
    }

    private suspend fun awaitCompletion(
        token: String,
        repository: ProjectRepository,
        run: GitHubWorkflowRun,
        projectId: String,
    ): GitHubWorkflowRun? {
        val deadline = clock() + config.runTimeoutMs
        var delayMs = config.initialPollMs
        var current = run
        while (clock() < deadline) {
            if (current.completed) return current
            val jobs = runCatching { api.jobs(token, repository.fullName, current.id) }.getOrDefault(emptyList())
            val runningStep = jobs.asSequence()
                .flatMap { it.steps.asSequence() }
                .firstOrNull { it.status.equals("in_progress", ignoreCase = true) }
            val stage = when {
                runningStep?.name?.contains("test", ignoreCase = true) == true -> CloudBuildStatus.RUNNING_TESTS
                current.inProgress -> CloudBuildStatus.BUILDING_APK
                else -> CloudBuildStatus.WAITING_FOR_ACTIONS
            }
            onProgress(
                CloudBuildProgress(
                    projectId = projectId,
                    status = stage,
                    message = runningStep?.name?.let { "GitHub Actions: $it" },
                    messageKey = runningStep?.name?.let { CloudMessageKey.STEP },
                    messageArgs = listOfNotNull(runningStep?.name),
                    runId = current.id,
                    headSha = current.headSha,
                    runNumber = current.runNumber,
                    runHtmlUrl = current.htmlUrl,
                ),
            )
            sleeper(delayMs)
            delayMs = nextDelay(delayMs)
            current = runCatching { api.workflowRun(token, repository.fullName, current.id) }
                .getOrElse { error ->
                    if (error is GitHubApiException && (error.unauthorized || error.forbidden)) throw error
                    current
                }
        }
        return current.takeIf { it.completed }
    }

    private suspend fun collectFailureLog(token: String, repository: ProjectRepository, run: GitHubWorkflowRun): String {
        val jobs = runCatching { api.jobs(token, repository.fullName, run.id) }.getOrDefault(emptyList())
        val failed = jobs.filter { it.failed }.ifEmpty { jobs }
        val logs = failed.take(3).mapNotNull { job ->
            runCatching { api.jobLog(token, repository.fullName, job.id) }.getOrNull()
        }
        if (logs.isNotEmpty()) return logs.joinToString("\n\n")
        // Fall back to the run's job names so the UI still explains what failed.
        return jobs.joinToString("\n") { "Job ${it.name}: ${it.conclusion ?: it.status}" }
    }

    // --- artifacts -----------------------------------------------------------

    private fun downloadApk(
        token: String,
        repository: ProjectRepository,
        run: GitHubWorkflowRun,
        record: CloudBuildRecord,
        root: File,
    ): DownloadedApk? {
        val artifacts = runCatching { api.artifacts(token, repository.fullName, run.id) }
            .getOrDefault(emptyList())
            .filterNot { it.expired }
        val artifact = artifacts
            .filter { it.archiveDownloadUrl.isNotBlank() }
            .sortedWith(
                compareByDescending<GitHubArtifact> {
                    it.name.startsWith("orqen-debug-apk", ignoreCase = true) ||
                        it.name.startsWith(AndroidWorkflowTemplate.APK_ARTIFACT_NAME, ignoreCase = true)
                }.thenByDescending { it.sizeInBytes },
            )
            .firstOrNull()
            ?: return null
        // Never download the same artifact twice: reuse the APK already stored for
        // this exact run when its checksum still matches.
        record.apkPath?.let { path ->
            val existing = File(path)
            val knownSha = record.apkSha256
            if (record.runId == run.id && existing.isFile && !knownSha.isNullOrBlank() &&
                ArtifactExtractor.sha256(existing).equals(knownSha, ignoreCase = true)
            ) {
                return DownloadedApk(existing, knownSha, existing.length(), record.apkPackageName, record.apkVersionName)
            }
        }

        // New build update arriving. The previous APK stays in place until the new
        // artifact has actually downloaded and verified, so a failed download never
        // leaves the project without an installable APK.
        val projectApkDir = File(root, "apk").apply { mkdirs() }
        val directory = File(root, config.artifactDirectory).apply { mkdirs() }

        // Stream the archive to disk instead of materialising it in heap: an APK
        // artifact is tens of megabytes and the old path held several copies at once.
        val archiveFile = File(projectApkDir, "orqen-debug-apk.zip")
        val extracted = try {
            // A network failure while fetching the archive must leave the build in the
            // download step (and the previous APK untouched), never crash the sync.
            val downloadedArchive = runCatching {
                api.downloadArtifactToFile(token, artifact.archiveDownloadUrl, archiveFile)
            }.getOrDefault(false)
            if (!downloadedArchive) return null
            runCatching { ArtifactExtractor.extractApk(archiveFile) }.getOrNull()
        } finally {
            archiveFile.delete()
        } ?: return null
        val computedSha = ArtifactExtractor.sha256(extracted.apkBytes)
        // Verify against the workflow's own metadata when it is present.
        val metadataSha = runCatching {
            extracted.metadataJson?.let { org.json.JSONObject(it).optString("sha256") }
        }.getOrNull()?.takeIf(String::isNotBlank)
        if (metadataSha != null && !metadataSha.equals(computedSha, ignoreCase = true)) return null
        if (!isValidApk(extracted.apkBytes)) return null

        // Only now that the new APK is verified is it safe to drop the previous one.
        clearPreviousApkFiles(projectApkDir)
        val safeName = sanitizeFileName(extracted.apkName.ifBlank { "app-${run.runNumber}.apk" })
            .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
        val versionedName = safeName.removeSuffix(".apk") + "-b${run.runNumber}.apk"
        val projectApkFile = writeAtomicFile(projectApkDir, safeName, extracted.apkBytes)
        val destination = writeAtomicFile(directory, versionedName, extracted.apkBytes)
        File(directory, "$versionedName.sha256").writeText("$computedSha  $versionedName\n")
        File(projectApkDir, "$safeName.sha256").writeText("$computedSha  $safeName\n")
        val metadata = runCatching { org.json.JSONObject(extracted.metadataJson.orEmpty()) }
            .getOrDefault(org.json.JSONObject())
        metadata.put("orqenRunId", run.id)
        metadata.put("orqenRunNumber", run.runNumber)
        metadata.put("orqenCommit", run.headSha)
        metadata.put("orqenRepository", repository.fullName)
        metadata.put("verifiedSha256", computedSha)
        metadata.put("projectApkPath", projectApkFile.absolutePath)
        metadata.put("downloadedAtMillis", clock())
        File(directory, AndroidWorkflowTemplate.METADATA_FILE).writeText(metadata.toString(2))
        return DownloadedApk(destination, computedSha, destination.length(), null, null, File(directory, AndroidWorkflowTemplate.METADATA_FILE))
    }

    private fun clearPreviousApkFiles(directory: File) {
        directory.listFiles()?.forEach { stale ->
            if (stale.isFile && (
                    stale.name.endsWith(".apk", ignoreCase = true) ||
                        stale.name.endsWith(".apk.sha256", ignoreCase = true) ||
                        stale.name.endsWith(".zip", ignoreCase = true)
                    )
            ) {
                stale.delete()
            }
        }
    }

    private fun writeAtomicFile(directory: File, fileName: String, bytes: ByteArray): File {
        val destination = File(directory, fileName)
        val temporary = File(directory, ".$fileName.tmp")
        temporary.writeBytes(bytes)
        if (!temporary.renameTo(destination)) {
            temporary.copyTo(destination, overwrite = true)
            temporary.delete()
        }
        return destination
    }

    private fun isValidApk(bytes: ByteArray): Boolean = runCatching {
        val temporary = File.createTempFile("orqen-apk-verify", ".apk")
        try {
            temporary.writeBytes(bytes)
            ZipFile(temporary).use { zip -> zip.getEntry("AndroidManifest.xml") != null }
        } finally {
            temporary.delete()
        }
    }.getOrDefault(false)

    // --- persistence helpers -------------------------------------------------

    private fun publishRecord(record: CloudBuildRecord) {
        store.saveRecord(record)
        onProgress(
            CloudBuildProgress(
                projectId = record.projectId,
                status = record.status,
                message = record.message,
                messageKey = record.messageKey,
                messageArgs = record.messageArgs,
                runId = record.runId,
                headSha = record.headSha,
                runNumber = record.runNumber,
                runHtmlUrl = record.runHtmlUrl,
                attempt = record.attempt,
                logTail = record.logTail,
                record = record,
            ),
        )
    }

    private fun persistLog(root: File, run: GitHubWorkflowRun, log: String): File? = runCatching {
        val directory = File(root, ".orqen/artifacts/logs").apply { mkdirs() }
        File(directory, "run-${run.id}.log").apply { writeText(log) }
    }.getOrNull()

    private fun fail(record: CloudBuildRecord, reason: UnrecoverableBuildReason, message: String): CloudBuildOutcome.Failure {
        val terminalStatus = if (reason == UnrecoverableBuildReason.CANCELLED) {
            CloudBuildStatus.FAILED
        } else {
            CloudBuildStatus.BLOCKED
        }
        val failed = record.copy(
            status = terminalStatus,
            blockedReason = reason,
            message = message,
            lastError = message,
            finishedAtMillis = clock(),
            updatedAtMillis = clock(),
        ).also(::publishRecord)
        return CloudBuildOutcome.Failure(failed, reason, message)
    }

    private fun classificationFor(error: Throwable): UnrecoverableBuildReason = when (error) {
        is GitHubApiException -> when {
            error.unauthorized -> UnrecoverableBuildReason.GITHUB_AUTHENTICATION
            error.forbidden || error.notFound -> UnrecoverableBuildReason.MISSING_PERMISSIONS
            error.rateLimited || error.statusCode == 429 -> UnrecoverableBuildReason.EXHAUSTED_QUOTA
            error.statusCode in 500..599 -> UnrecoverableBuildReason.GITHUB_SERVICE_UNAVAILABLE
            else -> UnrecoverableBuildReason.NON_ACTIONABLE_FAILURE
        }
        is java.net.UnknownHostException, is java.net.SocketTimeoutException,
        is java.net.ConnectException -> UnrecoverableBuildReason.NETWORK_UNAVAILABLE
        else -> UnrecoverableBuildReason.NON_ACTIONABLE_FAILURE
    }

    private fun nextDelay(current: Long): Long = (current * 2).coerceAtMost(config.maxPollMs)

    private fun identityFailuresExceeded(count: Int): Boolean = count >= config.maxIdenticalFailures

    companion object {
        fun sanitizeRepositoryName(raw: String): String = raw.trim()
            .replace(Regex("\\s+"), "-")
            .replace(Regex("[^A-Za-z0-9._-]"), "-")
            .replace(Regex("-{2,}"), "-")
            .trim('-', '.', '_')
            .take(100)

        fun sanitizeFileName(raw: String): String = raw
            .substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "-")
            .trim('-', '.')
            .ifBlank { "app.apk" }
    }
}
