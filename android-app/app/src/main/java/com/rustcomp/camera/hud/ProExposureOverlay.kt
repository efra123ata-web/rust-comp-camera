package com.rustcomp.camera.hud

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rustcomp.camera.bridge.HistogramUiState
import com.rustcomp.camera.camera.ExposureCapabilities
import com.rustcomp.camera.camera.ExposureMode
import com.rustcomp.camera.camera.ExposureTelemetry
import com.rustcomp.camera.camera.formatEv
import com.rustcomp.camera.camera.formatShutterNs
import com.rustcomp.camera.ui.components.OpticsRulerSlider
import com.rustcomp.camera.ui.theme.OpticsColors
import com.rustcomp.camera.ui.theme.tabularMonoStyle
import kotlin.math.roundToInt

/**
 * Hairline obsidian floating 32-bin luminance histogram area curve with LeicaRed clipping
 * markers and tabular monospace readouts.
 */
@Composable
fun HistogramFloatingCard(
    histogram: HistogramUiState?,
    telemetry: ExposureTelemetry,
    exposureMode: ExposureMode,
    modifier: Modifier = Modifier,
) {
    val shadowWarn = (histogram?.shadowClip ?: 0f) > 0.04f
    val highlightWarn = (histogram?.highlightClip ?: 0f) > 0.04f

    Column(
        modifier = modifier
            .width(124.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xB808090B))
            .border(0.5.dp, OpticsColors.HairlineBorder, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(4.5.dp)
                        .background(if (shadowWarn) OpticsColors.LeicaRed else Color(0x3DFFFFFF), CircleShape),
                )
                Text(
                    text = if (exposureMode == ExposureMode.MANUAL) "MANUAL" else "HIST",
                    style = tabularMonoStyle(
                        fontSize = 7.5.sp,
                        color = if (exposureMode == ExposureMode.MANUAL) OpticsColors.TitaniumGold else OpticsColors.GraphiteText,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                    ),
                )
            }
            Box(
                modifier = Modifier
                    .size(4.5.dp)
                    .background(if (highlightWarn) OpticsColors.LeicaRed else Color(0x3DFFFFFF), CircleShape),
            )
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp),
        ) {
            val bins = histogram?.bins
            val w = size.width
            val h = size.height
            // Subtle quarter grid lines
            drawLine(OpticsColors.HairlineSubtle, Offset(w * 0.5f, 0f), Offset(w * 0.5f, h), 0.5.dp.toPx())
            drawLine(OpticsColors.HairlineSubtle, Offset(0f, h - 0.5f), Offset(w, h - 0.5f), 0.5.dp.toPx())
            if (bins == null || bins.isEmpty()) return@Canvas

            val n = bins.size
            val dx = if (n > 1) w / (n - 1) else w
            val fillPath = Path().apply {
                moveTo(0f, h)
                for (i in 0 until n) {
                    val y = h - (bins[i].coerceIn(0f, 1f) * (h - 2f))
                    lineTo(i * dx, y)
                }
                lineTo(w, h)
                close()
            }
            val linePath = Path().apply {
                for (i in 0 until n) {
                    val y = h - (bins[i].coerceIn(0f, 1f) * (h - 2f))
                    if (i == 0) moveTo(0f, y) else lineTo(i * dx, y)
                }
            }
            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    listOf(Color(0x55F4F5F7), Color(0x109EA6B2)),
                ),
            )
            drawPath(
                path = linePath,
                color = Color(0xCCF4F5F7),
                style = Stroke(width = 1.dp.toPx()),
            )
        }

        val isoText = if (telemetry.iso > 0) "${telemetry.iso}" else "--"
        val shutterText = formatShutterNs(telemetry.shutterNs)
        Text(
            text = "I$isoText  $shutterText",
            style = tabularMonoStyle(
                fontSize = 8.sp,
                color = OpticsColors.PorcelainWhite.copy(alpha = 0.85f),
            ),
            maxLines = 1,
        )
    }
}

/**
 * Precision obsidian Camera2 manual exposure panel with custom [OpticsRulerSlider]
 * for EV compensation and machined horizontal detent strips for ISO and shutter speed.
 */
