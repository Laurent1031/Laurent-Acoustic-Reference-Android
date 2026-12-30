// mpm_bench.cpp — MPM C++ 核心主機端驗證台（不進 Android 库）
//
// 測試條件逐項對照 iOS 專案的離線驗證台 tools/sim_detector.py：
// SR=48000、rmsGate=0.009（mid 檔）、hop=1024 逐幀、誤差以音分計。
// 信號配方與 sim_detector.py 相同：純音幅值 0.7；諧波音配方
// (1.0, 0.6, 0.35, 0.2, 0.12, 0.07)、零相位、峰值正規化至 0.7。
// 信號以 double 合成、逐幀轉 float32 餵核心（與出貨管線的
// Float32 輸入一致）。
//
// 另含一份台內 f64 replica（直算自相關，對應 sim_detector.py 的
// float64 復刻）逐幀對照，量化 FFT(float32) 管線與 f64 管線的差異。
//
// 編譯：
//   g++ -std=c++20 -O2 -I.. mpm_bench.cpp ../mpm_detector.cpp -o mpm_bench

#include "mpm_detector.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <numeric>
#include <optional>
#include <string>
#include <utility>
#include <vector>

namespace {

constexpr double kSr = 48000.0;
constexpr double kGate = 0.009;
constexpr double kPi = 3.14159265358979323846;

double cents(double est, double trueFreq) {
    return 1200.0 * std::log2(est / trueFreq);
}

// ---------------------------------------------------------------- 信號合成

std::vector<double> sineTone(double freq, double dur) {
    const int len = static_cast<int>(dur * kSr);
    std::vector<double> y(static_cast<std::size_t>(len));
    for (int i = 0; i < len; ++i) {
        y[i] = 0.7 * std::sin(2.0 * kPi * freq * i / kSr);
    }
    return y;
}

std::vector<double> harmonicTone(
        double freq, double dur,
        const std::vector<double>& harmonics = {1.0, 0.6, 0.35, 0.2, 0.12, 0.07}) {
    const int len = static_cast<int>(dur * kSr);
    std::vector<double> y(static_cast<std::size_t>(len), 0.0);
    for (int i = 0; i < len; ++i) {
        double v = 0.0;
        for (std::size_t k = 0; k < harmonics.size(); ++k) {
            v += harmonics[k] * std::sin(2.0 * kPi * freq * static_cast<double>(k + 1) * i / kSr);
        }
        y[i] = v;
    }
    double peak = 0.0;
    for (double v : y) peak = std::max(peak, std::fabs(v));
    for (double& v : y) v = v / peak * 0.7;
    return y;
}

// 確定性高斯噪聲（splitmix64 + Box–Muller；與 numpy default_rng(42)
// 序列不同，噪聲案例只比量級，不比逐字）。
struct Rng {
    uint64_t s;
    explicit Rng(uint64_t seed) : s(seed) {}
    uint64_t next() {
        s += 0x9E3779B97F4A7C15ULL;
        uint64_t z = s;
        z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
        z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
        return z ^ (z >> 31);
    }
    double uniform() { // [0,1)
        return static_cast<double>(next() >> 11) * (1.0 / 9007199254740992.0);
    }
    double gaussian() {
        const double u1 = 1.0 - uniform();
        const double u2 = uniform();
        return std::sqrt(-2.0 * std::log(u1)) * std::cos(2.0 * kPi * u2);
    }
};

// ------------------------------------------------------- f64 replica（對照）
// sim_detector.py 的 float64 復刻：直算自相關 + 同一選峰/refinement。
std::optional<double> detectReplicaF64(const std::vector<double>& xin,
                                       double minFreq, double maxFreq) {
    const int n = static_cast<int>(xin.size());
    if (n < 4) return std::nullopt;
    std::vector<double> x = xin;
    const double mean = std::accumulate(x.begin(), x.end(), 0.0) / n;
    for (double& v : x) v -= mean;
    double ss = 0.0;
    for (double v : x) ss += v * v;
    const double rms = std::sqrt(ss / n);
    if (rms < kGate) return std::nullopt;
    const int minTau = std::max(2, static_cast<int>(std::floor(kSr / maxFreq)));
    const int maxTau = std::min(n / 2, static_cast<int>(std::ceil(kSr / minFreq)));
    if (maxTau <= minTau) return std::nullopt;
    std::vector<double> acf(static_cast<std::size_t>(maxTau) + 1, 0.0);
    for (int t = 0; t <= maxTau; ++t) {
        double acc = 0.0;
        for (int i = 0; i + t < n; ++i) acc += x[i] * x[i + t];
        acf[t] = acc;
    }
    std::vector<double> nsdf(static_cast<std::size_t>(maxTau) + 1, 0.0);
    double divisor = 2.0 * acf[0];
    for (int t = 1; t <= maxTau; ++t) {
        const double a = x[t - 1], b = x[n - t];
        divisor -= a * a + b * b;
        if (t >= minTau) nsdf[t] = divisor > 0 ? 2.0 * acf[t] / divisor : 0.0;
    }
    std::vector<std::pair<int, double>> peaks;
    double globalMax = 0.0;
    int tau = minTau;
    while (tau <= maxTau && nsdf[tau] > 0) ++tau;
    while (tau <= maxTau && nsdf[tau] <= 0) ++tau;
    int curTau = -1;
    double curVal = -1.0;
    while (tau <= maxTau) {
        if (nsdf[tau] > 0) {
            if (nsdf[tau] > curVal) { curVal = nsdf[tau]; curTau = tau; }
        } else if (curTau != -1) {
            peaks.emplace_back(curTau, curVal);
            globalMax = std::max(globalMax, curVal);
            curTau = -1; curVal = -1.0;
        }
        ++tau;
    }
    if (curTau != -1) {
        peaks.emplace_back(curTau, curVal);
        globalMax = std::max(globalMax, curVal);
    }
    if (peaks.empty() || globalMax < 0.58) return std::nullopt;
    const double thr = 0.88 * globalMax;
    std::pair<int, double> chosen = peaks.front();
    for (const auto& p : peaks) {
        if (p.second >= thr) { chosen = p; break; }
    }
    const int t = chosen.first;
    double refined = static_cast<double>(t);
    if (t > minTau && t < maxTau) {
        const double y1 = nsdf[t - 1], y2 = nsdf[t], y3 = nsdf[t + 1];
        const double denom = y1 - 2.0 * y2 + y3;
        double parabolic = static_cast<double>(t);
        if (std::fabs(denom) > 1e-6) parabolic = t + 0.5 * (y1 - y3) / denom;
        refined = parabolic;
        if (std::fabs(denom) >= 1e-9) {
            const double w = 2.0 * kPi / t;
            const double d = std::atan((y1 - y3) / denom * std::tan(w / 2.0)) / w;
            if (std::fabs(d) <= 1.0) refined = t + d;
        }
    }
    return kSr / refined;
}

// ---------------------------------------------------------------- 案例運行

int failures = 0;

struct Stats {
    int frames = 0;
    int rejected = 0;
    double med = 0.0;
    double maxAbs = 0.0;
};

Stats summarize(std::vector<double> errs, int frames, int rejected) {
    Stats s;
    s.frames = frames;
    s.rejected = rejected;
    if (!errs.empty()) {
        std::vector<double> sorted = errs;
        std::sort(sorted.begin(), sorted.end());
        s.med = sorted[sorted.size() / 2];
        if (sorted.size() % 2 == 0) {
            s.med = 0.5 * (sorted[sorted.size() / 2 - 1] + s.med);
        }
        for (double e : errs) s.maxAbs = std::max(s.maxAbs, std::fabs(e));
    }
    return s;
}

void runCase(const std::string& name, const std::vector<double>& sig,
             double trueFreq, int n, double minFreq, double maxFreq,
             double baselineMax, double limit = 0.100) {
    acoustic::PitchDetector detector;
    std::vector<double> errsCore, errsRep;
    int frames = 0, rejCore = 0, rejRep = 0;
    std::vector<float> frameF(static_cast<std::size_t>(n));
    std::vector<double> frameD(static_cast<std::size_t>(n));
    for (std::size_t start = 0; start + static_cast<std::size_t>(n) <= sig.size();
         start += 1024) {
        ++frames;
        for (int i = 0; i < n; ++i) {
            frameF[i] = static_cast<float>(sig[start + i]);
            frameD[i] = sig[start + i];
        }
        const auto det = detector.detect(frameF.data(), frameF.size(), kSr,
                                         minFreq, maxFreq, kGate);
        if (det.frequency && std::isfinite(*det.frequency) && *det.frequency > 0) errsCore.push_back(cents(*det.frequency, trueFreq));
        else ++rejCore;
        const auto rep = detectReplicaF64(frameD, minFreq, maxFreq);
        if (rep) errsRep.push_back(cents(*rep, trueFreq));
        else ++rejRep;
    }
    const Stats sc = summarize(errsCore, frames, rejCore);
    const Stats sr = summarize(errsRep, frames, rejRep);
    // Historical Python maxima describe a different noise generator, not a gate.
    const bool pass = frames > 0 && rejCore == 0 && sc.maxAbs <= limit;
    if (!pass) ++failures;
    const char* verdict = pass ? "PASS" : "FAIL";
    std::printf("%-38s frames=%3d rej=%d | core med=%+7.3fc max=%6.3fc | "
                "f64replica max=%6.3fc | reference=%5.3fc limit=%5.3fc | %s\n",
                name.c_str(), sc.frames, sc.rejected, sc.med, sc.maxAbs,
                sr.maxAbs, baselineMax, limit, verdict);
}

} // namespace

