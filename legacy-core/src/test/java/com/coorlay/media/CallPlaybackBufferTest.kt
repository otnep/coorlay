package com.coorlay.media

import android.media.AudioTrack
import com.coorlay.airplay.AudioCodecKind
import com.coorlay.airplay.AudioFormat
import com.coorlay.airplay.AudioStreamId
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioTrack

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class CallPlaybackBufferTest {
    @Test fun extraEchoControlAppliesOnlyToCallsAndIsReadAgainOnTheNextCall() {
        var enabled = true
        val requests = LinkedBlockingQueue<String>()
        AndroidMediaSink(RuntimeEnvironment.getApplication(), callEchoEnabled = { enabled }, report = {
            if (it.startsWith("CALL residual echo requested=")) requests.add(it)
        }).use { sink ->
            fun play(type: String) {
                val id = AudioStreamId(100, type)
                sink.onAudioStarted(id, AudioFormat(AudioCodecKind.LPCM, 16_000, 1, 100, type), 0)
                sink.onAudioStopped(id)
            }
            play("media")
            play("speechrecognition")
            play("telephony")
            enabled = false
            play("telephony")
        }
        assertEquals(listOf("CALL residual echo requested=true", "CALL residual echo requested=false"),
            requests.toList())
    }

    @Test fun observed16kHzOpusCallRequests200msInsteadOf700ms() {
        ShadowAudioTrack.setMinBufferSize(512)
        val call = AudioStreamId(100, "telephony")
        val format = AudioFormat(AudioCodecKind.OPUS, 48_000, 1, 100, call.audioType,
            decodeRate = 16_000, clockRate = 16_000)
        val capacities = LinkedBlockingQueue<Int>()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { track, _, _ ->
            capacities.add(track.bufferSizeInFrames)
        }
        ShadowAudioTrack.addAudioDataListener(listener)
        try {
            AndroidMediaSink(RuntimeEnvironment.getApplication()).use { sink ->
                sink.onAudioStarted(call, format, 0)
                // One 20 ms Opus silence packet after its RTP header.
                sink.onAudioRtp(call, format, ByteArray(12) + byteArrayOf(0xf8.toByte(), -1, -2), 0)
                assertEquals(3200, capacities.poll(5, TimeUnit.SECONDS))
            }
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
        }
    }

    @Test fun callStartsDuringAnOversizedPacketWithAShortTrack() {
        checkTrack(minimumBytes = 512, expectedFrames = 3200)
    }

    @Test fun callHonoursLargerHardwareMinimum() {
        checkTrack(minimumBytes = 9600, expectedFrames = 4800)
    }

    private fun checkTrack(minimumBytes: Int, expectedFrames: Int) {
        ShadowAudioTrack.setMinBufferSize(minimumBytes)
        data class Write(val bytes: Int, val state: Int, val capacityFrames: Int)
        val writes = LinkedBlockingQueue<Write>()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { track, data, _ ->
            writes.add(Write(data.size, track.playState, track.bufferSizeInFrames))
        }
        ShadowAudioTrack.addAudioDataListener(listener)
        try {
            AndroidMediaSink(RuntimeEnvironment.getApplication()).use { sink ->
                val call = AudioStreamId(100, "telephony")
                val format = AudioFormat(AudioCodecKind.LPCM, 16_000, 1, 100, call.audioType)
                sink.onAudioStarted(call, format, 0)
                // 300 ms of mono PCM crosses both the 100 ms preroll and the 200 ms call buffer.
                sink.onAudioRtp(call, format, ByteArray(12 + 9600), 0)
                assertEquals(Write(3200, AudioTrack.PLAYSTATE_STOPPED, expectedFrames),
                    writes.poll(5, TimeUnit.SECONDS))
                assertEquals(Write(6400, AudioTrack.PLAYSTATE_PLAYING, expectedFrames),
                    writes.poll(5, TimeUnit.SECONDS))
            }
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
        }
    }
}
