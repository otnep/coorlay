package com.coorlay.transport

import java.util.ArrayDeque

/**
 * One USBMUX TCP receive stream, guarded by its connection's state lock.
 * [next] counts contiguous bytes accepted, independent of how fast TLS drains [ready].
 * Subtract in 32 bits first to unwrap each wire sequence around the current ACK. All
 * retained offsets are much less than half the sequence space away, even across wrap.
 */
internal class UsbMuxReceiveQueue(firstSequence: Int) {
    private class Fragment(val start: Long, val data: ByteArray) {
        val end: Long get() = start + data.size
    }

    private val ready = ArrayDeque<ByteArray>()
    private val pending = ArrayList<Fragment>() // Sorted, disjoint, strictly ahead of next.
    private var next = firstSequence.toLong()
    private var finAt: Long? = null
    private var gapSinceNs = 0L
    private var bytes = 0
    private var duplicates = 0
    private var overlaps = 0
    private var gaps = 0
    private var events = 0

    val acknowledgement: Int get() = next.toInt()
    val readable: Boolean get() = ready.isNotEmpty()
    var finished = false
        private set
    private val hasGap: Boolean get() = pending.isNotEmpty() || finAt != null

    fun gapRemainingNs(nowNs: Long): Long =
        if (hasGap) GAP_TIMEOUT_NS - (nowNs - gapSinceNs) else Long.MAX_VALUE

    fun take(maxBytes: Int): ByteArray {
        val packet = ready.removeFirst()
        bytes -= minOf(packet.size, maxBytes)
        if (packet.size <= maxBytes) return packet
        ready.addFirst(packet.copyOfRange(maxBytes, packet.size))
        return packet.copyOf(maxBytes)
    }

    /** Returns occasional sequence diagnostics, never the contents of a packet. */
    fun accept(sequence: Int, payload: ByteArray, fin: Boolean, nowNs: Long): String? {
        if (finished) return null
        val before = next
        val start = next + (sequence - acknowledgement).toLong()
        val end = start + payload.size
        val hadGap = hasGap
        val previousBytes = bytes
        if (start > next && end - next > MAX_BYTES) {
            // Outside the receive window. Repeat the cumulative ACK without reserving space.
            return diagnostic("outside-window", before, sequence, payload.size)
        }
        if (fin && end >= next) {
            if ((finAt != null && finAt != end) || (pending.isNotEmpty() && pending.last().end > end)) {
                throw IphoneUsbException.Protocol("USBMUX TCP conflicting FIN sequence")
            }
            finAt = end
        }
        if (end > (finAt ?: Long.MAX_VALUE)) {
            throw IphoneUsbException.Protocol("USBMUX TCP payload beyond FIN")
        }

        // Keep the first copy of each byte. A retransmission may straddle several holes,
        // including a prefix already handed to TLS and a suffix still waiting for a gap.
        var cursor = maxOf(start, next)
        var index = 0
        while (cursor < end) {
            val queued = pending.getOrNull(index)
            if (queued != null && queued.start <= cursor) {
                cursor = maxOf(cursor, queued.end)
                index++
                continue
            }
            val limit = if (queued == null) end else minOf(end, queued.start)
            val length = (limit - cursor).toInt()
            if (length > MAX_BYTES - bytes) {
                throw IphoneUsbException.Protocol("USBMUX TCP receive buffer exceeded $MAX_BYTES bytes")
            }
            val part = if (length == payload.size) payload
                else payload.copyOfRange((cursor - start).toInt(), (limit - start).toInt())
            if (cursor == next) {
                ready.addLast(part)
                next = limit
                // Moving a retained fragment to ready must not charge its bytes a second time.
                while (pending.isNotEmpty() && pending.first().start == next) {
                    val contiguous = pending.removeAt(0)
                    ready.addLast(contiguous.data)
                    next = contiguous.end
                }
                cursor = next
            } else {
                // Bound object overhead even for a run of isolated one-byte segments.
                if (pending.size >= MAX_FRAGMENTS) {
                    throw IphoneUsbException.Protocol("USBMUX TCP too many out-of-order fragments")
                }
                pending.add(index++, Fragment(cursor, part))
                cursor = limit
            }
            bytes += length
        }
        if (finAt == next) {
            next++
            finAt = null
            finished = true
        }
        if (hasGap && (!hadGap || next != before)) gapSinceNs = nowNs
        val added = bytes - previousBytes
        val event = when {
            payload.isNotEmpty() && added == 0 -> { duplicates++; "duplicate" }
            added < payload.size -> { overlaps++; "overlap" }
            start > before -> { gaps++; "gap" }
            hadGap && !hasGap -> "reordered"
            else -> return null
        }
        return diagnostic(event, before, sequence, payload.size)
    }

    private fun diagnostic(event: String, expected: Long, sequence: Int, size: Int): String? {
        events++
        if (events > 4 && (events and (events - 1)) != 0) return null
        return "USBMUX TCP $event expected=${expected.toUInt()} seq=${sequence.toUInt()} bytes=$size " +
            "ack=${acknowledgement.toUInt()} duplicates=$duplicates overlaps=$overlaps gaps=$gaps pending=${pending.size}"
    }

    private companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
        const val MAX_FRAGMENTS = 256
        const val GAP_TIMEOUT_NS = 5_000_000_000L
    }
}
