package com.coorlay.coolray

import android.app.Activity
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager

/** Makes the navigation bar optional while the CarPlay picture is in the foreground. */
@Suppress("DEPRECATION")
internal class CarPlayFullscreen(private val activity: Activity, private val back: () -> Unit,
    private val report: (String) -> Unit) {
    private var previousVisibility: Int? = null
    private var overlay: View? = null

    private fun flags(previous: Int) =
        previous or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION

    fun show() {
        if (previousVisibility != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            val decor = activity.window.decorView
            previousVisibility = decor.systemUiVisibility
            decor.systemUiVisibility = flags(decor.systemUiVisibility) or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        } else showLegacy()
    }

    // The API-18 head unit uses a focusable system window. It must not swallow media keys or touches.
    internal fun showLegacy() {
        if (previousVisibility != null) return
        val decor = activity.window.decorView
        val previous = decor.systemUiVisibility
        val flags = flags(previous)
        val view = View(activity).apply {
            isFocusableInTouchMode = true
            systemUiVisibility = flags
            setOnKeyListener { _, key, event ->
                if (key != KeyEvent.KEYCODE_BACK) return@setOnKeyListener activity.dispatchKeyEvent(event)
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) back()
                true
            }
        }
        val params = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_SYSTEM_ERROR,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            alpha = 0f
        }
        try {
            activity.windowManager.addView(view, params)
            previousVisibility = previous
            overlay = view
            decor.systemUiVisibility = flags
            view.requestFocus()
            report("DISPLAY fullscreen navigation hide requested")
        } catch (error: RuntimeException) {
            runCatching { activity.windowManager.removeViewImmediate(view) }
            overlay = null
            previousVisibility = null
            decor.systemUiVisibility = previous
            report("DISPLAY fullscreen overlay unavailable: ${error.javaClass.simpleName}")
        }
    }

    fun hide() {
        val previous = previousVisibility ?: return
        previousVisibility = null
        activity.window.decorView.systemUiVisibility = previous
        val view = overlay ?: return
        overlay = null
        runCatching { activity.windowManager.removeViewImmediate(view) }
            .onFailure { report("DISPLAY fullscreen overlay removal failed: ${it.javaClass.simpleName}") }
    }
}
