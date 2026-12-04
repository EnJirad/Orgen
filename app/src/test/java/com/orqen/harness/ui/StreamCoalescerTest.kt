package com.orqen.harness.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamCoalescerTest {

    private class Clock(var now: Long = 0L) {
        fun advance(millis: Long) {
            now += millis
        }
    }

    @Test
    fun firstDeltaIsEmittedImmediately() {
        val clock = Clock()
        val coalescer = StreamCoalescer(intervalMillis = 40L, clock = { clock.now })

        assertEquals("Hel", coalescer.append("Hel"))
        assertFalse(coalescer.hasPending())
    }

    @Test
    fun deltasInsideTheIntervalAreBatched() {
        val clock = Clock()
        val coalescer = StreamCoalescer(intervalMillis = 40L, clock = { clock.now })

        assertEquals("Hel", coalescer.append("Hel"))
        clock.advance(10)
        assertNull(coalescer.append("lo "))
        assertNull(coalescer.append("world"))
        assertTrue(coalescer.hasPending())

        clock.advance(30)
        assertEquals("lo world", coalescer.drain())
        assertFalse(coalescer.hasPending())
    }

    @Test
    fun drainNeverLosesText() {
        val clock = Clock()
        val coalescer = StreamCoalescer(intervalMillis = 40L, clock = { clock.now })

        // The first delta leaves immediately; everything after it waits for the interval.
        assertEquals("a", coalescer.append("a"))
        assertNull(coalescer.append("b"))
        assertNull(coalescer.append("c"))
        assertTrue(coalescer.hasPending())

        assertEquals("bc", coalescer.drain())
        assertEquals("", coalescer.drain())
        assertFalse(coalescer.hasPending())
    }

    @Test
    fun dueTimeCountsDownFromTheLastEmit() {
        val clock = Clock()
        val coalescer = StreamCoalescer(intervalMillis = 40L, clock = { clock.now })

        assertNull(coalescer.millisUntilDue())
        coalescer.append("a")
        assertNull(coalescer.millisUntilDue())

        clock.advance(10)
        coalescer.append("b")
        assertEquals(30L, coalescer.millisUntilDue())

        clock.advance(35)
        assertEquals(0L, coalescer.millisUntilDue())
    }

    @Test
    fun resetDropsBufferedTextAndRestartsImmediately() {
        val clock = Clock()
        val coalescer = StreamCoalescer(intervalMillis = 40L, clock = { clock.now })

        coalescer.append("a")
        coalescer.append("b")
        coalescer.reset()

        assertFalse(coalescer.hasPending())
        assertEquals("next", coalescer.append("next"))
    }

    @Test
    fun emptyTextIsIgnored() {
        val coalescer = StreamCoalescer(clock = { 0L })

        assertNull(coalescer.append(""))
        assertFalse(coalescer.hasPending())
    }
}
