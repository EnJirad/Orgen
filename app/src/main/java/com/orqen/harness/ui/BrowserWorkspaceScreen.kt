package com.orqen.harness.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.orqen.harness.R
import com.orqen.harness.browser.BrowserCustomTabsLauncher
import com.orqen.harness.browser.BrowserRetentionPolicy
import com.orqen.harness.browser.BrowserToolExecutor
import com.orqen.harness.browser.PickedElement
import com.orqen.harness.browser.parsePickedElement
import com.orqen.harness.browser.pickedElementPrompt
import com.orqen.harness.browser.BrowserViewportPreset
import com.orqen.harness.browser.DevServerInfo
import com.orqen.harness.browser.DevServerManager
import com.orqen.harness.browser.UniversalBrowserEngine
import com.orqen.harness.ui.theme.OrqenEmerald
import kotlinx.coroutines.launch
import java.io.File

private enum class BrowserDevToolsPanel {
    NONE,
    CONSOLE,
    NETWORK,
    DOM,
    RUNTIME,
    ACTIVITY,
    BOOKMARKS,
}

/**
 * Shared Universal Browser Workspace UI available in EVERY project and for EVERY AI provider.
 *
 * Uses the process-scoped [UniversalBrowserEngine] so switching tabs, projects, or screens
 * preserves live WebView sessions, multi-tab state, cookies, and real-time AI browsing activity.
 */
