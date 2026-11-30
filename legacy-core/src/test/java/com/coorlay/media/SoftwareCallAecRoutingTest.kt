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
@Config(sdk=[29],manifest=Config.NONE)
class SoftwareCallAecRoutingTest {
    @Test fun softwareModeUsesMicAndDoesNotStackSystemAecOrChangeMode() {
        val c=RuntimeEnvironment.getApplication() as Context
        val m=c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        m.mode=AudioManager.MODE_NORMAL
        val logs=mutableListOf<String>()
        val sink=AndroidMediaSink(c,report={logs.add(it)},experimentalCallAudio=true,
            systemCallAec=true,softwareCallEchoSuppression=true,softwareAdaptiveAec=true)
        try {
            sink.onMicrophoneStarted(AudioStreamId(96,"telephony"),MicrophoneConfig("telephony",16000,1,96,20,
                InetAddress.getLoopbackAddress(),9,ByteArray(32)))
            assertTrue(logs.toString(),logs.any{it.startsWith("Microphone: capture 16000 Hz src=1")})
            assertTrue(logs.toString(),logs.any{it.contains("systemAecRequested=false")})
            assertFalse(logs.toString(),logs.any{it.contains("AEC available=")||it.contains("communication mode entered")})
            assertEquals(AudioManager.MODE_NORMAL,m.mode)
        } finally {sink.close()}
    }
}
