// audio_engine.h — 平台音頻引擎接口（Oboe 實作見 oboe_engine.h，
// OpenSL ES 回退骨架見 opensl_engine.h）。
//
// 線程／數據流模型與 iOS EngineCore 等價（AudioEngine.swift 對照）：
//   輸入回調（音訊線程）→ 環形緩衝 16384 → 每 ≥512 新樣本取最新一窗
//   → 單一分析線程跑檢測核心 → 結果回調（分析線程上發出，接收方
//   自行跳回主線程，比照 iOS onReading 的紀律）。
// 分析未跟上時丟棄新快照（丟幀換不積壓），hop 仍涵蓋被丟棄的跨度，
// 頻閃相位差分的時間基準不失真——與 iOS ingest 的語義逐字對應。
#pragma once

#include <cstdint>
#include <functional>
#include <memory>

#include "pitch_core.h"

namespace acoustic {

/// 輸入音源偏好（設備檔案 inputSourceChain 的元素）。對應 AAudio/Oboe
/// InputPreset：未處理音源優先（關閉系統 AGC／降噪的唯一正規途徑），
/// 不可用時依鏈回退。
enum class InputSourcePref : int32_t {
    kUnprocessed = 0,
    kVoiceRecognition = 1,
    kGeneric = 2,
};

/// DSP 托管檢測結論（規格書 §4.3／§6.1 dspManaged）。
enum class DspManaged : int32_t {
    kUnknown = 0,      ///< 未檢測或證據不足
    kDisableable = 1,  ///< 未處理音源生效，系統未改增益
    kManaged = 2,      ///< 檢測到 AGC／降噪在改增益且關不掉
};

/// 引擎啟動配置：設備檔案音頻欄位在此落值（規格書 §6.2）。
struct AudioEngineConfig {
    /// 緩衝幀數覆寫；0 = 由引擎按 framesPerBurst×2 調諧（Oboe 慣例）。
    int32_t preferredBufferFrames = 0;
    /// 音源優先鏈起點（鏈的後續回退順序固定為 Unprocessed→
    /// VoiceRecognition→Generic，自起點開始嘗試）。
    InputSourcePref inputSourceStart = InputSourcePref::kUnprocessed;
    /// 設備檔案 audioBackendFallback：true 時不用本引擎、改走
    /// OpenSL ES 骨架（由 createAudioEngine 裁決，本結構只承載入參）。
    bool forceOpenslFallback = false;
};

/// 一幀分析結果（引擎向上交付的單位）。檢測欄位來自核心
/// PitchDetectionResult；cents 由引擎以當前 A4 對最近音計算
/// （即時值，平滑與目標音判準在 Kotlin 平滑層，規格書 §2 #4）。
struct PitchFrame {
    bool hasFrequency = false;
    double frequencyHz = 0.0;
    /// 相對最近音的音分偏差（以 referenceA4 換算）；無頻率時 0。
    double cents = 0.0;
    double clarity = 0.0;
    /// 置中訊號 RMS（線性）與 dBFS（20·log10(rms)，下限 -120）。
    double rms = 0.0;
    double rmsDbFs = -120.0;
    double peak = 0.0;
    bool rejectedByGate = false;
    /// 本窗距上窗的實際新樣本數（頻閃相位差分時間基準，同 iOS hop）。
    int32_t hopSamples = 0;
    int64_t samplePosition = 0;
    int64_t streamGeneration = 0;
    int32_t sampleRateHz = 0;
    int32_t windowSize = 0;
    /// 分析完成時刻（CLOCK_MONOTONIC，奈秒）。
    int64_t timestampNs = 0;
    /// 窗相位解調（頻閃真追蹤器輸入，原生層補強批新增）：引擎在
    /// detect 後以量測頻率對同一窗解調（IPitchCore
    /// ::demodulateWindow）。hasFrequency 為 false 時恆無效。
    bool hasWindowPhase = false;
    /// 窗中心相位（弧度，[−π, π]）。
    double windowPhaseRad = 0.0;
    /// 解調相干性 0…1。
    double windowCoherence = 0.0;
};

/// 引擎診斷快照（診斷模式與設備檔案自校準的數據來源）。
struct AudioDiagnostics {
    bool running = false;
    bool usingOpenslFallback = false;
    /// 實際生效的流參數（協商結果，非請求值——比照 iOS
    /// EngineDiagnostics 以系統實際值為準的原則）。
    int32_t sampleRateHz = 0;
    int32_t inputBufferSizeFrames = 0;
    int32_t inputBufferCapacityFrames = 0;
    int32_t framesPerBurst = 0;
    int32_t inputDeviceId = 0;
    int32_t outputDeviceId = 0;
    bool inputExclusiveSharing = false;
    /// 輸入延遲估算（毫秒）：以流時間戳的幀位置與回調已交付幀數
    /// 之差換算（規格書 §6.3 時間戳差法）；不可得時 -1。
    double estimatedInputLatencyMs = -1.0;
    int32_t xRunCount = 0;
    /// 輸出流實際採樣率（協商結果；節拍器原生時鐘的速率來源，
    /// 原生層補強批新增）。無輸出流時 0。
    int32_t outputSampleRateHz = 0;
};

/// 引擎事件（路由斷開等自愈觸發點，向上通知 Kotlin 會話層裁決）。
enum class EngineEvent : int32_t {
    /// 輸入或輸出流被系統斷開（設備切換），引擎已嘗試內部重建。
    kStreamDisconnected = 0,
    /// 流錯誤且內部重建失敗，引擎已停；message 帶錯誤文本。
    kStreamError = 1,
    /// 內部重建成功（診斷用）。
    kStreamsRebuilt = 2,
};

using PitchResultCallback = std::function<void(const PitchFrame&)>;
using EngineEventCallback = std::function<void(EngineEvent, const char* message)>;
/// 輸出採樣源（拉取模型）：Drone／節拍點擊將來在此接入。
/// 須在音訊線程即時返回、不得阻塞或分配。buffer 為交錯 float，
/// 幀數 numFrames、聲道數 channelCount；寫入不足部分須補零。
using OutputSourceCallback =
    std::function<void(float* buffer, int32_t numFrames, int32_t channelCount)>;

class IAudioEngine {
public:
    virtual ~IAudioEngine() = default;

