package com.orqen.harness.browser

import java.util.UUID

/**
 * Core data models for Orqen's Universal AI Browser, Web Research & Project Testing Engine.
 *
 * Portions of the browser state, indexed DOM element, console log, and action tracking
 * models are adapted from AndroidHarness (https://github.com/Sanuu7/AndroidHarness),
 * MIT License — Copyright (c) 2026 Sanuu7.
 */

enum class BrowserViewportPreset(
    val label: String,
    val widthDp: Int?,
    val heightDp: Int?,
) {
    RESPONSIVE("Auto", null, null),
    MOBILE("Mobile", 390, 844),
    TABLET("Tablet", 768, 1024),
    DESKTOP("Desktop", 1280, 800),
    CUSTOM("Custom", 1024, 768),
}

data class BrowserViewportConfig(
    val preset: BrowserViewportPreset = BrowserViewportPreset.RESPONSIVE,
    val widthDp: Int? = preset.widthDp,
    val heightDp: Int? = preset.heightDp,
    val landscape: Boolean = false,
) {
    val effectiveWidthDp: Int?
        get() = if (landscape) heightDp else widthDp

    val effectiveHeightDp: Int?
        get() = if (landscape) widthDp else heightDp
}

data class BrowserProfileConfig(
    val profileId: String = "default",
    val displayName: String = "Default",
    val persistCookies: Boolean = true,
    val allowLocalhost: Boolean = true,
)

data class BrowserTabState(
    val tabId: String = UUID.randomUUID().toString(),
    val projectId: String,
    val sessionId: String = "",
    val profileId: String = "default",
    val title: String = "New Tab",
    val url: String = "",
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val viewport: BrowserViewportConfig = BrowserViewportConfig(),
    val lastError: String? = null,
    /**
     * Incremented when the WebView renderer dies. The UI keys its `AndroidView` on this value so a
     * dead view is replaced by a fresh renderer instead of being shown as a black rectangle.
     */
    val rendererGeneration: Int = 0,
    val updatedAtMillis: Long = System.currentTimeMillis(),
)

/**
 * State transition applied when a tab's WebView renderer dies (usually out of memory).
 *
 * Bumping [BrowserTabState.rendererGeneration] is what makes the UI drop the dead `AndroidView`
 * and build a fresh renderer; without it the tab keeps showing a dead (black) surface.
 */
internal fun BrowserTabState.afterRendererCrash(outOfMemory: Boolean): BrowserTabState = copy(
    isLoading = false,
    progress = 0,
    rendererGeneration = rendererGeneration + 1,
    lastError = if (outOfMemory) {
        RENDERER_OUT_OF_MEMORY_MESSAGE
    } else {
        RENDERER_STOPPED_MESSAGE
    },
    updatedAtMillis = System.currentTimeMillis(),
)

internal const val RENDERER_OUT_OF_MEMORY_MESSAGE = "The page ran out of memory; the renderer was restarted."
internal const val RENDERER_STOPPED_MESSAGE = "The page renderer stopped; it was restarted."

data class BrowserElement(    val id: Int,
    val tag: String,
    val type: String? = null,
    val name: String? = null,
    val text: String? = null,
    val placeholder: String? = null,
    val ariaLabel: String? = null,
    val role: String? = null,
    val href: String? = null,
    val isVisible: Boolean = true,
    val isClickable: Boolean = true,
    val inViewport: Boolean = true,
    val disabled: Boolean = false,
)

data class BrowserLink(
    val text: String,
    val href: String,
)

data class BrowserConsoleEntry(
    val level: String,
    val message: String,
    val source: String = "",
    val line: Int = 0,
    val url: String = "",
    val timestampMillis: Long = System.currentTimeMillis(),
)

data class BrowserNetworkEntry(
    val url: String,
    val method: String = "GET",
    val statusCode: Int? = null,
    val mimeType: String = "",
    val isMainFrame: Boolean = false,
    val isError: Boolean = false,
    val errorDetail: String? = null,
    val timestampMillis: Long = System.currentTimeMillis(),
)

data class BrowserPageSnapshot(
    val tabId: String = "",
    val url: String = "",
    val title: String = "",
    val scrollY: Int = 0,
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0,
    val interactiveElements: List<BrowserElement> = emptyList(),
    val links: List<BrowserLink> = emptyList(),
    val textSummary: String = "",
    val error: String? = null,
    val consoleErrorCount: Int = 0,
    val networkErrorCount: Int = 0,
    val notices: List<String> = emptyList(),
)

