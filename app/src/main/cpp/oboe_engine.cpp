// oboe_engine.cpp — Oboe/AAudio 雙流引擎。
//
// 行為對照 iOS AudioEngine.swift（EngineCore＋AudioEngine）：
// - ring 16384、hop 512、窗快照＋丟幀背壓、hop 涵蓋丟棄跨度（ingest）；
// - 分析在單一串行線程（iOS 為串行 DispatchQueue，此處為專屬 worker）；
// - 路由／設備切換導致流斷開 → 整引擎重建，0.75s 去抖忽略自致變更
//   （iOS AVAudioEngineConfigurationChange 自愈的等價物）；
// - 採樣率按設備原生率協商：builder 不指定採樣率（Oboe 默認取設備
//   原生率），禁止強制重採樣（規格書 §4.3）。
#include "oboe_engine.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

#include <android/log.h>

#define LOG_TAG "AcousticOboe"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace acoustic {

namespace {

int64_t nowNs() {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(
               std::chrono::steady_clock::now().time_since_epoch())
        .count();
}

oboe::InputPreset toOboePreset(InputSourcePref pref) {
    switch (pref) {
        case InputSourcePref::kUnprocessed:
            return oboe::InputPreset::Unprocessed;
        case InputSourcePref::kVoiceRecognition:
            return oboe::InputPreset::VoiceRecognition;
        case InputSourcePref::kGeneric:
            return oboe::InputPreset::Generic;
    }
    return oboe::InputPreset::Generic;
}

/// 音源鏈：自設備檔案給定起點起，依固定順序向後嘗試。
std::vector<InputSourcePref> presetChain(InputSourcePref start) {
    static const InputSourcePref kOrder[] = {InputSourcePref::kUnprocessed,
                                             InputSourcePref::kVoiceRecognition,
                                             InputSourcePref::kGeneric};
    std::vector<InputSourcePref> chain;
    bool inChain = false;
    for (InputSourcePref pref : kOrder) {
        if (pref == start) inChain = true;
        if (inChain) chain.push_back(pref);
    }
    if (chain.empty()) chain.push_back(InputSourcePref::kGeneric);
    return chain;
}

}  // namespace

OboeAudioEngine::OboeAudioEngine()
    : core_(createPitchCore()),
      ring_(kRingCapacity, 0.0f),
      outQueue_(kOutQueueCapacityFrames * 2, 0.0f) {}

OboeAudioEngine::~OboeAudioEngine() {
    stop();
}

bool OboeAudioEngine::start(const AudioEngineConfig& config) {
    if (running_.load()) return true;
    // An asynchronous stream error may leave a joinable analysis thread.
    if (analysisThread_.joinable()) stop();
    stopping_.store(false);
    lastConfig_ = config;
    {
        std::lock_guard<std::mutex> lock(ringMutex_);
        head_ = 0;
        filled_ = 0;
        sinceAnalysis_ = 0;
        analysisPending_ = false;
        // 平滑狀態比照 iOS：跨開關保留（核心無跨幀狀態，此處只清 ring，
        // 對應 EngineCore.resetRing 的語義）。
    }
    framesReadTotal_.store(0);
    estimatedInputLatencyMs_.store(-1.0);
    // 播放頭與排程狀態重置（回調尚未啟動，此處寫入安全；start 的
    // 契約為停機後呼叫，見 start() 重入守衛）。
    outputFramesRendered_ = 0;
    playheadMirror_.store(0);
    droppedClicks_.store(0);
    cancelClicksAfter_.store(INT64_MAX);
    activeClicks_.clear();
    {
        std::lock_guard<std::mutex> lock(clickMutex_);
        pendingClicks_.clear();
    }
    // Arm the worker before requestStart: an early input callback must not
    // lose its jobReady flag while leaving analysisPending set forever.
    {
        std::lock_guard<std::mutex> lock(ringMutex_);
        workerStop_ = false;
        jobReady_ = false;
    }
    if (!openStreams(config)) {
        closeStreams();
        fireEvent(EngineEvent::kStreamError, "open streams failed");
        return false;
    }
    analysisThread_ = std::thread(&OboeAudioEngine::analysisLoop, this);
    running_.store(true);
    lastStartNs_.store(nowNs());
    return true;
}

