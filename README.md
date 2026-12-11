# LAURENT · Acoustic Reference — Android (Native)

Native Android rewrite of **LAURENT · Acoustic Reference** (tuner + metronome),
functionally equivalent to the iOS native version, but designed and built
entirely in the Android native design language (Material 3 / Material You).
The web version (`Laurent1031/Laurent-Studio`) and the iOS version
(`Laurent1031/Laurent-Acoustic-Reference-iOS`) are untouched by this project;
all three coexist.

- **Spec**: see [docs/2026-12-10_安卓原生版-立項規格書_草稿.md](docs/2026-12-10_安卓原生版-立項規格書_草稿.md)
  — the single source of truth for scope, values, platform mapping, downgrade
  rules and acceptance criteria.
- **Platform**: Android phones, foldables and tablets; Kotlin + Jetpack Compose
  (Material 3); pitch detection in a shared C++ core (MPM) via JNI/Oboe.
- **Application ID**: `com.laurent.acousticreference` (same as iOS bundle ID).
- **Distribution**: direct APK install (no app store dependency); GitHub
  Actions builds an APK artifact on every push, mirroring the iOS CI flow.

## Status

Project kickoff only: spec + skeleton. No feature code yet. The Gradle files
in this repo are **drafts** — the build environment (Android SDK location,
JDK, signing) has not been confirmed on any machine yet, so nothing here is
claimed to compile. Finalize the Gradle setup once the SDK environment is
confirmed (see spec §9).

## TODO before first build

1. **Laurent**: create the empty public GitHub repository
   `Laurent1031/Laurent-Acoustic-Reference-Android` (Muse's GitHub App cannot
   create repositories).
2. Confirm the Android build environment (Android Studio / SDK on Laurent's
   PC, or CI-only builds) and finalize the draft Gradle files.
3. Extract the MPM detector from the iOS `PitchDetector.swift` into `app/src/main/cpp/`
   as the shared C++ core, with a numeric parity test against the iOS baseline
   (440 Hz error 0.004¢ class) before any UI work starts.
