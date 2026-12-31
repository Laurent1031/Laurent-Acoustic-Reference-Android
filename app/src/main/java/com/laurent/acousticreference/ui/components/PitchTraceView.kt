package com.laurent.acousticreference.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laurent.acousticreference.data.L10n
import com.laurent.acousticreference.feature.tuner.TraceSample
import com.laurent.acousticreference.ui.theme.LocalTunerPalette
import com.laurent.acousticreference.ui.theme.TunerPalette
import kotlin.math.abs
import kotlin.math.sin

/**
 * 音高軌跡：等比移植 iOS `PitchTraceView`。
 * - 時間窗 8 s、音分域 ±50；容差帶（ok 色 0.08）、中心虛線、
 *   連續段（柔光漸層填充＋accent 線 1.6）、末端點（容差內 ok，
 *   否則 accent）；cents = null 處斷段（不連假線）。
 * - 待機（未開麥且非定格讀數態）：緩漂正弦波動畫（iOS 待機波
 *   公式逐項同值，見 drawIdleWave），麥克風開啟後由真實數據
 *   接管（任務定版；iOS 返修批 10 以「麥克風未運行」為待機
 *   判準，停麥後舊樣本殘留不擋待機波）。
 * - 左上標題「音高軌跡 · PITCH TRACE」、右上穩定度徽章為
 *   Compose 文字層（同 iOS 的 Text 疊加，不進 Canvas）。
 * - 點按切換定格（onTap 由 ViewModel 處理；iOS 同）。
 *
 * 待機波以 25 Hz 量化時間驅動（iOS TimelineView 25 fps 同），
 * 不跟滿顯示幀率，省電且波形速度與 iOS 一致。
 */
@Composable
fun PitchTraceView(
    samples: List<TraceSample>,
    tolerance: Double,
    frozen: Boolean,
    micActive: Boolean,
    badgeText: String,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    pageVisible: Boolean = true,
) {
    val palette = LocalTunerPalette.current
    val shape = RoundedCornerShape(14.dp)

    // 待機判準（iOS 返修批 10）：麥未開即待機；凍結定格且有
    // 數據時例外，保留定格軌跡供讀數。
    val hasSignal = micActive || (frozen && samples.any { it.cents != null })
    var idleTimeSeconds by remember { mutableDoubleStateOf(0.0) }
    val motion = motionEnabled()
    LaunchedEffect(hasSignal, pageVisible, motion) {
        if (hasSignal || !pageVisible || !motion) return@LaunchedEffect
        // 25Hz 計時器驅動，不以顯示幀率空轉（省電）。
        while (true) {
            idleTimeSeconds = (System.nanoTime() / 40_000_000L) * 0.04
            kotlinx.coroutines.delay(40)
        }
    }

    // 每幀 Path／PathEffect 復用（性能批）：軌跡線、填充、待機波
    // 共用同一組物件，draw 時 reset 重建，零逐幀分配。
    val linePath = remember { Path() }
    val fillPath = remember { Path() }
    val dashEffect = remember {
        androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(4f, 4f))
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(palette.traceBackground)
            .border(
                width = 1.dp,
                color = if (frozen) palette.accent.copy(alpha = 0.5f) else palette.traceBorder,
                shape = shape,
            )
            .semantics { contentDescription = L10n.t("音高轨迹，点按定格") }
            .clickable(role = Role.Button, onClick = onTap)
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (hasSignal) {
                drawTrace(samples, tolerance, frozen, palette, linePath, fillPath, dashEffect)
            } else {
                @Suppress("UNUSED_EXPRESSION")
                idleTimeSeconds // 訂閱待機時鐘（值變更才重繪）
                drawIdleWave(idleTimeSeconds, tolerance, palette, linePath, fillPath, dashEffect)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 5.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = L10n.t("音高轨迹 · PITCH TRACE"),
                fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                fontWeight = FontWeight.Bold,
                color = palette.textMuted,
                modifier = Modifier.weight(1f).padding(end = 4.dp),
            )
            Text(
                text = badgeText,
                fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                fontWeight = FontWeight.Bold,
                color = if (frozen) { if (palette.isDark) Color.Black else Color.White } else palette.textSecondary,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .background(
                        color = if (frozen) {
                            palette.accent
                        } else if (palette.isDark) {
                            Color.White.copy(alpha = 0.06f)
                        } else {
                            Color.Black.copy(alpha = 0.05f)
                        },
                        shape = RoundedCornerShape(percent = 50),
                    )
                    .padding(horizontal = 6.dp, vertical = 1.5.dp),
            )
        }
    }
}

private const val TRACE_SPAN_SECONDS = 8.0
private const val TRACE_RANGE_CENTS = 50.0

private fun yFor(cents: Double, height: Float): Float {
    val clamped = cents.coerceIn(-TRACE_RANGE_CENTS, TRACE_RANGE_CENTS)
    return height / 2f - (clamped / TRACE_RANGE_CENTS).toFloat() * (height / 2f - 3f)
}

