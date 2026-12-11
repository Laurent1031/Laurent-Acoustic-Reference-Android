package com.laurent.acousticreference.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * AppState ⇄ JSON 編解碼（org.json，Android 內建，零新增依賴）。
 * 欄位名與 iOS state-v1.json 逐字對齊（camelCase），兩邊檔案形狀同構、便於對照審計；
 * 實際存儲位置不同（安卓存於 DataStore 的單一字串欄，見 SettingsRepository）。
 *
 * 解碼紀律（比照 iOS 返修批 7・C1/C2/C13）：
 * - 逐欄容錯：欄位存在但型別不符／枚舉值無法識別 → 只退該欄預設，不整份失敗；
 * - 數值鉗制：a4 [430,450]、容差 [0.5,10]、玻璃 [8,96]、bpm／拍數／細分等沿 UI 既有範圍；
 * - 陣列逐筆容錯：自訂樂器／用戶預置壞一筆只丟該筆；
 * - 只有 JSON 本身不是物件時才整體回 null（呼叫端走損壞備份路徑）。
 */
object StateJson {

    fun encode(state: AppState): String {
        val o = JSONObject()
        o.put("version", state.version)
        o.put("tunerSettings", encodeTunerSettings(state.tunerSettings))
        o.put("pitchMode", state.pitchMode.wire)
        o.put("selectedInstrumentId", state.selectedInstrumentId)
        o.put("favoriteInstrumentIds", JSONArray(state.favoriteInstrumentIds))
        o.put("customInstruments", JSONArray().apply {
            state.customInstruments.forEach { put(encodeInstrument(it)) }
        })
        o.put("droneTimbre", state.droneTimbre.wire)
        o.put("droneFollow", state.droneFollow)
        o.put("metronomeSettings", encodeMetronomeSettings(state.metronomeSettings))
        o.put("metronomeUserPresets", JSONArray().apply {
            state.metronomeUserPresets.forEach { put(encodePreset(it)) }
        })
        o.put("appMode", state.appMode.wire)
        o.put("tunerDisplayMode", state.tunerDisplayMode.wire)
        o.put("themePreference", state.themePreference.wire)
        o.put("dynamicColorEnabled", state.dynamicColorEnabled)
        o.put("language", state.language.wire)
        o.put("glassOpacity", state.glassOpacity)
        o.put("primaryInstrumentId", state.primaryInstrumentId)
        o.put("autoMicOnEnter", state.autoMicOnEnter)
        state.metronomeDefault?.let { o.put("metronomeDefault", encodeMetronomeSettings(it)) }
        o.put("bgKind", state.bgKind)
        o.put("bgColor", state.bgColor)
        o.put("guzhengFavMigrationDone", state.guzhengFavMigrationDone)
        o.put("displayModeV9Migrated", state.displayModeV9Migrated)
        o.put("autoMicDefaultV15Migrated", state.autoMicDefaultV15Migrated)
        return o.toString()
    }

