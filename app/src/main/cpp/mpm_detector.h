// mpm_detector.h — MPM/NSDF 音高檢測 C++ 共享核心（標頭）
//
// 自 iOS 版 AcousticReference/Audio/PitchDetector.swift 忠實移植（C++20）。
// 算法步驟、常數、門控順序與 Swift 出貨版一一對應；數值型別亦對齊：
// 輸入／置中／FFT 自相關為 float32，divisor／NSDF／選峰／refinement
// 為 double。介面約定見立項規格書 §4.2：輸入 PCM 幀 → 輸出檢測結果，
// 平台層不得改核心算法參數。
//
// 本類僅供單一串行佇列使用（對應 Swift 版類註解），非線程安全。

#pragma once

#include <cstddef>
#include <optional>
#include <unordered_map>
#include <vector>

namespace acoustic {

/// 一次檢測的結果。frequency == std::nullopt 表示回絕（低於噪聲門或
/// 清晰度不足），對應 Swift PitchDetection.frequency == nil；
/// clarity／rms／peak 為診斷量，不影響檢測行為（同 Swift）。
struct PitchDetection {
    std::optional<double> frequency;
    /// NSDF 全局最大峰值（Swift clarity），回絕門檻 0.58。
    double clarity = 0.0;
    /// 置中訊號 RMS。
    double rms = 0.0;
    /// 置中訊號峰值絕對值（0–1，線性；削波警示診斷量，不參與判定）。
    double peak = 0.0;
    /// 是否因 RMS 低於噪聲門回絕（與清晰度不足區分，供診斷）。
    bool rejectedByGate = false;
};

/// MPM/NSDF 音高檢測器，與 Swift PitchDetector 行為等價。
class PitchDetector {
public:
    /// MPM 清晰度門檻（Swift clarityThreshold）。
    static constexpr double kClarityThreshold = 0.58;
    /// 峰值挑選門檻比例（Swift peakThresholdRatio）。
    static constexpr double kPeakThresholdRatio = 0.88;

    /// - Parameters:
    ///   - samples: 一個分析窗的原始（未置中）樣本，count 個 float。
    ///   - sampleRate: 取樣率（Hz）。
    ///   - minFreq / maxFreq: 檢測範圍（Hz）。
    ///   - rmsGate: 噪聲門（置中訊號 RMS 門檻）。
    PitchDetection detect(const float* samples, std::size_t count,
                          double sampleRate, double minFreq, double maxFreq,
                          double rmsGate);

private:
    /// 回填 bufAcf_[0..maxTau]：r(τ) = Σ_{i<N−τ} x[i]·x[i+τ]（double）。
    /// 走 FFT 自相關（float32，尺度以 r(0) 對 Σx² 自校準，
    /// 對應 Swift autocorrelation）。
    void autocorrelation(const float* x, int n, int maxTau);
    /// FFT 建立失敗時的兜底：逐 τ 內積（對應 Swift
    /// directAutocorrelation，母本原算法）。
    void directAutocorrelation(const float* x, int n, int maxTau);

    // 工作緩衝復用（對應 Swift 返修批7・F3 的成員緩衝策略）：
    // 尺寸不符才重建；本類單串行使用，無競態。
    std::vector<float> bufCentered_;
    std::vector<double> bufNsdf_;
    std::vector<double> bufAcf_;
    int fftWorkSize_ = 0;
    std::vector<float> fftInReal_;
    std::vector<float> fftInImag_;
    std::vector<float> fftOutReal_;
    std::vector<float> fftOutImag_;
    std::vector<float> fftPower_;
    std::vector<float> fftResultReal_;
    std::vector<float> fftResultImag_;
    /// FFT 尺度校準因子緩存（key: FFT 尺寸 m；對應 Swift
    /// scaleCalibration，首幀算出後同尺寸復用）。
    std::unordered_map<int, double> scaleCalibration_;
};

} // namespace acoustic
