# 草稿 — 待 Android SDK/NDK 環境確認後定稿（本機無 Android SDK，未驗證可編譯）。
# 共享檢測核心：自 iOS 版 PitchDetector（MPM）抽出的 C++20 實作，
# 安卓經 JNI 由 Oboe 音頻回調餵數據；iOS 將來共用同一核心對齊精度基線。
# Oboe 選型與版本（1.11.2 鎖版）依規格書 §4.6 定稿，以 prefab 引入。
cmake_minimum_required(VERSION 3.22.1)
project("acoustic_core")

find_package(oboe REQUIRED CONFIG)

add_library(acoustic_core SHARED
    mpm_detector.cpp        # 檢測核心實作（核心移植線，接口見 pitch_core.h）
    oboe_engine.cpp         # Oboe/AAudio 雙流引擎（規格書 §4.3）
    audio_engine_factory.cpp
    jni_bridge.cpp          # Kotlin ↔ C++ 橋
)

target_link_libraries(acoustic_core
    oboe::oboe
    log
    android
)