@Composable
fun BrowserWorkspaceScreen(
    projectId: String,
    workspaceRoot: File?,
    initialPreviewUrl: String? = null,
    /**
     * Sends a message to the active AI chat. Used by the element picker so a selected element
     * (selector, HTML, CSS) can be handed straight to the agent for a fix.
     */
    onSend: ((String) -> Unit)? = null,
    /** Stops the running agent from the browser, without losing the browser session. */
    onStop: (() -> Unit)? = null,
    /** True while the agent is working, so "Stop Agent" and "Watch AI" are meaningful. */
    isAgentRunning: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember(context) { UniversalBrowserEngine.getInstance(context) }
    val diagnosticsFormatter = remember(engine) { BrowserToolExecutor(engine) }

    val allTabs by engine.tabs.collectAsState()
    val consoleLogs by engine.consoleLogs.collectAsState()
    val networkLogs by engine.networkLogs.collectAsState()
    val bookmarks by engine.bookmarks.collectAsState()
    val activityLogs by engine.activity.collectAsState()
    val isAgentControlling by engine.isAgentControlling.collectAsState()
    val agentStatusText by engine.agentStatusText.collectAsState()

    val projectTabs = remember(allTabs, projectId) {
        allTabs.filter { it.projectId == projectId }
    }
    var activeTabId by remember(projectId) {
        mutableStateOf(engine.ensureActiveTab(projectId).tabId)
    }
    val activeTab = projectTabs.firstOrNull { it.tabId == activeTabId }
        ?: projectTabs.firstOrNull()
        ?: engine.ensureActiveTab(projectId)

    var addressInput by remember(activeTab.tabId, activeTab.url) { mutableStateOf(activeTab.url) }
    var devToolsPanel by remember { mutableStateOf(BrowserDevToolsPanel.NONE) }
    var domInspectResult by remember { mutableStateOf("") }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var detectedServers by remember(projectId) { mutableStateOf<List<DevServerInfo>>(emptyList()) }
    var pickerActive by remember { mutableStateOf(false) }
    var pickedElement by remember { mutableStateOf<PickedElement?>(null) }
    var runtimeDiagnosticsText by remember { mutableStateOf("") }

    // The element picker installs one capturing click listener in the live page. It reports the
    // element the user tapped (selector + HTML + computed CSS) so it can be handed to the agent.
    // The listener never reads input values or cookies: it only describes the node.
    LaunchedEffect(pickerActive, activeTab.tabId) {
        if (!pickerActive) return@LaunchedEffect
        engine.evaluateJs(projectId, PICKER_INSTALL_JS, activeTab.tabId)
        while (pickerActive) {
            val probe = engine.evaluateJs(projectId, "JSON.stringify(window.__orqenPick || null)", activeTab.tabId)
            val raw = probe.value
            if (raw != null && raw != "null" && raw.length > 2) {
                pickedElement = parsePickedElement(raw)
                pickerActive = false
                break
            }
            kotlinx.coroutines.delay(250)
        }
    }

    LaunchedEffect(projectId, workspaceRoot) {
        engine.bindProjectWorkspace(projectId, workspaceRoot)
        activeTabId = engine.activeTabIdForProject(projectId)
        detectedServers = DevServerManager.discoverRunningServers(projectId, workspaceRoot)
        val current = engine.activeTabForProject(projectId)
        if (current.url.isBlank()) {
            val autoUrl = initialPreviewUrl?.takeIf { it.isNotBlank() }
                ?: DevServerManager.resolveBestPreviewUrl(projectId, workspaceRoot)
            if (!autoUrl.isNullOrBlank()) {
                engine.navigate(projectId, autoUrl, current.tabId)
            }
        }
    }

    // The shared surface is visible while this screen is composed. Off screen the page is NOT
    // thrown away: painting stops but the WebView stays retained in the engine, so the agent keeps
    // working against the same logged-in page (BrowserRetentionPolicy).
    // The tab id is read through rememberUpdatedState because this effect is keyed on Unit: a
    // plain capture would detach the tab that was open when the screen first appeared.
    val surfaceTabId by rememberUpdatedState(activeTab.tabId)
    DisposableEffect(Unit) {
        engine.setSurfaceVisible(true)
        onDispose {
            engine.setSurfaceVisible(false)
            engine.pauseWebView(surfaceTabId)
            engine.detachWebView(surfaceTabId)
        }
    }

    val isBookmarked = bookmarks.any { it.projectId == projectId && it.url == activeTab.url && activeTab.url.isNotBlank() }

    Column(modifier = Modifier.fillMaxSize()) {
        // AI Live Activity Banner when any Coding Agent is actively using Browser Tools
        if (isAgentControlling) {
            Surface(
                color = OrqenBuildOrange.copy(alpha = 0.14f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(OrqenBuildOrange, CircleShape),
                    )
                    Text(
                        text = agentStatusText ?: stringResource(R.string.browser_ai_active),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = OrqenBuildOrange,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Multi-Tab Strip (per-project isolated)
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                projectTabs.forEach { tab ->
                    val selected = tab.tabId == activeTab.tabId
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                        border = BorderStroke(
                            1.dp,
                            if (selected) OrqenEmerald.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        ),
                        modifier = Modifier.clickable {
                            engine.switchTab(projectId, tab.tabId)
                            activeTabId = tab.tabId
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = tab.title.ifBlank { "Tab" }.take(18),
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (projectTabs.size > 1) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.close),
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable {
                                            scope.launch {
                                                engine.closeTab(projectId, tab.tabId)
                                                activeTabId = engine.activeTabIdForProject(projectId)
                                            }
                                        },
                                )
                            }
                        }
                    }
                }
                IconButton(
                    onClick = {
                        val created = engine.openTab(projectId)
                        activeTabId = created.tabId
                    },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.browser_new_tab), modifier = Modifier.size(16.dp))
                }
            }
        }

        // Address / Search Bar + Navigation Controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                enabled = activeTab.canGoBack,
                onClick = { scope.launch { engine.back(projectId, activeTab.tabId) } },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back), modifier = Modifier.size(17.dp))
            }
            IconButton(
                enabled = activeTab.canGoForward,
                onClick = { scope.launch { engine.forward(projectId, activeTab.tabId) } },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(17.dp))
            }
            OutlinedTextField(
                value = addressInput,
                onValueChange = { addressInput = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.browser_address_hint), fontSize = 12.sp) },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(
                    onGo = {
                        scope.launch {
                            statusNotice = null
                            engine.navigate(projectId, addressInput, activeTab.tabId)
                        }
                    },
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp),
            )
            IconButton(
                onClick = {
                    scope.launch {
                        if (activeTab.isLoading) engine.stopLoading(projectId, activeTab.tabId)
                        else engine.reload(projectId, activeTab.tabId)
                    }
                },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = if (activeTab.isLoading) Icons.Default.Close else Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.refresh),
                    modifier = Modifier.size(17.dp),
                )
            }
            IconButton(
                onClick = { engine.toggleBookmark(projectId, activeTab.title, activeTab.url) },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                    contentDescription = stringResource(R.string.browser_bookmarks),
                    tint = if (isBookmarked) OrqenEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(17.dp),
                )
            }
        }

        // Quick Tools Strip: Preview/DevServer, Viewport, Screenshot, DevTools, Custom Tab, Clear Data
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = detectedServers.isNotEmpty(),
                onClick = {
                    scope.launch {
                        detectedServers = DevServerManager.discoverRunningServers(projectId, workspaceRoot)
                        val url = DevServerManager.resolveBestPreviewUrl(projectId, workspaceRoot)
                        if (url != null) {
                            statusNotice = "Preview: $url"
                            engine.navigate(projectId, url, activeTab.tabId)
                        } else {
                            statusNotice = context.getString(R.string.browser_no_dev_server)
                        }
                    }
                },
                leadingIcon = { Icon(Icons.Default.PlayArrow, null, Modifier.size(14.dp)) },
                label = {
                    val srv = detectedServers.firstOrNull()
                    Text(if (srv != null) "${srv.framework.displayName} :${srv.port}" else stringResource(R.string.browser_project_preview), fontSize = 11.sp)
                },
            )
            FilterChip(
                selected = activeTab.viewport.preset != BrowserViewportPreset.RESPONSIVE,
                onClick = {
                    val next = when (activeTab.viewport.preset) {
                        BrowserViewportPreset.RESPONSIVE -> BrowserViewportPreset.MOBILE
                        BrowserViewportPreset.MOBILE -> BrowserViewportPreset.TABLET
                        BrowserViewportPreset.TABLET -> BrowserViewportPreset.DESKTOP
                        else -> BrowserViewportPreset.RESPONSIVE
                    }
                    scope.launch { engine.setViewport(projectId, next, landscape = activeTab.viewport.landscape, tabId = activeTab.tabId) }
                },
                leadingIcon = { Icon(Icons.Default.Devices, null, Modifier.size(14.dp)) },
                label = { Text(activeTab.viewport.preset.label, fontSize = 11.sp) },
            )
            if (activeTab.viewport.preset != BrowserViewportPreset.RESPONSIVE) {
                IconButton(
                    onClick = {
                        scope.launch {
                            engine.setViewport(
                                projectId,
                                activeTab.viewport.preset,
                                landscape = !activeTab.viewport.landscape,
                                tabId = activeTab.tabId,
                            )
                        }
                    },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(Icons.Default.ScreenRotation, null, Modifier.size(15.dp))
                }
            }
            FilterChip(
                selected = false,
                onClick = {
                    scope.launch {
                        val shot = engine.screenshot(projectId, tabId = activeTab.tabId)
                        statusNotice = if (shot != null) "Screenshot: ${shot.fileName} (${shot.widthPx}x${shot.heightPx})" else "Screenshot unavailable"
                    }
                },
                leadingIcon = { Icon(Icons.Default.CameraAlt, null, Modifier.size(14.dp)) },
                label = { Text(stringResource(R.string.browser_screenshot), fontSize = 11.sp) },
            )
            FilterChip(
                selected = devToolsPanel != BrowserDevToolsPanel.NONE,
                onClick = {
                    devToolsPanel = if (devToolsPanel == BrowserDevToolsPanel.NONE) BrowserDevToolsPanel.CONSOLE else BrowserDevToolsPanel.NONE
                },
                leadingIcon = { Icon(Icons.Default.BugReport, null, Modifier.size(14.dp)) },
                label = {
                    val errCount = consoleLogs.count { it.level.equals("error", ignoreCase = true) }
                    Text(if (errCount > 0) "DevTools ($errCount)" else "DevTools", fontSize = 11.sp)
                },
            )
            // Element picker: tap any element on the real page to describe it for the agent.
            FilterChip(
                selected = pickerActive,
                onClick = {
                    if (pickerActive) {
                        pickerActive = false
                    } else {
                        pickedElement = null
                        pickerActive = true
                        statusNotice = context.getString(R.string.browser_picker_hint)
                    }
                },
                leadingIcon = { Icon(Icons.Default.TouchApp, null, Modifier.size(14.dp)) },
                label = { Text(stringResource(R.string.browser_element_picker), fontSize = 11.sp) },
            )
            // Watch AI: jump straight to the live agent activity while it uses the browser.
            if (isAgentControlling || isAgentRunning) {
                FilterChip(
                    selected = devToolsPanel == BrowserDevToolsPanel.ACTIVITY,
                    onClick = {
                        devToolsPanel = BrowserDevToolsPanel.ACTIVITY
                        statusNotice = agentStatusText ?: context.getString(R.string.browser_ai_active)
                    },
                    leadingIcon = { Icon(Icons.Default.Visibility, null, Modifier.size(14.dp)) },
                    label = { Text(stringResource(R.string.browser_watch_ai), fontSize = 11.sp) },
                )
            }
            // Stop Agent: end the run from here; the browser session is kept for the next run.
            if (isAgentRunning && onStop != null) {
                FilterChip(
                    selected = false,
                    onClick = { onStop.invoke() },
                    leadingIcon = { Icon(Icons.Default.Stop, null, Modifier.size(14.dp)) },
                    label = { Text(stringResource(R.string.browser_stop_agent), fontSize = 11.sp) },
                )
            }
            IconButton(
                onClick = {
                    val url = activeTab.url.ifBlank { "https://duckduckgo.com/" }
                    BrowserCustomTabsLauncher.launch(context, url)
                },
                modifier = Modifier.size(28.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = stringResource(R.string.browser_open_external), modifier = Modifier.size(16.dp))
            }
            IconButton(
                onClick = {
                    scope.launch {
                        engine.clearCookiesAndSiteData(projectId)
                        statusNotice = context.getString(R.string.browser_data_cleared)
                    }
                },
                modifier = Modifier.size(28.dp),
            ) {
                Icon(Icons.Default.DeleteSweep, contentDescription = stringResource(R.string.browser_clear_data), modifier = Modifier.size(16.dp))
            }
        }

        if (statusNotice != null) {
            Text(
                text = statusNotice.orEmpty(),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Element picked from the live page: show exactly what was captured and hand it to the AI.
        pickedElement?.let { element ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                shape = RoundedCornerShape(10.dp),
            ) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.browser_element_selected),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = OrqenEmerald,
                    )
                    Text(
                        text = "selector: ${element.selector.ifBlank { "(unknown)" }}",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "css: ${element.css}",
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = element.html.take(300),
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            onSend?.invoke(pickedElementPrompt(element, activeTab.url))
                            statusNotice = context.getString(R.string.browser_sent_to_ai)
                        }) {
                            Text(stringResource(R.string.browser_send_to_ai), fontSize = 11.sp)
                        }
                        TextButton(onClick = {
                            scope.launch {
                                val shot = engine.screenshot(projectId, tabId = activeTab.tabId)
                                statusNotice = if (shot != null) {
                                    "Screenshot: ${shot.fileName} (${shot.widthPx}x${shot.heightPx})"
                                } else {
                                    "Screenshot unavailable"
                                }
                            }
                        }) {
                            Text(stringResource(R.string.browser_screenshot), fontSize = 11.sp)
                        }
                        TextButton(onClick = { pickedElement = null }) {
                            Text(stringResource(R.string.close), fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        if (activeTab.isLoading) {
            if (activeTab.progress in 1..99) {
                LinearProgressIndicator(progress = { activeTab.progress / 100f }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        // Main WebView Surface
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // The WebView is ALWAYS composed, even for an empty tab. Previously it only existed
            // once `url` was non-blank, so the very first navigation created it without an
            // Activity context (the engine had to fall back to the application context) and the
            // Activity-aware creation path was effectively dead code.
            // Re-create the AndroidView when the renderer died (rendererGeneration changes), so
            // a crashed page is replaced by a fresh renderer instead of a dead black surface.
            key(BrowserRetentionPolicy.compositionKey(activeTab)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val webView = engine.obtainWebView(
                            projectId,
                            activeTab.tabId,
                            contextForCustomTabs = ctx,
                        )
                        // After a renderer restart the WebView is brand new; put the tab's URL
                        // back so the user does not have to navigate again.
                        engine.restoreUrl(activeTab.tabId, activeTab.url)
                        webView
                    },
                    update = { webView ->
                        // Compose may re-attach a retained WebView after a tab switch or a
                        // recomposition; resuming its renderer keeps the page painted.
                        engine.resumeRendering(webView)
                    },
                )
            }
            if (activeTab.url.isBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Default.Language,
                        contentDescription = null,
                        tint = OrqenEmerald,
                        modifier = Modifier.size(36.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.browser_empty_title),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.browser_empty_subtitle),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // A themed backdrop + progress indicator means a slow or failing navigation never
            // looks like an unexplained black screen.
            if (activeTab.isLoading && activeTab.progress in 0..99) {
                Box(
                    modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(alpha = 0.65f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = OrqenEmerald)
                }
            }
            activeTab.lastError?.takeIf { activeTab.url.isNotBlank() }?.let { error ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.95f),
                    modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = error,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(onClick = {
                            scope.launch { engine.reload(projectId, activeTab.tabId) }
                        }) {
                            Text(stringResource(R.string.browser_retry), fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // Integrated Developer Tools Panel (Console / Network / DOM / AI Activity / Bookmarks)
        if (devToolsPanel != BrowserDevToolsPanel.NONE) {
            HorizontalDivider()
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf(
                            BrowserDevToolsPanel.CONSOLE to "Console (${consoleLogs.size})",
                            BrowserDevToolsPanel.NETWORK to "Network (${networkLogs.size})",
                            BrowserDevToolsPanel.DOM to "DOM",
                            BrowserDevToolsPanel.RUNTIME to "Runtime",
                            BrowserDevToolsPanel.ACTIVITY to "AI Activity (${activityLogs.count { it.projectId == projectId }})",
                            BrowserDevToolsPanel.BOOKMARKS to "Bookmarks",
                        ).forEach { (panel, title) ->
                            FilterChip(
                                selected = devToolsPanel == panel,
                                onClick = {
                                    devToolsPanel = panel
                                    if (panel == BrowserDevToolsPanel.DOM) {
                                        scope.launch { domInspectResult = engine.domInspect(projectId, "body", activeTab.tabId) }
                                    }
                                    if (panel == BrowserDevToolsPanel.RUNTIME) {
                                        runtimeDiagnosticsText = diagnosticsFormatter.formatDiagnostics(
                                            engine.runtimeDiagnostics(projectId, activeTab.tabId),
                                        )
                                    }
                                },
                                label = { Text(title, fontSize = 10.sp) },
                            )
                        }
                    }
                    HorizontalDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        when (devToolsPanel) {
                            BrowserDevToolsPanel.CONSOLE -> {
                                if (consoleLogs.isEmpty()) {
                                    Text("No console logs yet.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    consoleLogs.takeLast(50).reversed().forEach { log ->
                                        val tint = when (log.level.lowercase()) {
                                            "error" -> OrqenBuildRed
                                            "warning" -> OrqenBuildOrange
                                            else -> MaterialTheme.colorScheme.onSurface
                                        }
                                        Text(
                                            text = "[${log.level}] ${log.message}",
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = tint,
                                        )
                                    }
                                }
                            }
                            BrowserDevToolsPanel.NETWORK -> {
                                Text(
                                    text = "WebView resource & HTTP error monitor (JS fetch/XHR bodies are not intercepted directly).",
                                    fontSize = 9.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                networkLogs.takeLast(50).reversed().forEach { req ->
                                    Text(
                                        text = "${req.method} ${req.statusCode ?: "-"} ${req.url}${req.errorDetail?.let { " [$it]" }.orEmpty()}",
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (req.isError) OrqenBuildRed else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            BrowserDevToolsPanel.DOM -> {
                                Text(
                                    text = domInspectResult.ifBlank { "Tap DOM to inspect document body." },
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            BrowserDevToolsPanel.RUNTIME -> {
                                TextButton(onClick = {
                                    runtimeDiagnosticsText = diagnosticsFormatter.formatDiagnostics(
                                        engine.runtimeDiagnostics(projectId, activeTab.tabId),
                                    )
                                }) {
                                    Text(stringResource(R.string.refresh), fontSize = 10.sp)
                                }
                                Text(
                                    text = runtimeDiagnosticsText.ifBlank {
                                        diagnosticsFormatter.formatDiagnostics(
                                            engine.runtimeDiagnostics(projectId, activeTab.tabId),
                                        )
                                    },
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            BrowserDevToolsPanel.ACTIVITY -> {
                                val projActivity = activityLogs.filter { it.projectId == projectId }
                                if (projActivity.isEmpty()) {
                                    Text("No browser activity recorded for this project yet.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    projActivity.take(40).forEach { ev ->
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                if (ev.ok) Icons.Filled.Check else Icons.Filled.Close,
                                                contentDescription = null,
                                                tint = if (ev.ok) OrqenEmerald else OrqenBuildRed,
                                                modifier = Modifier.size(11.dp),
                                            )
                                            Spacer(Modifier.size(4.dp))
                                            Text(
                                                text = "${ev.action}: ${ev.detail}",
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = if (ev.ok) MaterialTheme.colorScheme.onSurface else OrqenBuildRed,
                                            )
                                        }
                                    }
                                }
                            }
                            BrowserDevToolsPanel.BOOKMARKS -> {
                                val projBookmarks = bookmarks.filter { it.projectId == projectId }
                                if (projBookmarks.isEmpty()) {
                                    Text("No bookmarks yet.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    projBookmarks.forEach { bm ->
                                        Text(
                                            text = "• ${bm.title} — ${bm.url}",
                                            fontSize = 11.sp,
                                            color = OrqenEmerald,
                                            modifier = Modifier.clickable {
                                                scope.launch { engine.navigate(projectId, bm.url, activeTab.tabId) }
                                            },
                                        )
                                    }
                                }
                            }
                            BrowserDevToolsPanel.NONE -> Unit
                        }
                    }
                }
            }
        }
    }
}

/**
 * Installs a capturing click listener that reports the tapped element.
 *
 * It is deliberately one-shot: after the first pick it removes itself, so normal page
 * interaction is restored immediately. It never calls `preventDefault` on navigation once
 * removed and never inspects form values.
 */
private const val PICKER_INSTALL_JS = """
(function() {
  window.__orqenPick = null;
  function cssEscape(value) {
    if (window.CSS && CSS.escape) { try { return CSS.escape(value); } catch (e) {} }
    return String(value).replace(/([^a-zA-Z0-9_-])/g, '\\${'$'}1');
  }
  function buildSelector(el) {
    if (!el || el.nodeType !== 1) { return ''; }
    if (el.id) { return '#' + cssEscape(el.id); }
    var parts = [];
    var node = el;
    var depth = 0;
    while (node && node.nodeType === 1 && depth < 6) {
      var part = node.tagName.toLowerCase();
      var cls = (node.classList ? Array.prototype.slice.call(node.classList) : [])
        .filter(function(c) { return c.indexOf('orqen') !== 0; });
      if (cls.length) { part += '.' + cls.map(cssEscape).join('.'); }
      var parent = node.parentElement;
      if (parent) {
        var sameTag = Array.prototype.filter.call(parent.children, function(c) { return c.tagName === node.tagName; });
        if (sameTag.length > 1) { part += ':nth-of-type(' + (sameTag.indexOf(node) + 1) + ')'; }
      }
      parts.unshift(part);
      node = parent;
      depth++;
      if (node && node.id) { parts.unshift('#' + cssEscape(node.id)); break; }
    }
    return parts.join(' > ');
  }
  function onClick(event) {
    event.preventDefault();
    event.stopPropagation();
    var el = event.target;
    var cs = window.getComputedStyle(el);
    var rect = el.getBoundingClientRect();
    window.__orqenPick = {
      selector: buildSelector(el),
      tag: el.tagName.toLowerCase(),
      classes: (el.className && el.className.toString) ? el.className.toString() : '',
      text: (el.innerText || el.textContent || '').trim().slice(0, 300),
      html: (el.outerHTML || '').slice(0, 3000),
      css: 'display=' + cs.display + '; position=' + cs.position + '; color=' + cs.color +
           '; background=' + cs.backgroundColor + '; font-size=' + cs.fontSize +
           '; margin=' + cs.margin + '; padding=' + cs.padding +
           '; box=' + Math.round(rect.width) + 'x' + Math.round(rect.height)
    };
    document.removeEventListener('click', onClick, true);
    return false;
  }
  if (window.__orqenPickerHandler) {
    document.removeEventListener('click', window.__orqenPickerHandler, true);
  }
  window.__orqenPickerHandler = onClick;
  document.addEventListener('click', onClick, true);
})();
"""
