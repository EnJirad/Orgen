package com.orqen.harness.browser

/** Where the shared browser surface is drawn right now. */
enum class BrowserSurfaceVisibility { VISIBLE, OFFSCREEN }

/** What to do with a retained renderer when the surface changes. */
enum class BrowserRendererAction { RESUME, PAUSE }

/**
 * The decision for one page: keep its WebView, and what to do with its renderer.
 *
 * [keepWebView] being true is what lets the agent keep working on the page the user opened.
 */
data class BrowserRetention(
    val keepWebView: Boolean,
    val rendererAction: BrowserRendererAction,
)

/**
 * How the shared browser treats its WebViews as the surface moves on and off screen.
 *
 * The rule this pins down: closing the browser screen is **not** closing the session. The page,
 * its cookies and its storage stay in the shared engine so `browser_*` tools keep using the same
 * logged-in page. Only painting stops while the surface is hidden — JavaScript keeps running,
 * because the agent may be driving that very page. A page is released only when its tab is
 * actually closed.
 */
object BrowserRetentionPolicy {

    /**
     * Decides one page's fate.
     *
     * A closed tab is the only thing that releases a WebView. A hidden surface keeps it and stops
     * painting; a visible one keeps it and resumes.
     */
    fun retention(visibility: BrowserSurfaceVisibility, tabOpen: Boolean): BrowserRetention {
        if (!tabOpen) {
            return BrowserRetention(keepWebView = false, rendererAction = BrowserRendererAction.PAUSE)
        }
        val action = when (visibility) {
            BrowserSurfaceVisibility.VISIBLE -> BrowserRendererAction.RESUME
            BrowserSurfaceVisibility.OFFSCREEN -> BrowserRendererAction.PAUSE
        }
        return BrowserRetention(keepWebView = true, rendererAction = action)
    }

    /** Convenience for the visibility-only case: the tab is open. */
    fun actionFor(visibility: BrowserSurfaceVisibility): BrowserRendererAction =
        retention(visibility, tabOpen = true).rendererAction

    /**
     * The Compose identity of a page's WebView.
     *
     * It changes only when the renderer died, so progress ticks and tab switches re-attach the
     * retained view instead of building a new one. Getting this key wrong is what made the page
     * reload and lose scroll position on every progress update.
     */
    fun compositionKey(tab: BrowserTabState): String = "${tab.tabId}#${tab.rendererGeneration}"
}
