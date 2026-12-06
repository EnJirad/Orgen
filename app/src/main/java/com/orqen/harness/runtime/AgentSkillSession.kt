package com.orqen.harness.runtime

import android.content.Context
import com.orqen.harness.browser.BrowserMcpBridgeServer
import com.orqen.harness.browser.UniversalBrowserEngine
import com.orqen.harness.model.AgentKind
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal class AgentSkillSession private constructor(
    private val staging: File,
    private val reaStatus: File?,
    private val skills: Map<String, String>,
    val binds: List<Pair<File, String>>,
    val arguments: List<String>,
) : AutoCloseable {
    fun prompt(request: String, selected: String?): String {
        if (selected == null) return request
        val path = checkNotNull(skills[selected]) { "The selected skill is unavailable in this project." }
        val rea = if (selected == REA_SKILL) {
            "\nUse the Orqen REA MCP tools for supported static inspections of project files. Start with inspect_artifact with a path for APK or ZIP inventory. Desktop-only providers are available from Files."
        } else ""
        return "$request\n\nUse the selected skill. Read $path/SKILL.md and follow its relevant instructions.$rea"
    }

    override fun close() {
        val status = reaStatus
        if (status != null) runCatching {
            if (File(staging, "rea-connected").isFile) {
                status.parentFile?.mkdirs()
                status.writeText(OnDeviceRea.version)
            } else {
                status.delete()
            }
        }
        staging.deleteRecursively()
    }

    companion object {
        private const val sessionPath = "/opt/orqen-skills-session"
        private const val reaServer = BUILT_IN_REA_SERVER

        /**
         * How long the optional browser MCP server may take to start.
         *
         * Short on purpose: it is one of several optional capabilities, and a run must never wait
         * on it. Past this bound the session continues without browser tools and says so.
         */
        private const val BROWSER_MCP_START_TIMEOUT_MILLIS = 3_000L

        /** Recorded on the diagnostics page when the optional browser server misses its bound. */
        private const val BROWSER_MCP_TIMEOUT_WARNING = "browser MCP server did not start in time"
        private const val agyMcpPath = "/root/.gemini/config/mcp_config.json"

        private fun statusFile(context: Context, kind: AgentKind) =
            File(context.filesDir, "skill-status/${kind.stableId}-rea")

        fun reaConnected(context: Context, kind: AgentKind): Boolean = runCatching {
            statusFile(context, kind).readText() == OnDeviceRea.version
        }.getOrDefault(false)

        /**
         * Prepares skills and MCP servers for one session.
         *
         * MCP is an **optional capability**. A server that cannot start, binds a taken port, or
         * fails its handshake must not stop the agent from answering: the failure is recorded as
         * a warning and the session continues without that server. The browser server is lazily
         * initialised too — it is only started when this process has already used the browser, or
         * when a managed server maps to it — because starting it eagerly on every turn was pure
         * startup latency for runs that never touch a browser tool.
         */
        suspend fun prepare(
            context: Context,
            runtime: InstalledRuntime,
            kind: AgentKind,
            projectId: String,
            workspace: File,
            guestWorkspace: String,
            selected: String?,
        ): AgentSkillSession? {
            val mcpStartedAt = System.nanoTime()
            val warnings = mutableListOf<String>()
            try {
            val enabled = SkillLibrary(context).enabled(projectId)
            val managed = ManagedMcpServers(context).list().filter { it.enabled && kind in it.agents }
            // The browser engine binds this project's workspace; a failure here used to take the
            // whole session down with it.
            val browserMcp = BrowserMcpBridgeServer.getInstance(context)
            // Already running in this process: reuse it, no start cost at all.
            val browserMcpReady = if (browserMcp.isRunning()) {
                true
            } else {
                // Started here, but bounded and non-fatal. A browser server that cannot bind its
                // port is one optional capability missing, not a run that never answers.
                val started = withTimeoutOrNull(BROWSER_MCP_START_TIMEOUT_MILLIS) {
                    runCatching { browserMcp.ensureStarted() }.getOrDefault(false)
                }
                if (started == null) warnings += BROWSER_MCP_TIMEOUT_WARNING
                started == true
            }
            runCatching {
                val browserEngine = UniversalBrowserEngine.getInstance(context)
                browserEngine.bindProjectWorkspace(projectId, workspace)
            }.onFailure { warnings += "browser engine unavailable: ${it::class.simpleName}" }
            if (kind == AgentKind.CLAUDE_CODE) File(runtime.rootfs, "root/.mobile-harness/mcp.json").delete()
            if (enabled.isEmpty() && selected == null && managed.isEmpty() && !browserMcpReady) {
                RunDiagnostics.noteMcp((System.nanoTime() - mcpStartedAt) / 1_000_000L, warnings)
                return null
            }
            val staging = Files.createTempDirectory(context.cacheDir.toPath(), "agent-skills-").toFile()
            try {
                val binds = mutableListOf(staging to sessionPath)
                val paths = mutableMapOf<String, String>()
                val personal = when (kind) {
                    AgentKind.CLAUDE_CODE -> "/root/.claude/skills"
                    AgentKind.DEEPSEEK_HARNESS -> "/root/.agents/skills"
                    AgentKind.ANTIGRAVITY -> "/root/.gemini/config/skills"
                }
                val competing = when (kind) {
                    AgentKind.CLAUDE_CODE -> listOf(".claude/skills")
                    AgentKind.DEEPSEEK_HARNESS -> listOf(".agents/skills", ".dsh/skills")
                    AgentKind.ANTIGRAVITY -> listOf(".agents/skills", ".agent/skills")
                }
                val legacyPersonal = when (kind) {
                    AgentKind.CLAUDE_CODE -> emptyList()
                    AgentKind.DEEPSEEK_HARNESS -> listOf("root/.dsh/skills")
                    AgentKind.ANTIGRAVITY -> listOf("root/.gemini/antigravity-cli/skills", "root/.gemini/skills")
                }
                for (skill in enabled) {
                    if (skill.name == REA_SKILL && selected != REA_SKILL && !OnDeviceRea(context).skillInstalled()) continue
                    val target = "$personal/${skill.name}"
                    if (File(runtime.rootfs, target.removePrefix("/")).exists() ||
                        competing.any { File(workspace, "$it/${skill.name}").exists() } ||
                        legacyPersonal.any { File(runtime.rootfs, "$it/${skill.name}").exists() }) {
                        check(skill.name != selected) { "The selected skill conflicts with an existing agent skill." }
                        continue
                    }
                    val copy = File(staging, "skills/${skill.name}")
                    copySkillDirectory(skill.directory, copy)
                    binds += copy to target
                    paths[skill.name] = target
                }
                check(selected == null || paths.containsKey(selected)) { "The selected skill is unavailable in this project." }
                val servers = managed.mapNotNull { server ->
                    nativeMcpConfig(kind, server.config)?.let { server.name to it }
                }.toMap().toMutableMap()
                val reaEnabled = REA_SKILL in paths
                if (reaEnabled) {
                    val rea = OnDeviceRea(context)
                    rea.prepareSkill()
                    rea.installAndroidProcessAdapter(staging, fakeRoot = true)
                    context.assets.open("rea/skill-mcp.cjs").use { source ->
                        File(staging, "skill-mcp.cjs").outputStream().use { source.copyTo(it) }
                    }
                    val home = File(staging, "rea-home").apply { mkdir() }
                    check(home.isDirectory)
                    val server = JSONObject()
                        .put("command", "/usr/local/bin/node")
                        .put("args", JSONArray(listOf("$sessionPath/skill-mcp.cjs",
                            "${OnDeviceRea.installedPrefix}/${OnDeviceRea.entrypoint}", guestWorkspace)))
                        .put("env", JSONObject()
                            .put("PATH", "$sessionPath/bin:/usr/local/bin:/usr/bin:/bin")
                            .put("HOME", "$sessionPath/rea-home").put("TMPDIR", "$sessionPath/rea-home")
                            .put("ORQEN_REA_CONNECTION_MARKER", "$sessionPath/rea-connected"))
                    check(reaServer !in servers) { "The MCP server name $reaServer is reserved for REA." }
                    servers[reaServer] = checkNotNull(nativeMcpConfig(kind, server))
                }
                val browserServerName = BrowserMcpBridgeServer.SERVER_NAME
                if (browserMcpReady && browserServerName !in servers) {
                    nativeMcpConfig(kind, browserMcp.mcpServerConfigJson())?.let { cfg ->
                        servers[browserServerName] = cfg
                    }
                }
                // A single broken MCP server must not take the agent down: the whole
                // configuration is optional and its failure becomes a warning.
                val arguments = runCatching {
                if (servers.isEmpty()) emptyList() else when (kind) {
                    AgentKind.CLAUDE_CODE -> {
                        File(staging, "mcp.json").writeText(mergeMcpConfigs("", servers))
                        val rules = managed.filter { it.allowClaudeTools && it.name in servers }
                            .map { "mcp__${it.name}__*" } +
                            (if (reaEnabled) listOf("mcp__${reaServer}__*") else emptyList()) +
                            (if (browserServerName in servers) listOf("mcp__${browserServerName}__*") else emptyList())
                        buildList {
                            addAll(listOf("--mcp-config", "$sessionPath/mcp.json"))
                            if (rules.isNotEmpty()) addAll(listOf("--allowedTools", rules.joinToString(",")))
                        }
                    }
                    AgentKind.ANTIGRAVITY -> {
                        val existing = File(runtime.rootfs, agyMcpPath.removePrefix("/"))
                            .takeIf(File::isFile)?.readText().orEmpty()
                        val file = File(staging, "mcp.json").apply {
                            writeText(mergeMcpConfigs(existing, servers))
                        }
                        binds += file to agyMcpPath
                        emptyList()
                    }
                    AgentKind.DEEPSEEK_HARNESS -> {
                        File(staging, "dsh-mcp.yaml").writeText(deepSeekMcpOverlay(servers))
                        listOf("--patch", "$sessionPath/dsh-mcp.yaml")
                    }
                }
                }.getOrElse { error ->
                    warnings += "MCP configuration skipped: ${error.message?.take(120) ?: "invalid configuration"}"
                    emptyList()
                }
                val status = if (reaEnabled) statusFile(context, kind) else null
                RunDiagnostics.noteMcp(
                    (System.nanoTime() - mcpStartedAt) / 1_000_000L,
                    warnings,
                )
                return AgentSkillSession(staging, status, paths, binds, arguments)
            } catch (failure: Exception) {
                staging.deleteRecursively()
                RunDiagnostics.noteMcp(
                    (System.nanoTime() - mcpStartedAt) / 1_000_000L,
                    warnings + "skills staging failed: ${failure::class.simpleName}",
                )
                throw failure
            }
            } finally {
                // Always publish what MCP cost and what it could not start, including the
                // early-return paths, so the diagnostics page never shows a stale value.
                if (warnings.isNotEmpty()) {
                    warnings.forEach { warning -> RunDiagnostics.log("mcp warning: $warning") }
                }
            }
        }
    }
}

internal fun mergeSkillMcp(existing: String, name: String, server: JSONObject): String =
    mergeMcpConfigs(existing, mapOf(name to server))

internal fun mergeMcpConfigs(existing: String, incoming: Map<String, JSONObject>): String {
    val config = if (existing.isBlank()) JSONObject() else JSONObject(existing)
    val servers = if (config.has("mcpServers")) config.getJSONObject("mcpServers") else JSONObject()
    for ((name, server) in incoming) {
        check(!servers.has(name)) { "The MCP server name $name is already in use." }
        servers.put(name, server)
    }
    return config.put("mcpServers", servers).toString()
}

internal fun deepSeekSkillMcp(name: String, server: JSONObject): String =
    deepSeekMcpOverlay(mapOf(name to checkNotNull(nativeMcpConfig(AgentKind.DEEPSEEK_HARNESS, server))))
