package com.orqen.harness.runtime

import org.json.JSONArray
import org.json.JSONObject

/**
 * How much Orqen asks before acting.
 *
 * The mode is enforced by [PermissionPolicy] for every action Orqen itself
 * performs (terminal runs, package installs, MCP bridge calls, git operations,
 * swarm dispatch) and is forwarded to the CLI runtimes that own their own tool
 * loop, so it changes real behaviour rather than only what the UI says.
 */
enum class PermissionMode(val id: String) {
    /** Ask before every action, including reads. */
    CONFIRM_ALL("confirm_all"),

    /** Read freely; ask before writes, commands and other risky actions. */
    CONFIRM_RISKY("confirm_risky"),

    /** Work inside the workspace automatically, with dangerous commands still gated. */
    FULL_AUTO("full_auto"),

    /** Full access within whatever Android and the runtime permit. */
    FULL_ACCESS("full_access"),
    ;

    companion object {
        fun fromId(id: String?): PermissionMode =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: FULL_AUTO
    }
}

/** The action classes the policy understands. */
enum class PermissionCategory(val id: String) {
    FILE_READ("file_read"),
    FILE_WRITE("file_write"),
    FILE_DELETE("file_delete"),
    TERMINAL_COMMAND("terminal_command"),
    PACKAGE_INSTALL("package_install"),
    MCP_TOOL_CALL("mcp_tool_call"),
    BROWSER_ACTION("browser_action"),
    GIT_OPERATION("git_operation"),
    SWARM_WORKER_ACTION("swarm_worker_action"),
    ;

    companion object {
        fun fromId(id: String?): PermissionCategory? = entries.firstOrNull { it.id == id }
    }
}

/** Why a decision was made, so the UI can explain it without guessing. */
enum class PermissionReason {
    MODE_ALLOWS,
    MODE_CONFIRM_ALL,
    MODE_CONFIRM_RISKY,
    MODE_DANGEROUS_COMMAND,
    MODE_FILE_DELETE,
    PACKAGE_INSTALL_ALWAYS_ASKS,
    REMEMBERED_APPROVAL,
    }

sealed interface PermissionDecision {
    data object Allow : PermissionDecision
    data class Ask(val reason: PermissionReason) : PermissionDecision
}

/** A request to act, evaluated before the action runs. */
data class PermissionRequest(
    val category: PermissionCategory,
    val projectId: String,
    /** Extra scope for a remembered approval, e.g. a command family or tool name. */
    val scopeKey: String = "",
    /** Human-readable description shown in the approval dialog; never a secret. */
    val detail: String = "",
)

/**
 * A previously granted approval. Remembered approvals never cross projects.
 */
data class RememberedApproval(
    val projectId: String,
    val category: PermissionCategory,
    val scopeKey: String,
) {
    fun matches(request: PermissionRequest): Boolean =
        projectId == request.projectId && category == request.category && scopeKey == request.scopeKey

    fun toJson(): JSONObject = JSONObject()
        .put("projectId", projectId)
        .put("category", category.id)
        .put("scopeKey", scopeKey)

    companion object {
        fun fromJson(json: JSONObject): RememberedApproval? {
            val category = PermissionCategory.fromId(json.optString("category")) ?: return null
            val projectId = json.optString("projectId")
            if (projectId.isBlank()) return null
            return RememberedApproval(projectId, category, json.optString("scopeKey"))
        }

        fun decode(text: String?): List<RememberedApproval> {
            if (text.isNullOrBlank()) return emptyList()
            val array = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
            return (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let(::fromJson)
            }
        }

        fun encode(approvals: List<RememberedApproval>): String =
            JSONArray(approvals.map { it.toJson() }).toString()
    }
}

/**
 * Central permission engine.
 *
 * Package installation asks for approval in *every* mode, because installing
 * software changes the device beyond the workspace. Remembered approvals cannot
 * bypass that, and cannot be shared between projects.
 */
