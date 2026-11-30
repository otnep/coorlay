package com.coorlay.media

import org.junit.Assert.*
import org.junit.Test

class CallEchoSuppressorTest {
    private fun pcm(value: Int, samples: Int = 1600) = ByteArray(samples * 2).also { bytes ->
        for (i in 0 until samples) { bytes[i*2] = value.toByte(); bytes[i*2+1] = (value shr 8).toByte() }
    }
    private fun last(bytes: ByteArray) = (bytes[bytes.size-2].toInt() and 255) or (bytes.last().toInt() shl 8)
    @Test fun disabledPreservesMicrophoneEvenDuringPlayback() {
        val suppressor = CallEchoSuppressor(false) { 0L }
        val mic = pcm(-3000)
        suppressor.playback(pcm(5000), 0, 3200); suppressor.capture(mic, mic.size)
        assertEquals(-3000, last(mic))
    }
    @Test fun silenceDoesNotSuppressAndNormalSpeechPasses() {
        val suppressor = CallEchoSuppressor(true) { 0L }
        suppressor.playback(pcm(0), 0, 3200)
        val mic = pcm(3000); suppressor.capture(mic, mic.size)
        assertEquals(3000, last(mic))
    }
    @Test fun queuedPlaybackKeepsMicrophoneAttenuatedUntilAudioHasFinished() {
        var time = 0L
        val suppressor = CallEchoSuppressor(true) { time }
        suppressor.playback(pcm(5000), 0, 3200, 800)
        time = 500
        val echo = pcm(3000); suppressor.capture(echo, echo.size)
        assertTrue(last(echo) < 100)
        time = 801
        val speech = pcm(3000, 8000); suppressor.capture(speech, speech.size)
        assertTrue(last(speech) > 2990)
    }
    @Test fun playbackSuppressesEchoAndReleaseRestoresMicrophone() {
        var time = 0L
        val suppressor = CallEchoSuppressor(true) { time }
        suppressor.playback(pcm(5000), 0, 3200)
        val echo = pcm(-3000); suppressor.capture(echo, echo.size)
        assertTrue(kotlin.math.abs(last(echo)) < 100)
        time = 601
        val mic = pcm(3000, 8000); suppressor.capture(mic, mic.size)
        assertTrue(last(mic) > 2990)
    }
    @Test fun quieterWordEndingKeepsSuppressionThroughAcousticTail() {
        var time = 0L
        val suppressor = CallEchoSuppressor(true) { time }
        suppressor.playback(pcm(5000), 0, 3200)
        time = 400
        suppressor.playback(pcm(150), 0, 3200)
        time = 800
        val echo = pcm(3000); suppressor.capture(echo, echo.size)
        assertTrue(last(echo) < 100)
        time = 1001
        val speech = pcm(3000, 8000); suppressor.capture(speech, speech.size)
        assertTrue(last(speech) > 2990)
    }
    @Test fun shorterQueueEstimateCannotShortenExistingProtection() {
        var time = 0L
        val suppressor = CallEchoSuppressor(true) { time }
        suppressor.playback(pcm(5000), 0, 3200, 1400)
        time = 100
        suppressor.playback(pcm(5000), 0, 3200, 600)
        time = 1000
        val echo = pcm(3000); suppressor.capture(echo, echo.size)
        assertTrue(last(echo) < 100)
    }
    @Test fun delayedPlaybackStartRearmsProtectionAfterPrebufferWait() {
        var time = 0L
        val suppressor = CallEchoSuppressor(true) { time }
        suppressor.playback(pcm(5000), 0, 3200)
        time = 1000
        suppressor.extendPlayback(700)
        time = 1600
        val echo = pcm(3000); suppressor.capture(echo, echo.size)
        assertTrue(last(echo) < 100)
        time = 1701
        val speech = pcm(3000, 8000); suppressor.capture(speech, speech.size)
        assertTrue(last(speech) > 2990)
    }
}
