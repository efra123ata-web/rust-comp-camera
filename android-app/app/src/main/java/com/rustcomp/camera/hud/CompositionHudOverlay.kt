package com.rustcomp.camera.hud

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rustcomp.camera.bridge.CompositionUiState
import com.rustcomp.camera.bridge.EdgeAlertUi
import com.rustcomp.camera.bridge.EdgeSide
import com.rustcomp.camera.bridge.HudState
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private val ColorCoral = Color(0xFFF55C54)
private val ColorAmber = Color(0xFFF4B648)
private val ColorMint = Color(0xFF5EDA98)
private val ColorSoftWhite = Color(0xFFF6F8FA)

/**
 * Non-intrusive Leica-inspired AI Composition 2.0 HUD rendered via Compose `Canvas`.
 *
 * Does not intercept touch events so tap-to-focus gestures pass directly to `PreviewView`.
 * Smoothly fades toward 0 alpha when [CompositionUiState.hudState] reaches [HudState.BALANCED].
 */
@Composable
fun CompositionHudOverlay(
    state: CompositionUiState,
    activeLutName: String?,
    modifier: Modifier = Modifier,
) {
    val targetAlpha = if (!state.nativeLoaded) 0.9f else state.hudAlpha.coerceIn(0f, 1f)
    val animatedAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = 220),
        label = "hudAlpha",
    )

    Box(modifier = modifier.fillMaxSize()) {
        // 1. Minimal non-intrusive visual guidance canvas
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .alpha(animatedAlpha),
        ) {
            drawSubtleThirdsTicks()

            // Outer 10% border soft coral-red glow alerts
            state.edgeAlerts.forEach { alert ->
                drawEdgeAlertGlow(alert)
            }

            // Warm amber dashed rectangles around Light Pockets
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f), 0f)
            state.lightPockets.forEachIndexed { idx, pocket ->
                val pAlpha = if (idx == 0) 0.88f else 0.56f
                drawRoundRect(
                    color = ColorAmber.copy(alpha = pAlpha),
                    topLeft = Offset(pocket.x * size.width, pocket.y * size.height),
                    size = Size(pocket.w * size.width, pocket.h * size.height),
                    cornerRadius = CornerRadius(14f, 14f),
                    style = Stroke(width = 3.2f, pathEffect = dashEffect),
                )
            }

            // Minimal centered horizon/roll level indicator
            drawHorizonBar(state.fusedRollDeg, state.isLevel)

            // Visual centroid crosshair, target anchor ring & short camera nudge arrow
            val cx = state.centroidX * size.width
            val cy = state.centroidY * size.height
            val tx = state.targetX * size.width
            val ty = state.targetY * size.height

            drawCircle(
                color = ColorMint.copy(alpha = 0.65f),
                radius = 18.dp.toPx(),
                center = Offset(tx, ty),
                style = Stroke(width = 2.2f),
            )
            drawCircle(
                color = ColorMint.copy(alpha = 0.82f),
                radius = 3.dp.toPx(),
                center = Offset(tx, ty),
            )

            val nudgeMag = sqrt(state.nudgeX * state.nudgeX + state.nudgeY * state.nudgeY)
            if (nudgeMag > 0.14f) {
                val len = 46.dp.toPx() * nudgeMag.coerceAtMost(1f)
                val endX = cx + (state.nudgeX / nudgeMag) * len
                val endY = cy + (state.nudgeY / nudgeMag) * len
                drawArrow(Offset(cx, cy), Offset(endX, endY), ColorSoftWhite.copy(alpha = 0.88f))
            }

            drawCrosshair(Offset(cx, cy), 12.dp.toPx(), ColorSoftWhite.copy(alpha = 0.92f))
        }

        // 2. Compact floating telemetry pill (top-center)
        val dotColor = when {
            !state.nativeLoaded -> ColorAmber
            state.hudState == HudState.BALANCED -> ColorMint
            state.edgeAlerts.isNotEmpty() -> ColorCoral
            else -> ColorAmber
        }
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 64.dp)
                .background(Color(0xA6121418), RoundedCornerShape(999.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(dotColor, CircleShape),
            )
            if (!state.nativeLoaded) {
                Text(
                    text = "等待编入 libcomp_core.so",
                    color = ColorSoftWhite,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            } else {
                val ms = state.processingUs / 1000f
                val lutSuffix = if (activeLutName != null) " · $activeLutName" else ""
                Text(
                    text = "${"%.0f".format(state.score)}分 · 留白${"%.0f".format(state.negativeSpaceRatio * 100f)}% · ${"%+.1f".format(state.fusedRollDeg)}° · ${"%.2f".format(ms)}ms$lutSuffix",
                    color = ColorSoftWhite,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

private fun DrawScope.drawSubtleThirdsTicks() {
    val arm = 10.dp.toPx()
    val stroke = 1.6f
    val color = ColorSoftWhite.copy(alpha = 0.25f)
    val xs = floatArrayOf(size.width / 3f, size.width * 2f / 3f)
    val ys = floatArrayOf(size.height / 3f, size.height * 2f / 3f)
    for (x in xs) {
        for (y in ys) {
            drawLine(color, Offset(x - arm, y), Offset(x + arm, y), strokeWidth = stroke)
            drawLine(color, Offset(x, y - arm), Offset(x, y + arm), strokeWidth = stroke)
        }
    }
}

private fun DrawScope.drawEdgeAlertGlow(alert: EdgeAlertUi) {
    val peakAlpha = (0.24f + 0.34f * alert.severity).coerceIn(0f, 0.58f)
    val bandX = size.width * 0.10f
    val bandY = size.height * 0.10f

    when (alert.side) {
        EdgeSide.TOP -> {
            val x0 = alert.spanStart * size.width
            val x1 = alert.spanEnd * size.width
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(ColorCoral.copy(alpha = peakAlpha), Color.Transparent),
                    startY = 0f,
                    endY = bandY,
                ),
                topLeft = Offset(x0, 0f),
                size = Size((x1 - x0).coerceAtLeast(1f), bandY),
            )
        }
        EdgeSide.BOTTOM -> {
            val x0 = alert.spanStart * size.width
            val x1 = alert.spanEnd * size.width
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, ColorCoral.copy(alpha = peakAlpha)),
                    startY = size.height - bandY,
                    endY = size.height,
                ),
                topLeft = Offset(x0, size.height - bandY),
                size = Size((x1 - x0).coerceAtLeast(1f), bandY),
            )
        }
        EdgeSide.LEFT -> {
            val y0 = alert.spanStart * size.height
            val y1 = alert.spanEnd * size.height
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(ColorCoral.copy(alpha = peakAlpha), Color.Transparent),
                    startX = 0f,
                    endX = bandX,
                ),
                topLeft = Offset(0f, y0),
                size = Size(bandX, (y1 - y0).coerceAtLeast(1f)),
            )
        }
        EdgeSide.RIGHT -> {
            val y0 = alert.spanStart * size.height
            val y1 = alert.spanEnd * size.height
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, ColorCoral.copy(alpha = peakAlpha)),
                    startX = size.width - bandX,
                    endX = size.width,
                ),
                topLeft = Offset(size.width - bandX, y0),
                size = Size(bandX, (y1 - y0).coerceAtLeast(1f)),
            )
        }
    }
}

