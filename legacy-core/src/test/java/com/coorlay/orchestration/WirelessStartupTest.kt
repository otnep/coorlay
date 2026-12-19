package com.coorlay.orchestration

import org.junit.Assert.*
import org.junit.Test

class WirelessStartupTest {
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val stages = mutableListOf<WirelessWait>()
    private val failures = mutableListOf<WirelessWait>()
    private fun start(h50: Boolean = true) = WirelessStartup(h50, { delay, task -> timers.add(delay to task) },
        stages::add, failures::add)

    @Test fun noStartSessionAfterWifiConfigurationEndsEvenWithRepeatedCredentials() {
        val run = start()
        repeat(3) { run.configured() }
        assertEquals(45000L, timers.single().first)
        timers.single().second.invoke()
        run.started()
        run.accepted()
        assertEquals(listOf(WirelessWait.START_SESSION), failures)
        assertEquals(1, timers.size)
    }

    @Test fun retransmissionsDoNotPostponeFirstTcpAndExpiredStagesCannotFailAgain() {
        val run = start()
        run.configured()
        repeat(3) { run.started(); run.configured() }
        assertEquals(listOf(45000L, 30000L), timers.map { it.first })
        timers[0].second.invoke()
        assertTrue(failures.isEmpty())
        timers[1].second.invoke()
        run.accepted()
        run.stop()
        assertEquals(listOf(WirelessWait.AIRPLAY), failures)
        assertEquals(2, stages.size)
    }

    @Test fun acceptedTcpWithoutFirstFrameIsNotAJoinFailure() {
        val run = start()
        run.started()
        repeat(2) { run.accepted() }
        timers.forEach { it.second.invoke() }
        assertEquals(listOf(WirelessWait.AIRPLAY, WirelessWait.FIRST_FRAME), stages)
        assertEquals(listOf(WirelessWait.FIRST_FRAME), failures)
    }

    @Test fun cancellationAndFirstFrameRetireAllTimers() {
        for (stage in 0..3) {
            val run = start()
            run.configured()
            if (stage == 3) run.accepted()
            if (stage > 0) run.started()
            if (stage > 1) run.accepted()
            run.stop()
        }
        timers.forEach { it.second.invoke() }
        assertTrue(failures.isEmpty())
    }

    @Test fun otherTransportsOnlyWatchFirstTcp() {
        val run = start(false)
        run.configured()
        run.started()
        run.accepted()
        timers.single().second.invoke()
        assertTrue(stages.isEmpty())
        assertTrue(failures.isEmpty())
        start(false).started()
        timers.last().second.invoke()
        assertEquals(listOf(WirelessWait.AIRPLAY), failures)
    }
}
