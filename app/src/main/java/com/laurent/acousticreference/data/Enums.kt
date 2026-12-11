package com.laurent.acousticreference.data

import java.util.Locale

/**
 * 全 App 共用枚舉。raw 值（name）與 iOS 版 Swift 枚舉的 rawValue 逐字對齊，
 * 保證 state JSON 與網頁版備份在欄位值層面同口徑（見 StateJson／BackupImporter）。
 * 出處：iOS 版 Models/TunerSettings.swift、Models/AppStore.swift、Models/L10n.swift。
 */

/** 噪聲門三檔（母本 gateMap）：以置中訊號 RMS 為門檻，低於門檻視為無聲、檢測回絕。 */
enum class NoiseGateProfile(val wire: String, val rmsThreshold: Double) {
    LOW("low", 0.004),
    MID("mid", 0.009),
    HIGH("high", 0.022);

    companion object {
        fun fromWire(value: String?): NoiseGateProfile? =
            entries.firstOrNull { it.wire == value }
    }
}

/** 阻尼（平滑）三檔（母本 dampingCfg）。centsAlphaUnused 僅為參數對照完整性保留，勿用於平滑邏輯（母本音分一律走 spring）。 */
enum class DampingProfile(
    val wire: String,
    val medianWindow: Int,
    val frequencyAlpha: Double,
    val springResponse: Double,
    val centsAlphaUnused: Double,
) {
    FAST("fast", 3, 0.48, 0.16, 0.5),
    BALANCED("balanced", 5, 0.28, 0.22, 0.32),
    SMOOTH("smooth", 7, 0.16, 0.30, 0.18);

    companion object {
        fun fromWire(value: String?): DampingProfile? =
            entries.firstOrNull { it.wire == value }
    }
}

/** 律制（iOS PitchMath.Temperament）：平均律／五極限純律。 */
enum class Temperament(val wire: String) {
    EQUAL("equal"),
    JUST("just");

    companion object {
        fun fromWire(value: String?): Temperament? =
            entries.firstOrNull { it.wire == value }
    }
}

/** 主顯示音名模式（母本 profile.pitchMode）：written 記譜／concert 實音；母本預設 written。 */
enum class PitchMode(val wire: String) {
    WRITTEN("written"),
    CONCERT("concert");

    companion object {
        fun fromWire(value: String?): PitchMode? =
            entries.firstOrNull { it.wire == value }
    }
}

/**
 * App 模式（模式記憶）。母本有 dual（同屏），但 iOS 原生版已取消同屏：
 * 匯入備份的 "dual" 在 BackupImporter 收斂為 TUNER 並記警告（比照 iOS 現行裁決），
 * 本枚舉不設 DUAL，運行時不存在同屏態。
 */
enum class AppMode(val wire: String) {
    TUNER("tuner"),
    METRONOME("metronome");

    companion object {
        fun fromWire(value: String?): AppMode? =
            entries.firstOrNull { it.wire == value }
    }
}

/**
 * 調音主顯示模式。Laurent 定版：預設指針（頻閃有些人看不懂）、頻閃保留可手動改回；
 * 切換順序［指針｜頻閃］，預設的指針在左。
 */
enum class TunerDisplayMode(val wire: String) {
    NEEDLE("needle"),
    STROBE("strobe");

    companion object {
        fun fromWire(value: String?): TunerDisplayMode? =
            entries.firstOrNull { it.wire == value }
    }
}

/**
 * 外觀主題偏好。PIT = 樂池暗紅（iOS 原生專屬態，安卓按規格書 §2 #30 同語義平移為
 * Material 主題變體）；CUSTOM = 自訂背景（純色／圖片，token 由背景亮度判定）。
 */
enum class AppTheme(val wire: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    PIT("pit"),
    CUSTOM("custom");

    /** 顯示名走 L10n 源串（與 iOS AppTheme.displayName 同鍵）。 */
    val displaySourceKey: String
        get() = when (this) {
            SYSTEM -> "跟随系统"
            LIGHT -> "浅色"
            DARK -> "深色"
            PIT -> "乐池暗红"
            CUSTOM -> "自定义"
        }

    companion object {
        fun fromWire(value: String?): AppTheme? =
            entries.firstOrNull { it.wire == value }
    }
}

/** 顯示語言（iOS AppLanguage）：raw 值與母本 lang 值一致；預設 zh-TW。 */
enum class AppLanguage(val wire: String, val displayName: String) {
    ZH_TW("zh-TW", "繁體中文"),
    ZH_CN("zh-CN", "简体中文"),
    EN("en", "English"),
    JA("ja", "日本語"),
    KO("ko", "한국어"),
    DE("de", "Deutsch"),
    FR("fr", "Français"),
    RU("ru", "Русский");

    /** BCP-47 Locale（zh-TW→zh-Hant-TW 的 Locale.forLanguageTag("zh-TW") 即可，本處直用 wire）。 */
    fun toLocale(): Locale = Locale.forLanguageTag(wire)

    /** Android 資源限定符對應的 Locale（與 res/values-* 目錄一致）。 */
    fun resourceLocale(): Locale = when (this) {
        ZH_TW -> Locale.forLanguageTag("zh-TW")
        ZH_CN -> Locale.forLanguageTag("zh-CN")
        else -> Locale.forLanguageTag(wire)
    }

    companion object {
        fun fromWire(value: String?): AppLanguage? =
            entries.firstOrNull { it.wire == value }
    }
}
