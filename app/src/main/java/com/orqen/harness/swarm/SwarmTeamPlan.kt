package com.orqen.harness.swarm

/**
 * Turns the lead agent's loose task list into a plan a parallel team can actually execute.
 *
 * The lead is a language model: it writes good task titles but it does not know which two tasks
 * will end up editing the same file. When two workers rewrite the same file at the same time the
 * last one silently wins and the run produces a half-applied change. This object closes that gap
 * by deriving ordering from the files each task declares, so the scheduler keeps real parallelism
 * for disjoint work and falls back to a strict order for work that collides.
 *
 * Kept free of Android and coroutine types so the rules are unit-testable.
 */
object SwarmTeamPlan {

    /**
     * Adds dependency edges so two tasks that declare the same file never run at the same time.
     *
     * Only edges from a later task to an earlier one are added, which keeps the graph acyclic by
     * construction: no task can ever end up depending on work that follows it.
     */
    fun serializeSharedFiles(graph: SwarmTaskGraph): SwarmTaskGraph {
        if (graph.tasks.size < 2) return graph
        val ordered = graph.tasks
        val adjusted = ordered.mapIndexed { index, task ->
            val files = task.canonicalFiles()
            if (files.isEmpty()) return@mapIndexed task
            val blocking = ordered.take(index)
                .filter { earlier -> earlier.canonicalFiles().any { it in files } }
                .map { it.id }
            val newEdges = blocking.filter { it !in task.dependsOn }
            if (newEdges.isEmpty()) task else task.copy(dependsOn = task.dependsOn + newEdges)
        }
        return graph.copy(tasks = adjusted)
    }

    /**
     * Pairs of task ids whose declared file scopes overlap.
     *
     * The coordinator uses this to explain a serialised plan instead of leaving the user to guess
     * why two tasks that looked parallel ran one after the other.
     */
    fun conflictingPairs(graph: SwarmTaskGraph): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        val tasks = graph.tasks.filter { it.canonicalFiles().isNotEmpty() }
        for (first in tasks.indices) {
            for (second in first + 1 until tasks.size) {
                val a = tasks[first]
                val b = tasks[second]
                if (a.canonicalFiles().any { it in b.canonicalFiles() }) {
                    result += a.id to b.id
                }
            }
        }
        return result
    }

    /**
     * Short, user-visible descriptions of what the team did not finish.
     *
     * A run that produced real work is reported as finished with its gaps named, instead of being
     * thrown away because one worker failed.
     */
    fun gaps(outcomes: List<SwarmTaskOutcome>, titles: Map<String, String>): List<String> =
        outcomes.filter { !it.succeeded }.map { outcome ->
            val name = titles[outcome.taskId]?.takeIf { it.isNotBlank() } ?: "task ${outcome.taskId}"
            val reason = when (outcome.status) {
                SwarmTaskStatus.BLOCKED -> outcome.error ?: "a dependency did not finish"
                SwarmTaskStatus.CANCELLED -> "cancelled"
                SwarmTaskStatus.FAILED -> outcome.error ?: "failed"
                SwarmTaskStatus.SUCCESS -> ""
            }
            "$name — $reason"
        }

    /**
     * Appends the unfinished work to the lead's answer.
     *
     * The merge model is asked to mention gaps, but it is a model: it sometimes writes a confident
     * summary while a task is missing. The list is appended deterministically so a partial run can
     * never look like a complete one.
     */
    fun withGaps(summary: String, gaps: List<String>): String {
        if (gaps.isEmpty()) return summary
        return buildString {
            append(summary.trim())
            append("\n\n")
            append("Unfinished work (not completed by the team):")
            gaps.forEach { gap ->
                append('\n')
                append("- ")
                append(gap)
            }
        }
    }

    /** Normalised file path used for overlap detection, tolerant of how a model writes paths. */
    fun canonicalPath(path: String): String = path
        .trim()
        .trim('`', '"', '\'')
        .removePrefix("./")
        .replace('\\', '/')
        .trimEnd('/')
        .lowercase()
}

/** Canonical file scope of a task, with blanks dropped and duplicates removed. */
private fun SwarmTask.canonicalFiles(): Set<String> =
    owns.map { SwarmTeamPlan.canonicalPath(it) }
        .filter { it.isNotBlank() }
        .toSet()
