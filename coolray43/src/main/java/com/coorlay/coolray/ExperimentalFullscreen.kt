package com.coorlay.coolray

import android.app.Activity
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager

/** API-18 experiment: a tiny focusable overlay requests navigation-bar hiding, like GMD. */
internal class ExperimentalFullscreen(private val activity: Activity,
    private val report: (String) -> Unit, private val exit: () -> Unit) {
    private var overlay: View? = null
    private val manager get() = activity.getSystemService(Activity.WINDOW_SERVICE) as WindowManager
    fun show() {
        if (overlay != null) return
        val view = View(activity)
        view.isFocusableInTouchMode = true
        view.setOnKeyListener { _, code, event ->
            if (code == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) { hide(); exit() }
                true
            } else false
        }
        // IMMERSIVE is ignored on unmodified Android 4.3; OEM firmware may honor it.
        view.systemUiVisibility = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or 0x800
        val params = WindowManager.LayoutParams(1, 1,
            WindowManager.LayoutParams.TYPE_SYSTEM_ERROR,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.BOTTOM or Gravity.RIGHT; alpha = 0f }
        try {
            manager.addView(view, params)
            overlay = view
            report("FULLSCREEN overlay attached; navigation hide requested (firmware result requires visual check)")
        } catch (error: Exception) {
            runCatching { manager.removeViewImmediate(view) }
            report("FULLSCREEN unavailable: ${error.javaClass.simpleName}: ${error.message}")
        }
    }
    fun hide() {
        val view = overlay ?: return
        overlay = null
        view.systemUiVisibility = 0
        runCatching { manager.removeViewImmediate(view) }
            .onFailure { report("FULLSCREEN remove failed: ${it.message}") }
        report("FULLSCREEN overlay removed")
    }
}
