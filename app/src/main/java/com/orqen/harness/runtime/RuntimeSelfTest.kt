package com.orqen.harness.runtime

import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.ProviderProfile
import com.orqen.harness.model.ProjectKind
import com.orqen.harness.model.RuntimeEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The "Test runtime" action: proves that a prompt really reaches a provider and a reply comes back.
 *
 * The existing connection tests only proved that an API key exists or that a process can be
 * spawned. Neither answers the question a user actually has when the screen spins: *did anything
 * answer me?* This sends a one-turn prompt through the real runtime and waits for the first piece
 * of assistant output, so a pass means a response was genuinely received.
 */
object RuntimeSelfTest {

    /** Everything the diagnostics page shows about one test. */
    data class Result(
        val ok: Boolean,
        val latencyMillis: Long,
        val reply: String = "",
        val error: String = "",
        val agent: String = "",
        val provider: String = "",
        val model: String = "",
    )

    /** Project id used for the probe workspace; sealed off from any real project. */
    private const val PROBE_PROJECT_ID = "runtime-selftest"
    private const val PROBE_SLUG = "runtime-selftest"
    private const val PROBE_PROMPT = "Reply with exactly: ok"
    private const val PROBE_TIMEOUT_MS = 150_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Runs one real prompt through [kind] with [provider].
     *
     * Fails with a precise reason instead of a vague "test failed": the caller shows the message
     * on the diagnostics page, redacted through [redactSecrets].
     */
    suspend fun run(
        kind: AgentKind,
        provider: ProviderProfile,
        timeoutMillis: Long = PROBE_TIMEOUT_MS,
    ): Result {
        if (AgentRunHost.isRunning) {
            return Result(
                ok = false,
                latencyMillis = 0L,
                error = "Stop the running task first: the test needs the runtime to itself.",
                agent = kind.title,
                provider = provider.kind.title,
                model = provider.model,
            )
        }
        val startedAt = System.nanoTime()
        return try {
            val reply = when (kind) {
                // A one-turn probe already exists for these two: use it, it is the same path.
                AgentKind.CLAUDE_CODE -> AgentRunHost.claude.hello(provider, timeoutMillis)
                AgentKind.ANTIGRAVITY -> AgentRunHost.antigravity.hello(timeoutMillis)
                // DeepSeek Harness has no one-turn entry point, so a real session is used.
                AgentKind.DEEPSEEK_HARNESS -> probeThroughSession(kind, provider, timeoutMillis)
            }
            val latency = (System.nanoTime() - startedAt) / 1_000_000L
            RunDiagnostics.log("runtime self-test ok in ${latency}ms (${kind.title})")
            Result(
                ok = true,
                latencyMillis = latency,
                reply = reply.trim().take(400),
                agent = kind.title,
                provider = provider.kind.title,
                model = provider.model,
            )
        } catch (error: Throwable) {
            val latency = (System.nanoTime() - startedAt) / 1_000_000L
            val message = redactedMessage(error)
            RunDiagnostics.log("runtime self-test failed in ${latency}ms: $message")
            Result(
                ok = false,
                latencyMillis = latency,
                error = message,
                agent = kind.title,
                provider = provider.kind.title,
                model = provider.model,
            )
        }
    }

    /**
     * Starts a real session in a throwaway workspace and waits for the first assistant output.
     *
     * The wait is on [RuntimeEvent.AssistantDelta], which only exists once the provider has really
     * streamed something — exactly the evidence the older tests were missing.
     */
    private suspend fun probeThroughSession(
        kind: AgentKind,
        provider: ProviderProfile,
        timeoutMillis: Long,
    ): String {
        val bridge = runCatching { AgentRunHost.registry.require(kind).runtime }.getOrNull()
            ?: error("The runtime registry is not available yet.")
        val firstOutput = CompletableDeferred<String>()
        val collector = scope.launch {
            runCatching {
                bridge.events.collect { event ->
                    when (event) {
                        is RuntimeEvent.AssistantDelta -> firstOutput.complete(event.text)
                        is RuntimeEvent.SessionFailed -> firstOutput.completeExceptionally(
                            IllegalStateException(event.reason),
                        )
                        else -> Unit
                    }
                }
            }
        }
        val session = scope.launch {
            runCatching {
                bridge.startSession(
                    projectId = PROBE_PROJECT_ID,
                    projectSlug = PROBE_SLUG,
                    projectKind = ProjectKind.QUICK_PROJECT,
                    prompt = PROBE_PROMPT,
                    conversationHistory = emptyList(),
                    provider = provider,
                    selectedSkill = null,
                )
            }.onFailure { error ->
                if (!firstOutput.isCompleted) {
                    firstOutput.completeExceptionally(error)
                }
            }
        }
        try {
            val reply = withTimeoutOrNull(timeoutMillis) { firstOutput.await() }
                ?: error("The runtime produced no output within ${timeoutMillis / 1_000} s.")
            // A response is proof; the session is then stopped so the probe costs one turn.
            return reply.ifBlank { "ok" }
        } finally {
            runCatching { bridge.stopActiveSession() }
            session.cancel()
            collector.cancel()
        }
    }
}
