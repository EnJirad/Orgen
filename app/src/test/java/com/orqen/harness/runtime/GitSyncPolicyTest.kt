package com.orqen.harness.runtime

import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Regression tests for the git synchronisation policy.
 *
 * The reported failure was "the AI hangs during Git Fetch, Pull, Rebase and Push". Three
 * separate defects produced it and each is pinned here:
 *
 *  - git processes were waited on without any ceiling;
 *  - nothing serialised git operations per workspace, so fetch/rebase could collide on
 *    `index.lock`;
 *  - every non-zero exit became one opaque message, so an expired token looked like a
 *    network outage.
 */
class GitSyncPolicyTest {

    // --- bounded timeouts ------------------------------------------------------------------

    @Test
    fun everyOperationHasABoundedCeiling() {
        GitOperation.entries.forEach { operation ->
            assertTrue(
                "${operation.name} must have a ceiling",
                operation.ceilingMillis in 1..(60 * 60_000L),
            )
        }
    }

    @Test
    fun networkOperationsGetLongerCeilingsThanLocalReads() {
        assertTrue(GitOperation.CLONE.ceilingMillis > GitOperation.LOCAL.ceilingMillis)
        assertTrue(GitOperation.FETCH.ceilingMillis > GitOperation.LOCAL.ceilingMillis)
        assertTrue(GitOperation.PUSH.ceilingMillis > GitOperation.LOCAL.ceilingMillis)
    }

    @Test
    fun operationIsDerivedFromTheGitVerb() {
        assertEquals(GitOperation.CLONE, GitOperation.forArguments(listOf("clone", "--depth", "1", "https://x/y.git")))
        assertEquals(GitOperation.FETCH, GitOperation.forArguments(listOf("fetch", "--no-tags", "origin", "main")))
        assertEquals(GitOperation.PUSH, GitOperation.forArguments(listOf("push", "origin", "HEAD:refs/heads/main")))
        assertEquals(GitOperation.PULL, GitOperation.forArguments(listOf("pull", "--rebase")))
        assertEquals(GitOperation.REBASE, GitOperation.forArguments(listOf("rebase", "FETCH_HEAD")))
        assertEquals(GitOperation.LOCAL, GitOperation.forArguments(listOf("status", "--porcelain=v1")))
        // `ls-remote` is a network call even though it looks like a local query.
        assertEquals(GitOperation.FETCH, GitOperation.forArguments(listOf("ls-remote", "origin")))
    }

    // --- error classification --------------------------------------------------------------

    @Test
    fun successfulExitIsNotAFailure() {
        val failure = GitFailureClassifier.classify(0, "Everything up-to-date")

        assertEquals(GitFailureKind.NONE, failure.kind)
        assertFalse(failure.retryable)
    }

    @Test
    fun authenticationFailureIsNotReportedAsANetworkError() {
        val failure = GitFailureClassifier.classify(
            128,
            "remote: Invalid username or password.\nfatal: Authentication failed for 'https://github.com/x/y.git/'",
        )

        assertEquals(GitFailureKind.AUTHENTICATION, failure.kind)
        // Retrying with the same bad token would loop; the user must reconnect.
        assertFalse(failure.retryable)
        assertTrue(failure.message.contains("Reconnect", ignoreCase = true))
    }

    @Test
    fun rateLimitIsDetectedAndIsRetryable() {
        val failure = GitFailureClassifier.classify(128, "fatal: the remote end hung up; 429 Too Many Requests")

        assertEquals(GitFailureKind.RATE_LIMIT, failure.kind)
        assertTrue(failure.retryable)
    }

    @Test
    fun networkFailureIsRetryableAndKeepsItsOwnMessage() {
        val failure = GitFailureClassifier.classify(
            128,
            "fatal: unable to access 'https://github.com/x/y.git/': Could not resolve host: github.com",
        )

        assertEquals(GitFailureKind.NETWORK, failure.kind)
        assertTrue(failure.retryable)
    }

    @Test
    fun missingRepositoryIsDistinguishedFromAuthAndNetwork() {
        val failure = GitFailureClassifier.classify(
            128,
            "remote: Repository not found.\nfatal: repository 'https://github.com/x/y.git/' not found",
        )

        assertEquals(GitFailureKind.NOT_FOUND, failure.kind)
        assertFalse(failure.retryable)
    }

    @Test
    fun indexLockContentionIsReportedAsLocked() {
        val failure = GitFailureClassifier.classify(
            128,
            "fatal: Unable to create '/w/.git/index.lock': File exists.",
        )

        assertEquals(GitFailureKind.LOCKED, failure.kind)
    }

    @Test
    fun conflictIsNotSilentlyTreatedAsSuccess() {
        val failure = GitFailureClassifier.classify(1, "error: Your local changes would be overwritten by merge")

        assertEquals(GitFailureKind.CONFLICT, failure.kind)
    }

    @Test
    fun timeoutIsItsOwnKindAndRetryable() {
        val failure = GitFailureClassifier.classify(-1, "Receiving objects: 12%", timedOut = true)

        assertEquals(GitFailureKind.TIMEOUT, failure.kind)
        assertTrue(failure.retryable)
    }

    @Test
    fun unknownFailureKeepsTheLastGitLineInsteadOfDiscardingTheCause() {
        val failure = GitFailureClassifier.classify(128, "something odd happened\nfatal: very specific problem")

        assertEquals(GitFailureKind.UNKNOWN, failure.kind)
        assertTrue("the real cause must survive", failure.message.contains("very specific problem"))
    }

    // --- clone layering --------------------------------------------------------------------

