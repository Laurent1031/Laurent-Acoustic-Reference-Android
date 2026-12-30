// oboe_engine.h — Oboe/AAudio 音頻引擎實作（規格書 §4.3）。
// 選型依據：調研文件定稿——google/oboe 1.11.2（Apache-2.0）為低延遲
// 音頻唯一選型，其內建逐機型 quirks 為設備檔案第一層兜底。
#pragma once

#include <atomic>
#include <condition_variable>
#include <mutex>
#include <thread>
#include <vector>

#include <oboe/Oboe.h>

#include "audio_engine.h"

namespace acoustic {

class OboeAudioEngine : public IAudioEngine,
                        public oboe::AudioStreamDataCallback,
                        public oboe::AudioStreamErrorCallback {
public:
    OboeAudioEngine();
    ~OboeAudioEngine() override;

    // IAudioEngine
    bool start(const AudioEngineConfig& config) override;
    void stop() override;
    bool isRunning() const override { return running_.load(); }
    void setDetectionParams(const PitchCoreConfig& config, double referenceA4) override;
    void setAnalysisWindow(int32_t windowSize) override;
    void setResultCallback(PitchResultCallback callback) override;
    void setEventCallback(EngineEventCallback callback) override;
    void setOutputSource(OutputSourceCallback source) override;
    int32_t pushOutputSamples(const float* samples, int32_t numFrames,
                              int32_t channelCount) override;
    int64_t outputPlayheadFrames() const override {
        return playheadMirror_.load(std::memory_order_acquire);
    }
    int32_t outputSampleRateHz() const override;
    bool scheduleOutputClick(const float* interleaved, int32_t numFrames,
                             int32_t channelCount, int64_t atFrame) override;
    void cancelOutputClicksAfter(int64_t frame) override;
    int64_t droppedOutputClicks() const override {
        return droppedClicks_.load(std::memory_order_acquire);
    }
    AudioDiagnostics diagnostics() const override;
    DspManaged runDspProbe() override;

    // oboe::AudioStreamDataCallback
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData,
                                          int32_t numFrames) override;
    // oboe::AudioStreamErrorCallback
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    bool openStreams(const AudioEngineConfig& config);
    void closeStreams();
    bool openInputStream(const AudioEngineConfig& config);
    bool openOutputStream();
    void analysisLoop();
    void ingest(const float* samples, int32_t count);
    void fillOutput(float* buffer, int32_t numFrames, int32_t channelCount);
    void maybeRebuild(oboe::Result error);
    void fireEvent(EngineEvent event, const char* message);
    double computeCents(double frequencyHz, double referenceA4) const;

    std::unique_ptr<IPitchCore> core_;

    std::shared_ptr<oboe::AudioStream> inputStream_;
    std::shared_ptr<oboe::AudioStream> outputStream_;
    AudioEngineConfig lastConfig_{};
    std::atomic<bool> running_{false};
    std::atomic<bool> stopping_{false};
    std::atomic<int64_t> lastStartNs_{0};
    std::mutex rebuildMutex_;

    // --- 檢測參數快照（mutex 保護，比照 iOS EngineCore 的 NSLock 快照） ---
    std::mutex settingsMutex_;
    PitchCoreConfig coreConfig_{};
    double referenceA4_ = 442.0;
    int32_t analysisWindow_ = 8192;

    // --- 環形緩衝＋分析線程（iOS EngineCore 等價物） ---
    static constexpr int32_t kRingCapacity = 16384;
    static constexpr int32_t kAnalysisHop = 512;
    std::mutex ringMutex_;
    std::vector<float> ring_;
    int32_t head_ = 0;
    int32_t filled_ = 0;
    int32_t sinceAnalysis_ = 0;
    bool analysisPending_ = false;
    std::vector<float> windowScratch_;
    std::thread analysisThread_;
    std::condition_variable analysisCv_;
    bool workerStop_ = false;
    bool jobReady_ = false;
    std::vector<float> jobWindow_;
    int32_t inputRate_ = 0;
    int64_t streamGeneration_ = 0;
    int64_t position_ = 0;
    int64_t jobPosition_ = 0;
    int32_t jobHop_ = 0;
    PitchCoreConfig jobConfig_{};
    double jobA4_ = 442.0;

    PitchResultCallback resultCallback_;
    EngineEventCallback eventCallback_;
    std::mutex callbackMutex_;

    // --- 輸出推送佇列（SPSC 環形，交錯 float，聲道數＝輸出流聲道數） ---
    static constexpr int32_t kOutQueueCapacityFrames = 32768;
    std::vector<float> outQueue_;
    std::atomic<int32_t> outWriteFrame_{0};
    std::atomic<int32_t> outReadFrame_{0};
    int32_t outChannels_ = 2;
    OutputSourceCallback outputSource_;

    // --- 節拍器樣本級排程（原生層補強批）：待排點擊由控制線程
    // 追加（clickMutex_ 保護），輸出回調起首整表搬入 activeClicks_
    // （僅回調線程存取）後逐幀混入。播放頭 outputFramesRendered_
    // 僅回調線程寫、經 playheadMirror_ 發布供 JNI 查詢。 ---
    struct ScheduledClick {
        int64_t startFrame = 0;
        std::vector<float> samples;  // 交錯 float
        int32_t channels = 2;
        int32_t renderedFrames = 0;  // 已混入幀數（回調線程維護）
    };
    std::mutex clickMutex_;
    std::vector<ScheduledClick> pendingClicks_;
    std::vector<ScheduledClick> activeClicks_;
    int64_t outputFramesRendered_ = 0;
    std::atomic<int64_t> playheadMirror_{0};
    std::atomic<int64_t> droppedClicks_{0};
    /// 取消水位：回調起首清除起始幀 > 此值的 active 點擊後復位
    /// INT64_MAX（控制線程寫、回調線程消費，見 cancelOutputClicksAfter）。
    std::atomic<int64_t> cancelClicksAfter_{INT64_MAX};
    void mixScheduledClicks(float* buffer, int32_t numFrames,
                            int32_t channelCount);

    // --- 延遲估算（時間戳差法，規格書 §6.3） ---
    std::atomic<int64_t> framesReadTotal_{0};
    std::atomic<double> estimatedInputLatencyMs_{-1.0};
    int32_t timestampPollCounter_ = 0;

    // --- DSP 托管檢測探針（§4.3） ---
    std::atomic<bool> probeActive_{false};
    std::mutex probeMutex_;
    std::condition_variable probeCv_;
    bool probeDone_ = false;
    int64_t probeStartNs_ = 0;
    double probePhase_ = 0.0;
    // 探針期間輸入端每 100ms 一格的 RMS 包絡（探針 mutex 保護）。
    std::vector<double> probeEnvelope_;
    double probeBlockSumSquares_ = 0.0;
    int32_t probeBlockFrames_ = 0;
};

}  // namespace acoustic
