// jni_bridge.cpp — Kotlin ↔ C++ 橋（規格書 §4.2／§4.3 的 JNI 邊界）。
//
// 對應 Kotlin 類：com.laurent.acousticreference.audio.NativeAudioBridge
// 監聽器接口：com.laurent.acousticreference.audio.NativeResultListener
//   onPitchResult(frequencyHz, cents, clarity, rmsDbFs, peak,
//                 rejectedByGate, timestampNs,
//                 hasWindowPhase, windowPhaseRad, windowCoherence,
//                 hopSamples)
//   onEngineEvent(eventCode, message)
// 結果回調在分析線程上發出（比照 iOS onReading 在分析佇列呼叫的
// 紀律），Kotlin 側負責跳回主線程／StateFlow。
//
// 線程附著：分析線程首次回調時 AttachCurrentThread 並以 thread_local
// 標記，該線程與引擎同生命週期，進程退出時由 JVM 自動回收附著。
#include <jni.h>

#include <memory>
#include <mutex>

#include <android/log.h>

#include "audio_engine.h"

#define LOG_TAG "AcousticJNI"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

JavaVM* gVm = nullptr;

struct Bridge {
    acoustic::AudioEngineConfig engineConfig;
    acoustic::PitchCoreConfig coreConfig;
    double referenceA4 = 442.0;
    int32_t analysisWindow = 8192;
    std::unique_ptr<acoustic::IAudioEngine> engine;
    jobject listener = nullptr;  // global ref
    jmethodID onPitchResult = nullptr;
    jmethodID onEngineEvent = nullptr;
    std::mutex mutex;
};

Bridge* fromHandle(jlong handle) {
    return reinterpret_cast<Bridge*>(handle);
}

JNIEnv* getEnv(bool* didAttach) {
    *didAttach = false;
    if (gVm == nullptr) return nullptr;
    JNIEnv* env = nullptr;
    jint status = gVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (status == JNI_EDETACHED) {
        if (gVm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
            *didAttach = true;
        } else {
            return nullptr;
        }
    }
    return env;
}

/// 在任意引擎回調線程上把結果送進 Kotlin 監聽器。
void postPitchResult(Bridge* bridge, const acoustic::PitchFrame& frame) {
    // Native audio workers are attached once and must detach before pthread exit.
    struct ThreadAttachment {
        JavaVM* vm = nullptr;
        ~ThreadAttachment() { if (vm) vm->DetachCurrentThread(); }
    };
    thread_local ThreadAttachment attachment;
    bool didAttach = false;
    JNIEnv* env = getEnv(&didAttach);
    if (!env) return;
    if (didAttach) attachment.vm = gVm;
    jobject listener;
    jmethodID method;
    {
        std::lock_guard<std::mutex> lock(bridge->mutex);
        method = bridge->onPitchResult;
        if (!method || !bridge->listener) return;
        listener = env->NewLocalRef(bridge->listener);
    }
    if (!listener) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    env->CallVoidMethod(listener, method,
                        static_cast<jdouble>(frame.frequencyHz),
                        static_cast<jdouble>(frame.cents),
                        static_cast<jdouble>(frame.clarity),
                        static_cast<jdouble>(frame.rmsDbFs),
                        static_cast<jdouble>(frame.peak),
                        static_cast<jboolean>(frame.rejectedByGate),
                        static_cast<jlong>(frame.timestampNs),
                        static_cast<jboolean>(frame.hasWindowPhase),
                        static_cast<jdouble>(frame.windowPhaseRad),
                        static_cast<jdouble>(frame.windowCoherence),
                        static_cast<jint>(frame.hopSamples),
                        static_cast<jlong>(frame.samplePosition),
                        static_cast<jlong>(frame.streamGeneration),
                        static_cast<jint>(frame.sampleRateHz),
                        static_cast<jint>(frame.windowSize));
    env->DeleteLocalRef(listener);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void postEngineEvent(Bridge* bridge, acoustic::EngineEvent event,
                     const char* message) {
    jobject listener;
    jmethodID method;
    {
        std::lock_guard<std::mutex> lock(bridge->mutex);
        listener = bridge->listener;
        method = bridge->onEngineEvent;
    }
    if (listener == nullptr || method == nullptr) return;
    bool didAttach = false;
    JNIEnv* env = getEnv(&didAttach);
    if (env == nullptr) return;
    jstring text = env->NewStringUTF(message != nullptr ? message : "");
    env->CallVoidMethod(listener, method, static_cast<jint>(event), text);
    env->DeleteLocalRef(text);
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (didAttach) gVm->DetachCurrentThread();
}

void wireCallbacks(Bridge* bridge) {
    bridge->engine->setResultCallback(
        [bridge](const acoustic::PitchFrame& frame) {
            postPitchResult(bridge, frame);
        });
    bridge->engine->setEventCallback(
        [bridge](acoustic::EngineEvent event, const char* message) {
            postEngineEvent(bridge, event, message);
        });
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    gVm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jlong JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeCreate(
    JNIEnv* /*env*/, jobject /*thiz*/) {
    return reinterpret_cast<jlong>(new Bridge());
}

JNIEXPORT void JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeDestroy(
    JNIEnv* env, jobject /*thiz*/, jlong handle) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr) return;
    if (bridge->engine) bridge->engine->stop();
    if (bridge->listener != nullptr) {
        env->DeleteGlobalRef(bridge->listener);
        bridge->listener = nullptr;
    }
    delete bridge;
}

