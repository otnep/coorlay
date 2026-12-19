package com.coorlay.orchestration

enum class WirelessWait(val seconds: Int, val failure: String) {
    START_SESSION(45, "No CarPlay StartSession request after Wi-Fi configuration"),
    AIRPLAY(30, "The iPhone did not connect to AirPlay after StartSession"),
    FIRST_FRAME(30, "No first CarPlay frame after the AirPlay connection"),
}

/** One instance per Bluetooth bootstrap. Retransmitted iAP2 messages never extend a deadline. */
internal class WirelessStartup(
    private val watchHotspot: Boolean,
    private val schedule: (Long, () -> Unit) -> Unit,
    private val waiting: (WirelessWait) -> Unit,
    private val timeout: (WirelessWait) -> Unit,
) {
    private var stage: WirelessWait? = null
    private var tcp = false
    private var done = false

    @Synchronized fun configured() {
        if (watchHotspot && stage == null) arm(WirelessWait.START_SESSION)
    }

    @Synchronized fun started() {
        if (stage == null || stage == WirelessWait.START_SESSION) {
            if (!tcp) arm(WirelessWait.AIRPLAY)
            else if (watchHotspot) arm(WirelessWait.FIRST_FRAME)
        }
    }

    @Synchronized fun accepted() {
        tcp = true
        if (!watchHotspot) done = true
        else if (stage == WirelessWait.AIRPLAY) arm(WirelessWait.FIRST_FRAME)
    }

    @Synchronized fun stop() { done = true }

    private fun arm(next: WirelessWait) {
        if (done) return
        stage = next
        if (watchHotspot) waiting(next)
        schedule(next.seconds * 1000L) {
            synchronized(this) {
                if (!done && stage == next) {
                    done = true
                    timeout(next)
                }
            }
        }
    }
}
