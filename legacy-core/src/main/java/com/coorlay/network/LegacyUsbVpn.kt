package com.coorlay.network

import android.net.VpnService
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.net.BindException
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetSocketAddress

internal const val USB_VPN_PREFIX = 64
internal const val USB_VPN_MTU = 1500
private const val LINK_LOCAL_ROUTE = "fe80::"

internal class UsbVpnTunnel(val descriptor: ParcelFileDescriptor, val usesConnectedRoute: Boolean)

/** Android 4.3 assigns the address before VpnJni installs the explicit routes. */
internal fun establishUsbVpn(
    linkLocal: String,
    firmware: String,
    report: (String) -> Unit,
    newBuilder: () -> VpnService.Builder,
): UsbVpnTunnel {
    fun builder() = newBuilder()
        .addAddress(linkLocal, USB_VPN_PREFIX)
        .setSession("coorlay CarPlay")
        .setMtu(USB_VPN_MTU)

    fun open(builder: VpnService.Builder) = builder.establish()
        ?: throw IOException("VpnService.establish returned null")

    val primary = builder().addRoute(LINK_LOCAL_ROUTE, USB_VPN_PREFIX)
    try {
        return UsbVpnTunnel(open(primary), usesConnectedRoute = false)
    } catch (error: RuntimeException) {
        // VpnJni reports EINVAL as IllegalArgumentException and system errors as IllegalStateException.
        if (error !is IllegalArgumentException && error !is IllegalStateException) throw error
        if (error.message != "Cannot set route" ||
            !".${firmware.trim()}".endsWith(".H30.00096", ignoreCase = true)
        ) throw error
        report("VPN H30.00096 ${error.javaClass.simpleName}: Cannot set route fe80::/64, retrying with address only")
    }

    // Builder retains its routes. Keep the /64 so the kernel can supply the connected route.
    return UsbVpnTunnel(open(builder()), usesConnectedRoute = true)
}

/** Check the kernel's route on the TUN before advertising AirPlay. UDP connect sends no data. */
internal fun checkUsbVpnRoute(
    local: Inet6Address,
    interfaceName: String?,
    report: (String) -> Unit,
    probe: (InetSocketAddress, InetSocketAddress) -> Unit = { local, peer ->
        // DatagramSocket only implements Closeable from API 19. The SocketAddress
        // overload propagates route lookup failures on Android 4.3.
        val socket = DatagramSocket(local)
        try {
            socket.connect(peer)
        } finally {
            socket.close()
        }
    },
) {
    if (interfaceName == null || local.scopeId <= 0) {
        // Share the listener's bounded wait for the newly assigned address.
        throw BindException("EADDRNOTAVAIL: VPN interface pending")
    }
    if (!interfaceName.startsWith("tun")) throw IOException("VPN address belongs to $interfaceName")
    val peer = local.address
    peer[peer.lastIndex] = (peer.last().toInt() xor 1).toByte()
    val target = Inet6Address.getByAddress(null, peer, local.scopeId)
    probe(InetSocketAddress(local, 0), InetSocketAddress(target, 9))
    report("VPN connected route verified interface=$interfaceName prefix=fe80::/64")
}
