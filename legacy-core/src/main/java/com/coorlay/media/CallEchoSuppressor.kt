package com.coorlay.media

/** Half-duplex echo suppression, not an adaptive echo canceller. Uses rendered far-end PCM activity. */
internal class CallEchoSuppressor(private val enabled: Boolean, private val report: (String) -> Unit = {},
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    @Volatile private var suppressUntil = Long.MIN_VALUE
    private var attenuated = false
    private var gain = 1f // capture thread only

    fun playback(bytes: ByteArray, offset: Int, length: Int, holdMillis: Long = 600): Boolean {
        if (!enabled || length < 2) return false
        var energy = 0.0
        var count = 0
        var i = offset
        while (i + 1 < offset + length) {
            val sample = (bytes[i].toInt() and 255) or (bytes[i + 1].toInt() shl 8)
            energy += sample.toDouble() * sample
            count++; i += 2
        }
        // Ignore silence/low decoder noise; include queued playback and acoustic tail.
        val audible = count > 0 && energy / count > 100.0 * 100.0
        if (audible) extendPlayback(holdMillis)
        return audible
    }

    /** Never let a shorter packet/queue estimate reopen the microphone prematurely. */
    @Synchronized fun extendPlayback(holdMillis: Long) {
        if (enabled) suppressUntil = maxOf(suppressUntil, now() + holdMillis.coerceIn(600, 3000))
    }

    fun capture(bytes: ByteArray, length: Int) {
        if (!enabled) return
        val suppress = now() < suppressUntil
        if (suppress != attenuated) {
            attenuated = suppress
            report("CALL-ECHO microphone " + if (suppress) "attenuated during far-end playback" else "restored after far-end playback")
        }
        val target = if (suppress) 0.02f else 1f
        var i = 0
        while (i + 1 < length) {
            gain += (target - gain) * (if (target < gain) 0.08f else 0.002f)
            val sample = (bytes[i].toInt() and 255) or (bytes[i + 1].toInt() shl 8)
            val scaled = (sample * gain).toInt().coerceIn(-32768, 32767)
            bytes[i] = scaled.toByte(); bytes[i + 1] = (scaled shr 8).toByte()
            i += 2
        }
    }
}
