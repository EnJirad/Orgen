package com.orqen.harness.cloud

import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class GitCommandResult(val exitCode: Int, val output: String) {
    val succeeded: Boolean get() = exitCode == 0
}

/** Runs git inside the project workspace (PRoot in production, a fake in tests). */
fun interface GitRunner {
    fun run(root: File, guestPath: String, arguments: List<String>, environment: Map<String, String>): GitCommandResult
}

class ProcessGitRunner(
    private val execute: (root: File, guestPath: String, arguments: List<String>, environment: Map<String, String>) -> GitCommandResult,
) : GitRunner {
    override fun run(root: File, guestPath: String, arguments: List<String>, environment: Map<String, String>): GitCommandResult =
        execute(root, guestPath, arguments, environment)
}

/**
 * Publishes a completed project to its GitHub repository.
 *
 * Safety guarantees:
 * * never forces a push;
 * * never overwrites a different `origin` remote;
 * * excludes generated APKs, build outputs, keystores and local credentials;
 * * creates no commit when nothing changed;
 * * serialises all git operations for one workspace behind a mutex.
 */
class ProjectPublisher(
    private val root: File,
    private val guestPath: String,
    private val git: GitRunner,
    private val authorName: String = "Orqen",
    private val authorEmail: String = "orqen@users.noreply.github.com",
) {
    private val mutex = Mutex()

    suspend fun prepareRepository(originUrl: String, defaultBranch: String, workflow: String): Unit = mutex.withLock {
        initIfNeeded(defaultBranch)
        ensureGitignore()
        configureOrigin(originUrl)
        writeWorkflow(workflow)
    }

    /** Returns the pushed commit SHA, or the current HEAD when nothing changed. */
    suspend fun publish(commitMessage: String, defaultBranch: String): Pair<String, Boolean> = mutex.withLock {
        ensureGitignore()
        stageAll()
        val staged = stagedPaths()
        val hasChanges = staged.isNotEmpty()
        if (hasChanges) {
            val commit = gitWithIdentity("commit", "-m", commitMessage)
            check(commit.succeeded) { "Git could not commit the project: ${lastLine(commit.output)}" }
        }
        val branch = defaultBranch.ifBlank { ProjectRepository.DEFAULT_BRANCH }
        // The repository may hold commits this workspace has never seen (a CI job
        // that publishes the APK to the branch, another device, or an edit on
        // GitHub). Rebase onto them first; a plain push would be rejected as a
        // non-fast-forward and the build would never start.
        syncWithRemote(branch)
        // Never force: a plain push fails instead of overwriting remote work.
        val push = gitForce("push", "origin", "HEAD:refs/heads/$branch")
        check(push.succeeded) { describePushFailure(push.output, branch) }
        val sha = headSha() ?: error("Git could not resolve the pushed commit")
        sha to hasChanges
    }

    /**
     * Fetches [branch] and rebases the local commits on top of it.
     *
     * A failed fetch (offline, empty repository, transient error) is not fatal: the
     * push that follows reports the real problem.
     */
    private fun syncWithRemote(branch: String) {
        val fetch = gitForce("fetch", "--no-tags", "origin", branch)
        if (!fetch.succeeded) return
        val alreadyContainsRemote = gitForce("merge-base", "--is-ancestor", "FETCH_HEAD", "HEAD")
        if (alreadyContainsRemote.succeeded) return
        val rebase = gitForce("-c", "rebase.autoStash=true", "rebase", "FETCH_HEAD")
        if (rebase.succeeded) return
        runCatching { gitForce("rebase", "--abort") }
        throw IllegalStateException(
            "The GitHub repository has changes that conflict with this project, so Orqen stopped before " +
                "overwriting them. Pull the repository into the project and build again. " +
                "Git said: ${lastLine(rebase.output)}",
        )
    }

    /** Explains a rejected push in terms the user can act on. */
    private fun describePushFailure(output: String, branch: String): String {
        val lower = output.lowercase()
        return when {
            "workflow" in lower && ("refusing to allow" in lower || "scope" in lower) ->
                "GitHub refused to accept the build workflow because the connected account may not " +
                    "edit files under .github/workflows. Reconnect GitHub and grant the workflow " +
                    "permission (a fine-grained token needs 'Workflows: Read and write')."
            "non-fast-forward" in lower || "fetch first" in lower || "rejected" in lower ->
                "The branch $branch has commits this project does not have yet. Pull the repository " +
                    "into the project, then build again. Git said: ${lastLine(output)}"
            "protected branch" in lower ->
                "The branch $branch is protected and does not allow this push. Allow pushes from the " +
                    "connected account or build from a branch that accepts them."
            else -> "Git could not push to $branch: ${lastLine(output)}"
        }
    }

    suspend fun currentHead(): String? = mutex.withLock { headSha() }

    suspend fun remoteUrl(): String? = mutex.withLock {
        val result = gitForce("remote", "get-url", "origin")
        if (result.succeeded) result.output.trim().lineSequence().firstOrNull() else null
    }

    suspend fun hasUncommittedChanges(): Boolean = mutex.withLock {
        if (!File(root, ".git").exists()) return@withLock false
        val status = gitForce("status", "--porcelain=v1", "--untracked-files=normal", "--ignore-submodules=all")
        status.succeeded && status.output.lineSequence().any { it.isNotBlank() }
    }

    private fun initIfNeeded(defaultBranch: String) {
        if (File(root, ".git").isDirectory) return
        // -b sets the primary branch in one step; older git builds ignore it.
        val init = gitForce("init", "-b", defaultBranch)
        if (!init.succeeded) {
            val fallback = gitForce("init")
            check(fallback.succeeded) { "Git could not initialise the repository: ${lastLine(fallback.output)}" }
            runCatching { gitForce("symbolic-ref", "HEAD", "refs/heads/$defaultBranch") }
        }
    }

    private fun ensureGitignore() {
        val file = File(root, ".gitignore")
        val required = listOf(
            "# Orqen cloud build exclusions",
            ".orqen/artifacts/",
            "apk/",
            "*.apk",
            "*.apk.sha256",
            "*.aab",
            "build/",
            ".gradle/",
            ".idea/",
            "local.properties",
            "*.jks",
            "*.keystore",
            "*.pem",
            "*.key",
            ".env",
            ".env.*",
        )
        val existing = runCatching { file.readText() }.getOrDefault("")
        val present = existing.lineSequence().map(String::trim).toSet()
        val missing = required.filter { entry -> entry !in present }
        if (missing.isEmpty()) return
        val prefix = if (existing.isBlank()) "" else if (existing.endsWith("\n")) "" else "\n"
        file.appendText(prefix + missing.joinToString("\n") + "\n")
    }

    private fun configureOrigin(originUrl: String) {
        val existing = gitForce("remote", "get-url", "origin")
        if (existing.succeeded) {
            val current = existing.output.trim()
            check(current == originUrl) {
                "This project is already linked to a different GitHub repository ($current). " +
                    "Orqen will not retarget it automatically."
            }
            return
        }
        val add = gitForce("remote", "add", "origin", originUrl)
        check(add.succeeded) { "Git could not configure the origin remote: ${lastLine(add.output)}" }
    }

    private fun writeWorkflow(workflow: String) {
        // Reuse any existing Android APK auto-build workflow in .github/workflows/
        // so Orqen NEVER creates a second duplicate workflow alongside the repo's own CI.
        val existingAuto = WorkflowTriggerInspector.findExistingAutoBuildWorkflow(root)
        if (existingAuto != null && existingAuto.workflowPath != AndroidWorkflowTemplate.WORKFLOW_PATH &&
            (existingAuto.hasPushTrigger || existingAuto.hasManualDispatch)
        ) {
            return
        }
        val file = File(root, AndroidWorkflowTemplate.WORKFLOW_PATH)
        val current = runCatching { file.readText() }.getOrNull()
        if (current == workflow) return
        file.parentFile?.mkdirs()
        // A repository may already run its own Android pipeline. Replacing it would
        // silently break releases Orqen knows nothing about, so keep it — as long as
        // it can actually start a build — and let the build engine drive it.
        if (current != null && !current.contains(WORKFLOW_MARKER) && isRunnableWorkflow(current)) {
            return
        }
        if (current != null && !current.contains(WORKFLOW_MARKER)) {
            throw IllegalStateException(
                "This repository already has its own .github/workflows/android-build.yml that " +
                    "Orqen cannot start: it has no push or workflow_dispatch trigger. Rename that " +
                    "workflow, or remove it so Orqen can install its own.",
            )
        }
        file.writeText(workflow)
    }

    /** True when an existing workflow can be triggered by a push or manually. */
    private fun isRunnableWorkflow(workflow: String): Boolean {
        if (!workflow.contains("\non:")) return false
        val triggersPush = Regex("(?m)^\\s{2}push:\\s*$", RegexOption.MULTILINE).containsMatchIn(workflow) ||
            Regex("on:\\s*\\[?[^\\n]*push", RegexOption.IGNORE_CASE).containsMatchIn(workflow)
        val triggersManual = workflow.contains("workflow_dispatch")
        return triggersPush || triggersManual
    }

    private fun stageAll() {
        val add = gitForce("add", "-A", "--", ".")
        check(add.succeeded) { "Git could not stage the project: ${lastLine(add.output)}" }
        // Defence in depth: never publish build outputs or credentials even when a
        // project's own .gitignore misses them.
        stagedPaths().filter(::isForbidden).forEach { path ->
            gitForce("reset", "-q", "--", path)
        }
    }

    /** Parses `git diff --cached --name-only -z`; NUL records only. */
    private fun stagedPaths(): List<String> {
        val result = gitForce("diff", "--cached", "--name-only", "-z")
        if (!result.succeeded) return emptyList()
        return result.output.split('\u0000').filter(String::isNotBlank)
    }

    private fun isForbidden(path: String): Boolean {
        val normalized = path.lowercase()
        val segments = normalized.split('/')
        if (segments.firstOrNull() == ".orqen" && segments.getOrNull(1) == "artifacts") return true
        if ("build" in segments || ".gradle" in segments || ".idea" in segments) return true
        if (normalized.endsWith(".apk") || normalized.endsWith(".apk.sha256") || normalized.endsWith(".aab")) return true
        if (normalized.endsWith(".jks") || normalized.endsWith(".keystore")) return true
        if (normalized.endsWith(".pem") || normalized.endsWith(".key")) return true
        if (segments.lastOrNull() == "local.properties") return true
        return segments.lastOrNull()?.startsWith(".env") == true
    }

    private fun headSha(): String? {
        val result = gitForce("rev-parse", "HEAD")
        return if (result.succeeded) result.output.trim().lineSequence().firstOrNull()?.takeIf(String::isNotBlank) else null
    }

    private fun gitForce(vararg arguments: String): GitCommandResult = git.run(
        root,
        guestPath,
        arguments.toList(),
        mapOf(
            "GIT_TERMINAL_PROMPT" to "0",
            "GIT_ASKPASS" to "/bin/true",
        ),
    )

    private fun gitWithIdentity(vararg arguments: String): GitCommandResult = git.run(
        root,
        guestPath,
        listOf(
            "-c", "user.name=$authorName",
            "-c", "user.email=$authorEmail",
        ) + arguments.toList(),
        mapOf("GIT_TERMINAL_PROMPT" to "0"),
    )

    private fun lastLine(output: String): String =
        output.lineSequence().map(String::trim).lastOrNull(String::isNotBlank).orEmpty()

    companion object {
        /** Marker every workflow Orqen renders carries; see [AndroidWorkflowTemplate.render]. */
        const val WORKFLOW_MARKER = "Generated by Orqen"
    }
}
