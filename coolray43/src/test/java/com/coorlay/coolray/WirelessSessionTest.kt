package com.coorlay.coolray

import android.app.Application
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class WirelessSessionTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = app.getSharedPreferences("coolray43", Context.MODE_PRIVATE)

    @Test fun h50UsesHotspotUnlessDriverPickedDirect() {
        val original = Build.DISPLAY
        try {
            ReflectionHelpers.setStaticField(Build::class.java, "DISPLAY", "05.07.06000.H50.00032")
            assertTrue(hotspotMode(prefs))
            assertFalse(WifiDirectReadiness.needsProbe(app, prefs))
            assertTrue("wifiDirect=false (default)" in ConnectionDiagnostics.settings(app))
            prefs.edit().putBoolean(WIFI_DIRECT, true).apply()
            assertFalse(hotspotMode(prefs))
            assertTrue("wifiDirect=true" in ConnectionDiagnostics.settings(app))
            assertTrue(defaultWifiDirect("05.07.06000.H30.00093"))
            assertTrue(defaultWifiDirect("05.07.06000.H40.00001"))
            assertTrue(defaultWifiDirect(""))
        } finally {
            ReflectionHelpers.setStaticField(Build::class.java, "DISPLAY", original)
        }
    }

    @Test fun changingModeAndCredentialsReleasesOnlyTheOriginalHotspotOnce() {
        val stopped = mutableListOf<HotspotSettings>()
        val network = SessionHotspot { stopped.add(it) }
        prefs.edit().putBoolean(WIFI_DIRECT, false).apply()
        network.prepare(prefs)
        val used = checkNotNull(network.settings)
        network.prepare(prefs) // retry
        assertTrue(stopped.isEmpty())
        prefs.edit().putBoolean(WIFI_DIRECT, true).putString("ssid", "different").apply()
        assertSame(used, network.settings)
        network.release()
        network.release()
        network.prepare(prefs)
        assertNull(network.settings)
        prefs.edit().putBoolean(WIFI_DIRECT, false).apply()
        network.release()
        assertEquals(listOf(used), stopped)
    }

    @Test fun switchingToDirectOnRetryReleasesPreviousHotspot() {
        var stops = 0
        val network = SessionHotspot { stops++ }
        prefs.edit().putBoolean(WIFI_DIRECT, false).apply()
        network.prepare(prefs)
        prefs.edit().putBoolean(WIFI_DIRECT, true).apply()
        network.prepare(prefs)
        assertNull(network.settings)
        assertEquals(1, stops)
    }

    @Test fun neusoftServiceResolvesOnlyAccessibleKnownComponents() {
        val pkg = "com.neusoft.geely.btphone"
        val pm = shadowOf(app.packageManager)
        fun register(suffix: String, exported: Boolean) {
            val info = ServiceInfo().apply {
                packageName = pkg
                name = pkg + suffix
                this.exported = exported
                enabled = true
            }
            pm.addOrUpdateService(info)
        }
        register(".other.BtManagerService", true)
        register(".service.BtManagerService", false)
        assertNull(OemBluetoothControl.service(app))
        register(".nf.service.BtManagerService", true)
        assertEquals("$pkg.nf.service.BtManagerService", OemBluetoothControl.service(app)?.className)
        register(".service.BtManagerService", true)
        assertEquals("$pkg.service.BtManagerService", OemBluetoothControl.service(app)?.className)
    }

    @Test fun oldFpsChoicesNeverLimitTheRequestOrResetEchoSettings() {
        prefs.edit().putBoolean(CALL_ECHO, false).apply()
        app.getSharedPreferences("coorlay_airplay", Context.MODE_PRIVATE).edit().putInt("display_fps", 30).apply()
        val lifecycle = Robolectric.buildActivity(CoolrayActivity::class.java).create()
        try {
            for (legacyChoice in listOf(false, true)) {
                prefs.edit().putBoolean("sixtyFps", legacyChoice).apply()
                val selection = ReflectionHelpers.callInstanceMethod<CarPlayResolution.Selection>(
                    lifecycle.get(), "displaySelection")
                assertEquals(60, selection.airPlayDisplay.fps)
                assertFalse(prefs.getBoolean(CALL_ECHO, true))
            }
        } finally {
            lifecycle.destroy()
        }
    }

    @Test fun settingsDisconnectStopsAutomaticConnection() = disconnect(fromSettings = true)
    @Test fun barDisconnectStopsAutomaticConnection() = disconnect(fromSettings = false)

    private fun disconnect(fromSettings: Boolean) {
        prefs.edit().putBoolean(AUTO_WIRELESS, true).apply()
        val lifecycle = Robolectric.buildActivity(CoolrayActivity::class.java).create()
        val activity = lifecycle.get()
        fun <T> field(name: String): T = ReflectionHelpers.getField(activity, name)
        try {
            val handler = field<Handler>("handler")
            val tick = field<Runnable>("autoTick")
            assertTrue(handler.hasCallbacks(tick))
            ReflectionHelpers.setField(activity, "videoActive", true)
            ReflectionHelpers.setField(activity, "sessionWireless", true)
            val network = field<SessionHotspot>("sessionHotspot")
            prefs.edit().putBoolean(WIFI_DIRECT, false).apply()
            network.prepare(prefs)
            assertNotNull(network.settings)
            prefs.edit().putBoolean(WIFI_DIRECT, true).apply()
            ReflectionHelpers.setField(activity, "wirelessFlow", true)
            ReflectionHelpers.setField(activity, "afterProbe", { fail("Unexpected reconnect") })
            if (fromSettings) {
                val display = CarPlayResolution.select(1920, 640, fullDisplay = CarPlayResolution.Size(1920, 720))
                ReflectionHelpers.setField(activity, "sessionDisplay", display)
                activity.onBackPressed()
                assertTrue(field<Boolean>("menuOverCarPlay"))
                field<Lazy<SettingsScreens>>("screens\$delegate").value.settingsMenu()
                val dialog = ShadowDialog.getLatestDialog()
                val disconnect = buttons(dialog.window!!.decorView).single {
                    it.text.contains("CarPlay") && (it.text.contains("Disconnect") || it.text.contains("Отключить"))
                }
                assertTrue(disconnect.performClick())
            } else {
                assertTrue(field<ViewGroup>("sessionBar").getChildAt(1).performClick())
            }
            assertFalse(handler.hasCallbacks(tick))
            tick.run() // even an already-dispatched tick may not reconnect or reschedule
            assertFalse(handler.hasCallbacks(tick))
            assertEquals(0, field<Int>("autoAttempts"))
            assertFalse(field<Boolean>("wirelessFlow"))
            assertNull(network.settings)
            assertNull(field<Any?>("afterProbe"))
            assertFalse(field<Boolean>("videoActive"))
            assertTrue(prefs.getBoolean(AUTO_WIRELESS, false))
        } finally {
            lifecycle.destroy()
        }
    }

    private fun buttons(view: View): List<Button> = when (view) {
        is Button -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { buttons(view.getChildAt(it)) }
        else -> emptyList()
    }
}
