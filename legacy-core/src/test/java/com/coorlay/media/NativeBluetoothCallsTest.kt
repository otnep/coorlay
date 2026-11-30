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
class NativeBluetoothCallsTest {
    @Test fun bypassesCallCaptureAndPlaybackWithoutChangingNativeAudioMode() {
        val context = RuntimeEnvironment.getApplication() as Context
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        manager.mode = AudioManager.MODE_IN_CALL
        val logs = mutableListOf<String>()
        val sink = AndroidMediaSink(context, report = { logs.add(it) }, nativeBluetoothCalls = true,
            experimentalCallAudio = true, softwareCallEchoSuppression = true)
        val id = AudioStreamId(96, "telephony")
        sink.onAudioStarted(id, AudioFormat(AudioCodecKind.LPCM, 16000, 1, 96, "telephony"), 0)
        sink.onMicrophoneStarted(id, MicrophoneConfig("telephony", 16000, 1, 96, 20,
            InetAddress.getLoopbackAddress(), 9, ByteArray(32)))
        assertTrue(logs.any { it.contains("playback bypassed") })
        assertTrue(logs.any { it.contains("microphone bypassed") })
        assertFalse(logs.any { it.startsWith("Microphone:") || it.startsWith("Microphone unavailable:") })
        assertFalse(sink.audioEverStarted)
        assertEquals(AudioManager.MODE_IN_CALL, manager.mode)
        sink.onMicrophoneStopped(id)
        sink.onAudioStopped(id)
        sink.close()
        assertEquals(AudioManager.MODE_IN_CALL, manager.mode)
    }
}