void OboeAudioEngine::stop() {
    if (!running_.load() && !inputStream_ && !outputStream_) {
        // 已停：仍確保 worker 已收（冪等）。
    }
    stopping_.store(true);
    running_.store(false);
    closeStreams();
    {
        std::lock_guard<std::mutex> lock(ringMutex_);
        workerStop_ = true;
        jobReady_ = false;
    }
    analysisCv_.notify_all();
    if (analysisThread_.joinable()) analysisThread_.join();
}

bool OboeAudioEngine::openStreams(const AudioEngineConfig& config) {
    if (!openInputStream(config)) return false;
    if (!openOutputStream()) {
        // 輸出流失敗不拖垮採集（Drone／節拍屬後續功能塊）：記錄後
        // 繼續，輸出相關功能屆時以 diagnostics 的 outputDeviceId=0
        // 呈現不可用。此裁決比照 iOS「播放側故障不殺錄音側」的
        // 協調器精神；若後續功能塊需要強一致，再在此收緊。
        LOGE("output stream open failed; continuing input-only");
    }
    if (inputStream_) {
        {
            std::lock_guard<std::mutex> lock(ringMutex_);
            inputRate_ = inputStream_->getSampleRate();
            if (inputRate_ <= 0) return false;
            ++streamGeneration_;
            position_ = 0;
            head_ = filled_ = sinceAnalysis_ = 0;
            if (jobReady_) jobReady_ = analysisPending_ = false;
        }
        oboe::Result result = inputStream_->requestStart();
        if (result != oboe::Result::OK) {
            LOGE("input requestStart failed: %s", oboe::convertToText(result));
            return false;
        }
    }
    if (outputStream_) {
        oboe::Result result = outputStream_->requestStart();
        if (result != oboe::Result::OK) {
            LOGE("output requestStart failed: %s", oboe::convertToText(result));
            outputStream_->close();
            outputStream_.reset();
        }
    }
    return true;
}

bool OboeAudioEngine::openInputStream(const AudioEngineConfig& config) {
    for (InputSourcePref pref : presetChain(config.inputSourceStart)) {
        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Input);
        builder.setPerformanceMode(oboe::PerformanceMode::LowLatency);
        builder.setSharingMode(oboe::SharingMode::Exclusive);
        builder.setFormat(oboe::AudioFormat::Float);
        builder.setChannelCount(oboe::ChannelCount::Mono);
        builder.setInputPreset(toOboePreset(pref));
        builder.setDataCallback(this);
        builder.setErrorCallback(this);
        // 不設 setSampleRate：取設備原生率協商（§4.3）。
        std::shared_ptr<oboe::AudioStream> stream;
        oboe::Result result = builder.openStream(stream);
        if (result != oboe::Result::OK || !stream) {
            LOGE("input open failed (preset %d): %s", static_cast<int>(pref),
                 oboe::convertToText(result));
            continue;
        }
        // 緩衝調諧：設備檔案給值優先，否則 2×burst（Oboe 低延遲慣例）。
        int32_t target = config.preferredBufferFrames > 0
                             ? config.preferredBufferFrames
                             : stream->getFramesPerBurst() * 2;
        if (target > 0) {
            auto sized = stream->setBufferSizeInFrames(target);
            if (sized.error() != oboe::Result::OK) {
                LOGE("setBufferSizeInFrames failed: %s",
                     oboe::convertToText(sized.error()));
            }
        }
        inputStream_ = stream;
        return true;
    }
    return false;
}

