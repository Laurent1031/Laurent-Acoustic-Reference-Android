package com.laurent.acousticreference.feature.metronome

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** 節拍器點音的鍵：音色 × 重音等級 × 是否細分拍。 */
data class ClickKey(
    val timbre: MetronomeTimbre,
    /** 細分拍時代表父拍等級（母本以 accentLevel 選頻、僅增益被細分值覆蓋）。 */
    val level: Int,
    val isSub: Boolean,
)

/** 離線預渲染的立體聲點音緩衝（去交錯 L/R，樣本值域約 ±0.80）。 */
class StereoClickBuffer(val left: FloatArray, val right: FloatArray) {
    val frames: Int get() = left.size
}

/**
 * 點音色合成：逐項對照 iOS `ClickSynth.swift`（其參數再對照母本 WebAudio
 * triggerMetroSound）。母本即時合成、原生改離線預渲染 PCM：參數（頻率、
 * 包絡時常、增益、聲像、房間反射）逐項照母本，渲染結果在引擎啟動時
 * 一次算好，調度時零合成開銷、時序精確。
 *
 * 母本信號鏈：音源 → 包絡增益 → 等功率聲像 → 混音 → 總線 compressor
 * （不烘焙，屬播放鏈層級）；room send：單聲道 → delay 11 ms（左）／
 * 16 ms（右）→ lowpass 2600／2400 Hz → wet 0.14 → 回同側聲道（烘焙）。
 */
object ClickSynth {

    /** 渲染全部 5 音色 × 3 等級 × 細分旗標 = 30 個立體聲緩衝。 */
    fun renderAll(sampleRate: Double): Map<ClickKey, StereoClickBuffer> {
        require(sampleRate.isFinite() && sampleRate in 8000.0..192000.0) {
            "sampleRate out of range: $sampleRate"
        }
        val rng = SplitMix64(0x9E3779B97F4A7C15uL)
        val out = HashMap<ClickKey, StereoClickBuffer>()
        for (timbre in MetronomeTimbre.entries) {
            // 逐音色組正規化（返修批2・增益審計）：先整組渲染、取組內
            // 峰值（恆為 L3 非細分），全組同乘 scale 使 L3 峰值 = 0.80
            // ——amp 表只管等級比例、絕對電平由正規化統一。
            val group = ArrayList<Triple<ClickKey, DoubleArray, DoubleArray>>()
            for (level in 1..3) {
                for (isSub in listOf(false, true)) {
                    val key = ClickKey(timbre, level, isSub)
                    val (l, r) = render(timbre, level, isSub, sampleRate, rng)
                    group.add(Triple(key, l, r))
                }
            }
            var peak = 0.0
            for ((_, l, r) in group) {
                for (v in l) peak = maxOf(peak, abs(v))
                for (v in r) peak = maxOf(peak, abs(v))
            }
            val scale = if (peak > 0) 0.80 / peak else 1.0
            for ((key, l, r) in group) {
                out[key] = StereoClickBuffer(
                    FloatArray(l.size) { (l[it] * scale).toFloat() },
                    FloatArray(r.size) { (r[it] * scale).toFloat() },
                )
            }
        }
        return out
    }

    // MARK: - 母本增益／聲像

    private fun amp(level: Int, isSub: Boolean): Double {
        // 細分 0.30（返修批2・增益審計定值：舊 0.20 相對 L1 過弱）。
        if (isSub) return 0.30
        return when (level) {
            3 -> 0.78
            2 -> 0.50
            else -> 0.34
        }
    }

    private fun pan(level: Int, isSub: Boolean): Double {
        if (isSub) return 0.22
        return when (level) {
            3 -> 0.0
            2 -> -0.14
            else -> 0.12
        }
    }

    /** 等功率聲像。 */
    private fun panGains(pan: Double): Pair<Double, Double> {
        val angle = (pan + 1) * 0.25 * PI
        return cos(angle) to sin(angle)
    }

