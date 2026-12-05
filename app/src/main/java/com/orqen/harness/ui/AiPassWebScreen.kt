package com.orqen.harness.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.view.ViewGroup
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
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.orqen.harness.R
import com.orqen.harness.aipass.AiPassBrowserSessionController
import com.orqen.harness.aipass.AiPassBrowserSessionState
import com.orqen.harness.aipass.AiPassCustomTabsLauncher
import com.orqen.harness.aipass.AiPassManualTransportHub
import com.orqen.harness.aipass.AiPassSessionBridgeDefaults
import com.orqen.harness.aipass.AiPassWebBridge

/**
 * Distinct page/session state for Embedded AiPASS WebView.
 * Strictly separates Website Loaded from Logged In and Verified Connected.
 */
enum class AiPassWebPageState {
    LOADING,
    WEBSITE_LOADED,
    LOGGED_IN_WEB,
    ERROR,
}

enum class AiPassWebNavigationAction {
    ALLOW_IN_WEBVIEW,
    OPEN_IN_SYSTEM_BROWSER,
    BLOCK_NON_HTTPS,
}

/** Pure, unit-testable URL/origin isolation policy for [AiPassWebScreen]. */
object AiPassWebNavigationPolicy {
    fun decide(url: String): AiPassWebNavigationAction {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return AiPassWebNavigationAction.BLOCK_NON_HTTPS
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "https") return AiPassWebNavigationAction.BLOCK_NON_HTTPS
        val host = uri.host?.lowercase().orEmpty()
        if (host.isBlank()) return AiPassWebNavigationAction.BLOCK_NON_HTTPS
        // Google OAuth explicitly disallows embedded WebViews; open in supported system browser.
        if (host == "accounts.google.com" || host.endsWith(".accounts.google.com")) {
            return AiPassWebNavigationAction.OPEN_IN_SYSTEM_BROWSER
        }
        val trustedInWebView = host == AiPassSessionBridgeDefaults.OFFICIAL_HOST ||
            host.endsWith(".aipass.go.th") ||
            host == AiPassSessionBridgeDefaults.PORTAL_HOST ||
            host == "aipass.net" ||
            host.endsWith(".aipass.net") ||
            host.endsWith(".dga.or.th") ||
            host.endsWith(".go.th") ||
            host.endsWith(".cloudflare.com") ||
            host.endsWith(".firebaseapp.com") ||
            host.endsWith(".auth0.com") ||
            host.endsWith(".supabase.co") ||
            host.endsWith(".microsoftonline.com") ||
            host == "login.microsoftonline.com" ||
            host.endsWith(".line.me") ||
            host == "access.line.me"
        return if (trustedInWebView) {
            AiPassWebNavigationAction.ALLOW_IN_WEBVIEW
        } else {
            AiPassWebNavigationAction.OPEN_IN_SYSTEM_BROWSER
        }
    }

    fun classifyHttpError(statusCode: Int, url: String): String = when (statusCode) {
        401 -> "HTTP 401: Authentication required for $url"
        403 -> "HTTP 403: Access restricted or interactive browser verification required ($url). Try Open in Browser."
        404 -> "HTTP 404: Page not found ($url)"
        in 500..599 -> "HTTP $statusCode: AiPASS server error ($url)"
        else -> "HTTP $statusCode while loading $url"
    }
}

/**
 * Process-scoped retained WebView holder so navigating back to Provider Settings
 * or switching tabs NEVER destroys or recreates the live AiPASS WebView instance
 * or resets the user's in-app session. Only explicit Logout destroys it.
 */
internal object AiPassRetainedWebViewHost {
    private var retained: WebView? = null
    private var initializedUrl: String? = null