bool OboeAudioEngine::openOutputStream() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output);
    builder.setPerformanceMode(oboe::PerformanceMode::LowLatency);
    builder.setSharingMode(oboe::SharingMode::Exclusive);
    builder.setFormat(oboe::AudioFormat::Float);
    builder.setChannelCount(oboe::ChannelCount::Stereo);
    builder.setUsage(oboe::Usage::Media);
    builder.setContentType(oboe::ContentType::Music);
    builder.setDataCallback(this);
    builder.setErrorCallback(this);
    std::shared_ptr<oboe::AudioStream> stream;
    oboe::Result result = builder.openStream(stream);
    if (result != oboe::Result::OK || !stream) {
        LOGE("output open failed: %s", oboe::convertToText(result));
        return false;
    }
    int32_t target = stream->getFramesPerBurst() * 2;
    if (target > 0) stream->setBufferSizeInFrames(target);
    outputStream_ = stream;
    outChannels_ = stream->getChannelCount();
    return true;
}

void OboeAudioEngine::closeStreams() {
    if (inputStream_) {
        inputStream_->requestStop();
        inputStream_->close();
        inputStream_.reset();
    }
    if (outputStream_) {
        outputStream_->requestStop();
        outputStream_->close();
        outputStream_.reset();
    }
}

// MARK: - 參數下發（執行緒安全快照，比照 iOS EngineCore.update）

void OboeAudioEngine::setDetectionParams(const PitchCoreConfig& config,
                                         double referenceA4) {
    std::lock_guard<std::mutex> lock(settingsMutex_);
    coreConfig_ = config;
    referenceA4_ = referenceA4;
}

void OboeAudioEngine::setAnalysisWindow(int32_t windowSize) {
    std::lock_guard<std::mutex> lock(settingsMutex_);
    analysisWindow_ = windowSize;
}

void OboeAudioEngine::setResultCallback(PitchResultCallback callback) {
    std::lock_guard<std::mutex> lock(callbackMutex_);
    resultCallback_ = std::move(callback);
}

void OboeAudioEngine::setEventCallback(EngineEventCallback callback) {
    std::lock_guard<std::mutex> lock(callbackMutex_);
    eventCallback_ = std::move(callback);
}

void OboeAudioEngine::setOutputSource(OutputSourceCallback source) {
    std::lock_guard<std::mutex> lock(callbackMutex_);
    outputSource_ = std::move(source);
}

void OboeAudioEngine::fireEvent(EngineEvent event, const char* message) {
    EngineEventCallback callback;
    {
        std::lock_guard<std::mutex> lock(callbackMutex_);
        callback = eventCallback_;
    }
    if (callback) callback(event, message);
}

// MARK: - 輸入回調（音訊線程）：ingest ＋ 延遲估算 ＋ 探針包絡

oboe::DataCallbackResult OboeAudioEngine::onAudioReady(oboe::AudioStream* stream,
                                                       void* audioData,
                                                       int32_t numFrames) {
    if (!running_.load()) return oboe::DataCallbackResult::Stop;
    if (stream == inputStream_.get()) {
        const float* samples = static_cast<const float*>(audioData);
        ingest(samples, numFrames);
        framesReadTotal_.fetch_add(numFrames);
        // 時間戳差法估算輸入延遲（§6.3）：每 32 次回調取一次時間戳，
        // 避免在音訊線程頻繁呼叫。latency = 已交付幀 − 時間戳幀位置。
        if ((++timestampPollCounter_ & 0x1F) == 0 && inputStream_) {
            int64_t position = 0;
            int64_t timeNs = 0;
            if (inputStream_->getTimestamp(CLOCK_MONOTONIC, &position, &timeNs) ==
                oboe::Result::OK) {
                int64_t latencyFrames = framesReadTotal_.load() - position;
                int32_t sr = inputStream_->getSampleRate();
                if (sr > 0 && latencyFrames >= 0 && latencyFrames < sr) {
                    estimatedInputLatencyMs_.store(
                        static_cast<double>(latencyFrames) * 1000.0 / sr);
                }
            }
        }
        if (probeActive_.load()) {
            // 探針包絡：每 100ms 一格 RMS（以輸入流採樣率換算）。
            std::lock_guard<std::mutex> lock(probeMutex_);
            int32_t sr = inputStream_ ? inputStream_->getSampleRate() : 48000;
            int32_t blockFrames = std::max(1, sr / 10);
            for (int32_t i = 0; i < numFrames; ++i) {
                double s = samples[i];
                probeBlockSumSquares_ += s * s;
                if (++probeBlockFrames_ >= blockFrames) {
                    probeEnvelope_.push_back(
                        std::sqrt(probeBlockSumSquares_ / probeBlockFrames_));
                    probeBlockSumSquares_ = 0.0;
                    probeBlockFrames_ = 0;
                }
            }
        }
    } else if (stream == outputStream_.get()) {
        float* out = static_cast<float*>(audioData);
        fillOutput(out, numFrames, stream->getChannelCount());
        // 播放頭推進（回調域）：含探針期在內的全部已渲染幀，
        // 發布供 JNI 查詢（節拍器排程的時間基準）。
        outputFramesRendered_ += numFrames;
        playheadMirror_.store(outputFramesRendered_,
                              std::memory_order_release);
    }
    return oboe::DataCallbackResult::Continue;
}

