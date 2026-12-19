package com.coorlay.media

import android.media.AudioManager
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import com.coorlay.airplay.AudioCodecKind
import com.coorlay.airplay.MicrophoneConfig
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioEffect
import org.robolectric.shadows.ShadowAudioRecord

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

    @After fun resetAudioSource() = ShadowAudioRecord.clearSource()

    @Test fun slowOpusCallRebuildsAt16kAndKeepsTheSocketClockAndNonce() {
        val host = InetAddress.getLoopbackAddress()
        var clock = 0L
        val rates = mutableListOf<Int>()
        val blocked = CountDownLatch(1)
        // Two packets at 48 kHz, a third read that fails the rate check, then one at 16 kHz.
        installSource { recorder, data, offset ->
            if (rates.size == 4) {
                blocked.countDown()
                CountDownLatch(1).await()
            }
            rates += recorder.sampleRate
            clock += if (rates.size == 3) 1_500_000_000L else 500_000_000L
            data[offset] = 7
            recorder.sampleRate / 50 * 2
        }
        DatagramSocket(0, host).use { phone ->
            phone.soTimeout = 3000
            val config = MicrophoneConfig("telephony", 48_000, 1, 100, 20, host, phone.localPort,
                ByteArray(32), AudioCodecKind.OPUS, opusClockRate = 16_000)
            MicrophoneUplink(config, reports::add, CallPlayback(CountDownLatch(0)), captureClock = { clock }).use {
                it.start()
                assertTrue(reports.toString(), blocked.await(5, TimeUnit.SECONDS))
                assertEquals(listOf(48_000, 48_000, 48_000, 16_000), rates)
                val ports = mutableSetOf<Int>()
                repeat(3) { index ->
                    val packet = DatagramPacket(ByteArray(4096), 4096)
                    phone.receive(packet)
                    ports += packet.port
                    val wire = ByteBuffer.wrap(packet.data)
                    assertEquals(index, wire.getShort(2).toInt())
                    assertEquals(index * 320, wire.getInt(4))
                    assertEquals(index.toLong(), wire.order(ByteOrder.LITTLE_ENDIAN).getLong(packet.length - 8))
                }
                assertEquals(1, ports.size)
                assertEquals(2, reports.count { line -> line.startsWith("CALL platform AEC:") })
                assertEquals(1, ShadowAudioEffect.getAudioEffects().size)
            }
            assertTrue(ShadowAudioEffect.getAudioEffects().isEmpty())
        }
    }

    @Test fun silenceAtStartupDoesNotReplaceAHealthyRecorder() {
        val lines = simulateCall { read, bytes, offset ->
            if (read >= 51) bytes[offset] = 1 // Sound returns after five seconds.
            1600
        }
        assertEquals(2, lines.count { it.contains("verdict=silent-capture") })
        assertEquals(1, lines.count { it.contains("verdict=ok") })
        assertEquals(0, lines.count { it.contains("microphone rebuild=") })
    }

    @Test fun persistentZeroPcmAndEmptyReadsCannotCauseEndlessRebuilds() {
        val silence = simulateCall { _, _, _ -> 1600 }
        assertEquals(2, silence.count { it.contains("reason=silent-capture") })
        assertEquals(5, silence.count { it.contains("verdict=silent-capture") })
        val empty = simulateCall { _, _, _ -> 0 }
        assertEquals(2, empty.count { it.contains("reason=no-data") })
        assertTrue(empty.any { it.contains("recovery exhausted: no-data") })
    }

    @Test fun aReadErrorDuringACallIsBoundedAndOtherStreamsAreNotRebuilt() {
        val calls = simulateCall { _, _, _ -> AudioRecord.ERROR_INVALID_OPERATION }
        assertEquals(2, calls.count { it.contains("reason=read-error") })
        val siri = simulateCall("speechrecognition") { _, _, _ -> AudioRecord.ERROR_INVALID_OPERATION }
        assertEquals(0, siri.count { it.contains("microphone rebuild=") })
        assertTrue(siri.any { it.contains("read failed") })
    }

    private fun simulateCall(type: String = "telephony", read: (Int, ByteArray, Int) -> Int): List<String> {
        val done = CountDownLatch(1)
        val lines = LinkedBlockingQueue<String>()
        var reads = 0
        installSource { _, data, offset ->
            if (++reads > 120) {
                done.countDown()
                CountDownLatch(1).await()
            }
            read(reads, data, offset)
        }
        val host = InetAddress.getLoopbackAddress()
        DatagramSocket(0, host).use { phone ->
            val config = MicrophoneConfig(type, 8000, 1, 100, 20, host, phone.localPort, ByteArray(32))
            val report: (String) -> Unit = {
                lines.add(it)
                if (it.startsWith("Microphone unavailable:")) done.countDown()
            }
            val call = if (type == "telephony") CallPlayback(CountDownLatch(0)) else null
            MicrophoneUplink(config, report, call, { AudioManager.MODE_IN_COMMUNICATION }, { reads * 100_000_000L }).use {
                it.start()
                assertTrue(done.await(5, TimeUnit.SECONDS))
            }
        }
        return lines.toList()
    }

    private fun installSource(read: (AudioRecord, ByteArray, Int) -> Int) {
        ShadowAudioRecord.setSourceProvider { recorder ->
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInByteArray(data: ByteArray, offset: Int, size: Int, blocking: Boolean) =
                    read(recorder, data, offset)
            }
        }
    }

    private fun nextReport(): String = checkNotNull(reports.poll(3, TimeUnit.SECONDS))
}
