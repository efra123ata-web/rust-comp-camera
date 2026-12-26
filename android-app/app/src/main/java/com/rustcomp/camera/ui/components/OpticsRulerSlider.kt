package com.rustcomp.camera.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rustcomp.camera.ui.theme.OpticsColors
import com.rustcomp.camera.ui.theme.tabularMonoStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Custom Canvas-rendered mechanical knurled ruler slider replacing default Material sliders.
 *
 * Supports smooth horizontal dragging with discrete step haptic ticks, tap-left/right fine
 * nudges, and double-tap reset to [resetValue].
 */
@Composable
fun OpticsRulerSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    stepCount: Int,
    readoutText: String,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = OpticsColors.TitaniumGold,
    zeroMarkerValue: Float? = null,
    resetValue: Float? = null,
    onValueChangeFinished: () -> Unit = {},
) {
    val view = LocalView.current
    val safeSteps = stepCount.coerceAtLeast(4)
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val normalized = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    val currentValueState by rememberUpdatedState(value)
    val onChangeState by rememberUpdatedState(onValueChange)
    val onFinishState by rememberUpdatedState(onValueChangeFinished)
    var dragNormalized by remember { mutableFloatStateOf(normalized) }
    var lastHapticStep by remember { mutableIntStateOf((normalized * safeSteps).roundToInt()) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label.uppercase(),
                color = OpticsColors.GraphiteText,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp,
            )
            Text(
                text = readoutText,
                style = tabularMonoStyle(
                    fontSize = 11.sp,
                    color = accentColor,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .padding(horizontal = 14.dp)
                .pointerInput(valueRange, safeSteps, resetValue) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (resetValue != null) {
                                val target = resetValue.coerceIn(valueRange.start, valueRange.endInclusive)
                                onChangeState(target)
                                onFinishState()
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        },
                        onTap = { pos ->
                            val delta = if (pos.x < size.width * 0.5f) -1 else 1
                            val curStep = (((currentValueState - valueRange.start) / span) * safeSteps).roundToInt()
                            val nextStep = (curStep + delta).coerceIn(0, safeSteps)
                            if (nextStep != curStep) {
                                val nextVal = valueRange.start + (nextStep.toFloat() / safeSteps) * span
                                onChangeState(nextVal)
                                onFinishState()
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        },
                    )
                }
                .pointerInput(valueRange, safeSteps) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragNormalized = ((currentValueState - valueRange.start) / span).coerceIn(0f, 1f)
                            lastHapticStep = (dragNormalized * safeSteps).roundToInt()
                        },
                        onDragEnd = { onFinishState() },
                        onDragCancel = { onFinishState() },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            // Dragging ruler ticks right moves toward lower values (like a real dial).
                            dragNormalized = (dragNormalized - dragAmount / (w * 0.85f)).coerceIn(0f, 1f)
                            val snappedStep = (dragNormalized * safeSteps).roundToInt().coerceIn(0, safeSteps)
                            if (snappedStep != lastHapticStep) {
                                lastHapticStep = snappedStep
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            val mapped = valueRange.start + dragNormalized * span
                            onChangeState(mapped.coerceIn(valueRange.start, valueRange.endInclusive))
                        },
                    )
                },
        ) {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val visibleSpanPx = w * 0.88f
            val bottomY = h - 4.dp.toPx()

            // Subtle baseline hairline
            drawLine(
                color = OpticsColors.HairlineSubtle,
                start = Offset(0f, bottomY),
                end = Offset(w, bottomY),
                strokeWidth = 1f,
            )

            // Draw tick marks sliding past the fixed center needle
            val majorEvery = when {
                safeSteps >= 30 -> 5
                safeSteps >= 16 -> 4
                else -> 2
            }
            val zeroNorm = zeroMarkerValue?.let { ((it - valueRange.start) / span).coerceIn(0f, 1f) }

            for (i in 0..safeSteps) {
                val t = i.toFloat() / safeSteps
                val x = cx + (t - normalized) * visibleSpanPx
                if (x < -4f || x > w + 4f) continue

                val edgeDist = abs(x - cx) / (w * 0.5f)
                val edgeAlpha = (1f - edgeDist * 0.82f).coerceIn(0.14f, 1f)
                val isZero = zeroNorm != null && abs(t - zeroNorm) < (0.5f / safeSteps)
                val isMajor = i % majorEvery == 0 || i == 0 || i == safeSteps

                val tickH = when {
                    isZero -> 18.dp.toPx()
                    isMajor -> 14.dp.toPx()
                    else -> 8.dp.toPx()
                }
                val tickColor = when {
                    isZero -> OpticsColors.LeicaRed.copy(alpha = edgeAlpha)
                    isMajor -> OpticsColors.PorcelainWhite.copy(alpha = 0.72f * edgeAlpha)
                    else -> OpticsColors.GraphiteText.copy(alpha = 0.58f * edgeAlpha)
                }
                drawLine(
                    color = tickColor,
                    start = Offset(x, bottomY - tickH),
                    end = Offset(x, bottomY),
                    strokeWidth = if (isZero || isMajor) 1.5f else 1f,
                    cap = StrokeCap.Round,
                )
            }

            // Fixed center indicator needle + top precision triangle
            val needleColor = if (zeroMarkerValue != null) OpticsColors.LeicaRed else accentColor
            drawLine(
                color = needleColor,
                start = Offset(cx, 6.dp.toPx()),
                end = Offset(cx, bottomY),
                strokeWidth = 2.2f,
                cap = StrokeCap.Round,
            )
            val tri = Path().apply {
                moveTo(cx, 8.dp.toPx())
                lineTo(cx - 4.dp.toPx(), 2.dp.toPx())
                lineTo(cx + 4.dp.toPx(), 2.dp.toPx())
                close()
            }
            drawPath(path = tri, color = needleColor)
        }
    }
}
