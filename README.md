# LAURENT · Acoustic Reference for Android

Native Kotlin and Jetpack Compose tuner and metronome for Android 10+.
The C++ MPM detector runs on Oboe input. Input sample positions and rate
travel through JNI together so the strobe can account for merged UI frames.
The default reference is A4 = 442 Hz with ±3 cents tolerance.

## Build and verify

Use JDK 17, Gradle 8.13, Android SDK 36, NDK 27.2.12479018 and CMake 3.22.1.

```sh
bash tools/check-audio.sh
gradle testDebugUnitTest assembleDebug
bash tools/check-apk.sh app/build/outputs/apk/debug/app-debug.apk
```

The host tests use the production C++ detector and demodulation path.
JVM tests exercise the Kotlin phase tracker and the metronome scheduler
against a controllable audio clock. Pure tones at 44.1, 48 and 96 kHz must
stay within 0.02 cents, the harmonic fixtures within 0.1 cents and the
20 dB noise fixtures within 1 cent. These limits apply to synthetic inputs.

The APK check uses the SDK build tools, unzip and GNU readelf to validate the
signature, ZIP alignment and all 64-bit libraries for 16 KB page sizes.

The debug APK is in `app/build/outputs/apk/debug/`. Actions archives a build
artifact for each successful main push. Keep release assets versioned and
publish separately after checking the build. The existing debug signing key
is public and suitable only for development. Use a private release key for
production distribution.

## Device acceptance

- Check denied permission, manual restart, repeated microphone toggles,
  audio focus and switching between 44.1 and 48 kHz input routes.
- Compare strobe direction, cents and written/concert pitch with an
  independent tone source. Check silence and weak attacks on real instruments.
- Exercise drag sensitivity on different densities, BPM input, subdivisions,
  stop/start, and long sessions at 20, 120 and 240 BPM.
- Inspect large fonts, TalkBack, multi-window, tablet and tabletop layouts
  with the light, dark, pit and custom themes.
