package com.orqen.harness.intelligence

/**
 * Marker prefixed to every line the engine adds. Processors resolve this
 * unqualified, so it lives at file scope as well as on [Out].
 */
private const val MARKER = "[orqen]"

/**
 * Command-aware output processors.
 *
 * Each processor understands one family of tool output and rewrites it into a
 * denser form that keeps the facts a model needs: paths, line numbers, error
 * messages, stack traces and test failures. None of them ever invents text, and
 * every one is allowed to return `null`, which means "keep the original".
 *
 * All output is deterministic for a given input: no timestamps, no counters that
 * drift between calls. That matters because a stable rewrite keeps the prompt
 * prefix stable, so provider prompt caching keeps working.
 */
internal interface OutputProcessor {
    val id: String

    fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String?
}

internal object OutputProcessors {

    fun forKind(kind: CommandKind): OutputProcessor? = when (kind) {
        CommandKind.GIT_STATUS -> GitStatusProcessor
        CommandKind.GIT_DIFF -> GitDiffProcessor
        CommandKind.GIT_LOG -> GitLogProcessor
        CommandKind.GIT_SHOW -> GitShowProcessor
        CommandKind.SEARCH -> SearchProcessor
        CommandKind.FIND -> FindProcessor
        CommandKind.LIST -> ListProcessor
        CommandKind.READ -> ReadProcessor
        CommandKind.BUILD_GRADLE -> GradleProcessor
        CommandKind.BUILD_KOTLIN -> KotlinCompilerProcessor
        CommandKind.BUILD_NODE -> NodeProcessor
        CommandKind.PYTHON -> PythonProcessor
        CommandKind.TEST -> TestProcessor
        CommandKind.SHELL -> ShellProcessor
        CommandKind.UNKNOWN -> null
    }
}

// ---------------------------------------------------------------------------
// shared helpers
// ---------------------------------------------------------------------------

internal object Out {
    const val MARKER = "[orqen]"

    fun lines(output: String): List<String> = output.split('\n')

    fun isBlank(line: String): Boolean = line.isBlank()

    /** Header that tells the model the text was condensed and how. Kept short on purpose: it is repeated on every tool result. */
    fun header(id: String, level: OutputLevel, originalLines: Int, keptLines: Int): String {
        return "$MARKER $id/${level.storageId} · $originalLines→$keptLines lines"
    }

    fun join(header: String, body: List<String>): String = buildString {
        append(header)
        append('\n')
        append(body.joinToString("\n"))
    }

    /** Caps a list, keeping both ends so a failure at the tail is never lost. */
    fun cap(lines: List<String>, max: Int): List<String> {
        if (lines.size <= max) return lines
        val head = max / 2
        val tail = max - head
        val omitted = lines.size - max
        return buildList {
            addAll(lines.subList(0, head))
            add("$MARKER … $omitted lines omitted")
            addAll(lines.subList(lines.size - tail, lines.size))
        }
    }

    fun dedupePreservingOrder(lines: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        lines.forEach { seen.add(it) }
        return seen.toList()
    }
}

// ---------------------------------------------------------------------------
// git
// ---------------------------------------------------------------------------

internal object GitStatusProcessor : OutputProcessor {
    override val id = "git-status"

    // Porcelain v1 is always "XY path" with the status starting at column 0, so the
    // regex deliberately does not allow leading indentation. Indented hint lines such
    // as `  (use "git add <file>..." ...)` must never be mistaken for entries.
    private val porcelain = Regex("""^([ MARCUD?!]{2})\s(.+)$""")
    private val longEntry = Regex("""^\s*(modified|new file|deleted|renamed|typechange|copied):\s+(.+)$""")
    private val longSection = Regex("""^(Changes to be committed|Changes not staged for commit|Untracked files|Unmerged paths):\s*$""")

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        var branch: String? = null
        var clean = false
        val entries = LinkedHashMap<String, String>() // path -> short status
        var section = "unstaged"

