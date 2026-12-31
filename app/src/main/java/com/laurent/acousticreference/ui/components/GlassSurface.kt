package com.laurent.acousticreference.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.laurent.acousticreference.ui.theme.LocalTunerPalette
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/**
 * 玻璃分級（規格 §5.2，運行時落值由設備檔案給，本階段以 API 級別
 * 推定默認值，階段 7 由 Device Profile 覆寫）：
 * - G2：AndroidLiquidGlass 折射玻璃（AGSL，API 33+）
 * - G1：Haze 背景模糊＋分層光影
 * - G0：半透明 Material（低端機／低版本保底）
 */
enum class GlassTier { G2, G1, G0 }

/** 玻璃強度（對照 iOS 玻璃不透明度 0–100，預設 50；§1 設定語義）。 */
@JvmInline
value class GlassStrength(val percent: Int) {
    init {
        require(percent in 0..100) { "glass strength out of range: $percent" }
    }

    /** tint 不透明度：強度越高 tint 越實（iOS glassOpacity 同向語義）。 */
    val tintAlpha: Float get() = 0.08f + (percent / 100f) * 0.30f

    companion object {
        val Default = GlassStrength(50)
    }
}

/** 默認檔位推定：API 33+ → G2；API 31+ → G1（RenderEffect 模糊可用）；其餘 G0。 */
fun defaultGlassTier(sdkInt: Int = Build.VERSION.SDK_INT): GlassTier = when {
    sdkInt >= 33 -> GlassTier.G2
    sdkInt >= 31 -> GlassTier.G1
    else -> GlassTier.G0
}

/** 背板採樣源（G2 的 LayerBackdrop 與 G1 的 HazeState 由 Host 統一持有）。 */
class GlassBackdropSources(
    val layerBackdrop: Backdrop?,
    val hazeState: HazeState?,
)

val LocalGlassBackdrop = staticCompositionLocalOf<GlassBackdropSources?> { null }
val LocalGlassTier = staticCompositionLocalOf { GlassTier.G0 }

/**
 * 玻璃強度（設定 glassOpacity 的消費口）：殼層以
 * CompositionLocalProvider 提供 GlassStrength(state.glassOpacity)，
 * [LaurentGlassSurface] 缺省取此值；無 Provider 時退 Default(50)。
 * 用 compositionLocalOf（非 static）：滑桿提交後只重組讀值處。
 */
val LocalGlassStrength = compositionLocalOf { GlassStrength.Default }

/**
 * 玻璃背板 Host：包住整個頁面——背景層在此被標記為採樣源
 * （G2: layerBackdrop 錄製；G1: hazeSource 採樣），同 Host 內的
 * [LaurentGlassSurface] 才能取到背後畫面。沒有背板就沒有玻璃
 * （Backdrop 庫的第一鐵律：先錄製、後取樣）。
 *
 * 結構：Host 內部為一 Box，背景層（matchParentSize）居底，
 * [content] 疊其上；LocalGlassBackdrop／LocalGlassTier 的
 * Provider 罩住兩者（內容側的玻璃面必須在 Provider 內讀值）。
 *
 * 用法：GlassBackdropHost(tier, background = { TunerBackground {} }) { 頁面內容 }
 */
@Composable
fun GlassBackdropHost(
    tier: GlassTier,
    modifier: Modifier = Modifier,
    background: @Composable BoxScope.() -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val layerBackdrop = if (tier == GlassTier.G2) rememberLayerBackdrop() else null
    val hazeState = if (tier == GlassTier.G1) rememberHazeState() else null
    val sources = remember(layerBackdrop, hazeState) {
        GlassBackdropSources(layerBackdrop, hazeState)
    }
    CompositionLocalProvider(
        LocalGlassBackdrop provides sources,
        LocalGlassTier provides tier,
    ) {
        Box(modifier = modifier) {
            var bgModifier: Modifier = Modifier.matchParentSize()
            if (layerBackdrop != null) bgModifier = bgModifier.layerBackdrop(layerBackdrop)
            if (hazeState != null) bgModifier = bgModifier.hazeSource(state = hazeState)
            Box(modifier = bgModifier, content = background)
            content()
        }
    }
}

/**
 * 自家玻璃面（規格 §4.6：第三方玻璃庫一律經本封裝再用，隔離其
 * API 變動）。按 [tier] 分工：
 * - G2 → LiquidGlassSurface（AndroidLiquidGlass 折射，見 LiquidGlassG2.kt）
 * - G1 → HazeGlassSurface（Haze 模糊＋分層光影，見 HazeG1.kt）
 * - G0 → 本檔的半透明 Material 回退（§3.4-3 層次下限：頂部柔和
 *   高光、底部厚度陰影、中間漸變過渡三層，以漸層 tint＋高光描邊
 *   ＋投影合成，不做純平半透明）
 *
 * [tier] 缺省取 Host 提供的 LocalGlassTier；無 Host 時自動落 G0。
 */
@Composable
fun LaurentGlassSurface(
    shape: Shape,
    modifier: Modifier = Modifier,
    tier: GlassTier = LocalGlassTier.current,
    strength: GlassStrength = LocalGlassStrength.current,
    compactLens: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = LocalTunerPalette.current
    when (tier) {
        GlassTier.G2 -> {
            val backdrop = LocalGlassBackdrop.current?.layerBackdrop
            if (backdrop != null) {
                LiquidGlassSurface(
                    backdrop = backdrop,
                    compact = compactLens,
                    shape = shape,
                    tint = palette.glassTint.copy(alpha = strength.tintAlpha),
                    modifier = modifier,
                    content = content,
                )
            } else {
                FallbackGlassSurface(shape, strength, modifier, content)
            }
        }
        GlassTier.G1 -> {
            val hazeState = LocalGlassBackdrop.current?.hazeState
            if (hazeState != null) {
                HazeGlassSurface(
                    hazeState = hazeState,
                    shape = shape,
                    containerColor = palette.glassTint.copy(alpha = strength.tintAlpha),
                    modifier = modifier,
                    content = content,
                )
            } else {
                FallbackGlassSurface(shape, strength, modifier, content)
            }
        }
        GlassTier.G0 -> FallbackGlassSurface(shape, strength, modifier, content)
    }
}

/**
 * G0 回退面：半透明 Material＋分層光影（§3.4-3 的下限實現）。
 * - 頂高光：1dp 漸層描邊（上亮下暗，模擬玻璃邊緣受光）
 * - 厚度陰影：底部方向的柔和投影（shadow 以形狀投影近似）
 * - 中間過渡：tint 以垂直漸層（上略亮、下略深）鋪面
 */
@Composable
private fun FallbackGlassSurface(
    shape: Shape,
    strength: GlassStrength,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = LocalTunerPalette.current
    val topAlpha = strength.tintAlpha + 0.05f
    val bottomAlpha = (strength.tintAlpha - 0.04f).coerceAtLeast(0.03f)
    val edgeLight = Color.White
    Box(
        modifier = modifier
            .shadow(elevation = 6.dp, shape = shape, clip = false)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        palette.glassTint.copy(alpha = topAlpha),
                        palette.glassTint.copy(alpha = bottomAlpha),
                    )
                )
            )
            .border(
                width = Dp.Hairline,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        edgeLight.copy(alpha = if (palette.isDark) 0.28f else 0.55f),
                        edgeLight.copy(alpha = 0.05f),
                    )
                ),
                shape = shape,
            ),
        content = content,
    )
}
