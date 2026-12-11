package com.laurent.acousticreference.feature.instruments

import com.laurent.acousticreference.feature.tuner.PitchMath
import com.laurent.acousticreference.feature.tuner.Temperament
import kotlin.math.log2
import kotlin.math.pow

/**
 * 五極限純律（母本 JUST_CENTS 體系）：音分表、比值表與主音選擇。
 *
 * 母本實現只有音分表（[PitchMath.justIntonationCents]，以主音為原點、
 * 索引為相對 pitch class，值為純律音程相對十二平均律的偏移）。
 * 比值表為同一組音程的五極限比值表示：偏移 = 1200·log2(比值) −
 * pc×100，逐值反推核對與音分表吻合至 0.1（見產出說明）。比值供
 * 顯示用；實際音分計算一律走母本音分表，不以比值重算，避免與
 * 母本出現 0.05 級的取整差。
 */
object JustIntonation {

    /** 五極限比值（相對主音），索引為相對 pitch class（主音 = 0）。 */
    val ratios: List<Pair<Int, Int>> = listOf(
        1 to 1,    // 主音
        16 to 15,  // 小二度
        9 to 8,    // 大二度
        6 to 5,    // 小三度
        5 to 4,    // 大三度
        4 to 3,    // 純四度
        45 to 32,  // 增四度
        3 to 2,    // 純五度
        8 to 5,    // 小六度
        5 to 3,    // 大六度
        9 to 5,    // 小七度
        15 to 8,   // 大七度
    )

    /** 比值 → 音分（僅供核對與顯示；調音計算走 [PitchMath.justIntonationCents]）。 */
    fun centsOfRatio(numerator: Int, denominator: Int): Double =
        1200.0 * log2(numerator.toDouble() / denominator.toDouble())

    /** 主音候選：12 個 pitch class，名稱用母本 NOTE_NAMES 拼法。 */
    val tonicNames: List<String> get() = PitchMath.noteNames

    /**
     * 相對主音的純律偏移（音分）：pc 以 tonicPc 為原點，
     * 與 [PitchMath.temperamentOffsetCents] 同式。
     */
    fun offsetCents(targetMidi: Int, tonicPc: Int): Double =
        PitchMath.temperamentOffsetCents(targetMidi, Temperament.Just, tonicPc)

    /** 純律目標頻率：平均律頻率 × 2^(偏移/1200)（供 Drone／參考音修正）。 */
    fun adjustedFrequency(equalFrequency: Double, targetMidi: Int, tonicPc: Int): Double =
        equalFrequency * 2.0.pow(offsetCents(targetMidi, tonicPc) / 1200.0)
}
