package com.laurent.acousticreference.feature.metronome

import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * 觸覺分級（規格書 §5.4）：iOS Core Haptics 的精細編排在安卓按馬達
 * 能力分級降級，**不因降級改動節拍時序**——分級只影響觸感質地，
 * 拍點時刻由調度核心的目標時刻決定（見 [MetronomeScheduler]）。
 *
 * - T3：primitives 編排（API 30+ 且設備支持）——強度/銳度語義最接近
 *   iOS HapticPatternTable 的 (intensity, sharpness) 參數對。
 * - T2：振幅控制波形（hasAmplitudeControl）——以振幅近似 intensity，
 *   銳度以時長近似（高銳度 = 更短）。
 * - T1：基礎開關震動（固定振幅 oneshot，僅主拍）。
 * - T0：無震動（僅視覺反饋）。
 *
 * 實際檔位由設備檔案（規格書 §6）在運行時落值；[probeTier] 只給
 * 能力查詢的建議值，不覆寫設備檔案。
 */
enum class HapticTier { T0, T1, T2, T3 }

/** 一記 transient 的參數（對照 iOS HapticPatternTable.Transient）。 */
data class HapticTransient(val intensity: Float, val sharpness: Float)

/**
 * iOS HapticPatternTable 的數值對照（強拍 1.0/0.25 沉厚、次強 0.6/0.75、
 * 弱拍 0.35/0.75、細分 0.18/0.75 微觸感、detent 0.35/0.95）。
 */
object BeatHapticPatterns {
    val downbeat = HapticTransient(1.0f, 0.25f)
    val secondaryBeat = HapticTransient(0.6f, 0.75f)
    val weakBeat = HapticTransient(0.35f, 0.75f)
    val subdivision = HapticTransient(0.18f, 0.75f)
    val detent = HapticTransient(0.35f, 0.95f)

    /** 拍點等級 → 圖樣（等級 3 強／2 次強／1 弱；0 靜音不震，由呼叫方排除）。 */
    fun beat(level: Int): HapticTransient = when {
        level >= 3 -> downbeat
        level == 2 -> secondaryBeat
        else -> weakBeat
    }

    /**
     * iOS tap(milliseconds:) 的強度映射：intensity = clamp(ms/45, 0.25, 1)，
     * sharpness 恆 0.55（UI 輕震：切換 6ms、點柱 10ms、達限 12ms 等）。
     */
    fun tap(milliseconds: Double): HapticTransient =
        HapticTransient((milliseconds / 45.0).toFloat().coerceIn(0.25f, 1.0f), 0.55f)

    /** iOS pattern([8, 30, 12])（重置重音）：雙記 transient、間隔 43 ms。 */
    val resetAccentsPattern: List<Pair<Long, HapticTransient>> = listOf(
        0L to HapticTransient(0.30f, 0.9f),
        43L to HapticTransient(0.53f, 0.9f),
    )
}

/**
 * 節拍觸感出口：調度核心以「目標時刻」呼叫（已含藍牙補償），
 * 實現負責在該時刻落震；UI 輕震走 [tapNow] 等即時入口。
 */
interface BeatHaptics {
    /** 主拍（level 1–3）在目標時刻（System.nanoTime 時鐘域）落震。 */
    fun beatAt(level: Int, atNanos: Long)
    /** 細分拍微觸感在目標時刻落震。 */
    fun subdivisionAt(atNanos: Long)
    /** 即時 UI 輕震（iOS tap(ms) 語義）。 */
    fun tapNow(milliseconds: Double)
    /** 步進 detent（BPM 步進鈕）。 */
    fun detentNow()
    /** 雙記圖樣（重置重音）。 */
    fun patternNow(segments: List<Pair<Long, HapticTransient>>)
    /** 引擎啟動預熱（對照 iOS warmUp；無馬達需求時可空轉）。 */
    fun warmUp()
}

/** 無震動實現（T0／測試／預覽）。 */
object NoOpBeatHaptics : BeatHaptics {
    override fun beatAt(level: Int, atNanos: Long) {}
    override fun subdivisionAt(atNanos: Long) {}
    override fun tapNow(milliseconds: Double) {}
    override fun detentNow() {}
    override fun patternNow(segments: List<Pair<Long, HapticTransient>>) {}
    override fun warmUp() {}
}

