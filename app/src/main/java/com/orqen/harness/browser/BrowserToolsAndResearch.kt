package com.orqen.harness.browser

/*
 * Universal AI Browser Tool Registry, Executor, Web Research & Testing Engine.
 *
 * Tool response formatting and indexed-element interaction semantics adapted from
 * AndroidHarness (https://github.com/Sanuu7/AndroidHarness),
 * MIT License — Copyright (c) 2026 Sanuu7.
 */

import org.json.JSONArray
import org.json.JSONObject

data class BrowserToolSpec(
    val name: String,
    val description: String,
    val inputSchema: JSONObject,
    val readOnly: Boolean = false,
)

data class BrowserToolCallResult(
    val ok: Boolean,
    val output: String,
    val estimatedTokens: Int = (output.length / 4).coerceAtLeast(1),
)

/**
 * Upper bound on one agent browser tool call.
 *
 * Every tool runs against a live `WebView`, and a `WebView` can wedge: a navigation whose
 * `onPageFinished` never arrives, an `evaluateJavascript` whose callback is dropped, a renderer
 * that died mid-capture. The MCP bridge used to await those for ever, so the agent's tool call
 * never returned, the runtime produced no further event, and the run sat frozen on
 * "Tool completed" until the user killed the app.
 *
 * Giving each call a budget converts that silent hang into an ordinary, reported tool error the
 * agent can react to: it retries, reloads the page, or tells the user what could not be done.
 * The budgets are per tool because the tools are genuinely different — waiting for a selector is
 * expected to sit idle, evaluating a script is not.
 */
object BrowserToolTimeout {

    /** Hard ceiling for any single call, whatever the tool asks for. */
    const val MAX_BUDGET_MS = 60_000L

    /** Budget for everything the table below does not name. */
    const val DEFAULT_BUDGET_MS = 45_000L

    /**
     * How long [toolName] may take before the bridge stops waiting for it.
     *
     * `browser_wait`/`browser_wait_for` sit slightly above their own 20 s clamp so the tool
     * reports its own "condition not met" result first; a shorter bridge budget would mask that
     * precise answer with a generic timeout.
     */
    fun budgetMillisFor(toolName: String): Long = when (toolName.trim().lowercase()) {
        "browser_wait", "browser_wait_for" -> 25_000L
        "browser_evaluate", "browser_eval" -> 20_000L
        "browser_navigate", "browser_open", "browser_reload", "browser_refresh" -> 45_000L
        "browser_screenshot" -> 45_000L
        else -> DEFAULT_BUDGET_MS
    }.coerceIn(1_000L, MAX_BUDGET_MS)

    /** The tool result a timed-out call returns, so the agent knows exactly what happened. */
    fun timeoutMessage(toolName: String, budgetMillis: Long): String =
        "Timed out after ${budgetMillis / 1_000}s waiting for '$toolName'. The page did not " +
            "respond: reload it with browser_refresh and try again, or check " +
            "browser_runtime_diagnostics for a dead renderer."
}

/**
 * Central registry of every Universal AI Browser Tool exposed to every
 * coding agent (Claude Code, DeepSeek Harness, Antigravity).
 */
object BrowserToolRegistry {

