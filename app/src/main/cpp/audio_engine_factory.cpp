// audio_engine_factory.cpp — 引擎裁決點（規格書 §4.3 回退規則）。
#include "audio_engine.h"
#include "oboe_engine.h"
#include "opensl_engine.h"

namespace acoustic {

std::unique_ptr<IAudioEngine> createAudioEngine(const AudioEngineConfig& config) {
    if (config.forceOpenslFallback) {
        return std::make_unique<OpenSlEngineStub>();
    }
    return std::make_unique<OboeAudioEngine>();
}

}  // namespace acoustic
