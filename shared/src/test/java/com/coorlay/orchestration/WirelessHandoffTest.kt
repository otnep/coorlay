package com.coorlay.orchestration

import com.coorlay.transport.Iap2WirelessControlTerminal.CHANNEL_CLOSED
import com.coorlay.transport.Iap2WirelessControlTerminal.TIMED_OUT
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class WirelessHandoffTest {
    private val session = Any()
    private val proof = WirelessConnectionProof<Any>().apply { begin(1) {} }

    @Test fun firstFrameAndWatchdogFallbackAreNotAPowerOffPermit() {
        proof.activate(1, session)
        proof.rendered(1, session)
        assertTrue(proof.request(1, session))
        assertTrue(proof.hasRenderedFrame(1))
        assertTrue(proof.waiting(1, session))
        assertFalse(proof.takeHandoff(1, session))
        assertFalse(proof.takePowerOff(1, session))
        // A late authenticated tunnel is still allowed to complete this handoff.
        proof.authenticated(1, session)
        assertTrue(proof.takeHandoff(1, session))
        assertTrue(proof.takePowerOff(1, session))
    }

    @Test fun handoffNeedsPhoneAndAuthenticationInEitherOrderAndPowerOffAlsoNeedsVideo() {
        for (requestFirst in listOf(false, true)) {
            proof.begin(1) {}
            proof.activate(1, session)
            if (requestFirst) assertTrue(proof.request(1, session)) else proof.authenticated(1, session)
            assertFalse(proof.takeHandoff(1, session))
            if (requestFirst) proof.authenticated(1, session) else assertTrue(proof.request(1, session))
            assertTrue(proof.takeHandoff(1, session))
            assertFalse(proof.request(1, session))
            assertFalse(proof.takeHandoff(1, session))
            assertFalse(proof.takePowerOff(1, session))
            proof.rendered(1, session)
            assertTrue(proof.takePowerOff(1, session))
            assertFalse(proof.takePowerOff(1, session))
            proof.tunnelClosed(1)
            assertFalse(proof.handedOff(1, session))
            assertFalse(proof.takePowerOff(1, session))
        }
    }

    @Test fun staleChannelAndOldCallbacksCannotAuthorizeRetries() {
        proof.authenticated(1, session)
        proof.activate(1, session)
        proof.request(1, session)
        assertTrue(proof.takeHandoff(1, session))
        val next = Any()
        proof.activate(1, next)
        proof.rendered(1, next)
        proof.end(1, session)
        proof.authenticated(1, session)
        assertFalse(proof.handedOff(1, session))
        assertFalse(proof.request(1, session))
        assertTrue(proof.request(1, next))
        assertFalse(proof.takeHandoff(1, next))
        proof.authenticated(1, next)
        assertTrue(proof.takeHandoff(1, next))
        proof.begin(2) {}
        assertFalse(proof.handedOff(1, next))
        assertFalse(proof.active(1))
        assertFalse(proof.request(1, next))
    }

    @Test fun bothFormsOfRfcommLossPreserveAnActiveAirPlaySessionWithoutATunnel() {
        proof.activate(1, session)
        proof.rendered(1, session)
        assertEquals(CHANNEL_CLOSED, runBluetoothBootstrap({ proof.active(1) }, { true }) { CHANNEL_CLOSED })
        assertEquals(CHANNEL_CLOSED, runBluetoothBootstrap({ proof.active(1) }, { true }) {
            throw IOException("iAP2 link ended")
        })
        assertTrue(proof.hasRenderedFrame(1))
        assertFalse(proof.takePowerOff(1, session))
    }

    @Test fun bootstrapLossBeforeRecordAndAfterTeardownStillFails() {
        for (ended in listOf(false, true)) {
            if (ended) {
                proof.activate(1, session)
                proof.end(1, session)
            }
            assertThrows(IOException::class.java) {
                runBluetoothBootstrap({ proof.active(1) }, { true }) { CHANNEL_CLOSED }
            }
            val error = IOException("iAP2 link ended")
            assertSame(error, assertThrows(IOException::class.java) {
                runBluetoothBootstrap({ proof.active(1) }, { true }) { throw error }
            })
        }
    }

    @Test fun liveAirPlayDoesNotMaskOtherFailures() {
        assertEquals(TIMED_OUT, runBluetoothBootstrap({ true }, { false }) { TIMED_OUT })
        assertThrows(IOException::class.java) {
            runBluetoothBootstrap({ true }, { false }) { throw IOException("other I/O") }
        }
        assertThrows(IllegalStateException::class.java) {
            runBluetoothBootstrap({ true }, { true }) { error("control bug") }
        }
        assertThrows(AssertionError::class.java) {
            runBluetoothBootstrap({ true }, { true }) { throw AssertionError() }
        }
    }
}
