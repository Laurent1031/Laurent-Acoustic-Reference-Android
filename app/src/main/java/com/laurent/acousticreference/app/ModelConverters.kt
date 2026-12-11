package com.laurent.acousticreference.app

import com.laurent.acousticreference.data.MetronomePreset as DataPreset
import com.laurent.acousticreference.data.MetronomeSettings as DataMetroSettings
import com.laurent.acousticreference.data.MetronomeTimbre as DataTimbre
import com.laurent.acousticreference.data.Instrument as DataInstrument
import com.laurent.acousticreference.data.Temperament as DataTemperament
import com.laurent.acousticreference.data.TunerDisplayMode as DataDisplayMode
import com.laurent.acousticreference.feature.tuner.TunerDisplayMode as FeatureDisplayMode
import com.laurent.acousticreference.feature.tuner.Temperament as FeatureTemperament
import com.laurent.acousticreference.feature.metronome.MetronomePreset as FeaturePreset
import com.laurent.acousticreference.feature.metronome.MetronomeSettings as FeatureMetroSettings
import com.laurent.acousticreference.feature.metronome.MetronomeTimbre as FeatureTimbre
import com.laurent.acousticreference.feature.instruments.Instrument as FeatureInstrument
import com.laurent.acousticreference.feature.instruments.InstrumentCategory as FeatureCategory
import com.laurent.acousticreference.feature.instruments.InstrumentRefTarget as FeatureRefTarget

/**
 * 邊界轉換器（整合批 2026-12-10）：data 層與 feature 層各有一套
 * 同構模型（節拍器設定／預置／音色、樂器），本檔是兩套之間的
 * 唯一映射點——任何一邊改欄位，只改這裡。轉換全為逐欄拷貝，
 * 不做鉗制／正規化（健全化各層自理：feature 側 MetronomeSettings
 * .sanitize、data 側 StateJson 解碼路徑）。
 *
 * 例外：feature → data 的樂器轉換不在此檔——數據層已有
 * [com.laurent.acousticreference.data.toDataInstrument]（目錄適配
 * 器附帶），組裝層直接復用，不另寫第二份。
 */

// MARK: - 顯示模式（data NEEDLE/STROBE ↔ feature Needle/Strobe）

fun DataDisplayMode.toFeatureDisplayMode(): FeatureDisplayMode = when (this) {
    DataDisplayMode.NEEDLE -> FeatureDisplayMode.Needle
    DataDisplayMode.STROBE -> FeatureDisplayMode.Strobe
}

fun FeatureDisplayMode.toDataDisplayMode(): DataDisplayMode = when (this) {
    FeatureDisplayMode.Needle -> DataDisplayMode.NEEDLE
    FeatureDisplayMode.Strobe -> DataDisplayMode.STROBE
}

// MARK: - 律制（data 枚舉 EQUAL/JUST ↔ feature 枚舉 Equal/Just）

fun DataTemperament.toFeatureTemperament(): FeatureTemperament = when (this) {
    DataTemperament.EQUAL -> FeatureTemperament.Equal
    DataTemperament.JUST -> FeatureTemperament.Just
}

// MARK: - 節拍器音色（兩邊枚舉同名同序，以 wire／rawValue 對齊）

fun DataTimbre.toFeatureTimbre(): FeatureTimbre = FeatureTimbre.fromRaw(wire)

fun FeatureTimbre.toDataTimbre(): DataTimbre =
    DataTimbre.fromWire(rawValue) ?: DataTimbre.WOODBLOCK

// MARK: - 節拍器設定（欄位同名同型；feature 多 countIn 僅執行期欄）

/** data → feature：countIn 恆 false（不落盤，母本同義）。 */
fun DataMetroSettings.toFeatureSettings(): FeatureMetroSettings = FeatureMetroSettings(
    bpm = bpm,
    beatsPerBar = beatsPerBar,
    beatUnit = beatUnit,
    dottedBeat = dottedBeat,
    subdivision = subdivision,
    timbre = timbre.toFeatureTimbre(),
    beatAccents = beatAccents,
    bluetoothCompMs = bluetoothCompMs,
    countIn = false,
    gapEnabled = gapEnabled,
    gapSoundBars = gapSoundBars,
    gapSilentBars = gapSilentBars,
    groupingBySignature = groupingBySignature,
)

/** feature → data：countIn 丟棄（僅執行期狀態，不落盤）。 */
fun FeatureMetroSettings.toDataSettings(): DataMetroSettings = DataMetroSettings(
    bpm = bpm,
    beatsPerBar = beatsPerBar,
    beatUnit = beatUnit,
    dottedBeat = dottedBeat,
    subdivision = subdivision,
    timbre = timbre.toDataTimbre(),
    beatAccents = beatAccents,
    bluetoothCompMs = bluetoothCompMs,
    gapEnabled = gapEnabled,
    gapSoundBars = gapSoundBars,
    gapSilentBars = gapSilentBars,
    groupingBySignature = groupingBySignature,
)

// MARK: - 節拍器預置（欄位一一對應）

fun DataPreset.toFeaturePreset(): FeaturePreset = FeaturePreset(
    id = id,
    name = name,
    bpm = bpm,
    beats = beats,
    noteUnit = noteUnit,
    subdivision = subdivision,
    timbre = timbre.toFeatureTimbre(),
    builtin = builtin,
)

fun FeaturePreset.toDataPreset(): DataPreset = DataPreset(
    id = id,
    name = name,
    bpm = bpm,
    beats = beats,
    noteUnit = noteUnit,
    subdivision = subdivision,
    timbre = timbre.toDataTimbre(),
    builtin = builtin,
)

// MARK: - 樂器（data → feature；反向用 data 層既有 toDataInstrument）

fun DataInstrument.toFeatureInstrument(): FeatureInstrument = FeatureInstrument(
    id = id,
    category = FeatureCategory.fromRaw(category.wire),
    categoryLabel = categoryLabel,
    name = name,
    englishName = englishName,
    keyName = keyName,
    transposition = transposition,
    minFrequency = minFrequency,
    maxFrequency = maxFrequency,
    refTargets = refTargets?.map { FeatureRefTarget(it.note, it.label) },
    stringNotes = stringNotes,
    isGuzheng = isGuzheng,
    isCustom = isCustom,
)
