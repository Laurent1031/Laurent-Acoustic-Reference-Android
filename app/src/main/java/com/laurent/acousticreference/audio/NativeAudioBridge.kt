package com.laurent.acousticreference.audio

import java.io.Closeable

/**
 * 一幀檢測結果（JNI 回調的 Kotlin 形）。
 *
 * [frequencyHz] 為 0 表示本幀被回絕（與 iOS `PitchDetection.frequency == null`
 * 對應）；[rejectedByGate] 區分回絕原因（噪聲門 vs 清晰度不足）。
 * [cents] 為原生側以當前 A4 對最近音計算的即時值——平滑與目標音判準
 * （鎖定音／移調）在 Kotlin 平滑層（規格書 §2 #4），不以此即時值直接顯示。
 */
data class PitchResult(
    val frequencyHz: Double,
    val cents: Double,
    val clarity: Double,
    val rmsDbFs: Double,
    val peak: Double,
    val rejectedByGate: Boolean,
    val timestampNs: Long,
    /** 窗相位解調是否有效（頻閃真追蹤器輸入，原生層補強批新增）。 */
    val hasWindowPhase: Boolean = false,
    /** 窗中心相位（弧度，[−π, π]，Hann heterodyne 解調＋中心校正）。 */
    val windowPhase: Double = 0.0,
    /** 解調相干性 0…1（純音 = 1）。 */
    val coherence: Double = 0.0,
    /** 本窗距上窗的實際新樣本數（相位差分時間基準，同 iOS hop）。 */
    val hopSamples: Int = 0,
    val samplePosition: Long = 0,
    val streamGeneration: Long = 0,
    val sampleRateHz: Int = 0,
    val windowSize: Int = 0,
) {
    val hasFrequency: Boolean get() = frequencyHz > 0.0
}

/** 引擎事件碼，與 C++ `acoustic::EngineEvent` 序數一致。 */
enum class EngineEvent(val code: Int) {
    STREAM_DISCONNECTED(0),
    STREAM_ERROR(1),
    STREAMS_REBUILT(2),
    ;

    companion object {
        fun fromCode(code: Int): EngineEvent =
            entries.firstOrNull { it.code == code } ?: STREAM_ERROR
    }
}

/** 輸入音源偏好，序數與 C++ `acoustic::InputSourcePref` 一致。 */
enum class InputSourcePref {
    UNPROCESSED,
    VOICE_RECOGNITION,
    GENERIC,
}

/** DSP 托管檢測結論，序數與 C++ `acoustic::DspManaged` 一致（規格書 §4.3）。 */
enum class DspManaged {
    UNKNOWN,
    DISABLEABLE,
    MANAGED,
    ;

    companion object {
        fun fromOrdinal(ordinal: Int): DspManaged =
            entries.getOrElse(ordinal) { UNKNOWN }
    }
}

/**
 * 設備檔案音頻欄位下發到原生側的入參包（原始值形，避免 audio 包
 * 反向依賴 platform 包的 DeviceProfile；映射在 platform 層完成）。
 */
data class AudioTuningParams(
    /** 緩衝幀數覆寫；0 = 引擎按 framesPerBurst×2 調諧。 */
    val bufferFrames: Int = 0,
    val inputSourceStart: InputSourcePref = InputSourcePref.UNPROCESSED,
    val forceOpenslFallback: Boolean = false,
)

/**
 * 原生監聽器。JNI 側以方法簽名
 * `onPitchResult(DDDDDZJZDDIJJII)V`／`onEngineEvent(ILjava/lang/String;)V`
 * 查找，改名或改簽名必須同步 jni_bridge.cpp。
 *
 * 回調在分析線程上到達（比照 iOS onReading 在分析佇列呼叫的紀律），
 * 實作方自行跳回主線程，不得在回調內阻塞。
 */
interface NativeResultListener {
    fun onPitchResult(
        frequencyHz: Double,
        cents: Double,
        clarity: Double,
        rmsDbFs: Double,
        peak: Double,
        rejectedByGate: Boolean,
        timestampNs: Long,
        /** 窗相位解調（頻閃真追蹤器）：有效旗標／窗中心相位／相干性／本窗 hop。 */
        hasWindowPhase: Boolean,
        windowPhase: Double,
        coherence: Double,
        hopSamples: Int,
        samplePosition: Long,
        streamGeneration: Long,
        sampleRateHz: Int,
        windowSize: Int,
    )

    fun onEngineEvent(eventCode: Int, message: String)
}

/**
 * JNI 橋：持有原生 Bridge 指標，封裝啟停、參數下發、檢測結果回調。
 * 非線程安全（除回調外），由 [TunerAudioEngine] 在主線程串行使用。
 */
class NativeAudioBridge : Closeable {

    private var handle: Long = nativeCreate()

    fun setListener(listener: NativeResultListener?) {
        if (handle != 0L) nativeSetListener(handle, listener)
    }

