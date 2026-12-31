package com.laurent.acousticreference

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.laurent.acousticreference.data.AppState
import com.laurent.acousticreference.data.AppTheme
import com.laurent.acousticreference.ui.components.GlassStrength
import com.laurent.acousticreference.ui.theme.TunerPalette
import com.laurent.acousticreference.ui.theme.onCustomColor
import com.laurent.acousticreference.ui.theme.resolveCustomBackground
import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    private val custom = AppState(themePreference = AppTheme.CUSTOM, bgKind = "color")

    @Test fun colorInputKeepsLeadingZerosAndRejectsInvalidOrAlphaValues() {
        assertEquals("#00A2EF", AppState.normalizedColor(" 00a2ef "))
        assertEquals("#010203", AppState.normalizedColor("#010203"))
        listOf("", "#ABC", "##012345", "#AAEEFF00", "#0012FZ", "+01234").forEach {
            assertNull(AppState.normalizedColor(it))
        }
    }

    @Test fun imageAndSolidColorNeverMaskEachOther() {
        val bytes = byteArrayOf(1)
        val state = custom.copy(bgColor = "#00A2EF")
        val solid = resolveCustomBackground(state, bytes) { error("Stale image read") }!!
        assertEquals(0xFF00A2EF.toInt(), solid.color!!.toArgb())
        assertNull(solid.imageBytes)
        val image = resolveCustomBackground(state.copy(bgKind = "image"), bytes) { true }!!
        assertSame(bytes, image.imageBytes)
        assertNull(image.color)
        assertTrue(image.isLight)
        for (missing in listOf(custom, state.copy(bgKind = ""), state.copy(bgKind = "image"),
            state.copy(themePreference = AppTheme.SYSTEM))) {
            assertNull(resolveCustomBackground(missing, null) { error("No background") })
        }
    }

    @Test fun customColorsPreserveRgbAndReadableText() {
        for (hex in listOf("#000000", "#FFFFFF", "#767676", "#777777", "#0A84FF",
            "#5E5CE6", "#FF375F", "#FFD60A", "#00FF00", "#253E58")) {
            val bg = resolveCustomBackground(custom.copy(bgColor = hex), null) { false }!!
            val color = bg.color!!
            val palette = (if (bg.isLight) TunerPalette.Light else TunerPalette.Dark).onCustomColor(color)
            assertEquals(color, palette.backgroundTop)
            assertEquals(color, palette.backgroundBottom)
            for (text in listOf(palette.textPrimary, palette.textSecondary, palette.accent)) {
                val low = minOf(text.luminance(), color.luminance())
                val high = maxOf(text.luminance(), color.luminance())
                assertTrue(hex, (high + 0.05f) / (low + 0.05f) >= 4.5f)
            }
        }
    }

    @Test fun displayedOpacityMatchesTintAcrossTheFullRange() {
        assertEquals(8, AppState.clampGlass(-1))
        assertEquals(96, AppState.clampGlass(155))
        for (percent in AppState.GLASS_MIN..AppState.GLASS_MAX) {
            assertEquals(percent.toFloat(), GlassStrength(percent).tintAlpha * 100f, 0.001f)
        }
    }
}
