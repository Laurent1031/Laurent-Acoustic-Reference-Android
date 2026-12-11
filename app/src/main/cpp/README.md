# cpp/ — C++ 共享檢測核心

自 iOS 版 `PitchDetector.swift` 抽出的 MPM 音高檢測 C++20 核心。
介面約定見立項規格書 §4.2。

## 現況（2026-12-10）

- `mpm_detector.h` / `mpm_detector.cpp` — **已落地**：MPM/NSDF 檢測器
  忠實移植（float32 置中＋FFT 自相關＋尺度自校準、double divisor/NSDF/
  選峰、餘弦 refinement 含拋物線回退），與 Swift 出貨版逐步對應；
  並實作 `pitch_core.h` 定版介面（`createPitchCore()` 工廠 +
  `IPitchCore` 轉發層），供音頻層銜接。
- `test/mpm_bench.cpp` — 主機端驗證台（不進 Android 库）：測試條件
  對照 iOS 離線台 `tools/sim_detector.py`，已驗證達 iOS 基線
  （440 Hz max 0.004¢、442 Hz max 0.001¢、諧波 55–1046.5 Hz
  max 0.080¢）。驗證記錄見
  `docs/2026-12-10_C++核心移植驗證_草稿.md`。
- 待後續塊：JNI 橋接（jni_bridge.cpp）、Oboe 音頻引擎
  （oboe_engine.cpp）、FFT twiddle 計劃緩存（性能項，見驗證文件）。
