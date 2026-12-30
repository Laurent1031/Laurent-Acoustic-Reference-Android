package com.laurent.acousticreference.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laurent.acousticreference.ui.theme.LocalTunerPalette
import com.laurent.acousticreference.ui.theme.TunerPalette
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * 弧形錶盤：等比移植 iOS `GaugeView`（母本 SVG gauge）。
 * 設計坐標恆為 320×190，以單一 uniform scale 映射並置中——正圓
 * 不變形、刻度幾何在任何螢幕一致（版面鐵律 §3.3）。
 *
 * 幾何（母本 GAUGE）：cx 160、cy 174.8、r 144、maxDeg 62；
 * θ(c) = (c/50)·62 − 90（度），點 = (cx + r·cosθ, cy + r·sinθ)。
 *
 * 渲染分工（規格 §4.4／任務定版）：
 * - 靜態層（刻度、數字標籤、0 位冠標）預繪製為 ImageBitmap，
 *   只在色票或容差變更時重繪（對照 iOS 批 18 的預建 Path）；
 * - 動態層（容差帶、偏差弧、轂）每幀只讀顯示值重繪，成本恆定；
 * - 針／尾跡／定格針為獨立圖層，角度以 graphicsLayer.rotationZ
 *   套用（樞軸＝轂心），每幀只更新圖層變換、不重繪針形。
 *
 * 顯示時鐘插值（對照 iOS 返修批 4 的 displayTick）：分析幀
 * （≈94 Hz、到達間隔不勻）只寫目標；顯示值以一階指數趨近在
 * 顯示幀率連續滑動——τ：針 22 ms／尾跡 1 50 ms／尾跡 2 85 ms；
 * |Δ| < 0.01 直接貼合防無窮小抖動。分析幀率直驅針位就是
 * 「一段段跳」，本組件從結構上杜絕（入參 cents 只進目標槽）。
 */
@Composable
fun TunerGauge(
    cents: Double,
    trail1Cents: Double,
    trail2Cents: Double,
    ghostCents: Double?,
    ghostStartTimeSeconds: Double,
    micActive: Boolean,
    inTune: Boolean,
    tolerance: Double,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTunerPalette.current
    val driver = remember { NeedleDriver() }

    SideEffect {
        driver.updateTargets(cents, trail1Cents, trail2Cents, ghostCents, ghostStartTimeSeconds)
    }
    LaunchedEffect(driver) {
        snapshotFlow { driver.targetsVersion }.collect {
            while (true) {
                val stillMoving = withFrameNanos { driver.tick(it) }
                if (!stillMoving) break
            }
        }
    }

    val staticBitmap = rememberGaugeStaticBitmap(palette, tolerance)
    // 每幀 Path 復用（性能批）：容差帶只隨容差變、快取一份；
    // 偏差弧每幀 reset 重建同一 Path，不再逐幀分配。
    val bandPath = remember(tolerance) {
        GaugeGeometry.arcPathInto(Path(), -tolerance.coerceIn(0.0, 50.0),
            tolerance.coerceIn(0.0, 50.0), GaugeGeometry.R - 1)
    }
    val deviationPath = remember { Path() }

    DesignRatioBox(modifier = modifier) {
        // 靜態層：刻度／標籤／冠標（預繪製位圖）。
        Canvas(Modifier.fillMaxSize()) {
            val s = minOf(size.width / 320f, size.height / 190f)
            val ox = (size.width - 320f * s) / 2f
            val oy = (size.height - 190f * s) / 2f
            withTransform({ translate(ox, oy); scale(s, s, Offset.Zero) }) {
                drawImage(
                    image = staticBitmap,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(staticBitmap.width, staticBitmap.height),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(320, 190),
                )
            }
        }
        // 動態層：容差帶／偏差弧／轂（讀顯示值，draw 階段訂閱）。
        Canvas(Modifier.fillMaxSize()) {
            val displayCents = driver.needle.doubleValue
            val s = minOf(size.width / 320f, size.height / 190f)
            val ox = (size.width - 320f * s) / 2f
            val oy = (size.height - 190f * s) / 2f
            withTransform({ translate(ox, oy); scale(s, s, Offset.Zero) }) {
                drawBandAndArc(
                    displayCents, micActive, inTune, tolerance, palette,
                    bandPath, deviationPath,
                )
            }
        }
        // 針層（graphicsLayer 旋轉，樞軸＝轂心分數坐標）。
        val trailColor = if (inTune) palette.ok else palette.accent
        if (micActive) {
            NeedleArmLayer(
                angleCents = { driver.trail2.doubleValue },
                armColor = trailColor,
                armAlpha = 0.07f,
                armWidth = 2.2f,
                withTail = false,
            )
            NeedleArmLayer(
                angleCents = { driver.trail1.doubleValue },
                armColor = trailColor,
                armAlpha = 0.15f,
                armWidth = 2.2f,
                withTail = false,
            )
        }
        val ghost = ghostCents
        if (ghost != null) {
            NeedleArmLayer(
                angleCents = { ghost },
                armColor = trailColor,
                armAlpha = { driver.ghostOpacity.doubleValue.toFloat() },
                armWidth = 2.2f,
                withTail = false,
            )
        }
        NeedleArmLayer(
            angleCents = { driver.needle.doubleValue },
            armColor = if (inTune) palette.ok else if (!micActive) palette.needle else if (cents > tolerance) palette.sharp else palette.accent,
            armAlpha = 1f,
            armWidth = 2.8f,
            withTail = true,
            tailColor = palette.needle,
        )
    }
}


