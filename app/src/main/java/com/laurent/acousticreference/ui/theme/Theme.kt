package com.laurent.acousticreference.ui.theme

import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext

/**
 * 主題偏好（對照 iOS AppTheme：隨系統／強制淺／強制深／樂池暗紅／
 * 自訂背景）。Custom 於 2026-12-11 接通（此前殼層暫映 System，
 * 自訂背景選了不生效）。
 */
enum class ThemePreference { System, Light, Dark, Pit, Custom }

/**
 * 自訂背景（CUSTOM 主題消費端入參）：純色與圖片二選一（bgKind
 * 語義）；[isLight] 為背景相對亮度判定（SettingsRepository 以
 * WCAG 亮度 > 0.18 判定），決定文字／信號色走淺色或深色色票。
 */
class CustomBackground(
    val color: Color?,
    val imageBytes: ByteArray?,
    val isLight: Boolean,
)

/** 目前自訂背景（非 CUSTOM 時 null）；TunerBackground 據此繪圖。 */
val LocalCustomBackground = staticCompositionLocalOf<CustomBackground?> { null }

/**
 * 調音語義色票的 CompositionLocal：Material 3 ColorScheme 沒有
 * ok／sharp／needle 這類領域角色，語義色一律經此 Local 取用，
 * 不借道 ColorScheme 的次要角色色（避免動態取色把狀態色染掉）。
 */
val LocalTunerPalette = staticCompositionLocalOf { TunerPalette.Dark }

/** 品牌種子色生成的深色方案（動態取色關時的默認軌，規格 §3.2）。 */
private fun brandDarkScheme(palette: TunerPalette): ColorScheme = darkColorScheme(
    primary = palette.accent,
    onPrimary = Color.White,
    secondary = palette.accent,
    background = palette.backgroundBottom,
    onBackground = palette.textPrimary,
    surface = Color(0xFF1C1C1E),
    onSurface = palette.textPrimary,
    surfaceVariant = Color(0xFF2C2C2E),
    onSurfaceVariant = palette.textSecondary,
    outline = palette.textMuted,
    error = palette.clipWarning,
    onError = Color.White,
)

/** 品牌種子色生成的淺色方案（動態取色關時的默認軌）。 */
private fun brandLightScheme(palette: TunerPalette): ColorScheme = lightColorScheme(
    primary = palette.accent,
    onPrimary = Color.White,
    secondary = palette.accent,
    background = palette.backgroundBottom,
    onBackground = palette.textPrimary,
    surface = Color.White,
    onSurface = palette.textPrimary,
    surfaceVariant = Color(0xFFF2F2F7),
    onSurfaceVariant = palette.textSecondary,
    outline = palette.textMuted,
    error = palette.clipWarning,
    onError = Color.White,
)

/** 樂池暗紅方案：以 pit 色票生成（pit 的 isDark = true，深色語義）。 */
private fun pitScheme(palette: TunerPalette): ColorScheme = darkColorScheme(
    primary = palette.accent,
    onPrimary = Color(0xFFFFD9CF),
    secondary = palette.ok,
    background = palette.backgroundBottom,
    onBackground = palette.textPrimary,
    surface = Color(0xFF1A0909),
    onSurface = palette.textPrimary,
    surfaceVariant = Color(0xFF2A1210),
    onSurfaceVariant = palette.textSecondary,
    outline = palette.textMuted,
    error = palette.clipWarning,
    onError = Color.Black,
)

/**
 * App 主題（規格 §3.2 動態取色雙軌；2026-12-11 Laurent 定版
 * 動態取色預設開啟）：
 * - [dynamicColor] 開（預設）且 API ≥ 31：走系統動態取色（跟隨
 *   壁紙）生成 ColorScheme；**語義色票（LocalTunerPalette）恆不
 *   參與動態取色**——準音綠、偏高橙、針色是判讀信號，被壁紙染色
 *   即破壞專業判讀與 §3.4-2 配色克制驗收，此為雙軌的邊界，明文
 *   在此。設定頁開關可關回品牌色。
 * - [dynamicColor] 關或 API < 31：以品牌藍種子色（深 #0A84FF／
 *   淺 #007AFF，與 iOS 同源）生成的靜態方案，與 iOS 版視覺同源。
 * - 樂池暗紅（ThemePreference.Pit）恆走 pit 方案，不受動態取色
 *   與系統深淺影響（iOS 同義：pit 為強制第三態）。
 * - 自訂背景（ThemePreference.Custom）：色票基底按背景亮度取
 *   Light／Dark（判讀信號色同樣不參與任何取色），純色背景寫入
 *   色票背景兩端、圖片背景由 TunerBackground 繪製；ColorScheme
 *   走品牌方案（不疊動態取色，避免容器色與用戶背景打架）。
 *   無背景資料時退回隨系統（bgKind 空的 CUSTOM 態）。
 */
@Composable
fun AcousticReferenceTheme(
    preference: ThemePreference = ThemePreference.System,
    dynamicColor: Boolean = true,
    customBackground: CustomBackground? = null,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val palette = when (preference) {
        ThemePreference.Pit -> TunerPalette.Pit
        ThemePreference.Dark -> TunerPalette.Dark
        ThemePreference.Light -> TunerPalette.Light
        ThemePreference.System -> if (systemDark) TunerPalette.Dark else TunerPalette.Light
        ThemePreference.Custom -> {
            val base = when {
                customBackground == null ->
                    if (systemDark) TunerPalette.Dark else TunerPalette.Light
                customBackground.isLight -> TunerPalette.Light
                else -> TunerPalette.Dark
            }
            val bg = customBackground?.color
            if (bg != null) {
                base.copy(backgroundTop = bg, backgroundBottom = bg)
            } else {
                base
            }
        }
    }
    val context = LocalContext.current
    val scheme = remember(preference, systemDark, dynamicColor, palette) {
        when {
            preference == ThemePreference.Pit -> pitScheme(palette)
            preference == ThemePreference.Custom ->
                if (palette.isDark) brandDarkScheme(palette) else brandLightScheme(palette)
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                if (palette.isDark) dynamicDarkColorScheme(context)
                else dynamicLightColorScheme(context)
            }
            palette.isDark -> brandDarkScheme(palette)
            else -> brandLightScheme(palette)
        }
    }
    CompositionLocalProvider(
        LocalTunerPalette provides palette,
        LocalCustomBackground provides
            if (preference == ThemePreference.Custom) customBackground else null,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = AcousticTypography,
            content = content,
        )
    }
}

/**
 * 頁面背景：iOS 為徑向漸層（dark 頂 #17171A → #000；light #FFF →
 * #F2F2F7；pit #140404 → #000），本版以同色對的徑向刷近似；
 * 玻璃背板採樣（GlassBackdropHost）應掛在本層之上、內容之下。
 * CUSTOM 圖片背景在此繪製（Crop 鋪滿＋依亮度加一層對比罩，
 * 保文字可讀；純色背景已寫入色票背景兩端，漸層即該色）。
 */
@Composable
fun TunerBackground(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val palette = LocalTunerPalette.current
    val custom = LocalCustomBackground.current
    val imageBitmap: ImageBitmap? = remember(custom?.imageBytes) {
        custom?.imageBytes?.let { bytes ->
            try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(palette.backgroundTop, palette.backgroundBottom),
                )
            )
    ) {
        if (imageBitmap != null && custom != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (custom.isLight) {
                            Color.White.copy(alpha = 0.18f)
                        } else {
                            Color.Black.copy(alpha = 0.18f)
                        }
                    )
            )
        }
        content()
    }
}