    fun obtain(context: android.content.Context, configure: (WebView) -> Unit): Pair<WebView, Boolean> {
        val existing = retained
        if (existing != null) {
            (existing.parent as? ViewGroup)?.removeView(existing)
            // Re-attached after Compose rebuilt the screen: wake the renderer so the page keeps
            // painting instead of staying on an empty black surface.
            runCatching {
                existing.onResume()
                existing.resumeTimers()
                existing.invalidate()
            }
            return existing to false
        }
        // The Activity context is required for a correctly themed, paintable WebView. Creating it
        // with applicationContext produced a black surface on several devices.
        val created = WebView(resolveWindowContext(context)).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(android.graphics.Color.WHITE)
        }
        configure(created)
        retained = created
        return created to true
    }

    private fun resolveWindowContext(context: android.content.Context): android.content.Context {
        var current: android.content.Context? = context
        while (current is android.content.ContextWrapper) {
            if (current is android.app.Activity) return current
            current = current.baseContext
        }
        return context
    }

    fun currentUrl(): String? = retained?.url ?: initializedUrl

    fun markLoadedUrl(url: String) {
        initializedUrl = url
    }

    fun detach() {
        val wv = retained ?: return
        (wv.parent as? ViewGroup)?.removeView(wv)
    }

    fun destroyAndClear() {
        val wv = retained
        retained = null
        initializedUrl = null
        wv?.apply {
            (parent as? ViewGroup)?.removeView(this)
            stopLoading()
            clearCache(true)
            clearHistory()
            destroy()
        }
    }
}

