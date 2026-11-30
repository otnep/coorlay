package com.coorlay.coolray

import org.junit.Assert.*
import org.junit.Test

class ConnectionCallModeTest {
    @Test fun newConnectionNeedsChoice() {
        assertNull(ConnectionCallMode().bluetooth)
    }
    @Test fun retryKeepsChoiceButDisconnectClearsIt() {
        val mode = ConnectionCallMode()
        mode.choose(true)
        mode.stopped(false)
        assertEquals(true, mode.bluetooth)
        mode.stopped(true)
        assertNull(mode.bluetooth)
    }
    @Test fun freshManualConnectionAsksAgainAfterTransportFailure() {
        val mode = ConnectionCallMode()
        mode.choose(true)
        mode.stopped(false)
        mode.begin(manual = true)
        assertNull(mode.bluetooth)
    }
    @Test fun automaticRetryKeepsTheSelectedRoute() {
        val mode = ConnectionCallMode()
        mode.choose(true)
        mode.begin(manual = false)
        assertEquals(true, mode.bluetooth)
    }
    @Test fun ordinaryModeIsAChoiceToo() {
        val mode = ConnectionCallMode()
        mode.choose(false)
        assertEquals(false, mode.bluetooth)
    }
}
