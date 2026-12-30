package com.laurent.acousticreference.audio

import com.laurent.acousticreference.data.DampingProfile
import com.laurent.acousticreference.feature.tuner.PitchReading
import com.laurent.acousticreference.feature.tuner.PitchSource
import com.laurent.acousticreference.feature.tuner.Temperament
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.pow

/**
 * 真實音高數據源：TunerAudioEngine（JNI／MPM）→ [PitchSmoother]
 * → PitchReading。整合批（2026-12-10）落地，取代 FakePitchSource
 * 成為 TunerViewModel 的默認數據源（Fake 保留供預覽／測試，組裝
 * 根以開關切換）。
 *
 * 平滑鏈：原生 PitchResult 只提供原始頻率——顯示音分一律經
 * PitchSmoother 移植版產生（中位數＋EMA/snap＋臨界阻尼 spring），
 * 原生側的即時 cents 欄位不直接顯示（NativeAudioBridge 註解同旨）。
 * 顯示頻率取平滑後頻率（iOS 顯示口徑：smoothedFrequency 0.1 Hz）。
 *
 * 【頻閃追蹤器】原生層補強批（2026-12-10）已改接真追蹤器：
 * C++ 核心逐幀輸出 Hann heterodyne 解調的窗中心相位與相干性
 * （PitchResult.windowPhase／coherence／hopSamples，核心接口
 * IPitchCore.demodulateWindow），本類把每幀交 [StrobePhaseTracker]
 * （iOS 同名類的逐段移植：相位差分＋期望解纏繞、守衛重錨、
 * EMA 0.35、無訊號凍結衰減），整合批時期的合成錨點已移除。
 * 以原生窗結束位置差分，涵蓋 StateFlow 合併的中間幀。
 * 同一窗的實際流採樣率同時用於檢測與相位追蹤。
 *
 * 引擎租約：start 取得 SharedAudioEngine 租約、stop 釋放（與節
 * 拍器／Drone 共用引擎時互不誤殺）。引擎 start 失敗時 isRunning
 * 保持 false、readings 保持 null（失敗經 engine.state 的 Error
 * 呈現，不靜默假裝運行）。
 */
