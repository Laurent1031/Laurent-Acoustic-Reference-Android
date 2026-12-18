package com.laurent.acousticreference.audio

import com.laurent.acousticreference.feature.metronome.MetronomeAudioClock
import com.laurent.acousticreference.feature.metronome.StereoClickBuffer

/**
 * MetronomeAudioClock 的原生樣本級實現（原生層補強批 2026-12-10
 * 落地，取代整合批的 PushQueueMetronomeClock 過渡實現）。
 *
 * 機制（對照 iOS MetronomeEngine 的 AVAudioPlayerNode 樣本時間
 * 排程）：
 * - 播放頭 = Oboe 輸出回調已渲染的累計幀數（原生側原子鏡像，
 *   TunerAudioEngine.outputPlayheadFrames）；與排程同屬一個時鐘
 *   域，流重建不重置（回調域連續），無軟件估計誤差；
 * - [scheduleClick] 把交錯點擊經 JNI 交原生引擎，在輸出回調內
 *   按幀偏移精確混入（oboe_engine::mixScheduledClicks）——樣本級
 *   對齊，調度抖動只剩回調粒度（點擊落點誤差 < 1 回調週期，
 *   且落點本身按幀計算、非到點觸發）；
 * - [frameToNanos] 每次呼叫以當下 (播放頭, nanoTime) 重新錨定
 *   換算，自帶漂移校正；注意其精度受輸出延遲影響（播放頭是
 *   「已交回調渲染」而非「已出聲」，兩者差一個輸出延遲，視覺
 *   ／震動派發的系統性提前量由設定側的藍牙／延遲補償承擔，
 *   與 iOS lastRenderTime 語義同級）；
 * - [sampleRate] 取輸出流實際採樣率（點擊緩衝按此渲染、原生
 *   混音按此消費，兩端同率）；輸出流未開時退回輸入診斷值。
 *
 * 租約：start 取得 SharedAudioEngine 租約、stop 取消未渲染點擊
 * 並釋放（與調音／Drone 共用引擎時互不誤殺）。
 */
class NativeMetronomeClock(
    private val shared: SharedAudioEngine,
) : MetronomeAudioClock {

    /** 輸出流實際採樣率（start 後有效）；未啟動前為 48 kHz 佔位。 */
    @Volatile
    override var sampleRate: Double = 48000.0

    @Volatile
    private var started: Boolean = false

    private var holdsLease: Boolean = false

    /** 原生側整記錯過的點擊累計數（診斷；遲到排程的證據面）。 */
    val droppedClickCount: Long
        get() = shared.engine.droppedOutputClicks()

    /** 本時鐘受理失敗的排程次數（引擎未運行等；診斷用）。 */
    @Volatile
    var rejectedScheduleCount: Int = 0
        private set

    /**
     * 啟動時鐘：取得引擎租約並讀取輸出採樣率。已啟動時冪等回
     * true；引擎 start 失敗回 false。
     */
    @Synchronized
    fun start(): Boolean {
        if (started) return true
        if (!shared.acquire()) return false
        holdsLease = true
        val outRate = shared.engine.outputSampleRateHz()
        sampleRate = when {
            outRate > 0 -> outRate.toDouble()
            else -> {
                val diagRate = shared.engine.diagnostics().sampleRateHz
                if (diagRate > 0) diagRate.toDouble() else 48000.0
            }
        }
        started = true
        return true
    }

    /** 停止時鐘：取消未渲染的排程點擊並釋放租約。 */
    @Synchronized
    fun stop() {
        cancelQueuedClicks()
        started = false
        if (holdsLease) {
            holdsLease = false
            shared.release()
        }
    }

    /**
     * 取消已排進原生佇列但未渲染的點擊（焦點中斷暫停時呼叫）：
     * 播放頭在流停止期間凍結，不取消則恢復瞬間舊前瞻點擊會
     * burst 補播。租約與 started 不動，恢復後調度重新錨定。
     */
    fun cancelQueuedClicks() {
        if (!started) return
        val head = shared.engine.outputPlayheadFrames()
        if (head >= 0) shared.engine.cancelOutputClicksAfter(head)
    }

    override fun playheadFrames(): Long {
        val head = shared.engine.outputPlayheadFrames()
        return if (head >= 0) head else 0L
    }

    override fun frameToNanos(frame: Long): Long {
        val nowNanos = System.nanoTime()
        val head = shared.engine.outputPlayheadFrames()
        if (head < 0 || sampleRate <= 0.0) return nowNanos
        return nowNanos + ((frame - head) * 1e9 / sampleRate).toLong()
    }

    override fun scheduleClick(buffer: StereoClickBuffer, atFrame: Long) {
        val frames = buffer.frames
        if (frames <= 0) return
        val interleaved = FloatArray(frames * 2)
        for (i in 0 until frames) {
            interleaved[i * 2] = buffer.left[i]
            interleaved[i * 2 + 1] = buffer.right[i]
        }
        if (!shared.engine.scheduleOutputClick(interleaved, 2, atFrame)) {
            rejectedScheduleCount++
        }
    }

    /** 立即試聽：排在目前播放頭後 30 ms（原生回調內混入）。 */
    fun pushImmediate(buffer: StereoClickBuffer) {
        val target = playheadFrames() + (sampleRate * 0.03).toLong()
        scheduleClick(buffer, target)
    }
}
