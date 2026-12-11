// pitch_core.h — C++ 共享檢測核心的接口約定（規格書 §4.2）。
//
// 本文件是「接口定版」：由音頻層施工線定義、核心移植線（mpm_detector.cpp）
// 實作。介面以 iOS 版 PitchDetector 的行為語義為準（AudioEngine.swift /
// PitchDetector.swift 對照）：
//   輸入：一窗 PCM 樣本（float、單聲道、已由平台層湊滿分析窗）
//   輸出：頻率／clarity（confidence）／rms／peak／噪聲門回絕標誌
// 音分（cents）不在核心輸出內：音分是相對目標音的量，判準（最近音／鎖定音
// ＋A4＋移調）在平台平滑層（規格書 §2 #4「共享核心＋Kotlin 平滑層」），
// JNI 橋的即時回調音分由橋接層以當前 A4 對最近音計算（見 jni_bridge.cpp）。
//
// 平台層不得改核心算法參數：clarity 門檻 0.58、峰值比 0.88 等常數屬核心
// 內部（iOS PitchDetector.clarityThreshold / peakThresholdRatio），不進配置。
#pragma once

#include <cstddef>
#include <memory>

namespace acoustic {

/// 檢測配置：由平台層在啟動／音域變更／設定變更時下發。
/// 對應 iOS detector.detect(samples, sampleRate, minFreq, maxFreq, rmsGate)
/// 的參數面（sampleRate 隨流實際採樣率，bounds 由 InstrumentRange
/// .detectionBounds 換算：max(25, minF×0.8) ～ min(4500, maxF×1.2)）。
struct PitchCoreConfig {
    double sampleRateHz = 48000.0;
    double minFrequencyHz = 25.0;
    double maxFrequencyHz = 4500.0;
    /// 噪聲門 RMS 門檻（線性，置中訊號 RMS 低於此值回絕）。對應 iOS
    /// TunerSettings.noiseGate.rmsThreshold。
    double rmsGate = 0.0;
};

/// 一次檢測的結果，與 iOS PitchDetection 逐欄對應。
struct PitchDetectionResult {
    /// false = 回絕（低於噪聲門或清晰度不足），對應 iOS frequency == nil。
    bool hasFrequency = false;
    /// 有效頻率（Hz）；hasFrequency 為 false 時無意義。
    double frequencyHz = 0.0;
    /// NSDF 全局最大峰值（clarity／confidence），回絕門檻 0.58（核心內部）。
    double clarity = 0.0;
    /// 置中訊號 RMS（線性）。
    double rms = 0.0;
    /// 置中訊號峰值絕對值（0–1 線性）；在噪聲門回絕前計算，被回絕的
    /// 過載幀同樣帶峰值（削波警示用，不參與檢測判定）。
    double peak = 0.0;
    /// 是否因 RMS 低於噪聲門回絕（與清晰度不足區分，供診斷）。
    bool rejectedByGate = false;
};

/// 窗相位解調結果（頻閃追蹤的原生側輸入；原生層補強批 2026-12-10
/// 新增的相容擴展，不改既有簽名）。對應 iOS StrobePhaseTracker
/// .demodulate 的輸出：以量測頻率對分析窗做 Hann 窗複數相關
/// （heterodyne），回傳校正後的窗中心相位與相干性。追蹤器的狀態
/// 機（相位差分／解纏繞／守衛／EMA）在 Kotlin 側（audio 包
/// StrobePhaseTracker），本結構只承載逐窗的解調量。
struct WindowPhaseResult {
    /// false = 本窗不可解調（窗太短／頻率或採樣率無效）。
    bool valid = false;
    /// 窗中心相位（弧度，[−π, π]，已加回 Hann 對稱偏移校正）。
    double phaseRad = 0.0;
    /// 相干性 0…1（|Z| 歸一化；純音 = 1），頻閃可信度分量。
    double coherence = 0.0;
};

/// 檢測核心接口。非線程安全：只許在單一分析線程上呼叫（對應 iOS
/// PitchDetector「僅供串行分析佇列使用」的紀律），平台層負責串行化。
class IPitchCore {
public:
    virtual ~IPitchCore() = default;

    /// 下發配置。樣本率／音域／噪聲門變更時呼叫；不重置內部狀態
    /// （核心為無跨幀狀態的逐窗檢測，對應 iOS detect 的逐呼叫語義，
    /// FFT 計劃等緩存可保留）。
    virtual void configure(const PitchCoreConfig& config) = 0;

    /// 對一窗樣本做一次檢測。samples 為 float 單聲道、count 為分析窗
    /// 大小（4096／8192／16384，由音域決定，見 InstrumentRange
    /// .analysisWindowSize 的換算規則）。
    virtual PitchDetectionResult detect(const float* samples, std::size_t count) = 0;

    /// 對同一分析窗做 heterodyne 解調（相容擴展，預設不支援）。
    /// frequencyHz 為本窗的量測頻率（detect 的輸出）；採樣率取
    /// configure 已下發的配置。解調與量測同源：窗中心偏移校正用
    /// 同一個 frequencyHz，量測頻率的幀間抖動在相位差分中抵消
    /// （iOS StrobePhaseTracker 類註解方法 1）。實作見
    /// mpm_detector.cpp 的 PitchCoreImpl。
    virtual WindowPhaseResult demodulateWindow(const float* /*samples*/,
                                               std::size_t /*count*/,
                                               double /*frequencyHz*/) {
        return WindowPhaseResult{};
    }
};

/// 工廠：由核心移植線在 mpm_detector.cpp 實作。
std::unique_ptr<IPitchCore> createPitchCore();

}  // namespace acoustic
