package com.orqen.harness.aipass

import java.io.File

/**
 * Secret & destructive-command filter inspired by AI-Bridge Coordinator's `scan_secrets.py`.
 * Redacts API keys, tokens, credentials, and flags unsafe destructive commands before
 * any context leaves the device or enters a work order.
 */
object AiPassSecretFilter {
    private val secretPatterns = listOf(
        Regex("""(sk-[A-Za-z0-9_\-]{16,})"""),
        Regex("""(gh[pousr]_[A-Za-z0-9]{20,})"""),
        Regex("""(AIza[0-9A-Za-z\-_]{20,})"""),
        Regex("""(ant-[A-Za-z0-9_\-]{16,})"""),
        Regex("""(?i)(Bearer\s+[A-Za-z0-9\-._~+/]+=*)"""),
        Regex("""(?i)((?:api[_-]?key|secret|password|passwd|token)\s*[:=]\s*["']?[A-Za-z0-9\-._~+/=]{8,}["']?)"""),
    )

    private val dangerousCommandPatterns = listOf(
        Regex("""\brm\s+-[a-zA-Z]*r[a-zA-Z]*f[a-zA-Z]*\s+/(\s|$)"""),
        Regex("""(?i)\bdrop\s+(?:table|database)\b"""),
        Regex("""\bmkfs\.|dd\s+if=/dev/"""),
    )

    fun sanitize(text: String): String {
        var result = text
        for (pattern in secretPatterns) {
            result = pattern.replace(result, "[REDACTED_SECRET]")
        }
        return result
    }

    fun containsDangerousCommand(text: String): Boolean =
        dangerousCommandPatterns.any { it.containsMatchIn(text) }
}

/**
 * Builds isolated Planner context for AiPASS.
 *
 * Includes user requirements, high-level project structure, explicitly requested/relevant
 * sanitized excerpts, and verification evidence — NEVER dumping the entire repository automatically.
 */
object PlannerContextManager {
    private const val MAX_FILE_EXCERPT_CHARS = 3_000
    private const val MAX_TREE_ENTRIES = 60
    private const val MAX_CONVERSATION_CHARS = 4_000

    fun buildInitialPlanningPrompt(
        userRequest: String,
        projectRoot: File?,
        contextPolicy: AiPassContextPolicy,
        requestedFiles: List<String> = emptyList(),
        priorDecisions: List<String> = emptyList(),
        conversationContext: String = "",
    ): String = buildString {
        appendLine("You are AiPASS, the Primary Brain (Architect & Planner) inside Orqen.")
        appendLine("You own architecture, planning, task decomposition, review, and the final user answer.")
        appendLine("An Executor AI will perform file edits, commands, builds, and tests according to your StructuredWorkOrder.")
        appendLine()
        appendLine("Respond ONLY with a single JSON object matching this schema:")
        appendLine("""{"action":"DISPATCH_WORK_ORDER|COMPLETE|REQUEST_CONTEXT|REQUEST_USER_INPUT","planVersion":1,"summary":"short status","workOrder":{"taskId":"t1","objective":"...","implementationInstructions":"...","relevantFiles":["..."],"allowedOperations":["read","edit","create","test"],"constraints":["..."],"acceptanceCriteria":["..."]},"finalResponse":"...","userQuestion":"...","requestedFiles":["..."]}""")
        appendLine()
        appendLine("## User Requirement")
        appendLine(AiPassSecretFilter.sanitize(userRequest))

        if (conversationContext.isNotBlank()) {
            appendLine()
            appendLine("## Recent Conversation Context")
            appendLine(AiPassSecretFilter.sanitize(conversationContext.take(MAX_CONVERSATION_CHARS)))
        }

        if (projectRoot != null && projectRoot.isDirectory) {
            val tree = shallowProjectOutline(projectRoot)
            if (tree.isNotEmpty()) {
                appendLine()
                appendLine("## Project Structure (Shallow Overview)")
                tree.forEach { appendLine("- $it") }
            }
            if (contextPolicy != AiPassContextPolicy.SUMMARY_ONLY && requestedFiles.isNotEmpty()) {
                appendLine()
                appendLine("## Requested Relevant Files (Sanitized)")
                requestedFiles.take(5).forEach { rel ->
                    val file = File(projectRoot, rel)
                    if (file.isFile && file.canonicalPath.startsWith(projectRoot.canonicalPath)) {
                        val content = runCatching { file.readText().take(MAX_FILE_EXCERPT_CHARS) }.getOrDefault("")
                        appendLine("### $rel")
                        appendLine(AiPassSecretFilter.sanitize(content))
                    }
                }
            }
        }

        if (priorDecisions.isNotEmpty()) {
            appendLine()
            appendLine("## Planning History")
            priorDecisions.takeLast(6).forEach { appendLine("- $it") }
        }
    }

