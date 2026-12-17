package com.coorlay.media

import org.junit.Assert.*
import org.junit.Test

class VideoStatsTest {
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
