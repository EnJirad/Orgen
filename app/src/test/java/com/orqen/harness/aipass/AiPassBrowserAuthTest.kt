package com.orqen.harness.aipass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPassBrowserAuthTest {

    @Test
    fun googleSignInReturnNeverFakesConnectedOrVerified() {
        val storage = InMemoryAiPassBrowserSessionStorage()
        var now = 1_000L
        val controller = AiPassBrowserSessionController(storage = storage, clock = { now })

        // 1. Initial idle state
        assertEquals(AiPassBrowserSessionState.IDLE, controller.snapshot.value.state)

        // 2. User taps Sign in with Google -> Chrome Custom Tabs opened
        now = 2_000L
        controller.onCustomTabOpened(AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL, forGoogleAuth = true)
        assertEquals(AiPassBrowserSessionState.AUTHENTICATION_IN_PROGRESS, controller.snapshot.value.state)
        assertTrue(controller.snapshot.value.usedCustomTabs)

        // 3. User returns to Orqen from Chrome Custom Tabs -> MUST be RETURNED_TO_APP, NEVER CONNECTED/VERIFIED
        now = 5_000L
        controller.onReturnedToApp()
        val returned = controller.snapshot.value
        assertEquals(AiPassBrowserSessionState.RETURNED_TO_APP, returned.state)
        assertNotNull(returned.returnedAtMs)
        assertTrue(returned.usedCustomTabs)
    }

    @Test
    fun persistsBrowserSessionAcrossActivityRecreationAndAppRestart() {
        val storage = InMemoryAiPassBrowserSessionStorage()
        val first = AiPassBrowserSessionController(storage = storage)
        first.onCustomTabOpened("https://aipass.go.th/", forGoogleAuth = false)
        first.onReturnedToApp()

        // Simulate Activity recreation / process restart loading from persisted storage
        val restored = AiPassBrowserSessionController(storage = storage)
        assertEquals(AiPassBrowserSessionState.RETURNED_TO_APP, restored.snapshot.value.state)
        assertEquals("https://aipass.go.th/", restored.snapshot.value.lastUrl)
        assertTrue(restored.snapshot.value.usedCustomTabs)
    }

    @Test
    fun handlesSessionExpirationAuthFailureWebViewAuthTransportVerificationAndLogout() {
        val storage = InMemoryAiPassBrowserSessionStorage()
        val controller = AiPassBrowserSessionController(storage = storage)

        controller.onWebViewChatPageReached(AiPassSessionBridgeDefaults.CHAT_URL)
        assertEquals(AiPassBrowserSessionState.WEBVIEW_SESSION_AUTHENTICATED, controller.snapshot.value.state)
        assertFalse(controller.snapshot.value.usedCustomTabs)

        controller.onSessionExpired("Token expired")
        assertEquals(AiPassBrowserSessionState.SESSION_EXPIRED, controller.snapshot.value.state)

        controller.onAuthenticationFailed("Network error")
        assertEquals(AiPassBrowserSessionState.AUTHENTICATION_FAILED, controller.snapshot.value.state)

        controller.onTransportVerified()
        assertEquals(AiPassBrowserSessionState.TRANSPORT_CONNECTED, controller.snapshot.value.state)

        controller.onDisconnectOrLogout()
        assertEquals(AiPassBrowserSessionState.IDLE, controller.snapshot.value.state)
        assertFalse(controller.snapshot.value.usedCustomTabs)
    }

    @Test
    fun foregroundVerificationDistinguishesInAppWebViewSessionFromCustomTabReturn() {
        val storage = InMemoryAiPassBrowserSessionStorage()
        val controller = AiPassBrowserSessionController(storage = storage)

        // Returning from Chrome Custom Tabs with NO WebView cookies must stay RETURNED_TO_APP (never fake logged in)
        controller.onCustomTabOpened(AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL, forGoogleAuth = true)
        controller.verifyForegroundWebViewState(
            webViewUrl = AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL,
            hasWebViewCookies = false,
        )
        assertEquals(AiPassBrowserSessionState.RETURNED_TO_APP, controller.snapshot.value.state)

        // Direct in-app WebView login (Email / ThaiD / eGov) reaching /chat with WebView cookies verifies WebView session
        controller.verifyForegroundWebViewState(
            webViewUrl = AiPassSessionBridgeDefaults.CHAT_URL,
            hasWebViewCookies = true,
        )
        assertEquals(AiPassBrowserSessionState.WEBVIEW_SESSION_AUTHENTICATED, controller.snapshot.value.state)

        // Redirecting back to /login marks session expired
        controller.verifyForegroundWebViewState(
            webViewUrl = "https://de.aipass.net/login",
            hasWebViewCookies = false,
        )
        assertEquals(AiPassBrowserSessionState.SESSION_EXPIRED, controller.snapshot.value.state)
    }
}
