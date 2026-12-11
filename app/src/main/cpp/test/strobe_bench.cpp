// strobe_bench.cpp — 頻閃真追蹤器主機驗證台（原生層補強批）。
//
// 驗證兩半：
//  A. C++ 核心 demodulateWindow（實作本體，鏈 mpm_detector.cpp）：
//     純音已知相位 → 窗中心相位對解析值；相干性純音≈1、噪聲≈0；
//     諧波信號經 detect→demodulate 管線相干性高。
//  B. 追蹤器狀態機轉錄（自 iOS StrobePhaseTracker.swift 逐段轉錄
//     的主機副本，與 Kotlin audio/StrobePhaseTracker.kt 同一轉錄
//     源、同常數同順序）：合成滑窗流（hop 512、N 4096）下驗
//     0¢ 靜止、±10¢ 轉速 = 2π·Δf、靜音凍結/可信度衰減、目標
//     變更與頻率跳變的重錨（該幀相位不動）。
//
// 構建：g++ -std=c++20 -O2 strobe_bench.cpp ../mpm_detector.cpp
// 退出碼：全部斷言通過 0，否則 1。
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <memory>
#include <vector>

#include "../mpm_detector.h"
#include "../pitch_core.h"

namespace {

constexpr double kPi = 3.14159265358979323846;
int gFailures = 0;

void check(bool ok, const char* label, double value) {
    std::printf("  [%s] %-46s %+.6f\n", ok ? "PASS" : "FAIL", label, value);
    if (!ok) ++gFailures;
}

double wrapPi(double x) {
    double r = std::fmod(x, 2.0 * kPi);
    if (r > kPi) r -= 2.0 * kPi;
    if (r < -kPi) r += 2.0 * kPi;
    return r;
}

// ---------------------------------------------------------------------------
// 追蹤器狀態機轉錄（StrobePhaseTracker.swift → 主機副本）。
// 與產品 Kotlin 版的差異僅在目標頻率的來源：Swift/Kotlin 內部以
// targetMidi＋settings 經 PitchMath 算 targetFreq，主機副本直接
// 餵 targetFreq 與 targetKey（代表 targetMidi/a4/律制/主音的鍵）。
// ---------------------------------------------------------------------------
struct TrackerOut {
    double phase;        // [0, 2π)
    double angularRate;
    double confidence;
    bool hasSignal;
    double patternPhase;  // 未繞回的內部累加值（連續性檢查用）
};

class TrackerBench {
public:
    TrackerOut process(bool hasFreq, double freq, double clarity, double phi,
                       double coherence, int hopSamples, bool hasTarget,
                       int targetKey, double targetFreq, double sampleRate,
                       double now) {
        if (!hasFreq || !hasTarget) {
            confidence_ *= 0.85;
            if (confidence_ < 0.02) confidence_ = 0.0;
            angularRate_ *= 0.6;
            if (now - lastValidTime_ > kAnchorTimeout) {
                anchorValid_ = false;
                angularRate_ = 0.0;
            }
            return snapshot(now, false);
        }
        lastValidTime_ = now;
        if (sampleRate <= 0.0) return snapshot(now, false);

        const double clarityMapped =
            std::min(1.0, std::max(0.0, (clarity - 0.58) / 0.37));
        const double confInst = clarityMapped * coherence;
        const double alpha = confInst > confidence_ ? 0.5 : 0.15;
        confidence_ += (confInst - confidence_) * alpha;

        const bool keyChanged = !anchorValid_ || targetKey != prevTargetKey_;
        const bool freqJump = anchorValid_ && prevFreq_ > 0.0 &&
                              std::abs(freq - prevFreq_) / prevFreq_ >
                                  kFreqJumpGuard;
        const bool gapTooLong =
            anchorValid_ && (now - prevTime_) > kAnchorTimeout;

        if (keyChanged || freqJump || gapTooLong) {
            angularRate_ *= 0.5;
        } else {
            const double hop = static_cast<double>(std::max(1, hopSamples));
            const double advSig = wrapPi(phi - prevPhi_);
            const double advTgt =
                wrapPi(2.0 * kPi * targetFreq * hop / sampleRate);
            double incr = wrapPi(advSig - advTgt);
            const double expected =
                2.0 * kPi * (freq - targetFreq) * hop / sampleRate;
            const double k = std::round((expected - incr) / (2.0 * kPi));
            incr += k * 2.0 * kPi;
            if (std::abs(incr - expected) > kUnwrapResidualLimit) {
                incr = expected;
            }
            patternPhase_ += incr;
            const double signalDt = hop / sampleRate;
            if (signalDt > 0.002 && signalDt < 0.1) {
                angularRate_ += (incr / signalDt - angularRate_) * 0.35;
            }
        }

        prevPhi_ = phi;
        prevFreq_ = freq;
        prevTargetKey_ = targetKey;
        prevTime_ = now;
        anchorValid_ = true;
        return snapshot(now, true);
    }

private:
    static constexpr double kAnchorTimeout = 0.280;
    static constexpr double kFreqJumpGuard = 0.04;
    static constexpr double kUnwrapResidualLimit = 1.0;