    // MARK: - 包絡（對照 WebAudio ramp 語義）

    /** setValueAtTime(0.0001) → linearRamp(peak, attack) → exponentialRamp(0.0001, decayEnd)。 */
    private fun envAD(t: Double, peak: Double, attack: Double, decayEnd: Double): Double {
        if (t < attack) {
            return 0.0001 + (peak - 0.0001) * (t / maxOf(attack, 1e-6))
        }
        val span = maxOf(decayEnd - attack, 1e-6)
        val u = (t - attack) / span
        if (u >= 1) return 0.0001
        return peak * (0.0001 / peak).pow(u)
    }

    /** setValueAtTime(v1) → exponentialRamp(v2, dur)：到達後保持 v2。 */
    private fun envExpHold(t: Double, from: Double, to: Double, dur: Double): Double {
        if (t >= dur) return to
        return from * (to / from).pow(t / dur)
    }

    // MARK: - 單一音色渲染

    private fun render(
        timbre: MetronomeTimbre, level: Int, isSub: Boolean,
        sr: Double, rng: SplitMix64,
    ): Pair<DoubleArray, DoubleArray> {
        val a = amp(level, isSub)
        val p = pan(level, isSub)
        val mix = Mixer(sr, duration(timbre))

        when (timbre) {
            MetronomeTimbre.DIGITAL -> {
                // sine f0 ＋ sine 2f0×0.22 共用一條包絡。
                val f0 = if (isSub) 659.25 else when (level) { 3 -> 1760.0; 2 -> 1318.51; else -> 880.0 }
                val sig = tonePair(f0, 2.0, Wave.SINE, { 0.22 }, 0.046, sr) { t ->
                    envAD(t, a * 0.68, 0.002, 0.042)
                }
                mix.addMono(sig, p, room = true)
            }
            MetronomeTimbre.WOODBLOCK -> {
                // sine f1 ＋ sine 1.48f1（g2 包絡 0.32→0.01@18ms），
                // 外加敲擊噪聲（bandpass f1×2.2、Q 3.0、無 room send）。
                val f1 = if (isSub) 680.0 else when (level) { 3 -> 988.0; 2 -> 830.0; else -> 740.0 }
                val sig = tonePair(f1, 1.48, Wave.SINE,
                    { t -> envExpHold(t, 0.32, 0.01, 0.018) }, 0.048, sr) { t ->
                    envAD(t, a * 0.85, 0.0018, 0.044)
                }
                mix.addMono(sig, p, room = true)
                val tap = noise(0.012, sr, rng, f1 * 2.2, 3.0) { t ->
                    envExpHold(t, a * 0.45, 0.0001, 0.008)
                }
                mix.addStereo(tap, p, room = false)
            }
            MetronomeTimbre.WITTNER -> {
                // 噪聲 bandpass（強拍 2850／其餘 2250、Q 3.6）＋
                // triangle 箱體共鳴（620／490），共鳴聲像取 −pan×0.5。
                val click = noise(0.018, sr, rng, if (level == 3) 2850.0 else 2250.0, 3.6) { t ->
                    envAD(t, a * 1.1, 0.001, 0.014)
                }
                mix.addStereo(click, p, room = true)
                val box = tone(if (level == 3) 620.0 else 490.0, Wave.TRIANGLE, 0.024, sr) { t ->
                    envAD(t, a * 0.42, 0.0015, 0.020)
                }
                mix.addMono(box, -p * 0.5, room = true)
            }
            MetronomeTimbre.RIMSHOT -> {
                // 噪聲 bandpass（2450／1920、Q 2.8）＋ sine＋triangle
                // 模態對（370＋740／315＋630），模態聲像 pan×0.6。
                val snap = noise(0.032, sr, rng, if (level == 3) 2450.0 else 1920.0, 2.8) { t ->
                    envAD(t, a * 0.95, 0.001, 0.028)
                }
                mix.addStereo(snap, p, room = true)
                val modes = tonePair(if (level == 3) 370.0 else 315.0, 2.0, Wave.TRIANGLE,
                    { 1.0 }, 0.034, sr) { t ->
                    envAD(t, a * 0.52, 0.0015, 0.030)
                }
                mix.addMono(modes, p * 0.6, room = true)
            }
            MetronomeTimbre.MARIMBA -> {
                // sine f0 ＋ sine 3.98f0（增益 0.26→0.001@22ms）。
                val f0 = if (isSub) 523.25 else when (level) { 3 -> 1046.50; 2 -> 783.99; else -> 659.25 }
                val sig = tonePair(f0, 3.98, Wave.SINE,
                    { t -> envExpHold(t, 0.26, 0.001, 0.022) }, 0.10, sr) { t ->
                    envAD(t, a * 0.82, 0.003, 0.095)
                }
                mix.addMono(sig, p, room = true)
            }
        }
        return mix.l to mix.r
    }

