package com.laurent.acousticreference.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.laurent.acousticreference.feature.tuner.StrobeState
import com.laurent.acousticreference.ui.theme.LocalTunerPalette
import com.laurent.acousticreference.ui.theme.TunerPalette
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * 頻閃主顯示：等比移植 iOS `StrobeView`（含返修批 22 的顯示側
 * 連續相位積分治理）。與錶盤共用 320×190 設計坐標與等比映射，
 * 佔同一顯示區高度預算。
 *
 * 圖案：同心三環分段盤（外 36 段／中 24 段／內 12 段，佔空比
 * 0.52），三環同角旋轉（單一基頻相位驅動）；頂部固定冠標作
 * 靜止參照，中心轂點。
 *
 * 渲染（規格 §4.4）：底帶與亮段圖案預繪製為位圖，每幀只套
 * 旋轉變換（withTransform rotate）＋不透明度，不重繪圖案本體。
 *
 * 相位治理（批 22，本組件的核心）：分析層錨點以 ≈94 Hz 到達，
 * 若以「錨點相位＋rate 外推」直接作圖，每個新錨點把逐 hop
 * 量測殘差整筆以位置階梯灌入，慢轉（小音分偏差，調音常態）
 * 時階梯與真實位移同量級 → 細碎抖動。改顯示側連續積分
 * （[StrobePhaseDriver]）：displayRate 以 τ=50 ms 趨近錨點
 * angularRate（斜率連續；穩態相等，偏差→轉速映射 2π·Δf
 * 不變），位置以 displayRate 連續積分，再以 τ=90 ms 比例回收
 * 與錨點外推目標的最短弧殘差——階梯攤平、長期位置仍鎖定
 * 量測相位。安卓渲染端自始按此寫，不重蹈分析幀率直驅。
 *
 * 方向約定：phase 遞增（偏高）→ 旋轉角為正 → y 向下坐標系
 * 正角為視覺順時針，即偏高順時針、偏低逆時針（iOS 同）。
 * [ROTATION_SIGN] 是唯一符號開關：實機驗證若方向相反只改此
 * 常數（iOS 的 rotationSign 亦未定版，兩邊同待實機核對）。
 *
 * 可信度渲染：亮段不透明度 = 0.30＋0.70×confidence、底帶
 * 0.10＋0.06×confidence（麥克風未開再 ×0.7）；準音時亮段轉
 * ok 色，其餘 accent。靜止判定：未開麥或 |rate| ≤ 0.02 時
 * 停幀迴圈（圖案凍結、不耗電；iOS 以 rate 為唯一判準同）。
 */
@Composable
fun TunerStrobe(
    strobe: StrobeState,
    micActive: Boolean,
    inTune: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTunerPalette.current
    val driver = remember { StrobePhaseDriver() }

    SideEffect {
        driver.updateAnchor(strobe.phase, strobe.angularRate, strobe.timeSeconds)
    }
    LaunchedEffect(driver) {
        snapshotFlow { driver.anchorVersion }.collect {
            while (true) {
                val stillMoving = withFrameNanos { driver.tick(it) }
                if (!stillMoving) break
            }
        }
    }

    // 冠標路徑恆定：快取復用，不逐幀分配（性能批）。
    val crownPath = remember {
        Path().apply {
            moveTo(StrobeGeometry.CX.toFloat(), 13f)
            lineTo((StrobeGeometry.CX - 3.6).toFloat(), 7f)
            lineTo((StrobeGeometry.CX + 3.6).toFloat(), 7f)
            close()
        }
    }
    val bandBitmap = rememberStrobeBandBitmap(palette)
    val litBitmapAccent = rememberStrobeLitBitmap(palette.accent)
    val litBitmapOk = rememberStrobeLitBitmap(palette.ok)

    Box(modifier = modifier.aspectRatio(320f / 190f)) {
        Canvas(Modifier.fillMaxSize()) {
            val displayPhase = driver.displayPhase.doubleValue
            val s = minOf(size.width / 320f, size.height / 190f)
            val ox = (size.width - 320f * s) / 2f
            val oy = (size.height - 190f * s) / 2f
            val dim = if (micActive) 1f else 0.7f
            val bandAlpha = dim * (0.10f + 0.06f * strobe.confidence.toFloat())
            val litAlpha = dim * (0.30f + 0.70f * strobe.confidence.toFloat())
            withTransform({ translate(ox, oy); scale(s, s) }) {
                // 底帶＋冠標（靜止層，預繪製）。
                drawImage(
                    image = bandBitmap,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(bandBitmap.width, bandBitmap.height),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(320, 190),
                    alpha = bandAlpha,
                )
                // 亮段：繞盤心旋轉 displayPhase（僅變換，不重繪）。
                withTransform({
                    translate(StrobeGeometry.CX.toFloat(), StrobeGeometry.CY.toFloat())
                    rotate(
                        Math.toDegrees(displayPhase * ROTATION_SIGN).toFloat(),
                        Offset.Zero,
                    )
                    translate(
                        -StrobeGeometry.PATTERN_HALF.toFloat(),
                        -StrobeGeometry.PATTERN_HALF.toFloat(),
                    )
                }) {
                    drawImage(
                        image = if (inTune) litBitmapOk else litBitmapAccent,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(litBitmapAccent.width, litBitmapAccent.height),
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(
                            (StrobeGeometry.PATTERN_HALF * 2).toInt(),
                            (StrobeGeometry.PATTERN_HALF * 2).toInt(),
                        ),
                        alpha = litAlpha,
                    )
                }
                // 頂部冠標（靜止參照，全不透明度獨立繪製於亮段
                // 之後；iOS crownPath 同形。不烘進底帶位圖——
                // 底帶以低 alpha 作圖，冠標會被一併淡化。）
                drawPath(crownPath, color = palette.ok)
                // 中心轂（同錶盤轂色邏輯）。
                drawCircle(
                    color = if (inTune) palette.ok else palette.needle,
                    radius = 5f,
                    center = Offset(
                        StrobeGeometry.CX.toFloat(),
                        StrobeGeometry.CY.toFloat(),
                    ),
                )
            }
        }
    }
}

