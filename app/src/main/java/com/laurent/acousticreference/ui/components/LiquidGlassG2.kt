package com.laurent.acousticreference.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy

/**
 * G2 折射玻璃（規格 §5.2／§4.6 定稿選型）：Kyant0/AndroidLiquidGlass
 * （庫名 Backdrop，`io.github.kyant0:backdrop`，Apache-2.0，鎖版本）。
 *
 * 本檔是全 App 唯一直接呼叫 Backdrop API 的地方（§4.6 自封裝紀律：
 * 該庫為單人維護、API 仍在演進，升級時只改本檔）。效果組合：
 * - vibrancy：先提背板飽和，令折射後的色彩不灰（庫方推薦序）
 * - blur(12dp)：取樣柔化（局部折射用小半徑，與 Haze 的大面積
 *   模糊分工，見規格 §4.6）
 * - lens(24dp, 48dp)：邊緣折射（refractionHeight／refractionAmount）
 * - onDrawSurface：鋪一層 palette.glassTint 作可讀性 scrim，
 *   alpha 由 GlassStrength 給（玻璃強度設定語義）
 *
 * 需 API 33+（AGSL RuntimeShader）；檔位判定在 GlassSurface.kt，
 * 本檔不重複判定。未編譯驗證：effects 內的 dp 換算依賴
 * BackdropEffectScope 的 Density 接收者，定稿編譯時須核對
 * 2.0.x 的確切簽名（見產出說明未決問題）。
 */
@Composable
internal fun LiquidGlassSurface(
    backdrop: Backdrop,
    shape: Shape,
    tint: Color,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val blurPx = with(density) { 12.dp.toPx() }
    val lensHeightPx = with(density) { 24.dp.toPx() }
    val lensAmountPx = with(density) { 48.dp.toPx() }
    Box(
        modifier = modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { shape }, // backdrop 1.0.0: shape is () -> Shape (CI run #4)
            effects = {
                vibrancy()
                blur(blurPx)
                lens(lensHeightPx, lensAmountPx)
            },
            onDrawSurface = { drawRect(tint) },
        ),
        content = content,
    )
}