/**
 * Vibrator 實現：目標時刻以專屬單線程調度器對齊（毫秒級，震動本身
 * 的物理延遲遠大於調度誤差；音頻樣本級精度不由此路徑承擔）。
 * tier 以供應函數注入——設備檔案落值後即時生效，不重建對象。
 */
class VibratorBeatHaptics(
    private val vibrator: Vibrator?,
    private val tierProvider: () -> HapticTier,
) : BeatHaptics {

    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "metro-haptics").apply { isDaemon = true }
        }

    @Volatile
    var enabled: Boolean = true

    override fun warmUp() {
        // 對照 iOS：提前建好播放器池。Vibrator 無等價預熱需求，空轉。
    }

    override fun beatAt(level: Int, atNanos: Long) {
        if (level <= 0) return
        scheduleAt(atNanos) { fire(BeatHapticPatterns.beat(level), mainBeat = true) }
    }

    override fun subdivisionAt(atNanos: Long) {
        scheduleAt(atNanos) { fire(BeatHapticPatterns.subdivision, mainBeat = false) }
    }

    override fun tapNow(milliseconds: Double) {
        fire(BeatHapticPatterns.tap(milliseconds), mainBeat = false)
    }

    override fun detentNow() {
        fire(BeatHapticPatterns.detent, mainBeat = false)
    }

    override fun patternNow(segments: List<Pair<Long, HapticTransient>>) {
        val base = System.nanoTime()
        for ((offsetMs, transient) in segments) {
            scheduleAt(base + offsetMs * 1_000_000L) { fire(transient, mainBeat = false) }
        }
    }

    private fun scheduleAt(atNanos: Long, action: () -> Unit) {
        val delayNs = atNanos - System.nanoTime()
        if (delayNs <= 0) {
            action()
        } else {
            scheduler.schedule({ action() }, delayNs, TimeUnit.NANOSECONDS)
        }
    }

    private fun fire(t: HapticTransient, mainBeat: Boolean) {
        // 例外不冒泡進調度線程（無權限／原語不支援時靜默降級）。
        try { fireInternal(t, mainBeat) } catch (e: Exception) { }
    }

    private fun fireInternal(t: HapticTransient, mainBeat: Boolean) {
        val v = vibrator ?: return
        if (!enabled || !v.hasVibrator()) return
        when (tierProvider()) {
            HapticTier.T0 -> Unit
            HapticTier.T1 -> {
                // 基礎開關：僅主拍、固定時長（強拍略長），無振幅語義。
                if (mainBeat) {
                    v.vibrate(VibrationEffect.createOneShot(if (t.intensity >= 0.9f) 28 else 18,
                        VibrationEffect.DEFAULT_AMPLITUDE))
                }
            }
            HapticTier.T2 -> {
                val amplitude = (t.intensity * 255).roundToInt().coerceIn(1, 255)
                // 銳度以時長近似：高銳度短促、低銳度沉厚略長。
                val durationMs = (30 - (t.sharpness * 16)).roundToInt().coerceIn(10, 32).toLong()
                v.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
            }
            HapticTier.T3 -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // primitives：CLICK 近似高銳度短點、THUD 近似低銳度
                    // 沉厚（API 30 原語集）；強度以 scale 傳遞。
                    val primitive = if (t.sharpness <= 0.4f) {
                        VibrationEffect.Composition.PRIMITIVE_THUD
                    } else {
                        VibrationEffect.Composition.PRIMITIVE_CLICK
                    }
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(primitive, t.intensity.coerceIn(0.01f, 1.0f))
                        .compose()
                    v.vibrate(effect)
                } else {
                    val amplitude = (t.intensity * 255).roundToInt().coerceIn(1, 255)
                    v.vibrate(VibrationEffect.createOneShot(22, amplitude))
                }
            }
        }
    }

    companion object {
        /**
         * 能力查詢建議檔位（設備檔案未命中時的通用檔起點）：
         * API 30+ 且支持 primitives → T3；有振幅控制 → T2；
         * 有馬達 → T1；無馬達 → T0。
         */
        fun probeTier(vibrator: Vibrator?): HapticTier {
            if (vibrator == null || !vibrator.hasVibrator()) return HapticTier.T0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val supported = vibrator.arePrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                    VibrationEffect.Composition.PRIMITIVE_THUD,
                )
                if (supported.all { it }) return HapticTier.T3
            }
            return if (vibrator.hasAmplitudeControl()) HapticTier.T2 else HapticTier.T1
        }
    }
}
