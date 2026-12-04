package com.orqen.harness.intelligence

import java.security.MessageDigest

/**
 * Session-scoped memory of what already entered the model context.
 *
 * Two questions are answered here:
 *  - "is this exact tool output already in this conversation?" (deduplication)
 *  - "is this file still the version we last read?" (freshness)
 *
 * The cache is bounded twice over: by entry count and by retained key size, both
 * configurable, so a long session cannot grow it without limit. Entries are
 * scoped by session key, so parallel agents never read each other's state.
 */
class ContextIntelligence(
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxTotalChars: Int = MAX_TOTAL_CHARS,
) {
    private data class Entry(val toolCallId: String, val weight: Int)

    /**
     * Access-ordered so the least recently used entries are evicted first.
     * Eviction happens only in [trimToBudget], which keeps the retained-size
     * accounting in a single place.
     */
    private val outputs = LinkedHashMap<String, Entry>(64, 0.75f, true)

    private val files = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean = size > maxEntries
    }

    private var retainedChars = 0

    /**
     * Records [contentHash] for this session and returns the tool call id that
     * produced an identical result earlier, or null when it is new.
     */
    @Synchronized
    fun previousIdentical(sessionKey: String, contentHash: String, toolCallId: String): String? {
        val key = sessionKey + '|' + contentHash
        val existing = outputs[key]
        if (existing != null) {
            if (existing.toolCallId != toolCallId) return existing.toolCallId
            return null
        }
        val weight = key.length * 2
        outputs[key] = Entry(toolCallId, weight)
        retainedChars += weight
        trimToBudget()
        return null
    }

    /** Records the last seen content hash for [path], returning true when it changed. */
    @Synchronized
    fun fileChanged(sessionKey: String, path: String, contentHash: String): Boolean {
        val key = sessionKey + '|' + path
        val previous = files[key]
        files[key] = contentHash
        return previous != contentHash
    }

    @Synchronized
    fun size(): Int = outputs.size + files.size

    @Synchronized
    fun clear() {
        outputs.clear()
        files.clear()
        retainedChars = 0
    }

    @Synchronized
    fun clearSession(sessionKey: String) {
        val prefix = sessionKey + '|'
        val iterator = outputs.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key.startsWith(prefix)) {
                retainedChars -= entry.value.weight
                iterator.remove()
            }
        }
        files.keys.removeAll { it.startsWith(prefix) }
        if (retainedChars < 0) retainedChars = 0
    }

    private fun trimToBudget() {
        val iterator = outputs.entries.iterator()
        while ((retainedChars > maxTotalChars || outputs.size > maxEntries) && iterator.hasNext()) {
            val entry = iterator.next()
            retainedChars -= entry.value.weight
            iterator.remove()
        }
    }

    companion object {
        private const val MAX_ENTRIES = 512
        private const val MAX_TOTAL_CHARS = 400_000

        /** Short, stable fingerprint used for deduplication and freshness checks. */
        fun hash(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = digest.digest(text.toByteArray(Charsets.UTF_8))
            val builder = StringBuilder(32)
            for (index in 0 until 16) {
                val value = bytes[index].toInt() and 0xFF
                builder.append(HEX[value ushr 4]).append(HEX[value and 0x0F])
            }
            return builder.toString()
        }

        private val HEX = "0123456789abcdef".toCharArray()
    }
}
