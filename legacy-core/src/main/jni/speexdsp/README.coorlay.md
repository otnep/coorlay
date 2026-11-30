SpeexDSP 1.2.1 (BSD license, see COPYING)
Source: https://downloads.xiph.org/releases/speex/speexdsp-1.2.1.tar.gz
Vendored: public include headers, internal headers and mdf/fftwrap/kiss_fft/kiss_fftr.
Fixed-point generic C build; Android API 18, no optional SIMD or resampling/preprocessor.
Frame 320 samples at 16 kHz, filter tail 4096 samples (256 ms).
No DUMP_ECHO_CANCEL_DATA: no speech recording.
Reference PCM is after VoiceLeveler, indexed by AudioTrack playback head.
Reference uses the playback clock without an assumed backward offset; the adaptive filter covers capture/HAL delay.
This is a test configuration; actual hardware delay and nonlinear OEM processing are not yet measured.
8c777343e4a6399569c72abc38a95b24db56882c83dbdb6c6424a5f4aeb54d3d  /tmp/speexdsp.tar.gz