        for (raw in Out.lines(output)) {
            val line = raw.trimEnd()
            when {
                line.startsWith("On branch ") -> branch = line.removePrefix("On branch ").trim()
                line.startsWith("## ") -> {
                    val rest = line.removePrefix("## ").trim()
                    branch = rest.substringBefore("...").substringBefore(' ').ifBlank { branch }
                }
                longSection.matches(line) -> section = when {
                    line.startsWith("Changes to be committed") -> "staged"
                    line.startsWith("Untracked") -> "untracked"
                    else -> "unstaged"
                }
                line.startsWith("nothing to commit") || line.contains("working tree clean") -> clean = true
                line.isBlank() || line.trimStart().startsWith("(") || line.startsWith("no changes added") -> Unit
                else -> {
                    val long = longEntry.find(line)
                    if (long != null) {
                        val code = statusCode(long.groupValues[1])
                        entries.putIfAbsent(long.groupValues[2].trim(), code)
                    } else {
                        val match = porcelain.matchEntire(line)
                        if (match != null && match.groupValues[2].isNotBlank()) {
                            entries.putIfAbsent(match.groupValues[2].trim(), normalizeCode(match.groupValues[1]))
                        } else if (section == "untracked" && line.isNotBlank()) {
                            entries.putIfAbsent(line.trim(), "??")
                        }
                    }
                }
            }
        }

        if (entries.isEmpty() && !clean) return null
        val branchLabel = branch ?: "(detached)"

        if (clean || entries.isEmpty()) {
            return "$MARKER $id · branch $branchLabel · working tree clean"
        }

        val untracked = entries.filterValues { it == "??" }
        val tracked = entries.filterValues { it != "??" }

        val body = if (level == OutputLevel.COMPACT) {
            val flat = entries.entries.map { "${it.value}  ${it.key}" }
            listOf("branch $branchLabel · ${tracked.size} changed · ${untracked.size} untracked") +
                Out.cap(flat, MAX_FILES)
        } else {
            buildList {
                add("branch $branchLabel · ${tracked.size} changed · ${untracked.size} untracked")
                if (tracked.isNotEmpty()) {
                    add("changed (${tracked.size}):")
                    tracked.forEach { (path, code) -> add("  $code $path") }
                }
                if (untracked.isNotEmpty()) {
                    add("untracked (${untracked.size}):")
                    untracked.keys.forEach { add("  $it") }
                }
            }
        }
        return Out.join(Out.header(id, level, output.count { it == '\n' } + 1, body.size + 1), body)
    }

    private fun statusCode(word: String): String = when (word) {
        "modified" -> "M"
        "new file" -> "A"
        "deleted" -> "D"
        "renamed" -> "R"
        "copied" -> "C"
        "typechange" -> "T"
        else -> "M"
    }

    private fun normalizeCode(code: String): String {
        val trimmed = code.trim().replace(" ", "")
        return when {
            trimmed.isEmpty() -> "M"
            trimmed == "??" -> "??"
            else -> trimmed
        }
    }

    private const val MAX_FILES = 400
}