/** 旋轉符號開關：+1 = 偏高順時針（實機驗證後如需翻轉只改此處）。 */
private const val ROTATION_SIGN: Double = 1.0

/**
 * 顯示側相位驅動（返修批 22 的安卓落地，參數逐值對照 iOS
 * StrobeView.advance）：錨點語義零變更，只改顯示時間平滑。
 */
private class StrobePhaseDriver {
    private var anchorPhase: Double = 0.0
    private var anchorRate: Double = 0.0
    private var anchorTimeSeconds: Double = 0.0

    val displayPhase = mutableDoubleStateOf(0.0)
    private var displayRate: Double = 0.0
    private var hasPhase: Boolean = false
    private var lastFrameSeconds: Double? = null

    var anchorVersion: Int by mutableStateOf(0)
        private set

    fun updateAnchor(phase: Double, rate: Double, timeSeconds: Double) {
        if (phase != anchorPhase || rate != anchorRate || timeSeconds != anchorTimeSeconds) {
            anchorPhase = phase
            anchorRate = rate
            anchorTimeSeconds = timeSeconds
            anchorVersion++
        }
    }

    /**
     * 推進一顯示幀，回傳是否仍需下一幀。
     * - 錨點外推目標 target = phase + rate × clamp(now − anchor, 0, 0.5)，
     *   僅作回收基準，不直接作圖；
     * - 首幀或 dt > 0.25 s（迴圈暫停／背景回歸後首幀）：直接重同步
     *   至 target（圖案其間凍結，跳變不可見）；
     * - 靜止判準：|rate| ≤ 0.02 時外推位移可忽略，積分至貼合後停幀。
     */
    fun tick(frameTimeNanos: Long): Boolean {
        val now = frameTimeNanos / 1e9
        val elapsed = (now - anchorTimeSeconds).coerceIn(0.0, 0.5)
        val target = anchorPhase + anchorRate * elapsed
        val last = lastFrameSeconds
        if (!hasPhase || last == null) {
            displayPhase.doubleValue = wrapPhase(target)
            displayRate = anchorRate
            hasPhase = true
            lastFrameSeconds = now
            return abs(anchorRate) > SETTLED_RATE
        }
        val dt = now - last
        lastFrameSeconds = now
        if (dt > 0.25) {
            displayPhase.doubleValue = wrapPhase(target)
            displayRate = anchorRate
            return abs(anchorRate) > SETTLED_RATE
        }
        val step = maxOf(0.0, dt)
        val rateBlend = 1 - exp(-step / RATE_TAU)
        displayRate += (anchorRate - displayRate) * rateBlend
        var next = displayPhase.doubleValue + displayRate * step
        val residual = wrapPi(target - next)
        next += residual * (1 - exp(-step / RESIDUAL_TAU))
        displayPhase.doubleValue = wrapPhase(next)
        // 仍需幀：轉速未落定，或與目標的最短弧殘差仍可見。
        return abs(anchorRate) > SETTLED_RATE || abs(residual) > 0.001
    }

    companion object {
        /** displayRate 趨近錨點轉速的時間常數（秒；iOS τ=50 ms）。 */
        const val RATE_TAU = 0.050
        /** 位置殘差回收時間常數（秒；iOS τ=90 ms）。 */
        const val RESIDUAL_TAU = 0.090
        /** 靜止判準（弧度／秒；iOS |rate| ≤ 0.02 停繪）。 */
        const val SETTLED_RATE = 0.02
    }

    private fun wrapPi(x: Double): Double {
        var r = x % (2 * Math.PI)
        if (r > Math.PI) r -= 2 * Math.PI
        if (r < -Math.PI) r += 2 * Math.PI
        return r
    }

    private fun wrapPhase(x: Double): Double {
        var r = x % (2 * Math.PI)
        if (r < 0) r += 2 * Math.PI
        return r
    }
}

