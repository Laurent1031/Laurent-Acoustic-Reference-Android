package com.laurent.acousticreference.ui.layout

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowMetricsCalculator

/**
 * 視窗尺寸級別（Material 3 WindowSizeClass 斷點：寬 600/840、
 * 高 480/900）。實現走既有依賴 androidx.window:window:1.3.0
 * （WindowMetricsCalculator 取當前視窗 bounds、WindowInfoTracker
 * 取折疊姿態），不新增 material3-window-size-class 依賴。
 */
enum class WidthClass { Compact, Medium, Expanded }

enum class HeightClass { Compact, Medium, Expanded }

/**
 * 一次佈局判定所需的全部視窗事實（殼層計算、四區消費）：
 * - [widthClass]/[heightClass]：M3 尺寸級別；
 * - [isLargeScreen]：最小邊 ≥ 600dp（sw600）——折疊展開／平板
 *   才算大屏。手機橫屏寬可達 Expanded 但最小邊仍 <600，不進
 *   大屏佈局（橫屏鐵律：手機橫屏唯一合法態＝調音沉浸全屏、
 *   標準頁鎖豎屏，不因寬度級別被誤判成平板）；
 * - [isTabletop]：折疊半開且鉸鏈水平（桌面姿態，上下分區）；
 * - [verticalHingeWidthDp]：垂直鉸鏈分隔寬（雙欄時以等寬間隔
 *   避開鉸鏈，內容不壓在折痕上）；無鉸鏈／平放時 0。
 */
data class AppWindowLayout(
    val widthDp: Float,
    val heightDp: Float,
    val widthClass: WidthClass,
    val heightClass: HeightClass,
    val isLargeScreen: Boolean,
    val isTabletop: Boolean,
    val verticalHingeWidthDp: Float,
) {
    /** 大屏雙欄（折疊展開／平板，非桌面姿態）。 */
    val useDualPane: Boolean get() = isLargeScreen && !isTabletop

    /** 擴展寬（≥840dp）：清單／設定可雙列。 */
    val useExpandedColumns: Boolean
        get() = isLargeScreen && widthClass == WidthClass.Expanded

    companion object {
        /** 小屏預設（預覽／未接殼層時）：手機豎屏路徑。 */
        val Compact = AppWindowLayout(
            widthDp = 400f,
            heightDp = 800f,
            widthClass = WidthClass.Compact,
            heightClass = HeightClass.Expanded,
            isLargeScreen = false,
            isTabletop = false,
            verticalHingeWidthDp = 0f,
        )

        fun widthClassOf(widthDp: Float): WidthClass = when {
            widthDp < 600f -> WidthClass.Compact
            widthDp < 840f -> WidthClass.Medium
            else -> WidthClass.Expanded
        }

        fun heightClassOf(heightDp: Float): HeightClass = when {
            heightDp < 480f -> HeightClass.Compact
            heightDp < 900f -> HeightClass.Medium
            else -> HeightClass.Expanded
        }
    }
}

/**
 * 殼層入口：以 WindowMetricsCalculator 量當前視窗（多視窗／分屏
 * 下是視窗而非螢幕尺寸），以 WindowInfoTracker 訂閱折疊姿態。
 * 配置變化（旋轉／折疊開合，manifest configChanges 已攔截不重建
 * Activity）經 LocalConfiguration 觸發重算。
 */
@Composable
fun rememberAppWindowLayout(): AppWindowLayout {
    val context = LocalContext.current
    val activity = context as? Activity
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current.density

    val sizeDp = remember(activity, configuration, density) {
        if (activity != null) {
            val bounds = WindowMetricsCalculator.getOrCreate()
                .computeCurrentWindowMetrics(activity).bounds
            (bounds.width() / density) to (bounds.height() / density)
        } else {
            configuration.screenWidthDp.toFloat() to
                configuration.screenHeightDp.toFloat()
        }
    }

    val layoutInfoFlow = remember(activity) {
        activity?.let { WindowInfoTracker.getOrCreate(it).windowLayoutInfo(it) }
            ?: kotlinx.coroutines.flow.flowOf(null)
    }
    val layoutInfo by layoutInfoFlow.collectAsStateWithLifecycle(initialValue = null)

    return remember(sizeDp, layoutInfo, density) {
        val (widthDp, heightDp) = sizeDp
        val folding = layoutInfo?.displayFeatures
            ?.filterIsInstance<FoldingFeature>()
            ?.firstOrNull()
        val isTabletop = folding != null &&
            folding.state == FoldingFeature.State.HALF_OPENED &&
            folding.orientation == FoldingFeature.Orientation.HORIZONTAL
        val hingeWidthDp = if (
            folding != null &&
            folding.orientation == FoldingFeature.Orientation.VERTICAL &&
            folding.isSeparating
        ) {
            folding.bounds.width() / density
        } else {
            0f
        }
        AppWindowLayout(
            widthDp = widthDp,
            heightDp = heightDp,
            widthClass = AppWindowLayout.widthClassOf(widthDp),
            heightClass = AppWindowLayout.heightClassOf(heightDp),
            isLargeScreen = minOf(widthDp, heightDp) >= 600f,
            isTabletop = isTabletop,
            verticalHingeWidthDp = hingeWidthDp,
        )
    }
}
