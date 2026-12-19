"""Offline DSP tests. Run python test_call_echo.py path/to/echo.so (NumPy).
Build the host library with cc -O2 -shared -fPIC src/main/jni/call_echo.c -o echo.so.
"""
import ctypes as ct
import sys
import unittest
from pathlib import Path

import numpy as np


RATE = 16000
FRAME = 320
PCM = np.ctypeslib.ndpointer(np.int16, ndim=1, flags="C_CONTIGUOUS")


def signal(seed, seconds=6):
    # Band-limited speech-like bursts separated by softer syllables.
    rng = np.random.default_rng(seed)
    n = seconds * RATE
    envelope = np.interp(np.arange(n), np.arange(0, n, 1280), rng.uniform(.12, 1, n // 1280))
    voice = np.convolve(rng.normal(size=n), [1, 2, 3, 3, 2, 1, -.4, -1, -2, -1], "same")
    return (voice * envelope * 900).clip(-25000, 25000).astype(np.int16)


def echo(source, delay):
    def delayed(offset):
        return np.pad(source, (offset, 0))[:len(source)]
    return (.23*delayed(delay) - .08*delayed(delay+9) + .11*delayed(delay+42)
            + .06*delayed(delay+87)).astype(np.int16)


def energy(x):
    return np.mean(np.square(x.astype(float)))


def reduction(before, after):
    return 10 * np.log10((energy(before) + 1) / (energy(after) + 1))


def run(play, mic, pause=None, gap=None):
    state = ct.create_string_buffer(lib.call_echo_size())
    out = mic.copy()
    offsets = []
    pos = 0
    for i in range(0, len(mic), FRAME):
        # Android can accept multiple PCM writes between consecutive mic reads.
        if i % (3*FRAME) == 0 and (pause is None or i < pause):
            end = min(i+3*FRAME, len(play))
            if gap and gap[0] <= i < gap[1]:
                pos = end
            elif end > pos:
                lib.call_echo_render(state, play[pos:end], end-pos)
                pos = end
        offsets.append(lib.call_echo_capture(state, out[i:i+FRAME]))
    return out, offsets


class EchoTest(unittest.TestCase):
    def test_echo_only_with_varied_delay_polarity_and_nonuniform_writes(self):
        play = signal(13)
        for delay in (1509, 3120, 4787, 6402):
            mic = echo(play, delay)
            if delay % 2:
                mic *= -1
            out, offsets = run(play, mic)
            db = reduction(mic[RATE:], out[RATE:])
            print(f"delay {delay/RATE*1000:.1f} ms, echo reduction {db:.1f} dB")
            self.assertGreater(db, 10)
            self.assertTrue(any(x > 0 for x in offsets))

    def test_double_talk_preserves_independent_voice(self):
        play = signal(21)
        voice = (signal(22) * .32).astype(np.int16)
        voice[:2*RATE] = 0
        leak = echo(play, 4305)
        out, _ = run(play, voice + leak)
        active = slice(2*RATE, None)
        gain = np.mean(out[active].astype(float)*voice[active]) / energy(voice[active])
        db = reduction(leak[active], out[active]-voice[active])
        print(f"double talk, local voice gain {gain:.3f}, echo reduction {db:.1f} dB")
        self.assertTrue(.95 <= gain <= 1.05)
        self.assertGreater(db, 8)

    def test_first_syllable_after_pause_and_delay_change(self):
        play = signal(13)
        play[2*RATE:3*RATE] = 0
        noise = np.random.default_rng(77).normal(0, 60, len(play)).astype(np.int16)
        for delta in (-960, -4, 4, 960):
            with self.subTest(delta=delta):
                delay = 3164 + delta
                leak = echo(play, 3164)
                leak[3*RATE:] = echo(play, delay)[3*RATE:]
                out, _ = run(play, leak + noise)
                start = 3*RATE + delay
                onset = slice(start, start + 4*FRAME)
                self.assertGreater(reduction(leak[onset], out[onset]-noise[onset]), 8)

    def test_playout_gap_does_not_splice_two_words_together(self):
        play = signal(31)
        gap = (90*FRAME, 150*FRAME)
        play[gap[0]:gap[1]] = 0
        leak = echo(play, 3120)
        voice = np.zeros_like(play)
        driver = slice(gap[0]+4000, gap[1])
        voice[driver] = signal(42)[driver]
        out, _ = run(play, leak + voice, gap=gap)
        np.testing.assert_array_equal(out[driver], voice[driver])
        onset = slice(gap[1]+3120, gap[1]+3120+4*FRAME)
        self.assertGreater(reduction(leak[onset], out[onset]), 8)

    def test_gain_jump_after_silence_does_not_require_relearning_the_path(self):
        play = signal(40)
        play[2*RATE:3*RATE] = 0
        leak = echo(play, 3164)
        leak[3*RATE:] *= 2
        out, _ = run(play, leak)
        onset = slice(3*RATE+3164, 3*RATE+3164+4*FRAME)
        self.assertGreater(reduction(leak[onset], out[onset]), 18)

    def test_driver_only_after_echo_disappears_even_while_speaker_keeps_playing(self):
        play = signal(7)
        play[2*RATE:3*RATE] = 0
        mic = echo(play, 3164)
        voice = (signal(42) * .32).astype(np.int16)
        start = 3*RATE + 3164
        mic[start:] = voice[start:]
        out, _ = run(play, mic)
        self.assertGreater(reduction(voice[start:], out[start:]-voice[start:]), 32)

    def test_near_speech_and_no_reference_are_unchanged(self):
        voice = signal(13)
        for play in (np.zeros_like(voice), signal(14), np.array([], dtype=np.int16)):
            out, _ = run(play, voice)
            np.testing.assert_array_equal(out, voice)

    def test_no_stale_subtraction_after_playback_ends(self):
        play = signal(31)
        mic = echo(play, 3567)
        mic[3*RATE:] = signal(32)[3*RATE:]
        out, _ = run(play, mic, pause=3*RATE)
        np.testing.assert_array_equal(out[4*RATE:], mic[4*RATE:])

    def test_delay_jump_is_reacquired(self):
        play = signal(7)
        mic = echo(play, 3005)
        mic[3*RATE:] = echo(play, 5341)[3*RATE:]
        out, _ = run(play, mic)
        self.assertGreater(reduction(mic[4*RATE:], out[4*RATE:]), 10)

    def test_noisy_capture_with_clock_drift_and_gain(self):
        play = signal(715, 12)
        t = np.arange(len(play))
        delayed = np.interp(t * 1.00005, t, echo(play, 3901))
        noise = np.random.default_rng(413).normal(size=len(play)) * 100
        for gain in (1, 2.5):
            mic = ((delayed + noise) * gain).clip(-32768, 32767).astype(np.int16)
            out, _ = run(play, mic)
            db = reduction(mic[RATE:], out[RATE:])
            print(f"noise, 50 ppm drift, gain {gain}, reduction {db:.1f} dB")
            self.assertGreater(db, 10)


if __name__ == "__main__":
    lib = ct.CDLL(str(Path(sys.argv.pop(1)).resolve()))
    lib.call_echo_render.argtypes = [ct.c_void_p, PCM, ct.c_int]
    lib.call_echo_render.restype = None
    lib.call_echo_capture.argtypes = [ct.c_void_p, PCM]
    unittest.main()
