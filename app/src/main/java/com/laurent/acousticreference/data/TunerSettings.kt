package com.laurent.acousticreference.data

/**
 * 調音器設定快照（對照 iOS TunerSettings）。預設值 = 母本 createDefaultProfile
 * 與 state 初始值：A4 442.0、容差 3.0、阻尼 balanced、噪聲門 mid、律制 equal、
 * 純律主音 pc 0、三個回饋開關皆 true。
 * 解碼容錯與鉗制在 StateJson／BackupImporter 層執行（逐欄退預設），本類只持值與行為。
 */
data class TunerSettings(
    /** A4 基準頻率，範圍 430–450（母本 setA4 鉗制）。 */
    val a4: Double = 442.0,
    /** 準音容差（音分），母本預設 3；匯入端口徑鉗 [0.5, 10]。 */
    val toleranceCents: Double = 3.0,
    val damping: DampingProfile = DampingProfile.BALANCED,
    val noiseGate: NoiseGateProfile = NoiseGateProfile.MID,
    val temperament: Temperament = Temperament.EQUAL,
    /** 純律主音 pitch class（母本 justTonicPc），正規化至 0–11。 */
    val justTonicPc: Int = 0,
    /** 震動回饋總開關（母本 state.hapticsOn）：門控全部觸感輸出。 */
    val hapticsOn: Boolean = true,
    /** UI 音效總開關（母本 state.soundsOn）：與 hapticsOn 為兩個獨立開關。 */
    val soundsOn: Boolean = true,
    /**
     * 調音觸感開關（iOS 原生專屬，母本無）：門控調音專屬觸感層（接近漸強提示、
     * 入容差輕震、鎖定棘輪）。與總開關疊加生效。原生專屬開關，備份走
     * settings 段原生擴展鍵 tuningHapticsOn 遷移（舊備份缺鍵保留現行值）。
     */
    val tuningHapticsOn: Boolean = true,
) {
    /** A4 步進（母本）：±0.5 Hz，先 round 到 0.1，再鉗 [430, 450]。 */
    fun steppedA4(delta: Double): Double {
        val stepped = Math.round((a4 + delta) * 10.0) / 10.0
        return stepped.coerceIn(A4_MIN, A4_MAX)
    }

    companion object {
        const val A4_MIN = 430.0
        const val A4_MAX = 450.0
        const val TOLERANCE_MIN = 0.5
        const val TOLERANCE_MAX = 10.0

        /** A4 讀數點擊循環預設（母本）：[440, 442, 443]。 */
        val A4_PRESETS: List<Double> = listOf(440.0, 442.0, 443.0)

        /** 容差鉗制（匯入端與解碼端口徑）。 */
        fun clampTolerance(value: Double): Double =
            if (value.isFinite()) value.coerceIn(TOLERANCE_MIN, TOLERANCE_MAX) else 3.0

        /** A4 鉗制（母本 setA4）。 */
        fun clampA4(value: Double): Double =
            if (value.isFinite()) value.coerceIn(A4_MIN, A4_MAX) else 442.0

        /** 主音 pc 正規化至 0–11。 */
        fun normalizePc(value: Int): Int = ((value % 12) + 12) % 12
    }
}
