package com.laurent.acousticreference.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * 調音語義色票：逐值對照 iOS 版 `TunerTheme`（dark／light／pit 三套調色盤）。
 *
 * 這是「功能色」的單一真源——accent／ok／sharp／needle／文字層級／警示色
 * 不隨 Material You 動態取色漂移（狀態色被壁紙染色會破壞判讀，見 Theme.kt
 * 動態取色雙軌說明）；Material 3 ColorScheme 只承載容器／表面類角色色，
 * 兩者在本檔與 Theme.kt 之間分工，不互相覆蓋。
 *
 * 色值出處（iOS TunerTheme.swift）：
 * - dark：accent #77C3FF、ok #56E5B2、needle #EDF5FD（品牌藍深色值，規格 §2 #18）
 * - light：accent #095FA8、ok #008563、okText #00694E（淺色準音字色與 ok 分開）
 * - pit（樂池暗紅）：整體亮度壓低、色相收進紅—橙紅段；ok 用最亮朱紅
 *   #FF5A36 與 accent 深紅 #E47769 拉開亮度差，單色環境中靠亮度分辨準音；
 *   sharp 反用深紅 #C25545（偏高弧段在暗背景呈暗紅，與 ok 的亮成對照）。
 * 背景漸層：dark 頂 #17171A → #000；light #FFFFFF → #F2F2F7；
 * pit 頂 #140404 → #000（iOS 以徑向漸層近似，本版 TunerBackground 同）。
 */
@Immutable
data class TunerPalette(
    val isDark: Boolean,
    val isPit: Boolean,
    val accent: Color,
    val ok: Color,
    /** 音名大字在準音／鎖定時的顏色（淺色與 ok 不同，iOS 同義）。 */
    val okText: Color,
    val needle: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    /** 偏差弧偏高色（母本 #FFB061 寫死，雙主題同；iOS sharp）。 */
    val sharp: Color,
    val warn: Color,
    /** 削波警示色：dark #FF453A／light #D70015／pit #FF7847。 */
    val clipWarning: Color,
    /** 頁面背景漸層兩端（頂 → 底）。 */
    val backgroundTop: Color,
    val backgroundBottom: Color,
    /** 玻璃 tint 基色：dark #26262A／light 白／pit #1A0909（iOS glass tint 色版）。 */
    val glassTint: Color,
    /** 軌跡底色（iOS PitchTraceView 背景：深 7,10,16 @ .72／淺 15,23,42 @ .045）。 */
    val traceBackground: Color,
    val traceBorder: Color,
) {
    companion object {
        val Dark = TunerPalette(
            isDark = true,
            isPit = false,
            accent = Color(0xFF77C3FF),
            ok = Color(0xFF56E5B2),
            okText = Color(0xFF56E5B2),
            needle = Color(0xFFEDF5FD),
            textPrimary = Color(0xFFEDF5FD),
            // iOS：235,235,245 @ 0.60／0.55（muted 經五維審計由 0.34 升 0.55 保 AA）
            textSecondary = Color(0xFFC4D6E7),
            textMuted = Color(0xFF9FB5C9),
            sharp = Color(0xFFFFB061),
            warn = Color(0xFFFFD60A),
            clipWarning = Color(0xFFFF453A),
            backgroundTop = Color(0xFF162F46),
            backgroundBottom = Color(0xFF08111D),
            glassTint = Color(0xFF1A3045),
            traceBackground = Color(red = 7, green = 10, blue = 16, alpha = 184),
            traceBorder = Color.White.copy(alpha = 0.08f),
        )

        val Light = TunerPalette(
            isDark = false,
            isPit = false,
            accent = Color(0xFF095FA8),
            ok = Color(0xFF008563),
            okText = Color(0xFF00694E),
            needle = Color(0xFF13283C),
            textPrimary = Color(0xFF13283C),
            textSecondary = Color(0xFF344D63),
            textMuted = Color(0xFF51657A),
            sharp = Color(0xFFB04B08),
            warn = Color(0xFFFF9500),
            clipWarning = Color(0xFFD70015),
            backgroundTop = Color(0xFFFFFFFF),
            backgroundBottom = Color(0xFFE7EFF5),
            glassTint = Color(0xFFFFFFFF),
            traceBackground = Color(red = 15, green = 23, blue = 42, alpha = 12),
            traceBorder = Color(red = 15, green = 23, blue = 42, alpha = 20),
        )

        val Pit = TunerPalette(
            isDark = true,
            isPit = true,
            accent = Color(0xFFE47769),
            ok = Color(0xFFFF5A36),
            okText = Color(0xFFFF5A36),
            needle = Color(0xFFE8CFC8),
            textPrimary = Color(0xFFD8B4AC),
            // iOS：226,170,160 @ 0.72／0.52（經對比審計提亮後的值）
            textSecondary = Color(red = 226, green = 170, blue = 160, alpha = 184),
            textMuted = Color(red = 226, green = 170, blue = 160, alpha = 196),
            sharp = Color(0xFFC25545),
            warn = Color(0xFFC98F3D),
            clipWarning = Color(0xFFFF7847),
            backgroundTop = Color(0xFF140404),
            backgroundBottom = Color(0xFF000000),
            glassTint = Color(0xFF1A0909),
            traceBackground = Color(red = 7, green = 10, blue = 16, alpha = 184),
            traceBorder = Color.White.copy(alpha = 0.08f),
        )
    }
}
