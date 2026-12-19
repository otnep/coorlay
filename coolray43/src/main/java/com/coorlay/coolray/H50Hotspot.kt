package com.coorlay.coolray

import android.content.Context
import com.coorlay.orchestration.WirelessWait
import java.io.File
import java.io.RandomAccessFile

internal fun watchH50Hotspot(firmware: String, sdk: Int, hotspot: Boolean) =
    hotspot && sdk == 18 && ".${firmware.trim()}".endsWith(".H50.00032", ignoreCase = true)

internal enum class HotspotStage { UNKNOWN, JOIN, DHCP, AIRPLAY }

/** One connection attempt. All reads and decisions run on the serial hotspot worker. */
internal class H50Hotspot {
    private var associated = false
    private var addressed = false
    private var emptySamples = 0
    private val offsets = mutableMapOf<File, Long>()

    // The NF station list can lag association until dnsmasq issues a lease. Supplement it with
    // new wlan0 events only. An event can veto a restart, never authorize one.
    fun baseline(logs: List<File> = recentLogs()) {
        for (file in logs) offsets[file] = file.length()
    }

    private fun recentLogs() = try {
        DiagnosticLogExporter.headUnitLogs().take(2)
    } catch (_: SecurityException) { emptyList() }

    private fun readEvents(file: File) {
        val end = file.length()
        val start = maxOf(offsets[file]?.takeIf { it <= end } ?: 0L, end - 256 * 1024)
        if (start >= end) return
        val bytes = ByteArray((end - start).toInt())
        RandomAccessFile(file, "r").use { input -> input.seek(start); input.readFully(bytes) }
        val complete = bytes.lastIndexOf(10.toByte()) + 1
        offsets[file] = start + complete
        String(bytes, 0, complete, Charsets.ISO_8859_1).lineSequence().forEach { line ->
            if ("hostapd" in line && ("wlan0: AP-STA-CONNECTED " in line ||
                    ("wlan0: STA " in line && "IEEE 802.11: associated" in line))) associated = true
            if ("dnsmasq" in line) {
                if ("DHCPDISCOVER(wlan0)" in line || "DHCPREQUEST(wlan0)" in line) associated = true
                if ("DHCPACK(wlan0)" in line) addressed = true
            }
        }
    }

    fun sample(context: Context) = sample(context.applicationContext.getSystemService(Context.WIFI_SERVICE), recentLogs())

    fun sample(wifi: Any?, logs: List<File>): HotspotSample {
        for (file in logs) {
            try { readEvents(file) } catch (_: java.io.IOException) { /* rotating KC2Log */ }
            catch (_: SecurityException) { /* optional on modified units */ }
        }
        val clients = try {
            wifi?.javaClass?.getMethod("getWifiApStaList")?.invoke(wifi) as? List<*>
        } catch (_: Exception) { null }
        if (!clients.isNullOrEmpty()) {
            associated = true
            if (clients.any { hasAddress(it) }) addressed = true
        }
        emptySamples = if (clients?.isEmpty() == true) emptySamples + 1 else 0
        val stage = when {
            addressed -> HotspotStage.AIRPLAY
            associated -> HotspotStage.DHCP
            clients == null -> HotspotStage.UNKNOWN
            else -> HotspotStage.JOIN
        }
        return HotspotSample(stage, clients?.size, stage == HotspotStage.JOIN && emptySamples >= 2)
    }

    // Spelling in the SX11QJ framework's android.net.wifi.StaInfo. Retain no device identifiers.
    private fun hasAddress(station: Any?): Boolean = try {
        val ip = station?.javaClass?.getMethod("getiPAddr")?.invoke(station) as? String
        ip != null && ip != "0.0.0.0" && ip.split('.').let { parts ->
            parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
        }
    } catch (_: Exception) { false }
}

internal data class HotspotSample(val stage: HotspotStage, val clients: Int?, val canRestart: Boolean)

/** Only a hotspot started by this flow is eligible. Keep the budget across quiet retries. */
internal class HotspotRecovery {
    private var started = false
    private var used = false
    private var pending: H50Hotspot? = null

    fun started() { started = true }
    fun failed(stage: WirelessWait?, watch: H50Hotspot?) {
        if (started && !used && stage == WirelessWait.AIRPLAY) pending = watch
    }
    fun take(): H50Hotspot? {
        val next = pending ?: return null
        pending = null
        used = true
        return next
    }
    fun reset() {
        pending = null
        used = false
        started = false
    }
}
