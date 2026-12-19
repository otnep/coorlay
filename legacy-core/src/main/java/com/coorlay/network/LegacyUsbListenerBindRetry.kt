package com.coorlay.network

import java.net.SocketException

/** The connected route can appear after the address. Both share the same startup deadline. */
internal fun <T> retryUsbListenerBind(
    attempt: () -> T,
    timeoutMillis: Long = 5000,
    now: () -> Long = { System.nanoTime() / 1_000_000L },
    pause: (Long) -> Unit = Thread::sleep,
    waitForRoute: Boolean = false,
    report: (String) -> Unit = {},
): T {
    val deadline = now() + timeoutMillis
    var reportedPending = false
    while (true) {
        try { return attempt() }
        catch (error: SocketException) {
            val message = error.message.orEmpty()
            val addressPending = message.contains("EADDRNOTAVAIL") ||
                message.contains("Cannot assign requested address", ignoreCase = true)
            val routePending = waitForRoute && (message.contains("ENETUNREACH") ||
                message.contains("Network is unreachable", ignoreCase = true))
            val remaining = deadline - now()
            if (!addressPending && !routePending) throw error
            if (remaining <= 0) {
                if (routePending) report("VPN connected route check failed: $message")
                throw error
            }
            if (!reportedPending) {
                report(if (routePending) "VPN connected route pending, retrying lookup"
                    else "VPN IPv6 address is not bindable yet; retrying AirPlay listener")
                reportedPending = true
            }
            pause(minOf(100L, remaining))
        }
    }
}