class EnginePitchSource(
    private val shared: SharedAudioEngine,
    private val scope: CoroutineScope,
    private val a4: Double = 442.0,
    damping: DampingProfile = DampingProfile.BALANCED,
    private val temperament: Temperament = Temperament.Equal,
    private val justTonicPc: Int = 0,
    toleranceCents: Double = 3.0,
) : PitchSource, AudioInterruptionListener {

    private val smoother = PitchSmoother(a4, damping, temperament, justTonicPc, toleranceCents)

    // 頻閃真追蹤器（iOS StrobePhaseTracker 移植，補強批改接）。
    private val strobeTracker = StrobePhaseTracker(a4, temperament, justTonicPc)

    private var previousFrame: PitchResult? = null

    private val _readings = MutableStateFlow<PitchReading?>(null)
    override val readings: StateFlow<PitchReading?> = _readings.asStateFlow()

    override var isRunning: Boolean = false
        private set

    private var collectJob: Job? = null
    private var holdsLease: Boolean = false

    fun dispose() {
        stop()
        shared.removeInterruptionListener(this)
    }

    init {
        shared.addInterruptionListener(this)
    }

    // 暫時中斷不動作：引擎停流、讀數自然斷供，殼層橫幅呈現暫停
    // 態，焦點恢復引擎重啟後讀數自動續上。永久丟失則自停釋放
    // 租約——否則 isRunning 假真、租約殘留令後續播放方面對死
    // 引擎（SharedAudioEngine.acquire 自癒為第二道防線）；調音頁
    // micActive 由殼層觀察中斷狀態同步清（MainActivity）。
    override fun onInterruptionPaused() {
        previousFrame = null
        strobeTracker.reset()
        _readings.value = null
    }

    override fun onInterruptionResumed() = Unit

    override fun onInterruptionLost() {
        if (isRunning) stop()
    }

    // 削波警示狀態機（iOS TunerViewModel 同式同值；Android VM 直接
    // 取 reading.clipWarning，故遲滯落在本源）：peak ≥ −1 dBFS 進入；
    // 最後一次 peak ≥ −6 dBFS 後 1.5 s 釋放。與音高有效性無關
    // （過載幀常被檢測回絕，峰值仍計入——原生側回絕前已算峰值）。
    private var clipWarning: Boolean = false
    private var clipLastAboveRelease: Double = Double.NEGATIVE_INFINITY

    override fun start() {
        if (isRunning) return
        if (!shared.acquire()) return
        holdsLease = true
        isRunning = true
        collectJob = scope.launch {
            shared.engine.results.collect { result ->
                if (result != null) onResult(result)
            }
        }
    }

    override fun stop() {
        collectJob?.cancel()
        collectJob = null
        isRunning = false
        _readings.value = null
        strobeTracker.reset()
        previousFrame = null
        clipWarning = false
        clipLastAboveRelease = Double.NEGATIVE_INFINITY
        if (holdsLease) {
            holdsLease = false
            shared.release()
        }
    }

    private fun onResult(result: PitchResult) {
        val now = result.timestampNs / 1e9
        val rawFrequency = if (result.hasFrequency) result.frequencyHz else null
        val smoothed = smoother.process(rawFrequency, now)

        // 削波警示（iOS 同式）：先更新釋放計時，再判進入／釋放。
        if (result.peak >= CLIP_RELEASE_PEAK) {
            clipLastAboveRelease = now
        }
        if (result.peak >= CLIP_ENTER_PEAK) {
            clipWarning = true
        } else if (clipWarning && now - clipLastAboveRelease > CLIP_HOLD_SECONDS) {
            clipWarning = false
        }

        // 頻閃錨點（真追蹤器，見檔頭）：原生解調相位＋相干性＋
        // 逐幀 hop 餵入 StrobePhaseTracker；目標音取平滑器判準。
        val prior = previousFrame
        val rate = result.sampleRateHz.toDouble()
        val span = result.samplePosition - (prior?.samplePosition ?: 0L)
        val continuous = prior != null && prior.streamGeneration == result.streamGeneration &&
            prior.sampleRateHz == result.sampleRateHz && prior.windowSize == result.windowSize &&
            span > 0 && span <= rate * 0.28
        if (!continuous) strobeTracker.reset()
        previousFrame = result
        val strobe = strobeTracker.process(
            frequencyHz = rawFrequency,
            clarity = result.clarity,
            windowPhase = result.windowPhase,
            hasWindowPhase = result.hasWindowPhase,
            coherence = result.coherence,
            hopSamples = if (continuous) span.toInt() else result.hopSamples,
            targetMidi = smoothed.targetMidi,
            sampleRate = rate,
            now = now,
        )

        _readings.value = PitchReading(
            frequency = if (smoothed.hasPitch) smoothed.smoothedFrequency else null,
            cents = smoothed.cents,
            trail1Cents = smoothed.trail1Cents,
            trail2Cents = smoothed.trail2Cents,
            targetMidi = smoothed.targetMidi,
            strobe = strobe,
            isInTune = smoothed.isInTune,
            clipWarning = clipWarning,
            timeSeconds = now,
        )
    }

    companion object {
        /** 削波進入門檻：−1 dBFS（iOS clipEnterPeak 原值）。 */
        val CLIP_ENTER_PEAK: Double = 10.0.pow(-1.0 / 20.0)

        /** 削波釋放計時門檻：−6 dBFS（iOS clipReleasePeak 原值）。 */
        val CLIP_RELEASE_PEAK: Double = 10.0.pow(-6.0 / 20.0)

        /** 削波保持秒數（iOS clipHoldSeconds 原值）。 */
        const val CLIP_HOLD_SECONDS: Double = 1.5
    }
}
