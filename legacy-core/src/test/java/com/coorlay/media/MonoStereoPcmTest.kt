package com.coorlay.media

import org.junit.Assert.*
import org.junit.Test

class MonoStereoPcmTest {
    @Test fun duplicatesSignedSamplesWithoutChangingVolumeOrderOrSource() {
        val source = byteArrayOf(99, 0, -128, -1, 127, -1, -1, 0, 0, 99)
        val original = source.copyOf()
        val result = MonoStereoPcm().convert(source, 1, 8)
        assertArrayEquals(byteArrayOf(0, -128, 0, -128, -1, 127, -1, 127, -1, -1, -1, -1, 0, 0, 0, 0), result)
        assertArrayEquals(original, source)
    }
    @Test fun shorterNextPacketReusesBufferAndWritesOnlyValidPrefix() {
        val converter = MonoStereoPcm()
        val first = converter.convert(ByteArray(8), 0, 8)
        val next = converter.convert(byteArrayOf(1, 2), 0, 2)
        assertSame(first, next)
        assertArrayEquals(byteArrayOf(1, 2, 1, 2), next.copyOf(4))
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsTruncatedSample() {
        MonoStereoPcm().convert(ByteArray(3), 0, 3)
    }
}
