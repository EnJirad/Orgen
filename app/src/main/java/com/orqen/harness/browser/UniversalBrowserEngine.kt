package com.orqen.harness.browser

/*
 * Universal AI Browser Engine for Orqen.
 *
 * Portions of the DOM indexing, element interaction, console capture, and
 * screenshot architecture are adapted from AndroidHarness
 * (https://github.com/Sanuu7/AndroidHarness), MIT License — Copyright (c) 2026 Sanuu7.
 */

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.http.SslError
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Shared process-scoped Universal Browser Engine used by:
 * - All projects (isolated per `projectId`)
 * - All chat sessions and all AI providers (Claude Code, DeepSeek, Antigravity)
 * - Manual user browsing, local dev server previews, web research, and automated UI testing
 */
class UniversalBrowserEngine private constructor(
    private val appContext: Context,
) {
    private val opMutex = Mutex()
    private val webViews = ConcurrentHashMap<String, WebView>()
    private val workspaceRoots = ConcurrentHashMap<String, File>()
    private val activeTabByProject = ConcurrentHashMap<String, String>()
    private val pageLoadWaiters = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    /**
     * Remembers which pages were open so a process restart restores them instead of dropping the
     * user (and the agent) back to a blank tab.
     *
     * Only page identity is stored; cookies and DOM/local/session storage remain inside the
     * WebView profile, so no credential ever leaves the browser.
     */
    private val sessionStore = BrowserSessionStore(File(appContext.filesDir, "browser-session.json"))
    private val sessionWriter = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "orqen-browser-session").apply { isDaemon = true }
    }

    private val _tabs = MutableStateFlow<List<BrowserTabState>>(emptyList())
    val tabs: StateFlow<List<BrowserTabState>> = _tabs.asStateFlow()

    private val _consoleLogs = MutableStateFlow<List<BrowserConsoleEntry>>(emptyList())
    val consoleLogs: StateFlow<List<BrowserConsoleEntry>> = _consoleLogs.asStateFlow()

    private val _networkLogs = MutableStateFlow<List<BrowserNetworkEntry>>(emptyList())
    val networkLogs: StateFlow<List<BrowserNetworkEntry>> = _networkLogs.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<BrowserBookmark>>(emptyList())
    val bookmarks: StateFlow<List<BrowserBookmark>> = _bookmarks.asStateFlow()

    private val _history = MutableStateFlow<List<BrowserHistoryEntry>>(emptyList())
    val history: StateFlow<List<BrowserHistoryEntry>> = _history.asStateFlow()

    private val _activity = MutableStateFlow<List<BrowserActivityEvent>>(emptyList())
    val activity: StateFlow<List<BrowserActivityEvent>> = _activity.asStateFlow()

    private val _isAgentControlling = MutableStateFlow(false)
    val isAgentControlling: StateFlow<Boolean> = _isAgentControlling.asStateFlow()

    private val _agentStatusText = MutableStateFlow<String?>(null)
    val agentStatusText: StateFlow<String?> = _agentStatusText.asStateFlow()

    private val _usageMetrics = MutableStateFlow(BrowserUsageMetrics())
    val usageMetrics: StateFlow<BrowserUsageMetrics> = _usageMetrics.asStateFlow()

    @Volatile
    private var currentActiveProjectId: String = DEFAULT_PROJECT_ID

    init {
        restoreSession()
    }

    fun bindProjectWorkspace(projectId: String, workspaceRoot: File?) {
        currentActiveProjectId = projectId
        if (workspaceRoot != null) {
            workspaceRoots[projectId] = workspaceRoot
        }
        ensureActiveTab(projectId)
    }

    fun activeProjectId(): String = currentActiveProjectId

    fun workspaceRootFor(projectId: String): File? = workspaceRoots[projectId]

    fun tabsForProject(projectId: String): List<BrowserTabState> =
        _tabs.value.filter { it.projectId == projectId }

    fun activeTabIdForProject(projectId: String): String {
        return ensureActiveTab(projectId).tabId
    }

    fun activeTabForProject(projectId: String): BrowserTabState =
        ensureActiveTab(projectId)

    fun ensureActiveTab(projectId: String, sessionId: String = ""): BrowserTabState {
        val existingId = activeTabByProject[projectId]
        val existing = existingId?.let { id -> _tabs.value.firstOrNull { it.tabId == id && it.projectId == projectId } }
        if (existing != null) return existing
        val firstProjectTab = _tabs.value.firstOrNull { it.projectId == projectId }
        if (firstProjectTab != null) {
            activeTabByProject[projectId] = firstProjectTab.tabId
            return firstProjectTab
        }
        val created = BrowserTabState(projectId = projectId, sessionId = sessionId)
        _tabs.update { it + created }
        activeTabByProject[projectId] = created.tabId
        persistSession()
        return created
    }

    fun openTab(projectId: String, url: String = "", sessionId: String = ""): BrowserTabState {
        val tab = BrowserTabState(projectId = projectId, sessionId = sessionId, url = url)
        _tabs.update { it + tab }
        activeTabByProject[projectId] = tab.tabId
        persistSession()
        recordActivity(projectId, tab.tabId, "browser_open", url.ifBlank { "New Tab" }, ok = true)
        return tab
    }

    fun switchTab(projectId: String, tabId: String): BrowserTabState? {
        val target = _tabs.value.firstOrNull { it.projectId == projectId && it.tabId == tabId } ?: return null
        activeTabByProject[projectId] = target.tabId
        persistSession()
        recordActivity(projectId, target.tabId, "browser_switch_tab", target.title.ifBlank { target.url }, ok = true)
        return target
    }

    /**
     * Closes a tab under the same lock every navigation uses.
     *
     * Without the lock a navigation that had already resolved the tab could recreate a brand-new
     * WebView for an id that no longer exists (an orphan view that never gets destroyed), and the
     * pending navigation waited out its full timeout because nothing completed its waiter.
     */
    suspend fun closeTab(projectId: String, tabId: String): Boolean = opMutex.withLock {
        withContext(Dispatchers.Main) {
            val removed = _tabs.value.any { it.projectId == projectId && it.tabId == tabId }
            if (!removed) return@withContext false
            // Release anyone waiting on this tab's navigation before the view disappears.
            pageLoadWaiters.remove(tabId)?.complete(Unit)
            // A closed tab is the one case that releases the retained WebView; hiding the browser
            // surface does not (see BrowserRetentionPolicy).
            val retention = BrowserRetentionPolicy.retention(
                BrowserSurfaceVisibility.OFFSCREEN,
                tabOpen = false,
            )
            if (!retention.keepWebView) {
                webViews.remove(tabId)?.apply {
                    (parent as? ViewGroup)?.removeView(this)
                    stopLoading()
                    destroy()
                }
            }
            _tabs.update { list -> list.filterNot { it.tabId == tabId } }
            if (activeTabByProject[projectId] == tabId) {
                val next = _tabs.value.firstOrNull { it.projectId == projectId }
                if (next != null) {
                    activeTabByProject[projectId] = next.tabId
                } else {
                    activeTabByProject.remove(projectId)
                }
            }
            persistSession()
            recordActivity(projectId, tabId, "browser_close", "Closed tab", ok = true)
            true
        }
    }

    fun toggleBookmark(projectId: String, title: String, url: String) {
        if (url.isBlank()) return
        val existing = _bookmarks.value.firstOrNull { it.projectId == projectId && it.url == url }
        if (existing != null) {
            _bookmarks.update { it.filterNot { b -> b.id == existing.id } }
        } else {
            _bookmarks.update {
                (listOf(BrowserBookmark(projectId = projectId, title = title.ifBlank { url }, url = url)) + it).take(100)
            }
        }
    }

    fun setAgentActivityStatus(controlling: Boolean, statusText: String? = null) {
        _isAgentControlling.value = controlling
        _agentStatusText.value = if (controlling) statusText else null
    }

    fun recordUsage(estimatedTokens: Long = 0L, rawChars: Long = 0L, sentChars: Long = 0L, screenshot: Boolean = false) {
        _usageMetrics.update {
            it.copy(
                toolCalls = it.toolCalls + 1,
                screenshotsCaptured = it.screenshotsCaptured + if (screenshot) 1 else 0,
                estimatedContextTokens = it.estimatedContextTokens + estimatedTokens,
                rawCharsExtracted = it.rawCharsExtracted + rawChars,
                deduplicatedCharsSent = it.deduplicatedCharsSent + sentChars,
            )
        }
    }

    /**
     * Obtains (or creates) the retained [WebView] for [tabId] on the main thread.
     *
     * This is the *attachment* entry point used by Compose `AndroidView`: a retained view is
     * detached from whatever parent it had so it can be re-attached without losing page state,
     * scroll position or cookies. Every non-UI operation must use [webViewForOperation] instead,
     * because detaching the live view is exactly what made the browser paint an empty black
     * surface after a navigation.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun obtainWebView(projectId: String, tabId: String, contextForCustomTabs: Context? = null): WebView {
        val existing = webViews[tabId]
        if (existing != null) {
            (existing.parent as? ViewGroup)?.removeView(existing)
            resumeRendering(existing)
            return existing
        }
        return createWebView(projectId, tabId, contextForCustomTabs)
    }

    /**
     * Returns the retained [WebView] for a headless operation without detaching it.
     *
     * Navigate/back/forward/reload/snapshot/screenshot all used to call [obtainWebView], which
     * removed the view from its `ViewGroup`. Compose then kept a reference to a view that was no
     * longer in the window, so nothing was drawn and the browser looked black while the page had
     * actually loaded. Loading a URL works on an already attached view, so these operations must
     * never steal it.
     */
    private fun webViewForOperation(
        projectId: String,
        tabId: String,
        contextForCustomTabs: Context? = null,
    ): WebView = webViews[tabId] ?: createWebView(projectId, tabId, contextForCustomTabs)

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(
        projectId: String,
        tabId: String,
        contextForCustomTabs: Context? = null,
    ): WebView {
        val pathHandler = WorkspacePathHandler { workspaceRoots[projectId] }
        // A WebView created with the plain application context has no window theme and can paint
        // an empty black surface on several Android builds. Always prefer the Activity context
        // supplied by Compose, and fall back to the application context only for headless tooling.
        val creationContext = resolveWindowContext(contextForCustomTabs ?: appContext)
        val wv = WebView(creationContext).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            // Never leave the surface unpainted: the page itself draws over this colour, so a slow
            // or blocked navigation shows a themed backdrop instead of a black rectangle.
            setBackgroundColor(android.graphics.Color.WHITE)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = false
                loadWithOverviewMode = true
                useWideViewPort = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    updateTab(tabId) {
                        it.copy(progress = newProgress, isLoading = newProgress in 1..99)
                    }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        updateTab(tabId) { it.copy(title = title) }
                    }
                }

                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    if (consoleMessage != null) {
                        val level = consoleMessage.messageLevel()?.name?.lowercase() ?: "log"
                        val entry = BrowserConsoleEntry(
                            level = level,
                            message = BrowserSecurityPolicy.redactSecrets(consoleMessage.message().orEmpty()),
                            source = consoleMessage.sourceId().orEmpty(),
                            line = consoleMessage.lineNumber(),
                            url = viewUrl(tabId),
                        )
                        _consoleLogs.update { (it + entry).takeLast(MAX_LOG_ENTRIES) }
                    }
                    return false
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?,
                ): Boolean {
                    val hostView = view ?: return false
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val popupWebView = WebView(hostView.context).apply {
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                popup: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val popupUrl = request?.url?.toString().orEmpty()
                                when (BrowserSecurityPolicy.decideNavigation(popupUrl)) {
                                    BrowserNavigationDecision.ALLOW_IN_WEBVIEW -> hostView.loadUrl(popupUrl)
                                    BrowserNavigationDecision.OPEN_IN_CUSTOM_TAB -> {
                                        BrowserCustomTabsLauncher.launch(contextForCustomTabs ?: appContext, popupUrl)
                                    }
                                    BrowserNavigationDecision.BLOCK -> Unit
                                }
                                popup?.destroy()
                                return true
                            }
                        }
                    }
                    transport.webView = popupWebView
                    resultMsg.sendToTarget()
                    return true
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    val uri = request?.url
                    if (uri != null) {
                        val urlStr = uri.toString()
                        val entry = BrowserNetworkEntry(
                            url = BrowserSecurityPolicy.redactSecrets(urlStr),
                            method = request.method ?: "GET",
                            isMainFrame = request.isForMainFrame,
                        )
                        _networkLogs.update { (it + entry).takeLast(MAX_LOG_ENTRIES) }
                    }
                    return pathHandler.intercept(uri)
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val target = request?.url?.toString() ?: return false
                    return when (BrowserSecurityPolicy.decideNavigation(target)) {
                        BrowserNavigationDecision.ALLOW_IN_WEBVIEW -> false
                        BrowserNavigationDecision.OPEN_IN_CUSTOM_TAB -> {
                            BrowserCustomTabsLauncher.launch(contextForCustomTabs ?: appContext, target)
                            true
                        }
                        BrowserNavigationDecision.BLOCK -> true
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    updateTab(tabId) {
                        it.copy(
                            url = url ?: it.url,
                            isLoading = true,
                            progress = 10,
                            lastError = null,
                            canGoBack = view?.canGoBack() == true,
                            canGoForward = view?.canGoForward() == true,
                            updatedAtMillis = System.currentTimeMillis(),
                        )
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    runCatching { CookieManager.getInstance().flush() }
                    val finalUrl = url ?: view?.url.orEmpty()
                    val finalTitle = view?.title?.takeIf { it.isNotBlank() } ?: finalUrl.ifBlank { "Tab" }
                    updateTab(tabId) {
                        it.copy(
                            url = finalUrl,
                            title = finalTitle,
                            isLoading = false,
                            progress = 100,
                            canGoBack = view?.canGoBack() == true,
                            canGoForward = view?.canGoForward() == true,
                            updatedAtMillis = System.currentTimeMillis(),
                        )
                    }
                    if (finalUrl.isNotBlank() && finalUrl != "about:blank") {
                        _history.update {
                            (listOf(BrowserHistoryEntry(projectId = projectId, title = finalTitle, url = finalUrl)) + it).take(200)
                        }
                    }
                    pageLoadWaiters.remove(tabId)?.complete(Unit)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    val urlStr = request?.url?.toString().orEmpty()
                    val desc = error?.description?.toString() ?: "Network error"
                    _networkLogs.update {
                        (it + BrowserNetworkEntry(
                            url = BrowserSecurityPolicy.redactSecrets(urlStr),
                            method = request?.method ?: "GET",
                            isMainFrame = request?.isForMainFrame == true,
                            isError = true,
                            errorDetail = desc,
                        )).takeLast(MAX_LOG_ENTRIES)
                    }
                    if (request?.isForMainFrame == true) {
                        updateTab(tabId) { it.copy(isLoading = false, lastError = desc) }
                        pageLoadWaiters.remove(tabId)?.complete(Unit)
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?,
                ) {
                    if (errorResponse == null) return
                    val urlStr = request?.url?.toString().orEmpty()
                    val code = errorResponse.statusCode
                    _networkLogs.update {
                        (it + BrowserNetworkEntry(
                            url = BrowserSecurityPolicy.redactSecrets(urlStr),
                            method = request?.method ?: "GET",
                            statusCode = code,
                            mimeType = errorResponse.mimeType.orEmpty(),
                            isMainFrame = request?.isForMainFrame == true,
                            isError = code >= 400,
                            errorDetail = if (code >= 400) "HTTP $code" else null,
                        )).takeLast(MAX_LOG_ENTRIES)
                    }
                    if (request?.isForMainFrame == true && code >= 400) {
                        updateTab(tabId) { it.copy(lastError = "HTTP $code") }
                    }
                }

                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?,
                ) {
                    // Strictly NEVER bypass TLS certificate validation.
                    handler?.cancel()
                    updateTab(tabId) { it.copy(isLoading = false, lastError = "SSL certificate verification failed") }
                    pageLoadWaiters.remove(tabId)?.complete(Unit)
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?,
                ): Boolean {
                    // The WebView renderer was reclaimed (usually out of memory). Returning false
                    // here kills the whole app; dropping the dead view instead lets the UI rebuild
                    // a fresh renderer for the same tab and reload its URL.
                    val dead = view ?: return true
                    rendererCrashed(
                        tabId = tabId,
                        view = dead,
                        outOfMemory = detail?.didCrash() == false,
                    )
                    return true
                }
            }
        }
        webViews[tabId] = wv
        return wv
    }

    fun detachWebView(tabId: String) {
        runCatching { CookieManager.getInstance().flush() }
        webViews[tabId]?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
        }
    }

    /**
     * Drops a dead renderer so the next [obtainWebView] builds a fresh WebView for the same tab.
     *
     * [BrowserTabState.rendererGeneration] is bumped so Compose re-creates its `AndroidView`
     * (a `key` on the tab id alone would keep showing the destroyed view forever).
     */
    private fun rendererCrashed(tabId: String, view: WebView, outOfMemory: Boolean) {
        if (webViews[tabId] === view) webViews.remove(tabId)
        runCatching { (view.parent as? ViewGroup)?.removeView(view) }
        runCatching { view.destroy() }
        pageLoadWaiters.remove(tabId)?.complete(Unit)
        updateTab(tabId) { it.afterRendererCrash(outOfMemory) }
    }

    /**
     * Loads [url] into a WebView that was just recreated after a renderer crash. An attached page
     * that still has its own URL is left untouched, so this is safe to call from the UI factory.
     */
    fun restoreUrl(tabId: String, url: String) {
        if (url.isBlank()) return
        webViews[tabId]?.let { wv ->
            if (wv.url.isNullOrBlank()) runCatching { wv.loadUrl(url) }
        }
    }

    /**
     * Wakes a retained WebView back up after Compose re-attaches it.
     *
     * A detached WebView stops its renderer timers; without resuming them the view keeps showing
     * the last frame (or an empty black surface) even though the page is loaded.
     */
    fun resumeRendering(webView: WebView) {
        runCatching {
            webView.onResume()
            webView.resumeTimers()
            webView.invalidate()
        }
    }

    /** Resumes the retained WebView of [tabId] after it is attached to the window. */
    fun resumeWebView(tabId: String) {
        webViews[tabId]?.let(::resumeRendering)
    }

    /**
     * Stops painting an off screen page while keeping it fully usable.
     *
     * Only [WebView.onPause] is called — deliberately **not** `pauseTimers()`. `pauseTimers()`
     * suspends layout, parsing and JavaScript timers for every WebView in the process, which
     * stalls exactly the page the agent is driving after the user leaves the browser screen: a
     * `browser_wait_for` or an async form submit would hang until the UI came back. The price is
     * that a hidden page keeps running its scripts, which is what a shared session requires.
     */
    fun pauseWebView(tabId: String) {
        webViews[tabId]?.let { wv ->
            runCatching {
                wv.onPause()
            }
        }
    }

    /**
     * Switches every retained page between the visible and the offscreen surface without losing it.
     *
     * This is the mode switch behind "close the browser, keep the session": hiding the surface
     * destroys nothing, it only stops painting while the page, its cookies and its DOM stay exactly
     * as they were for the agent tools to keep using. Showing the surface resumes those same
     * WebViews instead of building new ones.
     */
    fun setSurfaceVisible(visible: Boolean) {
        val visibility = if (visible) {
            BrowserSurfaceVisibility.VISIBLE
        } else {
            BrowserSurfaceVisibility.OFFSCREEN
        }
        val action = BrowserRetentionPolicy.actionFor(visibility)
        webViews.keys.toList().forEach { tabId ->
            when (action) {
                BrowserRendererAction.RESUME -> resumeWebView(tabId)
                BrowserRendererAction.PAUSE -> pauseWebView(tabId)
            }
        }
    }

    /**
     * Walks [Context] wrappers up to the Activity so the WebView is themed like the window it is
     * drawn into. Falls back to the given context when no Activity is reachable.
     */
    private fun resolveWindowContext(context: Context): Context {
        var current: Context? = context
        while (current is android.content.ContextWrapper) {
            if (current is android.app.Activity) return current
            current = current.baseContext
        }
        return context
    }

    suspend fun navigate(
        projectId: String,
        rawInput: String,
        tabId: String? = null,
        timeoutMs: Long = 12_000L,
    ): BrowserPageSnapshot = opMutex.withLock {
        val tab = tabId?.let { id -> _tabs.value.firstOrNull { it.tabId == id } } ?: ensureActiveTab(projectId)
        val hasWorkspace = workspaceRoots[projectId] != null
        val targetUrl = BrowserSecurityPolicy.normalizeInputOrSearch(rawInput, hasWorkspace = hasWorkspace)
        if (BrowserSecurityPolicy.decideNavigation(targetUrl) == BrowserNavigationDecision.BLOCK) {
            recordActivity(projectId, tab.tabId, "browser_navigate", "Blocked: $targetUrl", ok = false)
            return BrowserPageSnapshot(tabId = tab.tabId, url = targetUrl, error = "Blocked unsafe or non-HTTPS URL: $targetUrl")
        }
        val waiter = CompletableDeferred<Unit>()
        pageLoadWaiters[tab.tabId] = waiter
        withContext(Dispatchers.Main) {
            val wv = webViewForOperation(projectId, tab.tabId)
            ensureLaidOut(wv, tab.viewport)
            wv.loadUrl(targetUrl)
        }
        val loadedInTime = withTimeoutOrNull(timeoutMs) { waiter.await() } != null
        pageLoadWaiters.remove(tab.tabId)
        if (!loadedInTime) {
            // A page routed to a Custom Tab or blocked by a popup never reports onPageFinished, so
            // the tab would otherwise keep its spinner and dimming overlay forever.
            updateTab(tab.tabId) { if (it.isLoading) it.copy(isLoading = false, progress = 0) else it }
        }
        delay(250)
        val snap = extractSnapshotInternal(projectId, tab.tabId)
        recordActivity(projectId, tab.tabId, "browser_navigate", snap.url.ifBlank { targetUrl }, ok = snap.error == null)
        snap
    }

    suspend fun back(projectId: String, tabId: String? = null): BrowserPageSnapshot = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        withContext(Dispatchers.Main) {
            val wv = webViewForOperation(projectId, tab.tabId)
            if (wv.canGoBack()) wv.goBack()
        }
        delay(350)
        extractSnapshotInternal(projectId, tab.tabId).also {
            recordActivity(projectId, tab.tabId, "browser_back", it.url, ok = true)
        }
    }

    suspend fun forward(projectId: String, tabId: String? = null): BrowserPageSnapshot = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        withContext(Dispatchers.Main) {
            val wv = webViewForOperation(projectId, tab.tabId)
            if (wv.canGoForward()) wv.goForward()
        }
        delay(350)
        extractSnapshotInternal(projectId, tab.tabId).also {
            recordActivity(projectId, tab.tabId, "browser_forward", it.url, ok = true)
        }
    }

    suspend fun reload(projectId: String, tabId: String? = null): BrowserPageSnapshot = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val waiter = CompletableDeferred<Unit>()
        pageLoadWaiters[tab.tabId] = waiter
        withContext(Dispatchers.Main) {
            webViewForOperation(projectId, tab.tabId).reload()
        }
        val reloadedInTime = withTimeoutOrNull(10_000L) { waiter.await() } != null
        pageLoadWaiters.remove(tab.tabId)
        if (!reloadedInTime) {
            updateTab(tab.tabId) { if (it.isLoading) it.copy(isLoading = false, progress = 0) else it }
        }
        delay(250)
        extractSnapshotInternal(projectId, tab.tabId).also {
            recordActivity(projectId, tab.tabId, "browser_reload", it.url, ok = it.error == null)
        }
    }

    suspend fun stopLoading(projectId: String, tabId: String? = null) = withContext(Dispatchers.Main) {
        val tab = resolveTab(projectId, tabId)
        webViews[tab.tabId]?.stopLoading()
        updateTab(tab.tabId) { it.copy(isLoading = false) }
    }

    suspend fun snapshot(projectId: String, tabId: String? = null): BrowserPageSnapshot = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        extractSnapshotInternal(projectId, tab.tabId).also {
            recordActivity(projectId, tab.tabId, "browser_snapshot", it.title.ifBlank { it.url }, ok = it.error == null)
        }
    }

    suspend fun click(projectId: String, elementId: Int? = null, selector: String? = null, tabId: String? = null): BrowserPageSnapshot = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val targetExpr = jsFindElementExpr(elementId, selector)
        val script = """
            (function() {
                var el = $targetExpr;
                if (!el) return JSON.stringify({ok:false, error:"Element not found"});
                el.scrollIntoView({block:"center", inline:"center", behavior:"instant"});
                var disabled = !!el.disabled;
                el.click();
                return JSON.stringify({ok:true, disabled:disabled, tag:el.tagName});
            })();
        """.trimIndent()
        val eval = evalRawJs(projectId, tab.tabId, script)
        delay(350)
        val snap = extractSnapshotInternal(projectId, tab.tabId)
        val ok = eval.ok && eval.value?.contains("\"ok\":true") == true
        recordActivity(projectId, tab.tabId, "browser_click", selector ?: "id=$elementId", ok = ok)
        if (!ok) snap.copy(error = eval.error ?: "Element not found (${selector ?: "id=$elementId"})") else snap
    }

    suspend fun type(
        projectId: String,
        text: String,
        elementId: Int? = null,
        selector: String? = null,
        clearFirst: Boolean = true,
        tabId: String? = null,
    ): BrowserPageSnapshot = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val targetExpr = jsFindElementExpr(elementId, selector)
        val jsonText = JSONObject.quote(text)
        val script = """
            (function() {
                var el = $targetExpr;
                if (!el) return JSON.stringify({ok:false, error:"Input element not found"});
                el.scrollIntoView({block:"center", behavior:"instant"});
                el.focus();
                var nextVal = ${if (clearFirst) jsonText else "(el.value || '') + $jsonText"};
                var proto = Object.getPrototypeOf(el);
                var desc = proto && Object.getOwnPropertyDescriptor(proto, 'value');
                if (desc && desc.set) { desc.set.call(el, nextVal); } else { el.value = nextVal; }
                el.dispatchEvent(new Event('input', {bubbles:true}));
                el.dispatchEvent(new Event('change', {bubbles:true}));
                return JSON.stringify({ok:true});
            })();
        """.trimIndent()
        val eval = evalRawJs(projectId, tab.tabId, script)
        delay(200)
        val snap = extractSnapshotInternal(projectId, tab.tabId)
        val ok = eval.ok && eval.value?.contains("\"ok\":true") == true
        recordActivity(projectId, tab.tabId, "browser_type", selector ?: "id=$elementId", ok = ok)
        if (!ok) snap.copy(error = eval.error ?: "Failed to type into element") else snap
    }

    suspend fun hover(projectId: String, elementId: Int? = null, selector: String? = null, tabId: String? = null): BrowserPageSnapshot = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val targetExpr = jsFindElementExpr(elementId, selector)
        val script = """
            (function() {
                var el = $targetExpr;
                if (!el) return JSON.stringify({ok:false});
                el.scrollIntoView({block:"center", behavior:"instant"});
                el.dispatchEvent(new MouseEvent('mouseover', {bubbles:true}));
                el.dispatchEvent(new MouseEvent('mouseenter', {bubbles:true}));
                return JSON.stringify({ok:true});
            })();
        """.trimIndent()
        val eval = evalRawJs(projectId, tab.tabId, script)
        delay(150)
        val ok = eval.ok && eval.value?.contains("\"ok\":true") == true
        recordActivity(projectId, tab.tabId, "browser_hover", selector ?: "id=$elementId", ok = ok)
        extractSnapshotInternal(projectId, tab.tabId)
    }

    suspend fun selectOption(projectId: String, value: String, elementId: Int? = null, selector: String? = null, tabId: String? = null): BrowserPageSnapshot = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val targetExpr = jsFindElementExpr(elementId, selector)
        val quoted = JSONObject.quote(value)
        val script = """
            (function() {
                var el = $targetExpr;
                if (!el) return JSON.stringify({ok:false});
                el.value = $quoted;
                el.dispatchEvent(new Event('change', {bubbles:true}));
                return JSON.stringify({ok:true, value:el.value});
            })();
        """.trimIndent()
        val eval = evalRawJs(projectId, tab.tabId, script)
        delay(150)
        val ok = eval.ok && eval.value?.contains("\"ok\":true") == true
        recordActivity(projectId, tab.tabId, "browser_select", "$value -> ${selector ?: "id=$elementId"}", ok = ok)
        extractSnapshotInternal(projectId, tab.tabId)
    }

    suspend fun pressKey(projectId: String, key: String, tabId: String? = null): BrowserPageSnapshot = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val quoted = JSONObject.quote(key)
        val script = """
            (function() {
                var el = document.activeElement || document.body;
                el.dispatchEvent(new KeyboardEvent('keydown', {key:$quoted, bubbles:true}));
                el.dispatchEvent(new KeyboardEvent('keyup', {key:$quoted, bubbles:true}));
                if ($quoted === 'Enter' && el.form) { el.form.requestSubmit ? el.form.requestSubmit() : el.form.submit(); }
                return JSON.stringify({ok:true});
            })();
        """.trimIndent()
        evalRawJs(projectId, tab.tabId, script)
        delay(250)
        recordActivity(projectId, tab.tabId, "browser_press_key", key, ok = true)
        extractSnapshotInternal(projectId, tab.tabId)
    }

    suspend fun scroll(projectId: String, direction: String = "down", amountPx: Int = 500, tabId: String? = null): BrowserPageSnapshot = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val dy = when (direction.lowercase()) {
            "up" -> -amountPx
            "top" -> -100_000
            "bottom" -> 100_000
            else -> amountPx
        }
        evalRawJs(projectId, tab.tabId, "window.scrollBy(0, $dy); window.scrollY;")
        delay(150)
        recordActivity(projectId, tab.tabId, "browser_scroll", "$direction ($amountPx px)", ok = true)
        extractSnapshotInternal(projectId, tab.tabId)
    }

    suspend fun findInPage(projectId: String, query: String, tabId: String? = null): List<String> = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val q = JSONObject.quote(query)
        val script = """
            (function() {
                var q = $q.toLowerCase();
                var text = (document.body && document.body.innerText) || '';
                var lines = text.split('\n').map(function(s){return s.trim();}).filter(function(s){return s && s.toLowerCase().indexOf(q) !== -1;});
                return JSON.stringify(lines.slice(0, 20));
            })();
        """.trimIndent()
        val eval = evalRawJs(projectId, tab.tabId, script)
        recordActivity(projectId, tab.tabId, "browser_find", query, ok = eval.ok)
        parseJsonStringList(eval.value)
    }

    suspend fun domInspect(projectId: String, selector: String = "body", tabId: String? = null): String = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val q = JSONObject.quote(selector.ifBlank { "body" })
        val script = """
            (function() {
                var el = document.querySelector($q);
                if (!el) return JSON.stringify({error:"Selector not found: " + $q});
                var rect = el.getBoundingClientRect();
                var cs = window.getComputedStyle(el);
                return JSON.stringify({
                    tag: el.tagName,
                    id: el.id || '',
                    classes: el.className || '',
                    rect: {x: Math.round(rect.x), y: Math.round(rect.y), w: Math.round(rect.width), h: Math.round(rect.height)},
                    styles: {display: cs.display, position: cs.position, color: cs.color, background: cs.backgroundColor, fontSize: cs.fontSize, overflowX: cs.overflowX},
                    outerHTML: (el.outerHTML || '').slice(0, 2000)
                });
            })();
        """.trimIndent()
        val eval = evalRawJs(projectId, tab.tabId, script)
        recordActivity(projectId, tab.tabId, "browser_dom_inspect", selector, ok = eval.ok)
        eval.value ?: eval.error ?: "{}"
    }

    suspend fun waitFor(projectId: String, condition: String, value: String, timeoutMs: Long = 5_000L, tabId: String? = null): BrowserPageSnapshot = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(200L, 20_000L)
        var matched = false
        while (System.currentTimeMillis() < deadline) {
            val checkScript = when (condition.lowercase()) {
                "selector" -> "!!document.querySelector(${JSONObject.quote(value)})"
                "text" -> "((document.body && document.body.innerText) || '').indexOf(${JSONObject.quote(value)}) !== -1"
                "url" -> "window.location.href.indexOf(${JSONObject.quote(value)}) !== -1"
                else -> "document.readyState === 'complete'"
            }
            val res = evalRawJs(projectId, tab.tabId, checkScript)
            if (res.value == "true") {
                matched = true
                break
            }
            delay(200)
        }
        recordActivity(projectId, tab.tabId, "browser_wait", "$condition=$value", ok = matched)
        val snap = extractSnapshotInternal(projectId, tab.tabId)
        if (!matched) snap.copy(error = "Timed out waiting for $condition='$value'") else snap
    }

    suspend fun evaluateJs(projectId: String, script: String, tabId: String? = null): BrowserEvalResult = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val res = evalRawJs(projectId, tab.tabId, script)
        recordActivity(projectId, tab.tabId, "browser_evaluate", script.take(60), ok = res.ok)
        res
    }

    suspend fun screenshot(projectId: String, outputDir: File? = null, tabId: String? = null): BrowserScreenshotResult? = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val dir = outputDir ?: File(appContext.cacheDir, "browser-screenshots/$projectId").apply { mkdirs() }
        val fileName = "shot-${System.currentTimeMillis()}.png"
        val outFile = File(dir, fileName)
        val result = withContext(Dispatchers.Main) {
            runCatching {
                val wv = webViewForOperation(projectId, tab.tabId)
                ensureLaidOut(wv, tab.viewport)
                val w = wv.width.coerceAtLeast(360).coerceAtMost(1440)
                val h = wv.height.coerceAtLeast(640).coerceAtMost(2400)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                // An ARGB bitmap starts fully transparent, so a view that cannot paint would be
                // saved as a "successful" black/transparent screenshot. Paint the page background
                // first and only then draw the view on top of it.
                canvas.drawColor(android.graphics.Color.WHITE)
                wv.draw(canvas)
                FileOutputStream(outFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 90, fos)
                }
                bitmap.recycle()
                BrowserScreenshotResult(
                    filePath = outFile.absolutePath,
                    fileName = fileName,
                    widthPx = w,
                    heightPx = h,
                    sizeBytes = outFile.length(),
                )
            }.getOrNull()
        }
        recordActivity(projectId, tab.tabId, "browser_screenshot", result?.fileName ?: "failed", ok = result != null)
        if (result != null) recordUsage(screenshot = true)
        result
    }

    suspend fun setViewport(
        projectId: String,
        preset: BrowserViewportPreset,
        widthDp: Int? = preset.widthDp,
        heightDp: Int? = preset.heightDp,
        landscape: Boolean = false,
        tabId: String? = null,
    ): BrowserTabState = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val config = BrowserViewportConfig(preset = preset, widthDp = widthDp, heightDp = heightDp, landscape = landscape)
        updateTab(tab.tabId) { it.copy(viewport = config) }
        withContext(Dispatchers.Main) {
            webViews[tab.tabId]?.let { ensureLaidOut(it, config) }
        }
        recordActivity(projectId, tab.tabId, "browser_resize", "${preset.label} ${config.effectiveWidthDp ?: "auto"}x${config.effectiveHeightDp ?: "auto"}", ok = true)
        resolveTab(projectId, tab.tabId)
    }

    fun getConsoleLogs(levelFilter: String? = null, clear: Boolean = false): List<BrowserConsoleEntry> {
        val all = _consoleLogs.value
        val filtered = if (levelFilter.isNullOrBlank()) all else all.filter { it.level.equals(levelFilter, ignoreCase = true) }
        if (clear) _consoleLogs.value = emptyList()
        return filtered
    }

    fun getNetworkLogs(errorsOnly: Boolean = false, clear: Boolean = false): List<BrowserNetworkEntry> {
        val all = _networkLogs.value
        val filtered = if (errorsOnly) all.filter { it.isError } else all
        if (clear) _networkLogs.value = emptyList()
        return filtered
    }

    /**
     * Returns the live DOM HTML of the page, or of one element when [selector] is given.
     *
     * Honest scope: this is the DOM exactly as the shared WebView currently holds it, truncated so
     * an enormous page cannot flood the model's context. It is a real DOM read, not a
     * DevTools-protocol dump.
     */
    suspend fun getPageDom(
        projectId: String,
        selector: String? = null,
        tabId: String? = null,
        maxChars: Int = 20_000,
    ): String = opMutex.withLock {
        val tab = resolveTab(projectId, tabId)
        val script = if (selector.isNullOrBlank()) {
            "document.documentElement ? document.documentElement.outerHTML : ''"
        } else {
            "(function(){var el=document.querySelector(${JSONObject.quote(selector)});return el?el.outerHTML:'';})()"
        }
        val eval = evalRawJs(projectId, tab.tabId, script)
        val label = selector?.takeIf { it.isNotBlank() } ?: "document"
        recordActivity(projectId, tab.tabId, "browser_get_dom", label, ok = eval.ok)
        val html = eval.value ?: eval.error ?: ""
        val budget = maxChars.coerceIn(1_000, 120_000)
        if (html.length > budget) html.take(budget) + "\n[... truncated at $budget chars]" else html
    }

    /** Opens [url] in the user's own browser (Custom Tabs) instead of this WebView. */
    fun openInExternalBrowser(projectId: String, url: String, tabId: String? = null): Boolean {
        val tab = resolveTab(projectId, tabId)
        val target = url.ifBlank { tab.url }
        if (target.isBlank()) return false
        val opened = BrowserCustomTabsLauncher.launch(appContext, target)
        recordActivity(projectId, tab.tabId, "browser_open_external", target, ok = opened)
        return opened
    }

    /**
     * Reports the measured health of the shared browser session.
     *
     * Only observable facts are included. Anything Android WebView cannot see is listed in
     * [BrowserRuntimeDiagnostics.limitations] rather than fabricated.
     */
    fun runtimeDiagnostics(projectId: String, tabId: String? = null): BrowserRuntimeDiagnostics {
        val tab = resolveTab(projectId, tabId)
        val console = _consoleLogs.value
        val network = _networkLogs.value
        val consoleErrors = console.filter { it.level.equals("error", ignoreCase = true) }
        val networkErrors = network.filter { it.isError }
        return BrowserRuntimeDiagnostics(
            tabId = tab.tabId,
            url = tab.url,
            title = tab.title,
            isLoading = tab.isLoading,
            progress = tab.progress,
            rendererGeneration = tab.rendererGeneration,
            retainedWebView = webViews.containsKey(tab.tabId),
            canGoBack = tab.canGoBack,
            canGoForward = tab.canGoForward,
            viewportLabel = "${tab.viewport.preset.label} ${tab.viewport.effectiveWidthDp ?: "auto"}x${tab.viewport.effectiveHeightDp ?: "auto"}",
            lastError = tab.lastError,
            tabsOpen = tabsForProject(projectId).size,
            agentControlling = _isAgentControlling.value,
            agentStatus = _agentStatusText.value,
            consoleEntries = console.size,
            consoleErrors = consoleErrors.size,
            networkEntries = network.size,
            networkErrors = networkErrors.size,
            consoleErrorSamples = consoleErrors.takeLast(8).map { it.message.take(240) },
            networkErrorSamples = networkErrors.takeLast(8).map { entry ->
                "${entry.method} ${entry.statusCode ?: "ERR"} ${entry.url}${entry.errorDetail?.let { " [$it]" }.orEmpty()}"
            },
            recentActivity = _activity.value
                .filter { it.projectId == projectId }
                .takeLast(10)
                .reversed()
                .map { "${it.action}: ${it.detail}" },
            usage = _usageMetrics.value,
            limitations = BROWSER_DIAGNOSTIC_LIMITATIONS,
        )
    }

    suspend fun clearCookiesAndSiteData(projectId: String) = withContext(Dispatchers.Main) {
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        }
        _consoleLogs.value = emptyList()
        _networkLogs.value = emptyList()
        recordActivity(projectId, "", "browser_clear_data", "Cleared cookies & site storage", ok = true)
    }

    private fun resolveTab(projectId: String, tabId: String?): BrowserTabState {
        return tabId?.let { id -> _tabs.value.firstOrNull { it.tabId == id } } ?: ensureActiveTab(projectId)
    }

    private fun viewUrl(tabId: String): String =
        _tabs.value.firstOrNull { it.tabId == tabId }?.url.orEmpty()

    private fun updateTab(tabId: String, transform: (BrowserTabState) -> BrowserTabState) {
        var changedPage = false
        _tabs.update { list ->
            list.map { tab ->
                if (tab.tabId != tabId) {
                    tab
                } else {
                    val next = transform(tab)
                    if (next.url != tab.url || next.title != tab.title) changedPage = true
                    next
                }
            }
        }
        // Progress ticks fire constantly; only a new page or title is worth a disk write.
        if (changedPage) persistSession()
    }

    /**
     * Recreates the tabs remembered by the last run.
     *
     * The WebViews themselves are rebuilt lazily on the next visit, and their cookies/DOM storage
     * are already on disk, so a restored tab resumes the same logged-in session.
     */
    private fun restoreSession() {
        val snapshot = sessionStore.load()
        if (snapshot.tabs.isEmpty()) return
        val existingIds = _tabs.value.mapTo(HashSet()) { it.tabId }
        val restored = snapshot.tabs
            .filter { it.url.isRestorableBrowserUrl() && it.tabId !in existingIds }
            .take(MAX_RESTORED_TABS)
        if (restored.isEmpty()) return
        _tabs.update { current -> current + restored }
        val restoredIds = restored.mapTo(HashSet()) { it.tabId }
        snapshot.activeTabByProject.forEach { (projectId, tabId) ->
            if (tabId in restoredIds && restored.any { it.projectId == projectId }) {
                activeTabByProject[projectId] = tabId
            }
        }
    }

    private fun persistSession() {
        val snapshot = BrowserSessionSnapshot(
            tabs = _tabs.value,
            activeTabByProject = activeTabByProject.toMap(),
        )
        runCatching { sessionWriter.execute { sessionStore.save(snapshot) } }
    }

    private fun recordActivity(projectId: String, tabId: String, action: String, detail: String, ok: Boolean) {
        val event = BrowserActivityEvent(
            projectId = projectId,
            tabId = tabId,
            action = action,
            detail = BrowserSecurityPolicy.redactSecrets(detail).take(220),
            ok = ok,
        )
        _activity.update { (listOf(event) + it).take(200) }
    }

    private fun ensureLaidOut(wv: WebView, viewport: BrowserViewportConfig) {
        val density = appContext.resources.displayMetrics.density
        val targetW = ((viewport.effectiveWidthDp ?: 412) * density).toInt().coerceIn(320, 1440)
        val targetH = ((viewport.effectiveHeightDp ?: 820) * density).toInt().coerceIn(480, 2200)
        if (wv.width <= 0 || wv.height <= 0 || viewport.preset != BrowserViewportPreset.RESPONSIVE) {
            wv.measure(
                View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(targetH, View.MeasureSpec.EXACTLY),
            )
            wv.layout(0, 0, targetW, targetH)
        }
    }

    private suspend fun evalRawJs(projectId: String, tabId: String, script: String): BrowserEvalResult {
        return withContext(Dispatchers.Main) {
            val wv = webViewForOperation(projectId, tabId)
            val deferred = CompletableDeferred<String?>()
            runCatching {
                wv.evaluateJavascript(script) { value -> deferred.complete(value) }
            }.onFailure { err ->
                return@withContext BrowserEvalResult(ok = false, error = err.message)
            }
            val raw = withTimeoutOrNull(8_000L) { deferred.await() }
                ?: return@withContext BrowserEvalResult(ok = false, error = "JavaScript evaluation timed out")
            BrowserEvalResult(ok = true, value = unquoteJsString(raw))
        }
    }

    private suspend fun extractSnapshotInternal(projectId: String, tabId: String): BrowserPageSnapshot {
        val tab = resolveTab(projectId, tabId)
        val eval = evalRawJs(projectId, tabId, DOM_SNAPSHOT_JS)
        val consoleErrors = _consoleLogs.value.count { it.level.equals("error", ignoreCase = true) }
        val networkErrors = _networkLogs.value.count { it.isError }
        if (!eval.ok || eval.value.isNullOrBlank()) {
            return BrowserPageSnapshot(
                tabId = tabId,
                url = tab.url,
                title = tab.title,
                error = eval.error ?: tab.lastError,
                consoleErrorCount = consoleErrors,
                networkErrorCount = networkErrors,
            )
        }
        return runCatching {
            val obj = JSONObject(eval.value)
            val elemsArr = obj.optJSONArray("elements") ?: JSONArray()
            val elements = buildList {
                for (i in 0 until elemsArr.length()) {
                    val e = elemsArr.optJSONObject(i) ?: continue
                    add(
                        BrowserElement(
                            id = e.optInt("id"),
                            tag = e.optString("tag"),
                            type = e.optString("type").ifBlank { null },
                            name = e.optString("name").ifBlank { null },
                            text = e.optString("text").ifBlank { null },
                            placeholder = e.optString("placeholder").ifBlank { null },
                            ariaLabel = e.optString("ariaLabel").ifBlank { null },
                            role = e.optString("role").ifBlank { null },
                            href = e.optString("href").ifBlank { null },
                            inViewport = e.optBoolean("inViewport", true),
                            disabled = e.optBoolean("disabled", false),
                        ),
                    )
                }
            }
            val linksArr = obj.optJSONArray("links") ?: JSONArray()
            val links = buildList {
                for (i in 0 until linksArr.length()) {
                    val l = linksArr.optJSONObject(i) ?: continue
                    add(BrowserLink(text = l.optString("text"), href = l.optString("href")))
                }
            }
            BrowserPageSnapshot(
                tabId = tabId,
                url = obj.optString("url").ifBlank { tab.url },
                title = obj.optString("title").ifBlank { tab.title },
                scrollY = obj.optInt("scrollY", 0),
                viewportWidth = obj.optInt("viewportW", 0),
                viewportHeight = obj.optInt("viewportH", 0),
                interactiveElements = elements,
                links = links,
                textSummary = obj.optString("text"),
                error = tab.lastError,
                consoleErrorCount = consoleErrors,
                networkErrorCount = networkErrors,
            )
        }.getOrElse {
            BrowserPageSnapshot(tabId = tabId, url = tab.url, title = tab.title, error = tab.lastError)
        }
    }

    private fun jsFindElementExpr(elementId: Int?, selector: String?): String = when {
        !selector.isNullOrBlank() -> "document.querySelector(${JSONObject.quote(selector)})"
        elementId != null -> "document.querySelector('[data-orqen-id=\"$elementId\"]')"
        else -> "null"
    }

    private fun unquoteJsString(raw: String): String {
        if (raw == "null") return ""
        return if (raw.startsWith("\"") && raw.endsWith("\"")) {
            runCatching { JSONObject("{\"v\":$raw}").getString("v") }.getOrDefault(raw)
        } else {
            raw
        }
    }

    private fun parseJsonStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }
        }.getOrDefault(emptyList())
    }

    companion object {
        const val DEFAULT_PROJECT_ID = "default"
        private const val MAX_LOG_ENTRIES = 250

        /**
         * What this browser honestly cannot observe on Android.
         *
         * Reported by `browser_runtime_diagnostics` so a model never mistakes an absent value for
         * a clean result, and never receives invented DevTools data.
         */
        private val BROWSER_DIAGNOSTIC_LIMITATIONS = listOf(
            "Android WebView does not expose the full Chrome DevTools Protocol.",
            "JS fetch/XHR response bodies are not intercepted; only resource-level HTTP status and errors are recorded.",
            "Cross-origin iframe internals and service-worker caches are not inspectable.",
            "Screenshot capture uses the WebView drawing surface, not a DevTools page capture.",
        )

        @Volatile
        private var instance: UniversalBrowserEngine? = null

        fun getInstance(context: Context): UniversalBrowserEngine =
            instance ?: synchronized(this) {
                instance ?: UniversalBrowserEngine(context.applicationContext).also { instance = it }
            }

        private val DOM_SNAPSHOT_JS = """
            (function() {
                var nodes = document.querySelectorAll('a,button,input,textarea,select,[role="button"],[role="link"],[tabindex]');
                var elements = [];
                var idCounter = 1;
                var vh = window.innerHeight || 800;
                var vw = window.innerWidth || 400;
                for (var i = 0; i < nodes.length && elements.length < 60; i++) {
                    var el = nodes[i];
                    var rect = el.getBoundingClientRect();
                    if (rect.width <= 0 && rect.height <= 0) continue;
                    var id = idCounter++;
                    el.setAttribute('data-orqen-id', String(id));
                    elements.push({
                        id: id,
                        tag: el.tagName.toLowerCase(),
                        type: el.getAttribute('type') || '',
                        name: el.getAttribute('name') || '',
                        text: (el.innerText || el.value || '').trim().slice(0, 80),
                        placeholder: el.getAttribute('placeholder') || '',
                        ariaLabel: el.getAttribute('aria-label') || '',
                        role: el.getAttribute('role') || '',
                        href: el.getAttribute('href') || '',
                        inViewport: rect.bottom >= 0 && rect.top <= vh && rect.right >= 0 && rect.left <= vw,
                        disabled: !!el.disabled
                    });
                }
                var linkNodes = document.querySelectorAll('a[href]');
                var links = [];
                for (var j = 0; j < linkNodes.length && links.length < 40; j++) {
                    var a = linkNodes[j];
                    if (a.href && a.href.indexOf('javascript:') !== 0) {
                        links.push({text: (a.innerText || '').trim().slice(0, 80), href: a.href});
                    }
                }
                var bodyText = (document.body && document.body.innerText) ? document.body.innerText.trim().slice(0, 5000) : '';
                return JSON.stringify({
                    url: window.location.href || '',
                    title: document.title || '',
                    scrollY: Math.round(window.scrollY || 0),
                    viewportW: vw,
                    viewportH: vh,
                    elements: elements,
                    links: links,
                    text: bodyText
                });
            })();
        """.trimIndent()
    }
}
