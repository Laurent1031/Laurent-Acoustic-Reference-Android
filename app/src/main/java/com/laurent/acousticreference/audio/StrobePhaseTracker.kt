package com.laurent.acousticreference.audio

import com.laurent.acousticreference.feature.tuner.PitchMath
import com.laurent.acousticreference.feature.tuner.StrobeState
import com.laurent.acousticreference.feature.tuner.Temperament
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * 頻閃相位追蹤器：iOS `StrobePhaseTracker.swift` 的逐段移植
 * （原生層補強批 2026-12-10 落地，取代 EnginePitchSource 的合成
 * 錨點）。與 iOS 的唯一結構差異是解調的落點：iOS 在追蹤器內以
 * 分析窗原始樣本做 Hann heterodyne 解調；安卓的窗樣本在原生側，
 * 解調已下沉 C++ 核心（IPitchCore.demodulateWindow，數值與 iOS
 * demodulate 逐段對照，主機驗證見 strobe_bench），本類消費逐幀
 * 的 (窗中心相位 phi, 相干性 coherence) 做其餘全部狀態機：
 *
 * - 增量：advSig = wrapPi(φ_k − φ_{k−1})；advTgt 由校正後目標
 *   頻率給出；incr = wrapPi(advSig − advTgt) 再以量測期望
 *   2π(f − f_t)·hop/sr 解纏繞，殘差 > 1 rad 改信期望；
 *   patternPhase 只累加增量、永不跳變；
 * - 目標頻率與錶盤音分判準同源：PitchMath.frequency(targetMidi,
 *   A4) × 2^(temperamentOffsetCents/1200)；
 * - 角速度 = 增量／訊號時間（hop/sr）的 EMA（α=0.35，hop 異常
 *   時跳過更新）；轉速（轉/秒）恰等於 Δf（物理頻閃本性）；
 * - 可信度 = 清晰度映射（0.58 門檻起、0.95 滿）× 解調相干性，
 *   EMA 快攻 0.5／慢放 0.15；
 * - 守衛（任一成立 → 本幀只重錨、不累加）：尚無錨點、目標鍵
 *   變更（targetMidi／A4／律制／純律主音）、頻率跳變 > 4%、
 *   距上幀 > 280 ms；重錨時角速度減半衰減；
 * - 無有效音高（或本幀無解調值）：相位凍結、角速度 ×0.6、
 *   可信度 ×0.85（<0.02 歸零）；靜音逾 280 ms 錨點失效。
 *
 * 設定（a4／律制／純律主音）在建構時固定（與 PitchSmoother
 * 同構，變更由組裝層重建 EnginePitchSource）；守衛中的鍵變更
 * 檢查因此主要對 targetMidi 生效，其餘鍵保留對照 iOS 結構。
 *
 * 線程：由 EnginePitchSource 在其收集協程內串行呼叫，非線程
 * 安全（對應 iOS「僅分析佇列存取」紀律的消費側等價）。
 */