class PermissionPolicy(
    val mode: PermissionMode,
    private val approvals: List<RememberedApproval> = emptyList(),
) {

    fun decide(request: PermissionRequest): PermissionDecision {
        // Installing packages is never automatic, regardless of mode or approvals.
        if (request.category == PermissionCategory.PACKAGE_INSTALL) {
            return PermissionDecision.Ask(PermissionReason.PACKAGE_INSTALL_ALWAYS_ASKS)
        }
        if (mode == PermissionMode.CONFIRM_ALL) {
            return PermissionDecision.Ask(PermissionReason.MODE_CONFIRM_ALL)
        }
        val remembered = approvals.any { it.matches(request) }
        return when (mode) {
            PermissionMode.CONFIRM_ALL -> PermissionDecision.Ask(PermissionReason.MODE_CONFIRM_ALL)
            PermissionMode.CONFIRM_RISKY -> when (request.category) {
                PermissionCategory.FILE_READ -> PermissionDecision.Allow
                else -> if (remembered) {
                    PermissionDecision.Allow
                } else {
                    PermissionDecision.Ask(PermissionReason.MODE_CONFIRM_RISKY)
                }
            }
            PermissionMode.FULL_AUTO -> when (request.category) {
                PermissionCategory.FILE_DELETE ->
                    if (remembered) PermissionDecision.Allow
                    else PermissionDecision.Ask(PermissionReason.MODE_FILE_DELETE)
                PermissionCategory.TERMINAL_COMMAND -> when {
                    isDangerousCommand(request.scopeKey) ->
                        PermissionDecision.Ask(PermissionReason.MODE_DANGEROUS_COMMAND)
                    remembered -> PermissionDecision.Allow
                    else -> PermissionDecision.Allow
                }
                else -> PermissionDecision.Allow
            }
            PermissionMode.FULL_ACCESS -> PermissionDecision.Allow
        }
    }

    /** Refreshed policy with newly remembered approvals. */
    fun withApprovals(approvals: List<RememberedApproval>): PermissionPolicy = PermissionPolicy(mode, approvals)

    companion object {
        /**
         * Commands that can destroy the workspace or break out of it. These are
         * gated even in FULL_AUTO so a model mistake cannot wipe the device.
         */
        private val dangerousPatterns = listOf(
            Regex("""\brm\s+(-[a-zA-Z]*\s+)*-?[a-zA-Z]*r[a-zA-Z]*\s+/(\s|$)"""),
            Regex("""\brm\s+-[a-zA-Z]*f[a-zA-Z]*\s+/(\s|$)"""),
            Regex("""\bmkfs(\.\w+)?\b"""),
            Regex("""\bdd\s+if="""),
            Regex("""\b(shutdown|reboot|poweroff)\b"""),
            Regex(""":\(\)\s*\{.*\};\s*:"""),
            Regex("""\bchmod\s+-R\s+777\s+/(\s|$)"""),
            Regex("""\b(curl|wget)\b[^|]*\|\s*(sudo\s+)?(sh|bash|zsh)\b"""),
            Regex("""\bsudo\b"""),
            Regex(""">\s*/dev/(sd|block|mmcblk)"""),
            Regex("""\bmount\s+-o\s+remount"""),
        )

        /** Commands that install software, and therefore always need approval. */
        private val packageInstallPatterns = listOf(
            Regex("""\b(apt|apt-get)\s+(install|upgrade|dist-upgrade)\b"""),
            Regex("""\bpkg\s+install\b"""),
            Regex("""\bnpm\s+(install|i)\s+(-g|--global)\b"""),
            Regex("""\bnpm\s+install\b"""),
            Regex("""\bpip3?\s+install\b"""),
            Regex("""\b(yarn|pnpm)\s+(global\s+)?add\b"""),
            Regex("""\bgem\s+install\b"""),
            Regex("""\bcargo\s+install\b"""),
            Regex("""\bapk\s+add\b"""),
        )

        fun isDangerousCommand(command: String): Boolean {
            val trimmed = command.trim()
            if (trimmed.isEmpty()) return false
            return dangerousPatterns.any { it.containsMatchIn(trimmed) }
        }

        /** True when a terminal command actually installs software. */
        fun isPackageInstallCommand(command: String): Boolean =
            packageInstallPatterns.any { it.containsMatchIn(command) }

        /** Classifies a terminal command so package installs cannot slip through as plain commands. */
        fun categoriseCommand(command: String): PermissionCategory =
            if (isPackageInstallCommand(command)) PermissionCategory.PACKAGE_INSTALL else PermissionCategory.TERMINAL_COMMAND
    }
}

/**
 * The permission mode currently selected in the app.
 *
 * The runtime bridges read it when they prepare a session, so changing the mode in
 * Settings changes what the CLI may do on its next run.
 */
object RuntimePermissionMode {
    @Volatile
    var mode: PermissionMode = PermissionMode.FULL_AUTO
}

/**
 * Maps a permission mode onto what the Claude Code runtime should do with its own
 * tool calls. `defaultMode` is the runtime's own setting, so this is real
 * enforcement, not a prompt hint.
 */
fun PermissionMode.toClaudeDefaultMode(): String = when (this) {
    PermissionMode.CONFIRM_ALL -> "default"
    PermissionMode.CONFIRM_RISKY -> "acceptEdits"
    PermissionMode.FULL_AUTO -> "acceptEdits"
    PermissionMode.FULL_ACCESS -> "bypassPermissions"
}

/**
 * Whether the Antigravity CLI may skip its own permission prompts.
 *
 * Only the fully automatic and full-access modes may do this; the confirming
 * modes keep the guard rail on.
 */
fun PermissionMode.allowsUnattendedRuntimeTools(): Boolean = when (this) {
    PermissionMode.CONFIRM_ALL, PermissionMode.CONFIRM_RISKY -> false
    PermissionMode.FULL_AUTO, PermissionMode.FULL_ACCESS -> true
}
