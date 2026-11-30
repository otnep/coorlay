# Coolray H30 custom build: 1.0.4-coolray.1

This custom build integrates upstream main at a931f35 (including the official
1.0.4 release) and the previous custom bt-session2 changes. It is not an
official upstream release. Removing test labels does not certify the
remaining call paths as stable. Target hardware: stock Geely Coolray 2021,
Neusoft H30, Android 4.3/API 18, 1920 × 720.

## Changes

- Choose standard CarPlay or factory Bluetooth calls before a new connection;
  automatic retries retain the choice, explicit disconnect clears it.
- Preserve factory Bluetooth in Bluetooth-call mode, mute CarPlay playback
  and stop its microphone during native calls, and attempt to restore music
  to CarPlay after connection/calls. No automatic Play/Pause in this path.
- Ignore late audio-focus loss during native calls rather than parking music.
- Fullscreen 1920 × 720, 30/60 FPS selection, home-screen disconnect button.
- Separate system AEC from Android communication mode; optional software
  SpeexDSP AEC for 16 kHz calls and microphone attenuation controls.
- Duplicate non-telephony mono PCM to stereo; retain telephony voice leveling.
- Separate call diagnostic journal and export.
- Version code 19; remove debug/test suffixes and visible test labels.
  Release R8 configuration removes logcat output, and detailed logging is
  off by default on fresh installations. Existing preferences are retained.
  Internal preference keys retain their names for upgrade compatibility.

## Known problems and limits

1. **CarPlay call echo remains unresolved on the reported H30.** The far end
   hears their own voice. System AEC can report enabled without eliminating
   the echo. Android communication mode and software AEC did not resolve the
   reported hardware problem. Microphone attenuation can suppress the local
   speaker, including when the other person is silent. Siri recognition works;
   this is not evidence that the call path is correct.
2. **Factory Bluetooth calls are the reported working workaround.** An iPhone
   route selection may still be necessary. The app does not force iPhone HFP
   routing or independently disable OEM A2DP/AVRCP.
3. **Music recovery needs hardware validation.** Earlier Bluetooth-mode builds
   required manually moving music to Bluetooth. The current restore attempt
   may conflict with the OEM media player. A shared three-per-minute takeover
   limiter can also suppress legitimate post-call recovery; several events can
   schedule separate 700 ms recovery callbacks and exhaust that budget.
   Coalescing callbacks and separating legitimate recovery from takeover
   throttling have been identified but are not implemented in this build.
4. **OEM call screen and green call strip remain visible.** Fullscreen does not
   hide the factory phone UI. Disabling that UI/service could break native calls
   and is not part of this change.
5. **Audio coloration/notifications:** the user reported unusual notification
   sound and slightly muffled/bass-heavy music immediately after connecting,
   before any call. Root cause and a fix are not confirmed.
6. **Yandex Navigator:** the map area can remain blank after leaving place
   search, while controls and the dashboard widget remain visible. Root cause
   is unconfirmed; this change does not claim to fix it.
7. **Bluetooth/Wi-Fi coexistence:** earlier configurations caused interruptions
   and repeated pauses with the factory player. No general coexistence fix is
   claimed. H30 has no separate user-facing phone/music profile switches.
8. **Diagnostics:** the dedicated call journal does not yet include every
   Bluetooth/focus/OEM source event; useful events can be lost from the rotating
   general journal. Enable detailed logging before reproducing a fault.
9. **Hardware coverage:** fullscreen and 60 FPS were reported working on the
   target car, not independently measured in this build. Other firmware and
   head units are unverified. Fullscreen uses a firmware-sensitive overlay.
10. **Package size:** x86/x86_64 are retained alongside ARMv7 for emulator
    compatibility; an ARM-only distribution could be smaller.

## Installation and reproducibility

The delivered custom APK uses the existing custom signing certificate and
versionCode 19, allowing an in-place upgrade from custom versionCode 18.
It cannot update an official APK signed with the author's different key.
Signing keys and runtime authentication assets are intentionally excluded
from the public source/patch. Supply your own build inputs as required by
the existing Gradle configuration. Do not publish private signing material.

## Validation scope

The merged source passed 502 unit tests (420 legacy-core and 82 coolray43),
with no failures, errors or skips. See the delivered VALIDATION.txt for
packaging and signature verification. Hardware calls and end-to-end OEM source
transitions require vehicle tests; unit tests cannot establish echo removal.