/// 寫入 ring；達分析條件時快照最新一窗交給分析線程（iOS ingest 等價）。
/// 分析未跟上時不重置 sinceAnalysis（hop 涵蓋丟棄跨度）。
void OboeAudioEngine::ingest(const float* samples, int32_t count) {
    std::lock_guard<std::mutex> lock(ringMutex_);
    const int32_t cap = kRingCapacity;
    int32_t total = count;
    int32_t skip = total > cap ? total - cap : 0;
    int32_t writeCount = total - skip;
    if (writeCount > 0) {
        int32_t first = std::min(writeCount, cap - head_);
        std::memcpy(&ring_[head_], samples + skip, sizeof(float) * first);
        if (writeCount > first) {
            std::memcpy(&ring_[0], samples + skip + first,
                        sizeof(float) * (writeCount - first));
        }
    }
    head_ = (head_ + total) % cap;
    filled_ = std::min(cap, filled_ + total);
    sinceAnalysis_ += total;
    position_ += total;

    int32_t win;
    {
        std::lock_guard<std::mutex> settingsLock(settingsMutex_);
        win = analysisWindow_;
    }
    if (sinceAnalysis_ < kAnalysisHop || filled_ < win) return;
    if (analysisPending_) return;  // 丟幀背壓：sinceAnalysis 不重置
    int32_t hop = sinceAnalysis_;
    sinceAnalysis_ = 0;
    analysisPending_ = true;

    if (static_cast<int32_t>(windowScratch_.size()) != win) {
        windowScratch_.assign(win, 0.0f);
    }
    int32_t idx = (head_ - win) % cap;
    if (idx < 0) idx += cap;
    int32_t first = std::min(win, cap - idx);
    std::memcpy(windowScratch_.data(), &ring_[idx], sizeof(float) * first);
    if (win > first) {
        std::memcpy(windowScratch_.data() + first, &ring_[0],
                    sizeof(float) * (win - first));
    }

    jobWindow_ = windowScratch_;
    jobHop_ = hop;
    jobPosition_ = position_;
    {
        std::lock_guard<std::mutex> settingsLock(settingsMutex_);
        jobConfig_ = coreConfig_;
        jobConfig_.sampleRateHz = inputRate_;
        jobA4_ = referenceA4_;
    }
    jobReady_ = true;
    analysisCv_.notify_one();
}

