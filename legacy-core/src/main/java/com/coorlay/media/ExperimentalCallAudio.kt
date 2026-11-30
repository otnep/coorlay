package com.coorlay.media

import android.content.Context
import android.media.AudioManager
import java.io.Closeable

/** Session-scoped ownership shared by call playback and capture. Never starts Bluetooth SCO. */
internal class ExperimentalCallAudio(context: Context, private val enabled: Boolean,
    private val report: (String) -> Unit) : Closeable {
    private val manager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var users = 0
    private var previousMode = AudioManager.MODE_NORMAL
    private var closed = false

    @Synchronized fun acquire(): Closeable? {
        if (!enabled || closed) return null
        if (users == 0) {
            try {
                previousMode = manager.mode
                // Do not override a native telephone call owned by the firmware.
                if (previousMode == AudioManager.MODE_IN_CALL) {
                    report("CALL-AUDIO native call active; keeping original audio path")
                    return null
                }
                manager.mode = AudioManager.MODE_IN_COMMUNICATION
                if (manager.mode != AudioManager.MODE_IN_COMMUNICATION) {
                    report("CALL-AUDIO communication mode rejected; keeping original audio path")
                    return null
                }
                report("CALL-AUDIO communication mode entered; previous=$previousMode")
            } catch (error: Exception) {
                report("CALL-AUDIO mode failed: ${error.message}")
                restore()
                return null
            }
        }
        users++
        return object : Closeable {
            private var released = false
            override fun close() = synchronized(this@ExperimentalCallAudio) {
                if (!released) {
                    released = true
                    if (users > 0 && --users == 0) restore()
                }
            }
        }
    }

    private fun restore() {
        try {
            // A different subsystem may have taken ownership while the call was active.
            if (manager.mode == AudioManager.MODE_IN_COMMUNICATION) manager.mode = previousMode
            report("CALL-AUDIO mode restored/current=${manager.mode}")
        } catch (error: Exception) { report("CALL-AUDIO restore failed: ${error.message}") }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        if (users > 0) restore()
        users = 0
    }
}