internal object GitDiffProcessor : OutputProcessor {
    override val id = "git-diff"

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val kept = ArrayList<String>()
        var added = 0
        var removed = 0
        var files = 0
        for (line in Out.lines(output)) {
            when {
                line.startsWith("diff --git ") -> {
                    files++
                    val path = pathFromDiffHeader(line) ?: line.removePrefix("diff --git ")
                    kept += "FILE $path"
                }
                line.startsWith("index ") -> Unit
                line.startsWith("--- ") || line.startsWith("+++ ") -> Unit
                line.startsWith("new file mode") -> if (level != OutputLevel.COMPACT) kept += "[new file]"
                line.startsWith("deleted file mode") -> if (level != OutputLevel.COMPACT) kept += "[deleted file]"
                line.startsWith("old mode ") || line.startsWith("new mode ") -> if (level != OutputLevel.COMPACT) kept += line
                line.startsWith("similarity index") || line.startsWith("rename from ") || line.startsWith("rename to ") ->
                    if (level != OutputLevel.COMPACT) kept += line
                line.startsWith("@@") -> kept += line
                line.startsWith("+") -> { added++; kept += line }
                line.startsWith("-") -> { removed++; kept += line }
                line.startsWith("\\ No newline") -> kept += line
                level == OutputLevel.BALANCED && line.isNotBlank() -> kept += line
                // COMPACT drops unchanged context lines but never a code change.
            }
        }
        if (files == 0 && added == 0 && removed == 0) return null
        val summary = "$files files · +$added −$removed"
        val body = listOf(summary) + Out.cap(kept, MAX_LINES)
        val originalLines = output.count { it == '\n' } + 1
        return Out.join(Out.header(id, level, originalLines, body.size + 1), body)
    }

    private fun pathFromDiffHeader(line: String): String? {
        val rest = line.removePrefix("diff --git ").trim()
        val parts = rest.split(' ')
        if (parts.size < 2) return null
        val target = parts.last()
        return target.removePrefix("b/")
    }

    private const val MAX_LINES = 700
}

internal object GitLogProcessor : OutputProcessor {
    override val id = "git-log"

    private val oneline = Regex("""^[0-9a-f]{7,40}\s+\S.*$""")

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val raw = Out.lines(output).filter { it.isNotBlank() }
        if (raw.isEmpty()) return null

        val alreadyShort = raw.count { oneline.matches(it) } >= raw.size / 2
        val body = if (alreadyShort) {
            if (raw.size <= MAX_COMMITS) raw else Out.cap(raw, MAX_COMMITS)
        } else {
            val commits = buildList {
                var sha: String? = null
                var subject: String? = null
                var author: String? = null
                var date: String? = null
                fun flush() {
                    val s = sha ?: return
                    val short = s.take(8)
                    if (level == OutputLevel.COMPACT) {
                        add("$short ${subject.orEmpty()}".trim())
                    } else {
                        val meta = listOfNotNull(author?.let { "by $it" }, date).joinToString(" ")
                        add("$short ${subject.orEmpty()}${if (meta.isBlank()) "" else "  ($meta)"}".trim())
                    }
                    sha = null; subject = null; author = null; date = null
                }
                for (line in Out.lines(output)) {
                    when {
                        line.startsWith("commit ") -> { flush(); sha = line.removePrefix("commit ").trim().takeWhile { it.isLetterOrDigit() } }
                        line.startsWith("Author:") -> author = line.removePrefix("Author:").trim().substringBefore('<').trim()
                        line.startsWith("Date:") -> date = line.removePrefix("Date:").trim()
                        line.startsWith("    ") && subject == null && line.isNotBlank() -> subject = line.trim()
                        line.startsWith("    ") && subject != null && level != OutputLevel.COMPACT -> Unit
                    }
                }
                flush()
            }
            if (commits.size > MAX_COMMITS) Out.cap(commits, MAX_COMMITS) else commits
        }
        if (body.isEmpty()) return null
        val originalLines = output.count { it == '\n' } + 1
        return Out.join(Out.header(id, level, originalLines, body.size + 1), body)
    }

    private const val MAX_COMMITS = 40
}

internal object GitShowProcessor : OutputProcessor {
    override val id = "git-show"

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val lines = Out.lines(output)
        val header = ArrayList<String>()
        var diffStart = lines.size
        for ((index, line) in lines.withIndex()) {
            if (line.startsWith("diff --git ")) { diffStart = index; break }
            when {
                line.startsWith("commit ") -> header += "commit " + line.removePrefix("commit ").trim().take(8)
                line.startsWith("Author:") || line.startsWith("Date:") -> header += line.trim()
                line.startsWith("    ") && line.isNotBlank() -> header += line.trim()
            }
        }
        val diff = if (diffStart < lines.size) lines.subList(diffStart, lines.size).joinToString("\n") else ""
        val diffBody = if (diff.isNotBlank()) GitDiffProcessor.process(diff, level, role, command) else null
        if (diffBody == null && header.isEmpty()) return null
        val body = buildList {
            addAll(Out.cap(header, 20))
            if (diffBody != null) {
                addAll(diffBody.split('\n').filter { it.isNotBlank() })
            }
        }
        val originalLines = lines.size
        return Out.join(Out.header(id, level, originalLines, body.size + 1), body)
    }
}