void OboeAudioEngine::analysisLoop() {
    while (true) {
        std::vector<float> window;
        int32_t hop = 0;
        int64_t position, generation;
        PitchCoreConfig config;
        double a4 = 442.0;
        {
            std::unique_lock<std::mutex> lock(ringMutex_);
            analysisCv_.wait(lock, [this] { return workerStop_ || jobReady_; });
            if (workerStop_) return;
            if (!jobReady_) continue;
            window = jobWindow_;
            hop = jobHop_;
            position = jobPosition_;
            generation = streamGeneration_;
            config = jobConfig_;
            a4 = jobA4_;
            jobReady_ = false;
        }
        core_->configure(config);
        PitchDetectionResult detection =
            core_->detect(window.data(), window.size());

        // 頻閃解調：以量測頻率對同一窗 heterodyne（原生層補強批），
        // 供 Kotlin 側真追蹤器做相位差分；無有效頻率時不解調。
        WindowPhaseResult windowPhase;
        if (detection.hasFrequency) {
            windowPhase = core_->demodulateWindow(window.data(), window.size(),
                                                  detection.frequencyHz);
        }

        PitchFrame frame;
        frame.hasFrequency = detection.hasFrequency;
        frame.frequencyHz = detection.frequencyHz;
        frame.cents = detection.hasFrequency
                          ? computeCents(detection.frequencyHz, a4)
                          : 0.0;
        frame.clarity = detection.clarity;
        frame.rms = detection.rms;
        frame.rmsDbFs = detection.rms > 0.0
                            ? std::max(-120.0, 20.0 * std::log10(detection.rms))
                            : -120.0;
        frame.peak = detection.peak;
        frame.rejectedByGate = detection.rejectedByGate;
        frame.hopSamples = hop;
        frame.samplePosition = position;
        frame.streamGeneration = generation;
        frame.sampleRateHz = static_cast<int32_t>(config.sampleRateHz);
        frame.windowSize = static_cast<int32_t>(window.size());
        frame.timestampNs = nowNs();
        frame.hasWindowPhase = windowPhase.valid;
        frame.windowPhaseRad = windowPhase.phaseRad;
        frame.windowCoherence = windowPhase.coherence;

        PitchResultCallback callback;
        {
            std::lock_guard<std::mutex> lock(callbackMutex_);
            callback = resultCallback_;
        }
        if (callback) callback(frame);

        std::lock_guard<std::mutex> lock(ringMutex_);
        analysisPending_ = false;
    }
}

double OboeAudioEngine::computeCents(double frequencyHz, double referenceA4) const {
    if (frequencyHz <= 0.0 || referenceA4 <= 0.0) return 0.0;
    double midiFloat = 69.0 + 12.0 * std::log2(frequencyHz / referenceA4);
    double nearest = std::round(midiFloat);
    double nearestFreq = referenceA4 * std::pow(2.0, (nearest - 69.0) / 12.0);
    return 1200.0 * std::log2(frequencyHz / nearestFreq);
}

// MARK: - 輸出路徑

void OboeAudioEngine::fillOutput(float* buffer, int32_t numFrames,
                                 int32_t channelCount) {
    if (probeActive_.load()) {
        // 探針信號：1 kHz 正弦、振幅階梯（0.02／0.25 每 200ms 交替），
        // 供輸入端包絡比對 AGC 泵動（見 runDspProbe）。
        int32_t sr = outputStream_ ? outputStream_->getSampleRate() : 48000;
        int64_t elapsedNs = nowNs() - probeStartNs_;
        int32_t block = static_cast<int32_t>(elapsedNs / 200'000'000);
        double amplitude = (block % 2 == 0) ? 0.02 : 0.25;
        double phaseIncrement = 2.0 * M_PI * 1000.0 / sr;
        for (int32_t i = 0; i < numFrames; ++i) {
            float v = static_cast<float>(amplitude * std::sin(probePhase_));
            probePhase_ += phaseIncrement;
            if (probePhase_ > 2.0 * M_PI) probePhase_ -= 2.0 * M_PI;
            for (int32_t ch = 0; ch < channelCount; ++ch) {
                buffer[i * channelCount + ch] = v;
            }
        }
        return;
    }
    OutputSourceCallback source;
    {
        std::lock_guard<std::mutex> lock(callbackMutex_);
        source = outputSource_;
    }
    if (source) {
        std::memset(buffer, 0, sizeof(float) * numFrames * channelCount);
        source(buffer, numFrames, channelCount);
        mixScheduledClicks(buffer, numFrames, channelCount);
        return;
    }
    // 預設源：推送佇列（SPSC），不足補零。
    int32_t write = outWriteFrame_.load(std::memory_order_acquire);
    int32_t read = outReadFrame_.load(std::memory_order_relaxed);
    int32_t available = write - read;
    int32_t toRead = std::min(available, numFrames);
    int32_t ch = outChannels_;
    for (int32_t i = 0; i < toRead; ++i) {
        int32_t slot = (read + i) % kOutQueueCapacityFrames;
        for (int32_t c = 0; c < channelCount; ++c) {
            int32_t srcCh = std::min(c, ch - 1);
            buffer[i * channelCount + c] = outQueue_[slot * ch + srcCh];
        }
    }
    for (int32_t i = toRead; i < numFrames; ++i) {
        for (int32_t c = 0; c < channelCount; ++c) {
            buffer[i * channelCount + c] = 0.0f;
        }
    }
    outReadFrame_.store(read + toRead, std::memory_order_release);
    mixScheduledClicks(buffer, numFrames, channelCount);
}

