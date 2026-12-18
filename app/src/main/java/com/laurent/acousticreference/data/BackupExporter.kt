package com.laurent.acousticreference.data

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * 備份導出（網頁版兼容信封，與 BackupImporter 同格式）：
 * `{ app: "LAURENT-Acoustic-Reference", v: 1, profile, settings }`，
 * profile／settings 欄位形狀與母本 localStorage 兩段一致，
 * 故安卓導出的備份可被網頁版與 iOS 版匯入（反之亦然）。
 *
 * 口徑（比照 iOS 原生導出端）：
 * - profile 含原生擴展鍵（defaultSubdivision 等），母本匯入端不識別的鍵
 *   只進未映射清單，不影響其匯入；
 * - 母本形狀表達不了的原生持久化欄位（目前節拍器整組、選中樂器、
 *   指針／頻閃、動態取色、pit 主題、tuningHapticsOn、自訂樂器
 *   refTargets／stringNotes／isGuzheng／isCustom、預置 builtin）以原生
 *   擴展鍵一併寫入，令安卓→備份→安卓往返不丟欄；舊版備份缺這些鍵時
 *   匯入端退回原語義（見 BackupImporter），新備份被舊版／網頁版匯入時
 *   擴展鍵只進未映射清單；
 * - 背景圖以 data URL 寫入（≤12 MB）；kind=image 但圖缺失或超限時
 *   不寫 data URL 並置 bgOmitted=true（母本導出端同機制）。
 * 欄位覆蓋由 tools/check_backup_roundtrip.py 靜態核對（state＝export＝import）。
 */
object BackupExporter {

    fun buildJson(state: AppState, bgImageData: ByteArray?): String {
        val envelope = JSONObject()
        envelope.put("app", BackupImporter.EXPECTED_APP_TAG)
        envelope.put("v", 1)
        envelope.put("profile", buildProfile(state, bgImageData, envelope))
        envelope.put("settings", buildSettings(state, bgImageData, envelope))
        return envelope.toString()
    }

    private fun buildProfile(state: AppState, bgImageData: ByteArray?, envelope: JSONObject): JSONObject {
        val p = JSONObject()
        val t = state.tunerSettings
        // 非有限數防線（同 StateJson）：org.json put(Double) 遇 NaN 拋錯，
        // 整份導出會失敗——編碼端先鉗回合法域。
        p.put("defaultA4", TunerSettings.clampA4(t.a4))
        p.put("pitchMode", state.pitchMode.wire)
        p.put("damping", t.damping.wire)
        p.put("tolerance", TunerSettings.clampTolerance(t.toleranceCents))
        p.put("noiseGate", t.noiseGate.wire)
        p.put("droneTimbre", state.droneTimbre.wire)
        p.put("droneFollow", state.droneFollow)
        p.put("temperament", t.temperament.wire)
        p.put("justTonicPc", t.justTonicPc)
        p.put("autoMicOnEnter", state.autoMicOnEnter)
        p.put("favoriteInstIds", JSONArray(state.favoriteInstrumentIds))
        p.put("primaryInstId", state.primaryInstrumentId)
        // 原生擴展：選中樂器與主樂器可不同（母本只有 primary，匯入時
        // selected 被收斂為 primary）；寫出令往返還原選中態。
        p.put("selectedInstId", state.selectedInstrumentId)
        p.put("customInstruments", JSONArray().apply {
            state.customInstruments.forEach { put(encodeWebCustomInstrument(it)) }
        })
        p.put("metroPresets", JSONArray().apply {
            state.metronomeUserPresets.forEach { put(encodeWebPreset(it)) }
        })
        // 節拍器預設參數：以 metronomeDefault 為準，未設默認時導出目前值
        // （母本 profile 恆有此五欄；原生以「預設 ?? 目前」等價呈現）。
        val m = state.metronomeDefault ?: state.metronomeSettings
        p.put("defaultBpm", m.bpm)
        p.put("defaultBeats", m.beatsPerBar)
        p.put("defaultNoteUnit", m.beatUnit)
        p.put("dottedBeat", m.dottedBeat)
        p.put("defaultTimbre", m.timbre.wire)
        p.put("defaultSubdivision", m.subdivision)
        p.put("defaultBeatAccents", JSONArray(m.beatAccents))
        p.put("defaultBluetoothCompMs", m.bluetoothCompMs)
        p.put("defaultGapEnabled", m.gapEnabled)
        p.put("defaultGapSoundBars", m.gapSoundBars)
        p.put("defaultGapSilentBars", m.gapSilentBars)
        p.put("defaultGrouping", JSONObject().apply {
            m.groupingBySignature.forEach { (k, v) -> put(k, JSONArray(v)) }
        })
        // 原生擴展：目前節拍器整組＋預設整組（StateJson 形狀）。
        // 上面 default* 母本形狀只能呈現「預設 ?? 目前」一份，往返會丟
        // 目前值（預設已設時）或把目前值誤升為預設（未設時）；
        // nativeMetronomeDefault 未設默認時寫 JSONObject.NULL 明示 null，
        // 與舊備份「無此鍵」區分（匯入端據此決定是否清除預設）。
        p.put("nativeMetronomeSettings", StateJson.encodeMetronomeSettings(state.metronomeSettings))
        p.put(
            "nativeMetronomeDefault",
            state.metronomeDefault?.let { StateJson.encodeMetronomeSettings(it) } ?: JSONObject.NULL,
        )
        putBackground(p, state, bgImageData, envelope)
        return p
    }

