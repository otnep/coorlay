package com.coorlay.network

import android.net.VpnService
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class LegacyUsbVpnTest {
    private val h30 = "05.05.10600.H30.00096"
    private val logs = mutableListOf<String>()
    private val address = InetAddress.getByName("fe80::2") as Inet6Address
    private fun scoped(index: Int) = Inet6Address.getByAddress(null, address.address, index)

    private class Service : VpnService() {
        val builders = mutableListOf<TestBuilder>()
        // Record the exact calls. Android's IPv6 parsing and RouteInfo use fields
        // and methods of java.net that aren't available on the host JVM.
        inner class TestBuilder(val result: () -> ParcelFileDescriptor?) : Builder() {
            val addresses = mutableListOf<String>()
            val routes = mutableListOf<String>()
            var mtuValue = 0
            var sessionName = ""

            override fun addAddress(address: String, prefixLength: Int): Builder {
                addresses += "$address/$prefixLength"
                return this
            }
            override fun addRoute(address: String, prefixLength: Int): Builder {
                routes += "$address/$prefixLength"
                return this
            }
            override fun setMtu(mtu: Int): Builder {
                mtuValue = mtu
                return this
            }
            override fun setSession(session: String): Builder {
                sessionName = session
                return this
            }
            override fun establish() = result()
        }
    }

    private val service = Service()
    private fun open(firmware: String = h30, attempt: (Int) -> ParcelFileDescriptor?) =
        establishUsbVpn("fe80::2", firmware, logs::add) {
            service.TestBuilder { attempt(service.builders.size) }.also { service.builders.add(it) }
        }

    @Test fun workingH30KeepsExplicitRoute() {
        val tunnel = open { ParcelFileDescriptor.createPipe().also { it[1].close() }[0] }
        tunnel.descriptor.use {
            assertFalse(tunnel.usesConnectedRoute)
            assertEquals(listOf("fe80::/64"), service.builders.single().routes)
            assertTrue(logs.isEmpty())
        }
    }

    @Test fun routeRejectionRetriesOnceWithFreshAddressOnlyBuilder() {
        val pipe = ParcelFileDescriptor.createPipe()
        pipe[0].use { fd ->
            pipe[1].close()
            val tunnel = open { if (it == 1) throw IllegalStateException("Cannot set route") else fd }
            assertSame(fd, tunnel.descriptor)
            assertTrue(tunnel.usesConnectedRoute)
            assertEquals(2, service.builders.size)
            assertEquals(listOf("fe80::/64"), service.builders[0].routes)
            assertTrue(service.builders[1].routes.isEmpty())
            service.builders.forEach {
                assertEquals(listOf("fe80::2/64"), it.addresses)
                assertEquals(1500, it.mtuValue)
                assertEquals("coorlay CarPlay", it.sessionName)
            }
            assertTrue(logs.single().contains("Cannot set route"))
        }
    }

    @Test fun invalidRouteAlsoRetriesButNeverLoopsOrHidesSecondFailure() {
        val second = IllegalStateException("Cannot set route")
        val failure = assertThrows(IllegalStateException::class.java) {
            open("H30.00096") { if (it == 1) throw IllegalArgumentException("Cannot set route") else throw second }
        }
        assertSame(second, failure)
        assertEquals(2, service.builders.size)
        assertTrue(logs.single().contains("IllegalArgumentException"))
    }

    @Test fun unrelatedFirmwareDoesNotChangeRoutePolicy() {
        val failure = IllegalStateException("Cannot set route")
        listOf("05.05.10600.H50.00032", "H30.00095", "H30.000960", "").forEach { version ->
            assertSame(failure, assertThrows(IllegalStateException::class.java) { open(version) { throw failure } })
        }
        assertEquals(4, service.builders.size)
        assertTrue(logs.isEmpty())
    }

    @Test fun addressErrorsAndPermissionFailuresAreNotRetried() {
        listOf(IllegalStateException("Cannot set address"), IllegalArgumentException("Invalid prefix"),
            SecurityException("Cannot set route"), IllegalStateException("Cannot set routes")).forEach { error ->
            assertSame(error, assertThrows(RuntimeException::class.java) { open { throw error } })
        }
        assertThrows(IOException::class.java) { open { null } }
        assertEquals(5, service.builders.size)
        assertTrue(logs.isEmpty())
    }

    @Test fun revokedPermissionDuringRetryStopsAttachment() {
        val error = assertThrows(IOException::class.java) {
            open { if (it == 1) throw IllegalStateException("Cannot set route") else null }
        }
        assertEquals("VpnService.establish returned null", error.message)
        assertEquals(2, service.builders.size)
    }

    @Test fun lookupUsesDistinctDestinationInSamePrefixAndScopesBothEndpointsToTun() {
        checkUsbVpnRoute(scoped(17), "tun1", logs::add) { local, peer ->
            assertEquals(address, local.address)
            assertNotEquals(local.address, peer.address)
            assertArrayEquals(address.address.copyOf(8), peer.address.address.copyOf(8))
            assertEquals(17, (local.address as Inet6Address).scopeId)
            assertEquals(17, (peer.address as Inet6Address).scopeId)
        }
        assertTrue(logs.single().contains("verified interface=tun1"))
    }

    @Test fun missingTunUsesExistingListenerWaitWithoutReopeningVpn() {
        var clock = 0L
        retryUsbListenerBind(attempt = {
            val name = if (clock == 0L) null else "tun0"
            checkUsbVpnRoute(if (name == null) address else scoped(12), name, logs::add) { _, _ -> }
        }, now = { clock }, pause = { clock += it })
        assertEquals(100L, clock)
    }

    @Test fun refusesWifiInterfaceAndUnscopedAddress() {
        assertThrows(IOException::class.java) {
            checkUsbVpnRoute(scoped(8), "wlan0", logs::add) { _, _ -> fail("Must not use Wi-Fi") }
        }
        assertThrows(SocketException::class.java) {
            checkUsbVpnRoute(address, "tun0", logs::add) { _, _ -> fail("Must not use an unscoped address") }
        }
    }

    @Test fun connectedRouteCanAppearAfterTunAddress() {
        var clock = 0L
        retryUsbListenerBind(attempt = {
            checkUsbVpnRoute(scoped(9), "tun1", logs::add) { _, _ ->
                if (clock == 0L) throw java.net.ConnectException("connect failed: ENETUNREACH")
            }
        }, now = { clock }, pause = { clock += it }, waitForRoute = true, report = logs::add)
        assertEquals(100L, clock)
        assertTrue(logs.first().contains("route pending"))
        assertTrue(logs.last().contains("verified interface=tun1"))
    }

    @Test fun addressAndRouteShareOneDeadlineAndKeepLastFailure() {
        var clock = 0L
        val unreachable = SocketException("ENETUNREACH")
        val failure = assertThrows(SocketException::class.java) {
            retryUsbListenerBind(attempt = {
                if (clock < 200) throw SocketException("EADDRNOTAVAIL")
                checkUsbVpnRoute(scoped(9), "tun1", logs::add) { _, _ -> throw unreachable }
            }, timeoutMillis = 350, now = { clock }, pause = { clock += it },
                waitForRoute = true, report = logs::add)
        }
        assertSame(unreachable, failure)
        assertEquals(350L, clock)
        assertEquals(2, logs.size)
        assertTrue(logs.last().contains("route check failed"))
    }

    @Test fun explicitRouteAndUnrelatedErrorsStillFailImmediately() {
        for ((fallback, message) in listOf(false to "ENETUNREACH", true to "EACCES", true to "EADDRINUSE")) {
            val error = SocketException(message)
            assertSame(error, assertThrows(SocketException::class.java) {
                retryUsbListenerBind(attempt = { throw error }, waitForRoute = fallback,
                    pause = { fail("Unexpected retry: $message") })
            })
        }
    }
}