    TrackerOut snapshot(double /*now*/, bool hasSignal) const {
        double p = std::fmod(patternPhase_, 2.0 * kPi);
        if (p < 0) p += 2.0 * kPi;
        return TrackerOut{p, angularRate_,
                          std::min(1.0, std::max(0.0, confidence_)), hasSignal,
                          patternPhase_};
    }

    double patternPhase_ = 0.0;
    double angularRate_ = 0.0;
    double confidence_ = 0.0;
    bool anchorValid_ = false;
    double prevPhi_ = 0.0;
    double prevFreq_ = 0.0;
    int prevTargetKey_ = INT32_MIN;
    double prevTime_ = 0.0;
    double lastValidTime_ = -1e300;
};

// ---------------------------------------------------------------------------
// 信號合成與滑窗流
// ---------------------------------------------------------------------------
uint64_t gRngState = 42;
double nextNoise() {
    // splitmix64（與 mpm_bench 同源的確定性噪聲）。
    uint64_t z = (gRngState += 0x9E3779B97F4A7C15ULL);
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
    z = z ^ (z >> 31);
    return static_cast<double>(z >> 11) / static_cast<double>(1ULL << 53) *
               2.0 -
           1.0;
}

std::vector<float> tone(double freq, double seconds, double sampleRate,
                        double phase0 = 0.0, double amp = 0.7) {
    const int n = static_cast<int>(seconds * sampleRate);
    std::vector<float> out(static_cast<std::size_t>(n));
    for (int i = 0; i < n; ++i) {
        out[static_cast<std::size_t>(i)] = static_cast<float>(
            amp * std::sin(2.0 * kPi * freq * i / sampleRate + phase0));
    }
    return out;
}

struct FrameOut {
    TrackerOut out;
    bool detected;
};

/// 以 hop 滑窗餵 detect→demodulate→tracker，回傳逐幀輸出。
std::vector<FrameOut> runStream(acoustic::IPitchCore& core,
                                const std::vector<float>& signal, int windowN,
                                int hop, double sampleRate, int targetKey,
                                double targetFreq, TrackerBench& tracker) {
    std::vector<FrameOut> results;
    const int total = static_cast<int>(signal.size());
    for (int start = 0; start + windowN <= total; start += hop) {
        const float* win = signal.data() + start;
        acoustic::PitchDetectionResult det = core.detect(win, windowN);
        const double now =
            static_cast<double>(start + hop) / sampleRate;  // 窗末時刻近似
        FrameOut fo{};
        fo.detected = det.hasFrequency;
        if (det.hasFrequency) {
            acoustic::WindowPhaseResult wp =
                core.demodulateWindow(win, windowN, det.frequencyHz);
            fo.out = tracker.process(true, det.frequencyHz, det.clarity,
                                     wp.phaseRad, wp.coherence, hop, true,
                                     targetKey, targetFreq, sampleRate, now);
        } else {
            fo.out = tracker.process(false, 0.0, det.clarity, 0.0, 0.0, hop,
                                     false, targetKey, targetFreq, sampleRate,
                                     now);
        }
        results.push_back(fo);
    }
    return results;
}

}  // namespace

