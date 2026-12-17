package com.coorlay.orchestration

import org.junit.Assert.assertEquals
import org.junit.Test

class WirelessConnectionProofTest {
    @Test fun authenticationWithoutVideoDoesNotConfirm() {
        var saves = 0
        val proof = WirelessConnectionProof<Any>()
        proof.begin(1) { saves++ }
        val session = Any()
        proof.activate(1, session)
        proof.authenticated(1, session)
        assertEquals(0, saves)
    }

    @Test fun bothEventsAreRequiredInEitherOrderAndOnlySaveOnce() {
        for (videoFirst in listOf(true, false)) {
            var saves = 0
            val session = Any()
            val proof = WirelessConnectionProof<Any>()
            proof.begin(1) { saves++ }
            proof.activate(1, session)
            if (videoFirst) proof.rendered(1, session) else proof.authenticated(1, session)
            assertEquals(0, saves)
            if (videoFirst) proof.authenticated(1, session) else proof.rendered(1, session)
            proof.rendered(1, session)
            proof.authenticated(1, session)
            assertEquals(1, saves)
        }
    }

    @Test fun oldGenerationAndOldSessionCannotConfirmANewConnection() {
        var saves = 0
        val old = Any()
        val current = Any()
        val proof = WirelessConnectionProof<Any>()
        proof.begin(1) { saves++ }
        proof.activate(1, old)
        proof.authenticated(1, old)
        proof.begin(2) { saves++ }
        proof.activate(2, current)
        proof.rendered(1, old)
        proof.authenticated(1, old)
        proof.rendered(2, old)
        proof.authenticated(2, current)
        assertEquals(0, saves)
        proof.rendered(2, current)
        assertEquals(1, saves)
    }

    @Test fun endedOrClearedSessionCannotBeLearnedByLateCallbacks() {
        val session = Any()
        var saves = 0
        val proof = WirelessConnectionProof<Any>()
        proof.begin(1) { saves++ }
        proof.activate(1, session)
        proof.rendered(1, session)
        proof.end(1, session)
        proof.authenticated(1, session)
        proof.clear()
        proof.activate(1, session)
        proof.authenticated(1, session)
        proof.rendered(1, session)
        assertEquals(0, saves)
    }

    @Test fun replacementSessionNeedsItsOwnAuthenticationAndFrame() {
        val first = Any()
        val second = Any()
        var saves = 0
        val proof = WirelessConnectionProof<Any>()
        proof.begin(1) { saves++ }
        proof.activate(1, first)
        proof.authenticated(1, first)
        proof.activate(1, second)
        proof.rendered(1, second)
        proof.authenticated(1, first)
        assertEquals(0, saves)
        proof.authenticated(1, second)
        assertEquals(1, saves)
    }
}