/**
 * Embedded AiPASS Web Screen inside Orqen using Android WebView + Jetpack Compose AndroidView.
 *
 * Security & Honesty guarantees:
 * - Explicit MATCH_PARENT WebView layoutParams to prevent 0px blank WebView.
 * - Strict origin isolation & disabled file/content access.
 * - Zero @JavascriptInterface exposing local files, runtime, or native tools.
 * - No User-Agent spoofing, no CAPTCHA/OTP bypass, no cookie/token scraping.
 * - Strict SSL validation (always calls handler.cancel() on SSL errors).
 * - Flushes cookies on exit so user web session is preserved across navigation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AiPassWebScreen(
    initialUrl: String = AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboard = LocalClipboardManager.current
    val browserSessionController = remember(context) { AiPassBrowserSessionController.getInstance(context) }
    val browserSession by browserSessionController.snapshot.collectAsState()
    val pendingRequest by AiPassManualTransportHub.transport.pendingRequest.collectAsState()

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var activeTargetUrl by remember { mutableStateOf(initialUrl) }
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var pageState by remember { mutableStateOf(AiPassWebPageState.LOADING) }
    var loadingProgress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var errorTitle by remember { mutableStateOf<String?>(null) }
    var errorDetail by remember { mutableStateOf<String?>(null) }
    var httpBannerTitle by remember { mutableStateOf<String?>(null) }
    var httpBannerDetail by remember { mutableStateOf<String?>(null) }
    var importedReply by remember { mutableStateOf("") }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val url = webViewRef?.url ?: AiPassRetainedWebViewHost.currentUrl()
                // Only check boolean presence of Orqen's own WebView cookies (never log/read values, never access Chrome).
                val hasWebViewCookies = runCatching {
                    !url.isNullOrBlank() && !CookieManager.getInstance().getCookie(url).isNullOrBlank()
                }.getOrDefault(false)
                browserSessionController.verifyForegroundWebViewState(
                    webViewUrl = url,
                    hasWebViewCookies = hasWebViewCookies,
                )
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun openInCustomTab(url: String, forGoogleAuth: Boolean = false) {
        val launched = AiPassCustomTabsLauncher.launch(context, url)
        if (launched) {
            browserSessionController.onCustomTabOpened(url, forGoogleAuth = forGoogleAuth)
        } else {
            browserSessionController.onAuthenticationFailed("No compatible browser found to open $url")
        }
    }

    fun loadTarget(url: String) {
        activeTargetUrl = url
        currentUrl = url
        errorTitle = null
        errorDetail = null
        httpBannerTitle = null
        httpBannerDetail = null
        pageState = AiPassWebPageState.LOADING
        webViewRef?.loadUrl(url)
    }

    fun handlePopupUrl(hostView: WebView, popupUrl: String) {
        if (popupUrl.isBlank()) return
        when (AiPassWebNavigationPolicy.decide(popupUrl)) {
            AiPassWebNavigationAction.ALLOW_IN_WEBVIEW -> {
                hostView.loadUrl(popupUrl)
            }
            AiPassWebNavigationAction.OPEN_IN_SYSTEM_BROWSER -> {
                val isGoogle = popupUrl.contains("accounts.google.com", ignoreCase = true)
                val launchUrl = if (isGoogle) AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL else popupUrl
                openInCustomTab(launchUrl, forGoogleAuth = isGoogle)
            }
            AiPassWebNavigationAction.BLOCK_NON_HTTPS -> Unit
        }
    }

    fun logoutWebSession() {
        runCatching {
            AiPassWebBridge.detach()
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            AiPassRetainedWebViewHost.destroyAndClear()
            webViewRef = null
            browserSessionController.onDisconnectOrLogout()
            onClose()
        }
    }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onClose()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            // Preserve the live WebView instance and cookies across navigation!
            runCatching { CookieManager.getInstance().flush() }
            AiPassRetainedWebViewHost.detach()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.aipass_web_title),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        )
                        val stateBadge = when (pageState) {
                            AiPassWebPageState.LOADING -> stringResource(R.string.aipass_web_state_loading)
                            AiPassWebPageState.WEBSITE_LOADED -> stringResource(R.string.aipass_web_state_loaded)
                            AiPassWebPageState.LOGGED_IN_WEB -> stringResource(R.string.aipass_web_state_signed_in)
                            AiPassWebPageState.ERROR -> stringResource(R.string.aipass_web_state_error)
                        }
                        Text(
                            text = "$stateBadge · ${currentUrl.removePrefix("https://").removePrefix("http://")}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, stringResource(R.string.close))
                    }
                },
                actions = {
                    IconButton(enabled = canGoBack, onClick = { webViewRef?.goBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back), modifier = Modifier.size(18.dp))
                    }
                    IconButton(enabled = canGoForward, onClick = { webViewRef?.goForward() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = {
                        errorTitle = null
                        errorDetail = null
                        httpBannerTitle = null
                        httpBannerDetail = null
                        pageState = AiPassWebPageState.LOADING
                        webViewRef?.reload()
                    }) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.refresh), modifier = Modifier.size(19.dp))
                    }
                    IconButton(onClick = { openInCustomTab(currentUrl, forGoogleAuth = false) }) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.aipass_web_open_external), modifier = Modifier.size(19.dp))
                    }
                    IconButton(onClick = ::logoutWebSession) {
                        Icon(Icons.Default.Logout, stringResource(R.string.aipass_web_logout), modifier = Modifier.size(19.dp))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // Quick Portal Switcher: Official aipass.go.th (200 OK) vs de.aipass.net/chat
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = currentUrl.contains(AiPassSessionBridgeDefaults.OFFICIAL_HOST, ignoreCase = true),
                    onClick = { loadTarget(AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL) },
                    label = { Text("aipass.go.th", fontSize = 11.sp) },
                )
                FilterChip(
                    selected = currentUrl.contains(AiPassSessionBridgeDefaults.PORTAL_HOST, ignoreCase = true),
                    onClick = { loadTarget(AiPassSessionBridgeDefaults.CHAT_URL) },
                    label = { Text("de.aipass.net", fontSize = 11.sp) },
                )
            }

            // Honest notice when returning from Chrome Custom Tabs (separate cookie storage from WebView)
            if (browserSession.state == AiPassBrowserSessionState.RETURNED_TO_APP && browserSession.usedCustomTabs) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.aipass_custom_tab_cookie_notice),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = { openInCustomTab(AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL, forGoogleAuth = false) },
                        ) {
                            Text(stringResource(R.string.aipass_open_custom_tab_short), fontSize = 11.sp)
                        }
                    }
                }
            }

            // Non-blocking HTTP diagnostic banner (keeps underlying login/verification page visible & interactive)
            if (httpBannerDetail != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            httpBannerTitle?.let { title ->
                                Text(
                                    text = title,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                            Text(
                                text = httpBannerDetail.orEmpty(),
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = { openInCustomTab(currentUrl, forGoogleAuth = false) },
                        ) {
                            Text(stringResource(R.string.aipass_open_custom_tab_short), fontSize = 11.sp)
                        }
                        IconButton(
                            onClick = {
                                httpBannerTitle = null
                                httpBannerDetail = null
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.close),
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }

            if (pageState == AiPassWebPageState.LOADING && loadingProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadingProgress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (pageState == AiPassWebPageState.LOADING) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val (webView, newlyCreated) = AiPassRetainedWebViewHost.obtain(ctx) { created ->
                            created.settings.apply {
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
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                setSupportMultipleWindows(true)
                                javaScriptCanOpenWindowsAutomatically = true
                            }
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(created, true)
                        }

                        webView.webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadingProgress = newProgress
                                    if (newProgress >= 100 && errorDetail == null && pageState == AiPassWebPageState.LOADING) {
                                        pageState = AiPassWebPageState.WEBSITE_LOADED
                                    }
                                }

                                override fun onCreateWindow(
                                    view: WebView?,
                                    isDialog: Boolean,
                                    isUserGesture: Boolean,
                                    resultMsg: Message?,
                                ): Boolean {
                                    // Capture the real SPA window.open() login/auth popup URL via WebViewTransport
                                    // instead of falling back to hitTestResult (which is null for JS buttons).
                                    val hostView = view ?: return false
                                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                    val popupWebView = WebView(hostView.context).apply {
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(
                                                popup: WebView?,
                                                request: WebResourceRequest?,
                                            ): Boolean {
                                                val popupUrl = request?.url?.toString().orEmpty()
                                                handlePopupUrl(hostView, popupUrl)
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
                        webView.webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    errorTitle = null
                                    errorDetail = null
                                    httpBannerTitle = null
                                    httpBannerDetail = null
                                    pageState = AiPassWebPageState.LOADING
                                    if (!url.isNullOrBlank()) {
                                        currentUrl = url
                                        AiPassRetainedWebViewHost.markLoadedUrl(url)
                                    }
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (!url.isNullOrBlank()) {
                                        currentUrl = url
                                        AiPassRetainedWebViewHost.markLoadedUrl(url)
                                    }
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                    runCatching { CookieManager.getInstance().flush() }
                                    if (errorDetail == null) {
                                        val hasCookies = runCatching {
                                            !url.isNullOrBlank() && !CookieManager.getInstance().getCookie(url).isNullOrBlank()
                                        }.getOrDefault(false)
                                        val isChatPath = url.orEmpty().contains("/chat", ignoreCase = true)
                                        pageState = if (isChatPath && hasCookies && httpBannerDetail == null) {
                                            browserSessionController.onWebViewChatPageReached(url.orEmpty())
                                            AiPassWebPageState.LOGGED_IN_WEB
                                        } else {
                                            AiPassWebPageState.WEBSITE_LOADED
                                        }
                                    }
                                }

                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val target = request?.url?.toString() ?: return false
                                    return when (AiPassWebNavigationPolicy.decide(target)) {
                                        AiPassWebNavigationAction.ALLOW_IN_WEBVIEW -> false
                                        AiPassWebNavigationAction.OPEN_IN_SYSTEM_BROWSER -> {
                                            val isGoogle = target.contains("accounts.google.com", ignoreCase = true)
                                            // For Google OAuth, open the AiPASS portal in Chrome Custom Tabs so
                                            // Google Login + AiPASS share the same persistent Chrome session.
                                            val launchUrl = if (isGoogle) AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL else target
                                            openInCustomTab(launchUrl, forGoogleAuth = isGoogle)
                                            true
                                        }
                                        AiPassWebNavigationAction.BLOCK_NON_HTTPS -> true
                                    }
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        pageState = AiPassWebPageState.ERROR
                                        errorTitle = context.getString(R.string.aipass_web_network_error)
                                        errorDetail = "Error ${error?.errorCode ?: -1}: ${error?.description ?: "Network error"}"
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    errorResponse: WebResourceResponse?,
                                ) {
                                    if (request?.isForMainFrame == true && errorResponse != null && errorResponse.statusCode >= 400) {
                                        // Do NOT cover the WebView with an opaque full-screen overlay on HTTP 401/403:
                                        // servers frequently return interactive login/verification HTML with 401/403.
                                        httpBannerTitle = "HTTP ${errorResponse.statusCode}"
                                        httpBannerDetail = AiPassWebNavigationPolicy.classifyHttpError(
                                            errorResponse.statusCode,
                                            request.url?.toString().orEmpty(),
                                        )
                                    }
                                }

                                override fun onReceivedSslError(
                                    view: WebView?,
                                    handler: SslErrorHandler?,
                                    error: SslError?,
                                ) {
                                    // Strictly NEVER ignore SSL errors or bypass certificate validation.
                                    handler?.cancel()
                                    pageState = AiPassWebPageState.ERROR
                                    errorTitle = "SSL Certificate Error"
                                    errorDetail = "Secure TLS verification failed (${error?.primaryError ?: -1}). Connection blocked for safety."
                                }

                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?,
                                ): Boolean {
                                    pageState = AiPassWebPageState.ERROR
                                    errorTitle = "WebView Renderer Stopped"
                                    val crashed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        detail?.didCrash() == true
                                    } else {
                                        true
                                    }
                                    errorDetail = if (crashed) {
                                        "The WebView renderer crashed. Tap Retry or Open in Browser."
                                    } else {
                                        "The system reclaimed the WebView renderer. Tap Retry."
                                    }
                                    AiPassWebBridge.detach()
                                    AiPassRetainedWebViewHost.destroyAndClear()
                                    return true
                                }
                            }

                        webViewRef = webView
                        // Bind the live page to the chat bridge: while this page is open, prompts
                        // typed in the Orqen chat are typed into AiPASS itself and the finished
                        // answer is read straight back into the conversation.
                        AiPassWebBridge.attach(webView)
                        if (newlyCreated || webView.url.isNullOrBlank()) {
                            webView.loadUrl(activeTargetUrl)
                        } else {
                            currentUrl = webView.url.orEmpty()
                            canGoBack = webView.canGoBack()
                            canGoForward = webView.canGoForward()
                            pageState = AiPassWebPageState.WEBSITE_LOADED
                        }
                        webView
                    },
                )

                if (pageState == AiPassWebPageState.ERROR && errorDetail != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = errorTitle ?: stringResource(R.string.aipass_web_network_error),
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                            )
                            Text(
                                text = errorDetail.orEmpty(),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp, bottom = 18.dp),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = { loadTarget(activeTargetUrl) }) {
                                    Text(stringResource(R.string.action_retry))
                                }
                                OutlinedButton(onClick = { openInCustomTab(currentUrl, forGoogleAuth = false) }) {
                                    Text(stringResource(R.string.aipass_web_open_external))
                                }
                            }
                        }
                    }
                }
            }

            // Optional Manual Exchange Dock when Coordinator has a pending Work Order for AiPASS Web
            pendingRequest?.let { req ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.aipass_manual_dock_title),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = { clipboard.setText(AnnotatedString(req.userPrompt)) },
                            ) {
                                Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(stringResource(R.string.aipass_copy_work_order), fontSize = 11.sp)
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = importedReply,
                                onValueChange = { importedReply = it },
                                placeholder = { Text(stringResource(R.string.aipass_paste_reply_hint), fontSize = 12.sp) },
                                maxLines = 3,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                            )
                            Button(
                                enabled = importedReply.isNotBlank(),
                                onClick = {
                                    val submitted = AiPassManualTransportHub.transport.submitManualResponse(req.requestId, importedReply)
                                    if (submitted) importedReply = ""
                                },
                            ) {
                                Icon(Icons.Default.Send, null, Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
