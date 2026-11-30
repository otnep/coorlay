package com.coorlay.media

/** Absolute output-sample history. Caller serializes access. No wall-clock or network timing. */
internal class CallPlaybackReference {
    private val ring = ShortArray(32000)
    var written = 0L; private set
    private var head = 0L
    private var stamp = 0L
    private var playing = false
    fun append(pcm: ByteArray, offset: Int, length: Int) {
        require(length % 2 == 0)
        for (i in offset until offset + length step 2) {
            ring[(written % ring.size).toInt()] = ((pcm[i].toInt() and 255) or (pcm[i+1].toInt() shl 8)).toShort()
            written++
        }
    }
    fun position(samples: Long, active: Boolean, now: Long) {
        head = samples.coerceIn(0, written); stamp = now; playing = active
    }
    fun frame(endNanos: Long, delaySamples: Int, out: ByteArray): Boolean {
        val estimate = head + (endNanos-stamp)*16000/1_000_000_000
        val ceiling = if (playing) written else head
        val first = estimate-delaySamples-out.size/2
        if (first >= 0 && first < written-ring.size) return false
        for (i in 0 until out.size/2) {
            val at = first+i
            if (at >= 0 && at < written-ring.size) return false
            val v = if (at < 0 || at >= ceiling) 0 else ring[(at % ring.size).toInt()].toInt()
            out[2*i]=v.toByte(); out[2*i+1]=(v shr 8).toByte()
        }
        return true
    }
}
