package com.orqen.harness.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FileFreshnessTest {
    private val now = 1_700_000_000_000L

    @Test fun recentEditsStartLiveAndTurnWarmerAsTheyAge() {
        assertEquals(FreshnessTier.LIVE, freshnessTier(now - 30_000L, now))
        assertEquals(FreshnessTier.LIVE, freshnessTier(now - FRESHNESS_LIVE_MS, now))
        assertEquals(FreshnessTier.RECENT, freshnessTier(now - FRESHNESS_LIVE_MS - 1L, now))
        assertEquals(FreshnessTier.TODAY, freshnessTier(now - FRESHNESS_RECENT_MS - 1L, now))
        assertEquals(FreshnessTier.OLD, freshnessTier(now - FRESHNESS_TODAY_MS - 1L, now))
        assertEquals(FreshnessTier.STALE, freshnessTier(now - FRESHNESS_OLD_MS - 1L, now))
    }

    @Test fun unknownAndFutureTimestampsNeverExplode() {
        assertEquals(FreshnessTier.UNKNOWN, freshnessTier(0L, now))
        assertEquals(FreshnessTier.UNKNOWN, freshnessTier(-5L, now))
        // Clock skew or a file dated slightly in the future is treated as brand new.
        assertEquals(FreshnessTier.LIVE, freshnessTier(now + 60_000L, now))
    }
}
