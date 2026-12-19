/*
 * Residual loudspeaker echo after Android AEC, 16 kHz mono. Capture and playback
 * are independent clocks. Match their sample positions, not thread wakeup times.
 * The caller owns a zero-initialized, per-call state and serializes access.
 */
#include <stdint.h>

enum {
    FRAME = 320, WINDOW = 3 * FRAME, RING = 16384, MASK = RING - 1,
    MAX_DELAY = 8192, TAPS = 160, LEAD = 24, MAIN = TAPS - 1 - LEAD,
    TRUST_FRAMES = 4, EXPIRED = MAX_DELAY / FRAME + 2
};

typedef struct {
    float play[RING], coarse[RING / 4], mic[WINDOW], weights[TAPS];
    uint32_t written, aligned, candidate;
    float recentPower;
    int pending, locked, frame, good, onsetHold, retry, sinceRender;
    unsigned matches;
    int reused, frozen, searches;
} CallEcho;

int call_echo_size(void) { return (int)sizeof(CallEcho); }

void call_echo_render(CallEcho *s, const int16_t *pcm, int count) {
    if (count <= 0) return;
    if (s->sinceRender == EXPIRED) {
        // AudioTrack stopped accepting PCM for longer than our entire delay
        // range. Do not splice the previous word onto the next onset.
        for (int i = 0; i < RING; ++i) s->play[i] = 0;
        for (int i = 0; i < RING / 4; ++i) s->coarse[i] = 0;
    }
    s->sinceRender = 0;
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
    s->good = 0;
    s->matches = 0;
    s->pending = 0;
    s->locked = 0;
}

// Squared normalized correlation, independent of volume and microphone polarity.
static float correlation(float xy, float xx, float yy) {
    return xy * xy / (xx * yy + 1.0f);
}

// A playout gap can move the reference without changing the acoustic path.
// Validate a new offset against the *old* filter, before learning from this
// packet. Testing just every other sample bounds the cost of a failed match.
static int matches_path(const CallEcho *s, uint32_t end) {
    float pp = 0, pm = 0, mm = 0;
    for (int n = 0; n < FRAME; n += 2) {
        float p = 0;
        uint32_t base = end - FRAME - MAIN + n;
        for (int k = 0; k < TAPS; ++k) p += s->weights[k] * s->play[(base+k) & MASK];
        float m = s->mic[WINDOW-FRAME+n];
        pp += p*p; pm += p*m; mm += m*m;
    }
    return pp > (FRAME / 2) * 32 * 32 && pm > 0.35f * pp && pm < 3.0f * pp &&
        correlation(pm, pp, mm) > 0.75f;
}