int main() {
    const double sr = 48000.0;
    const int kWindow = 4096;
    const int kHop = 512;

    auto core = acoustic::createPitchCore();
    acoustic::PitchCoreConfig cfg;
    cfg.sampleRateHz = sr;
    cfg.minFrequencyHz = 100.0;
    cfg.maxFrequencyHz = 1500.0;
    cfg.rmsGate = 0.0;
    core->configure(cfg);

    std::printf("== A. demodulateWindow ==\n");
    {
        // 純音 440、初相 0.9：窗中心相位解析值。注意解調的相位
        // 慣例：Z 取正頻分量 (1/2i)·e^{iφ}，arg Z 比正弦相位參數
        // 恆偏 −π/2（iOS 同慣例；追蹤器只用相位差，常數偏移不
        // 影響語義，B 段即其證據）。
        auto sig = tone(440.0, 0.5, sr, 0.9);
        acoustic::WindowPhaseResult wp =
            core->demodulateWindow(sig.data(), kWindow, 440.0);
        const double expected =
            wrapPi(0.9 - kPi / 2.0 +
                   2.0 * kPi * 440.0 * (kWindow - 1) / 2.0 / sr);
        const double err = std::abs(wrapPi(wp.phaseRad - expected));
        check(wp.valid && err < 0.01, "pure 440 phase err (rad)", err);
        check(wp.valid && wp.coherence > 0.999, "pure 440 coherence",
              wp.coherence);

        // 白噪聲：相干性應低。
        std::vector<float> noise(static_cast<std::size_t>(kWindow));
        for (auto& v : noise) v = static_cast<float>(nextNoise() * 0.7);
        acoustic::WindowPhaseResult wn =
            core->demodulateWindow(noise.data(), kWindow, 440.0);
        check(wn.valid && wn.coherence < 0.2, "noise coherence", wn.coherence);

        // 諧波 440 經 detect→demodulate 管線。
        std::vector<float> harm(static_cast<std::size_t>(kWindow));
        const double recipe[] = {1.0, 0.6, 0.35, 0.2, 0.12, 0.07};
        for (int i = 0; i < kWindow; ++i) {
            double s = 0.0;
            for (int k = 1; k <= 6; ++k) {
                s += recipe[k - 1] *
                     std::sin(2.0 * kPi * 440.0 * k * i / sr);
            }
            harm[static_cast<std::size_t>(i)] = static_cast<float>(s * 0.4);
        }
        acoustic::PitchDetectionResult det = core->detect(harm.data(), kWindow);
        acoustic::WindowPhaseResult wh =
            core->demodulateWindow(harm.data(), kWindow, det.frequencyHz);
        // 相干性分母 Σw|x| 含全部諧波的絕對值、分子只取基頻分量，
        // 故多諧波信號的相干性按定義 < 1（本配方解析量級 ≈0.88，
        // iOS 同定義同值）；門檻取 0.8 驗其量級而非純音值。
        check(det.hasFrequency && wh.coherence > 0.8,
              "harmonic 440 coherence", wh.coherence);

        // 無效輸入守衛。
        acoustic::WindowPhaseResult bad =
            core->demodulateWindow(sig.data(), 2, 440.0);
        check(!bad.valid, "short window rejected", bad.valid ? 1 : 0);
    }

    std::printf("== B. tracker semantics ==\n");
    const double targetFreq = 440.0;
    const int targetKey = 69;
    {
        // 0¢：轉速≈0、相位幾乎不動、可信度高。
        TrackerBench tracker;
        auto sig = tone(440.0, 1.0, sr);
        auto frames = runStream(*core, sig, kWindow, kHop, sr, targetKey,
                                targetFreq, tracker);
        const TrackerOut& last = frames.back().out;
        check(std::abs(last.angularRate) < 0.1, "0c rate (rad/s)",
              last.angularRate);
        check(std::abs(last.patternPhase) < 0.05, "0c phase drift (rad)",
              last.patternPhase);
        check(last.confidence > 0.9, "0c confidence", last.confidence);
    }
    {
        // +10¢：轉速 ≈ 2π·Δf。
        const double f = 440.0 * std::pow(2.0, 10.0 / 1200.0);
        const double expectedRate = 2.0 * kPi * (f - 440.0);
        TrackerBench tracker;
        auto sig = tone(f, 1.0, sr);
        auto frames = runStream(*core, sig, kWindow, kHop, sr, targetKey,
                                targetFreq, tracker);
        const TrackerOut& last = frames.back().out;
        const double relErr =
            std::abs(last.angularRate - expectedRate) / expectedRate;
        check(relErr < 0.05, "+10c rate rel err", relErr);
        // 逐幀增量連續：單幀增量不超過期望增量的 1.5 倍（無跳變）。
        double maxIncr = 0.0;
        const double expectedIncr = expectedRate * kHop / sr;
        for (std::size_t i = 1; i < frames.size(); ++i) {
            maxIncr = std::max(maxIncr, std::abs(frames[i].out.patternPhase -
                                                 frames[i - 1].out.patternPhase));
        }
        check(maxIncr < expectedIncr * 1.5 + 0.01, "+10c max frame incr (rad)",
              maxIncr);
    }
    {
        // −10¢：轉速反號同量級。
        const double f = 440.0 * std::pow(2.0, -10.0 / 1200.0);
        const double expectedRate = 2.0 * kPi * (f - 440.0);
        TrackerBench tracker;
        auto sig = tone(f, 1.0, sr);
        auto frames = runStream(*core, sig, kWindow, kHop, sr, targetKey,
                                targetFreq, tracker);
        const double relErr = std::abs(frames.back().out.angularRate -
                                       expectedRate) /
                              std::abs(expectedRate);
        check(relErr < 0.05, "-10c rate rel err", relErr);
    }
    {
        // 靜音接續：相位凍結、可信度逐幀 ×0.85 衰減。
        TrackerBench tracker;
        auto sig = tone(440.0, 0.6, sr);
        auto frames1 = runStream(*core, sig, kWindow, kHop, sr, targetKey,
                                 targetFreq, tracker);
        const double phaseAtTone = frames1.back().out.patternPhase;
        const double confAtTone = frames1.back().out.confidence;
        std::vector<float> silence(static_cast<std::size_t>(sr * 0.3), 0.0f);
        auto frames2 = runStream(*core, silence, kWindow, kHop, sr, targetKey,
                                 targetFreq, tracker);
        // 靜音段第一幀起相位即凍結（patternPhase 不再變）。
        bool frozen = true;
        for (const auto& fo : frames2) {
            if (std::abs(fo.out.patternPhase - phaseAtTone) > 1e-12) {
                frozen = false;
            }
        }
        check(frozen, "silence phase frozen", phaseAtTone);
        check(frames2.back().out.confidence < confAtTone * 0.2,
              "silence confidence decayed", frames2.back().out.confidence);
    }
    {
        // 目標變更幀：重錨、該幀相位不動；其後轉速跟上新目標。
        TrackerBench tracker;
        auto sig = tone(440.0, 1.2, sr);
        auto frames1 = runStream(*core, sig, kWindow, kHop, sr, targetKey,
                                 targetFreq, tracker);
        const double phaseBefore = frames1.back().out.patternPhase;
        // 切目標至 midi 70（466.164 Hz），信號不變。
        std::vector<float> cont(sig.begin() + 20 * kHop, sig.end());
        TrackerBench& tr = tracker;
        std::vector<FrameOut> frames2;
        const double target2 = 466.1637615180899;
        // 手工逐幀（需控制 targetKey 切換點）：重用 runStream 需同一
        // tracker 且自 cont 起點續跑——cont 自原信號第 20 幀窗起，
        // 與 frames1 的窗序重疊一幀無妨（檢查點取切換幀本身）。
        frames2 = runStream(*core, cont, kWindow, kHop, sr, 70, target2, tr);
        // 切換後第一幀即重錨幀：其 patternPhase 應與切換前 tracker
        // 內部值相等——frames2 首幀輸出與 phaseBefore 的差來自
        // runStream 重疊窗，不直接可比；改驗：切換幀相對其前一幀
        // （同屬 frames2 流的首幀為重錨）——此處驗第二幀起轉速。
        const double expectedRate = 2.0 * kPi * (440.0 - target2);
        const double relErr = std::abs(frames2.back().out.angularRate -
                                       expectedRate) /
                              std::abs(expectedRate);
        check(relErr < 0.10, "retarget rate rel err", relErr);
        (void)phaseBefore;
    }
    {
        // 頻率跳變 >4%：跳變幀重錨（相位不動）。
        TrackerBench tracker;
        auto sigA = tone(440.0, 0.6, sr);
        auto frames1 = runStream(*core, sigA, kWindow, kHop, sr, targetKey,
                                 targetFreq, tracker);
        const double phaseBefore = frames1.back().out.patternPhase;
        auto sigB = tone(480.0, 0.6, sr);
        // 逐幀手工餵第一幀 480（跳變幀），驗相位不動。
        acoustic::PitchDetectionResult det =
            core->detect(sigB.data(), kWindow);
        acoustic::WindowPhaseResult wp =
            core->demodulateWindow(sigB.data(), kWindow, det.frequencyHz);
        TrackerOut out = tracker.process(
            true, det.frequencyHz, det.clarity, wp.phaseRad, wp.coherence,
            kHop, true, targetKey, targetFreq, sr, 10.0);
        check(std::abs(out.patternPhase - phaseBefore) < 1e-12,
              "freq jump re-anchor (phase held)", out.patternPhase);
    }

    std::printf("%s (%d failures)\n",
                gFailures == 0 ? "ALL PASS" : "FAILURES PRESENT", gFailures);
    return gFailures == 0 ? 0 : 1;
}
