package com.laurent.acousticreference.feature.tuner

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * 假數據源（階段 2 專用，階段 1 真引擎完成後整檔替換）：
 * 以 ≈94 Hz 分析幀率（11 ms 間隔）生成可信的調音場景流——
 * 起音滑入、顫音、緩漂移、換音靜默——令錶盤／頻閃／軌跡的
 * 顯示治理（相位積分、針插值、待機接管）可被完整驅動驗證。
 *
 * 忠實度邊界（明文，不冒充真引擎）：
 * - 尾跡兩層以 iOS PitchSmoother 的原始彈簧常數逐幀積分
 *   （a1 = (c − t1)·110 − v1·15；a2 = (c − t2)·55 − v2·11，
 *   半隱式 Euler，dt 為實測幀間隔）——常數同源、行為同形；
 * - 針目標直接取軌跡音分（真鏈路中由 PitchSmoother 的臨界
 *   阻尼 spring 給出；假源的軌跡本身已平滑，此簡化只影響
 *   假數據的手感，不影響顯示層治理的驗證）；
 * - 頻閃錨點按 StrobePhaseTracker 的輸出語義合成：角速度
 *   = 2π·(f − f_t)（EMA 0.35 同追蹤器）、相位逐幀累加增量
 *   2π·(f − f_t)·dt、confidence 由 clarity 映射（0.58 門檻
 *   起、0.95 滿）× 相干性近似值；無訊號時相位凍結、角速度
 *   ×0.6 衰減、confidence ×0.85 衰減（追蹤器同式）。
 *
 * 時鐘：全源以 System.nanoTime() 單調秒為準（與 withFrameNanos
 * 同鐘），錨點時間可直接被顯示側外推使用。
 * 場景參數：A4 = 442、等音律、容差 ±3.0¢（規格預設值；
 * 真鏈路改由設定層注入）。
 */