    /** 解碼；JSON 非物件回 null。逐欄容錯，見類註解。 */
    fun decode(text: String): AppState? {
        val o = try { JSONObject(text) } catch (e: Exception) { return null }
        val d = AppState()
        val selected = o.optStringOrNull("selectedInstrumentId") ?: d.selectedInstrumentId
        return AppState(
            version = o.optIntOrNull("version") ?: d.version,
            tunerSettings = o.optJSONObject("tunerSettings")?.let { decodeTunerSettings(it) }
                ?: d.tunerSettings,
            pitchMode = PitchMode.fromWire(o.optStringOrNull("pitchMode")) ?: d.pitchMode,
            selectedInstrumentId = selected,
            favoriteInstrumentIds = o.optStringList("favoriteInstrumentIds")
                ?: d.favoriteInstrumentIds,
            customInstruments = o.optJSONArray("customInstruments")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let { decodeInstrument(it) }
                }
            } ?: d.customInstruments,
            droneTimbre = DroneTimbre.fromWire(o.optStringOrNull("droneTimbre")) ?: d.droneTimbre,
            droneFollow = o.optBooleanOrNull("droneFollow") ?: d.droneFollow,
            metronomeSettings = o.optJSONObject("metronomeSettings")?.let { decodeMetronomeSettings(it) }
                ?: d.metronomeSettings,
            metronomeUserPresets = o.optJSONArray("metronomeUserPresets")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let { decodePreset(it) }
                }
            } ?: d.metronomeUserPresets,
            appMode = AppMode.fromWire(o.optStringOrNull("appMode")) ?: d.appMode,
            tunerDisplayMode = TunerDisplayMode.fromWire(o.optStringOrNull("tunerDisplayMode"))
                ?: d.tunerDisplayMode,
            themePreference = AppTheme.fromWire(o.optStringOrNull("themePreference"))
                ?: d.themePreference,
            dynamicColorEnabled = o.optBooleanOrNull("dynamicColorEnabled")
                ?: d.dynamicColorEnabled,
            language = AppLanguage.fromWire(o.optStringOrNull("language")) ?: d.language,
            glassOpacity = AppState.clampGlass(o.optIntOrNull("glassOpacity") ?: d.glassOpacity),
            // 主樂器缺欄時以 selectedInstrumentId 為遷移預設（iOS 同式）。
            primaryInstrumentId = o.optStringOrNull("primaryInstrumentId") ?: selected,
            autoMicOnEnter = o.optBooleanOrNull("autoMicOnEnter") ?: d.autoMicOnEnter,
            metronomeDefault = o.optJSONObject("metronomeDefault")?.let { decodeMetronomeSettings(it) },
            bgKind = o.optStringOrNull("bgKind") ?: d.bgKind,
            bgColor = o.optStringOrNull("bgColor") ?: d.bgColor,
            guzhengFavMigrationDone = o.optBooleanOrNull("guzhengFavMigrationDone")
                ?: d.guzhengFavMigrationDone,
            displayModeV9Migrated = o.optBooleanOrNull("displayModeV9Migrated")
                ?: d.displayModeV9Migrated,
            autoMicDefaultV15Migrated = o.optBooleanOrNull("autoMicDefaultV15Migrated")
                ?: d.autoMicDefaultV15Migrated,
        )
    }

    // MARK: TunerSettings

    fun encodeTunerSettings(s: TunerSettings): JSONObject {
        val o = JSONObject()
        // 非有限數防線：org.json put(Double) 遇 NaN／Infinity 拋
        // JSONException，整份落盤會靜默失敗——編碼端先鉗回合法域。
        o.put("a4", TunerSettings.clampA4(s.a4))
        o.put("toleranceCents", TunerSettings.clampTolerance(s.toleranceCents))
        o.put("damping", s.damping.wire)
        o.put("noiseGate", s.noiseGate.wire)
        o.put("temperament", s.temperament.wire)
        o.put("justTonicPc", s.justTonicPc)
        o.put("hapticsOn", s.hapticsOn)
        o.put("soundsOn", s.soundsOn)
        o.put("tuningHapticsOn", s.tuningHapticsOn)
        return o
    }

    fun decodeTunerSettings(o: JSONObject): TunerSettings {
        val d = TunerSettings()
        return TunerSettings(
            a4 = TunerSettings.clampA4(o.optDoubleOrNull("a4") ?: d.a4),
            toleranceCents = TunerSettings.clampTolerance(
                o.optDoubleOrNull("toleranceCents") ?: d.toleranceCents),
            damping = DampingProfile.fromWire(o.optStringOrNull("damping")) ?: d.damping,
            noiseGate = NoiseGateProfile.fromWire(o.optStringOrNull("noiseGate")) ?: d.noiseGate,
            temperament = Temperament.fromWire(o.optStringOrNull("temperament")) ?: d.temperament,
            justTonicPc = TunerSettings.normalizePc(o.optIntOrNull("justTonicPc") ?: d.justTonicPc),
            hapticsOn = o.optBooleanOrNull("hapticsOn") ?: d.hapticsOn,
            soundsOn = o.optBooleanOrNull("soundsOn") ?: d.soundsOn,
            tuningHapticsOn = o.optBooleanOrNull("tuningHapticsOn") ?: d.tuningHapticsOn,
        )
    }

    // MARK: MetronomeSettings（countIn 不落盤，母本同）

    fun encodeMetronomeSettings(s: MetronomeSettings): JSONObject {
        val o = JSONObject()
        o.put("bpm", s.bpm)
        o.put("beatsPerBar", s.beatsPerBar)
        o.put("beatUnit", s.beatUnit)
        o.put("dottedBeat", s.dottedBeat)
        o.put("subdivision", s.subdivision)
        o.put("timbre", s.timbre.wire)
        o.put("beatAccents", JSONArray(s.beatAccents))
        o.put("bluetoothCompMs", s.bluetoothCompMs)
        o.put("gapEnabled", s.gapEnabled)
        o.put("gapSoundBars", s.gapSoundBars)
        o.put("gapSilentBars", s.gapSilentBars)
        o.put("groupingBySignature", JSONObject().apply {
            s.groupingBySignature.forEach { (k, v) -> put(k, JSONArray(v)) }
        })
        return o
    }

    fun decodeMetronomeSettings(o: JSONObject): MetronomeSettings {
        val d = MetronomeSettings()
        val beats = (o.optIntOrNull("beatsPerBar") ?: d.beatsPerBar).coerceIn(1, 12)
        val rawUnit = o.optIntOrNull("beatUnit") ?: d.beatUnit
        val unit = if (rawUnit in MetronomeSettings.VALID_BEAT_UNITS) rawUnit else 4
        val dotted = o.optBooleanOrNull("dottedBeat") ?: d.dottedBeat
        val bpmCap = if (dotted && unit == 8) MetronomeSettings.BPM_MAX_DOTTED
            else MetronomeSettings.BPM_MAX
        val rawAccents = o.optIntList("beatAccents")
        val groupingRaw = mutableMapOf<String, List<Int>>()
        o.optJSONObject("groupingBySignature")?.let { g ->
            val keys = g.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                g.optJSONArray(k)?.let { arr ->
                    groupingRaw[k] = (0 until arr.length()).map { arr.optInt(it) }
                }
            }
        }
        return MetronomeSettings(
            bpm = (o.optIntOrNull("bpm") ?: d.bpm).coerceIn(MetronomeSettings.BPM_MIN, bpmCap),
            beatsPerBar = beats,
            beatUnit = unit,
            dottedBeat = dotted,
            subdivision = (o.optIntOrNull("subdivision") ?: d.subdivision).coerceIn(1, 5),
            timbre = MetronomeTimbre.fromWire(o.optStringOrNull("timbre")) ?: d.timbre,
            beatAccents = if (rawAccents != null)
                MetronomeSettings.normalizedAccents(rawAccents, beats, unit)
            else MetronomeSettings.defaultAccents(beats, unit),
            bluetoothCompMs = (o.optIntOrNull("bluetoothCompMs") ?: d.bluetoothCompMs)
                .coerceIn(0, 300),
            gapEnabled = o.optBooleanOrNull("gapEnabled") ?: d.gapEnabled,
            gapSoundBars = (o.optIntOrNull("gapSoundBars") ?: d.gapSoundBars).coerceIn(1, 16),
            gapSilentBars = (o.optIntOrNull("gapSilentBars") ?: d.gapSilentBars).coerceIn(1, 16),
            groupingBySignature = MetronomeSettings.sanitizedGrouping(groupingRaw),
        )
    }

    // MARK: MetronomePreset

    fun encodePreset(p: MetronomePreset): JSONObject {
        val o = JSONObject()
        o.put("id", p.id)
        o.put("name", p.name)
        o.put("bpm", p.bpm)
        o.put("beats", p.beats)
        o.put("noteUnit", p.noteUnit)
        o.put("subdivision", p.subdivision)
        o.put("timbre", p.timbre.wire)
        o.put("builtin", p.builtin)
        return o
    }

    /** 逐筆容錯：id／name 缺失整筆回 null（呼叫端丟棄該筆）。 */
    fun decodePreset(o: JSONObject): MetronomePreset? {
        val id = o.optStringOrNull("id")?.takeIf { it.isNotEmpty() } ?: return null
        val name = o.optStringOrNull("name")?.takeIf { it.isNotEmpty() } ?: return null
        val unit = o.optIntOrNull("noteUnit") ?: 4
        return MetronomePreset(
            id = id, name = name,
            bpm = (o.optIntOrNull("bpm") ?: 120).coerceIn(20, 300),
            beats = (o.optIntOrNull("beats") ?: 4).coerceIn(1, 12),
            noteUnit = if (unit in MetronomeSettings.VALID_BEAT_UNITS) unit else 4,
            subdivision = (o.optIntOrNull("subdivision") ?: 1).coerceIn(1, 5),
            timbre = MetronomeTimbre.fromWire(o.optStringOrNull("timbre"))
                ?: MetronomeTimbre.WOODBLOCK,
            builtin = o.optBooleanOrNull("builtin") ?: false,
        )
    }

    // MARK: Instrument（內部存儲形狀；iOS state 內的自訂樂器同欄位名）

    fun encodeInstrument(inst: Instrument): JSONObject {
        val o = JSONObject()
        o.put("id", inst.id)
        o.put("category", inst.category.wire)
        o.put("categoryLabel", inst.categoryLabel)
        o.put("name", inst.name)
        o.put("englishName", inst.englishName)
        o.put("keyName", inst.keyName)
        o.put("transposition", inst.transposition)
        // 非有限音域不得令整份 encode 拋錯（見 encodeTunerSettings 註）；
        // 壞值以 0 落盤，解碼端再以 min>0 判準丟棄該筆。
        o.put("minFrequency", inst.minFrequency.finiteOr(0.0))
        o.put("maxFrequency", inst.maxFrequency.finiteOr(0.0))
        inst.refTargets?.let { targets ->
            o.put("refTargets", JSONArray().apply {
                targets.forEach { t ->
                    put(JSONObject().apply {
                        put("note", t.note)
                        put("label", t.label)
                    })
                }
            })
        }
        inst.stringNotes?.let { o.put("stringNotes", JSONArray(it)) }
        o.put("isGuzheng", inst.isGuzheng)
        o.put("isCustom", inst.isCustom)
        return o
    }

    /** 逐筆容錯：id 空或音域反轉整筆回 null（語義健全化在 Repository 再做去重）。 */
    fun decodeInstrument(o: JSONObject): Instrument? {
        val id = o.optStringOrNull("id")?.takeIf { it.isNotEmpty() } ?: return null
        val minF = o.optDoubleOrNull("minFrequency") ?: return null
        val maxF = o.optDoubleOrNull("maxFrequency") ?: return null
        // NaN 比較恆 false，只查 maxF<=minF 擋不住非有限數（optDoubleOrNull
        // 已擋，此處再明文守 min>0 的語義域）。
        if (minF <= 0.0 || maxF <= minF) return null
        val targets = o.optJSONArray("refTargets")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { t ->
                    val note = t.optStringOrNull("note")
                    val label = t.optStringOrNull("label")
                    if (note != null && label != null) InstrumentRefTarget(note, label) else null
                }
            }
        }
        return Instrument(
            id = id,
            category = InstrumentCategory.fromWire(o.optStringOrNull("category"))
                ?: InstrumentCategory.CUSTOM,
            categoryLabel = o.optStringOrNull("categoryLabel") ?: "CUSTOM · 自訂樂器",
            name = o.optStringOrNull("name") ?: return null,
            englishName = o.optStringOrNull("englishName") ?: "",
            keyName = o.optStringOrNull("keyName") ?: "",
            transposition = o.optIntOrNull("transposition") ?: 0,
            minFrequency = minF,
            maxFrequency = maxF,
            refTargets = targets,
            stringNotes = o.optStringList("stringNotes"),
            isGuzheng = o.optBooleanOrNull("isGuzheng") ?: false,
            isCustom = o.optBooleanOrNull("isCustom") ?: true,
        )
    }
}

