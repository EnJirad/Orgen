package com.orqen.harness.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for rotating a rejected API key.
 *
 * Two contracts matter and both used to be implicit inside the view model:
 *  - a *per-key* failure rotates to another saved key, while a rate limit or a dropped socket
 *    stays with the supervisor so Retry-After is honoured instead of burning through every key,
 *    and
 *  - a key that already failed is never chosen again in the same run, so rotation cannot loop.
 */
class ApiKeyRotationTest {

    private fun key(id: String, name: String, active: Boolean = false) =
        ApiKeyCredential(id = id, name = name, secret = "secret-$id", isActive = active)

    private val three = listOf(key("k1", "Primary", active = true), key("k2", "Backup"), key("k3", "Spare"))

    @Test
    fun `a rejected key rotates to the next saved key`() {
        val active = ApiKeyRotation.activeKey(three)!!

        assertEquals("k1", active.id)
        assertEquals("k2", ApiKeyRotation.selectNext(three, setOf(active.id))?.id)
    }

    @Test
    fun `a key that already failed is never chosen twice`() {
        val next = ApiKeyRotation.selectNext(three, setOf("k1", "k2"))

        assertEquals("k3", next?.id)
        assertTrue(ApiKeyRotation.isExhausted(three, setOf("k1", "k2", "k3")))
    }

    @Test
    fun `rotation stops instead of looping when every key has failed`() {
        val failed = mutableSetOf<String>()
        var activations = 0
        // The view model keeps activating the key this function returns; it must terminate.
        repeat(10) {
            val next = ApiKeyRotation.selectNext(three, failed) ?: return@repeat
            activations++
            assertFalse("selectNext returned a key that already failed", next.id in failed)
            failed += next.id
        }

        assertEquals(3, activations)
        assertNull(ApiKeyRotation.selectNext(three, failed))
    }

    @Test
    fun `only a per-key failure rotates`() {
        assertTrue(ApiKeyRotation.isRotationCandidate("Invalid API key for this provider"))
        assertTrue(ApiKeyRotation.isRotationCandidate("HTTP 401 Unauthorized"))
        assertTrue(ApiKeyRotation.isRotationCandidate("HTTP 403 Forbidden"))
        assertTrue(ApiKeyRotation.isRotationCandidate("Insufficient credits"))
        assertTrue(ApiKeyRotation.isRotationCandidate("quota exceeded for this key"))
        assertTrue(ApiKeyRotation.isRotationCandidate("User not found"))
        assertTrue(ApiKeyRotation.isRotationCandidate("The credential has expired"))
    }

    @Test
    fun `rate limits and transport failures stay with the supervisor`() {
        // Rotating on HTTP 429 would replace the Retry-After wait with a key sweep, which is what
        // the reconnect contract forbids.
        assertFalse(ApiKeyRotation.isRotationCandidate("HTTP 429 Too Many Requests"))
        assertFalse(ApiKeyRotation.isRotationCandidate("rate limit reached, retry after 5s"))
        assertFalse(ApiKeyRotation.isRotationCandidate("HTTP 502 Bad Gateway"))
        assertFalse(ApiKeyRotation.isRotationCandidate("Connection reset by peer"))
        assertFalse(ApiKeyRotation.isRotationCandidate("socket closed"))
        assertFalse(ApiKeyRotation.isRotationCandidate("Stopped by user"))
    }

    @Test
    fun `no active key means no rotation`() {
        val inactive = listOf(key("k1", "Primary"), key("k2", "Backup"))

        assertNull(ApiKeyRotation.activeKey(inactive))
    }

    @Test
    fun `a single key has nowhere to rotate to`() {
        val only = listOf(key("k1", "Primary", active = true))

        assertNull(ApiKeyRotation.selectNext(only, setOf("k1")))
        assertTrue(ApiKeyRotation.isExhausted(only, setOf("k1")))
    }
}
