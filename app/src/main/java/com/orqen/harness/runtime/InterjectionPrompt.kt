package com.orqen.harness.runtime

/**
 * Builds the prompt fragment that carries instructions typed while a task was already running.
 *
 * Kept free of Android types so the wording can be asserted in a plain unit test: the text is
 * what makes the agent fold an addition into the running work instead of treating it as a brand
 * new task and losing the half-finished result.
 */
internal object InterjectionPrompt {

    /** Fence used so the model can tell the user's mid-run additions apart from the request. */
    private const val OPEN_TAG = "<user_interjection>"

    private const val CLOSE_TAG = "</user_interjection>"

    /**
     * Returns the fragment for [instructions], or an empty string when there is nothing to add.
     *
     * An empty result keeps the caller from appending a pointless wrapper to every prompt.
     */
    fun block(instructions: List<String>): String {
        val clean = instructions.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return ""
        return buildString {
            appendLine()
            appendLine(OPEN_TAG)
            appendLine("The user added these instructions while this task was already running.")
            appendLine("They are additions to the current task, not a new task: fold them into the work in progress.")
            clean.forEach { appendLine("- $it") }
            appendLine(CLOSE_TAG)
        }
    }
}
