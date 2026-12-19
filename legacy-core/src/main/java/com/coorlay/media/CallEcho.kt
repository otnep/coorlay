package com.coorlay.media

import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.CountDownLatch

/** One per telephony stream, whichever direction the phone starts first. */
internal class CallPlayback(val ready: CountDownLatch = CountDownLatch(1), val echo: CallEcho? = null)

/** Call PCM after the Android recording path, immediately before encoding.
 * Full-scale values here are a clue, not proof of clipping in the microphone hardware. */
internal class CallMicLevels(private val frameMillis: Int, private val report: (String) -> Unit) {
    private var inputPower = 0L
    private var outputPower = 0L
    private var samples = 0
    private var peak = 0
    private var fullScale = 0
    private var duration = 0

    fun process(pcm: ByteArray, echo: CallEcho?) {
        val input = power(pcm, true)
        inputPower += input
        val changed = echo?.capture(pcm) == true
        outputPower += if (changed) power(pcm, false) else input
        samples += pcm.size / 2
        duration += frameMillis
        if (duration >= 5000) flush()
    }

    private fun power(pcm: ByteArray, measurePeak: Boolean): Long {
        var energy = 0L
        var i = 0
        while (i + 1 < pcm.size) {
            val v = (pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)
            energy += v * v
            if (measurePeak) {
                peak = maxOf(peak, Math.abs(v))
                if (v == 32767 || v == -32768) fullScale++
            }
            i += 2
        }
        return energy
    }

    fun flush() {
        if (samples == 0) return
        fun db(amplitude: Double) = if (amplitude == 0.0) -120.0 else 20 * Math.log10(amplitude / 32768)
        report(("CALL mic level: rms=%.1fdBFS peak=%.1fdBFS fullScale=%d/%d sentRms=%.1fdBFS").format(
            Locale.US, db(Math.sqrt(inputPower.toDouble() / samples)), db(peak.toDouble()),
            fullScale, samples, db(Math.sqrt(outputPower.toDouble() / samples))))
        inputPower = 0
        outputPower = 0
        samples = 0
        peak = 0
        fullScale = 0
        duration = 0
    }
}

/** Additional cancellation after the platform AEC. Never records samples to the journal. */
internal class CallEcho private constructor(private val state: ByteBuffer, private val report: (String) -> Unit) {
    @Volatile private var enabled = true
    @Volatile private var reference = false
    private var frames = 0
    private var aligned = 0
    private var filtered = 0
    private var offsetMs = -1
    private var maxUs = 0L
    private var slow = 0
    private val counters = IntArray(3)

    // Serialize all access to the native state. Neither IPC nor a blocking
    // AudioTrack write belongs under this lock. The direct buffer owns its storage.
    fun render(pcm: ByteArray, offset: Int, length: Int, rate: Int, channels: Int) {
        if (!enabled || rate != 16_000 || channels != 1) return
        try {
            synchronized(state) { NativeCallEcho.render(state, pcm, offset, length) }
            reference = true
        } catch (_: LinkageError) {
            disable("render unavailable")
        }
    }

    fun capture(pcm: ByteArray): Boolean {
        if (!enabled || !reference || pcm.size != 640) return false
        val start = System.nanoTime()
        val lag = try {
            synchronized(state) { NativeCallEcho.capture(state, pcm) }
        } catch (_: LinkageError) {
            disable("capture unavailable")
            return false
        }
        val us = (System.nanoTime() - start) / 1000
        if (lag >= 0) aligned++
        if (lag > 0) {
            filtered++
            offsetMs = lag / 16
        }
        maxUs = maxOf(maxUs, us)
        // Leave headroom for the Opus encoder on Dalvik.
        if (us > 12_000 && ++slow >= 8) disable("slow processing")
        if (++frames >= 250) flushStats()
        return lag > 0
    }

    fun flushStats() {
        if (frames == 0) return
        val details = if (!enabled) "" else try {
            synchronized(state) { NativeCallEcho.stats(state, counters) }
            " searches=${counters[0]} pathReused=${counters[1]} filteredFrozen=${counters[2]} slow=$slow"
        } catch (_: LinkageError) {
            ""
        }
        report("CALL residual echo: frames=$frames aligned=$aligned filtered=$filtered offsetMs=$offsetMs maxUs=$maxUs$details")
        frames = 0
        aligned = 0
        filtered = 0
        offsetMs = -1
        maxUs = 0
        slow = 0
    }

    private fun disable(reason: String) {
        enabled = false
        report("CALL residual echo bypass: $reason")
    }

    companion object {
        fun create(report: (String) -> Unit): CallEcho? = try {
            CallEcho(ByteBuffer.allocateDirect(NativeCallEcho.size()), report)
        } catch (_: LinkageError) {
            report("CALL residual echo bypass: native library unavailable")
            null
        }
    }
}

private object NativeCallEcho {
    init { System.loadLibrary("coorlay_echo") }
    @JvmStatic external fun size(): Int
    @JvmStatic external fun render(state: ByteBuffer, pcm: ByteArray, offset: Int, length: Int)
    @JvmStatic external fun capture(state: ByteBuffer, pcm: ByteArray): Int
    @JvmStatic external fun stats(state: ByteBuffer, counters: IntArray)
}
