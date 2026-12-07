package com.orqen.harness.swarm

import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Structured messages agents exchange during a swarm run.
 *
 * Deliberately a closed set: free-form chatter between workers is what turns a team into an
 * unbounded loop of agents agreeing with each other. Every message has a type the lead can act
 * on, and there is no message type for hidden reasoning — only work products, requests and
 * blockers.
 */
enum class SwarmMessageType(val wireName: String) {
    TASK_ASSIGNMENT("task_assignment"),
    TASK_STARTED("task_started"),
    TASK_PROGRESS("task_progress"),
    CONTEXT_REQUEST("context_request"),
    CONTEXT_RESPONSE("context_response"),
    FINDING("finding"),
    BLOCKER("blocker"),
    REVIEW_REQUEST("review_request"),
    REVIEW_RESULT("review_result"),
    TASK_COMPLETED("task_completed"),
    TASK_FAILED("task_failed"),
    TASK_RETRY("task_retry"),
    HANDOFF("handoff"),
    ;

    companion object {
        fun fromWire(value: String?): SwarmMessageType? =
            entries.firstOrNull { it.wireName == value?.trim()?.lowercase() }
    }
}

/** One message on the bus. [body] is the shared content; never chain-of-thought. */
data class SwarmMessage(
    val id: String = UUID.randomUUID().toString(),
    val runId: String,
    val type: SwarmMessageType,
    val fromMemberId: String,
    val toMemberId: String? = null,
    val taskId: String? = null,
    val body: String,
    val atMillis: Long = 0L,
    val round: Int = 0,
    /** True when the body was truncated to respect the message size limit. */
    val truncated: Boolean = false,
)

/** Why the bus stopped accepting messages. */
enum class SwarmBusStopReason { ROUND_LIMIT, MESSAGE_LIMIT, TOKEN_BUDGET, SIZE_LIMIT }

/** Result of publishing to the bus. */
sealed interface SwarmPublishResult {
    data class Accepted(val message: SwarmMessage) : SwarmPublishResult
    data class Rejected(val reason: SwarmBusStopReason, val note: String) : SwarmPublishResult
}

/**
 * Bounded message bus for agent-to-agent collaboration.
 *
 * Three independent ceilings stop a team from talking for ever:
 *
 *  - [maxRounds] — how many times the lead may re-open the conversation;
 *  - [maxMessages] — how many messages may exist in one run;
 *  - [maxTotalChars] — the token-equivalent ceiling expressed in characters, because the bus
 *    never talks to a provider and therefore has no real token count to report.
 *
 * A rejected message is never silently dropped: the caller receives the reason and the lead is
 * expected to finish with what it has.
 */