class StrobePhaseTracker(
    private val a4: Double,
    private val temperament: Temperament,
    private val justTonicPc: Int,
) {
    private var patternPhase: Double = 0.0
    private var angularRate: Double = 0.0
    private var confidence: Double = 0.0
    private var anchorValid: Boolean = false
    private var prevPhi: Double = 0.0
    private var prevFreq: Double = 0.0
    private var prevTargetMidi: Int = Int.MIN_VALUE
    private var prevA4: Double = 0.0
    private var prevTemperament: Temperament? = null
    private var prevJustTonicPc: Int = -1
    private var prevTime: Double = 0.0
    private var lastValidTime: Double = Double.NEGATIVE_INFINITY

    /** 全量重置（消費方 stop 時呼叫；對應組裝層重建實例的等價操作）。 */
    fun reset() {
        patternPhase = 0.0
        angularRate = 0.0
        confidence = 0.0
        anchorValid = false
        prevPhi = 0.0
        prevFreq = 0.0
        prevTargetMidi = Int.MIN_VALUE
        prevA4 = 0.0
        prevTemperament = null
        prevJustTonicPc = -1
        prevTime = 0.0
        lastValidTime = Double.NEGATIVE_INFINITY
    }

    /**
     * 處理一幀。
     * @param frequencyHz 原始量測頻率；null 或 ≤0 = 本幀無有效音高。
     * @param clarity MPM 清晰度（可信度映射用）。
     * @param windowPhase 原生解調的窗中心相位（弧度）；[hasWindowPhase]
     *   為 false 時本幀按無訊號處理（解調缺失不得以假相位驅動圖案）。
     * @param coherence 解調相干性 0…1。
     * @param hopSamples 本窗距上窗的實際新樣本數（原生實測）。
     * @param targetMidi 本幀判準目標音（PitchSmoother 輸出，已計入
     *   鎖定目標／自動最近音）；null = 無有效音高。
     * @param sampleRate 流實際採樣率。
     * @param now 本幀分析時刻（單調時鐘秒，與 PitchResult 同鐘域）。
     */
    fun process(
        frequencyHz: Double?,
        clarity: Double,
        windowPhase: Double,
        hasWindowPhase: Boolean,
        coherence: Double,
        hopSamples: Int,
        targetMidi: Int?,
        sampleRate: Double,
        now: Double,
    ): StrobeState {
        if (frequencyHz == null || !frequencyHz.isFinite() || frequencyHz <= 0.0 || targetMidi == null ||
            !windowPhase.isFinite() || !coherence.isFinite() || !clarity.isFinite() ||
            !hasWindowPhase
        ) {
            // 無有效音高：相位凍結，角速度與可信度衰減；逾
            // 280 ms 錨點失效（下次起音重錨，不亂轉）。
            anchorValid = false // Never subtract across a rejected window.
            confidence *= 0.85
            if (confidence < 0.02) confidence = 0.0
            angularRate *= 0.6
            if (now - lastValidTime > ANCHOR_TIMEOUT) {
                anchorValid = false
                angularRate = 0.0
            }
            return snapshot(now, hasSignal = false)
        }
        lastValidTime = now

        // 採樣率守衛（iOS 同旨的核心防禦縱深）：無速率即按無訊號回。
        if (!sampleRate.isFinite() || sampleRate <= 0.0) {
            anchorValid = false
            return snapshot(now, hasSignal = false)
        }

        // 校正後目標頻率（與錶盤 cents 判準同源）。
        val offset = PitchMath.temperamentOffsetCents(
            targetMidi, temperament, justTonicPc)
        val targetFreq = PitchMath.frequency(targetMidi.toDouble(), a4) *
            2.0.pow(offset / 1200.0)

        // 可信度：清晰度映射 × 相干性；EMA 快攻慢放。
        val clarityMapped = ((clarity - CLARITY_THRESHOLD) / 0.37)
            .coerceIn(0.0, 1.0)
        val confInst = clarityMapped * coherence
        val alpha = if (confInst > confidence) 0.5 else 0.15
        confidence += (confInst - confidence) * alpha

        val keyChanged = !anchorValid ||
            targetMidi != prevTargetMidi ||
            a4 != prevA4 ||
            temperament != prevTemperament ||
            justTonicPc != prevJustTonicPc
        val freqJump = anchorValid && prevFreq > 0.0 &&
            abs(frequencyHz - prevFreq) / prevFreq > FREQ_JUMP_GUARD
        val gapTooLong = anchorValid && (now - prevTime) > ANCHOR_TIMEOUT

        if (keyChanged || freqJump || gapTooLong) {
            // 重錨：只更新錨點，圖案相位不動、角速度減半衰減。
            angularRate *= 0.5
        } else {
            val hop = maxOf(1, hopSamples).toDouble()
            val advSig = wrapPi(windowPhase - prevPhi)
            val advTgt = wrapPi(2 * PI * targetFreq * hop / sampleRate)
            var incr = wrapPi(advSig - advTgt)
            val expected = 2 * PI * (frequencyHz - targetFreq) * hop / sampleRate
            // 解纏繞：平移 2π 整數倍至最接近量測期望；殘差過大改信期望。
            val k = ((expected - incr) / (2 * PI)).roundToLong()
            incr += k * 2 * PI
            if (abs(incr - expected) > UNWRAP_RESIDUAL_LIMIT) {
                incr = expected
            }
            patternPhase += incr

            // 角速度（供 UI 幀間外推）：訊號時間為分母、EMA 0.35；
            // hop 異常（嚴重掉幀）時跳過更新。
            val signalDt = hop / sampleRate
            if (signalDt > 0.002 && signalDt < 0.1) {
                angularRate += (incr / signalDt - angularRate) * 0.35
            }
        }

        prevPhi = windowPhase
        prevFreq = frequencyHz
        prevTargetMidi = targetMidi
        prevA4 = a4
        prevTemperament = temperament
        prevJustTonicPc = justTonicPc
        prevTime = now
        anchorValid = true
        return snapshot(now, hasSignal = true)
    }

    private fun snapshot(now: Double, hasSignal: Boolean): StrobeState {
        var p = patternPhase % (2 * PI)
        if (p < 0) p += 2 * PI
        return StrobeState(
            phase = p,
            angularRate = angularRate,
            confidence = confidence.coerceIn(0.0, 1.0),
            hasSignal = hasSignal,
            timeSeconds = now,
        )
    }

    companion object {
        /** MPM 清晰度門檻（iOS PitchDetector.clarityThreshold）。 */
        const val CLARITY_THRESHOLD: Double = 0.58

        /** 靜音後錨點失效門檻（秒），與 PitchSmoother 的 280 ms 一致。 */
        const val ANCHOR_TIMEOUT: Double = 0.280

        /** 頻率跳變守衛（相對值），與 PitchSmoother 的 snap 門檻一致。 */
        const val FREQ_JUMP_GUARD: Double = 0.04

        /** 解纏繞殘差上限（弧度）：超過則改信量測期望增量。 */
        const val UNWRAP_RESIDUAL_LIMIT: Double = 1.0

        private fun wrapPi(x: Double): Double {
            val twoPi = 2 * PI
            var r = x % twoPi
            if (r > PI) r -= twoPi
            if (r < -PI) r += twoPi
            return r
        }
    }
}