    @Test
    fun cloneIsShallowSingleBranchAndBlobFilteredByDefault() {
        val arguments = GitClonePlan(url = "https://github.com/x/y.git").arguments()

        assertEquals("clone", arguments.first())
        assertTrue(arguments.contains("--depth"))
        assertEquals("1", arguments[arguments.indexOf("--depth") + 1])
        assertTrue(arguments.contains("--single-branch"))
        assertTrue(arguments.contains("--no-tags"))
        assertTrue(arguments.contains("--filter=blob:none"))
        assertTrue(arguments.contains("--progress"))
    }

    @Test
    fun cloneSeparatesTheUrlWithADoubleDashAndEndsWithTheDestination() {
        val arguments = GitClonePlan(url = "https://github.com/x/y.git", branch = "dev").arguments()

        val dashDash = arguments.indexOf("--")
        assertTrue("the url must follow --", dashDash >= 0)
        assertEquals("https://github.com/x/y.git", arguments[dashDash + 1])
        assertEquals(".", arguments.last())
        assertEquals("dev", arguments[arguments.indexOf("--branch") + 1])
    }

    @Test
    fun cloneCanBeDegradedForServersWithoutPartialCloneSupport() {
        val plan = GitClonePlan(url = "https://git.example/a.git")
        val degraded = plan.degraded("warning: filtering not recognized by server")

        assertFalse(degraded.partial)
        assertTrue(degraded.arguments().none { it.startsWith("--filter") })
    }

    @Test
    fun cloneDropsTheDepthWhenShallowIsUnsupported() {
        val degraded = GitClonePlan(url = "https://git.example/a.git").degraded("server does not support shallow")

        assertNull(degraded.depth)
        assertTrue(degraded.arguments().none { it == "--depth" })
    }

    @Test
    fun fetchAsksForOneBranchAndNeverWritesTags() {
        val arguments = GitFetchPlan.arguments("main")

        assertEquals("fetch", arguments.first())
        assertTrue(arguments.contains("--no-tags"))
        assertTrue(arguments.contains("origin"))
        assertEquals("main", arguments.last())
    }

    @Test
    fun rebaseNeverResetsLocalWork() {
        assertTrue(GitFetchPlan.rebaseArguments.contains("--autostash"))
        assertTrue(GitFetchPlan.rebaseArguments.contains("FETCH_HEAD"))
        GitFetchPlan.rebaseArguments.forEach { argument ->
            assertFalse("rebase must not reset", argument == "--hard")
            assertFalse("rebase must not force", argument == "--force")
        }
    }

    // --- progress --------------------------------------------------------------------------

    @Test
    fun progressIsParsedFromGitStderr() {
        val update = GitProgressParser.parse("Receiving objects:  47% (1234/2600)")

        assertNotNull(update)
        assertEquals("Receiving objects", update!!.phase)
        assertEquals(47, update.percent)
        assertEquals(1234, update.current)
        assertEquals(2600, update.total)
    }

    @Test
    fun progressHandlesRemotePrefixedAndCarriageReturnedLines() {
        val latest = GitProgressParser.latest(
            "Remote: Compressing objects: 10% (1/10)\rReceiving objects:  99% (99/100)\r",
        )

        assertNotNull(latest)
        assertEquals("Receiving objects", latest!!.phase)
        assertEquals(99, latest.percent)
    }

    @Test
    fun nonProgressLinesAreIgnored() {
        assertNull(GitProgressParser.parse("Cloning into '.'..."))
        assertNull(GitProgressParser.parse(""))
    }

    // --- per-workspace mutex ---------------------------------------------------------------

    @Test
    fun twoOperationsInTheSameWorkspaceRunOneAfterTheOther() = runBlocking {
        val locks = GitWorkspaceLocks()
        val workspace = File("build/test-git-lock-a")
        val order = mutableListOf<String>()

        val first = launch {
            locks.withLock(workspace) {
                order += "first-start"
                delay(120)
                order += "first-end"
            }
        }
        val second = launch {
            delay(20)
            locks.withLock(workspace) {
                order += "second-start"
                order += "second-end"
            }
        }
        first.join()
        second.join()

        assertEquals(listOf("first-start", "first-end", "second-start", "second-end"), order)
    }

    @Test
    fun differentWorkspacesDoNotBlockEachOther() = runBlocking {
        val locks = GitWorkspaceLocks()
        val a = File("build/test-git-lock-b")
        val b = File("build/test-git-lock-c")

        val held = launch { locks.withLock(a) { delay(400) } }
        delay(50)

        // b must be free while a is held.
        val started = async {
            locks.withLock(b) { "ran" }
        }
        assertEquals("ran", started.await())
        held.join()
    }

    @Test
    fun aStuckHolderSurfacesAsALockTimeoutInsteadOfHanging() = runBlocking {
        val locks = GitWorkspaceLocks(waitTimeoutMillis = 150)
        val workspace = File("build/test-git-lock-d")

        val held = launch {
            locks.withLock(workspace) { delay(2_000) }
        }
        delay(50)

        try {
            locks.withLock(workspace) { "should not run" }
            fail("expected a GitLockTimeoutException")
        } catch (expected: GitLockTimeoutException) {
            assertTrue(expected.message!!.contains("still running"))
        } finally {
            held.cancel()
        }
    }

    @Test
    fun busyIsTrueOnlyWhileTheWorkspaceIsHeld() = runBlocking {
        val locks = GitWorkspaceLocks()
        val workspace = File("build/test-git-lock-e")

        assertFalse(locks.isBusy(workspace))
        val held = launch { locks.withLock(workspace) { delay(300) } }
        delay(60)
        assertTrue("a held workspace must report busy", locks.isBusy(workspace))
        held.join()
        // The registry entry is dropped once the last user leaves.
        delay(50)
        assertFalse(locks.isBusy(workspace))
    }
}
