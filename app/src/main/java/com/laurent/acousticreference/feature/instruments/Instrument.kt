package com.laurent.acousticreference.feature.instruments

import com.laurent.acousticreference.feature.tuner.PitchMath
/**
 * 樂器資料模型。逐項對照 iOS 母本實現
 * `AcousticReference/Models/Instrument.swift` 與 `InstrumentRange.swift`
 * （其數值再對照網頁版母本 INSTRUMENTS 表）。內建 40 種不寫死在本檔：
 * 資料真源是 assets/instruments.json（與 iOS Resources/instruments.json
 * 同一抽取源，見 [InstrumentCatalog]）。
 */

/** 樂器分類（母本 INSTRUMENTS 的 cat 與樂器庫分頁）。rawValue 與母本
 * 字串一致；宣告順序即樂器庫分頁順序。 */
enum class InstrumentCategory(val rawValue: String) {
    WESTERN_WIND("western_wind"),
    WESTERN_STR("western_str"),
    CHINESE("chinese"),
    BAND("band"),
    CUSTOM("custom");

    companion object {
        fun fromRaw(raw: String?): InstrumentCategory =
            entries.firstOrNull { it.rawValue == raw } ?: CUSTOM
    }
}

/** 樂器快捷目標音（母本 refTargets 的 {note, label}）。 */
data class InstrumentRefTarget(
    val note: String,
    val label: String,
)

/**
 * 一種樂器（母本 INSTRUMENTS 一筆／自訂樂器一筆，同構）。
 * `name`、`categoryLabel`、refTarget `label` 為 instruments.json 內的
 * zh-TW 渲染值（抽取時查母本 I18N["zh-TW"]）；其餘欄位為母本原值。
 */
data class Instrument(
    val id: String,
    val category: InstrumentCategory,
    /** 母本 catLabel（如 "WOODWIND · 西洋木管"）；自訂樂器恆 "CUSTOM · 自訂樂器"。 */
    val categoryLabel: String,
    val name: String,
    val englishName: String,
    val keyName: String,
    /** 母本 trans：記譜音 midi = 實音 midi − transposition。 */
    val transposition: Int,
    val minFrequency: Double,
    val maxFrequency: Double,
    val refTargets: List<InstrumentRefTarget>? = null,
    val stringNotes: List<String>? = null,
    val isGuzheng: Boolean = false,
    val isCustom: Boolean = false,
) {
    /** 母本 instDisplayName：`${name} · ${en}`。 */
    val displayName: String get() = "$name · $englishName"

    /** 檢測音域（未含古箏調號移調覆寫；覆寫在 InstrumentsStore.effectiveRange）。 */
    val range: InstrumentRange
        get() = InstrumentRange(id, transposition, minFrequency, maxFrequency)
}

/** 樂器庫分頁一筆（分類＋名稱）。 */
data class InstrumentCategoryEntry(
    val category: InstrumentCategory,
    val name: String,
)

/** 樂器檢測音域（母本 InstrumentRange）。 */
data class InstrumentRange(
    val id: String,
    val transposition: Int,
    val minFrequency: Double,
    val maxFrequency: Double,
) {
    /**
     * 傳入檢測器的限幅範圍（母本兩處同式）：
     * minF = max(25, minF × 0.8)、maxF = min(4500, maxF × 1.2)。
     */
    val detectionBounds: Pair<Double, Double>
        get() = maxOf(25.0, minFrequency * 0.8) to minOf(4500.0, maxFrequency * 1.2)

    /**
     * 分析窗大小（母本 pitchWindowFor）：
     * minF < 80 → 16384；< 160 → 8192；否則 4096。
     */
    val analysisWindowSize: Int
        get() = when {
            minFrequency < 80 -> 16384
            minFrequency < 160 -> 8192
            else -> 4096
        }

    companion object {
        /**
         * 自訂樂器音域公式（母本）：minF = max(20, freqOf440(lowMidi) × 0.85)、
         * maxF = freqOf440(highMidi) × 1.15。固定以 440 換算，不用當前 A4。
         */
        fun customRange(
            id: String,
            transposition: Int,
            lowMidi: Int,
            highMidi: Int,
        ): InstrumentRange = InstrumentRange(
            id = id,
            transposition = transposition,
            minFrequency = maxOf(20.0, PitchMath.frequency440(lowMidi.toDouble()) * 0.85),
            maxFrequency = PitchMath.frequency440(highMidi.toDouble()) * 1.15,
        )
    }
}

/** 收藏切換結果（母本 FavoriteToggleOutcome）。 */
enum class FavoriteToggleOutcome { ADDED, REMOVED, REJECTED_MINIMUM }
