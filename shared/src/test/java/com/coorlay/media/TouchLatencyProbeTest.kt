package com.coorlay.media

import org.junit.Assert.*
import org.junit.Test

class TouchLatencyProbeTest {
    private val ms = 1_000_000L

    @Test fun stoppedSessionCannotContributeAnOldTouchOrSendTime() {
        val old = TouchLatencyProbe()
        old.onTouchSent(1000 * ms, 8 * ms)
        val current = TouchLatencyProbe()
        assertFalse(current.requestRefresh(31_000 * ms))
        current.onTouchSent(31_000 * ms, 1 * ms)
        assertNull(current.onFrame(30_999 * ms))
        assertEquals(TouchLatencyProbe.Sample(638 * ms, 1 * ms), current.onFrame(31_638 * ms))
        assertNull(current.onFrame(32_000 * ms))
    }

    @Test fun noRefreshForIdleScreenOrAnsweredTouch() {
        val probe = TouchLatencyProbe()
        assertFalse(probe.requestRefresh(60_000 * ms))
        probe.onTouchSent(60_001 * ms, ms)
        probe.onFrame(60_101 * ms)
        assertFalse(probe.requestRefresh(70_000 * ms))
    }

    @Test fun draggingDoesNotExtendGapOrFloodKeyframeCommands() {
        val probe = TouchLatencyProbe()
        probe.onTouchSent(1000 * ms, 2 * ms)
        probe.onTouchSent(2500 * ms, 4 * ms)
        assertFalse(probe.requestRefresh(2999 * ms))
        assertTrue(probe.requestRefresh(3000 * ms))
        probe.onTouchSent(4000 * ms, 2 * ms)
        assertFalse(probe.requestRefresh(9000 * ms))
        assertEquals(TouchLatencyProbe.Sample(8400 * ms, 4 * ms), probe.onFrame(9400 * ms))
        probe.onTouchSent(9500 * ms, ms)
        assertFalse(probe.requestRefresh(12_999 * ms))
        assertTrue(probe.requestRefresh(13_000 * ms))
        assertFalse(probe.requestRefresh(32_000 * ms))
    }

    @Test fun latencyReportResetsBetweenWindows() {
        var clock = 0L
        val stats = VideoStats(nanoTime = { clock }, logcat = false)
        stats.onTouchLatency(638 * ms, 2 * ms)
        stats.onReceived(123)
        clock = 5000 * ms
        assertTrue(stats.logIfDue()!!.contains("touch2frame avg=638ms max=638ms n=1 touchSendMax=2ms"))
        clock += 5000 * ms
        stats.onReceived(456)
        assertTrue(stats.logIfDue()!!.contains("touch2frame avg=-1ms max=0ms n=0 touchSendMax=0ms"))
    }
}