/**
 * 320×190 設計域容器：顯式以約束計算尺寸（寬取 maxWidth 與
 * maxHeight×320/190 之小），豎屏 fillMaxHeight、橫屏沉浸
 * fillMaxWidth 兩路徑都不溢出、不裁切、正圓不變形。
 * 不用 aspectRatio：其 width-first 在 fillMaxWidth＋高度受限時
 * 會給出超高尺寸（enforceConstraints=false 回退）。
 */
@Composable
internal fun DesignRatioBox(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val ratio = 320f / 190f
        val width = when {
            maxWidth == Dp.Infinity && maxHeight == Dp.Infinity -> 320.dp
            maxWidth == Dp.Infinity -> maxHeight * ratio
            maxHeight == Dp.Infinity -> maxWidth
            else -> minOf(maxWidth, maxHeight * ratio)
        }
        Box(modifier = Modifier.size(width, width / ratio), content = content)
    }
}

/** 針臂圖層：Canvas 畫豎直臂（0¢ 方向），角度由 graphicsLayer 旋轉套用。 */
@Composable
private fun NeedleArmLayer(
    angleCents: () -> Double,
    armColor: Color,
    armAlpha: Float,
    armWidth: Float,
    withTail: Boolean,
    tailColor: Color = armColor,
) {
    NeedleArmLayer(angleCents, armColor, { armAlpha }, armWidth, withTail, tailColor)
}

@Composable
private fun NeedleArmLayer(
    angleCents: () -> Double,
    armColor: Color,
    armAlpha: () -> Float,
    armWidth: Float,
    withTail: Boolean,
    // CI run #7: without this default the ghost call (lambda alpha, no
    // tailColor) resolved to the Float overload and failed to compile.
    tailColor: Color = armColor,
) {
    Canvas(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                rotationZ = (angleCents() * (GaugeGeometry.MAX_DEG / 50.0)).toFloat()
                transformOrigin = TransformOrigin(
                    (GaugeGeometry.CX / 320.0).toFloat(),
                    (GaugeGeometry.CY / 190.0).toFloat(),
                )
                alpha = armAlpha()
            }
    ) {
        val s = minOf(size.width / 320f, size.height / 190f)
        val ox = (size.width - 320f * s) / 2f
        val oy = (size.height - 190f * s) / 2f
        withTransform({ translate(ox, oy); scale(s, s, Offset.Zero) }) {
            val cx = GaugeGeometry.CX.toFloat()
            val cy = GaugeGeometry.CY.toFloat()
            if (withTail) {
                // 尾：長 r×0.16、寬 2.4、needle 色 0.45（iOS tailPath）。
                drawLine(
                    color = tailColor,
                    start = Offset(cx, cy),
                    end = Offset(cx, cy + (GaugeGeometry.R * 0.09).toFloat()),
                    strokeWidth = 2.4f,
                    alpha = 0.45f,
                )
            }
            // 臂：長 r−3，自轂心豎直向上（旋轉由圖層套用）。
            drawLine(
                color = armColor,
                start = Offset(cx, cy),
                end = Offset(cx, cy - (GaugeGeometry.R - 3).toFloat()),
                strokeWidth = armWidth,
            )
            if (withTail) {
                drawCircle(tailColor, radius = 9f, center = Offset(cx, cy))
                drawCircle(armColor, radius = 9f, center = Offset(cx, cy), style = Stroke(width = 1f))
                drawCircle(armColor, radius = 5f, center = Offset(cx, cy))
            }
        }
    }
}

