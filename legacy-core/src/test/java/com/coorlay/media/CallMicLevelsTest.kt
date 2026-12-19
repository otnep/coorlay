package com.coorlay.media

import org.junit.Assert.*
import org.junit.Test

class CallMicLevelsTest {
    @Test fun signedExtremesCountBothRailsAndBypassLeavesTheSamplesAlone() {
        val reports = mutableListOf<String>()
        val levels = CallMicLevels(20) { reports.add(it) }
        val mixed = byteArrayOf(0, -128, -1, 127, 0, 0, -1, -1)
        val saved = mixed.copyOf()
        levels.process(mixed, null)
        levels.flush()
        assertArrayEquals(saved, mixed)
        assertEquals("CALL mic level: rms=-3.0dBFS peak=0.0dBFS fullScale=2/4 sentRms=-3.0dBFS", reports.single())
    }

    @Test fun oneWindowHoldsFiveSecondsWithoutOverflowAndResetsForSilence() {
        val reports = mutableListOf<String>()
        val levels = CallMicLevels(20) { reports.add(it) }
        val full = ByteArray(640) { if (it % 2 == 0) 0 else -128 }
        repeat(249) { levels.process(full, null) }
        assertTrue(reports.isEmpty())
        levels.process(full, null)
        assertTrue(reports.single().contains("rms=0.0dBFS peak=0.0dBFS fullScale=80000/80000"))
        levels.process(ByteArray(640), null)
        levels.flush()
        levels.flush()
        assertEquals(2, reports.size)
        assertTrue(reports.last().contains("rms=-120.0dBFS peak=-120.0dBFS fullScale=0/320"))
    }
}
