package com.laurent.acousticreference.data

/**
 * 落盤快照（對照 iOS AppStateFile，state-v1）。逐欄容錯解碼＋預設值：
 * 任一欄缺失或型別漂移只退回該欄預設，不整份丟棄（StateJson 實現）。
 *
 * 遷移策略（版本演進規則，後續版本必須遵守）：
 * 1. [version] 只在欄位語義不相容時遞增；新增欄位不升版——解碼端缺欄退預設，
 *    舊檔無痛升級（iOS 同式）。
 * 2. 一次性遷移以旗標欄記錄（guzhengFavMigrationDone 等），只翻轉一次，
 *    其後用戶手動改回被尊重。
 * 3. 背景圖不內嵌 JSON（iOS 返修批 5 的教訓：MB 級 base64 令每次設定變更
 *    都付出百毫秒級編碼＋寫盤），圖檔走獨立文件（SettingsRepository 管理）。
 * 4. 解碼整體失敗（檔案損壞）時原檔改名備份保留證據，再退預設（StateJson 不做此事，
 *    由 SettingsRepository.loadStateFile 負責）。
 */
data class AppState(
    val version: Int = CURRENT_VERSION,
    val tunerSettings: TunerSettings = TunerSettings(),
    val pitchMode: PitchMode = PitchMode.WRITTEN,
    val selectedInstrumentId: String = "alto_sax",
    val favoriteInstrumentIds: List<String> = listOf("alto_sax", "piano", "violin"),
    val customInstruments: List<Instrument> = emptyList(),
    val droneTimbre: DroneTimbre = DroneTimbre.OBOE,
    /** Drone 音高跟隨（Laurent 定版：默認關）。 */
    val droneFollow: Boolean = false,
    val metronomeSettings: MetronomeSettings = MetronomeSettings(),
    val metronomeUserPresets: List<MetronomePreset> = emptyList(),
    /** 模式記憶（冷啟動落點恆 TUNER 由啟動流程收斂，不寫回此欄的語義）。 */
    val appMode: AppMode = AppMode.TUNER,
    val tunerDisplayMode: TunerDisplayMode = TunerDisplayMode.NEEDLE,
    val themePreference: AppTheme = AppTheme.SYSTEM,
    /**
     * Material You 動態取色（Laurent 2026-12-11 定版：預設開啟）。
     * 僅影響 Material ColorScheme 容器／表面色；判讀信號色
     * （準音綠／偏高橙／針色，TunerPalette）恆不參與。關閉回品牌藍。
     * PIT／CUSTOM 主題恆走各自方案，不受此開關影響。舊存檔缺欄退 true。
     */
    val dynamicColorEnabled: Boolean = true,
    /** 顯示語言（母本 state.lang，預設 zh-TW）。 */
    val language: AppLanguage = AppLanguage.ZH_TW,
    /** 玻璃不透明度（母本 state.glassAlpha，8–96、預設 50；安卓映射為玻璃強度，規格書 §2 #17）。 */
    val glassOpacity: Int = 50,
    /** 預設啟動主樂器（母本 profile.primaryInstId）。 */
    val primaryInstrumentId: String = "alto_sax",
    /** 自動開啟麥克風（Laurent 指示：默認開啟 App 即自動開麥）。 */
    val autoMicOnEnter: Boolean = true,
    /** 節拍器預設參數快照：null = 用戶未按過「設為默認」，啟動沿用上次值。 */
    val metronomeDefault: MetronomeSettings? = null,
    /** 自訂背景種類：""／"color"／"image"（母本 bgKind 原值）；僅 themePreference == CUSTOM 時生效。 */
    val bgKind: String = "",
    /** 純色背景色票（母本 bgColor，#RRGGBB；"" = 未設）。 */
    val bgColor: String = "",
    // 一次性遷移旗標：
    val guzhengFavMigrationDone: Boolean = false,
    val displayModeV9Migrated: Boolean = false,
    val autoMicDefaultV15Migrated: Boolean = false,
) {
    companion object {
        const val CURRENT_VERSION = 1
        const val GLASS_MIN = 8
        const val GLASS_MAX = 96

        fun clampGlass(value: Int): Int = value.coerceIn(GLASS_MIN, GLASS_MAX)

        /** 純函數：#RRGGBB 解析（供匯入器與背景邏輯共用，比照 iOS AppStore.parseHexColor）。 */
        fun parseHexColor(string: String): Int? {
            var s = string.trim()
            if (s.startsWith("#")) s = s.substring(1)
            if (s.length != 6) return null
            if (!s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            return s.toIntOrNull(16)
        }

        fun normalizedColor(input: String): String? =
            parseHexColor(input)?.let { "#%06X".format(java.util.Locale.US, it) }

        /**
         * sRGB 相對亮度（WCAG 式，分段線性化後加權；比照 iOS 返修批 4 的修正版，
         * 不用母本的線性加權近似）。黑白字對比交叉點 L ≈ 0.179，閾值取 0.18：
         * 高於此用深字、低於此用白字。
         */
        fun hexLuminance(hex: Int): Double {
            val r = linearize(((hex shr 16) and 0xFF) / 255.0)
            val g = linearize(((hex shr 8) and 0xFF) / 255.0)
            val b = linearize((hex and 0xFF) / 255.0)
            return 0.2126 * r + 0.7152 * g + 0.0722 * b
        }

        private fun linearize(c: Double): Double =
            if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
    }
}

/** 收藏切換結果（母本 toggleFavoriteInstrument）：加入／移除／因「至少保留 1 個」被拒。 */
enum class FavoriteToggleOutcome { ADDED, REMOVED, REJECTED_MINIMUM }
