package com.laurent.acousticreference.audio

import com.laurent.acousticreference.data.DampingProfile
import com.laurent.acousticreference.feature.tuner.PitchMath
import com.laurent.acousticreference.feature.tuner.Temperament
import kotlin.math.abs
import kotlin.math.roundToInt

/** 平滑後的一幀（對照 iOS PitchSmoother 的 PitchReading 顯示子集）。 */
data class SmoothedPitch(
    val hasPitch: Boolean,
    /** 平滑後頻率（Hz）；從未有有效音高時為 0。 */
    val smoothedFrequency: Double,
    /** 目標音 MIDI（實音）；無有效音高時為 null。 */
    val targetMidi: Int?,
    /** spring 輸出音分（[−50, +50]）。 */
    val cents: Double,
    val trail1Cents: Double,
    val trail2Cents: Double,
    val isInTune: Boolean,
)

/**
 * 中位數＋阻尼平滑狀態機：iOS `PitchSmoother.swift` 的逐行移植
 * （其本身逐項對照網頁母本 pitchLoop／stepCentsSpring）。
 *
 * 行為要點（與 Swift 原文同序同值，不得自行「修正」）：
 * - 距上次有效音高 > 280 ms → 清空頻率歷史；
 * - 歷史 push 原始頻率、裁至阻尼檔 medianWindow；中位數取排序後
 *   floor(len/2)（偶數取上中位，母本原式）；
 * - smoothedFreq 為 0 或 |中位數 − smoothed| / smoothed > 0.04 → snap，
 *   否則 EMA（frequencyAlpha）；
 * - 音分 = PitchMath.cents（鉗 [−50, +50]）再經臨界阻尼 spring
 *   （omega = 2π / max(0.08, response)、dt 鉗 [0.001, 0.05]、首幀
 *   0.016、2 子步半隱式 Euler）；其後兩層針尾跡以同一 dt 單步跟隨
 *   （a1 = (c − t1)·110 − v1·15、a2 = (c − t2)·55 − v2·11）；
 * - 無有效音高時 spring 目標回 0、response 固定 0.26；
 * - 音分不走 EMA（母本 centsAlpha 在音高路徑未被使用）。
 *
 * 與母本的節律差異（有意、iOS 原文已記錄）：母本在 rAF 逐幀 push，
 * 原生版在每個分析 hop（512 樣本 ≈ 93.75 Hz @48k）push 一次新結果；
 * spring 以真實 dt 積分，牆鐘響應一致；中位數窗覆蓋時間跨度略短。
 *
 * 設定（a4／阻尼檔／律制／主音／容差）在建構時固定；變更由組裝層
 * 重建 EnginePitchSource 處理（與 TunerViewModel 參數固定同構）。
 */
class PitchSmoother(
    private val a4: Double,
    private val damping: DampingProfile,
    private val temperament: Temperament,
    private val justTonicPc: Int,
    private val toleranceCents: Double,
) {
    private val frequencyHistory = ArrayList<Double>()
    private var smoothedFrequency: Double = 0.0
    private var smoothedCents: Double = 0.0
    private var centsVelocity: Double = 0.0
    private var trail1C: Double = 0.0
    private var trail1V: Double = 0.0
    private var trail2C: Double = 0.0
    private var trail2V: Double = 0.0
    private var lastValidTime: Double = Double.NEGATIVE_INFINITY
    private var lastStepTime: Double? = null

    /**
     * 處理一幀檢測結果。
     * @param rawFrequency 原始檢測頻率；null 或 ≤0 表示本幀無有效音高。
     * @param nowSeconds 單調時鐘秒（與 PitchResult.timestampNs 同鐘域換算）。
     */
    fun process(rawFrequency: Double?, nowSeconds: Double): SmoothedPitch {
        if (rawFrequency == null || rawFrequency <= 0.0) {
            // 無有效音高：spring 回 0（母本行 9730，response 0.26）。
            stepSpring(target = 0.0, response = 0.26, now = nowSeconds)
            return SmoothedPitch(
                hasPitch = false,
                smoothedFrequency = smoothedFrequency,
                targetMidi = null,
                cents = smoothedCents,
                trail1Cents = trail1C,
                trail2Cents = trail2C,
                isInTune = false,
            )
        }

        // 中位數平滑（母本行 9584–9595）。
        if (nowSeconds - lastValidTime > 0.280) {
            frequencyHistory.clear()
        }
        lastValidTime = nowSeconds
        frequencyHistory.add(rawFrequency)
        val win = damping.medianWindow
        while (frequencyHistory.size > win) {
            frequencyHistory.removeAt(0)
        }
        val sorted = frequencyHistory.sorted()
        val median = sorted[sorted.size / 2] // floor(len/2)，母本原式

        // 頻率 EMA / snap（母本行 9593–9597）。
        if (smoothedFrequency == 0.0 ||
            abs(median - smoothedFrequency) / smoothedFrequency > 0.04
        ) {
            smoothedFrequency = median
        } else {
            val alpha = damping.frequencyAlpha
            smoothedFrequency = smoothedFrequency * (1 - alpha) + median * alpha
        }

        // 音分（母本行 9598–9600）＋spring（行 9487）。
        val exactMidi = PitchMath.exactMidi(smoothedFrequency, a4)
        // JS Math.round 為 half-up；MIDI 值恆正，與 roundToInt
        // （half away from zero）在此等價（iOS 原文同註）。
        val targetMidi = exactMidi.roundToInt()
        val cents = PitchMath.cents(exactMidi, targetMidi, temperament, justTonicPc)
        stepSpring(target = cents, response = damping.springResponse, now = nowSeconds)

        return SmoothedPitch(
            hasPitch = true,
            smoothedFrequency = smoothedFrequency,
            targetMidi = targetMidi,
            cents = smoothedCents,
            trail1Cents = trail1C,
            trail2Cents = trail2C,
            isInTune = abs(smoothedCents) <= toleranceCents,
        )
    }

    /** 臨界阻尼 spring（母本 stepCentsSpring，行 9487–9513）。 */
    private fun stepSpring(target: Double, response: Double, now: Double) {
        val last = lastStepTime
        val dt: Double = if (last != null) {
            (now - last).coerceIn(0.001, 0.05)
        } else {
            0.016
        }
        lastStepTime = now

        val omega = (2 * Math.PI) / maxOf(0.08, response)
        val h = dt / 2
        repeat(2) {
            val accel = omega * omega * (target - smoothedCents) - 2 * omega * centsVelocity
            centsVelocity += accel * h
            smoothedCents += centsVelocity * h
        }

        // 針尾跡（母本行 9501–9506，常數原樣）。
        val a1 = (smoothedCents - trail1C) * 110 - trail1V * 15
        trail1V += a1 * dt
        trail1C += trail1V * dt
        val a2 = (smoothedCents - trail2C) * 55 - trail2V * 11
        trail2V += a2 * dt
        trail2C += trail2V * dt
    }
}
