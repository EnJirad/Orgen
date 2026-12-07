package com.orqen.harness.runtime

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Policy for every git operation the app runs inside a workspace.
 *
 * The agent used to hang on `git fetch`/`pull --rebase`/`push` because three things were missing:
 *
 *  - no ceiling on the process, so a stalled network read kept `Process.waitFor()` blocked for ever;
 *  - no per-workspace lock, so a fetch, a checkout and a rebase from different code paths could run
 *    against the same `.git` directory at the same time and deadlock on `index.lock`;
 *  - no distinction between "the network is down", "the token expired" and "the branch moved", so
 *    every failure surfaced as one opaque message.
 *
 * Everything here is free of Android types so the rules stay unit-testable.
 */

/** Git operations the app performs, each with its own ceiling. */
enum class GitOperation(val ceilingMillis: Long) {
    /** A fresh clone can legitimately take a while on a slow link. */
    CLONE(20 * 60_000L),

    /** Fetch/pull/push are bounded tighter: the user is waiting on a spinner. */
    FETCH(5 * 60_000L),
    PULL(5 * 60_000L),
    PUSH(5 * 60_000L),
    REBASE(3 * 60_000L),

    /** Read-only local commands (status, diff, rev-parse). */
    LOCAL(60_000L),
    ;

    companion object {
        /**
         * Picks the ceiling from the git sub-command.
         *
         * `fetch`/`pull`/`push` also run network traffic behind the hood, so a programmatic
         * `ls-remote` is classified with them rather than with the local read-only set.
         */
        fun forArguments(arguments: List<String>): GitOperation {
            val verbs = arguments.filterNot { argument -> argument.startsWith("-") }
            return when {
                "clone" in verbs -> CLONE
                "push" in verbs -> PUSH
                "pull" in verbs -> PULL
                "rebase" in verbs -> REBASE
                "fetch" in verbs || "ls-remote" in verbs -> FETCH
                else -> LOCAL
            }
        }
    }
}

/** Why a git command failed, in the terms the user can act on. */
enum class GitFailureKind {
    NONE,
    AUTHENTICATION,
    RATE_LIMIT,
    NETWORK,
    NOT_FOUND,
    CONFLICT,
    NOT_A_REPOSITORY,
    TIMEOUT,
    LOCKED,
    CANCELLED,
    UNKNOWN,
    ;

    val retryable: Boolean
        get() = this == NETWORK || this == RATE_LIMIT || this == TIMEOUT
}

/** A classified git failure with a message that keeps the underlying cause. */
data class GitFailure(
    val kind: GitFailureKind,
    val message: String,
    val detail: String = "",
) {
    val retryable: Boolean get() = kind.retryable
}

/** Thrown when another git operation held a workspace lock for too long. */
class GitLockTimeoutException(val workspaceKey: String, val waitedMillis: Long) :
    IllegalStateException(
        "Another git operation is still running in this workspace after ${waitedMillis}ms. " +
            "Orqen did not start a second one to avoid corrupting the repository index.",
    )

/**
 * Classifies git's own output rather than mapping every non-zero exit onto one generic error.
 *
 * The order matters: an authentication failure also prints "could not read from remote
 * repository", so the specific signals are checked first.
 */
object GitFailureClassifier {

    fun classify(exitCode: Int, output: String, timedOut: Boolean = false): GitFailure {
        if (timedOut) {
            return GitFailure(
                kind = GitFailureKind.TIMEOUT,
                message = "Git did not finish in time and was stopped. Check the network and retry.",
                detail = output.trim().takeLast(400),
            )
        }
        if (exitCode == 0) return GitFailure(GitFailureKind.NONE, "")

        val text = output.lowercase()
        val detail = output.trim().takeLast(400)
        val kind = when {
            // Rate limiting is checked before the generic auth rule: GitHub's 429 body also
            // mentions credentials in some proxy setups.
            "429" in text || "rate limit" in text || "secondary rate" in text || "too many requests" in text ->
                GitFailureKind.RATE_LIMIT

            "authentication failed" in text ||
                "could not read username" in text ||
                "could not read password" in text ||
                "permission denied (publickey)" in text ||
                "invalid username or password" in text ||
                "terminal prompts disabled" in text ||
                "support for password authentication was removed" in text ||
                "403 forbidden" in text ||
                "401 unauthorized" in text ->
                GitFailureKind.AUTHENTICATION

            "repository not found" in text || "404 not found" in text || "does not appear to be a git repository" in text ->
                GitFailureKind.NOT_FOUND

            "could not resolve host" in text ||
                "network is unreachable" in text ||
                "connection timed out" in text ||
                "connection reset" in text ||
                "connection refused" in text ||
                "unable to access" in text ||
                "ssl certificate" in text ||
                "early eof" in text ||
                "remote end hung up" in text ||
                "rpc failed" in text ->
                GitFailureKind.NETWORK

            "index.lock" in text || "unable to create" in text && "lock" in text -> GitFailureKind.LOCKED

            "not a git repository" in text -> GitFailureKind.NOT_A_REPOSITORY

            "conflict" in text || "would be overwritten" in text || "non-fast-forward" in text ||
                "fetch first" in text || "needs merge" in text ->
                GitFailureKind.CONFLICT

            else -> GitFailureKind.UNKNOWN
        }

        return GitFailure(kind = kind, message = describe(kind, detail), detail = detail)
    }

