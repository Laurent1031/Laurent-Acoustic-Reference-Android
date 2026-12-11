package com.laurent.acousticreference.feature.tuner

import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow

/**
 * 律制（對照 iOS Temperament：equal 預設／just 五極限純律）。
 * rawValue 與母本／data.Temperament 的 wire 值一致，供樂器庫側
 * 原 instruments.PitchMath 的 fromRaw 語義平移（合併批 2026-12-11）。
 */
enum class Temperament(val rawValue: String) {
    Equal("equal"),
    Just("just");

    companion object {
        fun fromRaw(raw: String?): Temperament =
            entries.firstOrNull { it.rawValue == raw } ?: Equal
    }
}

/**
 * 音高數學（全 App 唯一一份，合併批 2026-12-11）：原 feature/tuner
 * 與 feature/instruments 各有一份重複實現，現以本檔為唯一真源
 * （audio 線已引用本包，合併不觸碰 audio）；樂器庫專用函數
 * （frequency440／midi 字串解析／midiOf／roundHalfAway）自
 * instruments 版併入，公式與常數逐值不變。
 * 逐項對照 iOS `PitchMath`（其本身逐項對照網頁母本）；公式與
 * 常數不許自行「修正」——音名拼寫是母本既定拼法（升降號混用），
 * 純律偏移表是母本 JUST_CENTS 原值。
 */
object PitchMath {

    /** 母本 NOTE_NAMES：索引為 pitch class（C = 0）。 */
    val noteNames = listOf(
        "C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B",
    )

    /** 五極限純律相對十二平均律的音分偏移（母本 JUST_CENTS），索引為相對主音的 pc。 */
    val justIntonationCents = doubleArrayOf(
        0.0, 11.7, 3.9, 15.6, -13.7, -2.0, -9.8, 2.0, 13.7, -15.6, 17.6, -11.7,
    )

    /** 唱名（相對 C 的半音唱名，假數據源與音名行籤用；正式唱名隨樂器／調號於樂器層給）。 */
    val solfegeNames = listOf(
        "Do", "Di", "Re", "Ri", "Mi", "Fa", "Fi", "Sol", "Si", "La", "Li", "Ti",
    )

    /** exactMidi = 69 + 12·log2(f / A4)。 */
    fun exactMidi(frequency: Double, a4: Double): Double =
        69.0 + 12.0 * log2(frequency / a4)

    /** MIDI → 頻率（以當前 A4 為基準）。 */
    fun frequency(midi: Double, a4: Double): Double =
        a4 * 2.0.pow((midi - 69.0) / 12.0)

    /** 自訂樂器音域換算專用：固定以 440 為基準，不用當前 A4。 */
    fun frequency440(midi: Double): Double =
        440.0 * 2.0.pow((midi - 69.0) / 12.0)

    /** 音名拼法：NOTE_NAMES[midi mod 12] + 八度，八度 = floor(midi/12) − 1。 */
    fun noteName(midi: Int): String {
        val pc = ((midi % 12) + 12) % 12
        val octave = floor(midi / 12.0).toInt() - 1
        return noteNames[pc] + octave
    }

    /** 八度數字（音名行的大字與八度分開排版，iOS 同）。 */
    fun octave(midi: Int): Int = floor(midi / 12.0).toInt() - 1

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

    /** 四捨五入至整數（對照 Swift rounded()：.5 遠離零）。 */
    internal fun roundHalfAway(x: Double): Int =
        if (x >= 0) floor(x + 0.5).toInt() else -floor(-x + 0.5).toInt()

    /** 供自訂樂器編輯表單反推 MIDI（母本 midiOf(freq, pad)）。 */
    fun midiOf(freq: Double, pad: Double): Int =
        roundHalfAway(69 + 12 * log2((freq / pad) / 440))

    /** 純律偏移：僅 Just 時非零，pc 以主音 justTonicPc 為原點。 */
    fun temperamentOffsetCents(targetMidi: Int, temperament: Temperament, justTonicPc: Int): Double {
        if (temperament != Temperament.Just) return 0.0
        val pc = (((targetMidi - justTonicPc) % 12) + 12) % 12
        return justIntonationCents[pc]
    }

    /** 音分公式：(exactMidi − targetMidi)·100 − 純律偏移，鉗制 [−50, +50]。 */
    fun cents(exactMidi: Double, targetMidi: Int, temperament: Temperament, justTonicPc: Int): Double {
        val raw = (exactMidi - targetMidi) * 100.0 -
            temperamentOffsetCents(targetMidi, temperament, justTonicPc)
        return raw.coerceIn(-50.0, 50.0)
    }
}
