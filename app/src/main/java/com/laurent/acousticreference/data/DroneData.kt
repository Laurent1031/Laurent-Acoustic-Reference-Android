package com.laurent.acousticreference.data

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Drone 參考音音色（母本 DRONE_TIMBRES，7 種）與合成參數。
 * 參數逐值對照 iOS DroneEngine 的 DroneTimbre.spec（源出母本 startDroneGraph 常數表），
 * 音頻層（Oboe 輸出流）按 DroneSynthSpec 搭建合成圖，不得改值。
 */
enum class DroneTimbre(val wire: String, val sourceName: String) {
    OBOE("oboe", "双簧管"),
    FORK("fork", "标准音叉"),
    ORGAN("organ", "温润合奏"),
    CLARINET("clarinet", "单簧管"),
    SINE("sine", "纯净正弦"),
    STRINGS("strings", "大提琴"),
    BRASS("brass", "铜管泛音");

    val spec: DroneSynthSpec
        get() = when (this) {
            SINE -> DroneSynthSpec(
                harmonics = listOf(0.0, 1.0), lowpassRatio = 2.5, lowpassQ = 0.7071,
                bodyEQ = DroneBodyEQ.LowShelf(freq = 280.0, gainDB = 2.0),
                chorusDetuneCents = 0.0, chorusGain = 0.0,
                vibratoRate = 0.0, vibratoDepth = 0.0, targetAmplitude = 0.45,
                hasTine = false)
            FORK -> DroneSynthSpec(
                harmonics = listOf(0.0, 1.0, 0.025), lowpassRatio = 3.2, lowpassQ = 0.7071,
                bodyEQ = DroneBodyEQ.LowShelf(freq = 280.0, gainDB = 2.0),
                chorusDetuneCents = 0.0, chorusGain = 0.0,
                vibratoRate = 0.0, vibratoDepth = 0.0, targetAmplitude = 0.48,
                hasTine = true)
            CLARINET -> DroneSynthSpec(
                harmonics = listOf(0.0, 1.0, 0.06, 0.58, 0.05, 0.30, 0.03, 0.12, 0.02),
                lowpassRatio = 4.8, lowpassQ = 0.7071,
                bodyEQ = DroneBodyEQ.Peaking(freq = 680.0, q = 1.1, gainDB = 2.8),
                chorusDetuneCents = 2.8, chorusGain = 0.18,
                vibratoRate = 4.4, vibratoDepth = 0.0011, targetAmplitude = 0.39,
                hasTine = false)
            ORGAN -> DroneSynthSpec(
                harmonics = listOf(0.0, 1.0, 0.68, 0.36, 0.22, 0.11, 0.06, 0.025),
                lowpassRatio = 4.2, lowpassQ = 0.7071,
                bodyEQ = DroneBodyEQ.LowShelf(freq = 280.0, gainDB = 2.0),
                chorusDetuneCents = 5.5, chorusGain = 0.34,
                vibratoRate = 4.4, vibratoDepth = 0.0011, targetAmplitude = 0.36,
                hasTine = false)
            STRINGS -> DroneSynthSpec(
                harmonics = listOf(0.0, 1.0, 0.72, 0.55, 0.48, 0.38, 0.22, 0.12, 0.06),
                lowpassRatio = 5.0, lowpassQ = 0.7071,
                bodyEQ = DroneBodyEQ.Peaking(freq = 300.0, q = 1.0, gainDB = 2.5),
                chorusDetuneCents = 4.5, chorusGain = 0.26,
                vibratoRate = 4.8, vibratoDepth = 0.0014, targetAmplitude = 0.36,
                hasTine = false)
            BRASS -> DroneSynthSpec(
                harmonics = listOf(0.0, 1.0, 0.85, 0.78, 0.62, 0.55, 0.42, 0.30, 0.20, 0.12),
                lowpassRatio = 6.0, lowpassQ = 0.7071,
                bodyEQ = DroneBodyEQ.Peaking(freq = 900.0, q = 1.2, gainDB = 2.0),
                chorusDetuneCents = 0.0, chorusGain = 0.0,
                vibratoRate = 0.0, vibratoDepth = 0.0, targetAmplitude = 0.33,
                hasTine = false)
            OBOE -> DroneSynthSpec(
                harmonics = listOf(0.0, 0.78, 0.92, 0.85, 0.42, 0.22, 0.11, 0.05),
                lowpassRatio = 5.4, lowpassQ = 1.15,
                bodyEQ = DroneBodyEQ.Peaking(freq = 1120.0, q = 1.4, gainDB = 3.5),
                chorusDetuneCents = 2.8, chorusGain = 0.18,
                vibratoRate = 5.2, vibratoDepth = 0.0018, targetAmplitude = 0.39,
                hasTine = false)
        }

    companion object {
        fun fromWire(value: String?): DroneTimbre? =
            entries.firstOrNull { it.wire == value }
    }
}

/** Drone 共鳴 EQ（母本 DroneSynthSpec.BodyEQ）。 */
sealed interface DroneBodyEQ {
    data class Peaking(val freq: Double, val q: Double, val gainDB: Double) : DroneBodyEQ
    data class LowShelf(val freq: Double, val gainDB: Double) : DroneBodyEQ
}

/** 一種音色的合成參數（母本 startDroneGraph 內的常數表）。 */
data class DroneSynthSpec(
    /** 波表 imag 陣列：索引 = 諧波次數（0 為 DC 恆 0）。 */
    val harmonics: List<Double>,
    /** 低通截止 = min(8000, freq × lowpassRatio)（母本原式）。 */
    val lowpassRatio: Double,
    val lowpassQ: Double,
    val bodyEQ: DroneBodyEQ,
    /** 合唱聲失諧（¢，雙聲 ∓）；0 = 無合唱聲。 */
    val chorusDetuneCents: Double,
    val chorusGain: Double,
    /** 顫音（僅中心聲）：速率 Hz、深度為 freq 的比例。 */
    val vibratoRate: Double,
    val vibratoDepth: Double,
    /** 目標振幅。 */
    val targetAmplitude: Double,
    /** 音叉 tine 高頻敲擊聲（僅 fork）。 */
    val hasTine: Boolean,
) {
    /** 低通截止頻率（母本原式）。 */
    fun lowpassCutoff(freqHz: Double): Double = minOf(8000.0, freqHz * lowpassRatio)

    /**
     * 波表峰值歸一的等價係數（母本 PeriodicWave disableNormalization=false 的等價計算）：
     * 以 16384 點取樣一個週期求峰值，scale = 1/peak。與 iOS DroneSynthSpec.normalizationScale 同式。
     */
    val normalizationScale: Double by lazy {
        var peak = 0.0
        val steps = 16384
        for (i in 0 until steps) {
            val phase = i.toDouble() / steps
            var sum = 0.0
            for (k in 1 until harmonics.size) {
                val h = harmonics[k]
                if (h != 0.0) sum += h * sin(2.0 * PI * phase * k)
            }
            peak = maxOf(peak, abs(sum))
        }
        if (peak > 0) 1.0 / peak else 1.0
    }
}