// ---------------------------------------------------------------------------
// search / find / list / read
// ---------------------------------------------------------------------------

internal object SearchProcessor : OutputProcessor {
    override val id = "search"

    private val matchLine = Regex("""^(.+?):(\d+):(.*)$""")

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val lines = Out.lines(output).filter { it.isNotBlank() }
        if (lines.isEmpty()) return null
        if (lines.size <= 1 && lines.first().contains("no matches", ignoreCase = true)) {
            return "$MARKER $id · no matches"
        }

        val grouped = LinkedHashMap<String, MutableList<String>>()
        val unparsed = ArrayList<String>()
        for (line in lines) {
            val match = matchLine.find(line)
            if (match == null) {
                unparsed += line
                continue
            }
            val path = match.groupValues[1]
            val number = match.groupValues[2]
            val content = match.groupValues[3].trim()
            grouped.getOrPut(path) { ArrayList() } += "$number: $content"
        }
        if (grouped.isEmpty()) return null

        val perFile = if (level == OutputLevel.COMPACT) 4 else 12
        val totalMatches = grouped.values.sumOf { it.size }
        val body = ArrayList<String>()
        body += "${totalMatches} matches in ${grouped.size} files"
        for ((path, hits) in grouped) {
            body += "$path (${hits.size})"
            hits.take(perFile).forEach { body += "  $it" }
            if (hits.size > perFile) body += "  $MARKER … ${hits.size - perFile} more matches"
        }
        if (level == OutputLevel.BALANCED && unparsed.isNotEmpty()) {
            body += "other output (${unparsed.size} lines)"
            body.addAll(Out.cap(unparsed, 40).map { "  $it" })
        }
        val trimmed = Out.cap(body, MAX_LINES)
        return Out.join(Out.header(id, level, lines.size, trimmed.size + 1), trimmed)
    }

    private const val MAX_LINES = 220
}

internal object FindProcessor : OutputProcessor {
    override val id = "find"

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val paths = Out.lines(output).map(String::trim).filter { it.isNotEmpty() && !it.startsWith("$MARKER") }
        if (paths.isEmpty()) return null
        val unique = Out.dedupePreservingOrder(paths)
        val body = if (level == OutputLevel.COMPACT) {
            val byDir = LinkedHashMap<String, Int>()
            unique.forEach { path ->
                val dir = path.substringBeforeLast('/', missingDelimiterValue = ".")
                byDir[dir] = (byDir[dir] ?: 0) + 1
            }
            listOf("${unique.size} paths in ${byDir.size} directories") +
                byDir.entries.sortedByDescending { it.value }.take(60).map { (dir, count) -> "$dir ($count)" } +
                if (byDir.size > 60) listOf("$MARKER … ${byDir.size - 60} more directories") else emptyList()
        } else {
            listOf("${unique.size} paths") + Out.cap(unique, 200)
        }
        return Out.join(Out.header(id, level, paths.size, body.size + 1), body)
    }
}

internal object ListProcessor : OutputProcessor {
    override val id = "ls"

