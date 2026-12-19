package com.coorlay.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class Iap2UsbMuxHostTest {
    @Test fun ordinaryVersionReplyCanConnectToLockdown() {
        connect(listOf(versionReply()))
    }

    @Test fun capturedIosVersionReplyWithFourExtraBytesCanConnectToLockdown() {
        // Issue #100: length=20, but the USB transfer carries 24 bytes.
        connect(listOf(versionReply() + byteArrayOf(0x49, 0x28, 0x73, 0)))
    }

    @Test fun fragmentedVersionReplyStillDiscardsItsBufferedTrailer() {
        val captured = versionReply() + byteArrayOf(0x6b, 0x28, 0x73, 0)
        connect(listOf(captured.copyOfRange(0, 8), captured.copyOfRange(8, captured.size)))
    }

    @Test fun staleTcpBeforeVersionReplyDoesNotBreakHandshake() {
        val stale = muxFrame(6, ByteArray(20))
        connect(listOf(stale + versionReply() + byteArrayOf(0x49, 0x28, 0x73, 0)))
    }

    @Test fun duplicatesAndHolesRepeatTheFirstMissingByteWithoutReplayingData() {
        val pipe = ScriptedPipe(listOf(versionReply()))
        val reports = mutableListOf<String>()
        Iap2UsbMuxHost.open(pipe, 50, reports::add).use { host ->
            val tcp = host.connect()
            fun packet(seq: Int, text: String, ack: Int) {
                tcp.onPacket(0x10, seq, text.toByteArray())
                assertEquals(0x10, pipe.writes.last()[29].toInt())
                assertEquals(ack, u32(pipe.writes.last(), 24))
            }
            packet(42, "ABC", 45)
            assertArrayEquals("ABC".toByteArray(), tcp.recv(32, 50))
            packet(42, "ABC", 45)
            packet(48, "GHI", 45)
            packet(48, "GHI", 45)
            assertNull(tcp.recv(32, 10))
            packet(43, "BCDEF", 51)
            assertArrayEquals("DEF".toByteArray(), tcp.recv(32, 50))
            assertArrayEquals("GHI".toByteArray(), tcp.recv(32, 50))
            packet(42, "ABCDEFGHI", 51)
            assertNull(tcp.recv(32, 10))
            assertTrue(reports.any { it.contains("gap expected=45 seq=48") })
            assertTrue(reports.any { it.contains("duplicates=2") })
            assertTrue(reports.none { it.contains("ABC") || it.contains("GHI") })
        }
    }

    @Test fun repeatedSynAckDoesNotRewindEitherDirection() {
        val pipe = ScriptedPipe(listOf(versionReply()))
        Iap2UsbMuxHost.open(pipe, 50).use { host ->
            val tcp = host.connect()
            tcp.send(ByteArray(5))
            tcp.onPacket(0x10, 42, byteArrayOf(1, 2))
            tcp.onPacket(0x12, 41, ByteArray(0))
            assertEquals(6, u32(pipe.writes.last(), 20))
            assertEquals(44, u32(pipe.writes.last(), 24))
            tcp.onPacket(0x10, 42, byteArrayOf(1, 2))
            tcp.onPacket(0x11, 43, byteArrayOf(2, 3))
            assertEquals(46, u32(pipe.writes.last(), 24))
            assertArrayEquals(byteArrayOf(1, 2), tcp.recv(8, 50))
            assertArrayEquals(byteArrayOf(3), tcp.recv(8, 50))
            assertArrayEquals(ByteArray(0), tcp.recv(8, 50))
        }
    }

    @Test fun outOfOrderFinWaitsForMissingDataEvenAcrossFragmentedUsbTransfers() {
        val pipe = ScriptedPipe(listOf(versionReply()))
        Iap2UsbMuxHost.open(pipe, 50).use { host ->
            val tcp = host.connect()
            fun incoming(seq: Int, text: String, flags: Int = 0x10): ByteArray {
                val header = ByteArray(20)
                put32(header, 0, (Iap2UsbMuxHost.LOCKDOWN_PORT shl 16) or tcp.sourcePort)
                put32(header, 4, seq)
                put32(header, 8, 1)
                header[12] = 0x50
                header[13] = flags.toByte()
                return muxFrame(6, header + text.toByteArray())
            }
            val tail = incoming(48, "GHI", 0x11)
            pipe.reads.add(tail.copyOf(11))
            pipe.reads.add(tail.copyOfRange(11, tail.size) + tail + incoming(45, "DEF"))
            assertNull(tcp.recv(10, 30))
            pipe.reads.add(incoming(42, "ABC"))
            val stream = ArrayList<Byte>()
            while (true) {
                val bytes = checkNotNull(tcp.recv(2, 1000))
                if (bytes.isEmpty()) break
                stream.addAll(bytes.toList())
            }
            assertArrayEquals("ABCDEFGHI".toByteArray(), stream.toByteArray())
            // Includes the FIN exactly once. Wait for the worker's ACK rather than racing recv().
            val acks = List(5) { checkNotNull(pipe.acks.poll(1, TimeUnit.SECONDS)) }
            assertEquals(listOf(42, 42, 42, 42, 52), acks)
        }
    }

    @Test fun permanentHoleTimesOutOnlyTheAffectedPortAndNeverDeliversTheTail() {
        val pipe = ScriptedPipe(listOf(versionReply()))
        Iap2UsbMuxHost.open(pipe, 50).use { host ->
            val stalled = host.connect()
            val healthy = host.connect()
            stalled.onPacket(0x10, 44, byteArrayOf(3))
            assertNull(stalled.recv(1, 5))
            val error = assertThrows(IphoneUsbException.TimedOut::class.java) { stalled.recv(1, 7000) }
            assertTrue(error.message!!.contains("expected=42"))
            assertEquals(0x14, pipe.writes.last()[29].toInt())
            assertEquals(42, u32(pipe.writes.last(), 24))
            healthy.onPacket(0x10, 42, byteArrayOf(4))
            assertArrayEquals(byteArrayOf(4), healthy.recv(1, 50))
        }
    }

    @Test fun capCountsEachUniqueByteOnceAcrossReadyAndPendingQueues() {
        val pipe = ScriptedPipe(listOf(versionReply()))
        Iap2UsbMuxHost.open(pipe, 50).use { host ->
            val tcp = host.connect()
            val chunk = ByteArray(32 * 1024)
            repeat(255) { tcp.onPacket(0x10, 42 + it * chunk.size, chunk) }
            val ack = 42 + 255 * chunk.size
            repeat(3) { tcp.onPacket(0x10, ack + 1, chunk) }
            assertEquals(ack, u32(pipe.writes.last(), 24))
            tcp.onPacket(0x10, ack, byteArrayOf(1))
            assertEquals(0x14, pipe.writes.last()[29].toInt())
            assertThrows(IphoneUsbException.Protocol::class.java) { tcp.recv(1, 50) }
        }
    }

    @Test fun overflowResetsOnlyTheStalledConnectionWithoutAcknowledgingTheExtraByte() {
        val pipe = ScriptedPipe(listOf(versionReply()))
        Iap2UsbMuxHost.open(pipe, readTimeoutMillis = 50).use { host ->
            val connection = host.connect(timeoutMillis = 1_000)
            val chunk = ByteArray(32 * 1024)
            val cap = 8 * 1024 * 1024
            repeat(cap / chunk.size) { connection.onPacket(0x10, 42 + it * chunk.size, chunk) }
            assertEquals(0x10, pipe.writes.last()[29].toInt())
            // A partial read frees exactly 100 bytes, not a whole chunk.
            assertEquals(100, connection.recv(100, 50)!!.size)
            connection.onPacket(0x10, 42 + cap, ByteArray(100))
            assertEquals(0x10, pipe.writes.last()[29].toInt())
            val count = pipe.writes.size
            connection.onPacket(0x11, 42 + cap + 100, byteArrayOf(1))
            connection.onPacket(0x10, 42 + cap + 101, byteArrayOf(2))
            assertEquals(count + 1, pipe.writes.size)
            assertEquals(0x14, pipe.writes.last()[29].toInt())
            assertEquals(42 + cap + 100, u32(pipe.writes.last(), 24))
            val error = assertThrows(IphoneUsbException.Protocol::class.java) { connection.recv(1, 50) }
            assertTrue(error.message!!.contains("receive buffer"))
            host.connect(timeoutMillis = 1_000).close()
        }
    }

    @Test fun drainingPartialPacketsAllowsMoreThanEightMiBOverTheConnection() {
        val pipe = ScriptedPipe(listOf(versionReply()))
        Iap2UsbMuxHost.open(pipe, readTimeoutMillis = 50).use { host ->
            val connection = host.connect(timeoutMillis = 1_000)
            val chunk = ByteArray(32 * 1024) { it.toByte() }
            repeat(260) {
                connection.onPacket(0x10, 42 + it * chunk.size, chunk)
                val head = connection.recv(17, 50)!!
                val tail = connection.recv(chunk.size, 50)!!
                assertArrayEquals(chunk, head + tail)
            }
        }
    }

    private fun connect(replies: List<ByteArray>) {
        val pipe = ScriptedPipe(replies)
        val host = Iap2UsbMuxHost.open(pipe, readTimeoutMillis = 50)
        try {
            host.connect(timeoutMillis = 1_000).close()
            assertEquals(20, pipe.writes[0].size)
            assertEquals(2, u32(pipe.writes[1], 0))
            assertEquals(17, pipe.writes[1].size)
            assertTrue(pipe.writes.any { u32(it, 0) == 6 })
        } finally {
            host.close()
        }
        assertTrue(pipe.closed)
    }

    private class ScriptedPipe(private val replies: List<ByteArray>) : UsbMuxIo {
        val writes = mutableListOf<ByteArray>()
        val acks = LinkedBlockingQueue<Int>()
        val reads = LinkedBlockingQueue<ByteArray>()
        @Volatile var closed = false

        override fun write(data: ByteArray, timeoutMillis: Int) {
            writes.add(data.copyOf())
            if (data.size == 36 && data[29].toInt() == 0x10) acks.add(u32(data, 24))
            when (u32(data, 0)) {
                0 -> replies.forEach(reads::add)
                6 -> if ((data[29].toInt() and 0xff) == 2) {
                    val tcp = ByteArray(20)
                    // The phone sends SYN-ACK from lockdownd back to the host's source port.
                    data.copyInto(tcp, 0, 18, 20)
                    data.copyInto(tcp, 2, 16, 18)
                    put32(tcp, 4, 41)
                    put32(tcp, 8, 1)
                    tcp[12] = 0x50
                    tcp[13] = 0x12
                    val response = muxFrame(6, tcp)
                    // Normal TCP framing must keep fragments buffered after SETUP.
                    reads.add(response.copyOfRange(0, 12))
                    reads.add(response.copyOfRange(12, response.size))
                }
            }
        }

        override fun read(timeoutMillis: Long): ByteArray? =
            reads.poll(timeoutMillis, TimeUnit.MILLISECONDS)

        override fun close() { closed = true }
    }

    companion object {
        private fun versionReply(): ByteArray = muxFrame(0, ByteArray(4)).also { put32(it, 8, 2) }

        private fun muxFrame(protocol: Int, payload: ByteArray): ByteArray =
            ByteArray(16 + payload.size).also {
                put32(it, 0, protocol)
                put32(it, 4, it.size)
                payload.copyInto(it, 16)
            }

        private fun put32(bytes: ByteArray, offset: Int, value: Int) {
            repeat(4) { bytes[offset + it] = (value ushr (24 - 8 * it)).toByte() }
        }

        private fun u32(bytes: ByteArray, offset: Int): Int =
            (0 until 4).fold(0) { value, i -> (value shl 8) or (bytes[offset + i].toInt() and 0xff) }
    }
}
