package com.coorlay.coolray

import com.coorlay.orchestration.WirelessWait
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class H50HotspotTest {
    @get:Rule val folder = TemporaryFolder()
    class Station(private val address: String?) { fun getiPAddr() = address }
    class Manager(var clients: List<Station>? = emptyList()) { fun getWifiApStaList() = clients }
    class Denied { fun getWifiApStaList(): List<Station> = throw SecurityException() }
    private val watch = H50Hotspot()
    private val wifi = Manager()
    private fun sample(vararg logs: File) = watch.sample(wifi, logs.toList())

    @Test fun onlyH50StockHotspotOptsIn() {
        val version = "05.07.06000.H50.00032"
        assertTrue(watchH50Hotspot(version, 18, true))
        assertFalse(watchH50Hotspot(version, 18, false))
        assertFalse(watchH50Hotspot(version, 29, true))
        assertFalse(watchH50Hotspot("05.05.10600.H30.00096", 18, true))
        assertFalse(watchH50Hotspot("05.07.06000.H50.000320", 18, true))
    }

    @Test fun requiresRepeatedEmptyStationListAndRechecksLateJoin() {
        assertEquals(HotspotSample(HotspotStage.JOIN, 0, false), sample())
        assertTrue(sample().canRestart)
        wifi.clients = listOf(Station("0.0.0.0"))
        assertEquals(HotspotSample(HotspotStage.DHCP, 1, false), sample())
        wifi.clients = listOf(Station("192.168.43.27"))
        assertEquals(HotspotSample(HotspotStage.AIRPLAY, 1, false), sample())
        wifi.clients = emptyList()
        repeat(3) { assertFalse(sample().canRestart) }
    }

    @Test fun unsupportedOrRestrictedApiIsNeverZeroClients() {
        for (api in listOf(null, Denied(), Any(), Manager(null))) {
            assertEquals(HotspotSample(HotspotStage.UNKNOWN, null, false), watch.sample(api, emptyList()))
            assertFalse(sample().canRestart)
        }
    }

    @Test fun onlyNewWlanEventsCountEvenWhenDhcpLagsAndLogRotates() {
        val file = folder.newFile()
        file.writeText("I dnsmasq : DHCPACK(wlan0) old\n")
        watch.baseline(listOf(file))
        file.appendText("I hostapd : p2p0: AP-STA-CONNECTED other\n")
        assertEquals(HotspotStage.JOIN, sample(file).stage)
        file.appendText("I hostapd : wlan0: AP-STA-CON")
        sample(file)
        file.appendText("NECTED peer\n")
        assertEquals(HotspotSample(HotspotStage.DHCP, 0, false), sample(file))
        val next = folder.newFile()
        next.writeText("I dnsmasq : DHCPACK(wlan0) 192.168.43.77 private-name\n")
        val result = sample(next, file)
        assertEquals(HotspotSample(HotspotStage.AIRPLAY, 0, false), result)
        assertFalse(result.toString().contains("192.168"))
        assertFalse(result.toString().contains("private-name"))
    }

    @Test fun dhcpAttemptAloneVetoesRestart() {
        val file = folder.newFile()
        sample(file)
        file.appendText("I dnsmasq : DHCPDISCOVER(wlan0) peer\n")
        assertEquals(HotspotSample(HotspotStage.DHCP, 0, false), sample(file))
    }

    @Test fun onlyAnOwnedNetworkWithFirstTcpTimeoutIsEligibleOnce() {
        val recovery = HotspotRecovery()
        recovery.failed(WirelessWait.AIRPLAY, watch)
        assertNull(recovery.take())
        recovery.started()
        for (other in listOf(null, WirelessWait.FIRST_FRAME, WirelessWait.START_SESSION)) {
            recovery.failed(other, watch)
            assertNull(recovery.take())
        }
        recovery.failed(WirelessWait.AIRPLAY, watch)
        assertSame(watch, recovery.take())
        recovery.started()
        recovery.failed(WirelessWait.AIRPLAY, watch)
        assertNull(recovery.take())
    }

    @Test fun releaseCancelsRecoveryAndNewNetworkDoesNotInheritOwnership() {
        val recovery = HotspotRecovery()
        recovery.started()
        recovery.failed(WirelessWait.AIRPLAY, watch)
        recovery.reset()
        assertNull(recovery.take())
        recovery.failed(WirelessWait.AIRPLAY, watch)
        assertNull(recovery.take())
        recovery.started()
        recovery.failed(WirelessWait.AIRPLAY, watch)
        assertSame(watch, recovery.take())
    }
}