    private val longListing = Regex("""^(\S{10})\s+\d+\s+\S+\s+\S+\s+\d+\s+\S+\s+\d+\s+[\d:]+\s+(.+)$""")

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val raw = Out.lines(output).filter { it.isNotBlank() }
        if (raw.isEmpty()) return null
        val names = raw.map { line ->
            val match = longListing.find(line)
            if (match != null) "${match.groupValues[1]} ${match.groupValues[2]}" else line.trim()
        }
        val body = if (level == OutputLevel.COMPACT) {
            val joined = names.joinToString("  ·  ")
            listOf("${names.size} entries", joined)
        } else {
            listOf("${names.size} entries") + Out.cap(names, 300)
        }
        val trimmed = Out.cap(body, 320)
        return Out.join(Out.header(id, level, raw.size, trimmed.size + 1), trimmed)
    }
}

internal object ReadProcessor : OutputProcessor {
    override val id = "read"

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val lines = Out.lines(output)
        val cap = if (level == OutputLevel.COMPACT) 200 else 700
        if (lines.size <= cap) return null
        val kept = buildList {
            addAll(lines.subList(0, cap))
            add("$MARKER … ${lines.size - cap} lines omitted · request Full level or read a range to see them")
        }
        val target = command.targetPath?.let { " $it" } ?: ""
        return Out.join("$MARKER $id$target/${level.storageId} · ${lines.size} lines → ${kept.size} lines", kept)
    }
}

// ---------------------------------------------------------------------------
// builds
// ---------------------------------------------------------------------------

internal object GradleProcessor : OutputProcessor {
    override val id = "gradle"

    private val errorLine = Regex("""(^|\s)(e: |error:|ERROR|FAILURE:|Execution failed|> Task .* FAILED|Caused by:|Exception)""")
    private val warningLine = Regex("""(^|\s)(w: |warning:|WARNING)""")
    private val stackLine = Regex("""^\s+(at |\tat )?[a-zA-Z_$.]+\([A-Za-z0-9_$]+\.(kt|java):\d+\)""")
    private val summaryLine = Regex("""BUILD (SUCCESSFUL|FAILED)""")

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val lines = Out.lines(output)
        val summary = lines.firstOrNull { summaryLine.containsMatchIn(it) }?.trim()
        val errors = lines.filter { errorLine.containsMatchIn(it) && it.isNotBlank() }
        val warnings = lines.filter { warningLine.containsMatchIn(it) && it.isNotBlank() }
        val traces = lines.filter { stackLine.containsMatchIn(it) }
        val wrongStart = lines.indexOfFirst { it.contains("* What went wrong:") }
        val wrongBlock = if (wrongStart >= 0) {
            val end = lines.withIndex().firstOrNull { (index, line) ->
                index > wrongStart && line.contains("* Try:")
            }?.index ?: -1
            val stop = if (end > wrongStart) end else minOf(lines.size, wrongStart + 30)
            lines.subList(wrongStart, stop).filter { it.isNotBlank() }
        } else {
            emptyList()
        }

        val succeeded = summary?.contains("SUCCESSFUL") == true
        val body = buildList {
            add(summary ?: "build output")
            add("${errors.size} error lines · ${warnings.size} warnings")
            if (wrongBlock.isNotEmpty()) addAll(Out.cap(wrongBlock, 30))
            if (errors.isNotEmpty()) {
                add("errors:")
                addAll(Out.cap(errors.map { "  ${it.trim()}" }, if (level == OutputLevel.COMPACT) 40 else 90))
            }
            if (!succeeded && traces.isNotEmpty()) {
                add("stack:")
                addAll(Out.cap(traces.map { "  ${it.trim()}" }, 40))
            }
            if (warnings.isNotEmpty()) {
                add("warnings (first ${minOf(warnings.size, 5)}):")
                addAll(warnings.take(5).map { "  ${it.trim()}" })
            }
        }
        if (body.isEmpty()) return null
        val trimmed = Out.cap(body, 260)
        return Out.join(Out.header(id, level, lines.size, trimmed.size + 1), trimmed)
    }
}

internal object KotlinCompilerProcessor : OutputProcessor {
    override val id = "kotlinc"

