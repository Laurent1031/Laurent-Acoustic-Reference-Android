package com.laurent.acousticreference.audio

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** 引擎門面狀態。ERROR 帶 message（呈現於調音頁，不靜默失敗）。 */
sealed interface EngineState {
    data object Stopped : EngineState
    data object Running : EngineState

    /** 中斷暫停中（iOS interruptionPaused 的等價呈現）。 */
    data object PausedByInterruption : EngineState
    data class Error(val message: String) : EngineState
}

/** 診斷快照（實際生效值，非請求值；比照 iOS EngineDiagnostics）。 */
data class AudioDiagnosticsSnapshot(
    val sampleRateHz: Int,
    val inputBufferSizeFrames: Int,
    /** 輸入延遲估算（毫秒，時間戳差法）；不可得時 -1。 */
    val estimatedInputLatencyMs: Double,
    val running: Boolean,
)

/**
 * 調音音頻引擎門面：JNI 橋＋會話管理的組合，對上提供 StateFlow。
 *
 * 行為對照 iOS AudioEngine（逐項）：
 * - 啟動重入守衛：start 進行中或已運行時重入為 no-op（iOS
 *   startInFlight 防雙引擎殭屍採樣的等價物；本門面方法均在主
 *   線程串行呼叫，布爾守衛即足夠）；
 * - 權限不在本層：RECORD_AUDIO 須由 UI 層在 start 前取得並處理
 *   被拒落點（規格書 §2 #20「權限被拒落提示態，不靜默失敗」）；
 *   本層只處理焦點被拒（[AudioSessionManager.acquire] 回 false
 *   → start 回 false 且狀態落 Error）；
 * - 中斷：.began → 停流並記旗標；.ended → 嘗試恢復，失敗落
 *   Error 並統一 stop 收尾（對應 iOS D7 裁決「恢復失敗走 stop()
 *   統一收尾＋lastError」）；
 * - 路由變化：原生流斷開由 Oboe 錯誤回調內部重建；設備「加入」
 *   （如 USB 麥插入）不必然斷開舊流，故會話層路由事件到達且
 *   運行中時，門面整流重啟一次（對應 iOS 配置變更整引擎重建）；
 * - 前台對帳 [reconcileAfterForeground]：狀態為 Running 而原生
 *   已不在跑（殭屍凍結）時嘗試重啟，失敗走 stop 收尾。
 */
class TunerAudioEngine(context: Context) : NativeResultListener, SessionEvents {

    private val bridge = NativeAudioBridge()
    private val sessionManager = AudioSessionManager(context, this)

    /**
     * 焦點事件出口（SharedAudioEngine 注入，廣播給節拍器／Drone／
     * 音高源並維護 UI 中斷狀態）。主線程回調。
     * [onFocusInterruptionEnded] 的參數表示引擎流是否已成功恢復；
     * false 時本引擎已 stop 收尾，上層按永久丟失處置。
     */
    var onFocusInterruptionBegan: (() -> Unit)? = null
    var onFocusInterruptionEnded: ((resumed: Boolean) -> Unit)? = null
    var onFocusPermanentLoss: (() -> Unit)? = null

    private val _results = MutableStateFlow<PitchResult?>(null)
    val results: StateFlow<PitchResult?> = _results.asStateFlow()

    private val _state = MutableStateFlow<EngineState>(EngineState.Stopped)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private var startInFlight = false
    private var interruptionPaused = false
    private var tuningParams = AudioTuningParams()
    private var lastRange: RangeParams? = null

    private data class RangeParams(
        val instrumentMinFrequencyHz: Double,
        val instrumentMaxFrequencyHz: Double,
        val rmsGate: Double,
        val referenceA4: Double,
    )

    init {
        bridge.setListener(this)
    }