    /// 啟動輸入＋輸出雙流。回傳 false 表示開流失敗（原因經事件回調
    /// 或 diagnostics 呈現），呼叫方不得假定任何流存活。
    virtual bool start(const AudioEngineConfig& config) = 0;
    virtual void stop() = 0;
    virtual bool isRunning() const = 0;

    /// 檢測參數下發（執行緒安全，下一窗生效；對應 iOS
    /// EngineCore.update 的鎖內快照語義）。
    virtual void setDetectionParams(const PitchCoreConfig& config, double referenceA4) = 0;
    /// 分析窗大小（4096／8192／16384，由音域決定）。
    virtual void setAnalysisWindow(int32_t windowSize) = 0;

    virtual void setResultCallback(PitchResultCallback callback) = 0;
    virtual void setEventCallback(EngineEventCallback callback) = 0;
    /// 註冊輸出採樣源；nullptr 恢復為「JNI 推送佇列＋靜音」預設源。
    virtual void setOutputSource(OutputSourceCallback source) = 0;
    /// 向輸出佇列推送樣本（Kotlin 側生成的 Drone／點擊的過渡通道，
    /// 交錯 float）；佇列滿時丟棄最舊樣本並回傳實際接收幀數。
    virtual int32_t pushOutputSamples(const float* samples, int32_t numFrames,
                                      int32_t channelCount) = 0;

    // --- 節拍器樣本級排程（原生層補強批新增；預設不支援，Oboe
    // 引擎覆寫。語義對照 iOS MetronomeEngine 的 AVAudioPlayerNode
    // 樣本時間排程：播放頭與排程同屬「輸出回調已渲染幀」時鐘域，
    // 點擊在回調內按幀偏移精確混入，樣本級對齊。） ---

    /// 輸出播放頭：自引擎 start 起輸出回調已渲染的累計幀數
    /// （單調遞增；流重建不重置——回調域連續，排程時間線不因
    /// 重建跳變）。不支援／未運行時回 -1。
    virtual int64_t outputPlayheadFrames() const { return -1; }
    /// 輸出流實際採樣率；不支援／無輸出流時 0。
    virtual int32_t outputSampleRateHz() const { return 0; }
    /// 把一記點擊（交錯 float）排在播放頭幀 atFrame 處由輸出
    /// 回調混入。atFrame 已過時於下一回調立即渲染（遲到計入
    /// droppedOutputClicks 的僅為整記錯過者）。回傳是否受理。
    virtual bool scheduleOutputClick(const float* /*interleaved*/,
                                     int32_t /*numFrames*/,
                                     int32_t /*channelCount*/,
                                     int64_t /*atFrame*/) {
        return false;
    }
    /// 取消起始幀 > frame 的未渲染點擊（停機／重排用）。
    virtual void cancelOutputClicksAfter(int64_t /*frame*/) {}
    /// 整記錯過（排程幀已過且未及渲染）的點擊累計數（診斷）。
    virtual int64_t droppedOutputClicks() const { return 0; }

    virtual AudioDiagnostics diagnostics() const = 0;

    /// DSP 托管檢測（規格書 §4.3／§6.3 第 2 步）：雙流運行中執行，
    /// 阻塞呼叫（約 2 秒），只許在非音訊、非主線程呼叫。證據不足
    /// 回 kUnknown，不臆測（見 oboe_engine.cpp 實作註記）。
    virtual DspManaged runDspProbe() = 0;
};

/// 引擎工廠：config.forceOpenslFallback 或 AAudio 不可用（API<26，
/// 本專案 minSdk 29 恆不觸發，留作設備檔案強制回退的裁決點）時
/// 回傳 OpenSL ES 骨架實例，其餘回傳 Oboe 實例。
std::unique_ptr<IAudioEngine> createAudioEngine(const AudioEngineConfig& config);

}  // namespace acoustic
