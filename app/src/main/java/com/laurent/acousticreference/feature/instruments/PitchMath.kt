package com.laurent.acousticreference.feature.instruments

import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow

/**
 * 音高數學：頻率／MIDI／音名／音分換算。逐項對照 iOS 母本實現
 * `AcousticReference/Models/PitchMath.swift`（其常數再對照網頁版母本）。
 */
object PitchMath {

    /**
     * 母本 NOTE_NAMES。拼寫與母本一致（升降號混用為母本既定拼法，
     * 不是平均律標準拼法，不要自行「修正」）。
     */
    val noteNames: List<String> =
        listOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")

    /**
     * 五極限純律相對十二平均律的音分偏移（母本 JUST_CENTS）。
     * 索引為 pitch class（C = 0）。純律的比值表與主音計算見 [JustIntonation]。
     */
    val justIntonationCents: List<Double> =
        listOf(0.0, 11.7, 3.9, 15.6, -13.7, -2.0, -9.8, 2.0, 13.7, -15.6, 17.6, -11.7)

    /** 母本 exactMidi：69 + 12·log2(f / A4)。 */
    fun exactMidi(frequency: Double, a4: Double): Double =
        69.0 + 12.0 * log2(frequency / a4)

    /** 母本 freqOf：以當前 A4 為基準的 MIDI→頻率。 */
    fun frequency(midi: Double, a4: Double): Double =
        a4 * 2.0.pow((midi - 69.0) / 12.0)

    /** 自訂樂器音域換算專用：固定以 440 為基準，不用當前 A4。 */
    fun frequency440(midi: Double): Double =
        440.0 * 2.0.pow((midi - 69.0) / 12.0)

    /** 母本音名拼法：NOTE_NAMES[midi mod 12] + 八度，八度 = floor(midi / 12) − 1。 */
    fun noteName(midi: Int): String {
        val pc = ((midi % 12) + 12) % 12
        val octave = floor(midi / 12.0).toInt() - 1
        return noteNames[pc] + octave
    }

    /**
     * 母本 noteStringToMidi：音名字串 → MIDI；
     * 格式 ^([A-G])([♯♭#b]?)(-?\d+)$，不合格式回 69（母本原式）。
     */
    fun midi(noteString: String): Int {
        val chars = noteString.toList()
        if (chars.size < 2) return 69
        val base = baseSemitones[chars[0]] ?: return 69
        var semitone = base
        var idx = 1
        if (idx < chars.size) {
            when (chars[idx]) {
                '♯', '#' -> { semitone += 1; idx += 1 }
                '♭', 'b' -> { semitone -= 1; idx += 1 }
                else -> Unit
            }
        }
        if (idx >= chars.size) return 69
        val octaveText = chars.subList(idx, chars.size).joinToString("")
        val octave = octaveText.toIntOrNull() ?: return 69
        return (octave + 1) * 12 + semitone
    }

    private val baseSemitones: Map<Char, Int> = mapOf(
        'C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11,
    )

    /**
     * 母本 temperamentOffsetCents：僅純律（just）時非零；
     * pc 以主音（justTonicPc）為原點。
     */
    fun temperamentOffsetCents(targetMidi: Int, temperament: Temperament, justTonicPc: Int): Double {
        if (temperament != Temperament.JUST) return 0.0
        val pc = (((targetMidi - justTonicPc) % 12) + 12) % 12
        return justIntonationCents[pc]
    }

    /**
     * 母本音分公式：(exactMidi − targetMidi)·100 − 純律偏移，
     * 結果鉗制在 [−50, +50]。
     */
    fun cents(
        exactMidi: Double,
        targetMidi: Int,
        temperament: Temperament,
        justTonicPc: Int,
    ): Double {
        val raw = (exactMidi - targetMidi) * 100.0 -
            temperamentOffsetCents(targetMidi, temperament, justTonicPc)
        return minOf(50.0, maxOf(-50.0, raw))
    }

    /** 四捨五入至整數（對照 Swift rounded()：.5 遠離零）。 */
    internal fun roundHalfAway(x: Double): Int =
        if (x >= 0) floor(x + 0.5).toInt() else -floor(-x + 0.5).toInt()

    /** 供自訂樂器編輯表單反推 MIDI（母本 midiOf(freq, pad)）。 */
    fun midiOf(freq: Double, pad: Double): Int =
        roundHalfAway(69 + 12 * log2((freq / pad) / 440))
}

/** 律制（母本 profile.temperament，預設 equal）。rawValue 與 iOS 一致。 */
enum class Temperament(val rawValue: String) {
    EQUAL("equal"),
    JUST("just");

    companion object {
        fun fromRaw(raw: String?): Temperament =
            entries.firstOrNull { it.rawValue == raw } ?: EQUAL
    }
}
