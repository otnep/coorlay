package com.coorlay.transport

import java.io.ByteArrayOutputStream
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class UsbMuxReceiveQueueTest {
    @Test fun aRetransmissionCanBridgeSeveralHolesWithoutReplacingEarlierBytes() {
        val queue = UsbMuxReceiveQueue(100)
        queue.accept(102, "CD".toByteArray(), false, 1)
        queue.accept(106, "GH".toByteArray(), false, 2)
        queue.accept(101, "BxxEFxxI".toByteArray(), false, 3)
        assertFalse(queue.readable)
        assertEquals(100, queue.acknowledgement)
        queue.accept(100, "Axxxx".toByteArray(), false, 4)
        assertEquals(109, queue.acknowledgement)
        assertArrayEquals("ABCDEFGHI".toByteArray(), drain(queue))
    }

    @Test fun crossedSequenceBoundariesAndPendingFinUseModulo32Arithmetic() {
        for (start in listOf(-2, Int.MAX_VALUE - 1)) {
            val queue = UsbMuxReceiveQueue(start)
            queue.accept(start + 4, ByteArray(0), true, 1)
            queue.accept(start + 2, byteArrayOf(3, 4), false, 2)
            queue.accept(start, byteArrayOf(1), false, 3)
            assertEquals(start + 1, queue.acknowledgement)
            assertFalse(queue.finished)
            queue.accept(start, byteArrayOf(1, 2, 3), false, 4)
            assertTrue(queue.finished)
            assertEquals(start + 5, queue.acknowledgement)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), drain(queue))
        }
    }

    @Test fun onlyForwardProgressRestartsTheGapDeadline() {
        val queue = UsbMuxReceiveQueue(100)
        queue.accept(103, byteArrayOf(4), false, 0)
        queue.accept(103, byteArrayOf(4), false, 3_000_000_000)
        queue.accept(104, byteArrayOf(5), false, 4_000_000_000)
        assertEquals(1_000_000_000, queue.gapRemainingNs(4_000_000_000))
        queue.accept(100, byteArrayOf(1), false, 4_000_000_000)
        assertEquals(4_000_000_000, queue.gapRemainingNs(5_000_000_000))
        queue.accept(101, byteArrayOf(2, 3), false, 6_000_000_000)
        assertEquals(Long.MAX_VALUE, queue.gapRemainingNs(16_000_000_000))
    }

    @Test fun sparsePendingDataIsBoundedAndFarSequencesAreNotAcknowledged() {
        val queue = UsbMuxReceiveQueue(0)
        queue.accept(Int.MAX_VALUE, byteArrayOf(1), true, 0)
        assertEquals(0, queue.acknowledgement)
        assertEquals(Long.MAX_VALUE, queue.gapRemainingNs(0))
        repeat(256) { queue.accept(it * 2 + 1, byteArrayOf(1), false, 1) }
        assertThrows(IphoneUsbException.Protocol::class.java) {
            queue.accept(513, byteArrayOf(2), false, 2)
        }
    }

    @Test fun fillingAGapAtCapacityCountsOnlyNewBytesAndFreesThemOnRead() {
        val queue = UsbMuxReceiveQueue(0)
        val chunk = ByteArray(32 * 1024)
        repeat(255) { queue.accept((it + 1) * chunk.size, chunk, false, 1) }
        queue.accept(0, chunk, false, 2)
        val cap = 8 * 1024 * 1024
        assertEquals(cap, queue.acknowledgement)
        queue.accept(cap - chunk.size, chunk, false, 3)
        repeat(256) { assertArrayEquals(chunk, queue.take(chunk.size)) }
        assertFalse(queue.readable)
        queue.accept(cap, chunk, false, 4)
        assertArrayEquals(chunk, queue.take(chunk.size))
    }

    @Test fun aPendingFinDoesNotAllowDataPastTheStreamEnd() {
        val queue = UsbMuxReceiveQueue(100)
        queue.accept(105, ByteArray(0), true, 0)
        assertThrows(IphoneUsbException.Protocol::class.java) {
            queue.accept(100, ByteArray(6), false, 1)
        }
        assertFalse(queue.readable)
        assertEquals(100, queue.acknowledgement)
    }

    @Test fun shuffledDuplicatesAndOverlapsMatchABytewiseReferenceStream() {
        val random = Random(20261218)
        repeat(100) {
            val first = when (it % 3) {
                0 -> -100
                1 -> Int.MAX_VALUE - 100
                else -> random.nextInt()
            }
            val queue = UsbMuxReceiveQueue(first)
            val source = random.nextBytes(2048)
            val seen = BooleanArray(source.size)
            var contiguous = 0
            val output = ByteArrayOutputStream()
            val packets = (source.indices step 64).toList() + List(48) { random.nextInt(source.size) }
            for (start in packets.shuffled(random)) {
                val end = minOf(source.size, start + random.nextInt(64, 130))
                val part = source.copyOfRange(start, end)
                seen.fill(true, start, end)
                while (contiguous < seen.size && seen[contiguous]) contiguous++
                repeat(random.nextInt(1, 4)) {
                    queue.accept(first + start, part, false, 0)
                    assertEquals(first + contiguous, queue.acknowledgement)
                    while (queue.readable) output.write(queue.take(random.nextInt(1, 34)))
                    assertEquals(contiguous, output.size())
                }
            }
            assertArrayEquals(source, output.toByteArray())
        }
    }

    private fun drain(queue: UsbMuxReceiveQueue): ByteArray {
        val out = ByteArrayOutputStream()
        while (queue.readable) out.write(queue.take(3))
        return out.toByteArray()
    }
}
