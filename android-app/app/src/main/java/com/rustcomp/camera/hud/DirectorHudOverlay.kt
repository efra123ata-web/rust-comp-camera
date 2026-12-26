package com.rustcomp.camera.hud

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rustcomp.camera.camera.DeviceOrientation
import com.rustcomp.camera.camera.uprightRectToPreview
import com.rustcomp.camera.camera.uprightToPreview
import com.rustcomp.camera.director.DirectorStage
import com.rustcomp.camera.director.DirectorUiState
import com.rustcomp.camera.ui.theme.OpticsColors
import kotlin.math.cos
import kotlin.math.sin

/**
 * Precision Optics viewfinder HUD rendered strictly inside the 3:4 WYSIWYG frame.
 *
 * Inverse-maps upright Rust/ML Kit coordinates back into portrait preview space so
 * landscape shooting aligns pixel-for-pixel, while rotating coaching text/badges 90°
 * smoothly to stay upright to the photographer's eyes.
 */
@Composable
fun DirectorHudOverlay(
    state: DirectorUiState,
    @Suppress("UNUSED_PARAMETER") activeLutName: String?,
    onSkipDistance: () -> Unit,
    onResetDirector: () -> Unit,
    onClearVlmDirective: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val animHold by animateFloatAsState(
        targetValue = state.holdProgress,
        animationSpec = tween(durationMillis = 80),
        label = "holdArc",
    )
    val uiRot by animateFloatAsState(
        targetValue = state.orientation.uiRotationDeg,
        animationSpec = tween(durationMillis = 220),
        label = "hudUiRot",
    )
    val ori = state.orientation

    Box(modifier = modifier.fillMaxSize()) {
        // 1. Hairline optical overlays inverse-mapped to portrait preview coordinates
        Canvas(modifier = Modifier.fillMaxSize()) {
            val plan = state.plan
            when (state.stage) {
                DirectorStage.SEARCHING -> {
                    state.subjects.candidates.forEach { subj ->
                        val r = uprightRectToPreview(
                            subj.rect.left,
                            subj.rect.top,
                            subj.rect.width(),
                            subj.rect.height(),
                            ori,
                        )
                        drawCornerBrackets(
                            x0 = r.left * size.width,
                            y0 = r.top * size.height,
                            x1 = r.right * size.width,
                            y1 = r.bottom * size.height,
                            color = OpticsColors.PorcelainWhite.copy(alpha = 0.34f),
                            stroke = 1.5f,
                        )
                    }
                    state.subjects.locked?.let { locked ->
                        val r = uprightRectToPreview(
                            locked.rect.left,
                            locked.rect.top,
                            locked.rect.width(),
                            locked.rect.height(),
                            ori,
                        )
                        drawCornerBrackets(
                            x0 = r.left * size.width,
                            y0 = r.top * size.height,
                            x1 = r.right * size.width,
                            y1 = r.bottom * size.height,
                            color = OpticsColors.TitaniumGold.copy(alpha = 0.90f),
                            stroke = 2.6f,
                        )
                    }
                }

                DirectorStage.DISTANCE -> {
                    if (plan != null) {
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val swap = ori != DeviceOrientation.PORTRAIT
                        val rawW = if (swap) plan.subjectH else plan.subjectW
                        val rawH = if (swap) plan.subjectW else plan.subjectH
                        val baseW = (rawW * size.width).coerceAtLeast(72f)
                        val baseH = (rawH * size.height).coerceAtLeast(80f)
                        val scale = plan.targetBoxScale.coerceIn(0.45f, 1.85f)
                        val tw = (baseW * scale).coerceAtMost(size.width * 0.78f)
                        val th = (baseH * scale).coerceAtMost(size.height * 0.68f)
                        val dash = PathEffect.dashPathEffect(floatArrayOf(18f, 12f), 0f)
                        drawRoundRect(
                            color = OpticsColors.TitaniumGold.copy(alpha = 0.85f),
                            topLeft = Offset(cx - tw * 0.5f, cy - th * 0.5f),
                            size = Size(tw, th),
                            cornerRadius = CornerRadius(10f, 10f),
                            style = Stroke(width = 2.2f, pathEffect = dash),
                        )
                        drawCornerBrackets(
                            x0 = cx - baseW * 0.5f,
                            y0 = cy - baseH * 0.5f,
                            x1 = cx + baseW * 0.5f,
                            y1 = cy + baseH * 0.5f,
                            color = OpticsColors.PorcelainWhite.copy(alpha = 0.36f),
                            stroke = 1.5f,
                        )
                    }
                }

                DirectorStage.LEVEL -> {
                    val roll = plan?.fusedRollDeg ?: 0f
                    drawCenterSpiritLevel(
                        rollDeg = roll,
                        isLevel = kotlin.math.abs(roll) <= 1.5f,
                        baseAngleDeg = ori.uiRotationDeg,
                    )
                }

                DirectorStage.AIM_AND_HOLD -> {
                    if (plan != null) {
                        val cropRect = uprightRectToPreview(plan.cropX, plan.cropY, plan.cropW, plan.cropH, ori)
                        val dash = PathEffect.dashPathEffect(floatArrayOf(14f, 12f), 0f)
                        drawRoundRect(
                            color = OpticsColors.PorcelainWhite.copy(alpha = 0.22f),
                            topLeft = Offset(cropRect.left * size.width, cropRect.top * size.height),
                            size = Size(cropRect.width() * size.width, cropRect.height() * size.height),
                            cornerRadius = CornerRadius(8f, 8f),
                            style = Stroke(width = 1.4f, pathEffect = dash),
                        )

                        val center = Offset(size.width * 0.5f, size.height * 0.5f)
                        val (ax, ay) = uprightToPreview(plan.targetAimX, plan.targetAimY, ori)
                        val aim = Offset(ax * size.width, ay * size.height)

                        drawLine(
                            color = OpticsColors.PorcelainWhite.copy(alpha = 0.42f),
                            start = center,
                            end = aim,
                            strokeWidth = 1.6f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f),
                        )

                        val ringRadius = 22.dp.toPx()
                        val ringColor = if (animHold > 0.01f) OpticsColors.TitaniumGold else OpticsColors.PorcelainWhite.copy(alpha = 0.8f)
                        drawCircle(
                            color = ringColor.copy(alpha = 0.34f),
                            radius = ringRadius,
                            center = aim,
                            style = Stroke(width = 1.8f),
                        )
                        if (animHold > 0.01f) {
                            drawArc(
                                color = OpticsColors.TitaniumGold,
                                startAngle = -90f,
                                sweepAngle = 360f * animHold,
                                useCenter = false,
                                topLeft = Offset(aim.x - ringRadius, aim.y - ringRadius),
                                size = Size(ringRadius * 2f, ringRadius * 2f),
                                style = Stroke(width = 3.6f, cap = StrokeCap.Round),
                            )
                        }
                        drawCircle(color = ringColor, radius = 2.8.dp.toPx(), center = aim)

                        val arm = 10.dp.toPx()
                        val gap = 3.5.dp.toPx()
                        drawLine(OpticsColors.PorcelainWhite, Offset(center.x - arm, center.y), Offset(center.x - gap, center.y), 1.8f)
                        drawLine(OpticsColors.PorcelainWhite, Offset(center.x + gap, center.y), Offset(center.x + arm, center.y), 1.8f)
                        drawLine(OpticsColors.PorcelainWhite, Offset(center.x, center.y - arm), Offset(center.x, center.y - gap), 1.8f)
                        drawLine(OpticsColors.PorcelainWhite, Offset(center.x, center.y + gap), Offset(center.x, center.y + arm), 1.8f)
                    }
                }

                DirectorStage.AUTO_ZOOMING -> {
                    val center = Offset(size.width * 0.5f, size.height * 0.5f)
                    drawCircle(
                        color = OpticsColors.TitaniumGold.copy(alpha = 0.82f),
                        radius = 36.dp.toPx(),
                        center = center,
                        style = Stroke(width = 2.2f),
                    )
                    drawCircle(
                        color = OpticsColors.TitaniumGold.copy(alpha = 0.22f),
                        radius = 52.dp.toPx(),
                        center = center,
                        style = Stroke(width = 1.2f),
                    )
                }

                DirectorStage.LOCKED_READY -> {
                    val center = Offset(size.width * 0.5f, size.height * 0.5f)
                    drawCircle(
                        color = OpticsColors.OpticsMint.copy(alpha = 0.58f),
                        radius = 24.dp.toPx(),
                        center = center,
                        style = Stroke(width = 1.6f),
                    )
                    drawCircle(
                        color = OpticsColors.OpticsMint,
                        radius = 2.4.dp.toPx(),
                        center = center,
                    )
                }
            }
        }

        // 2. Calm top-edge hairline coaching capsule rotating smoothly upright in landscape
        val accent = when (state.stage) {
            DirectorStage.LOCKED_READY -> OpticsColors.OpticsMint
            DirectorStage.DISTANCE, DirectorStage.AUTO_ZOOMING -> OpticsColors.TitaniumGold
            else -> if (state.holdProgress > 0.01f) OpticsColors.TitaniumGold else OpticsColors.PorcelainWhite
        }
        val pillAlignment = when (ori) {
            DeviceOrientation.PORTRAIT -> Alignment.TopCenter
            DeviceOrientation.LANDSCAPE_LEFT -> Alignment.CenterEnd
            DeviceOrientation.LANDSCAPE_RIGHT -> Alignment.CenterStart
        }
        val pillPadding = when (ori) {
            DeviceOrientation.PORTRAIT -> Modifier.padding(top = 10.dp)
            DeviceOrientation.LANDSCAPE_LEFT -> Modifier.padding(end = 10.dp)
            DeviceOrientation.LANDSCAPE_RIGHT -> Modifier.padding(start = 10.dp)
        }
        Column(
            modifier = Modifier
                .align(pillAlignment)
                .then(pillPadding)
                .graphicsLayer { rotationZ = uiRot },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xA608090B))
                    .border(0.5.dp, OpticsColors.HairlineSubtle, RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                ) {
                    listOf(
                        DirectorStage.DISTANCE,
                        DirectorStage.LEVEL,
                        DirectorStage.AIM_AND_HOLD,
                        DirectorStage.AUTO_ZOOMING,
                        DirectorStage.LOCKED_READY,
                    ).forEach { st ->
                        val active = state.stage == st
                        val passed = state.stage.stepNumber > st.stepNumber
                        Box(
                            modifier = Modifier
                                .size(if (active) 5.dp else 4.dp)
                                .background(
                                    color = when {
                                        active -> accent
                                        passed -> OpticsColors.OpticsMint
                                        else -> Color(0x40FFFFFF)
                                    },
                                    shape = CircleShape,
                                ),
                        )
                    }
                }
                Text(
                    text = state.instruction.take(18),
                    color = OpticsColors.PorcelainWhite.copy(alpha = 0.94f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }

            val secondaryCue = state.activeVlmStep ?: state.pitchCue
            if (!secondaryCue.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0x9908090B))
                        .border(0.5.dp, OpticsColors.TitaniumGold.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = secondaryCue,
                        color = OpticsColors.TitaniumGold,
                        fontSize = 9.sp,
                        maxLines = 1,
                    )
                }
            }
        }

        // 3. Subtle edge action button (rotates gracefully with phone)
        val actionModifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 10.dp, bottom = 10.dp)
            .graphicsLayer { rotationZ = uiRot }
        if (state.stage == DirectorStage.DISTANCE) {
            ViewfinderEdgeButton("跳过此步", OpticsColors.PorcelainWhite, actionModifier, onSkipDistance)
        } else if (state.activeVlmTitle != null) {
            ViewfinderEdgeButton("退出剧本", OpticsColors.TitaniumGold, actionModifier, onClearVlmDirective)
        } else if (state.stage == DirectorStage.LOCKED_READY) {
            ViewfinderEdgeButton("重新引导", OpticsColors.OpticsMint, actionModifier, onResetDirector)
        }
    }
}

