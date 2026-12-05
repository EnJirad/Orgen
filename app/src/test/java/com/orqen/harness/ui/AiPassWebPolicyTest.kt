package com.orqen.harness.ui

import com.orqen.harness.aipass.AiPassSessionBridgeDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPassWebPolicyTest {

    @Test
    fun allowsOfficialAiPassAndTrustedGovAuthOriginsInWebView() {
        assertEquals(
            AiPassWebNavigationAction.ALLOW_IN_WEBVIEW,
            AiPassWebNavigationPolicy.decide(AiPassSessionBridgeDefaults.OFFICIAL_PORTAL_URL),
        )
        assertEquals(
            AiPassWebNavigationAction.ALLOW_IN_WEBVIEW,
            AiPassWebNavigationPolicy.decide(AiPassSessionBridgeDefaults.CHAT_URL),
        )
        assertEquals(
            AiPassWebNavigationAction.ALLOW_IN_WEBVIEW,
            AiPassWebNavigationPolicy.decide("https://imauth.bora.dopa.go.th/auth"),
        )
        assertEquals(
            AiPassWebNavigationAction.ALLOW_IN_WEBVIEW,
            AiPassWebNavigationPolicy.decide("https://connect.egov.go.th/oauth"),
        )
        assertEquals(
            AiPassWebNavigationAction.ALLOW_IN_WEBVIEW,
            AiPassWebNavigationPolicy.decide("https://aipass.net/login"),
        )
        assertEquals(
            AiPassWebNavigationAction.ALLOW_IN_WEBVIEW,
            AiPassWebNavigationPolicy.decide("https://access.line.me/oauth2/v2.1/authorize"),
        )
        assertEquals(
            AiPassWebNavigationAction.ALLOW_IN_WEBVIEW,
            AiPassWebNavigationPolicy.decide("https://login.microsoftonline.com/common/oauth2/v2.0/authorize"),
        )
        assertEquals(
            AiPassWebNavigationAction.ALLOW_IN_WEBVIEW,
            AiPassWebNavigationPolicy.decide("https://aipass-auth.firebaseapp.com/__/auth/handler"),
        )
    }

    @Test
    fun routesGoogleOAuthAndExternalHostsToSystemBrowserAndBlocksNonHttps() {
        assertEquals(
            AiPassWebNavigationAction.OPEN_IN_SYSTEM_BROWSER,
            AiPassWebNavigationPolicy.decide("https://accounts.google.com/o/oauth2/v2/auth"),
        )
        assertEquals(
            AiPassWebNavigationAction.OPEN_IN_SYSTEM_BROWSER,
            AiPassWebNavigationPolicy.decide("https://example.com/help"),
        )
        assertEquals(
            AiPassWebNavigationAction.BLOCK_NON_HTTPS,
            AiPassWebNavigationPolicy.decide("http://de.aipass.net/chat"),
        )
        assertEquals(
            AiPassWebNavigationAction.BLOCK_NON_HTTPS,
            AiPassWebNavigationPolicy.decide("file:///etc/passwd"),
        )
        assertEquals(
            AiPassWebNavigationAction.BLOCK_NON_HTTPS,
            AiPassWebNavigationPolicy.decide("javascript:alert(1)"),
        )
    }

    @Test
    fun classifiesHttpErrorsWithClearDiagnostics() {
        assertTrue(AiPassWebNavigationPolicy.classifyHttpError(401, "https://de.aipass.net/chat").contains("401"))
        assertTrue(AiPassWebNavigationPolicy.classifyHttpError(403, "https://de.aipass.net/chat").contains("403"))
        assertTrue(AiPassWebNavigationPolicy.classifyHttpError(502, "https://aipass.go.th/").contains("502"))
    }
}
