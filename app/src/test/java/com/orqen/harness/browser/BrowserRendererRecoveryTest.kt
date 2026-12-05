package com.orqen.harness.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the browser renderer lifecycle.
 *
 * The reported bug was a black browser surface. Two code-level causes are locked down here:
 * 1. a rendered page must keep its tab identity across state updates (so Compose does not rebuild
 *    the `AndroidView` on every progress tick, which is what threw the WebView away), and
 * 2. a dead renderer must advance `rendererGeneration` so the UI actually replaces the view.
 */
class BrowserRendererRecoveryTest {

    private fun tab(
        isLoading: Boolean = true,
        progress: Int = 40,
        generation: Int = 0,
        lastError: String? = null,
    ) = BrowserTabState(
        projectId = "p1",
        sessionId = "s1",
        url = "https://example.com/",
        title = "Example",
        isLoading = isLoading,
        progress = progress,
        lastError = lastError,
        rendererGeneration = generation,
    )

    @Test
    fun rendererCrashResetsLoadingStateAndAdvancesGeneration() {
        val crashed = tab(isLoading = true, progress = 40, generation = 3).afterRendererCrash(outOfMemory = true)

        assertEquals("A dead renderer must rebuild the view", 4, crashed.rendererGeneration)
        assertTrue("The spinner must stop", !crashed.isLoading)
        assertEquals(0, crashed.progress)
        assertEquals(RENDERER_OUT_OF_MEMORY_MESSAGE, crashed.lastError)
        assertEquals("The tab keeps its URL so it can reload", "https://example.com/", crashed.url)
    }

    @Test
    fun rendererStopWithoutOutOfMemoryIsReportedDifferently() {
        val crashed = tab().afterRendererCrash(outOfMemory = false)

        assertEquals(1, crashed.rendererGeneration)
        assertEquals(RENDERER_STOPPED_MESSAGE, crashed.lastError)
    }

    @Test
    fun generationChangesOncePerCrashSoTheUiKeyChanges() {
        var state = tab()
        val keys = mutableListOf("${state.tabId}#${state.rendererGeneration}")
        repeat(3) {
            state = state.afterRendererCrash(outOfMemory = false)
            keys += "${state.tabId}#${state.rendererGeneration}"
        }
        assertEquals("Every crash must produce a new composition key", 4, keys.toSet().size)
    }

    @Test
    fun normalUpdatesDoNotTouchTheRendererGeneration() {
        // Loading progress must not force Compose to rebuild the WebView (that would reload the
        // page and lose scroll position).
        val updated = tab().copy(progress = 90, title = "Example 2")

        assertEquals(0, updated.rendererGeneration)
        assertEquals(0, tab().rendererGeneration)
    }

    @Test
    fun rendererGenerationIsNotPartOfTabIdentity() {
        val original = tab()
        val restarted = original.afterRendererCrash(outOfMemory = false)

        assertEquals("The tab id is stable across renderer restarts", original.tabId, restarted.tabId)
        assertEquals(original.projectId, restarted.projectId)
        assertEquals(original.sessionId, restarted.sessionId)
        assertNotEquals(
            "Only the generation distinguishes the rebuilt view",
            original.rendererGeneration,
            restarted.rendererGeneration,
        )
    }

    @Test
    fun aFreshTabHasNoErrorAndGenerationZero() {
        val fresh = BrowserTabState(projectId = "p1")

        assertEquals(0, fresh.rendererGeneration)
        assertNull(fresh.lastError)
        assertTrue(fresh.url.isEmpty())
    }
}
