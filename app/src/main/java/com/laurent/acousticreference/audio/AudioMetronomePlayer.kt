package com.laurent.acousticreference.audio

import com.laurent.acousticreference.feature.metronome.BeatHaptics
import com.laurent.acousticreference.feature.metronome.BeatVisualEvent
import com.laurent.acousticreference.feature.metronome.ClickKey
import com.laurent.acousticreference.feature.metronome.ClickSynth
import com.laurent.acousticreference.feature.metronome.MetronomeDiagnostics
import com.laurent.acousticreference.feature.metronome.MetronomePlayer
import com.laurent.acousticreference.feature.metronome.MetronomeScheduler
import com.laurent.acousticreference.feature.metronome.MetronomeSettings
import com.laurent.acousticreference.feature.metronome.MetronomeTimbre
import com.laurent.acousticreference.feature.metronome.RampState
import com.laurent.acousticreference.feature.metronome.StereoClickBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * MetronomePlayer facade 實作（整合批 2026-12-10 落地）：組合
 * [MetronomeScheduler]（調度數學）＋ [NativeMetronomeClock]
 * （原生樣本級時鐘，原生層補強批換裝）＋ [ClickSynth]（離線
 * 預渲染點音）。
 *
 * 接口契約逐項對照 MetronomePlayer 註解：
 * - start/stop 冪等；start 時引擎啟動失敗 → 寫 [lastError]、
 *   isPlaying 保持 false（可見失敗，不留假播放）；
 * - [isPlaying] 與調度存亡同步：start 成功後才置 true、stop
 *   先停調度再拆時鐘；
 * - [audition]：未播放時臨時起時鐘推送一記點音，600 ms 後自拆
 *   （播放開始會取消自拆計時）；
 * - 中斷恢復：本批只做前台對帳 [reconcileAfterForeground] 的
 *   殭屍自愈（調度已死 → 整體重啟，失敗落 lastError 並停機）；
 *   音頻焦點中斷的 pause/resume 接線屬階段 6（前台服務）範疇。
 *
 * 時鐘精度：原生播放頭＋回調內樣本級排程（補強批），見
 * NativeMetronomeClock 檔頭。
 */
class AudioMetronomePlayer(
    shared: SharedAudioEngine,
    haptics: BeatHaptics,
    initialSettings: MetronomeSettings,
) : MetronomePlayer {

    private val scheduler = MetronomeScheduler(initialSettings, haptics)
    private val clock = NativeMetronomeClock(shared)

    private val _isPlaying = MutableStateFlow(false)
    override val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _diagnostics = MutableStateFlow(MetronomeDiagnostics())
    override val diagnostics: StateFlow<MetronomeDiagnostics> = _diagnostics.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    override var onBeatVisual: ((BeatVisualEvent) -> Unit)? = null
    override var onRampFinished: (() -> Unit)? = null
    override var onRampChanged: ((RampState) -> Unit)? = null
    override var onBpmChanged: ((Int) -> Unit)? = null

    /** 最近一次渲染的點音緩衝（試聽與播放共用；採樣率變更時重渲）。 */
    private var buffers: Map<ClickKey, StereoClickBuffer> = emptyMap()
    private var buffersSampleRate: Double = 0.0

    private val auditionExecutor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "metro-audition").apply { isDaemon = true }
        }
    private var auditionStopFuture: ScheduledFuture<*>? = null

    init {
        scheduler.onVisualEvent = { event -> onBeatVisual?.invoke(event) }
        scheduler.onStats = { stats -> _diagnostics.value = stats }
        scheduler.onRampFinished = { onRampFinished?.invoke() }
        scheduler.onRampChanged = { ramp -> onRampChanged?.invoke(ramp) }
        scheduler.onBpmChanged = { bpm -> onBpmChanged?.invoke(bpm) }
    }

    override fun updateSettings(settings: MetronomeSettings) {
        scheduler.updateSettings(settings)
    }

    override fun start() {
        if (_isPlaying.value) return
        auditionStopFuture?.cancel(false)
        auditionStopFuture = null
        if (!clock.start()) {
            _lastError.value = "音頻引擎啟動失敗"
            return
        }
        ensureBuffers()
        scheduler.configure(clock, buffers)
        scheduler.startScheduling()
        _lastError.value = null
        _isPlaying.value = true
    }

    override fun stop() {
        if (!_isPlaying.value) return
        scheduler.stopScheduling()
        clock.stop()
        _isPlaying.value = false
    }

    override fun startRamp(from: Int, to: Int, step: Int, barsPerStep: Int) {
        scheduler.startRamp(from, to, step, barsPerStep)
    }

    override fun cancelRamp() {
        scheduler.cancelRamp()
    }

    override fun rampSnapshot(): RampState = scheduler.rampSnapshot()

    override fun resetBeatIndex() {
        scheduler.resetBeatIndex()
    }

    override fun resetBarCount() {
        scheduler.resetBarCount()
    }

    override fun audition(timbre: MetronomeTimbre, level: Int) {
        val wasPlaying = _isPlaying.value
        if (!wasPlaying && !clock.start()) {
            _lastError.value = "音頻引擎啟動失敗"
            return
        }
        ensureBuffers()
        val buffer = buffers[ClickKey(timbre, level, isSub = false)] ?: return
        clock.pushImmediate(buffer)
        if (!wasPlaying) {
            auditionStopFuture?.cancel(false)
            auditionStopFuture = auditionExecutor.schedule({
                if (!_isPlaying.value) clock.stop()
            }, 600, TimeUnit.MILLISECONDS)
        }
    }

    override fun reconcileAfterForeground() {
        if (!_isPlaying.value) return
        if (scheduler.isSchedulingAlive) return
        // 殭屍態自愈：整體重啟；失敗時 start() 已寫 lastError，
        // 此處補停機收尾令 isPlaying 與調度存亡重新一致。
        stop()
        start()
        if (!_isPlaying.value) {
            _lastError.value = _lastError.value ?: "節拍器恢復失敗"
        }
    }

    /** 緩衝按目前時鐘採樣率渲染（採樣率變了才重渲）。 */
    private fun ensureBuffers() {
        if (buffersSampleRate == clock.sampleRate && buffers.isNotEmpty()) return
        buffers = ClickSynth.renderAll(clock.sampleRate)
        buffersSampleRate = clock.sampleRate
    }
}
