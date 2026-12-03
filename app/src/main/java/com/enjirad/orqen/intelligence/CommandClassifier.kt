package com.enjirad.orqen.intelligence

import org.json.JSONObject

/** Command families the engine understands. */
enum class CommandKind {
    GIT_STATUS,
    GIT_DIFF,
    GIT_LOG,
    GIT_SHOW,
    SEARCH,
    FIND,
    LIST,
    READ,
    BUILD_GRADLE,
    BUILD_KOTLIN,
    BUILD_NODE,
    PYTHON,
    TEST,
    SHELL,
    UNKNOWN,
}

/** A tool invocation resolved to a family, with the raw command line when known. */
data class ClassifiedCommand(
    val kind: CommandKind,
    val commandLine: String = "",
    val targetPath: String? = null,
)

/**
 * Maps a tool call to the output processor that understands it.
 *
 * The classifier only looks at the tool name and its arguments; it never runs
 * anything and never changes how the command is executed.
 */
object CommandClassifier {

    private val testCall = Regex(
        """\b(jest|vitest|pytest|py\.test|unittest|go\s+test|cargo\s+test|mvn\s+test|rspec|phpunit|npm\s+(run\s+)?test|bun\s+(run\s+)?test|yarn\s+test|pnpm\s+test)\b|gradlew?\s+test""",
        RegexOption.IGNORE_CASE,
    )
    private val gradleCall = Regex("""(^|[\s;&|])(\./)?gradlew?(\s|$)|\bgradle\b""", RegexOption.IGNORE_CASE)
    private val kotlinCall = Regex("""\bkotlinc?\b|\bkscript\b""", RegexOption.IGNORE_CASE)
    private val nodeCall = Regex("""\b(npm|pnpm|yarn|bun|npx|node|tsc|vite|next|webpack|eslint)\b""", RegexOption.IGNORE_CASE)
    private val pythonCall = Regex("""\b(python3?|pip3?|uv|poetry|tox|ruff|mypy)\b""", RegexOption.IGNORE_CASE)
    private val searchCall = Regex("""\b(rg|grep|ag|ack|ripgrep)\b""", RegexOption.IGNORE_CASE)
    private val findCall = Regex("""\b(find|fd)\b""", RegexOption.IGNORE_CASE)
    private val listCall = Regex("""^\s*(ls|dir)\b|\bls\s+-""", RegexOption.IGNORE_CASE)
    private val readCall = Regex("""^\s*(cat|bat|head|tail|less|more)\b|\bsed\s+-n\b""", RegexOption.IGNORE_CASE)
    private val gitCall = Regex("""(^|[\s;&|])git\s+""", RegexOption.IGNORE_CASE)

    fun classify(toolName: String, toolInputJson: String?): ClassifiedCommand {
        val input = parse(toolInputJson)
        val command = firstNonBlank(input, "command", "cmd", "script", "bash", "shell_command")
        val path = firstNonBlank(input, "file_path", "filePath", "path", "notebook_path", "target_file")
        if (command != null) return ClassifiedCommand(classifyCommand(command), command, path)
        return ClassifiedCommand(classifyTool(toolName.lowercase()), "", path)
    }

    internal fun classifyCommand(command: String): CommandKind {
        val line = command.lowercase()
        if (testCall.containsMatchIn(line)) return CommandKind.TEST
        if (gitCall.containsMatchIn(line)) {
            return when {
                Regex("""\bgit\s+status\b""").containsMatchIn(line) -> CommandKind.GIT_STATUS
                Regex("""\bgit\s+diff\b""").containsMatchIn(line) -> CommandKind.GIT_DIFF
                Regex("""\bgit\s+log\b""").containsMatchIn(line) -> CommandKind.GIT_LOG
                Regex("""\bgit\s+show\b""").containsMatchIn(line) -> CommandKind.GIT_SHOW
                else -> CommandKind.SHELL
            }
        }
        if (gradleCall.containsMatchIn(line)) return CommandKind.BUILD_GRADLE
        if (kotlinCall.containsMatchIn(line)) return CommandKind.BUILD_KOTLIN
        if (nodeCall.containsMatchIn(line)) return CommandKind.BUILD_NODE
        if (pythonCall.containsMatchIn(line)) return CommandKind.PYTHON
        if (searchCall.containsMatchIn(line)) return CommandKind.SEARCH
        if (findCall.containsMatchIn(line)) return CommandKind.FIND
        if (listCall.containsMatchIn(line)) return CommandKind.LIST
        if (readCall.containsMatchIn(line)) return CommandKind.READ
        return CommandKind.SHELL
    }

    private fun classifyTool(tool: String): CommandKind = when {
        tool.contains("grep") || tool.contains("search") || tool.contains("ripgrep") -> CommandKind.SEARCH
        tool.contains("glob") || tool.contains("find") -> CommandKind.FIND
        tool.contains("list") || tool == "ls" -> CommandKind.LIST
        tool.contains("read") || tool.contains("view") || tool == "cat" -> CommandKind.READ
        tool.contains("bash") || tool.contains("shell") || tool.contains("run") || tool.contains("exec") -> CommandKind.SHELL
        tool.contains("test") -> CommandKind.TEST
        else -> CommandKind.UNKNOWN
    }

    private fun parse(json: String?): JSONObject? {
        if (json.isNullOrBlank()) return null
        return runCatching { JSONObject(json) }.getOrNull()
    }

    private fun firstNonBlank(input: JSONObject?, vararg keys: String): String? {
        if (input == null) return null
        for (key in keys) {
            val value = input.opt(key)
            if (value is String && value.isNotBlank()) return value
        }
        return null
    }
}
