package com.coorlay.media

import android.content.Context
import android.media.AudioManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class ExperimentalCallAudioTest {
    private val context = RuntimeEnvironment.getApplication() as Context
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Test fun disabledLeavesAudioAlone() {
        manager.mode = AudioManager.MODE_NORMAL
        val route = ExperimentalCallAudio(context, false, {})
        assertNull(route.acquire())
        assertEquals(AudioManager.MODE_NORMAL, manager.mode)
        route.close()
    }

    @Test fun restoresOnlyAfterPlaybackAndCaptureRelease() {
        manager.mode = AudioManager.MODE_NORMAL
        val route = ExperimentalCallAudio(context, true, {})
        val playback = requireNotNull(route.acquire())
        val capture = requireNotNull(route.acquire())
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, manager.mode)
        playback.close(); playback.close()
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, manager.mode)
        capture.close()
        assertEquals(AudioManager.MODE_NORMAL, manager.mode)
    }

    @Test fun sessionShutdownRestoresAndRejectsNewUsers() {
        manager.mode = AudioManager.MODE_NORMAL
        val route = ExperimentalCallAudio(context, true, {})
        val lease = requireNotNull(route.acquire())
        route.close(); lease.close(); route.close()
        assertEquals(AudioManager.MODE_NORMAL, manager.mode)
        assertNull(route.acquire())
    }

    @Test fun doesNotOverrideNativeCallOrItsTakeover() {
        manager.mode = AudioManager.MODE_IN_CALL
        val route = ExperimentalCallAudio(context, true, {})
        assertNull(route.acquire())
        manager.mode = AudioManager.MODE_NORMAL
        val lease = requireNotNull(route.acquire())
        manager.mode = AudioManager.MODE_IN_CALL
        lease.close()
        assertEquals(AudioManager.MODE_IN_CALL, manager.mode)
    }
}