/** 容差帶＋偏差弧＋轂（動態層繪製；iOS paintGauge 同序同參數）。 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBandAndArc(
    cents: Double,
    micActive: Boolean,
    inTune: Boolean,
    tolerance: Double,
    palette: TunerPalette,
    bandPath: Path,
    deviationPath: Path,
) {
    val clamped = cents.coerceIn(-50.0, 50.0)
    // 容差帶：r−1、線寬 3.5、ok 色（運行 0.5／停 0.3）；路徑快取復用。
    drawPath(
        path = bandPath,
        color = palette.ok,
        alpha = if (micActive) 0.5f else 0.3f,
        style = Stroke(width = 3.5f),
    )
    // 偏差弧：0→clamped、r−1、線寬 4.2；|c| ≤ 0.6 或未運行隱藏。
    // 路徑物件復用：reset 後重建點列，零逐幀分配。
    if (micActive && abs(clamped) > 0.6) {
        val color = if (inTune) palette.ok else if (clamped > 0) palette.sharp else palette.accent
        drawPath(
            path = GaugeGeometry.arcPathInto(
                deviationPath, minOf(0.0, clamped), maxOf(0.0, clamped),
                GaugeGeometry.R - 1,
            ),
            color = color,
            alpha = if (inTune) 0.75f else 0.52f,
            style = Stroke(width = 4.2f),
        )
    }
    // 轂：r 5（準音 ok，否則 needle）。
    drawCircle(
        color = if (inTune) palette.ok else palette.needle,
        radius = 5f,
        center = Offset(GaugeGeometry.CX.toFloat(), GaugeGeometry.CY.toFloat()),
    )
}

/**
 * 顯示時鐘驅動（對照 iOS TunerViewModel.displayTick）：
 * 目標由分析幀寫入（SideEffect），顯示值在本類以顯示幀率趨近。
 */
private class NeedleDriver {
    var needleTarget: Double = 0.0
        private set
    var trail1Target: Double = 0.0
        private set
    var trail2Target: Double = 0.0
        private set
    private var ghostCents: Double? = null
    private var ghostStartSeconds: Double = 0.0

    val needle = mutableDoubleStateOf(0.0)
    val trail1 = mutableDoubleStateOf(0.0)
    val trail2 = mutableDoubleStateOf(0.0)
    val ghostOpacity = mutableDoubleStateOf(0.0)

    /** 目標版本號：任一目標變更即 +1，觸發 snapshotFlow 重啟幀迴圈。 */
    var targetsVersion: Int by mutableStateOf(0)
        private set

    private var lastFrameSeconds: Double? = null

    fun updateTargets(
        cents: Double,
        trail1: Double,
        trail2: Double,
        ghost: Double?,
        ghostStart: Double,
    ) {
        if (cents != needleTarget || trail1 != trail1Target || trail2 != trail2Target ||
            ghost != ghostCents || ghostStart != ghostStartSeconds
        ) {
            needleTarget = cents
            trail1Target = trail1
            trail2Target = trail2
            ghostCents = ghost
            ghostStartSeconds = ghostStart
            targetsVersion++
        }
    }