@Composable
fun ProExposurePanel(
    mode: ExposureMode,
    caps: ExposureCapabilities,
    telemetry: ExposureTelemetry,
    evIndex: Int,
    manualIso: Int,
    manualShutterNs: Long,
    showHistogram: Boolean,
    onSelectMode: (ExposureMode) -> Unit,
    onToggleHistogram: () -> Unit,
    onResetExposure: () -> Unit,
    onEvIndexChange: (Int) -> Unit,
    onSelectManualIso: (Int) -> Unit,
    onSelectManualShutter: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(OpticsColors.DeckSurface)
            .padding(top = 10.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Mode switcher + histogram toggle + reset
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(OpticsColors.CardSurface)
                    .border(0.5.dp, OpticsColors.HairlineBorder, RoundedCornerShape(8.dp))
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                SegmentedTab(
                    text = "AUTO EV",
                    selected = mode == ExposureMode.AUTO_EV,
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onSelectMode(ExposureMode.AUTO_EV)
                    },
                )
                SegmentedTab(
                    text = "M 手动",
                    selected = mode == ExposureMode.MANUAL,
                    enabled = caps.supportsManualSensor || caps.isoMax > caps.isoMin,
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onSelectMode(ExposureMode.MANUAL)
                    },
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HairlineActionChip(
                    text = "直方图",
                    active = showHistogram,
                    activeColor = OpticsColors.OpticsMint,
                    onClick = onToggleHistogram,
                )
                HairlineActionChip(
                    text = "归零",
                    active = false,
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onResetExposure()
                    },
                )
            }
        }

        if (mode == ExposureMode.AUTO_EV) {
            val evMin = caps.evMinIdx.toFloat()
            val evMax = caps.evMaxIdx.toFloat().coerceAtLeast(evMin + 1f)
            val clampedIdx = evIndex.coerceIn(caps.evMinIdx, caps.evMaxIdx)
            val evVal = clampedIdx * caps.evStep
            val steps = (caps.evMaxIdx - caps.evMinIdx).coerceAtLeast(4)

            OpticsRulerSlider(
                label = "曝光补偿 · EV",
                value = clampedIdx.toFloat(),
                valueRange = evMin..evMax,
                stepCount = steps,
                readoutText = formatEv(evVal),
                accentColor = if (kotlin.math.abs(evVal) < 0.05f) OpticsColors.PorcelainWhite else OpticsColors.TitaniumGold,
                zeroMarkerValue = 0f,
                resetValue = 0f,
                onValueChange = { raw ->
                    val nextIdx = raw.roundToInt().coerceIn(caps.evMinIdx, caps.evMaxIdx)
                    if (nextIdx != evIndex) onEvIndexChange(nextIdx)
                },
            )
        } else {
            val isoStops = caps.standardIsoStops()
            val shutterStops = caps.standardShutterStopsNs()
            if (!caps.supportsManualSensor) {
                Text(
                    text = "此镜头未声明 MANUAL_SENSOR，尝试下发手动曝光",
                    color = OpticsColors.TitaniumGold.copy(alpha = 0.8f),
                    fontSize = 9.5.sp,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "ISO",
                        style = tabularMonoStyle(
                            fontSize = 9.5.sp,
                            color = OpticsColors.GraphiteText,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.sp,
                        ),
                        modifier = Modifier.width(48.dp).padding(start = 14.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(end = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        items(items = isoStops, key = { it }) { stop ->
                            DetentStopChip(
                                text = stop.toString(),
                                selected = manualIso == stop,
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    onSelectManualIso(stop)
                                },
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "S",
                        style = tabularMonoStyle(
                            fontSize = 9.5.sp,
                            color = OpticsColors.GraphiteText,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.sp,
                        ),
                        modifier = Modifier.width(48.dp).padding(start = 14.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(end = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        items(items = shutterStops, key = { it }) { stopNs ->
                            DetentStopChip(
                                text = formatShutterNs(stopNs),
                                selected = manualShutterNs == stopNs,
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    onSelectManualShutter(stopNs)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentedTab(
    text: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) OpticsColors.TitaniumGold else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            style = tabularMonoStyle(
                fontSize = 9.5.sp,
                color = when {
                    selected -> Color.Black
                    enabled -> OpticsColors.PorcelainWhite.copy(alpha = 0.85f)
                    else -> OpticsColors.DimText
                },
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            ),
        )
    }
}

@Composable
private fun HairlineActionChip(
    text: String,
    active: Boolean,
    activeColor: Color = OpticsColors.TitaniumGold,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) activeColor.copy(alpha = 0.16f) else OpticsColors.CardSurface)
            .border(
                width = 0.5.dp,
                color = if (active) activeColor else OpticsColors.HairlineBorder,
                shape = RoundedCornerShape(8.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            color = if (active) activeColor else OpticsColors.GraphiteText,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun DetentStopChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) OpticsColors.ElevatedSurface else OpticsColors.CardSurface)
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) OpticsColors.TitaniumGold else OpticsColors.HairlineSubtle,
                shape = RoundedCornerShape(6.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            style = tabularMonoStyle(
                fontSize = 10.sp,
                color = if (selected) OpticsColors.TitaniumGold else OpticsColors.PorcelainWhite.copy(alpha = 0.82f),
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            ),
        )
    }
}