/** 真實軌跡（iOS drawTrace 同序：容差帶→中心虛線→分段線＋填充→末端點）。 */
private fun DrawScope.drawTrace(
    samples: List<TraceSample>,
    tolerance: Double,
    frozen: Boolean,
    palette: TunerPalette,
    linePath: Path,
    fillPath: Path,
    dashEffect: androidx.compose.ui.graphics.PathEffect,
) {
    val w = size.width
    val h = size.height
    if (w <= 4f || h <= 4f) return
    val last = samples.lastOrNull() ?: return
    // 容差帶。
    val bandTop = yFor(tolerance, h)
    drawRect(
        color = palette.ok,
        topLeft = Offset(0f, bandTop),
        size = Size(w, yFor(-tolerance, h) - bandTop),
        alpha = 0.08f,
    )
    // 中心虛線。
    drawLine(
        color = palette.textMuted,
        start = Offset(0f, h / 2f),
        end = Offset(w, h / 2f),
        strokeWidth = 1f,
        alpha = 0.5f,
        pathEffect = dashEffect,
    )
    val tEnd = last.timeSeconds
    // 分段串流寫入復用 Path（不建 segment 清單）：斷段時 flush 繪製。
    var segmentCount = 0
    var segmentFirstX = 0f
    var segmentLastX = 0f
    var lastValid: TraceSample? = null
    fun flush() {
        if (segmentCount > 1) {
            fillPath.reset()
            fillPath.addPath(linePath)
            fillPath.lineTo(segmentLastX, h)
            fillPath.lineTo(segmentFirstX, h)
            fillPath.close()
            drawPath(
                fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        palette.accent.copy(alpha = 0.023f),
                        palette.accent.copy(alpha = 0.11f),
                        palette.accent.copy(alpha = 0.023f),
                    ),
                    startY = h,
                    endY = 0f,
                ),
            )
            drawPath(
                linePath,
                color = palette.accent,
                alpha = if (frozen) 0.5f else 0.95f,
                style = Stroke(width = 1.6f),
            )
        }
        segmentCount = 0
    }
    val span = (w - 6.dp.toPx()).coerceAtLeast(0f)
    for (s in samples) {
        val c = s.cents
        if (c == null || !c.isFinite()) {
            flush()
            continue
        }
        val x = span - ((tEnd - s.timeSeconds) / TRACE_SPAN_SECONDS).toFloat() * span
        if (x < -4f) continue
        lastValid = s
        val px = maxOf(0f, x)
        val py = yFor(c, h)
        if (segmentCount == 0) {
            linePath.reset()
            linePath.moveTo(px, py)
            segmentFirstX = px
        } else {
            linePath.lineTo(px, py)
        }
        segmentLastX = px
        segmentCount++
    }
    flush()
    // 末端點（最新有效樣本）。
    val newest = lastValid
    if (newest != null) {
        val c = newest.cents!!
        val x = span - ((tEnd - newest.timeSeconds) / TRACE_SPAN_SECONDS).toFloat() * span
        val ink = if (abs(c) <= tolerance) palette.ok else palette.accent
        val point = Offset(maxOf(0f, x), yFor(c, h))
        drawCircle(ink.copy(alpha = 0.18f), 5.5.dp.toPx(), point)
        drawCircle(ink, 2.4.dp.toPx(), point)
    }
}

/**
 * 待機正弦波（iOS drawIdle 逐項同值）：容差帶 0.07、±25¢ 參考
 * 線 0.22、中心虛線 0.42；波形 y = h/2 + sin(x/57 + ts/0.9)·A·0.4
 * + sin(x/23 − ts/1.4)·A·0.18，A = h·0.15·(0.7 + 0.3·sin(ts/2.6))
 * （幅度呼吸）；填充 accent 0.10、線 0.45／1.4（返修批 10 的
 * 可見度上調值）。x 以像素步進（iOS 以 point 步進，密度差異
 * 只影響波長的像素呈現，視覺等價）。
 */
private fun DrawScope.drawIdleWave(
    ts: Double,
    tolerance: Double,
    palette: TunerPalette,
    linePath: Path,
    fillPath: Path,
    dashEffect: androidx.compose.ui.graphics.PathEffect,
) {
    val w = size.width
    val h = size.height
    if (w <= 4f || h <= 4f) return
    val bandTop = yFor(tolerance, h)
    drawRect(
        color = palette.ok,
        topLeft = Offset(0f, bandTop),
        size = Size(w, yFor(-tolerance, h) - bandTop),
        alpha = 0.07f,
    )
    for (ref in listOf(-25.0, 25.0)) {
        drawLine(
            color = palette.textMuted,
            start = Offset(0f, yFor(ref, h)),
            end = Offset(w, yFor(ref, h)),
            strokeWidth = 1f,
            alpha = 0.22f,
        )
    }
    drawLine(
        color = palette.textMuted,
        start = Offset(0f, h / 2f),
        end = Offset(w, h / 2f),
        strokeWidth = 1f,
        alpha = 0.42f,
        pathEffect = dashEffect,
    )
    val amp = h * 0.15 * (0.7 + 0.3 * sin(ts / 2.6))
    linePath.reset()
    val steps = maxOf(2, w.toInt())
    for (i in 0..steps) {
        val x = i.toFloat()
        val y = h / 2.0 +
            sin(x / 57.0 + ts / 0.9) * amp * 0.4 +
            sin(x / 23.0 - ts / 1.4) * amp * 0.18
        if (i == 0) linePath.moveTo(x, y.toFloat()) else linePath.lineTo(x, y.toFloat())
    }
    fillPath.reset()
    fillPath.addPath(linePath)
    fillPath.lineTo(w, h)
    fillPath.lineTo(0f, h)
    fillPath.close()
    drawPath(fillPath, color = palette.accent, alpha = 0.10f)
    drawPath(linePath, color = palette.accent, alpha = 0.45f, style = Stroke(width = 1.4f))
}