    private fun duration(timbre: MetronomeTimbre): Double = when (timbre) {
        MetronomeTimbre.DIGITAL -> 0.09
        MetronomeTimbre.WOODBLOCK -> 0.09
        MetronomeTimbre.WITTNER -> 0.07
        MetronomeTimbre.RIMSHOT -> 0.08
        MetronomeTimbre.MARIMBA -> 0.14
    }

    // MARK: - 信號產生器

    private enum class Wave { SINE, TRIANGLE }

    private fun waveValue(wave: Wave, phase: Double): Double {
        val s = sin(phase * 2 * PI)
        return if (wave == Wave.SINE) s else (2 / PI) * asin(s)
    }

    private fun tone(
        freq: Double, wave: Wave, seconds: Double, sr: Double,
        env: (Double) -> Double,
    ): DoubleArray {
        val n = (seconds * sr).toInt()
        val out = DoubleArray(n)
        var phase = 0.0
        val inc = freq / sr
        for (i in 0 until n) {
            out[i] = waveValue(wave, phase) * env(i / sr)
            phase += inc
        }
        return out
    }

    /** 基頻＋泛音對，共用主包絡；泛音增益可隨時間變化（母本 g2/g4）。 */
    private fun tonePair(
        f0: Double, ratio: Double, secondWave: Wave,
        harmonicGain: (Double) -> Double,
        seconds: Double, sr: Double,
        env: (Double) -> Double,
    ): DoubleArray {
        val n = (seconds * sr).toInt()
        val out = DoubleArray(n)
        var p1 = 0.0
        var p2 = 0.0
        for (i in 0 until n) {
            val t = i / sr
            val s1 = sin(p1 * 2 * PI)
            val s2 = waveValue(secondWave, p2)
            out[i] = (s1 + harmonicGain(t) * s2) * env(t)
            p1 += f0 / sr
            p2 += f0 * ratio / sr
        }
        return out
    }

    /**
     * 母本噪聲緩衝：45 ms 雙聲道去相關白噪聲 ×exp(−i/(len×0.22))，
     * 經 bandpass 後再乘組件包絡。種子 PRNG 保證每次渲染一致。
     */
    private fun noise(
        seconds: Double, sr: Double, rng: SplitMix64,
        bandpassFreq: Double, q: Double,
        env: (Double) -> Double,
    ): Pair<DoubleArray, DoubleArray> {
        val n = (seconds * sr).toInt()
        val bufLen = (0.045 * sr).toInt()
        var bpL = Biquad.bandpass(bandpassFreq, q, sr)
        var bpR = Biquad.bandpass(bandpassFreq, q, sr)
        val l = DoubleArray(n)
        val r = DoubleArray(n)
        for (i in 0 until n) {
            val decay = if (i < bufLen) exp(-i / (bufLen * 0.22)) else 0.0
            val e = env(i / sr)
            l[i] = bpL.process(rng.nextUnit() * decay) * e
            r[i] = bpR.process(rng.nextUnit() * decay) * e
        }
        return l to r
    }

