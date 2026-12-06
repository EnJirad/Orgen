package com.orqen.harness.runtime

/**
 * A prompt after bounding, with the numbers the diagnostics page reports.
 */
data class BoundedPrompt(
    val text: String,
    val chars: Int,
    val estimatedTokens: Int,
    val trimmed: Boolean,
    val originalChars: Int,
) {
    val droppedChars: Int get() = (originalChars - chars).coerceAtLeast(0)
}

/**
 * Keeps a prompt inside a real token budget instead of hoping it fits.
 *
 * A resumed task used to append the whole operation ledger, the whole changed-file list and the
 * tail of the previous answer on top of the conversation history, with no ceiling. The resulting
 * prompt could be far larger than the model's context, at which point the provider rejects the
 * request or the runtime cannot even start — which looks exactly like an agent that "never
 * answers". Everything that builds a prompt now runs through [bound] first.
 *
 * The estimate is deliberately conservative: ~4 characters per token for English code and text.
 * It is only used to decide when to trim, never to claim an exact count.
 */
object PromptBudget {

    /** Rough characters per token; the usual English/code ratio. */
    const val CHARS_PER_TOKEN = 4

    /**
     * Hard ceiling for one prompt, in characters (~30 000 tokens).
     *
     * Chosen to leave room for the model's own output inside a 200k-token window while still
     * allowing a large resume block. It is a safety net, not a target.
     */
    const val MAX_PROMPT_CHARS = 120_000

    /** How much history may be carried into a prompt. */
    const val MAX_HISTORY_CHARS = 40_000

    /** Cap for the resume/checkpoint block alone, so it can never dominate the prompt. */
    const val MAX_RESUME_BLOCK_CHARS = 6_000

    /** Cap for a single attached-file or tool-output block. */
    const val MAX_TOOL_OUTPUT_CHARS = 12_000

    fun estimateTokens(chars: Int): Int = (chars.coerceAtLeast(0) + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN

    fun estimateTokens(text: String): Int = estimateTokens(text.length)

    /**
     * Trims [prompt] to at most [maxChars] while keeping the parts that matter.
     *
     * The head of a prompt is the user's task and the workspace rules; the tail is the most recent
     * continuation state. Both are kept, and the middle — usually the oldest history — is replaced
     * by a single marker line, so the model is told the transcript was shortened instead of
     * silently reading a message that jumps.
     */
    fun bound(prompt: String, maxChars: Int = MAX_PROMPT_CHARS): BoundedPrompt {
        val limit = maxChars.coerceAtLeast(MIN_PROMPT_CHARS)
        if (prompt.length <= limit) {
            return BoundedPrompt(
                text = prompt,
                chars = prompt.length,
                estimatedTokens = estimateTokens(prompt.length),
                trimmed = false,
                originalChars = prompt.length,
            )
        }
        val marker = "\n\n[… ${prompt.length - limit} characters of earlier context omitted to fit the model budget …]\n\n"
        val available = (limit - marker.length).coerceAtLeast(MIN_PROMPT_CHARS / 2)
        val headChars = (available * 45) / 100
        val tailChars = available - headChars
        val head = prompt.take(headChars)
        val tail = prompt.takeLast(tailChars)
        val text = head + marker + tail
        return BoundedPrompt(
            text = text,
            chars = text.length,
            estimatedTokens = estimateTokens(text.length),
            trimmed = true,
            originalChars = prompt.length,
        )
    }

    /**
     * Bounds a resume/checkpoint block on its own.
     *
     * A block that is already small is returned untouched, so the common case costs nothing.
     */
    fun boundResumeBlock(block: String, maxChars: Int = MAX_RESUME_BLOCK_CHARS): String {
        if (block.length <= maxChars) return block
        val keepTail = (maxChars * 3) / 4
        val keepHead = maxChars - keepTail
        return block.take(keepHead) +
            "\n[… resume detail trimmed to fit the context budget …]\n" +
            block.takeLast(keepTail)
    }

    /** Truncates a tool output block for the prompt, keeping its head and tail. */
    fun boundToolOutput(output: String, maxChars: Int = MAX_TOOL_OUTPUT_CHARS): String {
        if (output.length <= maxChars) return output
        val keepTail = maxChars / 3
        val keepHead = maxChars - keepTail
        return output.take(keepHead) +
            "\n[… ${output.length - maxChars} characters of output omitted …]\n" +
            output.takeLast(keepTail)
    }

    /** True when a prompt would exceed the hard ceiling and must not be sent as-is. */
    fun exceedsHardLimit(prompt: String): Boolean = prompt.length > MAX_PROMPT_CHARS

    private const val MIN_PROMPT_CHARS = 2_000
}
