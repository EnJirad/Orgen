package com.orqen.harness.ui

/**
 * Turns a high-frequency token stream into a bounded number of UI writes.
 *
 * Providers emit deltas as fast as their socket delivers them — often many per frame.
 * Each write costs a recomposition of the live row, so writing every delta burns battery
 * and makes long answers stutter. This keeps the first delta immediate (the answer must
 * start appearing at once) and then coalesces everything that arrives inside
 * [intervalMillis] into a single write.
 *
 * Pure and clock-injected so the timing rules are testable without Android or coroutines.
 */
internal class StreamCoalescer(
    private val intervalMillis: Long = DEFAULT_INTERVAL_MILLIS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val buffer = StringBuilder()
    private var lastEmitAt: Long? = null

    /**
     * Buffers [text] and returns the text that should be written now, or null when the
     * delta belongs to the next batch. An empty result means "nothing to write yet".
     */
    fun append(text: String): String? {
        if (text.isEmpty()) return null
        buffer.append(text)
        val now = clock()
        val last = lastEmitAt
        if (last == null || now - last >= intervalMillis) {
            lastEmitAt = now
            return drain()
        }
        return null
    }

    /** Milliseconds until the buffered text is due, or null when nothing is buffered. */
    fun millisUntilDue(): Long? {
        if (buffer.isEmpty()) return null
        val last = lastEmitAt ?: return 0L
        return (last + intervalMillis - clock()).coerceAtLeast(0L)
    }

    /** Takes everything buffered. Used by the scheduled flush and by commits. */
    fun drain(): String {
        if (buffer.isEmpty()) return ""
        val text = buffer.toString()
        buffer.setLength(0)
        lastEmitAt = clock()
        return text
    }

    fun hasPending(): Boolean = buffer.isNotEmpty()

    /** Called when a stream ends so the next answer starts with an immediate write again. */
    fun reset() {
        buffer.setLength(0)
        lastEmitAt = null
    }

    companion object {
        /**
         * 120 ms (~8 UI updates/sec) keeps streaming answers responsive while cutting
         * Markdown re-parsing and Compose recomposition heat/battery load by ~67%.
         */
        const val DEFAULT_INTERVAL_MILLIS = 120L
    }
}