private fun DrawScope.drawHorizonBar(rollDeg: Float, isLevel: Boolean) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val color = if (isLevel) ColorMint else ColorAmber

    val refIn = 62.dp.toPx()
    val refOut = 76.dp.toPx()
    drawLine(
        ColorSoftWhite.copy(alpha = 0.5f),
        Offset(cx - refOut, cy),
        Offset(cx - refIn, cy),
        strokeWidth = 2f,
    )
    drawLine(
        ColorSoftWhite.copy(alpha = 0.5f),
        Offset(cx + refIn, cy),
        Offset(cx + refOut, cy),
        strokeWidth = 2f,
    )

    val rad = Math.toRadians(rollDeg.toDouble())
    val dx = cos(rad).toFloat()
    val dy = sin(rad).toFloat()
    val inner = 12.dp.toPx()
    val outer = 52.dp.toPx()
    drawLine(
        color = color.copy(alpha = 0.9f),
        start = Offset(cx - dx * outer, cy - dy * outer),
        end = Offset(cx - dx * inner, cy - dy * inner),
        strokeWidth = 3.2f,
    )
    drawLine(
        color = color.copy(alpha = 0.9f),
        start = Offset(cx + dx * inner, cy + dy * inner),
        end = Offset(cx + dx * outer, cy + dy * outer),
        strokeWidth = 3.2f,
    )
}

private fun DrawScope.drawCrosshair(center: Offset, radius: Float, color: Color) {
    val gap = radius * 0.3f
    val stroke = 2.8f
    drawLine(color, Offset(center.x - radius, center.y), Offset(center.x - gap, center.y), stroke)
    drawLine(color, Offset(center.x + gap, center.y), Offset(center.x + radius, center.y), stroke)
    drawLine(color, Offset(center.x, center.y - radius), Offset(center.x, center.y - gap), stroke)
    drawLine(color, Offset(center.x, center.y + gap), Offset(center.x, center.y + radius), stroke)
}

private fun DrawScope.drawArrow(start: Offset, end: Offset, color: Color) {
    drawLine(color, start, end, strokeWidth = 3f)
    val ang = kotlin.math.atan2((end.y - start.y).toDouble(), (end.x - start.x).toDouble())
    val head = 9.dp.toPx()
    val a1 = ang + 2.55
    val a2 = ang - 2.55
    drawLine(
        color,
        end,
        Offset(end.x + head * cos(a1).toFloat(), end.y + head * sin(a1).toFloat()),
        strokeWidth = 3f,
    )
    drawLine(
        color,
        end,
        Offset(end.x + head * cos(a2).toFloat(), end.y + head * sin(a2).toFloat()),
        strokeWidth = 3f,
    )
}