    /**
     * 啟動採集。[params] 為設備檔案音頻欄位的映射結果（platform 層
     * 經 DeviceProfileRepository 產出）。回傳是否成功啟動。
     */
    fun start(params: AudioTuningParams = AudioTuningParams()): Boolean {
        if (_state.value == EngineState.Running || startInFlight) return true
        // 中斷暫停中重入 start：會話仍在、焦點恢復時自動續跑；
        // 此刻重啟流等於在來電／他人播放中搶出聲，不得為之。
        if (_state.value == EngineState.PausedByInterruption) return true
        startInFlight = true
        try {
            tuningParams = params
            if (!sessionManager.acquire(SessionUser.TUNER)) {
                _state.value = EngineState.Error("audio focus denied")
                return false
            }
            if (sessionManager.isInterrupted) {
                // 延遲焦點授予待發（來電中等）：入暫停態不開流，
                // GAIN 到達走 onInterruptionEnded 正式啟動。
                interruptionPaused = true
                _state.value = EngineState.PausedByInterruption
                onFocusInterruptionBegan?.invoke()
                return true
            }
            bridge.applyAudioProfile(params)
            lastRange?.let { applyRange(it) }
            if (!bridge.start()) {
                sessionManager.release(SessionUser.TUNER)
                _state.value = EngineState.Error("audio stream failed to start")
                return false
            }
            interruptionPaused = false
            _state.value = EngineState.Running
            return true
        } finally {
            startInFlight = false
        }
    }

    fun stop() {
        interruptionPaused = false
        bridge.stop()
        if (sessionManager.isActive(SessionUser.TUNER)) {
            sessionManager.release(SessionUser.TUNER)
        }
        _results.value = null
        // Error 保留至下一次 start（對應 iOS lastError 與 isRunning
        // 分離：stop() 不清錯誤，錯誤呈現不因收尾而消失）。
        if (_state.value !is EngineState.Error) {
            _state.value = EngineState.Stopped
        }
    }

    /**
     * 設定檢測音域（樂器音域，非限幅值）：內部按 iOS
     * InstrumentRange 同式換算——檢測限幅 max(25, minF×0.8) ～
     * min(4500, maxF×1.2)；分析窗 minF<80 → 16384、<160 → 8192、
     * 否則 4096。參數下一窗生效（原生側鎖內快照）。
     */
    fun setInstrumentRange(
        instrumentMinFrequencyHz: Double,
        instrumentMaxFrequencyHz: Double,
        rmsGate: Double,
        referenceA4: Double,
    ) {
        val range = RangeParams(
            instrumentMinFrequencyHz,
            instrumentMaxFrequencyHz,
            rmsGate,
            referenceA4,
        )
        lastRange = range
        applyRange(range)
    }

    private fun applyRange(range: RangeParams) {
        val minBound = max(25.0, range.instrumentMinFrequencyHz * 0.8)
        val maxBound = min(4500.0, range.instrumentMaxFrequencyHz * 1.2)
        bridge.setAnalysisWindow(analysisWindowSize(range.instrumentMinFrequencyHz))
        bridge.setDetectionParams(minBound, maxBound, range.rmsGate, range.referenceA4)
    }

    private fun analysisWindowSize(instrumentMinFrequencyHz: Double): Int = when {
        instrumentMinFrequencyHz < 80.0 -> 16384
        instrumentMinFrequencyHz < 160.0 -> 8192
        else -> 4096
    }

    /** 前台對帳：殭屍凍結（狀態 Running 而原生已停）時嘗試恢復。 */
    fun reconcileAfterForeground() {
        if (_state.value != EngineState.Running) return
        if (bridge.isRunning()) return
        if (!bridge.start()) {
            _state.value = EngineState.Error("resume after foreground failed")
            stop()
        }
    }

    fun diagnostics(): AudioDiagnosticsSnapshot = AudioDiagnosticsSnapshot(
        sampleRateHz = bridge.sampleRateHz(),
        inputBufferSizeFrames = bridge.bufferSizeFrames(),
        estimatedInputLatencyMs = bridge.estimatedInputLatencyMs(),
        running = bridge.isRunning(),
    )

    /** DSP 托管檢測（阻塞，內部切 IO 線程）。引擎須運行中。 */
    suspend fun runDspProbe(): DspManaged = withContext(Dispatchers.IO) {
        bridge.runDspProbe()
    }

    fun pushOutputSamples(samples: FloatArray, channelCount: Int): Int =
        bridge.pushOutputSamples(samples, channelCount)

    // --- 節拍器樣本級排程（原生層補強批，橋接層直通） ---

    /** 輸出播放頭（輸出回調已渲染累計幀數）；不支援時 -1。 */
    fun outputPlayheadFrames(): Long = bridge.outputPlayheadFrames()

    /** 輸出流實際採樣率；無輸出流時 0。 */
    fun outputSampleRateHz(): Int = bridge.outputSampleRateHz()

