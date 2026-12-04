package com.enjirad.orqen.cloud

/**
 * Extracts actionable diagnostics from raw GitHub Actions logs.
 *
 * The parser is deliberately dependency-free and deterministic so it can be unit
 * tested and reused for both Actions logs and local Gradle output.
 */
object BuildLogParser {
    private const val MAX_DIAGNOSTICS = 40
    private const val MAX_MESSAGE = 500

    private val kotlinError = Regex(
        """(?m)^\s*e:\s*(?:file://)?([^\s:]+\.(?:kt|kts|java)):(\d+):(\d+)?\s*(.+)$""",
    )
    private val fileError = Regex(
        """(?m)^\s*(?:ERROR|error)?:?\s*([^\s:]+\.(?:kt|kts|java|xml|gradle)):(\d+)(?::(\d+))?[:\s]+(?:error:\s*)?(.+)$""",
    )
    private val manifestError = Regex(
        """(?m)^\s*(.+?\.xml):(\d+)(?::(\d+))?:\s*(?:error:\s*)?(.+)$""",
    )
    private val whatWentWrong = Regex(
        """(?ms)\* What went wrong:\s*\n(.+?)(?:\n\* Try:|\n\* Exception is:|\z)""",
    )
    private val failedTask = Regex("""(?m)^> Task (\S+) FAILED$""")
    private val gradleFailure = Regex("""(?m)^FAILURE: Build failed with an exception\.?\s*$""")

    private val resourceMarkers = listOf(
        "Android resource linking failed",
        "AAPT2",
        "aapt2",
        "Manifest merger failed",
        "Execution failed for task",
    )

    /**
     * Returns deduplicated, most relevant diagnostics. Source errors win over
     * generic Gradle summaries so the repair agent receives precise locations.
     */
    fun extract(log: String): List<BuildDiagnostic> {
        if (log.isBlank()) return emptyList()
        val results = LinkedHashMap<String, BuildDiagnostic>()
        fun add(diagnostic: BuildDiagnostic) {
            if (results.size >= MAX_DIAGNOSTICS) return
            results.putIfAbsent(diagnostic.signature, diagnostic)
        }

        kotlinError.findAll(log).forEach { match ->
            add(
                BuildDiagnostic(
                    message = match.groupValues[4].trim().take(MAX_MESSAGE),
                    file = normalizeFile(match.groupValues[1]),
                    line = match.groupValues[2].toIntOrNull(),
                    column = match.groupValues[3].toIntOrNull(),
                ),
            )
        }
        fileError.findAll(log).forEach { match ->
            add(
                BuildDiagnostic(
                    message = match.groupValues[4].trim().take(MAX_MESSAGE),
                    file = normalizeFile(match.groupValues[1]),
                    line = match.groupValues[2].toIntOrNull(),
                    column = match.groupValues[3].toIntOrNull(),
                ),
            )
        }
        manifestError.findAll(log).forEach { match ->
            val message = match.groupValues[4].trim()
            if ("error" in message.lowercase() || "failed" in message.lowercase() ||
                "not found" in message.lowercase()
            ) {
                add(
                    BuildDiagnostic(
                        message = message.take(MAX_MESSAGE),
                        file = normalizeFile(match.groupValues[1]),
                        line = match.groupValues[2].toIntOrNull(),
                        column = match.groupValues[3].toIntOrNull(),
                    ),
                )
            }
        }

        if (results.isEmpty()) {
            whatWentWrong.findAll(log).forEach { match ->
                val block = match.groupValues[1].trim()
                if (block.isNotBlank()) {
                    add(BuildDiagnostic(message = block.lines().joinToString(" ") { it.trim() }.take(MAX_MESSAGE)))
                }
            }
        }
        if (results.isEmpty()) {
            val failingTasks = failedTask.findAll(log).map { it.groupValues[1] }.distinct().toList()
            if (failingTasks.isNotEmpty()) {
                add(BuildDiagnostic(message = "Gradle tasks failed: ${failingTasks.joinToString(", ")}"))
            }
        }
        if (results.isEmpty() && gradleFailure.containsMatchIn(log)) {
            add(BuildDiagnostic(message = "Gradle reported a build failure without a source location."))
        }
        return results.values.toList()
    }