    fun applyAudioProfile(params: AudioTuningParams) {
        if (handle == 0L) return
        nativeApplyAudioProfile(
            handle,
            params.bufferFrames,
            params.inputSourceStart.ordinal,
            params.forceOpenslFallback,
        )
    }

    fun setDetectionParams(
        minFrequencyHz: Double,
        maxFrequencyHz: Double,
        rmsGate: Double,
        referenceA4: Double,
    ) {
        if (handle == 0L) return
        nativeSetDetectionParams(handle, minFrequencyHz, maxFrequencyHz, rmsGate, referenceA4)
    }

    fun setAnalysisWindow(windowSize: Int) {
        if (handle != 0L) nativeSetAnalysisWindow(handle, windowSize)
    }

    fun start(): Boolean = handle != 0L && nativeStart(handle)

    fun stop() {
        if (handle != 0L) nativeStop(handle)
    }

    fun isRunning(): Boolean = handle != 0L && nativeIsRunning(handle)

    fun sampleRateHz(): Int = if (handle != 0L) nativeGetSampleRate(handle) else 0

    fun bufferSizeFrames(): Int = if (handle != 0L) nativeGetBufferSizeFrames(handle) else 0

    fun estimatedInputLatencyMs(): Double =
        if (handle != 0L) nativeGetEstimatedInputLatencyMs(handle) else -1.0

    /** DSP 托管檢測：阻塞約 2–4 秒，只許在背景線程呼叫。 */
    fun runDspProbe(): DspManaged =
        if (handle != 0L) {
            DspManaged.fromOrdinal(nativeRunDspProbe(handle))
        } else {
            DspManaged.UNKNOWN
        }

    /** 向輸出佇列推送樣本（Drone／點擊的過渡通道）；回傳實際接收幀數。 */
    fun pushOutputSamples(samples: FloatArray, channelCount: Int): Int =
        if (handle != 0L) nativePushOutputSamples(handle, samples, channelCount) else 0

    // --- 節拍器樣本級排程（原生層補強批） ---

    /** 輸出播放頭（輸出回調已渲染累計幀數）；不支援／未建引擎時 -1。 */
    fun outputPlayheadFrames(): Long =
        if (handle != 0L) nativeGetOutputPlayheadFrames(handle) else -1L

    /** 輸出流實際採樣率；無輸出流時 0。 */
    fun outputSampleRateHz(): Int =
        if (handle != 0L) nativeGetOutputSampleRate(handle) else 0

    /** 把一記點擊（交錯 float）排在播放頭幀 [atFrame] 樣本級混入；回傳是否受理。 */
    fun scheduleOutputClick(samples: FloatArray, channelCount: Int, atFrame: Long): Boolean =
        handle != 0L && nativeScheduleOutputClick(handle, samples, channelCount, atFrame)

    /** 取消起始幀 > [frame] 的未渲染點擊。 */
    fun cancelOutputClicksAfter(frame: Long) {
        if (handle != 0L) nativeCancelOutputClicksAfter(handle, frame)
    }

    /** 整記錯過的排程點擊累計數（診斷）。 */
    fun droppedOutputClicks(): Long =
        if (handle != 0L) nativeGetDroppedOutputClicks(handle) else 0L

    override fun close() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeSetListener(handle: Long, listener: NativeResultListener?)
    private external fun nativeApplyAudioProfile(
        handle: Long,
        bufferFrames: Int,
        inputSourceStart: Int,
        forceOpenslFallback: Boolean,
    )
    private external fun nativeSetDetectionParams(
        handle: Long,
        minFrequencyHz: Double,
        maxFrequencyHz: Double,
        rmsGate: Double,
        referenceA4: Double,
    )
    private external fun nativeSetAnalysisWindow(handle: Long, windowSize: Int)
    private external fun nativeStart(handle: Long): Boolean
    private external fun nativeStop(handle: Long)
    private external fun nativeIsRunning(handle: Long): Boolean
    private external fun nativeGetSampleRate(handle: Long): Int
    private external fun nativeGetBufferSizeFrames(handle: Long): Int
    private external fun nativeGetEstimatedInputLatencyMs(handle: Long): Double
    private external fun nativeRunDspProbe(handle: Long): Int
    private external fun nativePushOutputSamples(
        handle: Long,
        samples: FloatArray,
        channelCount: Int,
    ): Int
    private external fun nativeGetOutputPlayheadFrames(handle: Long): Long
    private external fun nativeGetOutputSampleRate(handle: Long): Int
    private external fun nativeScheduleOutputClick(
        handle: Long,
        samples: FloatArray,
        channelCount: Int,
        atFrame: Long,
    ): Boolean
    private external fun nativeCancelOutputClicksAfter(handle: Long, frame: Long)
    private external fun nativeGetDroppedOutputClicks(handle: Long): Long

    companion object {
        init {
            System.loadLibrary("acoustic_core")
        }
    }
}
