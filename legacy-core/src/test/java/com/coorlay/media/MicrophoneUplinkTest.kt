package com.coorlay.media

import android.media.audiofx.AcousticEchoCanceler
import com.coorlay.airplay.AudioCodecKind
import com.coorlay.airplay.MicrophoneConfig
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioEffect

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class MicrophoneUplinkTest {
    private val playback = CountDownLatch(1)
    private val reports = LinkedBlockingQueue<String>()
    // Fail during setup without opening a device. The setup report marks when the worker reached it.
    private val microphone = MicrophoneUplink(
        MicrophoneConfig("telephony", 48_000, 1, 100, 20, InetAddress.getLoopbackAddress(), 1,
            ByteArray(32), AudioCodecKind.AAC_LC),
        { reports.add(it) },
        CallPlayback(playback),
    )

    @Test fun callDoesNotOpenMicrophoneUntilPlaybackStarts() {
        microphone.use {
            it.start()
            assertNull(reports.poll(50, TimeUnit.MILLISECONDS))
            playback.countDown()
            assertTrue(nextReport().startsWith("CALL microphone startup: playback=active"))
            assertEquals("Microphone unavailable: unsupported codec AAC_LC", nextReport())
        }
    }

    @Test fun callCanOpenMicrophoneWhenPlaybackDoesNotStart() {
        microphone.use {
            it.start()
            assertTrue(nextReport().startsWith("CALL microphone startup: playback=timed out"))
            assertEquals("Microphone unavailable: unsupported codec AAC_LC", nextReport())
        }
    }

    @Test fun endingCallCancelsPendingRecording() {
        microphone.use {
            it.start()
            assertNull(reports.poll(50, TimeUnit.MILLISECONDS))
        }
        playback.countDown()
        assertNull(reports.poll(50, TimeUnit.MILLISECONDS))
    }

    @Test fun callEnablesRecorderEchoCancelerAndReleasesItOnTeardown() {
        val host = InetAddress.getLoopbackAddress()
        DatagramSocket(0, host).use { receiver ->
            val config = MicrophoneConfig("telephony", 16_000, 1, 100, 20, host, receiver.localPort, ByteArray(32))
            MicrophoneUplink(config, { reports.add(it) }, CallPlayback(CountDownLatch(0))).use { mic ->
                mic.start()
                assertTrue(nextReport().startsWith("CALL microphone startup: playback=active"))
                assertEquals("CALL platform AEC: enabled=true setStatus=0", nextReport())
                assertTrue(nextReport().startsWith("Microphone: capture"))
                assertTrue(ShadowAudioEffect.getAudioEffects().filterIsInstance<AcousticEchoCanceler>().single().enabled)
            }
            assertTrue(ShadowAudioEffect.getAudioEffects().isEmpty())
        }
    }

    private fun nextReport(): String = checkNotNull(reports.poll(3, TimeUnit.SECONDS))
}
