package com.laurent.acousticreference.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials

/**
 * G1 磨砂玻璃（規格 §5.2／§4.6 定稿選型）：chrisbanes/haze
 * （`dev.chrisbanes.haze:haze`＋`:haze-materials`，Apache-2.0，鎖版本）。
 *
 * 本檔是全 App 唯一直接呼叫 Haze API 的地方（自封裝紀律同
 * LiquidGlassG2.kt）。分工：Haze 負責大面積背景模糊／磨砂，
 * 局部折射歸 G2 的 AndroidLiquidGlass，兩者不重疊（§4.6）。
 * 材質取 HazeMaterials.thin（薄磨砂）＋自家 containerColor
 * （palette.glassTint × 玻璃強度 alpha），令磨砂色調呼應主題
 * 不「飄」（§3.4-3：玻璃底色呼應背景色調）。
 *
 * 背板採樣源由 GlassBackdropHost 以 hazeSource 標記背景層；
 * 本面只消費 HazeState。未編譯驗證：HazeMaterials 為
 * Experimental API，定稿編譯時核對 1.6.x 簽名（見產出說明）。
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
internal fun HazeGlassSurface(
    hazeState: HazeState,
    shape: Shape,
    containerColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .clip(shape)
            .hazeEffect(
                state = hazeState,
                style = HazeMaterials.thin(containerColor = containerColor.copy(alpha = 1f)),
            ) {
                // Preserve the requested tint even when the system disables blur.
                tints = listOf(HazeTint(containerColor))
                fallbackTint = HazeTint(containerColor)
            },
        content = content,
    )
}