    /**
     * Decides whether a failure is something the project AI can actually repair.
     * Infrastructure problems (auth, quota, missing secrets, GitHub outage) are
     * reported to the user instead of triggering a repair loop.
     */
    fun unrecoverableReason(log: String, httpStatus: Int? = null): UnrecoverableBuildReason? {
        val text = log.lowercase()
        if (httpStatus != null) {
            when (httpStatus) {
                401 -> return UnrecoverableBuildReason.GITHUB_AUTHENTICATION
                403 -> return UnrecoverableBuildReason.MISSING_PERMISSIONS
                404 -> return UnrecoverableBuildReason.MISSING_PERMISSIONS
                429 -> return UnrecoverableBuildReason.EXHAUSTED_QUOTA
                502, 503, 504 -> return UnrecoverableBuildReason.GITHUB_SERVICE_UNAVAILABLE
            }
        }
        val checks = listOf(
            UnrecoverableBuildReason.GITHUB_AUTHENTICATION to listOf(
                "bad credentials", "authentication failed", "gh auth login", "invalid token",
                "token expired", "could not read username",
            ),
            UnrecoverableBuildReason.MISSING_PERMISSIONS to listOf(
                "resource not accessible by integration", "permission denied (publickey)",
                "remote: permission to", "workflow scope", "insufficient permission",
                "must have admin rights", "403 forbidden",
            ),
            UnrecoverableBuildReason.EXHAUSTED_QUOTA to listOf(
                "api rate limit exceeded", "secondary rate limit", "quota exceeded",
                "no space left on device", "runner has received a shutdown signal",
                "the job was not acquired by runner",
            ),
            UnrecoverableBuildReason.MISSING_SECRETS to listOf(
                "secret ", "keystore", "storepass", "signingconfig", "missing signing",
                "could not resolve all files for configuration", "credentials required",
            ),
            UnrecoverableBuildReason.GITHUB_SERVICE_UNAVAILABLE to listOf(
                "service unavailable", "bad gateway", "gateway timeout",
                "github actions is experiencing", "temporarily unavailable",
            ),
            UnrecoverableBuildReason.NETWORK_UNAVAILABLE to listOf(
                "could not resolve host", "network is unreachable", "connection reset",
                "connection timed out", "unknown host",
            ),
        )
        checks.forEach { (reason, needles) ->
            if (needles.any { needle -> needle in text }) return reason
        }
        return null
    }

    /** True when a diagnostic points at project source that an agent can edit. */
    fun isActionable(diagnostic: BuildDiagnostic): Boolean {
        val file = diagnostic.file ?: return false
        val lower = file.lowercase()
        return lower.endsWith(".kt") || lower.endsWith(".kts") || lower.endsWith(".java") ||
            lower.endsWith(".xml") || lower.endsWith(".gradle")
    }

    fun actionable(diagnostics: List<BuildDiagnostic>): List<BuildDiagnostic> =
        diagnostics.filter(::isActionable)

    /** Stable identity of a failed run, used to stop repeated identical repairs. */
    fun failureSignature(diagnostics: List<BuildDiagnostic>, log: String): String {
        val base = diagnostics.take(8).joinToString("\n") { it.signature }
        if (base.isNotBlank()) return base
        // Fall back to the first meaningful failure lines of the log.
        val lines = log.lineSequence()
            .map(String::trim)
            .filter { line -> line.isNotEmpty() && !line.startsWith("##[") }
            .filter { line ->
                "error" in line.lowercase() || "failed" in line.lowercase() ||
                    "exception" in line.lowercase()
            }
            .take(8)
            .joinToString("\n")
        return lines.ifBlank { "unknown-failure" }
    }

    /**
     * Builds the repair prompt handed to the project's development agent. Only
     * the relevant excerpt and located diagnostics are included, never the whole
     * (possibly megabytes-long) log.
     */
    fun repairPrompt(
        projectName: String,
        branch: String,
        commitSha: String,
        diagnostics: List<BuildDiagnostic>,
        logExcerpt: String,
        attempt: Int,
    ): String = buildString {
        appendLine("The GitHub Actions build for \"$projectName\" failed on branch `$branch` at commit `$commitSha`.")
        appendLine("This is automated repair attempt $attempt. Diagnose the real cause and fix the project source.")
        appendLine()
        if (diagnostics.isNotEmpty()) {
            appendLine("Detected diagnostics:")
            diagnostics.take(12).forEach { diagnostic ->
                val location = buildString {
                    append(diagnostic.file ?: "<unknown file>")
                    diagnostic.line?.let { append(":").append(it) }
                    diagnostic.column?.let { append(":").append(it) }
                }
                appendLine("- $location: ${diagnostic.message}")
            }
            appendLine()
        }
        appendLine("Relevant log excerpt:")
        appendLine("```")
        appendLine(logExcerpt.take(8_000))
        appendLine("```")
        appendLine()
        appendLine(
            "Rules: edit only the files needed to fix this failure. Do not delete project data, " +
                "do not change CI configuration to skip checks, and do not touch unrelated files. " +
                "When the fix is complete, stop.",
        )
    }

    /** Picks the most useful slice of a large Actions log. */
    fun excerpt(log: String, maxChars: Int = 8_000): String {
        if (log.length <= maxChars) return log
        val lines = log.lines()
        val important = lines.filter { line ->
            val lower = line.lowercase()
            "error" in lower || "failed" in lower || "exception" in lower ||
                "what went wrong" in lower || line.trimStart().startsWith("e: ") ||
                ".kt:" in line || ".java:" in line
        }
        val selected = if (important.isNotEmpty()) important.takeLast(120) else lines.takeLast(120)
        return selected.joinToString("\n").takeLast(maxChars)
    }

    private fun normalizeFile(raw: String): String {
        val value = raw.removePrefix("file://").trim()
        return when {
            value.startsWith("/github/workspace/") -> value.removePrefix("/github/workspace/")
            value.startsWith("/home/runner/work/") -> value.removePrefix("/home/runner/work/")
                .split('/')
                .drop(2)
                .joinToString("/")
            else -> value
        }
    }
}