JNIEXPORT void JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeSetListener(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jobject listener) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr) return;
    std::lock_guard<std::mutex> lock(bridge->mutex);
    if (bridge->listener != nullptr) {
        env->DeleteGlobalRef(bridge->listener);
        bridge->listener = nullptr;
        bridge->onPitchResult = nullptr;
        bridge->onEngineEvent = nullptr;
    }
    if (listener != nullptr) {
        bridge->listener = env->NewGlobalRef(listener);
        jclass clazz = env->GetObjectClass(listener);
        bridge->onPitchResult = env->GetMethodID(
            clazz, "onPitchResult", "(DDDDDZJZDDIJJII)V");
        bridge->onEngineEvent = env->GetMethodID(
            clazz, "onEngineEvent", "(ILjava/lang/String;)V");
        env->DeleteLocalRef(clazz);
        if (bridge->onPitchResult == nullptr || bridge->onEngineEvent == nullptr) {
            LOGE("listener method lookup failed");
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
    }
}

/// 設備檔案音頻欄位下發（啟動前呼叫；運行中呼叫只更新入參，
/// 下次 start 生效——流參數不在運行中途重開，比照 iOS 型態切換
/// 只發生在組成邊界的原則）。
JNIEXPORT void JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeApplyAudioProfile(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle, jint bufferFrames,
    jint inputSourceStart, jboolean forceOpenslFallback) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr) return;
    bridge->engineConfig.preferredBufferFrames = bufferFrames;
    bridge->engineConfig.inputSourceStart =
        static_cast<acoustic::InputSourcePref>(inputSourceStart);
    bridge->engineConfig.forceOpenslFallback = forceOpenslFallback == JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeSetDetectionParams(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle, jdouble minFrequencyHz,
    jdouble maxFrequencyHz, jdouble rmsGate, jdouble referenceA4) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr) return;
    bridge->coreConfig.minFrequencyHz = minFrequencyHz;
    bridge->coreConfig.maxFrequencyHz = maxFrequencyHz;
    bridge->coreConfig.rmsGate = rmsGate;
    bridge->referenceA4 = referenceA4;
    if (bridge->engine) {
        // 採樣率以流實際值回填（協商結果，非請求值）。
        acoustic::AudioDiagnostics diag = bridge->engine->diagnostics();
        if (diag.sampleRateHz > 0) {
            bridge->coreConfig.sampleRateHz = diag.sampleRateHz;
        }
        bridge->engine->setDetectionParams(bridge->coreConfig, referenceA4);
    }
}

JNIEXPORT void JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeSetAnalysisWindow(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle, jint windowSize) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr) return;
    bridge->analysisWindow = windowSize;
    if (bridge->engine) bridge->engine->setAnalysisWindow(windowSize);
}