class SwarmMessageBus(
    private val runId: String,
    private val maxRounds: Int = DEFAULT_MAX_ROUNDS,
    private val maxMessages: Int = DEFAULT_MAX_MESSAGES,
    private val maxTotalChars: Int = DEFAULT_MAX_TOTAL_CHARS,
    private val maxBodyChars: Int = DEFAULT_MAX_BODY_CHARS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    /**
     * Copy-on-write so readers never need the coroutine mutex.
     *
     * The lead and every worker read the transcript while other agents publish; a plain
     * `mutableListOf` would throw `ConcurrentModificationException` under the parallel scheduler.
     */
    private val messages = java.util.concurrent.CopyOnWriteArrayList<SwarmMessage>()
    private val totalChars = AtomicInteger(0)

    @Volatile
    private var round = 0

    @Volatile
    private var stopReason: SwarmBusStopReason? = null

    /** The reason the bus closed, or null while it still accepts messages. */
    val stop: SwarmBusStopReason? get() = stopReason

    val size: Int get() = messages.size

    suspend fun publish(
        type: SwarmMessageType,
        fromMemberId: String,
        body: String,
        toMemberId: String? = null,
        taskId: String? = null,
    ): SwarmPublishResult = lock.withLock {
        stopReason?.let { reason ->
            return@withLock SwarmPublishResult.Rejected(reason, describe(reason))
        }
        if (messages.size >= maxMessages) {
            stopReason = SwarmBusStopReason.MESSAGE_LIMIT
            return@withLock SwarmPublishResult.Rejected(SwarmBusStopReason.MESSAGE_LIMIT, describe(SwarmBusStopReason.MESSAGE_LIMIT))
        }

        val cleaned = redact(body.trim())
        val room = maxTotalChars - totalChars.get()
        if (room <= 0) {
            stopReason = SwarmBusStopReason.TOKEN_BUDGET
            return@withLock SwarmPublishResult.Rejected(SwarmBusStopReason.TOKEN_BUDGET, describe(SwarmBusStopReason.TOKEN_BUDGET))
        }
        val limit = minOf(maxBodyChars, room)
        val text = if (cleaned.length > limit) cleaned.take(limit) else cleaned
        val truncated = text.length < cleaned.length

        val message = SwarmMessage(
            runId = runId,
            type = type,
            fromMemberId = fromMemberId,
            toMemberId = toMemberId,
            taskId = taskId,
            body = text,
            atMillis = clock(),
            round = round,
            truncated = truncated,
        )
        messages += message
        totalChars.addAndGet(text.length)
        SwarmPublishResult.Accepted(message)
    }

    /**
     * Opens a new collaboration round.
     *
     * Returns false when the round ceiling is reached, which is the signal for the lead to stop
     * delegating and to report what the team has.
     */
    suspend fun nextRound(): Boolean = lock.withLock {
        if (stopReason == SwarmBusStopReason.ROUND_LIMIT) return@withLock false
        if (round + 1 >= maxRounds) {
            stopReason = SwarmBusStopReason.ROUND_LIMIT
            return@withLock false
        }
        round += 1
        true
    }

    /** Closes the bus so no further message is accepted. */
    suspend fun close(reason: SwarmBusStopReason) = lock.withLock {
        if (stopReason == null) stopReason = reason
    }

    fun history(): List<SwarmMessage> = messages.toList()

    fun forTask(taskId: String): List<SwarmMessage> =
        history().filter { it.taskId == taskId }

    fun byType(type: SwarmMessageType): List<SwarmMessage> =
        history().filter { it.type == type }

    /**
     * Compact transcript handed to the lead or to a worker.
     *
     * Bugs, blockers and findings come first: those are what change a plan. Routine progress
     * chatter is dropped once the transcript is long, because it is the least informative part.
     */
    fun transcript(maxChars: Int = DEFAULT_TRANSCRIPT_CHARS): String {
        val ordered = history().sortedBy { importance(it.type) }
        val builder = StringBuilder()
        for (message in ordered) {
            val line = "[${message.type.wireName}] ${message.fromMemberId}" +
                (message.taskId?.let { " task=$it" } ?: "") +
                ": ${message.body.replace('\n', ' ')}"
            if (builder.length + line.length + 1 > maxChars) {
                builder.append("\n… transcript truncated")
                break
            }
            builder.appendLine(line)
        }
        return builder.toString().trim()
    }

    /** Lower sorts first. Blockers and findings matter more than progress pings. */
    private fun importance(type: SwarmMessageType): Int = when (type) {
        SwarmMessageType.BLOCKER -> 0
        SwarmMessageType.REVIEW_RESULT -> 1
        SwarmMessageType.FINDING -> 2
        SwarmMessageType.CONTEXT_REQUEST -> 3
        SwarmMessageType.CONTEXT_RESPONSE -> 4
        SwarmMessageType.TASK_FAILED -> 5
        SwarmMessageType.TASK_COMPLETED -> 6
        SwarmMessageType.TASK_RETRY -> 7
        SwarmMessageType.REVIEW_REQUEST -> 8
        SwarmMessageType.HANDOFF -> 9
        SwarmMessageType.TASK_ASSIGNMENT -> 10
        SwarmMessageType.TASK_STARTED -> 11
        SwarmMessageType.TASK_PROGRESS -> 12
    }

    private fun describe(reason: SwarmBusStopReason): String = when (reason) {
        SwarmBusStopReason.ROUND_LIMIT -> "the collaboration round limit was reached"
        SwarmBusStopReason.MESSAGE_LIMIT -> "the message limit was reached"
        SwarmBusStopReason.TOKEN_BUDGET -> "the collaboration budget was exhausted"
        SwarmBusStopReason.SIZE_LIMIT -> "the message was larger than the limit"
    }

    companion object {
        const val DEFAULT_MAX_ROUNDS = 6
        const val DEFAULT_MAX_MESSAGES = 200
        /** ~4 characters per token, so 96k characters is roughly a 24k-token conversation. */
        const val DEFAULT_MAX_TOTAL_CHARS = 96_000
        const val DEFAULT_MAX_BODY_CHARS = 8_000
        const val DEFAULT_TRANSCRIPT_CHARS = 12_000

        private val secretPatterns = listOf(
            Regex("""(?i)(api[_-]?key|token|secret|password)\s*[:=]\s*\S+"""),
            Regex("""(?i)bearer\s+[A-Za-z0-9._\-]{8,}"""),
            Regex("""\bsk-[A-Za-z0-9]{8,}\b"""),
            Regex("""\bgh[pousr]_[A-Za-z0-9]{16,}\b"""),
            Regex("""\bgithub_pat_[A-Za-z0-9_]{20,}\b"""),
        )

        /**
         * Removes credentials before a message is stored or shown.
         *
         * Workers are language models: they echo whatever the user pasted, including a key. The
         * bus is the one place every agent's text passes through, so it is the right place to
         * scrub it rather than trusting each caller.
         */
        fun redact(text: String): String {
            var result = text
            secretPatterns.forEach { pattern ->
                result = pattern.replace(result, "[redacted]")
            }
            return result
        }
    }
}
