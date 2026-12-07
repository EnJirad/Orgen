package com.orqen.harness.ui

import androidx.compose.ui.graphics.Color
import com.orqen.harness.model.WorkspaceEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The green → yellow → red status ramp and the "recently edited" ordering it feeds. */
class FileFreshnessHeatTest {
    private val now = 1_700_000_000_000L

    private fun red(argb: Int) = (argb shr 16) and 0xFF
    private fun green(argb: Int) = (argb shr 8) and 0xFF
    private fun blue(argb: Int) = argb and 0xFF

    @Test fun brandNewIsGreenAndAWeekOldIsRed() {
        assertEquals(0xFF22C55E.toInt(), freshnessHeatArgb(0L))
        assertEquals(0xFFEF4444.toInt(), freshnessHeatArgb(FRESHNESS_OLD_MS))
        // Anything older than a week stays at the red end instead of drifting further.
        assertEquals(0xFFEF4444.toInt(), freshnessHeatArgb(FRESHNESS_OLD_MS * 4L))
    }

    @Test fun theRampWarmsMonotonicallyAsTheEditAges() {
        val samples = listOf(
            0L,
            FRESHNESS_LIVE_MS / 2L,
            FRESHNESS_LIVE_MS,
            FRESHNESS_RECENT_MS,
            FRESHNESS_TODAY_MS,
            FRESHNESS_OLD_MS,
        ).map(::freshnessHeatArgb)

        // Warmth (red minus green) climbs from negative for green, through yellow, to red.
        val warmth = samples.map { red(it) - green(it) }
        warmth.zipWithNext().forEach { (cooler, warmer) ->
            assertTrue("the ramp must get warmer as the edit ages: $cooler -> $warmer", warmer > cooler)
        }
    }

    @Test fun anEditInsideTheRecentWindowIsStillYellowish() {
        val color = freshnessHeatArgb((FRESHNESS_RECENT_MS + FRESHNESS_TODAY_MS) / 2L)
        // Halfway between the 3 h and 24 h stops: yellow has a high red and green, low blue.
        assertTrue(red(color) > 150)
        assertTrue(green(color) > 100)
        assertTrue(blue(color) < 90)
    }

    @Test fun blendingRespectsItsEndpointsAndClampsTheFraction() {
        val from = 0xFF112233.toInt()
        val to = 0xFFAABBCC.toInt()
        assertEquals(from, blendArgb(from, to, 0f))
        assertEquals(to, blendArgb(from, to, 1f))
        assertEquals(from, blendArgb(from, to, -2f))
        assertEquals(to, blendArgb(from, to, 5f))
    }

    @Test fun unknownTimestampsStayGreyInsteadOfLookingFresh() {
        assertEquals(-1L, freshnessAgeMillis(0L, now))
        assertEquals(Color(FRESHNESS_UNKNOWN_ARGB), freshnessHeatColor(0L, now))
    }

    @Test fun aFutureEditIsTreatedAsBrandNewInsteadOfNegativeAge() {
        assertEquals(0L, freshnessAgeMillis(now + 90_000L, now))
        assertEquals(Color(freshnessHeatArgb(0L)), freshnessHeatColor(now + 90_000L, now))
    }

    @Test fun recencyOrderPutsTheNewestSiblingFirstAndKeepsParentsAboveChildren() {
        val entries = listOf(
            entry("a", isDirectory = true, modified = 100L),
            entry("a/x.txt", modified = 200L),
            entry("b", isDirectory = true, modified = 300L),
            entry("b/y.txt", modified = 50L),
            entry("z.txt", modified = 400L),
        )

        val ordered = orderEntriesByRecency(entries).map { it.path }

        // Files and folders at the root: newest first.
        assertEquals(listOf("z.txt", "b", "b/y.txt", "a", "a/x.txt"), ordered)
        // Every folder still appears above the children it contains.
        ordered.forEachIndexed { index, path ->
            if (path.contains('/')) {
                val parent = path.substringBeforeLast('/')
                assertTrue(
                    "parent $parent must come before $path",
                    ordered.indexOf(parent) < index,
                )
            }
        }
    }

    @Test fun orderingNeverLosesOrDuplicatesAnEntry() {
        val entries = listOf(
            entry("root.txt", modified = 1L),
            entry("folder", isDirectory = true, modified = 2L),
            entry("folder/child.txt", modified = 3L),
        )
        val ordered = orderEntriesByRecency(entries)
        assertEquals(entries.size, ordered.size)
        assertEquals(entries.map { it.path }.toSet(), ordered.map { it.path }.toSet())
    }

    private fun entry(path: String, isDirectory: Boolean = false, modified: Long) = WorkspaceEntry(
        path = path,
        name = path.substringAfterLast('/'),
        isDirectory = isDirectory,
        depth = path.count { it == '/' },
        modifiedAtMillis = modified,
    )
}