    private val diagnostic = Regex("""^([ew]): (?:file://)?(.+?):(\d+):(\d+) (.+)$""")

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val lines = Out.lines(output)
        val errors = ArrayList<String>()
        val warnings = ArrayList<String>()
        for (line in lines) {
            val match = diagnostic.find(line) ?: continue
            val severity = match.groupValues[1]
            val path = match.groupValues[2]
            val compact = "$path:${match.groupValues[3]}:${match.groupValues[4]} ${match.groupValues[5]}"
            if (severity == "e") errors += "error: $compact" else warnings += "warning: $compact"
        }
        if (errors.isEmpty() && warnings.isEmpty()) return null
        val body = buildList {
            add("${errors.size} errors · ${warnings.size} warnings")
            addAll(Out.cap(errors, if (level == OutputLevel.COMPACT) 50 else 120))
            if (warnings.isNotEmpty() && level != OutputLevel.COMPACT) {
                add("warnings:")
                addAll(Out.cap(warnings, 40))
            }
        }
        return Out.join(Out.header(id, level, lines.size, body.size + 1), Out.cap(body, 300))
    }
}

internal object NodeProcessor : OutputProcessor {
    override val id = "node"

    private val noise = Regex("""^(\s*[>⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏]\s|added \d+ packages|Progress: resolved|Resolving dependencies|tarball|^npm notice)""", RegexOption.IGNORE_CASE)
    private val important = Regex("""(error|ERR!|Error:|ERR_|failed|Cannot find|is not defined|at .+:\d+:\d+|warning)""", RegexOption.IGNORE_CASE)

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val lines = Out.lines(output)
        val meaningful = lines.filter { it.isNotBlank() && !noise.containsMatchIn(it) }
        val hits = meaningful.filter { important.containsMatchIn(it) }
        if (hits.isEmpty() && meaningful.size < 40) return null
        val body = buildList {
            add("${meaningful.size} output lines · ${hits.size} error/warning lines")
            if (hits.isNotEmpty()) {
                addAll(Out.cap(hits.map { "  ${it.trim()}" }, if (level == OutputLevel.COMPACT) 40 else 100))
            } else {
                addAll(Out.cap(meaningful, 60).map { "  ${it.trim()}" })
            }
        }
        return Out.join(Out.header(id, level, lines.size, body.size + 1), Out.cap(body, 220))
    }
}

internal object PythonProcessor : OutputProcessor {
    override val id = "python"

    private val tracebackStart = Regex("""^Traceback \(most recent call last\):""")
    private val errorTail = Regex("""^[A-Za-z_.]*(Error|Exception|Warning):|^\w+Error:""")

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val lines = Out.lines(output)
        val start = lines.indexOfFirst { tracebackStart.containsMatchIn(it) }
        if (start >= 0) {
            val block = lines.subList(start, lines.size).filter { it.isNotBlank() }
            val trimmed = if (level == OutputLevel.COMPACT) capTraceback(block) else Out.cap(block, 80)
            return Out.join(
                Out.header(id, level, lines.size, trimmed.size + 1),
                listOf("traceback:") + trimmed,
            )
        }
        val errors = lines.filter { errorTail.containsMatchIn(it.trim()) }
        if (errors.isEmpty()) return null
        val body = listOf("${errors.size} errors") + Out.cap(errors.map { "  ${it.trim()}" }, 40)
        return Out.join(Out.header(id, level, lines.size, body.size + 1), body)
    }

    /** Keeps the innermost frames and the exception line, which carry the actual failure. */
    private fun capTraceback(block: List<String>): List<String> {
        if (block.size <= 30) return block
        val exception = block.lastOrNull() ?: return block
        val frames = block.dropLast(1).filter { it.trimStart().startsWith("File ") || it.trimStart().startsWith("at ") }
        return listOf("$MARKER … ${block.size - 26} traceback lines omitted") +
            frames.takeLast(20) + listOf(exception)
    }
}

internal object TestProcessor : OutputProcessor {
    override val id = "tests"