    private fun buildSettings(state: AppState, bgImageData: ByteArray?, envelope: JSONObject): JSONObject {
        val s = JSONObject()
        s.put("lang", state.language.wire)
        s.put("mode", state.appMode.wire)
        s.put("hapticsOn", state.tunerSettings.hapticsOn)
        s.put("soundsOn", state.tunerSettings.soundsOn)
        // 原生擴展：調音觸感開關（母本無此欄，舊裁決不遷移；同機往返
        // 應保留，改走擴展鍵，網頁版匯入只進未映射清單）。
        s.put("tuningHapticsOn", state.tunerSettings.tuningHapticsOn)
        // 母本 themeMode 只有 system/light/dark/custom 四值：pit（樂池暗紅）
        // 為原生專屬態，themeMode 收斂為 dark（最接近的母本語義）供網頁版；
        // 原生擴展 nativeThemeMode 寫精確值，匯回原生時還原 pit。
        s.put("themeMode", when (state.themePreference) {
            AppTheme.SYSTEM -> "system"
            AppTheme.LIGHT -> "light"
            AppTheme.DARK, AppTheme.PIT -> "dark"
            AppTheme.CUSTOM -> "custom"
        })
        s.put("nativeThemeMode", state.themePreference.wire)
        // 原生擴展：指針／頻閃顯示模式、Material You 動態取色（母本無此二欄）。
        s.put("tunerDisplayMode", state.tunerDisplayMode.wire)
        s.put("dynamicColorEnabled", state.dynamicColorEnabled)
        s.put("glassAlpha", state.glassOpacity)
        putBackground(s, state, bgImageData, envelope)
        return s
    }

    /** 背景三欄（兩段同寫，母本形狀）；data URL 超限時改置 envelope.bgOmitted。 */
    private fun putBackground(
        target: JSONObject,
        state: AppState,
        bgImageData: ByteArray?,
        envelope: JSONObject,
    ) {
        target.put("bgKind", state.bgKind)
        target.put("bgColor", state.bgColor)
        if (state.bgKind == "image") {
            if (bgImageData != null && bgImageData.size <= 12 * 1024 * 1024) {
                val dataUrl = "data:image/jpeg;base64," +
                    Base64.encodeToString(bgImageData, Base64.NO_WRAP)
                target.put("customBgDataUrl", dataUrl)
            } else {
                envelope.put("bgOmitted", true)
            }
        }
    }

    /**
     * 母本自訂樂器形狀：{id, cat, catLabel, name, en, keyName, trans, minF, maxF}，
     * 加原生擴展四鍵（refTargets／stringNotes／isGuzheng／isCustom）。
     * refTargets／stringNotes 為 null 時不寫鍵（缺鍵＝null、空陣列＝空清單，
     * 往返不混淆）；網頁版匯入忽略物件內未知鍵。
     */
    private fun encodeWebCustomInstrument(inst: Instrument): JSONObject {
        val o = JSONObject()
        o.put("id", inst.id)
        o.put("cat", inst.category.wire)
        o.put("catLabel", inst.categoryLabel)
        o.put("name", inst.name)
        o.put("en", inst.englishName)
        o.put("keyName", inst.keyName)
        o.put("trans", inst.transposition)
        // 非有限音域消毒（同 StateJson.encodeInstrument）：壞值以 0 寫出，
        // 匯入端以音域判準跳過該筆，不令整份導出拋錯。
        o.put("minF", inst.minFrequency.finiteOr(0.0))
        o.put("maxF", inst.maxFrequency.finiteOr(0.0))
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

    /** 母本 metroPresets 一筆形狀，加原生擴展 builtin（母本形狀無此欄）。 */
    private fun encodeWebPreset(p: MetronomePreset): JSONObject {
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
}
