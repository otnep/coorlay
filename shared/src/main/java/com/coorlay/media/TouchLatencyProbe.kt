package com.coorlay.media

/** Per AirPlay session. Only an actual main-screen frame can satisfy an outstanding touch. */
internal class TouchLatencyProbe {
    data class Sample(val latencyNs: Long, val maxSendNs: Long)
    private var pendingTouchNs = 0L
    private var maxSendNs = 0L
    private var requested = false
    private var lastRequestNs: Long? = null

    @Synchronized fun onTouchSent(sentAtNs: Long, sendDurationNs: Long) {
        if (pendingTouchNs == 0L) pendingTouchNs = sentAtNs
        if (sendDurationNs > maxSendNs) maxSendNs = sendDurationNs
    }

    /** One request per gap, at most once per ten seconds even across successive gestures. */
    @Synchronized fun requestRefresh(nowNs: Long): Boolean {
        if (pendingTouchNs == 0L || requested || nowNs - pendingTouchNs < 2_000_000_000L) return false
        lastRequestNs?.let { if (nowNs - it < 10_000_000_000L) return false }
        requested = true
        lastRequestNs = nowNs
        return true
    }

    @Synchronized fun onFrame(nowNs: Long): Sample? {
        val touch = pendingTouchNs
        if (touch == 0L || nowNs < touch) return null
        pendingTouchNs = 0L
        requested = false
        return Sample(nowNs - touch, maxSendNs).also { maxSendNs = 0L }
    }
}