    // MARK: - 混音（聲像＋room send）

    private class Mixer(private val sr: Double, duration: Double) {
        val l = DoubleArray((duration * sr).toInt())
        val r = DoubleArray((duration * sr).toInt())

        fun addMono(sig: DoubleArray, pan: Double, room: Boolean) {
            val (gL, gR) = panGains(pan)
            val n = minOf(sig.size, l.size)
            for (i in 0 until n) {
                l[i] += sig[i] * gL
                r[i] += sig[i] * gR
            }
            if (room) addRoom(sig)
        }

        fun addStereo(sig: Pair<DoubleArray, DoubleArray>, pan: Double, room: Boolean) {
            val (gL, gR) = panGains(pan)
            val n = minOf(sig.first.size, l.size)
            for (i in 0 until n) {
                l[i] += sig.first[i] * gL
                r[i] += sig.second[i] * gR
            }
            if (room) {
                // room send 在母本取聲像前的立體聲源；此處以雙聲道
                // 均值作單聲道 send（與 iOS 渲染同處理）。
                val mono = DoubleArray(n) { (sig.first[it] + sig.second[it]) * 0.5 }
                addRoom(mono)
            }
        }

        /** 母本 room send：delay 11/16 ms → lowpass 2600/2400 → ×0.14。 */
        private fun addRoom(sig: DoubleArray) {
            val dL = (0.011 * sr).toInt()
            val dR = (0.016 * sr).toInt()
            var lpL = Biquad.lowpass(2600.0, 0.7071, sr)
            var lpR = Biquad.lowpass(2400.0, 0.7071, sr)
            for (i in l.indices) {
                val inL = if (i - dL >= 0 && i - dL < sig.size) sig[i - dL] else 0.0
                val inR = if (i - dR >= 0 && i - dR < sig.size) sig[i - dR] else 0.0
                l[i] += lpL.process(inL) * 0.14
                r[i] += lpR.process(inR) * 0.14
            }
        }
    }

    // MARK: - 濾波器（RBJ；bandpass 為 WebAudio 的恆 0 dB 峰值增益型）

    private class Biquad(
        private val b0: Double, private val b1: Double, private val b2: Double,
        private val a1: Double, private val a2: Double,
    ) {
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x
            y2 = y1; y1 = y
            return y
        }

        companion object {
            fun bandpass(freq: Double, q: Double, sr: Double): Biquad {
                val w = 2 * PI * freq / sr
                val alpha = sin(w) / (2 * q)
                val a0 = 1 + alpha
                return Biquad(
                    alpha / a0, 0.0, -alpha / a0,
                    -2 * cos(w) / a0, (1 - alpha) / a0)
            }

            fun lowpass(freq: Double, q: Double, sr: Double): Biquad {
                val w = 2 * PI * freq / sr
                val alpha = sin(w) / (2 * q)
                val cs = cos(w)
                val a0 = 1 + alpha
                return Biquad(
                    (1 - cs) / 2 / a0, (1 - cs) / a0, (1 - cs) / 2 / a0,
                    -2 * cs / a0, (1 - alpha) / a0)
            }
        }
    }

    // MARK: - 確定性 PRNG（種子化只影響噪聲細節、不影響音色性格）

    private class SplitMix64(private var state: ULong) {
        fun nextUnit(): Double {
            state += 0x9E3779B97F4A7C15uL
            var z = state
            z = (z xor (z shr 30)) * 0xBF58476D1CE4E5B9uL
            z = (z xor (z shr 27)) * 0x94D049BB133111EBuL
            z = z xor (z shr 31)
            return ((z shr 11).toDouble() / (1L shl 53).toDouble()) * 2 - 1
        }
    }
}
