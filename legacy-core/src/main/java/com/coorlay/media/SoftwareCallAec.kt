package com.coorlay.media

import java.io.Closeable
import kotlin.math.log10

/** Session-owned, serialized native AEC. Only 16 kHz mono / 20 ms calls enter this path. */
internal class SoftwareCallAec(private val report: (String) -> Unit) : Closeable {
    private var owner: Any? = null
    private var history = CallPlaybackReference()
    private var handle = 0L
    private var failed = false
    private var playing = false
    private var settleUntil = 0L
    private var processed = 0
    private var skipped = 0
    private var inputPower = 0.0
    private var outputPower = 0.0
    private var referencePower = 0.0
    private var maxMicros = 0L
    private var lastReport = 0L
    private val reference = ByteArray(640)
    private val output = ByteArray(640)

    @Synchronized fun begin(token: Any) {
        release(); owner=token; history=CallPlaybackReference(); failed=false; playing=false; settleUntil=0
        processed=0; skipped=0; inputPower=0.0; outputPower=0.0; referencePower=0.0; maxMicros=0; lastReport=0
        report("CALL-AEC start SpeexDSP 1.2.1 rate=16000 frame=20ms tail=256ms referenceOffset=0ms; source=MIC; system AEC and attenuation bypassed")
    }
    @Synchronized fun append(token: Any, pcm: ByteArray, offset: Int, length: Int) {
        if(owner===token) history.append(pcm,offset,length)
    }
    @Synchronized fun position(token: Any, samples: Long, playing: Boolean, now: Long) {
        if(owner===token) {
            if(this.playing != playing) {
                release(); settleUntil=now+40_000_000L; this.playing=playing
            }
            history.position(samples,playing,now)
        }
    }
    @Synchronized fun process(frame: ByteArray, endNanos: Long) {
        if(owner==null || failed || frame.size!=640) return
        if(endNanos < settleUntil) { skipped++; return }
        try {
            if(handle==0L) {
                if(!NativeCallAec.available) { failed=true; report("CALL-AEC unavailable; passing microphone unchanged"); return }
                handle=NativeCallAec.create()
                if(handle==0L) { failed=true; report("CALL-AEC allocation failed; passing microphone unchanged"); return }
            }
            // Use the current playback clock; capture/HAL and acoustic delays lie inside the adaptive tail.
            // Do not shift reference backwards by a guessed delay: that can make it arrive after its echo.
            if(!history.frame(endNanos,0,reference)) {
                skipped++; release(); stats(endNanos); return
            }
            val start=System.nanoTime()
            val result=NativeCallAec.process(handle,frame,reference,output)
            maxMicros=maxOf(maxMicros,(System.nanoTime()-start)/1000)
            if(result!=0) { failed=true;release();report("CALL-AEC error=$result; passing microphone unchanged");return }
            for(i in frame.indices step 2) {
                val a=(frame[i].toInt() and 255) or (frame[i+1].toInt() shl 8)
                val b=(output[i].toInt() and 255) or (output[i+1].toInt() shl 8)
                val c=(reference[i].toInt() and 255) or (reference[i+1].toInt() shl 8)
                inputPower+=a.toDouble()*a;outputPower+=b.toDouble()*b;referencePower+=c.toDouble()*c
            }
            output.copyInto(frame);processed++;stats(endNanos)
        } catch(e: LinkageError) { failed=true;release();report("CALL-AEC native failure ${e.javaClass.simpleName}; microphone bypass") }
          catch(e: Exception) { failed=true;release();report("CALL-AEC failure ${e.javaClass.simpleName}; microphone bypass") }
    }
    private fun stats(now: Long, force: Boolean=false) {
        if(lastReport==0L) lastReport=now
        if(!force && now-lastReport<5_000_000_000L)return
        fun db(p:Double)=10*log10(maxOf(1.0,p)/maxOf(1,processed*320)/1073741824.0)
        report("CALL-AEC frames=$processed referenceMiss=$skipped micDb=${db(inputPower).toInt()} outDb=${db(outputPower).toInt()} refDb=${db(referencePower).toInt()} refSamples=${history.written} maxProcessUs=$maxMicros")
        processed=0;skipped=0;inputPower=0.0;outputPower=0.0;referencePower=0.0;maxMicros=0;lastReport=now
    }
    @Synchronized fun end(token: Any) { if(owner===token){stats(System.nanoTime(),true);owner=null;release();report("CALL-AEC end")} }
    private fun release() { if(handle!=0L){NativeCallAec.destroy(handle);handle=0} }
    @Synchronized override fun close() { owner?.let { end(it) };release() }
}
internal object NativeCallAec {
    val available = try { System.loadLibrary("coorlay_call_aec");true } catch(_: LinkageError){false}
    @JvmStatic external fun create(): Long
    @JvmStatic external fun process(handle: Long, mic: ByteArray, reference: ByteArray, output: ByteArray): Int
    @JvmStatic external fun destroy(handle: Long)
}
