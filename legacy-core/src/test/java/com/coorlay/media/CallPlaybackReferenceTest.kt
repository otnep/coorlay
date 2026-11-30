package com.coorlay.media
import org.junit.Assert.*
import org.junit.Test
class CallPlaybackReferenceTest {
    private fun pcm(n: Int) = ByteArray(n*2).also { a -> for(i in 0 until n){a[i*2]=i.toByte();a[i*2+1]=(i shr 8).toByte()} }
    private fun value(a: ByteArray) = (a[0].toInt() and 255) or (a[1].toInt() shl 8)
    @Test fun usesPlaybackHeadInsteadOfQueuedTail() {
        val r=CallPlaybackReference();r.append(pcm(6400),0,12800);r.position(1600,true,1_000_000_000)
        val out=ByteArray(640);assertTrue(r.frame(1_000_000_000,0,out));assertEquals(1280,value(out))
    }
    @Test fun alignsEarlierCaptureAndAdditionalDelay() {
        val r=CallPlaybackReference();r.append(pcm(6400),0,12800);r.position(3200,true,1_000_000_000)
        val out=ByteArray(640);assertTrue(r.frame(980_000_000,1280,out));assertEquals(1280,value(out))
    }
    @Test fun prebufferDoesNotPretendQueuedSoundWasPlayed() {
        val r=CallPlaybackReference();r.append(pcm(3200),0,6400);r.position(0,false,0)
        val out=ByteArray(640);assertTrue(r.frame(100_000_000,1280,out));assertArrayEquals(ByteArray(640),out)
    }
    @Test fun pauseEventuallySuppliesSilenceInsteadOfRepeatingLastAudio() {
        val r=CallPlaybackReference();r.append(pcm(6400),0,12800);r.position(1600,false,1_000_000_000)
        val out=ByteArray(640);assertTrue(r.frame(1_200_000_000,0,out));assertArrayEquals(ByteArray(640),out)
    }
    @Test fun rejectsOverwrittenHistory() {
        val r=CallPlaybackReference();val a=pcm(40000);r.append(a,0,a.size);r.position(1600,true,0)
        assertFalse(r.frame(0,0,ByteArray(640)))
    }
}
