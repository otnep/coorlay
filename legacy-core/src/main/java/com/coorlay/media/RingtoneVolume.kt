package com.coorlay.media

/** Level of the iPhone ringtone relative to the head unit's ring channel. Never changes system volume. */
class RingtoneVolume(initialPercent: Int = DEFAULT) {
    @Volatile var percent = initialPercent.coerceIn(0, MAX)
        set(value) { field = value.coerceIn(0, MAX) }

    /** Decoded little-endian PCM. Limit the whole packet by its peak, preserving stereo balance. */
    internal fun apply(bytes: ByteArray, offset: Int, length: Int, peak: Int) {
        val requested = percent
        if (requested == 100 || peak == 0) return
        // Never clip or wrap -32768 into a positive sample. A full-scale packet needs no boost.
        val gain = minOf(requested / 100.0, maxOf(1.0, 32767.0 / peak))
        if (gain == 1.0) return
        var i = offset
        while (i + 1 < offset + length) {
            val sample = (bytes[i].toInt() and 0xff) or (bytes[i + 1].toInt() shl 8)
            val scaled = Math.round(sample * gain).toInt()
            bytes[i] = scaled.toByte()
            bytes[i + 1] = (scaled shr 8).toByte()
            i += 2
        }
    }

    companion object {
        const val DEFAULT = 100
        const val MAX = 200
    }
}