    // Aggregate summary lines only. The count-based alternatives are anchored at the
    // start of the line on purpose: without the anchor a per-test line such as
    // `case12 PASSED` matches `\d+ (passed|...)`, so every single test would be
    // promoted to a "summary". That made the rewritten text larger than the original
    // on ordinary test runs and forced a needless fallback.
    private val summary = Regex(
        """(Tests:\s.*|Test Suites:\s.*|^\s*\d+ (passed|failed|failing|skipped).*|\d+ tests? in \d.*|^\s*ok\s+\d+.*|^FAILED\s+.*|^=+.*\d+ (passed|failed).*|BUILD (SUCCESSFUL|FAILED))""",
        RegexOption.IGNORE_CASE,
    )
    // `at .+:\d+` covers JVM/Kotlin frames (`at pkg.Cls.m(File.kt:88)`), JS frames
    // (`at foo (/src/a.js:12:3)`) and Python frames (`File "x.py", line 3` is
    // handled by the Traceback branch).
    private val failure = Regex("""(FAILED|✗|✘|×|AssertionError|Expected|Received|Traceback|Error:|Exception|at .+:\d+)""")
    private val passing = Regex("""(PASSED|✓|✔|^\s*ok\b)""")

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val lines = Out.lines(output).filter { it.isNotBlank() }
        if (lines.isEmpty()) return null
        val summaries = lines.filter { summary.containsMatchIn(it) }.map { it.trim() }
        val failures = lines.filter { failure.containsMatchIn(it) && !summary.containsMatchIn(it) }.map { it.trim() }
        val passes = lines.filter { passing.containsMatchIn(it) }.map { it.trim() }

        val body = buildList {
            if (summaries.isNotEmpty()) {
                add("summary:")
                addAll(Out.cap(summaries, 8).map { "  $it" })
            }
            add("${passes.size} passing indications · ${failures.size} failure lines")
            if (failures.isNotEmpty()) {
                add("failures:")
                addAll(Out.cap(failures, if (level == OutputLevel.COMPACT) 40 else 90).map { "  $it" })
            }
            if (level != OutputLevel.COMPACT && passes.isNotEmpty()) {
                add("passing (sample):")
                addAll(passes.take(10).map { "  $it" })
            }
        }
        return Out.join(Out.header(id, level, lines.size, body.size + 1), Out.cap(body, 240))
    }
}

internal object ShellProcessor : OutputProcessor {
    override val id = "shell"

    private val signal = Regex("""(error|Error|ERROR|failed|FAILED|FAILURE|Traceback|Exception|fatal|denied|not found|cannot|No such file)""")
    private val exitCode = Regex("""(?i)(exit(ed)?\s+(with\s+)?(code|status))""")

    override fun process(output: String, level: OutputLevel, role: AgentRole, command: ClassifiedCommand): String? {
        val lines = Out.lines(output)
        val signals = lines.filterIndexed { _, line -> signal.containsMatchIn(line) && line.isNotBlank() }
        val exitLines = lines.filter { exitCode.containsMatchIn(it) && it.isNotBlank() }
        val interesting = Out.dedupePreservingOrder((signals + exitLines).map { it.trim() })

        val body = if (interesting.isNotEmpty()) {
            buildList {
                add("${lines.size} output lines · ${interesting.size} error signals")
                addAll(Out.cap(interesting, if (level == OutputLevel.COMPACT) 40 else 100).map { "  $it" })
                val tail = lines.filter { it.isNotBlank() }.takeLast(20).map { "  $it" }
                if (tail.isNotEmpty()) {
                    add("tail:")
                    addAll(tail)
                }
            }
        } else {
            buildList {
                add("${lines.size} output lines · no error signals")
                add("head:")
                addAll(lines.filter { it.isNotBlank() }.take(40).map { "  $it" })
                add("tail:")
                addAll(lines.filter { it.isNotBlank() }.takeLast(40).map { "  $it" })
            }
        }
        return Out.join(Out.header(id, level, lines.size, body.size + 1), Out.cap(body, 240))
    }
}