    private fun describe(kind: GitFailureKind, detail: String): String = when (kind) {
        GitFailureKind.AUTHENTICATION ->
            "GitHub rejected the credentials for this repository. Reconnect the GitHub account and retry."
        GitFailureKind.RATE_LIMIT ->
            "GitHub is rate limiting this account. Wait for the Retry-After window before trying again."
        GitFailureKind.NETWORK ->
            "The network dropped while talking to GitHub. The workspace was left untouched."
        GitFailureKind.NOT_FOUND ->
            "The repository or branch could not be found. Check the URL and the branch name."
        GitFailureKind.CONFLICT ->
            "Your local changes conflict with what is on the remote. Resolve the conflict, then retry."
        GitFailureKind.NOT_A_REPOSITORY ->
            "This workspace is not a git repository yet."
        GitFailureKind.LOCKED ->
            "Another git process is holding the repository index. Wait for it to finish, then retry."
        GitFailureKind.TIMEOUT ->
            "Git did not finish in time and was stopped."
        GitFailureKind.CANCELLED -> "The git operation was cancelled."
        GitFailureKind.NONE -> ""
        GitFailureKind.UNKNOWN ->
            detail.lineSequence().map(String::trim).lastOrNull(String::isNotBlank)
                ?.let { "Git failed: $it" }
                ?: "Git failed."
    }
}

/** How a clone is layered so a new workspace does not download the whole history. */
data class GitClonePlan(
    val url: String,
    val branch: String? = null,
    /** 1 means a shallow clone; null means the full history. */
    val depth: Int? = 1,
    /** `--filter=blob:none` fetches trees on demand instead of every blob up front. */
    val partial: Boolean = true,
    val singleBranch: Boolean = true,
    val tags: Boolean = false,
    val destination: String = ".",
) {
    /**
     * Fetched lazily so a retry can drop advanced options a server rejected.
     *
     * `--filter` needs server support (GitHub and GitLab have it; a small self-hosted git may
     * not), so [GitClonePlan.degraded] exists for the retry path.
     */
    fun arguments(): List<String> = buildList {
        add("clone")
        add("--progress")
        if (singleBranch) add("--single-branch")
        if (!tags) add("--no-tags")
        depth?.let { addAll(listOf("--depth", it.toString())) }
        if (partial) add("--filter=blob:none")
        branch?.takeIf(String::isNotBlank)?.let { addAll(listOf("--branch", it)) }
        // `--` keeps a URL that starts with a dash from being parsed as an option.
        add("--")
        add(url)
        add(destination)
    }

    /** Retry plan for a server that does not support partial clone or shallow history. */
    fun degraded(reason: String): GitClonePlan = when {
        "filter" in reason.lowercase() || "partial" in reason.lowercase() -> copy(partial = false)
        "depth" in reason.lowercase() || "shallow" in reason.lowercase() -> copy(depth = null)
        else -> copy(partial = false, depth = null)
    }
}

/** Incremental fetch: only the one branch the workspace actually tracks. */
object GitFetchPlan {

    fun arguments(branch: String?, depth: Int? = null, prune: Boolean = true): List<String> = buildList {
        add("fetch")
        add("--no-tags")
        add("--progress")
        if (prune) add("--prune")
        depth?.let { addAll(listOf("--depth", it.toString())) }
        add("origin")
        branch?.takeIf(String::isNotBlank)?.let(::add)
    }

