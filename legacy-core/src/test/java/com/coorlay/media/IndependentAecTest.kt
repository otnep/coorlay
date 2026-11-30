package com.coorlay.media

import android.content.Context
import android.media.AudioManager
import com.coorlay.airplay.*
import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class IndependentAecTest {
    @Test fun disabledAecDoesNotProbeEvenWithCommunicationMode() {
        val logs = capture("telephony", enabled = false, communication = true)
        assertTrue(logs.toString(), logs.any { it.contains("communicationLease=true") })
        assertFalse(logs.toString(), logs.any { it.contains("AEC available=") })
    }

    @Test fun aecDoesNotAttachToSiriCapture() {
        val logs = capture("speechrecognition", enabled = true, communication = true)
        assertTrue(logs.toString(), logs.any { it.startsWith("Microphone:") })
        assertFalse(logs.toString(), logs.any { it.contains("AEC available=") })
    }

    private fun capture(type: String, enabled: Boolean, communication: Boolean): List<String> {
        val context = RuntimeEnvironment.getApplication() as Context
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        manager.mode = AudioManager.MODE_NORMAL
        val logs = mutableListOf<String>()
        val sink = AndroidMediaSink(context, report = { logs.add(it) },
            experimentalCallAudio = communication, systemCallAec = enabled)
        try {
            sink.onMicrophoneStarted(AudioStreamId(96, type),
                MicrophoneConfig(type, 16000, 1, 96, 20,
                    InetAddress.getLoopbackAddress(), 9, ByteArray(32)))
        } finally { sink.close() }
        assertEquals(AudioManager.MODE_NORMAL, manager.mode)
        return logs
    }

    @Test fun attemptsAecWithoutCommunicationModeLease() {
        val context = RuntimeEnvironment.getApplication() as Context
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        manager.mode = AudioManager.MODE_NORMAL
        val logs = mutableListOf<String>()
        val sink = AndroidMediaSink(context, report = { logs.add(it) }, experimentalCallAudio = false)
        try {
            sink.onMicrophoneStarted(AudioStreamId(96, "telephony"),
                MicrophoneConfig("telephony", 16000, 1, 96, 20,
                    InetAddress.getLoopbackAddress(), 9, ByteArray(32)))
            assertTrue(logs.toString(), logs.any { it.contains("AEC available=") })
            assertEquals(AudioManager.MODE_NORMAL, manager.mode)
        } finally { sink.close() }
    }
}
