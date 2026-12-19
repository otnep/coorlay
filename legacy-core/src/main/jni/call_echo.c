/*
 * Residual loudspeaker echo after Android AEC, 16 kHz mono. Capture and playback
 * are independent clocks. Match their sample positions, not thread wakeup times.
 * The caller owns a zero-initialized, per-call state and serializes access.
 */
#include <stdint.h>

enum {
    FRAME = 320, WINDOW = 3 * FRAME, RING = 16384, MASK = RING - 1,
    MAX_DELAY = 8192, TAPS = 160, LEAD = 24, MAIN = TAPS - 1 - LEAD
};

typedef struct {
    float play[RING], coarse[RING / 4], mic[WINDOW], weights[TAPS];
    uint32_t written, aligned, candidate;
    int pending, locked, frame;
} CallEcho;

int call_echo_size(void) { return (int)sizeof(CallEcho); }

void call_echo_render(CallEcho *s, const int16_t *pcm, int count) {
    for (int i = 0; i < count; ++i) {
        uint32_t p = s->written++ & MASK;
        s->play[p] = pcm[i];
        if ((p & 3) == 3) {
            s->coarse[p / 4] = s->play[p] + s->play[p-1] + s->play[p-2] + s->play[p-3];
        }
    }
}

static void reset_filter(CallEcho *s) {
    for (int k = 0; k < TAPS; ++k) s->weights[k] = 0;
    s->locked = 0;
}

// Squared normalized correlation, independent of volume and microphone polarity.
static float correlation(float xy, float xx, float yy) {
    return xy * xy / (xx * yy + 1.0f);
}

// Search 60 ms of speech at 4 kHz, then refine at full rate. Pre-emphasis
// keeps rumble and sustained vowels from dominating delay estimation.
static void locate(CallEcho *s) {
    float near4[WINDOW / 4], prev = 0, power = 0;
    for (int i = 0; i < WINDOW; i += 4) {
        float v = s->mic[i] + s->mic[i+1] + s->mic[i+2] + s->mic[i+3];
        near4[i/4] = v - 0.85f * prev;
        prev = v;
        if (i) power += near4[i/4] * near4[i/4];
    }
    if (power < (WINDOW / 4) * 40 * 40) { s->pending = 0; return; }
    float best = 0;
    uint32_t end = 0;
    for (int d = 32; d <= MAX_DELAY; d += 4) {
        uint32_t base = ((s->written - d) & MASK) / 4 - WINDOW / 4;
        float last = s->coarse[base & (MASK / 4)], xx = 0, xy = 0;
        for (int i = 1; i < WINDOW / 4; ++i) {
            float v = s->coarse[(base + i) & (MASK / 4)];
            float x = v - 0.85f * last;
            last = v;
            xx += x * x;
            xy += x * near4[i];
        }
        float score = correlation(xy, xx, power);
        if (score > best) { best = score; end = (s->written - d) & ~3u; }
    }
    if (best < 0.12f) { s->pending = 0; return; }
    uint32_t refined = end;
    best = 0;
    for (int d = -6; d <= 6; ++d) {
        uint32_t base = end + d - WINDOW;
        float xx = 0, xy = 0, yy = 0;
        for (int i = 1; i < WINDOW; ++i) {
            float x = s->play[(base+i) & MASK] - 0.85f * s->play[(base+i-1) & MASK];
            float y = s->mic[i] - 0.85f * s->mic[i-1];
            xx += x*x; xy += x*y; yy += y*y;
        }
        float score = correlation(xy, xx, yy);
        if (score > best) { best = score; refined = end + d; }
    }
    if (best < 0.075f) { s->pending = 0; return; }
    // Require two independent windows with the same delay before subtracting.
    // Unsigned distance works even across the counter wrap.
    if (s->locked && refined - s->aligned + 6u <= 12u) {
        s->pending = 0;
    } else if (s->pending && refined - s->candidate + 5u <= 10u) {
        reset_filter(s);
        s->aligned = refined;
        s->locked = 1;
        s->pending = 0;
    } else {
        s->candidate = refined;
        s->pending = 1;
    }
}