    /** 推進一顯示幀；回傳是否仍需下一幀（iOS needsMotion 同判準）。 */
    fun tick(frameTimeNanos: Long): Boolean {
        val now = frameTimeNanos / 1e9
        val dt = lastFrameSeconds?.let { (now - it).coerceIn(0.001, 0.05) } ?: (1.0 / 120.0)
        lastFrameSeconds = now
        needle.doubleValue = approach(needle.doubleValue, needleTarget, tau = 0.022, dt = dt)
        trail1.doubleValue = approach(trail1.doubleValue, trail1Target, tau = 0.05, dt = dt)
        trail2.doubleValue = approach(trail2.doubleValue, trail2Target, tau = 0.085, dt = dt)
        // 定格針淡出（iOS displayTick）：1.5 s 到期、最後 400 ms 線性淡出、起始 0.35。
        val ghost = ghostCents
        ghostOpacity.doubleValue = if (ghost == null) {
            0.0
        } else {
            val remain = ghostStartSeconds + 1.5 - now
            when {
                remain <= 0 -> 0.0
                remain < 0.4 -> 0.35 * (remain / 0.4)
                else -> 0.35
            }
        }
        return abs(needleTarget - needle.doubleValue) > 0.02 ||
            abs(trail1Target - trail1.doubleValue) > 0.02 ||
            abs(trail2Target - trail2.doubleValue) > 0.02 ||
            (ghost != null && now < ghostStartSeconds + 1.5)
    }

    /** 一階指數趨近：x += (to − x)·(1 − e^(−dt/τ))；|Δ| < 0.01 貼合（iOS 同式）。 */
    private fun approach(x: Double, to: Double, tau: Double, dt: Double): Double {
        if (x == to) return x
        val k = 1 - exp(-dt / tau)
        val next = x + (to - x) * k
        return if (abs(to - next) < 0.01) to else next
    }
}

/** 錶盤幾何常數與路徑（母本 GAUGE／iOS GaugeView 同值）。 */
private object GaugeGeometry {
    const val CX = 160.0
    const val CY = 174.8
    const val R = 144.0
    const val MAX_DEG = 62.0

    fun point(cents: Double, radius: Double): Offset {
        val rad = Math.toRadians((cents / 50.0) * MAX_DEG - 90.0)
        return Offset(
            (CX + radius * cos(rad)).toFloat(),
            (CY + radius * sin(rad)).toFloat(),
        )
    }

    /**
     * 弧線以 0.5¢ 步進取樣成折線（iOS arcPath 同法），寫入呼叫端
     * 提供的 [path]（先 reset）——每幀復用同一物件，零分配。
     */
    fun arcPathInto(path: Path, c0: Double, c1: Double, radius: Double): Path {
        path.reset()
        val steps = maxOf(1, ceil(abs(c1 - c0) / 0.5).toInt())
        for (i in 0..steps) {
            val c = c0 + (c1 - c0) * i / steps
            val p = point(c, radius)
            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
        }
        return path
    }
}

/** 靜態層位圖渲染倍率（設計單位 → 位圖像素）。 */
private const val GAUGE_BITMAP_SCALE = 3f

/**
 * 靜態層預繪製：刻度（−50…+50 每 2¢）、數字標籤（十位格，0 除外，
 * r−21、8.5 設計單位粗體）、0 位冠標。只依賴色票與容差——容差
 * 決定刻度著色（|c| ≤ tol 用 ok 色），故入 remember 鍵。
 */