JNIEXPORT jboolean JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeStart(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr) return JNI_FALSE;
    if (!bridge->engine) {
        bridge->engine = acoustic::createAudioEngine(bridge->engineConfig);
        wireCallbacks(bridge);
    }
    bridge->engine->setAnalysisWindow(bridge->analysisWindow);
    bool ok = bridge->engine->start(bridge->engineConfig);
    if (ok) {
        acoustic::AudioDiagnostics diag = bridge->engine->diagnostics();
        if (diag.sampleRateHz > 0) {
            bridge->coreConfig.sampleRateHz = diag.sampleRateHz;
        }
        bridge->engine->setDetectionParams(bridge->coreConfig,
                                          bridge->referenceA4);
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeStop(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine) return;
    bridge->engine->stop();
}

JNIEXPORT jboolean JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeIsRunning(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine) return JNI_FALSE;
    return bridge->engine->isRunning() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeGetSampleRate(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine) return 0;
    return bridge->engine->diagnostics().sampleRateHz;
}

JNIEXPORT jint JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeGetBufferSizeFrames(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine) return 0;
    return bridge->engine->diagnostics().inputBufferSizeFrames;
}

JNIEXPORT jdouble JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeGetEstimatedInputLatencyMs(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine) return -1.0;
    return bridge->engine->diagnostics().estimatedInputLatencyMs;
}

/// DSP 托管檢測：阻塞約 2–4 秒，只許在背景線程呼叫。
/// 回傳 DspManaged 序數（0 未知／1 可關／2 托管）。
JNIEXPORT jint JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeRunDspProbe(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine) return 0;
    return static_cast<jint>(bridge->engine->runDspProbe());
}

JNIEXPORT jint JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativePushOutputSamples(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jfloatArray samples,
    jint channelCount) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine || samples == nullptr) return 0;
    jsize length = env->GetArrayLength(samples);
    if (length <= 0 || channelCount <= 0) return 0;
    jfloat* data = env->GetFloatArrayElements(samples, nullptr);
    if (data == nullptr) return 0;
    int32_t frames = static_cast<int32_t>(length / channelCount);
    int32_t accepted =
        bridge->engine->pushOutputSamples(data, frames, channelCount);
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    return accepted;
}

// --- 節拍器樣本級排程（原生層補強批）：播放頭查詢與回調內排程 ---

/// 輸出播放頭（輸出回調已渲染累計幀數）；引擎不支援／未建時 -1。
JNIEXPORT jlong JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeGetOutputPlayheadFrames(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine) return -1;
    return static_cast<jlong>(bridge->engine->outputPlayheadFrames());
}

JNIEXPORT jint JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeGetOutputSampleRate(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine) return 0;
    return bridge->engine->outputSampleRateHz();
}

/// 把一記點擊排在播放頭幀 atFrame（樣本級）；回傳是否受理。
JNIEXPORT jboolean JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeScheduleOutputClick(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jfloatArray samples,
    jint channelCount, jlong atFrame) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine || samples == nullptr) {
        return JNI_FALSE;
    }
    jsize length = env->GetArrayLength(samples);
    if (length <= 0 || channelCount <= 0) return JNI_FALSE;
    jfloat* data = env->GetFloatArrayElements(samples, nullptr);
    if (data == nullptr) return JNI_FALSE;
    int32_t frames = static_cast<int32_t>(length / channelCount);
    bool ok = bridge->engine->scheduleOutputClick(
        data, frames, channelCount, static_cast<int64_t>(atFrame));
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeCancelOutputClicksAfter(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle, jlong frame) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine) return;
    bridge->engine->cancelOutputClicksAfter(static_cast<int64_t>(frame));
}

/// 整記錯過的排程點擊累計數（診斷）。
JNIEXPORT jlong JNICALL
Java_com_laurent_acousticreference_audio_NativeAudioBridge_nativeGetDroppedOutputClicks(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    Bridge* bridge = fromHandle(handle);
    if (bridge == nullptr || !bridge->engine) return 0;
    return static_cast<jlong>(bridge->engine->droppedOutputClicks());
}

}  // extern "C"
