package com.coorlay.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import com.coorlay.airplay.AudioCodecKind
import com.coorlay.airplay.AudioFormat
import com.coorlay.airplay.AudioStreamId
import com.coorlay.media.CarPlayCallState.Phase
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioTrack

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class RingtoneVolumeTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val audio = shadowOf(manager)
    private val volume = RingtoneVolume()
    private data class Write(val usage: Int, val samples: List<Int>)
    private val writes = LinkedBlockingQueue<Write>()
    private val alert = AudioStreamId(100, "alert")
    private val ring = AudioAttributes.USAGE_NOTIFICATION_RINGTONE
    private val music = AudioAttributes.USAGE_MEDIA

    private fun play(block: AndroidMediaSink.() -> Unit) {
        ShadowAudioTrack.setMinBufferSize(512)
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { track, data, _ ->
            writes.add(Write(track.audioAttributes.usage, (data.indices step 2).map {
                (data[it].toInt() and 255) or (data[it + 1].toInt() shl 8)
            }))
        }
        ShadowAudioTrack.addAudioDataListener(listener)
        try {
            AndroidMediaSink(context, ringtoneVolume = volume).use { it.block() }
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
        }
    }

    private fun format(id: AudioStreamId) = AudioFormat(AudioCodecKind.LPCM, 48_000, 1, id.type, id.audioType)
    private fun AndroidMediaSink.send(id: AudioStreamId = alert, vararg samples: Int): Write {
        val values = if (samples.isEmpty()) intArrayOf(1000, -1000) else samples
        val rtp = ByteArray(12 + values.size * 2)
        values.forEachIndexed { index, sample ->
            rtp[12 + index * 2] = (sample shr 8).toByte()
            rtp[13 + index * 2] = sample.toByte()
        }
        onAudioRtp(id, format(id), rtp, 0)
        return checkNotNull(writes.poll(5, TimeUnit.SECONDS)) { "No PCM for $id" }
    }

    @Test fun incomingAlertUsesTransientRingFocusAndLeavesBothSystemLevelsUntouched() {
        val musicLevel = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val ringLevel = manager.getStreamVolume(AudioManager.STREAM_RING)
        play {
            setCallPhase(Phase.RINGING)
            onAudioStarted(alert, format(alert), 0)
            assertEquals(Write(ring, listOf(1000, -1000)), send())
            val request = audio.lastAudioFocusRequest
            assertEquals(AudioManager.STREAM_RING, request.streamType)
            assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, request.durationHint)
            volume.percent = 150
            assertEquals(Write(ring, listOf(1500, -1500)), send())
            onAudioStopped(alert)
        }
        assertSame(audio.lastAudioFocusRequest.listener, audio.lastAbandonedAudioFocusListener)
        assertEquals(musicLevel, manager.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertEquals(ringLevel, manager.getStreamVolume(AudioManager.STREAM_RING))
    }

    @Test fun wirelessOpusAlertUsesRingOutputEvenIfPlaybackEndsWhileRinging() {
        play {
            setCallPhase(Phase.RINGING)
            val opus = AudioFormat(AudioCodecKind.OPUS, 48_000, 1, 100, "alert")
            onAudioStarted(alert, opus, 0)
            onAudioRtp(alert, opus, ByteArray(12) + byteArrayOf(0xf8.toByte(), -1, -2), 0)
            val packet = checkNotNull(writes.poll(5, TimeUnit.SECONDS))
            assertEquals(ring, packet.usage)
            assertEquals(960, packet.samples.size)
        }
        assertSame(audio.lastAudioFocusRequest.listener, audio.lastAbandonedAudioFocusListener)
    }

    @Test fun anOverlappingMusicStartCannotStealRingFocus() = play {
        setCallPhase(Phase.RINGING)
        onAudioStarted(alert, format(alert), 0)
        assertEquals(ring, send().usage)
        val request = audio.lastAudioFocusRequest
        val song = AudioStreamId(100, "media")
        onAudioStarted(song, format(song), 0)
        assertEquals(music, send(song).usage)
        assertSame(request, audio.lastAudioFocusRequest)
        setCallPhase(Phase.ACTIVE)
        assertEquals(music, send().usage)
        assertSame(request.listener, audio.lastAbandonedAudioFocusListener)
        assertEquals(AudioManager.STREAM_MUSIC, audio.lastAudioFocusRequest.streamType)
    }

    @Test fun lateCallStateAnswerRejectAndSessionEndReclassifyAnOpenAlert() = play {
        volume.percent = 50
        onAudioStarted(alert, format(alert), 0)
        val chime = Write(music, listOf(1000, -1000))
        assertEquals(chime, send())
        val original = audio.lastAudioFocusRequest.listener
        for (next in listOf(Phase.DIALING, Phase.ACTIVE, null)) {
            setCallPhase(Phase.RINGING)
            assertEquals(Write(ring, listOf(500, -500)), send())
            val transient = audio.lastAudioFocusRequest.listener
            assertNotSame(original, transient)
            setCallPhase(next)
            assertEquals(chime, send())
            assertSame(transient, audio.lastAbandonedAudioFocusListener)
        }
    }

    @Test fun ringingDoesNotBoostMusicPromptsOrAnOngoingConversation() = play {
        setCallPhase(Phase.RINGING)
        volume.percent = 0
        for (id in listOf(AudioStreamId(102, "media"), AudioStreamId(100, "media"),
            AudioStreamId(101, "default"), AudioStreamId(100, "default"), AudioStreamId(101, "alert"),
            AudioStreamId(100, "telephony"), AudioStreamId(100, "speechrecognition"))) {
            onAudioStarted(id, format(id), 0)
            val write = send(id)
            assertEquals(music, write.usage)
            assertTrue(write.samples.first() > 0)
            if (id.audioType !in listOf("telephony", "speechrecognition")) assertEquals(1000, write.samples.first())
            onAudioStopped(id)
        }
        onAudioStarted(alert, format(alert), 0)
        assertEquals(Write(ring, listOf(0, 0)), send())
    }

    @Test fun gainIsBoundedByEachPacketsPeakWithoutWrappingFullScale() = play {
        setCallPhase(Phase.RINGING)
        volume.percent = Int.MAX_VALUE
        assertEquals(200, volume.percent)
        onAudioStarted(alert, format(alert), 0)
        assertEquals(listOf(32767, -32767), send(alert, 25000, -25000).samples)
        assertEquals(listOf(-32768, 32767), send(alert, -32768, 32767).samples)
        assertEquals(listOf(2000, -2000), send().samples)
        volume.percent = -1
        assertEquals(listOf(0, 0), send().samples)
    }
}
