package com.coorlay.orchestration

/** Keep Wi-Fi confirmation, Bluetooth handoff and power-off tied to the same AirPlay session. */
internal class WirelessConnectionProof<S : Any> {
    private var generation = -1
    private var session: S? = null
    private var authenticatedSession: S? = null
    private var requested = false
    private var handedOff = false
    private var powerOffScheduled = false
    private var rendered = false
    private var confirmation: (() -> Unit)? = null

    @Synchronized fun begin(generation: Int, confirmation: () -> Unit) {
        clear()
        this.generation = generation
        this.confirmation = confirmation
    }

    @Synchronized fun activate(generation: Int, session: S) {
        if (this.generation != generation || this.session === session) return
        this.session = session
        // A type-130 SETUP can finish before RECORD on this same session.
        if (authenticatedSession !== session) authenticatedSession = null
        requested = false
        handedOff = false
        powerOffScheduled = false
        rendered = false
    }

    @Synchronized fun authenticated(generation: Int, session: S) {
        if (this.generation != generation || (this.session != null && this.session !== session)) return
        authenticatedSession = session
        confirmIfReady()
    }

    @Synchronized fun tunnelClosed(generation: Int) {
        if (this.generation != generation) return
        authenticatedSession = null
        handedOff = false
        powerOffScheduled = false
    }

    @Synchronized fun active(generation: Int): Boolean = this.generation == generation && session != null

    @Synchronized fun request(generation: Int, session: S): Boolean {
        if (this.generation != generation || this.session !== session || requested) return false
        requested = true
        return true
    }

    @Synchronized fun waiting(generation: Int, session: S): Boolean =
        this.generation == generation && this.session === session && requested && !handedOff

    @Synchronized fun takeHandoff(generation: Int, session: S): Boolean {
        if (!waiting(generation, session) || authenticatedSession !== session) return false
        handedOff = true
        return true
    }

    @Synchronized fun handedOff(generation: Int, session: S): Boolean =
        this.generation == generation && this.session === session && handedOff

    @Synchronized fun takePowerOff(generation: Int, session: S): Boolean {
        if (!handedOff(generation, session) || !rendered || powerOffScheduled) return false
        powerOffScheduled = true
        return true
    }

    @Synchronized fun rendered(generation: Int, session: S) {
        if (this.generation != generation || this.session !== session) return
        rendered = true
        confirmIfReady()
    }

    @Synchronized fun hasRenderedFrame(generation: Int): Boolean =
        this.generation == generation && session != null && rendered

    @Synchronized fun end(generation: Int, session: S) {
        if (this.generation != generation) return
        if (authenticatedSession === session) tunnelClosed(generation)
        if (this.session !== session) return
        this.session = null
        requested = false
        rendered = false
    }

    @Synchronized fun clear() {
        generation = -1
        session = null
        authenticatedSession = null
        requested = false
        handedOff = false
        powerOffScheduled = false
        rendered = false
        confirmation = null
    }

    private fun confirmIfReady() {
        if (session == null || authenticatedSession !== session || !rendered) return
        val callback = confirmation ?: return
        confirmation = null
        callback()
    }
}
