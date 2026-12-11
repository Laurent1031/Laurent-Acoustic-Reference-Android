// mpm_detector.cpp — MPM/NSDF 音高檢測 C++ 共享核心（實作）
//
// 自 iOS 版 AcousticReference/Audio/PitchDetector.swift 逐段移植。
// 對照關係（Swift → 本文件）：
//   detect()            → PitchDetector::detect()
//   autocorrelation()   → PitchDetector::autocorrelation()（FFT 自相關，
//                         float32，r(0) 尺度自校準，同 Swift）
//   directAutocorrelation() → PitchDetector::directAutocorrelation()
// vDSP 函數以等價純 C++ 運算替代（meanv／vsadd／maxmgv／rmsqv／svesq
// 為 float32 累加；fft_zop 為自寫 radix-2 FFT，雙向皆不縮放——
// 與 vDSP 慣例相同，且 autocorrelation 的尺度自校準使最終 acf
// 不依賴 FFT 縮放慣例，與 Swift 設計意圖一致）。
//
// 移植中發現的 Swift 版可疑點只記錄於驗證文件，不在此擅改。

#include "mpm_detector.h"

#include "pitch_core.h"

#include <algorithm>
#include <cmath>
#include <utility>

namespace acoustic {

namespace {

constexpr double kPi = 3.14159265358979323846;

/// Radix-2 迭代 FFT（split real/imag，float32），對應 vDSP_fft_zop：
/// out-of-place、雙向皆不做 1/m 縮放。
/// inverse=false 為正向（指數 −2πi），true 為逆向（指數 +2πi）。
void fftZop(const float* inReal, const float* inImag,
            float* outReal, float* outImag, int log2n, bool inverse) {
    const int m = 1 << log2n;
    // 位元反轉置換拷貝。
    for (int i = 0; i < m; ++i) {
        int j = 0;
        for (int b = 0; b < log2n; ++b) {
            j |= ((i >> b) & 1) << (log2n - 1 - b);
        }
        outReal[j] = inReal[i];
        outImag[j] = inImag[i];
    }
    const double sign = inverse ? 1.0 : -1.0;
    for (int len = 2; len <= m; len <<= 1) {
        const int half = len >> 1;
        for (int base = 0; base < m; base += len) {
            for (int k = 0; k < half; ++k) {
                const double ang = sign * 2.0 * kPi * k / len;
                const float wr = static_cast<float>(std::cos(ang));
                const float wi = static_cast<float>(std::sin(ang));
                const int a = base + k;
                const int b = a + half;
                const float xr = outReal[b] * wr - outImag[b] * wi;
                const float xi = outReal[b] * wi + outImag[b] * wr;
                outReal[b] = outReal[a] - xr;
                outImag[b] = outImag[a] - xi;
                outReal[a] += xr;
                outImag[a] += xi;
            }
        }
    }
}

} // namespace

PitchDetection PitchDetector::detect(const float* samples, std::size_t count,
                                     double sampleRate, double minFreq,
                                     double maxFreq, double rmsGate) {
    const int n = static_cast<int>(count);
    if (n < 4) {
        return PitchDetection{std::nullopt, 0.0, 0.0, 0.0, true};
    }

    // 去 DC（Swift：vDSP_meanv + vDSP_vsadd，float32）。
    if (static_cast<int>(bufCentered_.size()) != n) {
        bufCentered_.assign(static_cast<std::size_t>(n), 0.0f);
    }
    float sum = 0.0f;
    for (int i = 0; i < n; ++i) sum += samples[i];
    const float mean = sum / static_cast<float>(n);
    for (int i = 0; i < n; ++i) bufCentered_[i] = samples[i] - mean;
    const float* centered = bufCentered_.data();

    // 峰值（削波警示診斷）：置中訊號最大絕對值，門檻判定前先算，
    // 任何回絕路徑都帶得出（對應 Swift vDSP_maxmgv 段）。
    float peakValue = 0.0f;
    for (int i = 0; i < n; ++i) {
        peakValue = std::max(peakValue, std::fabs(centered[i]));
    }
    const double peak = static_cast<double>(peakValue);

    // 置中 RMS 與噪聲門（Swift：vDSP_rmsqv，float32）。
    float sumSq = 0.0f;
    for (int i = 0; i < n; ++i) sumSq += centered[i] * centered[i];
    const float rmsF = std::sqrt(sumSq / static_cast<float>(n));
    const double rms = static_cast<double>(rmsF);
    if (!(rms >= rmsGate)) {
        return PitchDetection{std::nullopt, 0.0, rms, peak, true};
    }

    const int minTau = std::max(2, static_cast<int>(std::floor(sampleRate / maxFreq)));
    const int maxTau = std::min(n / 2, static_cast<int>(std::ceil(sampleRate / minFreq)));
    if (!(maxTau > minTau)) {
        return PitchDetection{std::nullopt, 0.0, rms, peak, false};
    }

    // NSDF：acf 走 FFT 自相關；divisor 走遞歸（double 累加）。
    autocorrelation(centered, n, maxTau);
    const double* acf = bufAcf_.data();
    if (static_cast<int>(bufNsdf_.size()) != maxTau + 1) {
        bufNsdf_.assign(static_cast<std::size_t>(maxTau) + 1, 0.0);
    }
    double divisor = 2.0 * acf[0]; // m(0) = Σx² + Σx²（minTau ≥ 2，τ<minTau 不需填）
    for (int tau = 1; tau <= maxTau; ++tau) {
        // m(τ) = m(τ−1) − x[τ−1]² − x[N−τ]²
        const double a = static_cast<double>(centered[tau - 1]);
        const double b = static_cast<double>(centered[n - tau]);
        divisor -= a * a + b * b;
        if (tau >= minTau) {
            bufNsdf_[tau] = divisor > 0 ? (2.0 * acf[tau]) / divisor : 0.0;
        }
    }
    const double* nsdf = bufNsdf_.data();

    // 選峰（Swift 迴圈結構原樣移植）。
    std::vector<std::pair<int, double>> peaks;
    double globalMax = 0.0;
    int tau = minTau;
    while (tau <= maxTau && nsdf[tau] > 0) ++tau;
    while (tau <= maxTau && nsdf[tau] <= 0) ++tau;

    int curMaxTau = -1;
    double curMaxVal = -1.0;
    while (tau <= maxTau) {
        if (nsdf[tau] > 0) {
            if (nsdf[tau] > curMaxVal) {
                curMaxVal = nsdf[tau];
                curMaxTau = tau;
            }
        } else if (curMaxTau != -1) {
            peaks.emplace_back(curMaxTau, curMaxVal);
            if (curMaxVal > globalMax) globalMax = curMaxVal;
            curMaxTau = -1;
            curMaxVal = -1.0;
        }
        ++tau;
    }
    if (curMaxTau != -1) {
        peaks.emplace_back(curMaxTau, curMaxVal);
        if (curMaxVal > globalMax) globalMax = curMaxVal;
    }

    if (peaks.empty() || globalMax < kClarityThreshold) {
        return PitchDetection{std::nullopt, globalMax, rms, peak, false};
    }

    const double threshold = kPeakThresholdRatio * globalMax;
    std::pair<int, double> chosen = peaks.front();
    for (const auto& p : peaks) {
        if (p.second >= threshold) {
            chosen = p;
            break;
        }
    }

    // 峰值 refinement：餘弦擬合（Swift 返修批19 起，出貨版現行），
    // 拋物線為其回退。落點條件逐項對 Swift：
    // 拋物線需 |denom| > 1e-6 才偏離整數 τ；餘弦需 |denom| ≥ 1e-9
    // 且 |δ| ≤ 1 才採用。
    const int t = chosen.first;
    double refinedTau = static_cast<double>(t);
    if (t > minTau && t < maxTau) {
        const double y1 = nsdf[t - 1];
        const double y2 = nsdf[t];
        const double y3 = nsdf[t + 1];
        const double denom = y1 - 2.0 * y2 + y3;
        double parabolic = static_cast<double>(t);
        if (std::fabs(denom) > 1e-6) {
            parabolic = static_cast<double>(t) + (0.5 * (y1 - y3)) / denom;
        }
        refinedTau = parabolic;
        if (std::fabs(denom) >= 1e-9) {
            const double w = 2.0 * kPi / static_cast<double>(t);
            const double d = std::atan((y1 - y3) / denom * std::tan(w / 2.0)) / w;
            if (std::fabs(d) <= 1.0) {
                refinedTau = static_cast<double>(t) + d;
            }
        }
    }

    return PitchDetection{sampleRate / refinedTau, globalMax, rms, peak, false};
}

void PitchDetector::autocorrelation(const float* x, int n, int maxTau) {
    int m = 1;
    int log2n = 0;
    while (m < 2 * n) {
        m <<= 1;
        ++log2n;
    }

    // 工作緩衝：尺寸（m）不符才重建；每幀僅需清零輸入端假定為零的
    // 緩衝（inReal／inImag／resultImag），其餘由 FFT 呼叫全量覆寫
    // （對應 Swift 返修批7・F3）。
    if (fftWorkSize_ != m) {
        fftInReal_.assign(static_cast<std::size_t>(m), 0.0f);
        fftInImag_.assign(static_cast<std::size_t>(m), 0.0f);
        fftOutReal_.assign(static_cast<std::size_t>(m), 0.0f);
        fftOutImag_.assign(static_cast<std::size_t>(m), 0.0f);
        fftPower_.assign(static_cast<std::size_t>(m), 0.0f);
        fftResultReal_.assign(static_cast<std::size_t>(m), 0.0f);
        fftResultImag_.assign(static_cast<std::size_t>(m), 0.0f);
        fftWorkSize_ = m;
    }
    std::fill(fftInReal_.begin(), fftInReal_.end(), 0.0f);
    std::fill(fftInImag_.begin(), fftInImag_.end(), 0.0f);
    std::fill(fftResultImag_.begin(), fftResultImag_.end(), 0.0f);
    std::copy(x, x + n, fftInReal_.begin());

    // 正向 FFT（對應 vDSP_fft_zop FORWARD）。
    fftZop(fftInReal_.data(), fftInImag_.data(),
           fftOutReal_.data(), fftOutImag_.data(), log2n, /*inverse=*/false);
    // 功率譜（對應 vDSP_zvmags，float32）。
    for (int i = 0; i < m; ++i) {
        fftPower_[i] = fftOutReal_[i] * fftOutReal_[i]
                     + fftOutImag_[i] * fftOutImag_[i];
    }
    // 功率譜作實數序列（虛部 0）做逆 FFT，實部即自相關
    // （對應 Swift 第二次 fft_zop INVERSE；虛部輸出棄置不用）。
    fftZop(fftPower_.data(), fftResultImag_.data(),
           fftResultReal_.data(), fftOutImag_.data(), log2n, /*inverse=*/true);

    // 尺度自校準：r(0) 必須等於 Σx²（float32 累加，對應 vDSP_svesq）。
    float sumSquares = 0.0f;
    for (int i = 0; i < n; ++i) sumSquares += x[i] * x[i];
    double factor;
    const auto cached = scaleCalibration_.find(m);
    if (cached != scaleCalibration_.end()) {
        factor = cached->second;
    } else if (fftResultReal_[0] != 0.0f) {
        factor = static_cast<double>(sumSquares)
               / static_cast<double>(fftResultReal_[0]);
        scaleCalibration_[m] = factor;
    } else {
        factor = 1.0;
    }

    if (static_cast<int>(bufAcf_.size()) != maxTau + 1) {
        bufAcf_.assign(static_cast<std::size_t>(maxTau) + 1, 0.0);
    }
    for (int t = 0; t <= maxTau; ++t) {
        bufAcf_[t] = static_cast<double>(fftResultReal_[t]) * factor;
    }
}

// ---------------------------------------------------------------------------
// pitch_core.h 接口實作（規格書 §4.2 定版介面）：配置下發 + 逐窗檢測，
// 轉發至上方 PitchDetector（數值路徑不經任何再加工）。

namespace {

class PitchCoreImpl final : public IPitchCore {
public:
    void configure(const PitchCoreConfig& config) override {
        config_ = config;
    }

