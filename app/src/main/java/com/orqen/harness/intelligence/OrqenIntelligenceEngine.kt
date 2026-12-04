package com.orqen.harness.intelligence

/**
 * Orqen's native intelligence engine.
 *
 * It sits between a tool result and the model context: an agent runs a command,
 * the raw output is handed to this engine together with what is known about the
 * turn, and the engine returns text that carries the same facts in fewer tokens.
 *
 * Guarantees that callers rely on:
 *  - output is never invented, and a processor that is unsure returns null so the
 *    original text is used verbatim;
 *  - the engine never touches exit codes, error handling, tool execution or model
 *    routing, because it only ever rewrites the text of an already-finished result;
 *  - every call is thread-safe, so parallel agents can share one engine;
 *  - processing is bounded, so a 10 MB build log costs the same as a small one.
 */
class OrqenIntelligenceEngine(
    private val configProvider: () -> IntelligenceConfig = { OrqenIntelligence.config },
    private val memory: ContextIntelligence = OrqenIntelligence.memory,
    private val metrics: IntelligenceMetrics = OrqenIntelligence.metrics,
) {

    fun optimize(
        toolName: String,
        toolInputJson: String?,
        output: String,
        context: TaskContext = TaskContext(),
        toolCallId: String = "",
    ): OptimizationResult {
        val config = configProvider()
        if (output.isEmpty()) return OptimizationResult.passthrough(output, config.level, "empty")

        val level = config.level
        if (!config.enabled || level == OutputLevel.FULL) {
            return finish(OptimizationResult.passthrough(output, level, if (config.enabled) "full-level" else "disabled"))
        }
        val originalBytes = output.toByteArray().size
        if (originalBytes < config.minBytesToProcess) {
            return finish(OptimizationResult.passthrough(output, level, "below-threshold"))
        }

        val command = try {
            CommandClassifier.classify(toolName, toolInputJson)
        } catch (_: Throwable) {
            metrics.recordFailure()
            ClassifiedCommand(CommandKind.UNKNOWN)
        }

        // Deduplication needs a session scope: without one two parallel agents
        // could hide each other's output, so an unscoped call is never deduped.
        if (config.deduplicateIdenticalResults && toolCallId.isNotBlank() && context.sessionKey.isNotBlank()) {
            val hash = ContextIntelligence.hash(output)
            val previous = memory.previousIdentical(context.sessionKey, hash, toolCallId)
            if (previous != null) {
                metrics.recordCacheHit()
                val stub = duplicateStub(originalBytes, previous)
                return finish(
                    OptimizationResult(
                        text = stub,
                        originalBytes = originalBytes,
                        optimizedBytes = stub.toByteArray().size,
                        processorId = "dedupe",
                        level = level,
                        deduplicated = true,
                        estimatedOriginalTokens = TokenEstimator.estimate(output),
                        estimatedOptimizedTokens = TokenEstimator.estimate(stub),
                    ),
                )
            }
            metrics.recordCacheMiss()
        }

        val processor = OutputProcessors.forKind(command.kind)
            ?: return finish(OptimizationResult.passthrough(output, level, "no-processor", fallback = true))

        val bounded = bound(output)
        val role = context.role
        val effective = effectiveLevel(level, role, command.kind)
        val rewritten = try {
            processor.process(bounded, effective, role, command)
        } catch (_: Throwable) {
            metrics.recordFailure()
            null
        }

        // No confident rewrite, or a rewrite that is not actually smaller.
        if (rewritten.isNullOrBlank() || rewritten.length >= output.length) {
            return finish(OptimizationResult.passthrough(output, level, processor.id, fallback = true))
        }

        val result = OptimizationResult(
            text = rewritten,
            originalBytes = originalBytes,
            optimizedBytes = rewritten.toByteArray().size,
            processorId = processor.id,
            level = effective,
            fallback = false,
            deduplicated = false,
            estimatedOriginalTokens = TokenEstimator.estimate(output),
            estimatedOptimizedTokens = TokenEstimator.estimate(rewritten),
        )
        return finish(result)
    }

    fun clearSession(sessionKey: String) {
        if (sessionKey.isNotBlank()) memory.clearSession(sessionKey)
    }

    fun clearAll() {
        memory.clear()
    }

    private fun finish(result: OptimizationResult): OptimizationResult {
        metrics.record(result)
        return result
    }

    /**
     * Managers get summaries; a reviewer never loses diff context. Everything
     * else keeps the level the user configured.
     */
    private fun effectiveLevel(level: OutputLevel, role: AgentRole, kind: CommandKind): OutputLevel = when {
        role == AgentRole.MANAGER && level == OutputLevel.BALANCED -> OutputLevel.COMPACT
        role == AgentRole.REVIEWER && level == OutputLevel.COMPACT &&
            (kind == CommandKind.GIT_DIFF || kind == CommandKind.GIT_SHOW) -> OutputLevel.BALANCED
        else -> level
    }

    /** Bounds how much text a processor may ever look at. */
    private fun bound(output: String): String {
        if (output.length <= MAX_PROCESS_CHARS) return output
        val half = MAX_PROCESS_CHARS / 2
        return output.take(half) + "\n[orqen] … " + (output.length - MAX_PROCESS_CHARS) +
            " characters omitted from the middle before optimization\n" + output.takeLast(half)
    }

    private fun duplicateStub(originalBytes: Int, previousToolCallId: String): String =
        "[orqen] duplicate-output · this exact ${originalBytes}B output was already returned " +
            "in this conversation by tool call $previousToolCallId, so it is not repeated. " +
            "Reuse that result, or re-run the command if you need a fresh copy."

    private companion object {
        const val MAX_PROCESS_CHARS = 400_000
    }
}