// MARK: - 節拍器樣本級排程（原生層補強批）

int32_t OboeAudioEngine::outputSampleRateHz() const {
    return outputStream_ ? outputStream_->getSampleRate() : 0;
}

bool OboeAudioEngine::scheduleOutputClick(const float* interleaved,
                                          int32_t numFrames,
                                          int32_t channelCount,
                                          int64_t atFrame) {
    if (!running_.load() || interleaved == nullptr || numFrames <= 0 ||
        channelCount <= 0) {
        return false;
    }
    ScheduledClick click;
    click.startFrame = atFrame;
    click.channels = channelCount;
    click.samples.assign(interleaved,
                         interleaved + numFrames * channelCount);
    std::lock_guard<std::mutex> lock(clickMutex_);
    pendingClicks_.push_back(std::move(click));
    return true;
}

void OboeAudioEngine::cancelOutputClicksAfter(int64_t frame) {
    {
        std::lock_guard<std::mutex> lock(clickMutex_);
        pendingClicks_.erase(
            std::remove_if(pendingClicks_.begin(), pendingClicks_.end(),
                           [frame](const ScheduledClick& c) {
                               return c.startFrame > frame;
                           }),
            pendingClicks_.end());
    }
    // 已搬入回調側的點擊經水位在下一回調起首清除。
    cancelClicksAfter_.store(frame, std::memory_order_release);
}

/// 在基礎渲染（自訂源／推送佇列）之上混入排程點擊。僅輸出回調
/// 線程呼叫；播放頭位置以 outputFramesRendered_（本回調起點值）
/// 為準，點擊按幀偏移精確落點——樣本級對齊（iOS scheduleBuffer
/// 樣本時間排程的等價物）。
void OboeAudioEngine::mixScheduledClicks(float* buffer, int32_t numFrames,
                                         int32_t channelCount) {
    {
        std::lock_guard<std::mutex> lock(clickMutex_);
        for (auto& click : pendingClicks_) {
            activeClicks_.push_back(std::move(click));
        }
        pendingClicks_.clear();
    }
    const int64_t cancelAfter =
        cancelClicksAfter_.exchange(INT64_MAX, std::memory_order_acq_rel);
    const int64_t pos = outputFramesRendered_;
    const int64_t end = pos + numFrames;

    auto it = activeClicks_.begin();
    while (it != activeClicks_.end()) {
        ScheduledClick& click = *it;
        const int64_t totalFrames =
            click.channels > 0
                ? static_cast<int64_t>(click.samples.size()) / click.channels
                : 0;
        const int64_t clickStart = click.startFrame;
        const int64_t clickEnd = clickStart + totalFrames;
        if (clickStart > cancelAfter || totalFrames <= 0) {
            it = activeClicks_.erase(it);  // 取消／空點擊：不計 dropped
            continue;
        }
        if (clickEnd <= pos) {
            // 整記已過：從未渲染過才計遲到丟棄。
            if (click.renderedFrames == 0) {
                droppedClicks_.fetch_add(1, std::memory_order_relaxed);
            }
            it = activeClicks_.erase(it);
            continue;
        }
        if (clickStart < end) {
            const int64_t srcBegin = std::max<int64_t>(0, pos - clickStart);
            const int64_t dstBegin = std::max<int64_t>(0, clickStart - pos);
            const int64_t count =
                std::min<int64_t>(numFrames - dstBegin, totalFrames - srcBegin);
            for (int64_t i = 0; i < count; ++i) {
                const int64_t srcFrame = srcBegin + i;
                const int64_t dstFrame = dstBegin + i;
                for (int32_t c = 0; c < channelCount; ++c) {
                    const int32_t srcCh = std::min(c, click.channels - 1);
                    buffer[dstFrame * channelCount + c] +=
                        click.samples[srcFrame * click.channels + srcCh];
                }
            }
            click.renderedFrames =
                static_cast<int32_t>(srcBegin + count);
            if (clickEnd <= end) {
                it = activeClicks_.erase(it);
                continue;
            }
        }
        ++it;
    }
}