    private fun objSchema(props: Map<String, JSONObject>, required: List<String> = emptyList()): JSONObject =
        JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
            if (required.isNotEmpty()) put("required", JSONArray(required))
        }

    private fun strProp(desc: String) = JSONObject().put("type", "string").put("description", desc)
    private fun intProp(desc: String) = JSONObject().put("type", "integer").put("description", desc)
    private fun boolProp(desc: String) = JSONObject().put("type", "boolean").put("description", desc)

    val allTools: List<BrowserToolSpec> = listOf(
        BrowserToolSpec(
            name = "browser_open",
            description = "Open a new browser tab for the active project (optionally navigating to a URL, localhost dev server, or workspace HTML file).",
            inputSchema = objSchema(mapOf("url" to strProp("Optional URL, localhost:port, or workspace file path."))),
        ),
        BrowserToolSpec(
            name = "browser_navigate",
            description = "Navigate the active browser tab to an HTTPS URL, loopback dev server (http://127.0.0.1:PORT), or workspace file (e.g. index.html). Returns indexed interactive elements and page text.",
            inputSchema = objSchema(mapOf("url" to strProp("Target URL, localhost endpoint, or workspace HTML path."), "tab_id" to strProp("Optional tab ID.")), required = listOf("url")),
        ),
        BrowserToolSpec(
            name = "browser_back",
            description = "Navigate back in the active browser tab history.",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Optional tab ID."))),
        ),
        BrowserToolSpec(
            name = "browser_forward",
            description = "Navigate forward in the active browser tab history.",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Optional tab ID."))),
        ),
        BrowserToolSpec(
            name = "browser_reload",
            description = "Reload the current page in the active browser tab.",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Optional tab ID."))),
        ),
        BrowserToolSpec(
            name = "browser_close",
            description = "Close a browser tab by tab_id (or the active tab).",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Tab ID to close."))),
        ),
        BrowserToolSpec(
            name = "browser_snapshot",
            description = "Capture a structured snapshot of the current page: URL, title, viewport size, indexed interactive elements ([id]), links, console/network error counts, and deduplicated text excerpt.",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Optional tab ID."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_get_text",
            description = "Extract clean, deduplicated visible text from the current page framed safely as untrusted web data.",
            inputSchema = objSchema(mapOf("max_chars" to intProp("Maximum characters to return (default 4000)."), "tab_id" to strProp("Optional tab ID."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_get_links",
            description = "List hyperlinks on the current page with their visible text and target URLs.",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Optional tab ID."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_find",
            description = "Search for matching text lines on the current page.",
            inputSchema = objSchema(mapOf("query" to strProp("Text to search for on the page."), "tab_id" to strProp("Optional tab ID.")), required = listOf("query")),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_click",
            description = "Click an interactive element by numeric id (from browser_snapshot) or CSS selector.",
            inputSchema = objSchema(mapOf("id" to intProp("Numeric element id."), "selector" to strProp("CSS selector (takes precedence over id)."), "tab_id" to strProp("Optional tab ID."))),
        ),
        BrowserToolSpec(
            name = "browser_type",
            description = "Type text into an input or textarea by numeric id or CSS selector.",
            inputSchema = objSchema(
                mapOf(
                    "text" to strProp("Text to enter."),
                    "id" to intProp("Numeric element id."),
                    "selector" to strProp("CSS selector."),
                    "clear_first" to boolProp("Clear existing text before typing (default true)."),
                    "tab_id" to strProp("Optional tab ID."),
                ),
                required = listOf("text"),
            ),
        ),
        BrowserToolSpec(
            name = "browser_scroll",
            description = "Scroll the current page up, down, top, or bottom.",
            inputSchema = objSchema(mapOf("direction" to strProp("down, up, top, or bottom."), "amount_px" to intProp("Scroll distance in pixels (default 500)."), "tab_id" to strProp("Optional tab ID."))),
        ),
        BrowserToolSpec(
            name = "browser_hover",
            description = "Dispatch hover/mouseenter on an element by numeric id or CSS selector.",
            inputSchema = objSchema(mapOf("id" to intProp("Numeric element id."), "selector" to strProp("CSS selector."), "tab_id" to strProp("Optional tab ID."))),
        ),
        BrowserToolSpec(
            name = "browser_press_key",
            description = "Send a keyboard key event (e.g. Enter, Escape, Tab) to the focused element.",
            inputSchema = objSchema(mapOf("key" to strProp("Key name (e.g. Enter, Escape)."), "tab_id" to strProp("Optional tab ID.")), required = listOf("key")),
        ),
        BrowserToolSpec(
            name = "browser_select",
            description = "Select an option value in a <select> element by numeric id or CSS selector.",
            inputSchema = objSchema(mapOf("value" to strProp("Option value to select."), "id" to intProp("Numeric element id."), "selector" to strProp("CSS selector."), "tab_id" to strProp("Optional tab ID.")), required = listOf("value")),
        ),
        BrowserToolSpec(
            name = "browser_wait",
            description = "Wait for a selector, text, URL substring, or document load completion.",
            inputSchema = objSchema(mapOf("condition" to strProp("selector, text, url, or load."), "value" to strProp("Expected selector, text, or URL fragment."), "timeout_ms" to intProp("Timeout in ms (default 5000)."), "tab_id" to strProp("Optional tab ID.")), required = listOf("condition", "value")),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_screenshot",
            description = "Capture a real PNG screenshot of the current WebView viewport and return its file path and dimensions.",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Optional tab ID."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_evaluate",
            description = "Evaluate JavaScript in the current page context and return the real result.",
            inputSchema = objSchema(mapOf("script" to strProp("JavaScript expression or IIFE to evaluate."), "tab_id" to strProp("Optional tab ID.")), required = listOf("script")),
        ),
        BrowserToolSpec(
            name = "browser_console",
            description = "Read real WebView JavaScript console logs (optionally filtered by level: error, warning, log).",
            inputSchema = objSchema(mapOf("level" to strProp("Optional level filter: error, warning, log."), "clear" to boolProp("Clear logs after reading."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_network",
            description = "Inspect recorded WebView resource requests and HTTP/network errors (honest WebView-level visibility).",
            inputSchema = objSchema(mapOf("errors_only" to boolProp("Return only failed/error requests."), "clear" to boolProp("Clear network log after reading."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_dom_inspect",
            description = "Inspect a DOM element's tag, bounding box, computed CSS styles, and outerHTML excerpt.",
            inputSchema = objSchema(mapOf("selector" to strProp("CSS selector (default 'body')."), "tab_id" to strProp("Optional tab ID."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_tabs",
            description = "List all open browser tabs for the active project.",
            inputSchema = objSchema(emptyMap()),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_switch_tab",
            description = "Switch the active browser tab by tab_id.",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Target tab ID.")), required = listOf("tab_id")),
        ),
        BrowserToolSpec(
            name = "browser_resize",
            description = "Resize the browser viewport preset (mobile, tablet, desktop, responsive, custom) and orientation. Note: WebView viewport resize approximates responsive layout and does not emulate native desktop browser engines.",
            inputSchema = objSchema(mapOf("preset" to strProp("mobile, tablet, desktop, responsive, or custom."), "width_dp" to intProp("Optional custom width in dp."), "height_dp" to intProp("Optional custom height in dp."), "landscape" to boolProp("Use landscape orientation."))),
        ),
        BrowserToolSpec(
            name = "browser_search",
            description = "Search the web using DuckDuckGo HTML in the shared browser and return extracted results with source URLs and citations.",
            inputSchema = objSchema(mapOf("query" to strProp("Search query."), "tab_id" to strProp("Optional tab ID.")), required = listOf("query")),
            readOnly = true,
        ),

        // ---------------------------------------------------------------------------------
        // Canonical agent-facing names.
        //
        // The tools above grew organically; these are the names the agent contract specifies and
        // they all execute against the same shared WebView rather than a private one. Each entry
        // is a real implementation (not a label) — see [BrowserToolExecutor.execute].
        // ---------------------------------------------------------------------------------
        BrowserToolSpec(
            name = "browser_read",
            description = "Read the current page as clean, deduplicated visible text, framed as untrusted web data. Use this to read an article or a rendered page.",
            inputSchema = objSchema(mapOf("max_chars" to intProp("Maximum characters to return (default 4000)."), "tab_id" to strProp("Optional tab ID."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_get_dom",
            description = "Return the live DOM HTML of the current page, or of a single element when selector is given. Truncated to a safe budget.",
            inputSchema = objSchema(mapOf("selector" to strProp("Optional CSS selector; omit for the whole document."), "max_chars" to intProp("Maximum characters (default 20000)."), "tab_id" to strProp("Optional tab ID."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_eval",
            description = "Evaluate a JavaScript expression or IIFE in the shared page context and return its real result.",
            inputSchema = objSchema(mapOf("script" to strProp("JavaScript expression or IIFE to evaluate."), "tab_id" to strProp("Optional tab ID.")), required = listOf("script")),
        ),
        BrowserToolSpec(
            name = "browser_get_logs",
            description = "Read real WebView console logs, optionally filtered by level (error, warning, log).",
            inputSchema = objSchema(mapOf("level" to strProp("Optional level filter: error, warning, log."), "clear" to boolProp("Clear logs after reading."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_wait_for",
            description = "Wait until a selector exists, text appears, the URL contains a fragment, or the document finishes loading.",
            inputSchema = objSchema(mapOf("condition" to strProp("selector, text, url, or load."), "value" to strProp("Expected selector, text, or URL fragment."), "timeout_ms" to intProp("Timeout in ms (default 5000)."), "tab_id" to strProp("Optional tab ID.")), required = listOf("condition", "value")),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_refresh",
            description = "Reload the current page in the shared tab.",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Optional tab ID."))),
        ),
        BrowserToolSpec(
            name = "browser_get_url",
            description = "Report the current tab's URL, title, loading state and history availability.",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Optional tab ID."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_open_external",
            description = "Open a URL in the user's own browser (Chrome Custom Tabs) when a site refuses to work inside a WebView.",
            inputSchema = objSchema(mapOf("url" to strProp("URL to open externally; defaults to the current tab."), "tab_id" to strProp("Optional tab ID."))),
        ),
        BrowserToolSpec(
            name = "browser_close_tab",
            description = "Close a browser tab by tab_id (or the active tab).",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Tab ID to close."))),
        ),
        BrowserToolSpec(
            name = "browser_inspect_element",
            description = "Inspect one element: tag, id/classes, bounding box, key computed CSS styles and outerHTML excerpt.",
            inputSchema = objSchema(mapOf("selector" to strProp("CSS selector (default 'body')."), "tab_id" to strProp("Optional tab ID."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_network_logs",
            description = "Inspect recorded WebView resource requests and HTTP/network errors (honest WebView-level visibility; JS bodies are not intercepted).",
            inputSchema = objSchema(mapOf("errors_only" to boolProp("Return only failed/error requests."), "clear" to boolProp("Clear network log after reading."))),
            readOnly = true,
        ),
        BrowserToolSpec(
            name = "browser_runtime_diagnostics",
            description = "Report measured browser runtime health: retained WebView, renderer generation, loading state, console/network error counts, agent activity and Android WebView limitations.",
            inputSchema = objSchema(mapOf("tab_id" to strProp("Optional tab ID."))),
            readOnly = true,
        ),
    )

    val toolNames: Set<String> = allTools.map { it.name }.toSet()

    fun mcpToolsJsonArray(): JSONArray = JSONArray().apply {
        allTools.forEach { spec ->
            put(
                JSONObject()
                    .put("name", spec.name)
                    .put("description", spec.description)
                    .put("inputSchema", spec.inputSchema),
            )
        }
    }
}

/**
 * Executes every Universal AI Browser Tool against [UniversalBrowserEngine]
 * with real WebView execution, security checks, and context optimization.
 */
class BrowserToolExecutor(
    private val engine: UniversalBrowserEngine,
) {
    suspend fun execute(
        toolName: String,
        args: JSONObject,
        projectId: String = engine.activeProjectId(),
    ): BrowserToolCallResult {
        val tabId = args.optString("tab_id").ifBlank { null }
        val targetUrl = args.optString("url").ifBlank { engine.activeTabForProject(projectId).url }
        val risk = BrowserSecurityPolicy.classifyActionRisk(toolName, args.toString(), targetUrl)
        if (risk == BrowserActionRisk.REQUIRES_APPROVAL) {
            return BrowserToolCallResult(
                ok = false,
                output = "Permission required: '$toolName' involves sensitive action (password, payment, or account modification). Ask the user to perform or explicitly confirm this step in the Browser tab.",
            )
        }

        engine.setAgentActivityStatus(true, humanStatusFor(toolName))
        return try {
            when (toolName) {
                "browser_open" -> {
                    val url = args.optString("url")
                    val tab = engine.openTab(projectId, url = url)
                    val out = if (url.isNotBlank()) {
                        formatSnapshot(engine.navigate(projectId, url, tab.tabId))
                    } else {
                        "Opened new tab: ${tab.tabId}"
                    }
                    BrowserToolCallResult(true, out)
                }
                "browser_navigate" -> {
                    val url = args.optString("url")
                    if (url.isBlank()) BrowserToolCallResult(false, "Missing required argument: url")
                    else {
                        val snap = engine.navigate(projectId, url, tabId)
                        BrowserToolCallResult(snap.error == null, formatSnapshot(snap))
                    }
                }
                "browser_back" -> BrowserToolCallResult(true, formatSnapshot(engine.back(projectId, tabId)))
                "browser_forward" -> BrowserToolCallResult(true, formatSnapshot(engine.forward(projectId, tabId)))
                "browser_reload" -> {
                    val snap = engine.reload(projectId, tabId)
                    BrowserToolCallResult(snap.error == null, formatSnapshot(snap))
                }
                "browser_close" -> {
                    val target = tabId ?: engine.activeTabIdForProject(projectId)
                    val closed = engine.closeTab(projectId, target)
                    BrowserToolCallResult(closed, if (closed) "Closed tab $target" else "Tab $target not found")
                }
                "browser_snapshot" -> {
                    val snap = engine.snapshot(projectId, tabId)
                    BrowserToolCallResult(snap.error == null, formatSnapshot(snap))
                }
                "browser_get_text" -> {
                    val maxChars = args.optInt("max_chars", 4_000).coerceIn(500, 12_000)
                    val snap = engine.snapshot(projectId, tabId)
                    val (framed, estTokens) = BrowserSecurityPolicy.sanitizeAndFrameWebContent(snap.url, snap.textSummary, maxChars)
                    engine.recordUsage(estimatedTokens = estTokens.toLong(), rawChars = snap.textSummary.length.toLong(), sentChars = framed.length.toLong())
                    BrowserToolCallResult(true, framed, estimatedTokens = estTokens)
                }
                "browser_get_links" -> {
                    val snap = engine.snapshot(projectId, tabId)
                    val text = if (snap.links.isEmpty()) "(no links found)" else {
                        snap.links.joinToString("\n") { "- [${it.text.ifBlank { it.href }}](${it.href})" }
                    }
                    BrowserToolCallResult(true, "Links on ${snap.url}:\n$text")
                }
                "browser_find" -> {
                    val query = args.optString("query")
                    if (query.isBlank()) BrowserToolCallResult(false, "Missing required argument: query")
                    else {
                        val matches = engine.findInPage(projectId, query, tabId)
                        val body = if (matches.isEmpty()) "No matches for '$query'." else matches.joinToString("\n") { "- $it" }
                        BrowserToolCallResult(true, body)
                    }
                }
                "browser_click" -> {
                    val id = if (args.has("id")) args.optInt("id") else null
                    val selector = args.optString("selector").ifBlank { null }
                    val snap = engine.click(projectId, id, selector, tabId)
                    BrowserToolCallResult(snap.error == null, formatSnapshot(snap))
                }
                "browser_type" -> {
                    val text = args.optString("text")
                    val id = if (args.has("id")) args.optInt("id") else null
                    val selector = args.optString("selector").ifBlank { null }
                    val clearFirst = args.optBoolean("clear_first", true)
                    val snap = engine.type(projectId, text, id, selector, clearFirst, tabId)
                    BrowserToolCallResult(snap.error == null, formatSnapshot(snap))
                }
                "browser_scroll" -> {
                    val dir = args.optString("direction", "down")
                    val amount = args.optInt("amount_px", 500)
                    BrowserToolCallResult(true, formatSnapshot(engine.scroll(projectId, dir, amount, tabId)))
                }
                "browser_hover" -> {
                    val id = if (args.has("id")) args.optInt("id") else null
                    val selector = args.optString("selector").ifBlank { null }
                    BrowserToolCallResult(true, formatSnapshot(engine.hover(projectId, id, selector, tabId)))
                }
                "browser_press_key" -> {
                    val key = args.optString("key")
                    if (key.isBlank()) BrowserToolCallResult(false, "Missing required argument: key")
                    else BrowserToolCallResult(true, formatSnapshot(engine.pressKey(projectId, key, tabId)))
                }
                "browser_select" -> {
                    val value = args.optString("value")
                    val id = if (args.has("id")) args.optInt("id") else null
                    val selector = args.optString("selector").ifBlank { null }
                    BrowserToolCallResult(true, formatSnapshot(engine.selectOption(projectId, value, id, selector, tabId)))
                }
                "browser_wait" -> {
                    val cond = args.optString("condition", "load")
                    val value = args.optString("value")
                    val timeout = args.optLong("timeout_ms", 5_000L)
                    val snap = engine.waitFor(projectId, cond, value, timeout, tabId)
                    BrowserToolCallResult(snap.error == null, formatSnapshot(snap))
                }
                "browser_screenshot" -> {
                    val shot = engine.screenshot(projectId, tabId = tabId)
                    if (shot == null) {
                        BrowserToolCallResult(false, "Screenshot failed: WebView surface unavailable.")
                    } else {
                        BrowserToolCallResult(true, "Screenshot saved: ${shot.filePath} (${shot.widthPx}x${shot.heightPx}, ${shot.sizeBytes} bytes)")
                    }
                }
                "browser_evaluate" -> {
                    val script = args.optString("script")
                    if (script.isBlank()) BrowserToolCallResult(false, "Missing required argument: script")
                    else {
                        val res = engine.evaluateJs(projectId, script, tabId)
                        BrowserToolCallResult(res.ok, res.value ?: res.error ?: "")
                    }
                }
                "browser_console" -> {
                    val level = args.optString("level").ifBlank { null }
                    val clear = args.optBoolean("clear", false)
                    val logs = engine.getConsoleLogs(level, clear)
                    val out = if (logs.isEmpty()) "(no console logs)" else {
                        logs.takeLast(40).joinToString("\n") { "[${it.level}] ${it.message} (${it.source}:${it.line})" }
                    }
                    BrowserToolCallResult(true, out)
                }
                "browser_network" -> {
                    val errorsOnly = args.optBoolean("errors_only", false)
                    val clear = args.optBoolean("clear", false)
                    val logs = engine.getNetworkLogs(errorsOnly, clear)
                    val note = "Note: Android WebView reports resource requests and HTTP/network errors; JS fetch/XHR bodies are not intercepted directly."
                    val out = if (logs.isEmpty()) "(no network entries)\n$note" else {
                        logs.takeLast(40).joinToString("\n") {
                            "${it.method} ${it.statusCode ?: "-"} ${it.url}${it.errorDetail?.let { e -> " [$e]" }.orEmpty()}"
                        } + "\n$note"
                    }
                    BrowserToolCallResult(true, out)
                }
                "browser_dom_inspect" -> {
                    val selector = args.optString("selector", "body")
                    BrowserToolCallResult(true, engine.domInspect(projectId, selector, tabId))
                }
                "browser_tabs" -> {
                    val tabs = engine.tabsForProject(projectId)
                    val activeId = engine.activeTabIdForProject(projectId)
                    val out = tabs.joinToString("\n") { t ->
                        val mark = if (t.tabId == activeId) "*" else " "
                        "$mark [${t.tabId}] ${t.title} — ${t.url.ifBlank { "(blank)" }}"
                    }
                    BrowserToolCallResult(true, out.ifBlank { "(no tabs)" })
                }
                "browser_switch_tab" -> {
                    val target = args.optString("tab_id")
                    val switched = engine.switchTab(projectId, target)
                    BrowserToolCallResult(switched != null, if (switched != null) "Switched to tab ${switched.tabId} (${switched.url})" else "Tab $target not found")
                }
                "browser_resize" -> {
                    val presetName = args.optString("preset", "responsive").uppercase()
                    val preset = BrowserViewportPreset.entries.firstOrNull { it.name == presetName } ?: BrowserViewportPreset.RESPONSIVE
                    val w = if (args.has("width_dp")) args.optInt("width_dp") else preset.widthDp
                    val h = if (args.has("height_dp")) args.optInt("height_dp") else preset.heightDp
                    val landscape = args.optBoolean("landscape", false)
                    val updated = engine.setViewport(projectId, preset, w, h, landscape, tabId)
                    BrowserToolCallResult(
                        true,
                        "Viewport set to ${updated.viewport.preset.label} (${updated.viewport.effectiveWidthDp ?: "auto"}x${updated.viewport.effectiveHeightDp ?: "auto"} dp). Note: WebView viewport resize approximates layout and does not emulate native desktop browser engines.",
                    )
                }
                "browser_search" -> {
                    val query = args.optString("query")
                    if (query.isBlank()) BrowserToolCallResult(false, "Missing required argument: query")
                    else {
                        val searchUrl = BrowserSecurityPolicy.buildSearchUrl(query)
                        val snap = engine.navigate(projectId, searchUrl, tabId)
                        BrowserToolCallResult(snap.error == null, formatResearchResult(query, snap))
                    }
                }

                // ------------------------------------------------------- canonical agent names
                "browser_read" -> {
                    val maxChars = args.optInt("max_chars", 4_000).coerceIn(500, 12_000)
                    val snap = engine.snapshot(projectId, tabId)
                    val (framed, estTokens) = BrowserSecurityPolicy.sanitizeAndFrameWebContent(snap.url, snap.textSummary, maxChars)
                    engine.recordUsage(estimatedTokens = estTokens.toLong(), rawChars = snap.textSummary.length.toLong(), sentChars = framed.length.toLong())
                    BrowserToolCallResult(snap.error == null, framed, estimatedTokens = estTokens)
                }
                "browser_get_dom" -> {
                    val selector = args.optString("selector").ifBlank { null }
                    val maxChars = args.optInt("max_chars", 20_000)
                    BrowserToolCallResult(true, engine.getPageDom(projectId, selector, tabId, maxChars))
                }
                "browser_eval" -> {
                    val script = args.optString("script")
                    if (script.isBlank()) BrowserToolCallResult(false, "Missing required argument: script")
                    else {
                        val res = engine.evaluateJs(projectId, script, tabId)
                        BrowserToolCallResult(res.ok, res.value ?: res.error ?: "")
                    }
                }
                "browser_get_logs" -> {
                    val level = args.optString("level").ifBlank { null }
                    val clear = args.optBoolean("clear", false)
                    val logs = engine.getConsoleLogs(level, clear)
                    val out = if (logs.isEmpty()) "(no console logs)" else {
                        logs.takeLast(40).joinToString("\n") { "[${it.level}] ${it.message} (${it.source}:${it.line})" }
                    }
                    BrowserToolCallResult(true, out)
                }
                "browser_wait_for" -> {
                    val cond = args.optString("condition", "load")
                    val value = args.optString("value")
                    val timeout = args.optLong("timeout_ms", 5_000L)
                    val snap = engine.waitFor(projectId, cond, value, timeout, tabId)
                    BrowserToolCallResult(snap.error == null, formatSnapshot(snap))
                }
                "browser_refresh" -> {
                    val snap = engine.reload(projectId, tabId)
                    BrowserToolCallResult(snap.error == null, formatSnapshot(snap))
                }
                "browser_get_url" -> {
                    val tab = if (tabId != null) engine.tabsForProject(projectId).firstOrNull { it.tabId == tabId }
                    else engine.activeTabForProject(projectId)
                    if (tab == null) BrowserToolCallResult(false, "Tab $tabId not found")
                    else BrowserToolCallResult(
                        true,
                        buildString {
                            appendLine("url: ${tab.url.ifBlank { "(blank)" }}")
                            appendLine("title: ${tab.title.ifBlank { "(no title)" }}")
                            appendLine("tab_id: ${tab.tabId}")
                            appendLine("loading: ${tab.isLoading} (${tab.progress}%)")
                            appendLine("can_go_back: ${tab.canGoBack}")
                            appendLine("can_go_forward: ${tab.canGoForward}")
                            if (!tab.lastError.isNullOrBlank()) appendLine("last_error: ${tab.lastError}")
                        }.trimEnd(),
                    )
                }
                "browser_open_external" -> {
                    val url = args.optString("url").ifBlank { engine.activeTabForProject(projectId).url }
                    val opened = engine.openInExternalBrowser(projectId, url, tabId)
                    BrowserToolCallResult(
                        opened,
                        if (opened) "Opened ${url.ifBlank { "(current page)" }} in the user's browser (Custom Tabs)."
                        else "Could not open an external browser for this URL.",
                    )
                }
                "browser_close_tab" -> {
                    val target = tabId ?: engine.activeTabIdForProject(projectId)
                    val closed = engine.closeTab(projectId, target)
                    BrowserToolCallResult(closed, if (closed) "Closed tab $target" else "Tab $target not found")
                }
                "browser_inspect_element" -> {
                    val selector = args.optString("selector", "body")
                    BrowserToolCallResult(true, engine.domInspect(projectId, selector, tabId))
                }
                "browser_network_logs" -> {
                    val errorsOnly = args.optBoolean("errors_only", false)
                    val clear = args.optBoolean("clear", false)
                    val logs = engine.getNetworkLogs(errorsOnly, clear)
                    val note = "Note: Android WebView reports resource requests and HTTP/network errors; JS fetch/XHR bodies are not intercepted directly."
                    val out = if (logs.isEmpty()) "(no network entries)\n$note" else {
                        logs.takeLast(40).joinToString("\n") {
                            "${it.method} ${it.statusCode ?: "-"} ${it.url}${it.errorDetail?.let { e -> " [$e]" }.orEmpty()}"
                        } + "\n$note"
                    }
                    BrowserToolCallResult(true, out)
                }
                "browser_runtime_diagnostics" -> {
                    BrowserToolCallResult(true, formatDiagnostics(engine.runtimeDiagnostics(projectId, tabId)))
                }
                else -> BrowserToolCallResult(false, "Unknown browser tool: $toolName")
            }
        } finally {
            engine.recordUsage()
            engine.setAgentActivityStatus(false)
        }
    }

    private fun humanStatusFor(toolName: String): String = when (toolName) {
        "browser_search" -> "Searching the web…"
        "browser_screenshot", "browser_resize" -> "Analyzing UI layout…"
        "browser_console", "browser_network", "browser_get_logs", "browser_network_logs",
        "browser_dom_inspect", "browser_inspect_element", "browser_get_dom",
        "browser_runtime_diagnostics", "browser_get_url",
        -> "Inspecting website…"
        "browser_click", "browser_type", "browser_select", "browser_press_key" -> "Testing website…"
        else -> "Browsing website…"
    }

    fun formatSnapshot(snap: BrowserPageSnapshot): String = buildString {
        appendLine("URL: ${snap.url.ifBlank { "(blank)" }}")
        appendLine("Title: ${snap.title.ifBlank { "(no title)" }}")
        appendLine("Viewport: ${snap.viewportWidth}x${snap.viewportHeight} · ScrollY: ${snap.scrollY}")
        appendLine("Errors: console=${snap.consoleErrorCount}, network=${snap.networkErrorCount}")
        if (!snap.error.isNullOrBlank()) appendLine("Warning: ${snap.error}")
        if (snap.interactiveElements.isNotEmpty()) {
            appendLine("\nInteractive Elements:")
            snap.interactiveElements.take(40).forEach { el ->
                append("  [${el.id}] <${el.tag}>")
                el.type?.let { append(" type=\"$it\"") }
                el.placeholder?.let { append(" placeholder=\"$it\"") }
                el.text?.let { append(" text=\"${it.replace("\n", " ")}\"") }
                el.href?.let { append(" href=\"$it\"") }
                if (el.disabled) append(" [DISABLED]")
                if (!el.inViewport) append(" [offscreen]")
                appendLine()
            }
        }
        if (snap.textSummary.isNotBlank()) {
            val (framed, _) = BrowserSecurityPolicy.sanitizeAndFrameWebContent(snap.url, snap.textSummary, maxChars = 2_000)
            appendLine("\n$framed")
        }
    }.trimEnd()

    private fun formatResearchResult(query: String, snap: BrowserPageSnapshot): String = buildString {
        appendLine("Web Search Results for: \"$query\"")
        appendLine("Source: ${snap.url}")
        if (snap.links.isNotEmpty()) {
            appendLine("\nCitations & Links:")
            snap.links.take(15).forEach { link ->
                appendLine("- ${link.text.ifBlank { link.href }} -> ${link.href}")
            }
        }
        val (framed, _) = BrowserSecurityPolicy.sanitizeAndFrameWebContent(snap.url, snap.textSummary, maxChars = 2_500)
        appendLine("\n$framed")
    }.trimEnd()

    /**
     * Formats real, measured runtime diagnostics.
     *
     * The limitations block is always printed: it is what stops a model from reading "0 network
     * errors" as proof that a failed request never happened, or from expecting a DevTools dump
     * that Android WebView cannot produce.
     */
    fun formatDiagnostics(d: BrowserRuntimeDiagnostics): String = buildString {
        appendLine("Browser runtime diagnostics")
        appendLine("Tab: ${d.tabId}")
        appendLine("URL: ${d.url.ifBlank { "(blank)" }}")
        appendLine("Title: ${d.title.ifBlank { "(no title)" }}")
        appendLine("Loading: ${d.isLoading} (${d.progress}%) · retained WebView: ${d.retainedWebView}")
        appendLine("Renderer generation: ${d.rendererGeneration}")
        appendLine("History: back=${d.canGoBack}, forward=${d.canGoForward} · viewport: ${d.viewportLabel}")
        appendLine("Open tabs in project: ${d.tabsOpen}")
        d.lastError?.takeIf { it.isNotBlank() }?.let { appendLine("Last error: $it") }
        appendLine("Console: ${d.consoleEntries} entries, ${d.consoleErrors} errors")
        appendLine("Network: ${d.networkEntries} entries, ${d.networkErrors} errors")
        appendLine("Agent controlling the browser: ${d.agentControlling}${d.agentStatus?.let { " — $it" }.orEmpty()}")
        appendLine("Tool calls: ${d.usage.toolCalls} · screenshots: ${d.usage.screenshotsCaptured} · est. tokens: ${d.usage.estimatedContextTokens}")
        if (d.consoleErrorSamples.isNotEmpty()) {
            appendLine("\nRecent console errors:")
            d.consoleErrorSamples.forEach { appendLine("- $it") }
        }
        if (d.networkErrorSamples.isNotEmpty()) {
            appendLine("\nRecent network errors:")
            d.networkErrorSamples.forEach { appendLine("- $it") }
        }
        if (d.recentActivity.isNotEmpty()) {
            appendLine("\nRecent browser activity:")
            d.recentActivity.forEach { appendLine("- $it") }
        }
        appendLine("\nKnown Android WebView limitations:")
        d.limitations.forEach { appendLine("- $it") }
    }.trimEnd()
}

/**
 * Visual & Functional Website Testing helper that runs real DOM/layout/console
 * checks and produces a [BrowserTestReport] backed by real evidence.
 */
object WebsiteTestingEngine {

    val VISUAL_AUDIT_JS = """
        (function() {
            var issues = [];
            if (document.documentElement.scrollWidth > window.innerWidth + 2) {
                issues.push('Horizontal overflow detected: scrollWidth=' + document.documentElement.scrollWidth + ' > innerWidth=' + window.innerWidth);
            }
            var imgs = document.querySelectorAll('img');
            var brokenImgs = 0;
            var missingAlt = 0;
            for (var i = 0; i < imgs.length; i++) {
                if (!imgs[i].complete || imgs[i].naturalWidth === 0) brokenImgs++;
                if (!imgs[i].hasAttribute('alt')) missingAlt++;
            }
            if (brokenImgs > 0) issues.push('Broken images: ' + brokenImgs);
            if (missingAlt > 0) issues.push('Images missing alt attribute: ' + missingAlt);
            return JSON.stringify(issues);
        })();
    """.trimIndent()

    suspend fun runBasicProjectAudit(
        engine: UniversalBrowserEngine,
        projectId: String,
        targetUrl: String,
        captureScreenshot: Boolean = true,
    ): BrowserTestReport {
        val snap = engine.navigate(projectId, targetUrl)
        val shot = if (captureScreenshot) engine.screenshot(projectId) else null
        val auditEval = engine.evaluateJs(projectId, VISUAL_AUDIT_JS)
        val layoutIssues = runCatching {
            val arr = JSONArray(auditEval.value.orEmpty())
            (0 until arr.length()).map { arr.optString(it) }
        }.getOrDefault(emptyList())
        val consoleErrors = engine.getConsoleLogs(levelFilter = "error").map { it.message }
        val networkErrors = engine.getNetworkLogs(errorsOnly = true).map { "${it.statusCode ?: "ERR"} ${it.url}" }

        val assertions = listOf(
            BrowserTestAssertion("Page loaded without fatal error", snap.error == null && snap.url.isNotBlank(), snap.error ?: snap.url),
            BrowserTestAssertion("Visible content rendered", snap.textSummary.isNotBlank() || snap.interactiveElements.isNotEmpty(), "elements=${snap.interactiveElements.size}, chars=${snap.textSummary.length}"),
            BrowserTestAssertion("Zero JavaScript console errors", consoleErrors.isEmpty(), if (consoleErrors.isEmpty()) "0 errors" else consoleErrors.take(3).joinToString("; ")),
            BrowserTestAssertion("No broken layout / images", layoutIssues.isEmpty(), if (layoutIssues.isEmpty()) "Clean" else layoutIssues.joinToString("; ")),
        )
        val evidence = BrowserTestEvidence(
            url = snap.url,
            title = snap.title,
            screenshotPath = shot?.filePath,
            consoleErrors = consoleErrors,
            networkErrors = networkErrors,
            layoutIssues = layoutIssues,
            elementCount = snap.interactiveElements.size,
        )
        return BrowserTestReport(projectId = projectId, assertions = assertions, evidence = evidence)
    }
}
