package com.orqen.harness.swarm

/**
 * Builds a task graph without calling the lead model.
 *
 * Two real cases use this:
 *  - [SwarmTaskAssignment.USER_DEFINED]: the user already wrote each worker's brief, so asking a
 *    model to invent a plan would only add latency and contradict the briefs.
 *  - A transport failure while the lead plans. A team that cannot reach its lead should still do
 *    useful parallel work, but the fallback is always announced through
 *    [SwarmAgentExecutor.planNotice] so nobody mistakes it for the lead's plan.
 *
 * Nothing here fabricates task state: it only decides what each worker is asked to do.
 */
object SwarmLocalPlanner {

    /** Fixed work angles, in the order parallel workers receive them. */
    private val ANGLES = listOf(
        "Analyse the request and list the exact files, APIs and changes it involves",
        "Draft the implementation: concrete steps plus the code that changes",
        "Find the risks and edge cases, and say how to verify the result really works",
        "Check the plan against the project's existing architecture, naming and conventions",
        "Prepare the verification plan: the commands to run and the outcome to expect",
    )

    /**
     * One task per worker, taken from the briefs the user wrote.
     *
     * Falls back to [byAngle] when no worker actually has a brief, because a graph of empty tasks
     * would fail the run for no useful reason.
     */
    fun fromBriefs(request: String, config: SwarmConfig): SwarmTaskGraph {
        val briefed = config.workers.filter { it.brief.isNotBlank() }
        if (briefed.isEmpty()) {
            return byAngle(request, config, "no worker brief was set")
        }
        return SwarmTaskGraph(
            tasks = briefed.map { member ->
                SwarmTask(
                    title = member.brief.lineSequence().firstOrNull()?.trim().orEmpty()
                        .ifBlank { "Contribute to the request" }
                        .take(120),
                    detail = buildString {
                        appendLine(member.brief.trim())
                        appendLine()
                        appendLine("<user_request>")
                        appendLine(request)
                        appendLine("</user_request>")
                    }.trim(),
                    assignedMemberId = member.id,
                )
            },
        )
    }

    /**
     * Fans the request out across the workers by angle.
     *
     * Every task is independent, so the scheduler runs the whole team concurrently in one wave.
     */
    fun byAngle(request: String, config: SwarmConfig, reason: String): SwarmTaskGraph {
        val workers = config.workers.ifEmpty { listOfNotNull(config.lead) }
        return SwarmTaskGraph(
            tasks = workers.mapIndexed { index, member ->
                val angle = ANGLES[index % ANGLES.size]
                SwarmTask(
                    title = angle.take(120),
                    detail = buildString {
                        appendLine("What ${member.name} must do: $angle")
                        appendLine()
                        appendLine("<user_request>")
                        appendLine(request)
                        appendLine("</user_request>")
                        appendLine()
                        appendLine("A local fallback planner produced this task because $reason.")
                        if (member.brief.isNotBlank()) {
                            appendLine("Your standing brief: ${member.brief}")
                        }
                    }.trim(),
                    assignedMemberId = member.id,
                )
            },
        )
    }
}