int32_t OboeAudioEngine::pushOutputSamples(const float* samples, int32_t numFrames,
                                           int32_t channelCount) {
    if (!running_.load() || samples == nullptr || numFrames <= 0 ||
        channelCount <= 0) {
        return 0;
    }
    int32_t ch = outChannels_;
    int32_t write = outWriteFrame_.load(std::memory_order_relaxed);
    int32_t read = outReadFrame_.load(std::memory_order_acquire);
    int32_t freeFrames = kOutQueueCapacityFrames - (write - read);
    int32_t toWrite = std::min(freeFrames, numFrames);
    for (int32_t i = 0; i < toWrite; ++i) {
        int32_t slot = (write + i) % kOutQueueCapacityFrames;
        for (int32_t c = 0; c < ch; ++c) {
            int32_t srcCh = std::min(c, channelCount - 1);
            outQueue_[slot * ch + c] = samples[i * channelCount + srcCh];
        }
    }
    outWriteFrame_.store(write + toWrite, std::memory_order_release);
    return toWrite;
}

// MARK: - 流錯誤自愈（iOS 配置變更重建的等價物）

void OboeAudioEngine::onErrorAfterClose(oboe::AudioStream* stream,
                                        oboe::Result error) {
    (void)stream;
    if (stopping_.load() || !running_.load()) return;
    LOGE("stream error after close: %s", oboe::convertToText(error));
    if (error == oboe::Result::ErrorDisconnected) {
        fireEvent(EngineEvent::kStreamDisconnected, oboe::convertToText(error));
        maybeRebuild(error);
    } else {
        running_.store(false);
        fireEvent(EngineEvent::kStreamError, oboe::convertToText(error));
    }
}

void OboeAudioEngine::maybeRebuild(oboe::Result error) {
    std::lock_guard<std::mutex> lock(rebuildMutex_);
    // 0.75s 去抖：重建自身引發的斷開通知不觸發二次重建（iOS 同值）。
    if (nowNs() - lastStartNs_.load() < 750'000'000) return;
    closeStreams();
    if (openStreams(lastConfig_)) {
        lastStartNs_.store(nowNs());
        fireEvent(EngineEvent::kStreamsRebuilt, oboe::convertToText(error));
    } else {
        running_.store(false);
        fireEvent(EngineEvent::kStreamError, "rebuild failed");
    }
}

// MARK: - 診斷與 DSP 探針