@Composable
private fun rememberGaugeStaticBitmap(palette: TunerPalette, tolerance: Double): ImageBitmap {
    val fontResolver = LocalFontFamilyResolver.current
    val textMeasurer = remember(fontResolver) {
        TextMeasurer(fontResolver, Density(1f), LayoutDirection.Ltr)
    }
    return remember(palette, tolerance) {
        val bitmap = ImageBitmap(
            (320 * GAUGE_BITMAP_SCALE).toInt(),
            (190 * GAUGE_BITMAP_SCALE).toInt(),
        )
        val tol = tolerance.coerceIn(0.0, 50.0)
        CanvasDrawScope().draw(
            Density(1f),
            LayoutDirection.Ltr,
            ComposeCanvas(bitmap),
            androidx.compose.ui.geometry.Size(
                320 * GAUGE_BITMAP_SCALE,
                190 * GAUGE_BITMAP_SCALE,
            ),
        ) {
            withTransform({ scale(GAUGE_BITMAP_SCALE, GAUGE_BITMAP_SCALE, Offset.Zero) }) {
                // 刻度：內徑 0 格 r−15、十位格 r−10、其餘 r−5；
                // 線寬 2.8／1.7／1.0（iOS tickPaths 同）。
                for (radius in listOf(148.0, 109.0)) {
                    val rail = GaugeGeometry.arcPathInto(Path(), -50.0, 50.0, radius)
                    drawPath(rail, palette.textSecondary, alpha = if (radius > 120) 0.33f else 0.18f,
                        style = Stroke(width = 0.8f))
                }
                var c = -50.0
                while (c <= 50.0) {
                    val isMajor = c % 10.0 == 0.0
                    val inner = GaugeGeometry.R - when {
                        c == 0.0 -> 15.0
                        isMajor -> 10.0
                        else -> 5.0
                    }
                    val p0 = GaugeGeometry.point(c, inner)
                    val p1 = GaugeGeometry.point(c, GaugeGeometry.R)
                    drawLine(
                        color = if (abs(c) <= tol) palette.ok else if (isMajor) palette.textPrimary else palette.textMuted.copy(alpha = 0.7f),
                        start = p0,
                        end = p1,
                        strokeWidth = when {
                            c == 0.0 -> 2.8f
                            isMajor -> 1.7f
                            else -> 1.0f
                        },
                    )
                    c += 2.0
                }
                // 0 位冠標（母本 polygon 三點原值，ok 色）。
                val crown = Path().apply {
                    moveTo(GaugeGeometry.CX.toFloat(), (GaugeGeometry.CY - GaugeGeometry.R - 3.2).toFloat())
                    lineTo((GaugeGeometry.CX - 3.6).toFloat(), (GaugeGeometry.CY - GaugeGeometry.R - 9.2).toFloat())
                    lineTo((GaugeGeometry.CX + 3.6).toFloat(), (GaugeGeometry.CY - GaugeGeometry.R - 9.2).toFloat())
                    close()
                }
                drawPath(crown, color = palette.ok)
            }
            // 數字標籤在位圖像素空間繪製（字號預先乘倍率，避免
            // transform 對字形二次縮放）。
            val labelStyle = TextStyle(
                fontSize = (9.5 * GAUGE_BITMAP_SCALE).sp,
                fontWeight = FontWeight.Bold,
                color = palette.textMuted,
            )
            for (side in listOf(-1, 1)) {
                val glyph = textMeasurer.measure(if (side < 0) "♭" else "♯",
                    TextStyle(fontSize = (22 * GAUGE_BITMAP_SCALE).sp,
                        color = if (side < 0) palette.accent else palette.sharp))
                drawText(glyph, topLeft = Offset(
                    (160 + side * 122) * GAUGE_BITMAP_SCALE - glyph.size.width / 2f,
                    146 * GAUGE_BITMAP_SCALE - glyph.size.height / 2f))
            }
            for (major in listOf(-50, -40, -30, -20, -10, 10, 20, 30, 40, 50)) {
                val text = if (major > 0) "+$major" else "$major"
                val layout = textMeasurer.measure(text, labelStyle)
                val p = GaugeGeometry.point(major.toDouble(), GaugeGeometry.R - 23)
                drawText(
                    layout,
                    topLeft = Offset(
                        p.x * GAUGE_BITMAP_SCALE - layout.size.width / 2f,
                        p.y * GAUGE_BITMAP_SCALE - layout.size.height / 2f,
                    ),
                )
            }
        }
        bitmap
    }
}
