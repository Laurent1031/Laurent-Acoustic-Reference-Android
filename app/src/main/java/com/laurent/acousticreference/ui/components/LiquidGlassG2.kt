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
 * The selector has a 48dp track. Reserve a flat center for its type and
 * keep the deep refraction for large cards.
 */
@Composable
internal fun LiquidGlassSurface(
    backdrop: Backdrop,
    compact: Boolean,
    shape: Shape,
    tint: Color,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val blurPx = with(density) { (if (compact) 7.dp else 12.dp).toPx() }
    val lensHeightPx = with(density) { (if (compact) 9.dp else 24.dp).toPx() }
    val lensAmountPx = with(density) { (if (compact) 15.dp else 48.dp).toPx() }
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
