package com.laurent.acousticreference.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.laurent.acousticreference.ui.theme.LocalTunerPalette

@Composable
internal fun motionEnabled(): Boolean {
    val duration = rememberCoroutineScope().coroutineContext[MotionDurationScale]
    return (duration?.scaleFactor ?: 1f) > 0f && android.animation.ValueAnimator.areAnimatorsEnabled()
}

/** Passive optical feedback. Never consume taps, slider movement or scroll gestures. */
@Composable
internal fun Modifier.glassFeedback(contour: Shape, depress: Boolean = true): Modifier {
    val palette = LocalTunerPalette.current
    val motion = motionEnabled()
    val glint = if (palette.isPit) palette.accent else Color.White
    var spot by remember { mutableStateOf(Offset.Zero) }
    var pressed by remember { mutableStateOf(false) }
    val pressure = animateFloatAsState(
        if (pressed) 1f else 0f,
        animationSpec = if (pressed) tween(75) else spring(dampingRatio = 0.77f, stiffness = 480f),
        label = "Glass pressure",
    )
    return this
        .pointerInput(Unit) {
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                spot = first.position
                pressed = true
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val finger = event.changes.firstOrNull { it.id == first.id } ?: break
                        if (!finger.pressed || event.changes.size > 1) break
                        val p = finger.position
                        if (p.x !in 0f..size.width.toFloat() || p.y !in 0f..size.height.toFloat()) break
                        spot = p
                    }
                } finally {
                    pressed = false
                }
            }
        }
        .graphicsLayer {
            if (motion && depress) {
                scaleX = 1f - 0.022f * pressure.value
                scaleY = 1f - 0.034f * pressure.value
            }
        }
        .drawWithCache {
            val edge = contour.createOutline(size, layoutDirection, this)
            val line = Stroke(1.dp.toPx())
            val rim = Brush.verticalGradient(listOf(
                glint.copy(alpha = if (palette.isDark) 0.36f else 0.74f),
                glint.copy(alpha = 0.08f),
                palette.textMuted.copy(alpha = 0.2f),
            ))
            val radius = (size.minDimension * 1.2f).coerceIn(55.dp.toPx(), 128.dp.toPx())
            onDrawWithContent {
                drawContent()
                drawOutline(edge, rim, style = line)
                val intensity = pressure.value.coerceIn(0f, 1f)
                if (motion && intensity > 0.001f) {
                    val lens = Brush.radialGradient(
                        listOf(glint, glint.copy(alpha = 0f)), center = spot, radius = radius)
                    drawOutline(edge, lens, alpha = intensity * 0.14f)
                    drawOutline(edge, lens, alpha = intensity * 0.62f, style = line)
                }
            }
        }
}
