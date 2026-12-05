package com.orqen.harness.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UniversalBrowserSubsystemTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun workspacePathHandlerNormalizesAndBlocksTraversal() {
        assertEquals("index.html", WorkspacePathHandler.sanitizeRelPath("/"))
        assertEquals("index.html", WorkspacePathHandler.sanitizeRelPath("/ws/"))
        assertEquals("assets/app.js", WorkspacePathHandler.sanitizeRelPath("/ws/assets/app.js"))
        assertNull(WorkspacePathHandler.sanitizeRelPath("/ws/../../etc/passwd"))
        assertNull(WorkspacePathHandler.sanitizeRelPath("..\\secret.txt"))
        assertEquals("text/html", WorkspacePathHandler.mimeFor("index.html"))
        assertEquals("application/javascript", WorkspacePathHandler.mimeFor("bundle.mjs"))

        val root = tempFolder.newFolder("ws-root")
        val inside = File(root, "index.html").apply { writeText("<h1>Hello</h1>") }
        assertNotNull(WorkspacePathHandler.resolveSafely(root, "index.html"))
        assertEquals(inside.canonicalPath, WorkspacePathHandler.resolveSafely(root, "index.html")?.canonicalPath)
        assertNull(WorkspacePathHandler.resolveSafely(root, "../outside.txt"))
    }

    @Test
    fun securityPolicyEnforcesOriginsApprovalsAndPromptInjectionFraming() {
        assertEquals(BrowserNavigationDecision.ALLOW_IN_WEBVIEW, BrowserSecurityPolicy.decideNavigation("https://developer.android.com/"))
        assertEquals(BrowserNavigationDecision.ALLOW_IN_WEBVIEW, BrowserSecurityPolicy.decideNavigation("http://127.0.0.1:5173/"))
        assertEquals(BrowserNavigationDecision.ALLOW_IN_WEBVIEW, BrowserSecurityPolicy.decideNavigation("http://localhost:3000/app"))
        assertEquals(BrowserNavigationDecision.ALLOW_IN_WEBVIEW, BrowserSecurityPolicy.decideNavigation("https://orqen.workspace/ws/index.html"))
        assertEquals(BrowserNavigationDecision.OPEN_IN_CUSTOM_TAB, BrowserSecurityPolicy.decideNavigation("https://accounts.google.com/o/oauth2/v2/auth"))
        assertEquals(BrowserNavigationDecision.BLOCK, BrowserSecurityPolicy.decideNavigation("http://example.com/insecure"))
        assertEquals(BrowserNavigationDecision.BLOCK, BrowserSecurityPolicy.decideNavigation("file:///etc/passwd"))
        assertEquals(BrowserNavigationDecision.BLOCK, BrowserSecurityPolicy.decideNavigation("javascript:alert(1)"))

        assertEquals("http://localhost:5173", BrowserSecurityPolicy.normalizeInputOrSearch("localhost:5173"))
        assertEquals("https://orqen.workspace/ws/index.html", BrowserSecurityPolicy.normalizeInputOrSearch("index.html", hasWorkspace = true))
        assertTrue(BrowserSecurityPolicy.normalizeInputOrSearch("kotlin compose webview").contains("duckduckgo.com"))

        assertEquals(BrowserActionRisk.REQUIRES_APPROVAL, BrowserSecurityPolicy.classifyActionRisk("browser_type", "password=mysecret"))
        assertEquals(BrowserActionRisk.REQUIRES_APPROVAL, BrowserSecurityPolicy.classifyActionRisk("browser_click", "confirm payment"))
        assertEquals(BrowserActionRisk.SAFE_READ, BrowserSecurityPolicy.classifyActionRisk("browser_snapshot", ""))

        val (framed, tokens) = BrowserSecurityPolicy.sanitizeAndFrameWebContent(
            url = "https://example.com",
            rawText = "Hello\nHello\nBearer abcdefghijklmnop123456\nWorld",
            maxChars = 500,
        )
        assertTrue(framed.startsWith("[UNTRUSTED_WEB_CONTENT"))
        assertTrue(framed.contains("[REDACTED]"))
        assertFalse(framed.contains("abcdefghijklmnop123456"))
        assertTrue(tokens > 0)
    }

    @Test
    fun toolRegistryExposesAll26UniversalBrowserTools() {
        val expected = listOf(
            "browser_open", "browser_navigate", "browser_back", "browser_forward",
            "browser_reload", "browser_close", "browser_snapshot", "browser_get_text",
            "browser_get_links", "browser_find", "browser_click", "browser_type",
            "browser_scroll", "browser_hover", "browser_press_key", "browser_select",
            "browser_wait", "browser_screenshot", "browser_evaluate", "browser_console",
            "browser_network", "browser_dom_inspect", "browser_tabs", "browser_switch_tab",
            "browser_resize", "browser_search",
        )
        assertEquals(26, BrowserToolRegistry.allTools.size)
        expected.forEach { name ->
            assertTrue("Missing tool: $name", name in BrowserToolRegistry.toolNames)
        }
        assertEquals(26, BrowserToolRegistry.mcpToolsJsonArray().length())
    }

    @Test
    fun devServerManagerDetectsFrameworksAndStaticEntry() {
        val viteDir = tempFolder.newFolder("vite-app")
        File(viteDir, "package.json").writeText("""{"dependencies":{"react":"^18.0.0","vite":"^5.0.0"}}""")
        assertEquals(WebFrameworkKind.VITE, DevServerManager.detectFramework(viteDir))

        val nextDir = tempFolder.newFolder("next-app")
        File(nextDir, "package.json").writeText("""{"dependencies":{"next":"15.0.0","react":"19.0.0"}}""")
        assertEquals(WebFrameworkKind.NEXTJS, DevServerManager.detectFramework(nextDir))

        val fastApiDir = tempFolder.newFolder("fastapi-app")
        File(fastApiDir, "requirements.txt").writeText("fastapi==0.115.0\nuvicorn\n")
        assertEquals(WebFrameworkKind.FASTAPI, DevServerManager.detectFramework(fastApiDir))

        val staticDir = tempFolder.newFolder("static-app")
        File(staticDir, "index.html").writeText("<!doctype html><h1>Hi</h1>")
        assertEquals(WebFrameworkKind.STATIC_HTML, DevServerManager.detectFramework(staticDir))
        assertEquals("index.html", DevServerManager.findStaticEntryHtml(staticDir))
    }
}
