package com.coorlay.coolray

import android.app.Activity
import android.app.Application
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.coorlay.media.CarPlayTouchMapper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.util.ReflectionHelpers

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class CarPlayFullscreenTest {
    class Host : Activity() {
        val keys = mutableListOf<Int>()
        var denyOverlay = false
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            keys.add(event.keyCode)
            return true
        }
        override fun getWindowManager(): WindowManager {
            if (denyOverlay) throw SecurityException("overlay denied")
            return super.getWindowManager()
        }
    }

    @Test fun legacyOverlayForwardsKeysIgnoresTouchesAndRestoresSystemUi() {
        val lifecycle = Robolectric.buildActivity(Host::class.java).setup()
        val activity = lifecycle.get()
        val decor = activity.window.decorView
        val previous = View.SYSTEM_UI_FLAG_LOW_PROFILE
        decor.systemUiVisibility = previous
        var back = 0
        val fullscreen = CarPlayFullscreen(activity, { back++ }) {}
        fun overlay(): View? = ReflectionHelpers.getField(fullscreen, "overlay")
        try {
            fullscreen.showLegacy()
            val view = checkNotNull(overlay())
            fullscreen.showLegacy()
            assertSame(view, overlay())
            val params = view.layoutParams as WindowManager.LayoutParams
            assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
            assertTrue(view.systemUiVisibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION != 0)
            assertEquals(0, view.systemUiVisibility and
                (View.SYSTEM_UI_FLAG_IMMERSIVE or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY))
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                assertTrue(view.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_MEDIA_NEXT)))
                assertTrue(view.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK)))
            }
            assertEquals(listOf(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_NEXT), activity.keys)
            assertEquals(1, back)
            fullscreen.hide()
            fullscreen.hide()
            assertNull(overlay())
            assertNull(view.parent)
            assertEquals(previous, decor.systemUiVisibility)
        } finally {
            fullscreen.hide()
            lifecycle.pause().stop().destroy()
        }
    }

    @Test fun deniedOverlayLeavesOriginalUiAndAllowsRetry() {
        val lifecycle = Robolectric.buildActivity(Host::class.java).setup()
        val activity = lifecycle.get()
        val reports = mutableListOf<String>()
        val fullscreen = CarPlayFullscreen(activity, {}, { reports.add(it) })
        val decor = activity.window.decorView
        val previous = decor.systemUiVisibility
        activity.denyOverlay = true
        try {
            fullscreen.showLegacy()
            assertEquals(previous, decor.systemUiVisibility)
            assertTrue(reports.single().contains("unavailable"))
            activity.denyOverlay = false
            fullscreen.showLegacy()
            assertTrue(decor.systemUiVisibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION != 0)
        } finally {
            activity.denyOverlay = false
            fullscreen.hide()
            lifecycle.pause().stop().destroy()
        }
    }

    @Test fun touchesFollowTheRenderedSurfaceWithOrWithoutTheFactoryBar() {
        val video = CarPlayResolution.Size(1920, 720)
        for (height in listOf(640, 720)) {
            val fitted = CarPlayResolution.fit(CarPlayResolution.Size(1920, height), video)
            for (x in listOf(0f, .5f, 1f)) for (y in listOf(0f, .5f, 1f)) {
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
                    val event = MotionEvent.obtain(0, 0, action, x * fitted.width, y * fitted.height, 0)
                    val touch = CarPlayTouchMapper.contacts(event, fitted.width, fitted.height).single()
                    event.recycle()
                    assertEquals(x.toDouble(), touch.x, .001)
                    assertEquals(y.toDouble(), touch.y, .001)
                    assertEquals(action == MotionEvent.ACTION_DOWN, touch.down)
                }
            }
        }
    }
}
