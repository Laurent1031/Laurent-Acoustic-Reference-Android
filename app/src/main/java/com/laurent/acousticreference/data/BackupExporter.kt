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
 * - profile 含原生擴展七鍵（defaultSubdivision 等），母本匯入端不識別的鍵
 *   只進未映射清單，不影響其匯入；
 * - tuningHapticsOn 為原生專屬開關，不隨備份遷移，不寫入信封；
 * - 背景圖以 data URL 寫入（≤12 MB）；kind=image 但圖缺失或超限時
 *   不寫 data URL 並置 bgOmitted=true（母本導出端同機制）。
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
        p.put("defaultA4", t.a4)
        p.put("pitchMode", state.pitchMode.wire)
        p.put("damping", t.damping.wire)
        p.put("tolerance", t.toleranceCents)
        p.put("noiseGate", t.noiseGate.wire)
        p.put("droneTimbre", state.droneTimbre.wire)
        p.put("droneFollow", state.droneFollow)
        p.put("temperament", t.temperament.wire)
        p.put("justTonicPc", t.justTonicPc)
        p.put("autoMicOnEnter", state.autoMicOnEnter)
        p.put("favoriteInstIds", JSONArray(state.favoriteInstrumentIds))
        p.put("primaryInstId", state.primaryInstrumentId)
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
        putBackground(p, state, bgImageData, envelope)
        return p
    }

    private fun buildSettings(state: AppState, bgImageData: ByteArray?, envelope: JSONObject): JSONObject {
        val s = JSONObject()
        s.put("lang", state.language.wire)
        s.put("mode", state.appMode.wire)
        s.put("hapticsOn", state.tunerSettings.hapticsOn)
        s.put("soundsOn", state.tunerSettings.soundsOn)
        // 母本 themeMode 只有 system/light/dark/custom 四值：pit（樂池暗紅）
        // 為原生專屬態，導出收斂為 dark（最接近的母本語義），匯回原生時不還原 pit。
        s.put("themeMode", when (state.themePreference) {
            AppTheme.SYSTEM -> "system"
            AppTheme.LIGHT -> "light"
            AppTheme.DARK, AppTheme.PIT -> "dark"
            AppTheme.CUSTOM -> "custom"
        })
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

    /** 母本自訂樂器形狀：{id, cat, catLabel, name, en, keyName, trans, minF, maxF}。 */
    private fun encodeWebCustomInstrument(inst: Instrument): JSONObject {
        val o = JSONObject()
        o.put("id", inst.id)
        o.put("cat", inst.category.wire)
        o.put("catLabel", inst.categoryLabel)
        o.put("name", inst.name)
        o.put("en", inst.englishName)
        o.put("keyName", inst.keyName)
        o.put("trans", inst.transposition)
        o.put("minF", inst.minFrequency)
        o.put("maxF", inst.maxFrequency)
        return o
    }

    /** 母本 metroPresets 一筆形狀。 */
    private fun encodeWebPreset(p: MetronomePreset): JSONObject {
        val o = JSONObject()
        o.put("id", p.id)
        o.put("name", p.name)
        o.put("bpm", p.bpm)
        o.put("beats", p.beats)
        o.put("noteUnit", p.noteUnit)
        o.put("subdivision", p.subdivision)
        o.put("timbre", p.timbre.wire)
        return o
    }
}