    fun buildReviewPrompt(
        userRequest: String,
        workOrder: StructuredWorkOrder,
        evidence: ExecutionEvidence,
        iteration: Int,
        maxIterations: Int,
        conversationContext: String = "",
    ): String = buildString {
        appendLine("You are AiPASS reviewing execution evidence from the Executor (iteration $iteration/$maxIterations).")
        appendLine("Do NOT trust the executor's summary alone — verify concrete modified files, git diff, command exit codes, and build/test results.")
        appendLine("Respond ONLY with JSON (`action`: `COMPLETE`, `DISPATCH_WORK_ORDER` to replan/fix, `REQUEST_CONTEXT`, or `REQUEST_USER_INPUT`).")
        appendLine()
        appendLine("## Original User Requirement")
        appendLine(AiPassSecretFilter.sanitize(userRequest))
        if (conversationContext.isNotBlank()) {
            appendLine()
            appendLine("## Recent Conversation Context")
            appendLine(AiPassSecretFilter.sanitize(conversationContext.take(MAX_CONVERSATION_CHARS)))
        }
        appendLine()
        appendLine("## Dispatched Work Order (${workOrder.taskId})")
        appendLine("Objective: ${workOrder.objective}")
        if (workOrder.acceptanceCriteria.isNotEmpty()) {
            appendLine("Acceptance Criteria: ${workOrder.acceptanceCriteria.joinToString("; ")}")
        }
        appendLine()
        appendLine("## Execution Evidence")
        appendLine("Status: ${evidence.status}")
        appendLine("Has Verifiable Evidence: ${evidence.hasVerifiableEvidence}")
        if (evidence.modifiedFiles.isNotEmpty()) {
            appendLine("Modified Files: ${evidence.modifiedFiles.joinToString(", ")}")
        }
        if (evidence.gitDiffExcerpt.isNotBlank()) {
            appendLine("Git Diff Excerpt:\n${AiPassSecretFilter.sanitize(evidence.gitDiffExcerpt.take(3_000))}")
        }
        if (evidence.commandResults.isNotEmpty()) {
            appendLine("Command Results:")
            evidence.commandResults.take(8).forEach { cmd ->
                appendLine("- `${cmd.command}` (exit=${cmd.exitCode}): ${AiPassSecretFilter.sanitize(cmd.outputExcerpt.take(400))}")
            }
        }
        evidence.buildResult?.let { appendLine("Build Result: ${AiPassSecretFilter.sanitize(it.take(800))}") }
        evidence.testResult?.let { appendLine("Test Result: ${AiPassSecretFilter.sanitize(it.take(800))}") }
        evidence.errorDetails?.let { appendLine("Errors: ${AiPassSecretFilter.sanitize(it.take(1_200))}") }
        if (evidence.blockers.isNotEmpty()) {
            appendLine("Blockers: ${evidence.blockers.joinToString("; ")}")
        }
        if (evidence.executorSummary.isNotBlank()) {
            appendLine("Executor Summary (unverified): ${AiPassSecretFilter.sanitize(evidence.executorSummary.take(1_000))}")
        }
    }

    private fun shallowProjectOutline(root: File): List<String> {
        val skipped = setOf(".git", ".gradle", "build", "node_modules", ".idea", ".orqen", "apk")
        val entries = mutableListOf<String>()
        root.walkTopDown()
            .maxDepth(3)
            .onEnter { it == root || it.name !in skipped }
            .forEach { file ->
                if (file != root && entries.size < MAX_TREE_ENTRIES) {
                    val rel = file.relativeTo(root).invariantSeparatorsPath
                    entries += if (file.isDirectory) "$rel/" else rel
                }
            }
        return entries
    }
}

/**
 * Builds isolated Executor context containing ONLY the active work order, relevant files,
 * constraints, and acceptance criteria — without leaking full planner history.
 */
object ExecutorContextManager {
    fun buildExecutorPrompt(workOrder: StructuredWorkOrder): String = buildString {
        appendLine("<orqen_executor_work_order>")
        appendLine("You are the Executor for task ${workOrder.taskId} (Plan v${workOrder.planVersion}).")
        appendLine("Execute ONLY the instructions below. Do NOT re-plan the overall project architecture.")
        appendLine("If you hit a blocker outside this work order, stop and clearly report `BLOCKER: <reason>`.")
        appendLine()
        appendLine("Objective: ${workOrder.objective}")
        appendLine()
        appendLine("Implementation Instructions:")
        appendLine(workOrder.implementationInstructions)
        if (workOrder.relevantFiles.isNotEmpty()) {
            appendLine()
            appendLine("Relevant Files:")
            workOrder.relevantFiles.forEach { appendLine("- $it") }
        }
        if (workOrder.allowedOperations.isNotEmpty()) {
            appendLine()
            appendLine("Allowed Operations: ${workOrder.allowedOperations.joinToString(", ")}")
        }
        if (workOrder.constraints.isNotEmpty()) {
            appendLine()
            appendLine("Constraints:")
            workOrder.constraints.forEach { appendLine("- $it") }
        }
        if (workOrder.acceptanceCriteria.isNotEmpty()) {
            appendLine()
            appendLine("Acceptance Criteria:")
            workOrder.acceptanceCriteria.forEach { appendLine("- $it") }
        }
        appendLine("</orqen_executor_work_order>")
    }
}