// One 20 ms packet, in place. Return -1 without alignment, 0 on bypass,
// or the aligned offset in samples when a correlated echo was removed.
int call_echo_capture(CallEcho *s, int16_t *pcm) {
    for (int i = 0; i < WINDOW - FRAME; ++i) s->mic[i] = s->mic[i+FRAME];
    for (int i = 0; i < FRAME; ++i) s->mic[WINDOW-FRAME+i] = pcm[i];
    s->aligned += FRAME;
    s->candidate += FRAME;
    if (s->locked && (s->written - s->aligned < LEAD || s->written - s->aligned > MAX_DELAY + FRAME))
        reset_filter(s);
    // Four frames between surveys. Never hold audio for the delay search.
    if (++s->frame == 4) { s->frame = 0; locate(s); }
    if (!s->locked) return -1;

    float x[FRAME + TAPS], predicted[FRAME];
    uint32_t start = s->aligned - FRAME - MAIN - 1;
    for (int i = 0; i < FRAME + TAPS; ++i) x[i] = s->play[(start + i) & MASK];
    float rr = 0, rm = 0, mm = 0, pp = 0, pm = 0;
    for (int n = 0; n < FRAME; ++n) {
        float p = 0;
        for (int k = 0; k < TAPS; ++k) p += s->weights[k] * x[n+1+k];
        predicted[n] = p;
        float r = x[n+1+MAIN], m = pcm[n];
        rr += r*r; rm += r*m; mm += m*m; pp += p*p; pm += p*m;
    }
    if (rr < FRAME * 32 * 32 || mm < FRAME * 8 * 8) return 0;
    float coherent = correlation(pm, pp, mm);

    // NLMS on pre-emphasized samples. Freeze the path during independent
    // near-end speech. The estimate for this packet predates its training.
    if (correlation(rm, rr, mm) > 0.15f || (pm > 0 && coherent > 0.5f)) {
        for (int i = FRAME + TAPS - 1; i > 0; --i) x[i] -= 0.85f * x[i-1];
        float norm = TAPS * 64 * 64;
        for (int k = 1; k < TAPS; ++k) norm += x[k] * x[k];
        for (int n = 0; n < FRAME; ++n) {
            norm += x[n+TAPS] * x[n+TAPS];
            float err = pcm[n] - 0.85f * s->mic[WINDOW-FRAME+n-1];
            for (int k = 0; k < TAPS; ++k) err -= s->weights[k] * x[n+1+k];
            float step = 0.25f * err / (norm > TAPS * 64 * 64 ? norm : TAPS * 64 * 64);
            for (int k = 0; k < TAPS; ++k) s->weights[k] += step * x[n+1+k];
            norm -= x[n+1] * x[n+1];
        }
        float energy = 0;
        for (int k = 0; k < TAPS; ++k) energy += s->weights[k] * s->weights[k];
        if (!(energy <= 4.0f)) { reset_filter(s); return -1; }
    }

    // Only subtract a component that predicts the *current* mic signal.
    // Cap the projection at the energy-minimizing value. No voice gate.
    if (pm <= 0 || coherent < 0.10f || pp < FRAME * 4 * 4) return 0;
    float scale = pm > pp ? 1.0f : pm / pp;
    for (int n = 0; n < FRAME; ++n) {
        float clean = pcm[n] - scale * predicted[n];
        pcm[n] = (int16_t)(clean > 32767 ? 32767 : clean < -32768 ? -32768 : clean);
    }
    return (int)(s->written - s->aligned);
}

#ifdef __ANDROID__
#include <jni.h>

#define JNI_ECHO(name) Java_com_coorlay_media_NativeCallEcho_##name

JNIEXPORT jint JNICALL JNI_ECHO(size)(JNIEnv *env, jclass type) {
    (void)env; (void)type;
    return call_echo_size();
}

static CallEcho *state(JNIEnv *env, jobject buffer) {
    if (!buffer || (*env)->GetDirectBufferCapacity(env, buffer) < call_echo_size()) return 0;
    return (CallEcho *)(*env)->GetDirectBufferAddress(env, buffer);
}

JNIEXPORT void JNICALL JNI_ECHO(render)(JNIEnv *env, jclass type, jobject buffer,
                                         jbyteArray pcm, jint off, jint len) {
    (void)type;
    CallEcho *s = state(env, buffer);
    if (!s || !pcm || off < 0 || len <= 0 || (len & 1) || off > (*env)->GetArrayLength(env, pcm) - len) return;
    // AudioTrack can accept a partial write. Copy only those samples, after leveling.
    int16_t block[FRAME];
    while (len > 0) {
        int bytes = len < 2 * FRAME ? len : 2 * FRAME;
        (*env)->GetByteArrayRegion(env, pcm, off, bytes, (jbyte *)block);
        call_echo_render(s, block, bytes / 2);
        off += bytes;
        len -= bytes;
    }
}

JNIEXPORT jint JNICALL JNI_ECHO(capture)(JNIEnv *env, jclass type, jobject buffer, jbyteArray pcm) {
    (void)type;
    CallEcho *s = state(env, buffer);
    if (!s || !pcm || (*env)->GetArrayLength(env, pcm) != 2 * FRAME) return -1;
    int16_t block[FRAME];
    (*env)->GetByteArrayRegion(env, pcm, 0, 2 * FRAME, (jbyte *)block);
    int result = call_echo_capture(s, block);
    if (result > 0) (*env)->SetByteArrayRegion(env, pcm, 0, 2 * FRAME, (jbyte *)block);
    return result;
}
#endif