// MARK: org.json 容錯讀取（opt* 系列在型別不符時會靜默轉型，此處嚴格判型：不符回 null）

internal fun JSONObject.optStringOrNull(key: String): String? =
    if (has(key) && !isNull(key)) opt(key) as? String else null

internal fun JSONObject.optIntOrNull(key: String): Int? =
    when (val v = if (has(key) && !isNull(key)) opt(key) else null) {
        // 非有限／超 Int 域的浮點不得靜默截斷成 0 或飽和值，退該欄預設。
        is Number -> v.toDouble().takeIf {
            it.isFinite() && it >= Int.MIN_VALUE.toDouble() && it <= Int.MAX_VALUE.toDouble()
        }?.toInt()
        else -> null
    }

internal fun JSONObject.optDoubleOrNull(key: String): Double? =
    when (val v = if (has(key) && !isNull(key)) opt(key) else null) {
        // NaN／Infinity 一律視為壞值（退預設），不進狀態。
        is Number -> v.toDouble().takeIf { it.isFinite() }
        else -> null
    }

/** 編碼端消毒：非有限數回落 fallback，保證 org.json put(Double) 不拋錯。 */
internal fun Double.finiteOr(fallback: Double): Double =
    if (isFinite()) this else fallback

internal fun JSONObject.optBooleanOrNull(key: String): Boolean? =
    if (has(key) && !isNull(key)) opt(key) as? Boolean else null

internal fun JSONObject.optStringList(key: String): List<String>? {
    val arr = optJSONArray(key) ?: return null
    val out = ArrayList<String>(arr.length())
    for (i in 0 until arr.length()) {
        val v = arr.opt(i) as? String ?: return null
        out.add(v)
    }
    return out
}

internal fun JSONObject.optIntList(key: String): List<Int>? {
    val arr = optJSONArray(key) ?: return null
    val out = ArrayList<Int>(arr.length())
    for (i in 0 until arr.length()) {
        val v = arr.opt(i) as? Number ?: return null
        val d = v.toDouble()
        if (!d.isFinite() || d < Int.MIN_VALUE.toDouble() || d > Int.MAX_VALUE.toDouble()) {
            return null
        }
        out.add(d.toInt())
    }
    return out
}