    /** 把一記點擊排在播放頭幀 [atFrame] 由原生回調樣本級混入。 */
    fun scheduleOutputClick(samples: FloatArray, channelCount: Int, atFrame: Long): Boolean =
        bridge.scheduleOutputClick(samples, channelCount, atFrame)

    /** 取消起始幀 > [frame] 的未渲染點擊。 */
    fun cancelOutputClicksAfter(frame: Long) = bridge.cancelOutputClicksAfter(frame)

    /** 整記錯過的排程點擊累計數（診斷）。 */
    fun droppedOutputClicks(): Long = bridge.droppedOutputClicks()

    fun release() {
        stop()
        bridge.setListener(null)
        bridge.close()
    }

    // MARK: - NativeResultListener（分析線程到達，只寫 StateFlow）

    override fun onPitchResult(
        frequencyHz: Double,
        cents: Double,
        clarity: Double,
        rmsDbFs: Double,
        peak: Double,
        rejectedByGate: Boolean,
        timestampNs: Long,
        hasWindowPhase: Boolean,
        windowPhase: Double,
        coherence: Double,
        hopSamples: Int,
        samplePosition: Long,
        streamGeneration: Long,
        sampleRateHz: Int,
        windowSize: Int,
    ) {
        _results.value = PitchResult(
            frequencyHz = frequencyHz,
            cents = cents,
            clarity = clarity,
            rmsDbFs = rmsDbFs,
            peak = peak,
            rejectedByGate = rejectedByGate,
            timestampNs = timestampNs,
            hasWindowPhase = hasWindowPhase,
            windowPhase = windowPhase,
            coherence = coherence,
            hopSamples = hopSamples,
            samplePosition = samplePosition,
            streamGeneration = streamGeneration,
            sampleRateHz = sampleRateHz,
            windowSize = windowSize,
        )
    }

    override fun onEngineEvent(eventCode: Int, message: String) {
        when (EngineEvent.fromCode(eventCode)) {
            EngineEvent.STREAM_ERROR -> {
                if (_state.value == EngineState.Running) {
                    _state.value = EngineState.Error(message)
                }
            }
            EngineEvent.STREAM_DISCONNECTED,
            EngineEvent.STREAMS_REBUILT -> Unit // 原生側已自愈，僅診斷意義，狀態不變
        }
    }

    // MARK: - SessionEvents（主線程）

    override fun onInterruptionBegan() {
        if (_state.value != EngineState.Running) return
        interruptionPaused = true
        bridge.stop()
        _results.value = null
        _state.value = EngineState.PausedByInterruption
        // 轉交協調層：節拍器停排程、Drone 停推送、UI 出暫停橫幅。
        onFocusInterruptionBegan?.invoke()
    }

    override fun onInterruptionEnded() {
        if (!interruptionPaused) return
        interruptionPaused = false
        // 中斷結束即嘗試恢復，不設額外門檻（iOS 同義）；參數重下發
        // 後重啟，失敗落 Error 並走 stop() 統一收尾（iOS D7 裁決）。
        // applyAudioProfile 一併重下發：延遲授予路徑下 start 當刻
        // 未曾下發，恢復即首次正式啟動。
        bridge.applyAudioProfile(tuningParams)
        lastRange?.let { applyRange(it) }
        if (bridge.start()) {
            _state.value = EngineState.Running
            onFocusInterruptionEnded?.invoke(true)
        } else {
            _state.value = EngineState.Error("resume after interruption failed")
            stop()
            onFocusInterruptionEnded?.invoke(false)
        }
    }

    override fun onPermanentFocusLoss() {
        if (_state.value == EngineState.Running ||
            _state.value == EngineState.PausedByInterruption
        ) {
            _state.value = EngineState.Error("audio focus lost")
            stop()
            // 轉交協調層：各播放方停播＋UI 提示，不留假播放。
            onFocusPermanentLoss?.invoke()
        }
    }

    override fun onRouteChanged(kind: RouteKind) {
        if (_state.value != EngineState.Running) return
        // 整流重啟（對應 iOS 配置變更整引擎重建）；原生側斷開自愈
        // 處理「移除」情形，此處補「加入更優設備」情形。
        bridge.stop()
        _results.value = null
        lastRange?.let { applyRange(it) }
        if (!bridge.start()) {
            _state.value = EngineState.Error("rebuild after route change failed")
            stop()
        }
    }
}