@Composable
private fun ViewfinderEdgeButton(
    text: String,
    textColor: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xB308090B))
            .border(0.5.dp, OpticsColors.HairlineBorder, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(text = text, color = textColor, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    }
}

private fun DrawScope.drawCornerBrackets(
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    color: Color,
    stroke: Float,
) {
    val len = minOf((x1 - x0) * 0.22f, (y1 - y0) * 0.22f, 36f).coerceAtLeast(12f)
    drawLine(color, Offset(x0, y0), Offset(x0 + len, y0), stroke)
    drawLine(color, Offset(x0, y0), Offset(x0, y0 + len), stroke)
    drawLine(color, Offset(x1, y0), Offset(x1 - len, y0), stroke)
    drawLine(color, Offset(x1, y0), Offset(x1, y0 + len), stroke)
    drawLine(color, Offset(x0, y1), Offset(x0 + len, y1), stroke)
    drawLine(color, Offset(x0, y1), Offset(x0, y1 - len), stroke)
    drawLine(color, Offset(x1, y1), Offset(x1 - len, y1), stroke)
    drawLine(color, Offset(x1, y1), Offset(x1, y1 - len), stroke)
}

private fun DrawScope.drawCenterSpiritLevel(
    rollDeg: Float,
    isLevel: Boolean,
    baseAngleDeg: Float,
) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val color = if (isLevel) OpticsColors.OpticsMint else OpticsColors.TitaniumGold

    val baseRad = Math.toRadians(baseAngleDeg.toDouble())
    val rx = cos(baseRad).toFloat()
    val ry = sin(baseRad).toFloat()
    val refIn = 68.dp.toPx()
    val refOut = 88.dp.toPx()
    drawLine(OpticsColors.PorcelainWhite.copy(alpha = 0.55f), Offset(cx - rx * refOut, cy - ry * refOut), Offset(cx - rx * refIn, cy - ry * refIn), 1.6f)
    drawLine(OpticsColors.PorcelainWhite.copy(alpha = 0.55f), Offset(cx + rx * refIn, cy + ry * refIn), Offset(cx + rx * refOut, cy + ry * refOut), 1.6f)

    val rad = Math.toRadians((baseAngleDeg + rollDeg).toDouble())
    val dx = cos(rad).toFloat()
    val dy = sin(rad).toFloat()
    val inner = 14.dp.toPx()
    val outer = 60.dp.toPx()
    drawLine(color, Offset(cx - dx * outer, cy - dy * outer), Offset(cx - dx * inner, cy - dy * inner), 2.8f)
    drawLine(color, Offset(cx + dx * inner, cy + dy * inner), Offset(cx + dx * outer, cy + dy * outer), 2.8f)
    drawCircle(color = color.copy(alpha = 0.72f), radius = 6.dp.toPx(), center = Offset(cx, cy), style = Stroke(1.6f))
}
