package com.orqen.harness.aipass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the AiPASS web bridge guards.
 *
 * Two reported defects are locked down here:
 * - the user's own echoed prompt (scraped from their message bubble) must never be accepted as the
 *   model's answer, and
 * - project text must never be typed into a third-party page (SSO hop / error page).
 */
class AiPassPromptGuardTest {

    // region echo guard

    @Test
    fun exactEchoOfThePromptIsRejected() {
        assertTrue(AiPassWebBridge.sameMessage("Summarise the build error", "Summarise the build error"))
    }

    @Test
    fun echoIsRejectedDespiteWhitespaceAndCaseDifferences() {
        assertTrue(
            AiPassWebBridge.sameMessage(
                "  summarise   the\nbuild error ",
                "Summarise the build error",
            ),
        )
    }

    @Test
    fun aRealAnswerIsNotTreatedAsAnEcho() {
        assertFalse(
            AiPassWebBridge.sameMessage(
                "The build failed because Gradle could not resolve the plugin.",
                "Summarise the build error",
            ),
        )
    }

    @Test
    fun anAnswerThatMerelyStartsWithThePromptIsAccepted() {
        assertFalse(
            AiPassWebBridge.sameMessage(
                "Summarise the build error: the failure came from the NDK step.",
                "Summarise the build error",
            ),
        )
    }

    // endregion

    // region origin guard

    @Test
    fun aiPassOriginsAreAllowed() {
        assertEquals(
            AiPassPromptTarget.AIPASS_PAGE,
            AiPassPromptTargetPolicy.decide("https://de.aipass.net/chat"),
        )
        assertEquals(
            AiPassPromptTarget.AIPASS_PAGE,
            AiPassPromptTargetPolicy.decide("https://aipass.go.th/"),
        )
        assertEquals(
            AiPassPromptTarget.AIPASS_PAGE,
            AiPassPromptTargetPolicy.decide("https://aipass.net/login"),
        )
        assertEquals(
            AiPassPromptTarget.AIPASS_PAGE,
            AiPassPromptTargetPolicy.decide("https://chat.aipass.go.th/session/1"),
        )
    }

    @Test
    fun identityProviderAndLookalikeHostsAreRefused() {
        listOf(
            "https://login.auth0.com/u/login",
            "https://access.line.me/oauth2/v2.1/authorize",
            "https://xyz.supabase.co/auth/v1/callback",
            "https://imauth.bora.dopa.go.th/auth",
            "https://www.google.com/",
            "https://notaipass.net/chat",
            "https://aipass.net.evil.example/chat",
        ).forEach { url ->
            assertFalse(
                "Must not type into $url",
                AiPassPromptTargetPolicy.decide(url) == AiPassPromptTarget.AIPASS_PAGE,
            )
        }
    }

    @Test
    fun lookalikeSuffixIsNotOwned() {
        assertFalse(AiPassPromptTargetPolicy.isOwnedHost("notaipass.net"))
        assertFalse(AiPassPromptTargetPolicy.isOwnedHost("aipass.net.evil.example"))
        assertFalse(AiPassPromptTargetPolicy.isOwnedHost("aipass.go.th.evil.example"))
    }

    @Test
    fun subdomainOfOwnedDomainIsOwned() {
        assertTrue(AiPassPromptTargetPolicy.isOwnedHost("de.aipass.net"))
        assertTrue(AiPassPromptTargetPolicy.isOwnedHost("chat.aipass.go.th"))
        assertTrue(AiPassPromptTargetPolicy.isOwnedHost("AIPASS.NET"))
        assertTrue("A trailing dot is the same origin", AiPassPromptTargetPolicy.isOwnedHost("aipass.net."))
    }

    @Test
    fun noLoadedPageIsReportedAsNoPage() {
        assertEquals(AiPassPromptTarget.NO_PAGE, AiPassPromptTargetPolicy.decide(""))
        assertEquals(AiPassPromptTarget.NO_PAGE, AiPassPromptTargetPolicy.decide("   "))
        assertEquals(AiPassPromptTarget.NO_PAGE, AiPassPromptTargetPolicy.decide("about:blank"))
        assertNull(AiPassPromptTargetPolicy.hostOf(""))
    }

    @Test
    fun malformedUrlIsNotTreatedAsAiPass() {
        assertFalse(AiPassPromptTargetPolicy.decide("not a url") == AiPassPromptTarget.AIPASS_PAGE)
        assertNull(AiPassPromptTargetPolicy.hostOf("not a url"))
    }

    // endregion
}