// On the first two packets after silence the 60 ms measurement includes
// mostly microphone noise. Confirm the pause in the *delayed* speaker PCM.
static int follows_pause(const CallEcho *s, uint32_t end) {
    float power = 0;
    for (int i = 2 * FRAME; i < 5 * FRAME; i += 4) {
        float sample = s->play[(end - 1 - i) & MASK];
        power += sample * sample;
    }
    return power < (3 * FRAME / 4) * 64 * 64;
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
    ++s->searches;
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
    // Reuse a proven path only if it predicts the current packet. Otherwise
    // require two independent windows as on a cold start.
    if (s->locked && (refined == s->aligned ||
        (refined - s->aligned + 6u <= 12u && s->matches))) {
        // Let the adaptive filter track small clock changes while it still matches.
        s->pending = 0;
    } else if (s->good >= TRUST_FRAMES && (best >= 0.45f || follows_pause(s, refined)) &&
               matches_path(s, refined)) {
        s->aligned = refined;
        s->locked = 1;
        s->pending = 0;
        ++s->reused;
    } else if (s->pending && refined - s->candidate + 5u <= 10u) {
        if (s->pending <= WINDOW / FRAME) return;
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
    if (s->pending) ++s->pending;
    if (s->locked && (s->written - s->aligned < LEAD || s->written - s->aligned > MAX_DELAY + FRAME)) {
        s->locked = 0;
        s->pending = 0;
        s->matches = 0;
    }
    float mm = 0;
    for (int n = 0; n < FRAME; ++n) mm += (float)pcm[n] * pcm[n];
    // Probe the first audible packet after a pause instead of waiting for
    // the next 80 ms survey. Skip the expensive search during silence.
    if (s->onsetHold) --s->onsetHold;
    int onset = s->good >= TRUST_FRAMES && !s->onsetHold &&
        mm > FRAME * 64 * 64 && mm > 3.0f * s->recentPower;
    s->recentPower += 0.35f * (mm - s->recentPower);
    if (onset) s->onsetHold = 6;
    if (s->sinceRender < EXPIRED) ++s->sinceRender;
    if (s->sinceRender == EXPIRED) {
        s->locked = s->pending = s->retry = 0;
        s->matches = 0;
        return -1;
    }
    // A stable prediction needs fewer full delay searches on the head unit.
    int steady = s->locked && s->matches == 7u && s->good >= TRUST_FRAMES;
    if (++s->frame >= (steady ? 12 : 4) || onset || s->retry) {
        s->frame = 0;
        if (mm >= FRAME * 8 * 8) locate(s);
        else s->pending = 0;
    }
    s->retry = onset;
    if (!s->locked) return -1;

    float x[FRAME + TAPS], predicted[FRAME];
    uint32_t start = s->aligned - FRAME - MAIN - 1;
    for (int i = 0; i < FRAME + TAPS; ++i) x[i] = s->play[(start + i) & MASK];
    float rr = 0, rm = 0, pp = 0, pm = 0;
    for (int n = 0; n < FRAME; ++n) {
        float p = 0;
        for (int k = 0; k < TAPS; ++k) p += s->weights[k] * x[n+1+k];
        predicted[n] = p;
        float r = x[n+1+MAIN], m = pcm[n];
        rr += r*r; rm += r*m; pp += p*p; pm += p*m;
    }
    if (rr < FRAME * 32 * 32 || mm < FRAME * 8 * 8) {
        s->matches = 0;
        return 0;
    }
    float coherent = correlation(pm, pp, mm);
    if (pm > 0 && coherent > 0.8f && pp > FRAME * 16 * 16) {
        if (s->good < TRUST_FRAMES) ++s->good;
        s->retry = 0;
    }
    int trained = s->good >= TRUST_FRAMES;
    s->matches = ((s->matches << 1) | (pm > 0 && coherent >= 0.04f)) & 7u;

    // NLMS on pre-emphasized samples. The estimate for this packet predates its training.
    // Once converged, a partial match is often the driver talking over
    // the speaker. Keep cancelling but do not learn the driver's voice.
    float direct = correlation(rm, rr, mm);
    int learn = direct > (trained ? 0.65f : 0.15f) || (pm > 0 && coherent > (trained ? 0.86f : 0.5f));
    if (learn) {
        if (trained && coherent > 0.95f && pp > FRAME * 32 * 32 &&
            pm > 0.4f * pp && pm <= 2.1f * pp && (pm < 0.85f * pp || pm > 1.15f * pp)) {
            float gain = pm / pp;
            for (int k = 0; k < TAPS; ++k) s->weights[k] *= gain;
        }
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
    if (pm <= 0 || pp < FRAME * 4 * 4) return 0;
    // A weak match in one packet can be chance. Allow it only after
    // three consecutive matches against an established path.
    if (coherent < 0.10f && !(trained && s->matches == 7u)) return 0;
    if (trained && coherent < 0.50f && (s->matches & 3u) != 3u) return 0;
    if (trained && !learn) ++s->frozen;
    float limit = trained && coherent > 0.90f ? 2.0f : 1.0f;
    float scale = pm > limit * pp ? limit : pm / pp;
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

JNIEXPORT void JNICALL JNI_ECHO(stats)(JNIEnv *env, jclass type, jobject buffer, jintArray stats) {
    (void)type;
    CallEcho *s = state(env, buffer);
    if (!s || !stats || (*env)->GetArrayLength(env, stats) != 3) return;
    const jint values[] = { s->searches, s->reused, s->frozen };
    (*env)->SetIntArrayRegion(env, stats, 0, 3, values);
    s->searches = s->reused = s->frozen = 0;
}
#endif
