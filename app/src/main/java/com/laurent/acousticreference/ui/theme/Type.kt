package com.laurent.acousticreference.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/**
 * Material 3 Type Scale（規格 §3.1：字體階層按 M3 五級落地）。
 *
 * 高級感判準 §3.4-1「字體層級反差」：數字為主角（大而醒目）、標題撐主
 * 視覺、說明小而清——不靠到處上色定主次。本檔在 M3 默認階梯上只做兩
 * 處定向調整：
 * - display 系列（音名大字用）：字重 Bold（iOS 音名為 bold 大字）；
 *   實際字號由調音頁按可用高度 clamp 計算（對照 iOS clamp(36, 6.4vh,
 *   56)），不寫死在本檔。
 * - 讀數類（音分／頻率）：在調用點以 fontFeatureSettings = "tnum"
 *   取等寬數字（iOS monospacedDigit 同義），不進全域階梯。
 *
 * 字體家族用系統默認（Roboto／各 OEM 系統字體），不內嵌字體文件——
 * 貼合安卓原生（§0.5），亦避免字體授權與包體積問題。
 */
val AcousticTypography: Typography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = Typography().displayLarge.fontSize,
        lineHeight = Typography().displayLarge.lineHeight,
        letterSpacing = Typography().displayLarge.letterSpacing,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = Typography().displayMedium.fontSize,
        lineHeight = Typography().displayMedium.lineHeight,
        letterSpacing = Typography().displayMedium.letterSpacing,
    ),
)