int main() {
    std::printf("=== A. Pure sine (N=4096, bounds 100-1500) ===\n");
    runCase("sine 440", sineTone(440.0, 0.5), 440.0, 4096, 100, 1500, 0.004, 0.020);
    runCase("sine 442", sineTone(442.0, 0.5), 442.0, 4096, 100, 1500, 0.001, 0.020);

    std::printf("=== B. Harmonic tones (recipe 1/.6/.35/.2/.12/.07) ===\n");
    runCase("harmonic 55 (N=16384, b 32-300)", harmonicTone(55.0, 1.2), 55.0, 16384, 32, 300, 0.080);
    runCase("harmonic 110 (N=8192, b 80-600)", harmonicTone(110.0, 0.6), 110.0, 8192, 80, 600, 0.080);
    runCase("harmonic 196", harmonicTone(196.0, 0.5), 196.0, 4096, 100, 1500, 0.080);
    runCase("harmonic 220", harmonicTone(220.0, 0.5), 220.0, 4096, 100, 1500, 0.080);
    runCase("harmonic 440", harmonicTone(440.0, 0.5), 440.0, 4096, 100, 1500, 0.080);
    runCase("harmonic 880", harmonicTone(880.0, 0.5), 880.0, 4096, 100, 1500, 0.080);
    runCase("harmonic 1046.5", harmonicTone(1046.5, 0.5), 1046.5, 4096, 100, 1500, 0.080);

    std::printf("=== D. Noise (20 dB SNR on harmonic 440) ===\n");
    {
        std::vector<double> base = harmonicTone(440.0, 0.5);
        double sigP = 0.0;
        for (double v : base) sigP += v * v;
        sigP /= static_cast<double>(base.size());
        Rng rng(42);
        const double stdNoise = std::sqrt(sigP / 100.0); // 20 dB
        std::vector<double> noisy = base;
        for (double& v : noisy) v += stdNoise * rng.gaussian();
        runCase("harmonic 440 + noise 20 dB", noisy, 440.0, 4096, 100, 1500, 0.510, 1.0);
        // 追加種子（僅核心）：驗證 max 誤差不隨噪聲實現漂移出 0.5¢ 量級。
        for (const uint64_t seed : {7ULL, 2024ULL}) {
            Rng r2(seed);
            std::vector<double> nz = base;
            for (double& v : nz) v += stdNoise * r2.gaussian();
            acoustic::PitchDetector det;
            double mx = 0.0;
            int rej = 0;
            std::vector<float> fr(4096);
            for (std::size_t st = 0; st + 4096 <= nz.size(); st += 1024) {
                for (int i = 0; i < 4096; ++i) fr[i] = static_cast<float>(nz[st + i]);
                const auto d = det.detect(fr.data(), fr.size(), kSr, 100, 1500, kGate);
                if (d.frequency && std::isfinite(*d.frequency) && *d.frequency > 0) mx = std::max(mx, std::fabs(cents(*d.frequency, 440.0)));
                else ++rej;
            }
            if (rej != 0 || mx > 1.0) ++failures;
            std::printf("harmonic 440 + noise 20 dB (seed %llu): core max=%6.3fc rej=%d\n",
                        static_cast<unsigned long long>(seed), mx, rej);
        }
    }

    std::printf("=== Gate sanity ===\n");
    {
        acoustic::PitchDetector detector;
        std::vector<float> silence(4096, 0.0f);
        const auto d0 = detector.detect(silence.data(), silence.size(), kSr, 100, 1500, kGate);
        std::printf("silence frame: rejected=%d rejectedByGate=%d (expect 1/1)\n",
                    d0.frequency ? 0 : 1, d0.rejectedByGate ? 1 : 0);
        // RMS ≈ 0.005 < gate 0.009 的弱音（諧波 440，峰值正規化後再縮放）。
        std::vector<double> quiet = harmonicTone(440.0, 0.5);
        double ss = 0.0;
        for (double v : quiet) ss += v * v;
        const double curRms = std::sqrt(ss / static_cast<double>(quiet.size()));
        const double scale = 0.005 / curRms;
        std::vector<float> qf(4096);
        for (int i = 0; i < 4096; ++i) qf[i] = static_cast<float>(quiet[i] * scale);
        const auto d1 = detector.detect(qf.data(), qf.size(), kSr, 100, 1500, kGate);
        std::printf("quiet tone rms~0.005: rejected=%d rejectedByGate=%d rms=%.5f (expect 1/1)\n",
                    d1.frequency ? 0 : 1, d1.rejectedByGate ? 1 : 0, d1.rms);
        if (d0.frequency || !d0.rejectedByGate || d1.frequency || !d1.rejectedByGate) ++failures;
    }
    for (double rate : {44100.0, 48000.0, 96000.0}) {
        acoustic::PitchDetector detector;
        for (double hz : {110.0, 440.0, 442.0, 1567.9817}) {
            std::vector<float> input(8192);
            for (size_t i = 0; i < input.size(); ++i)
                input[i] = static_cast<float>(0.7 * std::sin(2 * std::acos(-1.0) * hz * i / rate));
            const auto result = detector.detect(input.data(), input.size(), rate, 60, 2200, kGate);
            if (!result.frequency || !std::isfinite(*result.frequency) ||
                *result.frequency <= 0 || std::abs(cents(*result.frequency, hz)) > 0.020) {
                ++failures;
                std::printf("FAIL sr=%.0f hz=%.3f detected=%.6f\n", rate, hz, result.frequency.value_or(0));
            }
        }
    }
    std::printf("%d failures\n", failures);
    return failures ? 1 : 0;
}