/** 頻閃盤幾何（iOS StrobeView 同值）：中心 (160, 100)、三環（半徑／厚／段數）。 */
private object StrobeGeometry {
    const val CX = 160.0
    const val CY = 100.0
    /** 亮段圖案位圖的半邊長（設計單位）：外環外緣 91 → 圖案域 182×182。 */
    const val PATTERN_HALF = 91.0
    const val DUTY = 0.52

    data class Ring(val radius: Double, val thickness: Double, val segments: Int)

    val rings = listOf(
        Ring(84.0, 14.0, 36),
        Ring(62.0, 12.0, 24),
        Ring(40.0, 10.0, 12),
    )

    /** 一環的全部亮段（偶數索引段）合成單一路徑（圖案域坐標，原點＝盤心）。 */
    fun litSectorsPath(ring: Ring): Path {
        val path = Path()
        val step = 2 * Math.PI / ring.segments
        val rOut = ring.radius + ring.thickness / 2
        val rIn = ring.radius - ring.thickness / 2
        var i = 0
        while (i < ring.segments) {
            val a0 = i * step
            val a1 = a0 + step * DUTY
            val samples = maxOf(2, ceil((a1 - a0) / (Math.PI / 60)).toInt())
            for (j in 0..samples) {
                val a = a0 + (a1 - a0) * j / samples
                val p = Offset(
                    (PATTERN_HALF + rOut * cos(a)).toFloat(),
                    (PATTERN_HALF + rOut * sin(a)).toFloat(),
                )
                if (j == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            for (j in samples downTo 0) {
                val a = a0 + (a1 - a0) * j / samples
                path.lineTo(
                    (PATTERN_HALF + rIn * cos(a)).toFloat(),
                    (PATTERN_HALF + rIn * sin(a)).toFloat(),
                )
            }
            path.close()
            i += 2
        }
        return path
    }

    /** 整環底帶路徑（顯示域坐標，even-odd 雙圓）。 */
    fun bandPath(ring: Ring): Path {
        val path = Path()
        path.fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
        val rOut = ring.radius + ring.thickness / 2
        val rIn = ring.radius - ring.thickness / 2
        path.addOval(
            androidx.compose.ui.geometry.Rect(
                Offset((CX - rOut).toFloat(), (CY - rOut).toFloat()),
                Offset((CX + rOut).toFloat(), (CY + rOut).toFloat()),
            )
        )
        path.addOval(
            androidx.compose.ui.geometry.Rect(
                Offset((CX - rIn).toFloat(), (CY - rIn).toFloat()),
                Offset((CX + rIn).toFloat(), (CY + rIn).toFloat()),
            )
        )
        return path
    }
}

private const val STROBE_BITMAP_SCALE = 3f

/** 底帶預繪製（顏色取 textMuted，不透明度在作圖時以 drawImage alpha 套用；冠標不入位圖，見作圖處註）。 */
@Composable
private fun rememberStrobeBandBitmap(palette: TunerPalette): ImageBitmap {
    return remember(palette) {
        val bitmap = ImageBitmap(
            (320 * STROBE_BITMAP_SCALE).toInt(),
            (190 * STROBE_BITMAP_SCALE).toInt(),
        )
        CanvasDrawScope().draw(
            Density(1f),
            LayoutDirection.Ltr,
            ComposeCanvas(bitmap),
            androidx.compose.ui.geometry.Size(320 * STROBE_BITMAP_SCALE, 190 * STROBE_BITMAP_SCALE),
        ) {
            withTransform({ scale(STROBE_BITMAP_SCALE, STROBE_BITMAP_SCALE) }) {
                for (ring in StrobeGeometry.rings) {
                    drawPath(
                        path = StrobeGeometry.bandPath(ring),
                        color = palette.textMuted,
                        style = Fill,
                    )
                }
            }
        }
        bitmap
    }
}

/** 亮段圖案預繪製（phase = 0 的點列，圖案域 182×182；顏色入鍵，accent／ok 各一張）。 */
@Composable
private fun rememberStrobeLitBitmap(color: androidx.compose.ui.graphics.Color): ImageBitmap {
    return remember(color) {
        val size = (StrobeGeometry.PATTERN_HALF * 2).toInt()
        val bitmap = ImageBitmap(
            (size * STROBE_BITMAP_SCALE).toInt(),
            (size * STROBE_BITMAP_SCALE).toInt(),
        )
        CanvasDrawScope().draw(
            Density(1f),
            LayoutDirection.Ltr,
            ComposeCanvas(bitmap),
            androidx.compose.ui.geometry.Size(
                size * STROBE_BITMAP_SCALE,
                size * STROBE_BITMAP_SCALE,
            ),
        ) {
            withTransform({ scale(STROBE_BITMAP_SCALE, STROBE_BITMAP_SCALE) }) {
                for (ring in StrobeGeometry.rings) {
                    drawPath(StrobeGeometry.litSectorsPath(ring), color = color)
                }
            }
        }
        bitmap
    }
}
