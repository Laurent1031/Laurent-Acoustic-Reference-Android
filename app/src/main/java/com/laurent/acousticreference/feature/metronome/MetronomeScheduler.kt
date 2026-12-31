package com.laurent.acousticreference.feature.metronome

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs

/**
 * 節拍器定時核心的音頻層對接點（規格書 §4.3／§8 階段 3）。
 *
 * iOS 側等價物是 AVAudioPlayerNode 的 lastRenderTime/playerTime：
 * 音頻回調（Oboe 數據回調）是全 App 唯一硬實時時鐘，調度器以
 * 「樣本幀位置」排程，播放頭位置由音頻層提供。Android 實現
 * （audio 層，Oboe/AAudio）須實現本接口：
 *
 * - [playheadFrames]：輸出流已播出的幀位置（Oboe 以
 *   `AudioStream::getTimestamp` 的 framePosition 取得，單調遞增）。
 * - [frameToNanos]：把幀位置換算到 System.nanoTime() 時鐘域
 *   （timestamp 的 timeBase 與 CLOCK_MONOTONIC 對齊後換算），
 *   供視覺/震動按拍點時刻派發。
 * - [scheduleClick]：把預渲染點音緩衝排進輸出流的指定幀位置
 *   （Oboe 側以環形排程緩衝在數據回調內拷入；緩衝由 [ClickSynth]
 *   按流的實際採樣率預渲染，採樣率變更時重渲染並 [MetronomeScheduler.configure]）。
 */
interface MetronomeAudioClock {
    val sampleRate: Double
    fun playheadFrames(): Long
    fun frameToNanos(frame: Long): Long
    fun scheduleClick(buffer: StereoClickBuffer, atFrame: Long)
}

/** 一次主拍的視覺事件（調度時產生、在拍點時刻 +藍牙補償後送達）。 */
data class BeatVisualEvent(
    /** 拍柱序號（附點計拍時一拍跨三柱，此為該拍的首柱）。 */
    val pillarIndex: Int,
    /** 計拍序號（0 起；提示列「第 N 拍」用）。 */
    val beatIndex: Int,
    /** 本小節計拍總數。 */
    val beatsInBar: Int,
    /** 重音等級 0–3（預備拍期間為覆蓋值：首拍 3、其餘 2）。 */
    val level: Int,
    /** 小節計數（預備拍期間為 0）。 */
    val barCount: Int,
    val isCountIn: Boolean,
    val bpm: Int,
    /** Gap Click 靜音小節旗標：功能已取消，恆 false（解碼相容保留）。 */
    val isSilentBar: Boolean,
)

/**
 * 節拍器調度診斷：由排程樣本時間計算——拍距 = 相鄰主拍的排程
 * 樣本差，偏差 = 實際拍距 − 名義拍距（60000/BPM）。樣本時間格
 * 以 Double 累積，無整數取整漂移；此統計即「漂移可量測」的證據面
 * （規格書 §8 階段 3 門檻：長跑漂移實測留檔，讀本結構）。
 */
data class MetronomeDiagnostics(
    val beatsScheduled: Int = 0,
    val lastIntervalMs: Double = 0.0,
    val meanAbsDeviationMs: Double = 0.0,
    val maxAbsDeviationMs: Double = 0.0,
    /** 調度器每次醒來時，下一拍距「現在」的最小餘量（ms）；曾 ≤0 代表前瞻不足。 */
    val minHeadroomMs: Double = 0.0,
)

/**
 * 節拍器調度核心：逐項對照 iOS `MetronomeCore`。
 *
 * 執行緒紀律：全部可變狀態由一把鎖保護；25 ms 定時器在專屬線程
 * 醒來，以 0.12 s 前瞻把點音按「樣本時間」排進音頻流（母本
 * metroScheduler 的等價）。視覺與震動不在調度當下觸發，而是按
 * 拍點時刻 +藍牙補償另行派發（只延遲視覺/震動、不延遲音頻）。
 *
 * 本類不依賴 Android 框架（除並發原語）：時鐘與播放全經
 * [MetronomeAudioClock] 注入，觸感經 [BeatHaptics] 注入，
 * 可在本機 JVM 以假時鐘單測調度數學。
 */
