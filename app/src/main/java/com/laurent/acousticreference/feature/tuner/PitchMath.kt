package com.laurent.acousticreference.feature.tuner

import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow

/** 律制（對照 iOS Temperament：equal 預設／just 五極限純律）。 */
enum class Temperament { Equal, Just }

/**
 * 音高數學：逐項對照 iOS `PitchMath`（其本身逐項對照網頁母本）。
 * 公式與常數不許自行「修正」——音名拼寫是母本既定拼法（升降號
 * 混用），純律偏移表是母本 JUST_CENTS 原值。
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

    /** 音名拼法：NOTE_NAMES[midi mod 12] + 八度，八度 = floor(midi/12) − 1。 */
    fun noteName(midi: Int): String {
        val pc = ((midi % 12) + 12) % 12
        val octave = floor(midi / 12.0).toInt() - 1
        return noteNames[pc] + octave
    }

    /** 八度數字（音名行的大字與八度分開排版，iOS 同）。 */
    fun octave(midi: Int): Int = floor(midi / 12.0).toInt() - 1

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
