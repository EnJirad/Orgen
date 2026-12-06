package com.orqen.harness.aipass

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPassRateLimiterTest {

    private class FakeClock(var now: Long = 1_000L) {
        fun advance(ms: Long) {
            now += ms
        }
    }

    @Test
    fun firstRequestIsGrantedImmediately() = runBlocking {
        val clock = FakeClock()
        val limiter = AiPassRateLimiter(
            minIntervalMs = 3_000L,
            maxRequestsPerMinute = 12,
            clock = { clock.now },
            sleeper = { clock.advance(it) },
        )
        val outcome = limiter.acquire()
        assertTrue(outcome is AiPassRateLimitOutcome.Granted)
        assertEquals(0L, (outcome as AiPassRateLimitOutcome.Granted).waitedMs)
    }

    @Test
    fun secondRequestWaitsTheMinimumInterval() = runBlocking {
        val clock = FakeClock()
        val limiter = AiPassRateLimiter(
            minIntervalMs = 3_000L,
            maxRequestsPerMinute = 12,
            clock = { clock.now },
            sleeper = { clock.advance(it) },
        )
        limiter.acquire()
        val second = limiter.acquire()
        assertTrue(second is AiPassRateLimitOutcome.Granted)
        assertEquals(3_000L, (second as AiPassRateLimitOutcome.Granted).waitedMs)
    }

    @Test
    fun perMinuteCapIsEnforced() = runBlocking {
        val clock = FakeClock()
        val limiter = AiPassRateLimiter(
            minIntervalMs = 0L,
            maxRequestsPerMinute = 3,
            clock = { clock.now },
            sleeper = { clock.advance(it) },
        )
        repeat(3) {
            assertTrue(limiter.acquire() is AiPassRateLimitOutcome.Granted)
            clock.advance(1_000L)
        }
        assertEquals(3, limiter.snapshot().requestsInWindow)
        val blocked = limiter.acquire()
        assertTrue(blocked is AiPassRateLimitOutcome.Granted)
        // The oldest request must leave the rolling window before the fourth is allowed.
        assertTrue((blocked as AiPassRateLimitOutcome.Granted).waitedMs >= AiPassRateLimiter.WINDOW_MS - 3_000L)
    }

    @Test
    fun tooLongWaitIsRefusedInsteadOfSending() = runBlocking {
        val clock = FakeClock()
        val limiter = AiPassRateLimiter(
            minIntervalMs = 200_000L,
            maxRequestsPerMinute = 10,
            clock = { clock.now },
            sleeper = { clock.advance(it) },
        )
        limiter.acquire()
        val outcome = limiter.acquire()
        assertTrue(outcome is AiPassRateLimitOutcome.TooSlow)
        val tooSlow = outcome as AiPassRateLimitOutcome.TooSlow
        assertEquals(AiPassRateLimitReason.MIN_INTERVAL, tooSlow.reason)
        assertTrue(tooSlow.requiredWaitMs > 0L)
    }

    @Test
    fun snapshotReportsWindowAndNextAllowedDelay() = runBlocking {
        val clock = FakeClock()
        val limiter = AiPassRateLimiter(
            minIntervalMs = 2_000L,
            maxRequestsPerMinute = 5,
            clock = { clock.now },
            sleeper = { clock.advance(it) },
        )
        limiter.acquire()
        val state = limiter.snapshot()
        assertEquals(1, state.requestsInWindow)
        assertEquals(5, state.maxRequestsPerMinute)
        assertEquals(2_000L, state.nextAllowedInMs)
        clock.advance(2_000L)
        assertEquals(0L, limiter.snapshot().nextAllowedInMs)
    }

    @Test
    fun resetClearsPacingHistory() = runBlocking {
        val clock = FakeClock()
        val limiter = AiPassRateLimiter(
            minIntervalMs = 3_000L,
            maxRequestsPerMinute = 2,
            clock = { clock.now },
            sleeper = { clock.advance(it) },
        )
        limiter.acquire()
        limiter.reset()
        assertEquals(0, limiter.snapshot().requestsInWindow)
        assertEquals(0L, limiter.snapshot().nextAllowedInMs)
    }

    @Test
    fun fromConfigUsesSanitizedPacingValues() {
        val limiter = AiPassRateLimiter.fromConfig(
            AiPassProviderConfig(minRequestIntervalSeconds = 5, maxRequestsPerMinute = 8),
        )
        val state = limiter.snapshot()
        assertEquals(5_000L, state.minIntervalMs)
        assertEquals(8, state.maxRequestsPerMinute)
    }
}