class MetronomeScheduler(
    initialSettings: MetronomeSettings,
    private val haptics: BeatHaptics,
) {
    /** 主拍視覺事件（在目標時刻於派發線程呼叫）。 */
    var onVisualEvent: ((BeatVisualEvent) -> Unit)? = null
    var onStats: ((MetronomeDiagnostics) -> Unit)? = null
    var onRampFinished: (() -> Unit)? = null
    var onRampChanged: ((RampState) -> Unit)? = null
    var onBpmChanged: ((Int) -> Unit)? = null

    private val lock = ReentrantLock()
    private var settings: MetronomeSettings = MetronomeSettings.sanitize(initialSettings)
    private var ramp = RampState()
    private var buffers: Map<ClickKey, StereoClickBuffer> = emptyMap()
    private var clock: MetronomeAudioClock? = null

    private val schedExecutor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "metro-scheduler").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }
        }
    private val visualExecutor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "metro-visual").apply { isDaemon = true }
        }
    private var timerFuture: ScheduledFuture<*>? = null

    /**
     * 視覺事件世代號：stop／pause 時遞增，令已排進 visualExecutor
     * 但尚未執行的舊事件失效（停止後不得再點亮拍點）。事件派發時
     * 捕捉當下世代、執行前比對；@Volatile 保證跨線程可見。
     */
    @Volatile
    private var visualGeneration: Int = 0

    // 調度狀態（lock 保護）。
    private var playing = false
    private var nextTickFrames: Double = 0.0
    private var needsInitTick = true
    private var beatIndex = 0
    private var subIndex = 0
    private var barCount = 1
    private var countInActive = false
    private var lastMainBeatFrames: Double? = null
    private var stats = MetronomeDiagnostics()
    private var intervalCount = 0
    private var sumAbsDeviation = 0.0

    // MARK: - 配置（由音頻層 facade 呼叫）

    fun configure(clock: MetronomeAudioClock, buffers: Map<ClickKey, StereoClickBuffer>) {
        lock.withLock {
            this.clock = clock
            this.buffers = buffers
        }
    }

    val configuredSampleRate: Double
        get() = lock.withLock { clock?.sampleRate ?: 0.0 }

    /** 調度是否活著（中斷凍結後的前台對帳用：playing 為真但定時器已取消即殭屍形）。 */
    val isSchedulingAlive: Boolean
        get() = lock.withLock { playing && timerFuture != null }

    fun updateSettings(newSettings: MetronomeSettings) {
        // 健全化入口：bpm/subdivision 非法值會令調度 while 持鎖無限迴圈。
        lock.withLock { settings = MetronomeSettings.sanitize(newSettings) }
    }

    fun resetBeatIndex() {
        lock.withLock {
            beatIndex = 0
            // subIndex 同步歸零：只清主拍位會令新小節首拍被殘留
            // 細分 tick 頂替（強拍丟失一次）。
            subIndex = 0
        }
    }

    /** 提示列點按：小節計數歸 1。 */
    fun resetBarCount() {
        lock.withLock { barCount = 1 }
    }

    fun rampSnapshot(): RampState = lock.withLock { ramp }

    // MARK: - 漸速（母本 startRamp/cancelRamp）

    fun startRamp(from: Int, to: Int, step: Int, barsPerStep: Int) {
        val bpm: Int
        val snapshot: RampState
        lock.withLock {
            // 核心邊界鉗制：barsPerStep 進取模分母、step 為步進量，
            // 任一為 0 即除零/永不結束；核心自身補防禦。
            ramp = RampState(active = true, from = from, to = to,
                step = maxOf(1, step), barsPerStep = maxOf(1, barsPerStep), barsDone = 0)
            settings = settings.copy(bpm = settings.clampedBpm(from))
            bpm = settings.bpm
            snapshot = ramp
        }
        onBpmChanged?.invoke(bpm)
        onRampChanged?.invoke(snapshot)
    }

    fun cancelRamp() {
        val wasActive: Boolean
        val snapshot: RampState
        lock.withLock {
            wasActive = ramp.active
            ramp = ramp.copy(active = false)
            snapshot = ramp
        }
        if (wasActive) onRampChanged?.invoke(snapshot)
    }

    // MARK: - 啟停

    fun startScheduling() {
        lock.withLock {
            if (playing && timerFuture != null) return // 冪等：防雙定時器雙倍排 click。
            playing = true
            beatIndex = 0
            subIndex = 0
            countInActive = settings.countIn
            barCount = if (countInActive) 0 else 1
            needsInitTick = true
            lastMainBeatFrames = null
            stats = MetronomeDiagnostics(minHeadroomMs = Double.MAX_VALUE)
            intervalCount = 0
            sumAbsDeviation = 0.0
            timerFuture = schedExecutor.scheduleWithFixedDelay(
                { schedulerTick() }, 0, 25, TimeUnit.MILLISECONDS)
        }
    }

    fun stopScheduling() {
        val wasRampActive: Boolean
        val snapshot: RampState
        val future: ScheduledFuture<*>?
        lock.withLock {
            playing = false
            visualGeneration++
            wasRampActive = ramp.active
            ramp = ramp.copy(active = false)
            snapshot = ramp
            future = timerFuture
            timerFuture = null
        }
        future?.cancel(false)
        if (wasRampActive) onRampChanged?.invoke(snapshot)
    }

    /** 中斷恢復後：樣本時間格重新錨定（拍序不重置）。 */
    fun resyncAfterInterruption() {
        lock.withLock {
            needsInitTick = true
            lastMainBeatFrames = null
        }
    }

    /** 中斷開始：凍結調度（定時器取消；playing 與拍序保留，已排前瞻照常播完）。 */
    fun pauseScheduling() {
        val future: ScheduledFuture<*>?
        lock.withLock {
            visualGeneration++
            future = timerFuture
            timerFuture = null
        }
        future?.cancel(false)
    }

    /** 中斷恢復：重建調度定時器（未在播放或定時器已存在時不動作）。 */
    fun resumeScheduling() {
        lock.withLock {
            if (!playing || timerFuture != null) return
            timerFuture = schedExecutor.scheduleWithFixedDelay(
                { schedulerTick() }, 0, 25, TimeUnit.MILLISECONDS)
        }
    }

    // MARK: - 調度（schedExecutor 線程）

    private fun schedulerTick() {
        // 例外守衛：scheduleWithFixedDelay 遇例外會永久抑制後續執行，必須吞掉保活。
        try {
            schedulerTickLocked()
        } catch (e: Exception) {
            // 單 tick 失敗不殺定時器；下一 tick 自行對帳。
        }
    }

    private fun schedulerTickLocked() {
        lock.withLock {
            val clock = clock ?: return
            val sampleRate = clock.sampleRate
            // sampleRate > 0 守衛：速率為 0 時時間格數學全滅，整 tick
            // 空轉等待重配置，也不排程。
            if (!playing || sampleRate <= 0) return
            val nowFrames = clock.playheadFrames().toDouble()

            if (needsInitTick) {
                // 母本：nextTickTime = ctx.currentTime + 0.04。
                nextTickFrames = nowFrames + 0.04 * sampleRate
                needsInitTick = false
            }
            val headroomMs = (nextTickFrames - nowFrames) / sampleRate * 1000
            if (headroomMs < stats.minHeadroomMs) {
                stats = stats.copy(minHeadroomMs = headroomMs)
            }
            if (nowFrames < 0) return
            if (headroomMs < -2000 || headroomMs > 3500) {
                nextTickFrames = nowFrames + 0.04 * sampleRate
                lastMainBeatFrames = null
                visualGeneration++
            }
            val horizon = nowFrames + 0.12 * sampleRate
            while (nextTickFrames < horizon) {
                scheduleOne(clock, sampleRate, emit = nextTickFrames >= nowFrames)
            }
        }
    }

    /** 排一個 tick（主拍或細分拍）。呼叫時持有 lock。 */
    private fun scheduleOne(clock: MetronomeAudioClock, sampleRate: Double, emit: Boolean) {
        val s = settings
        val dotted = s.isDottedBeat
        val subs = s.effectiveSubs
        val beatsInBar = s.beatsInBar
        if (beatIndex >= beatsInBar) beatIndex = 0
        val isSub = subIndex > 0
        val rawPillar = if (dotted) beatIndex * 3 else beatIndex
        val pillarIdx = minOf(rawPillar, maxOf(0, s.beatAccents.size - 1))
        // 重音表空陣列防禦：缺值以等級 1 兜底（設定解碼不變量
        // 保證 count == beatsPerBar ≥ 1，此為熱路徑防線）。
        val accentLevel = if (pillarIdx in s.beatAccents.indices) s.beatAccents[pillarIdx] else 1
        // 母本 lvl：預備拍覆蓋（首拍 3、其餘 2），否則讀拍柱重音。
        val lvl = if (isSub) 0 else if (countInActive) (if (beatIndex == 0) 3 else 2) else accentLevel

        // —— 點音（母本 triggerMetroSound；accentLevel==0 不發聲）——
        // 預備拍期間覆蓋等級一併傳給細分拍選頻；正式小節細分拍讀拍柱重音。
        val keyLevel = if (isSub) {
            if (countInActive) (if (beatIndex == 0) 3 else 2) else accentLevel
        } else lvl
        val atFrame = nextTickFrames.toLong()
        if (!emit && !isSub) lastMainBeatFrames = null
        if (emit && keyLevel > 0) {
            buffers[ClickKey(s.timbre, keyLevel, isSub)]?.let { buffer ->
                clock.scheduleClick(buffer, atFrame)
            }
        }

        // —— 細分拍震動：0.18 微觸感，與點音同一拍點時刻（+藍牙補償）——
        val tickNanos = if (emit) clock.frameToNanos(atFrame) else 0L
        val btNanos = s.bluetoothCompMs.toLong() * 1_000_000L
        if (emit && isSub && keyLevel > 0) {
            haptics.subdivisionAt(tickNanos + btNanos)
        }

        // —— 主拍：統計、震動、視覺 ——
        if (emit && !isSub) {
            lastMainBeatFrames?.let { last ->
                val intervalMs = (nextTickFrames - last) / sampleRate * 1000
                // 主拍間隔恆為 60000/bpm（subs 抵消；附點只改 subs
                // 與 beatsInBar，不改主拍名義間隔）。
                val nominalMs = 60000.0 / s.bpm
                val deviation = abs(intervalMs - nominalMs)
                intervalCount += 1
                sumAbsDeviation += deviation
                stats = stats.copy(
                    lastIntervalMs = intervalMs,
                    meanAbsDeviationMs = sumAbsDeviation / intervalCount,
                    maxAbsDeviationMs = maxOf(stats.maxAbsDeviationMs, deviation),
                )
            }
            lastMainBeatFrames = nextTickFrames
            stats = stats.copy(beatsScheduled = stats.beatsScheduled + 1)
            onStats?.invoke(stats)

            haptics.beatAt(lvl, tickNanos + btNanos)
            val event = BeatVisualEvent(
                pillarIndex = pillarIdx, beatIndex = beatIndex,
                beatsInBar = beatsInBar, level = lvl,
                barCount = barCount, isCountIn = countInActive,
                bpm = s.bpm, isSilentBar = false)
            val targetNanos = tickNanos + btNanos
            val delayNs = targetNanos - System.nanoTime()
            val generation = visualGeneration
            if (delayNs <= 0) {
                if (generation == visualGeneration) onVisualEvent?.invoke(event)
            } else {
                visualExecutor.schedule(
                    {
                        if (generation == visualGeneration) onVisualEvent?.invoke(event)
                    }, delayNs, TimeUnit.NANOSECONDS)
            }
        }

        // —— 推進：間隔在此刻讀現行 BPM，已排定的 tick 不受之後改速影響 ——
        val intervalSec: Double = if (s.subdivision == 5) {
            (60.0 / s.bpm) * (if (subIndex % 2 == 0) 2.0 / 3.0 else 1.0 / 3.0)
        } else {
            (60.0 / s.bpm) / subs
        }
        nextTickFrames += intervalSec * sampleRate
        subIndex += 1
        if (subIndex >= subs) {
            subIndex = 0
            beatIndex += 1
            if (beatIndex >= beatsInBar) {
                beatIndex = 0
                barCompleted()
            }
        }
    }

    /**
     * 一小節走完（呼叫時持有 lock）。預備拍小節結束只切換旗標、
     * 不觸發漸速計步。Gap Click 循環推進已隨功能取消移除
     * （靜音旗標恆 false，與 iOS 返修批 2 後的 no-op 一致）。
     */
    private fun barCompleted() {
        if (countInActive) {
            countInActive = false
            barCount = 1
            return
        }
        barCount += 1
        if (!ramp.active) return
        ramp = ramp.copy(barsDone = ramp.barsDone + 1)
        if (ramp.barsDone % ramp.barsPerStep == 0) {
            if (settings.bpm == ramp.to) {
                finishRamp()
                return
            }
            var next = settings.bpm + if (ramp.to > settings.bpm) ramp.step else -ramp.step
            if ((ramp.to > ramp.from && next > ramp.to) ||
                (ramp.to < ramp.from && next < ramp.to)) {
                next = ramp.to
            }
            settings = settings.copy(bpm = next)
            onBpmChanged?.invoke(next)
            if (next == ramp.to) {
                finishRamp()
                return
            }
        }
        onRampChanged?.invoke(ramp)
    }

    private fun finishRamp() {
        settings = settings.copy(bpm = ramp.to)
        ramp = ramp.copy(active = false)
        val snapshot = ramp
        onRampChanged?.invoke(snapshot)
        onRampFinished?.invoke()
    }
}
