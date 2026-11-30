package com.coorlay.media

/** S16 LE mono to identical left/right samples. Reuses storage on the audio worker. */
internal class MonoStereoPcm {
    private var buffer = ByteArray(0)
    fun convert(source: ByteArray, offset: Int, length: Int): ByteArray {
        require(offset >= 0 && length >= 0 && offset <= source.size - length && length % 2 == 0)
        if (buffer.size < length * 2) buffer = ByteArray(length * 2)
        var out = 0
        var input = offset
        while (input < offset + length) {
            val low = source[input++]; val high = source[input++]
            buffer[out++] = low; buffer[out++] = high
            buffer[out++] = low; buffer[out++] = high
        }
        return buffer
    }
}
