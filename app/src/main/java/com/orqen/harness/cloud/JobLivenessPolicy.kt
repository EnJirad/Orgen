package com.orqen.harness.cloud

/**
 * Decides whether a long-running cloud build job is genuinely working or has been
 * left behind.
 *
 * The Build Manager used `job.isActive` as its only liveness signal, so a job that
 * stalled — a `CompletableDeferred` whose event never arrived, a cancelled request
 * whose coroutine never resumed — permanently blocked `syncLatestCloudBuild()` and
 * `resumePendingCloudCompletion()`. The held completion then had no owner and the
 * card span forever.
 */
object JobLivenessPolicy {

    /** How long a persisted build record may stay unchanged before the job is suspect. */
    const val DEFAULT_STALL_MILLIS: Long = 4 * 60_000L

    /**
     * True when a job claims to be active but the state it is supposed to advance has
     * not changed for [stallMillis].
     *
     * A missing progress timestamp means "unknown", not "stalled": a job that has not
     * persisted anything yet must be given its own timeout rather than being killed
     * the moment it starts.
     */
    fun isStalled(
        active: Boolean,
        lastProgressAtMillis: Long,
        nowMillis: Long,
        stallMillis: Long = DEFAULT_STALL_MILLIS,
    ): Boolean {
        if (!active) return false
        if (lastProgressAtMillis <= 0L) return false
        if (stallMillis <= 0L) return false
        // A clock that moved backwards (timezone/elapsed-realtime reset) must not be
        // read as an infinite stall.
        if (nowMillis < lastProgressAtMillis) return false
        return nowMillis - lastProgressAtMillis >= stallMillis
    }

    /**
     * True when the caller may take over a build: either nothing is running, or what
     * claims to be running has stopped making progress.
     */
    fun canTakeOver(
        active: Boolean,
        lastProgressAtMillis: Long,
        nowMillis: Long,
        stallMillis: Long = DEFAULT_STALL_MILLIS,
    ): Boolean = !active || isStalled(active, lastProgressAtMillis, nowMillis, stallMillis)
}