    PitchDetectionResult detect(const float* samples, std::size_t count) override {
        const PitchDetection d = detector_.detect(
            samples, count, config_.sampleRateHz, config_.minFrequencyHz,
            config_.maxFrequencyHz, config_.rmsGate);
        PitchDetectionResult r;
        r.hasFrequency = d.frequency.has_value();
        r.frequencyHz = d.frequency.value_or(0.0);
        r.clarity = d.clarity;
        r.rms = d.rms;
        r.peak = d.peak;
        r.rejectedByGate = d.rejectedByGate;
        return r;
    }

    /// heterodyne 解調：自 iOS StrobePhaseTracker.demodulate 逐段
    /// 移植（原生層補強批）。去 DC（float32，與 vDSP meanv／vsadd
    /// 同型別）→ Hann 窗複數相關（旋轉相量 Double 遞推、每 1024
    /// 步歸一化、迴圈零分配）→ 窗中心相位校正（加回
    /// 2πf·(N−1)/(2·sr)，與解調同用本幀 f）→ 相干性
    /// |Z|/Σw|x| × 4/π（純音 = 1）。
    WindowPhaseResult demodulateWindow(const float* samples, std::size_t count,
                                       double frequencyHz) override {
        WindowPhaseResult out;
        const double sampleRate = config_.sampleRateHz;
        const int n = static_cast<int>(count);
        if (samples == nullptr || n < 4 || frequencyHz <= 0.0 ||
            sampleRate <= 0.0) {
            return out;
        }
        if (static_cast<int>(demodCentered_.size()) < n) {
            demodCentered_.assign(static_cast<std::size_t>(n), 0.0f);
        }
        // 去 DC：mean 以 float32 累加（vDSP_meanv 的等價運算，與
        // detect() 的置中同慣例，見檔頭）。
        float meanAcc = 0.0f;
        for (int i = 0; i < n; ++i) meanAcc += samples[i];
        const float mean = meanAcc / static_cast<float>(n);
        for (int i = 0; i < n; ++i) demodCentered_[i] = samples[i] - mean;

        const std::vector<float>& hann = hannWindow(n);

        const double step = -2.0 * kPi * frequencyHz / sampleRate;
        const double sRe = std::cos(step);
        const double sIm = std::sin(step);
        double pRe = 1.0;
        double pIm = 0.0;
        double zRe = 0.0;
        double zIm = 0.0;
        double sumAbs = 0.0;
        for (int i = 0; i < n; ++i) {
            const double w = static_cast<double>(hann[i]);
            const double x = static_cast<double>(demodCentered_[i]);
            zRe += w * x * pRe;
            zIm += w * x * pIm;
            sumAbs += w * std::abs(x);
            const double nRe = pRe * sRe - pIm * sIm;
            const double nIm = pRe * sIm + pIm * sRe;
            pRe = nRe;
            pIm = nIm;
            if ((i & 1023) == 1023) {
                const double inv =
                    1.0 / std::max(1e-12, std::sqrt(pRe * pRe + pIm * pIm));
                pRe *= inv;
                pIm *= inv;
            }
        }

        out.phaseRad = wrapPi(std::atan2(zIm, zRe) +
                              2.0 * kPi * frequencyHz *
                                  static_cast<double>(n - 1) /
                                  (2.0 * sampleRate));
        const double magnitude = std::sqrt(zRe * zRe + zIm * zIm);
        out.coherence =
            sumAbs > 0.0 ? std::min(1.0, (magnitude / sumAbs) * (4.0 / kPi))
                         : 0.0;
        out.valid = true;
        return out;
    }

private:
    /// 對稱 Hann 係數（w[n] = w[N−1−n]），按窗長快取（Swift
    /// hannWindow 同式；窗長只有 4096／8192／16384 三種）。
    const std::vector<float>& hannWindow(int n) {
        auto it = hannCache_.find(n);
        if (it != hannCache_.end()) return it->second;
        std::vector<float> w(static_cast<std::size_t>(n), 0.0f);
        if (n > 1) {
            for (int i = 0; i < n; ++i) {
                w[i] = static_cast<float>(
                    0.5 * (1.0 - std::cos(2.0 * kPi * static_cast<double>(i) /
                                          static_cast<double>(n - 1))));
            }
        }
        return hannCache_.emplace(n, std::move(w)).first->second;
    }

    static double wrapPi(double x) {
        double r = std::fmod(x, 2.0 * kPi);
        if (r > kPi) r -= 2.0 * kPi;
        if (r < -kPi) r += 2.0 * kPi;
        return r;
    }

    PitchCoreConfig config_;
    PitchDetector detector_;
    // 解調工作緩衝（置中副本與 Hann 快取；單串行使用，同 detector_）。
    std::vector<float> demodCentered_;
    std::unordered_map<int, std::vector<float>> hannCache_;
};

} // namespace

std::unique_ptr<IPitchCore> createPitchCore() {
    return std::make_unique<PitchCoreImpl>();
}

void PitchDetector::directAutocorrelation(const float* x, int n, int maxTau) {
    if (static_cast<int>(bufAcf_.size()) != maxTau + 1) {
        bufAcf_.assign(static_cast<std::size_t>(maxTau) + 1, 0.0);
    }
    for (int t = 0; t <= maxTau; ++t) {
        double acc = 0.0;
        const int limit = n - t;
        for (int i = 0; i < limit; ++i) {
            acc += static_cast<double>(x[i]) * static_cast<double>(x[i + t]);
        }
        bufAcf_[t] = acc;
    }
}

} // namespace acoustic
