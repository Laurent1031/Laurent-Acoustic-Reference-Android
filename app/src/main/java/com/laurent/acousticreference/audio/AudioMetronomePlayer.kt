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
 * - 中斷恢復：前台對帳 [reconcileAfterForeground] 的殭屍自愈
 *   （調度已死 → 整體重啟，失敗落 lastError 並停機）；音頻焦點
 *   中斷經 SharedAudioEngine 協調（2026-12-19 接線）：暫時丟失
 *   凍結調度＋取消已排點擊＋[isPausedByInterruption] 置位，恢復
 *   重新錨定續播，永久丟失停播並寫 lastError（既有 L10n 鍵）。
 *
 * 時鐘精度：原生播放頭＋回調內樣本級排程（補強批），見
 * NativeMetronomeClock 檔頭。
 */
class AudioMetronomePlayer(
    private val shared: SharedAudioEngine,
    haptics: BeatHaptics,
    initialSettings: MetronomeSettings,
) : MetronomePlayer, AudioInterruptionListener {

    private val scheduler = MetronomeScheduler(initialSettings, haptics)
    private val clock = NativeMetronomeClock(shared)

    private val _isPlaying = MutableStateFlow(false)
    override val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isPausedByInterruption = MutableStateFlow(false)
    override val isPausedByInterruption: StateFlow<Boolean> =
        _isPausedByInterruption.asStateFlow()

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
        shared.addInterruptionListener(this)
        scheduler.onVisualEvent = { event -> onBeatVisual?.invoke(event) }
        scheduler.onStats = { stats -> _diagnostics.value = stats }
        scheduler.onRampFinished = { onRampFinished?.invoke() }
        scheduler.onRampChanged = { ramp -> onRampChanged?.invoke(ramp) }
        scheduler.onBpmChanged = { bpm -> onBpmChanged?.invoke(bpm) }
    }

    override fun updateSettings(settings: MetronomeSettings) {
        scheduler.updateSettings(settings)
    }

    /**
     * 啟動（冪等＋同步化）：UI／通知動作／前台對帳多入口並發時
     * 只起一條排程——此前 check-then-act 無鎖，雙入口競態可重複
     * configure＋startScheduling（調度器內部雖冪等，clock 租約
     * 計數仍會被重複 start 擾動）。
     * 焦點中斷暫停中啟動：入暫停態（調度凍結），恢復自動續播，
     * 不在他人通話／播放中搶出聲、也不假裝在播。
     */
    @Synchronized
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
        if (shared.isPausedByInterruption) {
            scheduler.pauseScheduling()
            _isPausedByInterruption.value = true
        }
    }

    @Synchronized
    override fun stop() {
        if (!_isPlaying.value) return
        scheduler.stopScheduling()
        clock.stop()
        _isPausedByInterruption.value = false
        _isPlaying.value = false
    }

    // MARK: - AudioInterruptionListener（主線程，SharedAudioEngine 廣播）

    @Synchronized
    override fun onInterruptionPaused() {
        if (!_isPlaying.value || _isPausedByInterruption.value) return
        // 凍結調度（視覺／震動一併停，世代號失效舊事件）＋取消
        // 已排進原生佇列的前瞻點擊，防恢復瞬間舊拍 burst。
        scheduler.pauseScheduling()
        clock.cancelQueuedClicks()
        _isPausedByInterruption.value = true
    }

    @Synchronized
    override fun onInterruptionResumed() {
        if (!_isPlaying.value || !_isPausedByInterruption.value) return
        _isPausedByInterruption.value = false
        // 樣本時間格重新錨定（拍序保留、不補播錯過的拍）後重建
        // 調度定時器；resumeScheduling 自帶冪等，不起第二條排程。
        scheduler.resyncAfterInterruption()
        scheduler.resumeScheduling()
    }

    @Synchronized
    override fun onInterruptionLost() {
        if (!_isPlaying.value) return
        // 永久丟失：停播並如實更新 UI（isPlaying 落 false、既有
        // L10n 鍵經 lastError 出 toast），不假裝在播。
        stop()
        _lastError.value = "节拍器因中断停止，点按开始可继续"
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

    @Synchronized
    override fun audition(timbre: MetronomeTimbre, level: Int) {
        // 焦點中斷中不試聽：引擎流已停，推送只會假裝出聲。
        if (shared.isPausedByInterruption) return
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
                // 與 start/stop 同鎖：自拆不得與正式啟動競態誤殺租約。
                synchronized(this@AudioMetronomePlayer) {
                    if (!_isPlaying.value) clock.stop()
                }
            }, 600, TimeUnit.MILLISECONDS)
        }
    }

    @Synchronized
    override fun reconcileAfterForeground() {
        if (!_isPlaying.value) return
        // 中斷暫停中調度定時器本就取消，不是殭屍態：不得整體
        // 重啟搶焦點，等恢復事件續播。
        if (_isPausedByInterruption.value) return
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
