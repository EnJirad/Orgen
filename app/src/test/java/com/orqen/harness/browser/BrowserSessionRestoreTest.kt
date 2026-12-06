package com.orqen.harness.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Regression tests for restoring browser tabs across process death.
 *
 * The invariant is narrow on purpose: only page identity (project, tab id, URL, title) is written
 * to disk. Cookies and DOM storage stay in the WebView profile, so restoring a tab resumes the same
 * logged-in session without the app ever storing credentials itself.
 */
class BrowserSessionRestoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun tab(
        tabId: String,
        url: String = "https://example.com/",
        projectId: String = "p1",
        title: String = "Example",
    ) = BrowserTabState(
        tabId = tabId,
        projectId = projectId,
        sessionId = "s1",
        url = url,
        title = title,
    )

    @Test
    fun `tabs and the focused tab survive a restart`() {
        val file = folder.newFile("session.json")
        BrowserSessionStore(file).save(
            BrowserSessionSnapshot(
                tabs = listOf(
                    tab("t1", url = "https://one.example/", title = "One"),
                    tab("t2", url = "https://two.example/", title = "Two"),
                ),
                activeTabByProject = mapOf("p1" to "t2"),
            ),
        )

        val restored = BrowserSessionStore(file).load()

        assertEquals(listOf("t1", "t2"), restored.tabs.map { it.tabId })
        assertEquals("https://two.example/", restored.tabs[1].url)
        assertEquals("Two", restored.tabs[1].title)
        assertEquals(mapOf("p1" to "t2"), restored.activeTabByProject)
    }

    @Test
    fun `blank pages are not resurrected`() {
        val file = folder.newFile("session.json")
        BrowserSessionStore(file).save(
            BrowserSessionSnapshot(
                tabs = listOf(
                    tab("blank", url = "about:blank"),
                    tab("data", url = "data:text/html,hi"),
                    tab("empty", url = ""),
                    tab("page", url = "https://example.com/"),
                ),
            ),
        )

        assertEquals(listOf("page"), BrowserSessionStore(file).load().tabs.map { it.tabId })
    }

    @Test
    fun `restorable urls cover sites, localhost and workspace files only`() {
        assertTrue("https://example.com".isRestorableBrowserUrl())
        assertTrue("http://127.0.0.1:3000/index.html".isRestorableBrowserUrl())
        assertTrue("file:///data/user/0/app/files/site/index.html".isRestorableBrowserUrl())
        assertFalse("about:blank".isRestorableBrowserUrl())
        assertFalse("javascript:alert(1)".isRestorableBrowserUrl())
        assertFalse("   ".isRestorableBrowserUrl())
    }

    @Test
    fun `a corrupt session file falls back to an empty snapshot`() {
        val file = folder.newFile("session.json")
        file.writeText("{ this is not json")

        val restored = BrowserSessionStore(file).load()

        assertTrue(restored.tabs.isEmpty())
        assertTrue(restored.activeTabByProject.isEmpty())
    }

    @Test
    fun `a missing session file is simply empty`() {
        val restored = BrowserSessionStore(folder.newFile().also { it.delete() }).load()

        assertTrue(restored.tabs.isEmpty())
    }

    @Test
    fun `restoring is capped so a pathological session cannot rebuild dozens of renderers`() {
        val file = folder.newFile("session.json")
        val many = (1..40).map { tab("tab$it", url = "https://site$it.example/") }
        BrowserSessionStore(file).save(BrowserSessionSnapshot(tabs = many))

        assertEquals(MAX_RESTORED_TABS, BrowserSessionStore(file).load().tabs.size)
    }
}