class FakePitchSource(
    private val scope: CoroutineScope,
    private val a4: Double = 442.0,
    private val toleranceCents: Double = 3.0,
) : PitchSource {

    private val _readings = MutableStateFlow<PitchReading?>(null)
    override val readings: StateFlow<PitchReading?> = _readings

    override var isRunning: Boolean = false
        private set

    private var job: Job? = null

    @Synchronized
    override fun start() {
        if (job?.isActive == true) return
        isRunning = true
        job = scope.launch { run() }
    }

    @Synchronized
    override fun stop() {
        job?.cancel()
        job = null
        isRunning = false
        _readings.value = null
    }

    /** 場景音序（MIDI）：A4 → E5 → C5 → G4 → D5 循環，每音一事件。 */
    private val noteSequence = listOf(69, 76, 72, 67, 74)
    /** 每事件的穩態音分偏移（模擬演奏者逐音不同的準度）。 */
    private val eventOffsets = listOf(-3.0, 11.0, -14.0, 2.0, -7.0)

    private suspend fun CoroutineScope.run() {
        var trail1 = 0.0
        var trail1V = 0.0
        var trail2 = 0.0
        var trail2V = 0.0
        var strobePhase = 0.0
        var strobeRate = 0.0
        var strobeConfidence = 0.0
        var lastFrameNanos = System.nanoTime()
        val startNanos = lastFrameNanos
        var lastEventIndex = -1

        while (isActive) {
            val frameNanos = System.nanoTime()
            val dt = ((frameNanos - lastFrameNanos) / 1e9).coerceIn(0.001, 0.05)
            lastFrameNanos = frameNanos
            val now = frameNanos / 1e9
            val t = (frameNanos - startNanos) / 1e9

            val scene = sceneAt(t)
            if (scene == null) {
                // 靜默幀：頻閃凍結衰減（追蹤器同式）、尾跡彈簧回 0 目標外推一幀。
                strobeConfidence *= 0.85
                if (strobeConfidence < 0.02) strobeConfidence = 0.0
                strobeRate *= 0.6
                val (n1, nv1, n2, nv2) = stepTrails(trail1, trail1V, trail2, trail2V, 0.0, dt)
                trail1 = n1; trail1V = nv1; trail2 = n2; trail2V = nv2
                _readings.value = PitchReading(
                    frequency = null,
                    cents = 0.0,
                    trail1Cents = trail1,
                    trail2Cents = trail2,
                    targetMidi = null,
                    strobe = StrobeState(
                        phase = wrapPhase(strobePhase),
                        angularRate = strobeRate,
                        confidence = strobeConfidence,
                        hasSignal = false,
                        timeSeconds = now,
                    ),
                    isInTune = false,
                    timeSeconds = now,
                )
            } else {
                if (scene.eventIndex != lastEventIndex) {
                    lastEventIndex = scene.eventIndex
                    // 換音重錨：角速度減半衰減（追蹤器守衛同義），相位不跳。
                    strobeRate *= 0.5
                }
                val targetFreq = PitchMath.frequency(scene.midi.toDouble(), a4)
                val freq = targetFreq * Math.pow(2.0, scene.cents / 1200.0)
                // 頻閃增量（追蹤器語義）：相位累加 2π(f − f_t)·dt；
                // 角速度以增量／dt 為瞬時值、EMA 0.35 趨近。
                val incr = 2 * PI * (freq - targetFreq) * dt
                strobePhase += incr
                val instRate = incr / dt
                strobeRate += (instRate - strobeRate) * 0.35
                val clarity = 0.93 + 0.04 * sin(t * 1.7)
                val clarityMapped = ((clarity - 0.58) / 0.37).coerceIn(0.0, 1.0)
                val coherence = 0.96 + 0.03 * sin(t * 0.9 + 1.3)
                val confInst = clarityMapped * coherence
                val alpha = if (confInst > strobeConfidence) 0.5 else 0.15
                strobeConfidence += (confInst - strobeConfidence) * alpha

                val (n1, nv1, n2, nv2) = stepTrails(
                    trail1, trail1V, trail2, trail2V, scene.cents, dt,
                )
                trail1 = n1; trail1V = nv1; trail2 = n2; trail2V = nv2

                _readings.value = PitchReading(
                    frequency = freq,
                    cents = scene.cents,
                    trail1Cents = trail1,
                    trail2Cents = trail2,
                    targetMidi = scene.midi,
                    strobe = StrobeState(
                        phase = wrapPhase(strobePhase),
                        angularRate = strobeRate,
                        confidence = strobeConfidence,
                        hasSignal = true,
                        timeSeconds = now,
                    ),
                    isInTune = kotlin.math.abs(scene.cents) <= toleranceCents,
                    timeSeconds = now,
                )
            }
            delay(11)
        }
    }

    /** 尾跡彈簧（iOS PitchSmoother 原始常數，半隱式 Euler）。 */
    private fun stepTrails(
        t1: Double, v1: Double, t2: Double, v2: Double,
        target: Double, dt: Double,
    ): TrailState {
        val a1 = (target - t1) * 110.0 - v1 * 15.0
        val nv1 = v1 + a1 * dt
        val nt1 = t1 + nv1 * dt
        val a2 = (target - t2) * 55.0 - v2 * 11.0
        val nv2 = v2 + a2 * dt
        val nt2 = t2 + nv2 * dt
        return TrailState(nt1, nv1, nt2, nv2)
    }

    private data class TrailState(val t1: Double, val v1: Double, val t2: Double, val v2: Double)

    private data class Scene(val eventIndex: Int, val midi: Int, val cents: Double)

    /**
     * 場景時間線（循環週期 = 音數 ×（事件 6.5 s＋靜默 1.4 s），
     * 起始先靜默 2.5 s 展示待機接管前的空窗）：
     * 每事件：自 −42¢ 起以指數趨近穩態偏移（τ ≈ 0.45 s 的
     * 滑入）、1 s 後顫音漸入（±2.8¢ @ 5.4 Hz）、全程疊小幅
     * 噪聲（雙正弦合成，非隨機，幀間連續）。
     */
    private fun sceneAt(t: Double): Scene? {
        if (t < 2.5) return null
        val local = t - 2.5
        val eventDuration = 6.5
        val gapDuration = 1.4
        val cycle = eventDuration + gapDuration
        val index = (local / cycle).toInt()
        val within = local - index * cycle
        if (within > eventDuration) return null
        val eventIndex = index % noteSequence.size
        val midi = noteSequence[eventIndex]
        val steady = eventOffsets[eventIndex]
        val glide = steady + (-42.0 - steady) * kotlin.math.exp(-within / 0.45)
        val vibratoEnv = (1.0 - kotlin.math.exp(-maxOf(0.0, within - 1.0) / 0.8))
            .coerceIn(0.0, 1.0)
        val vibrato = 2.8 * sin(2 * PI * 5.4 * within) * vibratoEnv
        val noise = 0.7 * sin(13.7 * within + eventIndex) + 0.4 * sin(31.3 * within)
        val drift = 1.5 * sin(2 * PI * 0.11 * within + eventIndex * 2.0)
        return Scene(eventIndex, midi, glide + vibrato + noise + drift)
    }

    private fun wrapPhase(x: Double): Double {
        var r = x % (2 * PI)
        if (r < 0) r += 2 * PI
        return r
    }
}