AudioDiagnostics OboeAudioEngine::diagnostics() const {
    AudioDiagnostics diag;
    diag.running = running_.load();
    diag.usingOpenslFallback = false;
    diag.estimatedInputLatencyMs = estimatedInputLatencyMs_.load();
    if (inputStream_) {
        diag.sampleRateHz = inputStream_->getSampleRate();
        diag.inputBufferSizeFrames = inputStream_->getBufferSizeInFrames();
        diag.inputBufferCapacityFrames = inputStream_->getBufferCapacityInFrames();
        diag.framesPerBurst = inputStream_->getFramesPerBurst();
        diag.inputDeviceId = inputStream_->getDeviceId();
        diag.inputExclusiveSharing =
            inputStream_->getSharingMode() == oboe::SharingMode::Exclusive;
        auto xRun = inputStream_->getXRunCount();
        diag.xRunCount =
            (xRun.error() == oboe::Result::OK) ? xRun.value() : 0;
    }
    if (outputStream_) {
        diag.outputDeviceId = outputStream_->getDeviceId();
        diag.outputSampleRateHz = outputStream_->getSampleRate();
    }
    return diag;
}

DspManaged OboeAudioEngine::runDspProbe() {
    if (!running_.load() || !outputStream_) return DspManaged::kUnknown;
    {
        std::lock_guard<std::mutex> lock(probeMutex_);
        probeEnvelope_.clear();
        probeBlockSumSquares_ = 0.0;
        probeBlockFrames_ = 0;
        probeDone_ = false;
    }
    probePhase_ = 0.0;
    probeStartNs_ = nowNs();
    probeActive_.store(true);
    // 探針時長 2.4 秒（12 個 200ms 階梯塊、約 24 格包絡），等包絡
    // 攢夠或超時。本呼叫阻塞，僅許在背景線程（JNI 已註明）。
    {
        std::unique_lock<std::mutex> lock(probeMutex_);
        probeCv_.wait_for(lock, std::chrono::milliseconds(4000), [this] {
            return probeEnvelope_.size() >= 24 || !running_.load();
        });
    }
    probeActive_.store(false);

    std::vector<double> envelope;
    {
        std::lock_guard<std::mutex> lock(probeMutex_);
        envelope = probeEnvelope_;
    }
    // 判定（保守）：包絡格與階梯塊對齊（每塊 2 格）。證據不足——
    // 包絡太少、整體電平過低（耳機／遠離揚聲器，聲學回環不成立）
    // ——一律 kUnknown，不臆測。
    if (envelope.size() < 16) return DspManaged::kUnknown;
    double maxEnv = *std::max_element(envelope.begin(), envelope.end());
    if (maxEnv < 0.005) return DspManaged::kUnknown;
    // 奇偶塊（靜／響）包絡中位數比：前半 vs 後半。AGC 泵動的特徵是
    // 響塊被逐步壓低、靜響比隨時間向 1 收斂（壓縮比 >35%）。
    auto medianOf = [](std::vector<double> values) {
        if (values.empty()) return 0.0;
        std::nth_element(values.begin(), values.begin() + values.size() / 2,
                         values.end());
        return values[values.size() / 2];
    };
    std::vector<double> loudEarly, loudLate, quietEarly, quietLate;
    std::size_t half = envelope.size() / 2;
    for (std::size_t i = 0; i < envelope.size(); ++i) {
        // 每 2 格一塊，塊序與探針階梯同相位（塊 0 為靜 0.02）。
        bool loudBlock = ((i / 2) % 2) == 1;
        if (i < half) {
            (loudBlock ? loudEarly : quietEarly).push_back(envelope[i]);
        } else {
            (loudBlock ? loudLate : quietLate).push_back(envelope[i]);
        }
    }
    double qe = medianOf(quietEarly), ql = medianOf(quietLate);
    double le = medianOf(loudEarly), ll = medianOf(loudLate);
    if (qe <= 0.0 || ql <= 0.0 || le <= 0.0 || ll <= 0.0) {
        return DspManaged::kUnknown;
    }
    double ratioEarly = le / qe;
    double ratioLate = ll / ql;
    if (ratioEarly < 2.0) return DspManaged::kUnknown;  // 階梯未被拾音分辨
    double compression = ratioLate / ratioEarly;
    if (compression < 0.65) return DspManaged::kManaged;
    if (compression > 0.8 && compression < 1.25) return DspManaged::kDisableable;
    return DspManaged::kUnknown;
}

}  // namespace acoustic
