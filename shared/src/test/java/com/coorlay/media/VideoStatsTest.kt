package com.coorlay.media

import org.junit.Assert.*
import org.junit.Test

class VideoStatsTest {
    @Test fun relativeSenderLagSeparatesSparseFramesFromQueuedFramesAndExpiresAfterIdle() {
        val ms = 1_000_000L
        var clock = 50_000 * ms
        val stats = VideoStats(nanoTime = { clock }, logcat = false)
        fun window(vararg delays: Long): String {
            for (delay in delays) {
                stats.onReceived(1024, clock + 7_000_000 * ms, clock + delay * ms)
            }
            clock += 5_000 * ms
            return checkNotNull(stats.logIfDue())
        }
        assertTrue(window(10, 25).endsWith(" senderLag min=0ms max=15ms"))
        assertTrue(window(12).endsWith(" senderLag min=2ms max=2ms"))
        assertTrue(window(1710, 6810).endsWith(" senderLag min=1700ms max=6800ms"))
        assertTrue(window(6810, 10).endsWith(" senderLag min=0ms max=6800ms"))
        repeat(12) { assertFalse(window().contains("senderLag")) }
        assertTrue(window(900).endsWith(" senderLag min=0ms max=0ms"))
        stats.onReceived(1, senderNanos = clock)
        stats.onReceived(1, arrivalNanos = clock)
        assertFalse(window().contains("senderLag"))
    }

    @Test fun fiveSecondWindowsTrackReceivedAndRenderedFramesIndependently() {
        var now = 0L
        val stats = VideoStats(nanoTime = { now }, logcat = false)
        fun window(received: Int, shown: Int): String {
            val start = now
            for (i in 1..received) {
                now = start + i * 5_000_000_000L / received
                stats.onReceived(1024)
                if (i <= shown) stats.onRendered()
                if (i < received) assertNull(stats.logIfDue())
            }
            return checkNotNull(stats.logIfDue()).replace(',', '.')
        }
        assertTrue(window(300, 300).contains("rx=60.0fps shown=60.0fps"))
        assertTrue(window(300, 200).contains("rx=60.0fps shown=40.0fps"))
        assertTrue(window(150, 150).contains("rx=30.0fps shown=30.0fps"))
        now += 5_000_000_000L
        assertTrue(checkNotNull(stats.logIfDue()).replace(',', '.').contains("rx=0.0fps shown=0.0fps"))
    }
}
