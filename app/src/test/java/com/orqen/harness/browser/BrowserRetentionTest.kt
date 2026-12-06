package com.orqen.harness.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the shared browser surface and its retained WebViews.
 *
 * The behaviour being pinned down is the one the whole agent-browser design rests on: leaving the
 * browser screen to talk to the agent must not throw the page away, and coming back must re-attach
 * the *same* renderer instead of loading the site again (which would lose its session, its scroll
 * position and anything the AI was in the middle of doing).
 */
class BrowserRetentionTest {

    private fun tab(generation: Int = 0) = BrowserTabState(
        projectId = "p1",
        sessionId = "s1",
        url = "https://example.com/",
        title = "Example",
        rendererGeneration = generation,
    )

    @Test
    fun `closing the browser screen keeps the webview and only pauses the renderer`() {
        val retained = BrowserRetentionPolicy.retention(BrowserSurfaceVisibility.OFFSCREEN, tabOpen = true)

        assertTrue("The page must survive leaving the browser screen", retained.keepWebView)
        assertEquals(BrowserRendererAction.PAUSE, retained.rendererAction)
    }

    @Test
    fun `showing the browser screen resumes the retained renderer`() {
        val shown = BrowserRetentionPolicy.retention(BrowserSurfaceVisibility.VISIBLE, tabOpen = true)

        assertTrue(shown.keepWebView)
        assertEquals(BrowserRendererAction.RESUME, shown.rendererAction)
    }

    @Test
    fun `switching visibility never releases the page`() {
        // Every combination of on/off screen while the tab is open must retain the WebView: the
        // agent tools and the user share that single page.
        BrowserSurfaceVisibility.entries.forEach { visibility ->
            assertTrue(
                "visibility $visibility dropped a page that is still open",
                BrowserRetentionPolicy.retention(visibility, tabOpen = true).keepWebView,
            )
        }
    }

    @Test
    fun `only closing the tab releases the webview`() {
        val closed = BrowserRetentionPolicy.retention(BrowserSurfaceVisibility.VISIBLE, tabOpen = false)

        assertFalse(closed.keepWebView)
        assertEquals(BrowserRendererAction.PAUSE, closed.rendererAction)
    }

    @Test
    fun `the surface action follows the visibility`() {
        assertEquals(
            BrowserRendererAction.RESUME,
            BrowserRetentionPolicy.actionFor(BrowserSurfaceVisibility.VISIBLE),
        )
        assertEquals(
            BrowserRendererAction.PAUSE,
            BrowserRetentionPolicy.actionFor(BrowserSurfaceVisibility.OFFSCREEN),
        )
    }

    @Test
    fun `re-attaching the same tab keeps its composition identity`() {
        // A tab switch or a progress tick must not produce a new key: Compose would build a new
        // AndroidView and the retained WebView would be replaced by a fresh, empty page.
        val original = tab()
        val afterProgress = original.copy(progress = 80, title = "Example 2", isLoading = false)

        assertEquals(
            BrowserRetentionPolicy.compositionKey(original),
            BrowserRetentionPolicy.compositionKey(afterProgress),
        )
    }

    @Test
    fun `a dead renderer changes the composition identity so the view is rebuilt`() {
        val original = tab()
        val restarted = original.afterRendererCrash(outOfMemory = false)

        assertNotEquals(
            BrowserRetentionPolicy.compositionKey(original),
            BrowserRetentionPolicy.compositionKey(restarted),
        )
        // Only the renderer changed: it is still the same page on the same tab.
        assertEquals(original.tabId, restarted.tabId)
        assertEquals(original.url, restarted.url)
    }

    @Test
    fun `two tabs never share a composition identity`() {
        val first = tab()
        val second = tab()

        assertNotEquals(
            BrowserRetentionPolicy.compositionKey(first),
            BrowserRetentionPolicy.compositionKey(second),
        )
    }
}
