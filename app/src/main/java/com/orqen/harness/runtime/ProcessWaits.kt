package com.orqen.harness.runtime

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Bounded process waits and bounded teardown for the runtime bridges.
 *
 * Both halves of the original freeze live here:
 *
 *  - `Process.waitFor()` never returns for a child that stopped writing but never exited, and it
 *    cannot be cancelled;
 *  - tearing a session down used to happen inside the same `NonCancellable` block as the session
 *    itself, so a cleanup that hung kept the whole run alive for ever.
 *
 * Every wait below has a ceiling and every teardown has its own small budget.
 */

/** How long a process may take to exit after it stopped producing output. */
internal const val EXIT_GRACE_MILLIS = 60_000L

/** Ceiling for any single teardown step. */
internal const val TEARDOWN_TIMEOUT_MILLIS = 8_000L

/**
 * Waits up to [timeoutMillis] for [process] to exit.
 *
 * Returns null when the process is still alive, so the caller can kill it and report the honest
 * reason instead of blocking for ever.
 */
internal suspend fun awaitExitBounded(
    process: Process,
    timeoutMillis: Long = EXIT_GRACE_MILLIS,
): Int? {
    // The native process is polled without consuming the JVM's exit hook, and the polling itself
    // uses a cancellable `delay`: a stop request ends this wait at once instead of holding the
    // thread until the grace period expires.
    val native = process as? NativeSpawnProcess
    val deadline = System.nanoTime() + (timeoutMillis.coerceAtLeast(0L) * 1_000_000L)
    while (true) {
        if (native != null) {
            native.pollExit()?.let { return it }
        } else if (!process.isAlive) {
            return runCatching { process.exitValue() }.getOrNull()
        }
        if (System.nanoTime() >= deadline) return null
        delay(100)
    }
}

/**
 * Blocking form of [awaitExitBounded], for the synchronous
 * [com.orqen.harness.cloud.GitRunner] seam that cannot suspend.
 *
 * `Process.waitFor()` without a ceiling is what let a stalled `git fetch` hang the agent for
 * ever, and calling it from a worker thread only moves the freeze. This polls the native handle
 * with a deadline instead, so the caller always gets an answer: the exit code, or null when the
 * ceiling was reached and the process must be killed.
 */
internal fun awaitExitBlocking(process: Process, timeoutMillis: Long): Int? {
    val native = process as? NativeSpawnProcess
    val deadline = System.nanoTime() + (timeoutMillis.coerceAtLeast(0L) * 1_000_000L)
    while (true) {
        if (native != null) {
            native.pollExit()?.let { return it }
        } else if (!process.isAlive) {
            return runCatching { process.exitValue() }.getOrNull()
        }
        if (System.nanoTime() >= deadline) return null
        Thread.sleep(100)
    }
}

/**
 * Terminates [process] within a bounded time: polite signal first, then a forced kill.
 *
 * Returns true when the process is really gone. The caller reports a teardown that could not
 * complete instead of assuming it worked — a leaked runtime is what makes the *next* session's
 * events fight the current one.
 */
internal suspend fun terminateBounded(
    process: Process?,
    timeoutMillis: Long = TEARDOWN_TIMEOUT_MILLIS,
): Boolean {
    if (process == null) return true
    if (!process.isAlive) return true
    runCatching { process.destroy() }
    if (awaitExitBounded(process, timeoutMillis) != null) return true
    runCatching { process.destroyForcibly() }
    if (awaitExitBounded(process, 3_000L) != null) return true
    return !process.isAlive
}

/**
 * Sends SIGKILL to [process] and waits briefly, without any coroutine cooperation.
 *
 * Used from `NonCancellable` cleanup blocks, where suspending would be discarded; it therefore
 * runs the wait on the IO dispatcher with an explicit `withContext` and a hard timeout.
 */
internal suspend fun forceKill(process: Process?, waitMillis: Long = 2_000L) {
    if (process == null) return
    runCatching { process.destroyForcibly() }
    withContext(Dispatchers.IO) {
        runCatching { process.waitFor(waitMillis, TimeUnit.MILLISECONDS) }
    }
}
