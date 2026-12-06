package com.orqen.harness.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A browser tool must never be able to freeze the agent.
 *
 * The MCP bridge awaits every tool call, so a `WebView` that never answers used to leave the
 * agent's call pending for ever: no tool result, no runtime event, and a run that sat on
 * "Tool completed" until the app was killed. Every call now has a budget, and these tests pin the
 * properties that make that budget safe rather than arbitrary.
 */
class BrowserToolTimeoutTest {

    @Test
    fun everyRegisteredToolGetsAPositiveBoundedBudget() {
        assertTrue(BrowserToolRegistry.toolNames.isNotEmpty())
        BrowserToolRegistry.toolNames.forEach { name ->
            val budget = BrowserToolTimeout.budgetMillisFor(name)
            assertTrue("$name has no budget", budget > 0L)
            assertTrue("$name budget exceeds the ceiling", budget <= BrowserToolTimeout.MAX_BUDGET_MS)
        }
    }

    @Test
    fun aWaitIsNeverCutShorterThanTheWaitItself() {
        // browser_wait/browser_wait_for clamp their own wait at 20 s. A bridge budget below that
        // would replace their precise "condition not met" answer with a generic timeout.
        assertTrue(BrowserToolTimeout.budgetMillisFor("browser_wait") > 20_000L)
        assertTrue(BrowserToolTimeout.budgetMillisFor("browser_wait_for") > 20_000L)
    }

    @Test
    fun evaluationIsCappedTighterThanNavigation() {
        // Navigation legitimately waits for a page load; script evaluation does not.
        assertTrue(
            BrowserToolTimeout.budgetMillisFor("browser_eval") <
                BrowserToolTimeout.budgetMillisFor("browser_navigate"),
        )
        assertTrue(
            BrowserToolTimeout.budgetMillisFor("browser_evaluate") <
                BrowserToolTimeout.budgetMillisFor("browser_refresh"),
        )
    }

    @Test
    fun anUnknownToolFallsBackToTheDefaultBudget() {
        assertEquals(
            BrowserToolTimeout.DEFAULT_BUDGET_MS,
            BrowserToolTimeout.budgetMillisFor("browser_not_a_real_tool"),
        )
        assertEquals(
            BrowserToolTimeout.DEFAULT_BUDGET_MS,
            BrowserToolTimeout.budgetMillisFor(""),
        )
    }

    @Test
    fun toolNamesAreMatchedWithoutCaseOrPadding() {
        assertEquals(
            BrowserToolTimeout.budgetMillisFor("browser_navigate"),
            BrowserToolTimeout.budgetMillisFor("  BROWSER_NAVIGATE  "),
        )
        assertNotEquals(0L, BrowserToolTimeout.budgetMillisFor("Browser_Click"))
    }

    @Test
    fun theTimeoutResultNamesTheToolAndTheBudget() {
        val budget = BrowserToolTimeout.budgetMillisFor("browser_click")
        val message = BrowserToolTimeout.timeoutMessage("browser_click", budget)
        assertTrue(message.contains("browser_click"))
        assertTrue(message.contains("${budget / 1_000}s"))
        // The agent is told how to recover instead of being left to guess.
        assertTrue(message.contains("browser_refresh"))
        assertTrue(message.contains("browser_runtime_diagnostics"))
    }
}
