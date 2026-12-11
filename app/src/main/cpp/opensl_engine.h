// opensl_engine.h — OpenSL ES 回退路徑的結構骨架（規格書 §4.3／§5）。
//
// 本輪只立結構與開關，不做完整實作：設備檔案 audioBackendFallback
// （§6.1）強制、或 AAudio 驅動異常機型命中時，createAudioEngine
// 回傳本骨架。骨架的 start() 明確回傳 false 並經事件回調報
// kStreamError("opensl backend not implemented")——寧可明示不可用，
// 不靜默假裝在跑（比照規格書「不靜默接受」的口徑）。完整實作
// （SLAndroidSimpleBufferQueue + 引擎/對象生命週期）留待真機矩陣
// 命中回退機型時按同一 IAudioEngine 接口補入，接口不需再變。
#pragma once

#include "audio_engine.h"

namespace acoustic {

class OpenSlEngineStub : public IAudioEngine {
public:
    bool start(const AudioEngineConfig& /*config*/) override {
        if (eventCallback_) {
            eventCallback_(EngineEvent::kStreamError,
                           "opensl backend not implemented");
        }
        return false;
    }
    void stop() override {}
    bool isRunning() const override { return false; }
    void setDetectionParams(const PitchCoreConfig& /*config*/,
                            double /*referenceA4*/) override {}
    void setAnalysisWindow(int32_t /*windowSize*/) override {}
    void setResultCallback(PitchResultCallback /*callback*/) override {}
    void setEventCallback(EngineEventCallback callback) override {
        eventCallback_ = std::move(callback);
    }
    void setOutputSource(OutputSourceCallback /*source*/) override {}
    int32_t pushOutputSamples(const float* /*samples*/, int32_t /*numFrames*/,
                              int32_t /*channelCount*/) override {
        return 0;
    }
    AudioDiagnostics diagnostics() const override {
        AudioDiagnostics diag;
        diag.usingOpenslFallback = true;
        return diag;
    }
    DspManaged runDspProbe() override { return DspManaged::kUnknown; }

private:
    EngineEventCallback eventCallback_;
};

}  // namespace acoustic