data class BrowserEvalResult(
    val ok: Boolean,
    val value: String? = null,
    val error: String? = null,
)

/**
 * A real, measured snapshot of the shared browser's runtime health.
 *
 * Everything here comes from state the engine actually holds: the retained WebView map, the tab
 * state, the recorded console/network entries and the activity log. It deliberately carries no
 * invented values — what Android WebView cannot observe is listed in [limitations] instead.
 */
data class BrowserRuntimeDiagnostics(
    val tabId: String,
    val url: String,
    val title: String,
    val isLoading: Boolean,
    val progress: Int,
    val rendererGeneration: Int,
    val retainedWebView: Boolean,
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    val viewportLabel: String,
    val lastError: String?,
    val tabsOpen: Int,
    val agentControlling: Boolean,
    val agentStatus: String?,
    val consoleEntries: Int,
    val consoleErrors: Int,
    val networkEntries: Int,
    val networkErrors: Int,
    val consoleErrorSamples: List<String>,
    val networkErrorSamples: List<String>,
    val recentActivity: List<String>,
    val usage: BrowserUsageMetrics,
    val limitations: List<String>,
)

data class BrowserScreenshotResult(
    val filePath: String,
    val fileName: String,
    val widthPx: Int,
    val heightPx: Int,
    val sizeBytes: Long,
    val mimeType: String = "image/png",
)

data class BrowserBookmark(
    val id: String = UUID.randomUUID().toString(),
    val projectId: String,
    val title: String,
    val url: String,
    val createdAtMillis: Long = System.currentTimeMillis(),
)

data class BrowserHistoryEntry(
    val projectId: String,
    val title: String,
    val url: String,
    val visitedAtMillis: Long = System.currentTimeMillis(),
)

data class BrowserActivityEvent(
    val id: String = UUID.randomUUID().toString(),
    val projectId: String,
    val tabId: String = "",
    val action: String,
    val detail: String,
    val ok: Boolean = true,
    val timestampMillis: Long = System.currentTimeMillis(),
)

enum class WebFrameworkKind(val displayName: String, val defaultPorts: List<Int>) {
    VITE("Vite", listOf(5173, 5174, 4173)),
    NEXTJS("Next.js", listOf(3000, 3001)),
    REACT("React", listOf(3000, 5173)),
    VUE("Vue", listOf(5173, 8080)),
    NUXT("Nuxt", listOf(3000)),
    ANGULAR("Angular", listOf(4200)),
    SVELTE("Svelte", listOf(5173)),
    ASTRO("Astro", listOf(4321)),
    EXPRESS("Express", listOf(3000, 8080)),
    FASTAPI("FastAPI", listOf(8000)),
    FLASK("Flask", listOf(5000)),
    DJANGO("Django", listOf(8000)),
    STATIC_HTML("Static HTML", emptyList()),
    UNKNOWN("Web App", listOf(3000, 5173, 8000, 8080)),
}

data class DevServerInfo(
    val projectId: String,
    val framework: WebFrameworkKind,
    val host: String = "127.0.0.1",
    val port: Int,
    val url: String = "http://$host:$port",
    val reachable: Boolean,
    val checkedAtMillis: Long = System.currentTimeMillis(),
)

data class BrowserTestAssertion(
    val name: String,
    val passed: Boolean,
    val detail: String,
)

data class BrowserTestEvidence(
    val url: String,
    val title: String,
    val screenshotPath: String? = null,
    val consoleErrors: List<String> = emptyList(),
    val networkErrors: List<String> = emptyList(),
    val layoutIssues: List<String> = emptyList(),
    val elementCount: Int = 0,
    val capturedAtMillis: Long = System.currentTimeMillis(),
)

data class BrowserTestReport(
    val projectId: String,
    val assertions: List<BrowserTestAssertion>,
    val evidence: BrowserTestEvidence,
    val passed: Boolean = assertions.isNotEmpty() && assertions.all { it.passed },
)

data class BrowserUsageMetrics(
    val toolCalls: Int = 0,
    val screenshotsCaptured: Int = 0,
    val estimatedContextTokens: Long = 0L,
    val rawCharsExtracted: Long = 0L,
    val deduplicatedCharsSent: Long = 0L,
)