    /** Rebase the local commits on top of the fetched branch, never resetting local work. */
    val rebaseArguments: List<String> =
        listOf("-c", "rebase.autoStash=true", "rebase", "--autostash", "FETCH_HEAD")

    /** How to decide whether a rebase is even needed. */
    val isAncestorArguments: List<String> =
        listOf("merge-base", "--is-ancestor", "FETCH_HEAD", "HEAD")
}

/** One progress line reported by git, already reduced to numbers. */
data class GitProgressUpdate(
    val phase: String,
    val percent: Int,
    val current: Int = 0,
    val total: Int = 0,
    val raw: String = "",
)

/**
 * Parses the `--progress` output git writes to stderr.
 *
 * The counters use carriage returns, so callers split on both `\r` and `\n` first.
 */
object GitProgressParser {

    private val counted = Regex(
        """^(Receiving objects|Resolving deltas|Counting objects|Compressing objects|Checking connectivity|Remote: Counting objects|Remote: Compressing objects)\s*:\s*(\d{1,3})%(?:\s*\((\d+)/(\d+)\))?""",
    )

    fun parse(line: String): GitProgressUpdate? {
        val cleaned = line.trim().trimStart('*', ' ', '\u001b').trim()
        if (cleaned.isEmpty()) return null
        val match = counted.find(cleaned) ?: return null
        val percent = match.groupValues[2].toIntOrNull()?.coerceIn(0, 100) ?: return null
        return GitProgressUpdate(
            phase = match.groupValues[1],
            percent = percent,
            current = match.groupValues[3].toIntOrNull() ?: 0,
            total = match.groupValues[4].toIntOrNull() ?: 0,
            raw = cleaned,
        )
    }

    /** Newest update from a whole chunk of stderr. */
    fun latest(chunk: String): GitProgressUpdate? =
        chunk.split('\r', '\n').asReversed().firstNotNullOfOrNull(::parse)
}

/**
 * One mutex per workspace, shared by every code path that runs git.
 *
 * Git is not safe against concurrent writers in a single repository: a `fetch` rewriting refs
 * while a `rebase` moves `HEAD` leaves `index.lock` behind and every later command fails. The
 * lock is keyed by the canonical workspace path so two projects never block each other.
 */
class GitWorkspaceLocks(
    private val waitTimeoutMillis: Long = 120_000L,
) {

    private class Entry {
        val mutex = Mutex()
        val users = AtomicInteger(0)
    }

    private val registry = HashMap<String, Entry>()

    fun key(workspace: File): String = key(workspace.absolutePath)

    fun key(workspacePath: String): String = runCatching {
        File(workspacePath).canonicalPath
    }.getOrElse { File(workspacePath).absolutePath }

    /** True when a git operation currently holds (or is waiting for) this workspace. */
    fun isBusy(workspace: File): Boolean = synchronized(registry) {
        (registry[key(workspace)]?.users?.get() ?: 0) > 0
    }

    /**
     * Runs [block] while holding the workspace lock.
     *
     * Acquiring the lock is bounded: waiting for ever is the same bug as an unbounded
     * `waitFor()`, so a stuck holder surfaces as [GitLockTimeoutException] instead of a freeze.
     */
    suspend fun <T> withLock(workspace: File, block: suspend () -> T): T =
        withLock(key(workspace), block)

    suspend fun <T> withLock(workspaceKey: String, block: suspend () -> T): T {
        val entry = synchronized(registry) {
            registry.getOrPut(workspaceKey) { Entry() }.also { it.users.incrementAndGet() }
        }
        try {
            val acquired = withTimeoutOrNull(waitTimeoutMillis) {
                entry.mutex.lock()
                true
            } ?: false
            if (!acquired) throw GitLockTimeoutException(workspaceKey, waitTimeoutMillis)
            try {
                return block()
            } finally {
                entry.mutex.unlock()
            }
        } finally {
            // Drop the entry only when nobody holds or waits for it, so the map cannot grow
            // without bound across a long session.
            synchronized(registry) {
                if (entry.users.decrementAndGet() == 0) registry.remove(workspaceKey)
            }
        }
    }
}

/** Process-wide registry so the clone path, the publisher and the agent share one lock. */
object GitSyncLocks {
    val global: GitWorkspaceLocks = GitWorkspaceLocks()
}
