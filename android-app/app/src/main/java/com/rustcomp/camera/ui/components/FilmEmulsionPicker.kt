package com.rustcomp.camera.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rustcomp.camera.lut.LutPresetItem
import com.rustcomp.camera.ui.theme.OpticsColors

/**
 * 35mm film-emulsion cassette LUT picker with tri-color tone gradient swatches
 * (shadow -> midtone -> highlight), uppercase tracked English brand micro-labels,
 * custom long-press delete support, dashed import card, and a mechanical ruler slider
 * for grading intensity.
 */
@Composable
fun FilmEmulsionPicker(
    presets: List<LutPresetItem>,
    selectedPreset: LutPresetItem?,
    intensity: Float,
    lutEnabled: Boolean,
    onSelectOriginal: () -> Unit,
    onSelectPreset: (LutPresetItem) -> Unit,
    onLongClickPreset: (LutPresetItem) -> Unit,
    onImportClick: () -> Unit,
    onIntensityChange: (Float) -> Unit,
    onIntensityChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(OpticsColors.DeckSurface)
            .padding(top = 12.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item(key = "raw_original") {
                EmulsionCard(
                    brandMicro = "RAW",
                    title = "原色直出",
                    gradientStops = listOf(Color(0xFF23262C), Color(0xFF7B8089), Color(0xFFE3E6EA)),
                    selected = selectedPreset == null,
                    isCustom = false,
                    onClick = onSelectOriginal,
                    onLongClick = {},
                )
            }

            items(items = presets, key = { it.id }) { preset ->
                EmulsionCard(
                    brandMicro = brandEnglishMicro(preset.brand),
                    title = shortPresetTitle(preset),
                    gradientStops = emulsionTriColor(preset),
                    selected = selectedPreset?.id == preset.id,
                    isCustom = preset.isCustom,
                    onClick = { onSelectPreset(preset) },
                    onLongClick = { onLongClickPreset(preset) },
                )
            }

            item(key = "import_cube") {
                Box(
                    modifier = Modifier
                        .width(76.dp)
                        .height(66.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(OpticsColors.CardSurface.copy(alpha = 0.65f))
                        .drawBehind {
                            drawRoundRect(
                                color = OpticsColors.HairlineStrong,
                                cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
                                style = Stroke(
                                    width = 1.dp.toPx(),
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                                ),
                            )
                        }
                        .clickable(onClick = onImportClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Import .cube LUT",
                            tint = OpticsColors.PorcelainWhite,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "导入 .CUBE",
                            color = OpticsColors.GraphiteText,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.6.sp,
                        )
                    }
                }
            }
        }

        if (lutEnabled) {
            OpticsRulerSlider(
                label = "胶片浓度 · ${shortPresetTitle(selectedPreset!!)}",
                value = intensity,
                valueRange = 0f..1f,
                stepCount = 20,
                readoutText = "${(intensity * 100f).toInt()}%",
                accentColor = OpticsColors.TitaniumGold,
                resetValue = 1.0f,
                onValueChange = onIntensityChange,
                onValueChangeFinished = onIntensityChangeFinished,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EmulsionCard(
    brandMicro: String,
    title: String,
    gradientStops: List<Color>,
    selected: Boolean,
    isCustom: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier = Modifier
            .width(76.dp)
            .height(66.dp)
            .clip(shape)
            .background(if (selected) OpticsColors.ElevatedSurface else OpticsColors.CardSurface)
            .border(
                width = if (selected) 1.2.dp else 0.5.dp,
                color = if (selected) OpticsColors.TitaniumGold else OpticsColors.HairlineBorder,
                shape = shape,
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Top 14dp 3-stop emulsion tone preview bar (shadow -> midtone -> highlight)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
                .background(Brush.horizontalGradient(gradientStops)),
        ) {
            if (isCustom) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 3.dp, end = 4.dp)
                        .size(5.dp)
                        .background(OpticsColors.LeicaRed, RoundedCornerShape(1.dp)),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp)
                .padding(bottom = 7.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = brandMicro,
                color = if (selected) OpticsColors.TitaniumGold else OpticsColors.DimText,
                fontSize = 7.2.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.9.sp,
                maxLines = 1,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    color = if (selected) OpticsColors.PorcelainWhite else Color(0xFFD0D4DC),
                    fontSize = 10.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

fun brandEnglishMicro(brandZh: String): String = when (brandZh) {
    "富士" -> "FUJIFILM"
    "柯达" -> "KODAK"
    "尼康" -> "NIKON"
    "松下" -> "LUMIX"
    "哈苏" -> "HASSELBLAD"
    "自定义" -> "CUSTOM"
    else -> "RAW"
}

fun shortPresetTitle(preset: LutPresetItem): String = when (preset.id) {
    "builtin:fuji_nc_neg" -> "NC 负片"
    "builtin:fuji_cc_chrome" -> "CC 正片"
    "builtin:fuji_reala_ace" -> "Reala Ace"
    "builtin:kodak_portra_400" -> "Portra 400"
    "builtin:kodak_gold_200" -> "Gold 200"
    "builtin:kodak_vision3_500t" -> "500T 映画"
    "builtin:nikon_cinebias_teal" -> "青橙电影"
    "builtin:nikon_vintage_mellow" -> "复古柔光"
    "builtin:lumix_cinelike_a2" -> "CineLike"
    "builtin:lumix_teal_flat" -> "TealFlat"
    "builtin:hasselblad_hncs" -> "HNCS"
    "builtin:hasselblad_xpan_bw" -> "XPan 黑白"
    else -> preset.name.substringAfter('·').take(8)
}

private fun emulsionTriColor(preset: LutPresetItem): List<Color> = when (preset.id) {
    "builtin:fuji_nc_neg" -> listOf(Color(0xFF1A3A40), Color(0xFF667370), Color(0xFFDFA96C))
    "builtin:fuji_cc_chrome" -> listOf(Color(0xFF2B3239), Color(0xFF7A8188), Color(0xFFC8C2B7))
    "builtin:fuji_reala_ace" -> listOf(Color(0xFF24454E), Color(0xFF6F988B), Color(0xFFDADAD2))
    "builtin:kodak_portra_400" -> listOf(Color(0xFF5A4336), Color(0xFFD0A58C), Color(0xFFF1E2D3))
    "builtin:kodak_gold_200" -> listOf(Color(0xFF4D3421), Color(0xFFCA8E42), Color(0xFFF5D488))
    "builtin:kodak_vision3_500t" -> listOf(Color(0xFF14314B), Color(0xFF466F8A), Color(0xFFE3B888))
    "builtin:nikon_cinebias_teal" -> listOf(Color(0xFF123846), Color(0xFF5A6770), Color(0xFFE18245))
    "builtin:nikon_vintage_mellow" -> listOf(Color(0xFF3A434C), Color(0xFF939EA7), Color(0xFFE0DED6))
    "builtin:lumix_cinelike_a2" -> listOf(Color(0xFF2D2A24), Color(0xFF8C7A60), Color(0xFFDBC39C))
    "builtin:lumix_teal_flat" -> listOf(Color(0xFF223C3F), Color(0xFF678082), Color(0xFFBAC4C1))
    "builtin:hasselblad_hncs" -> listOf(Color(0xFF1B3345), Color(0xFF6B8075), Color(0xFFE5D7C1))
    "builtin:hasselblad_xpan_bw" -> listOf(Color(0xFF0C0D0F), Color(0xFF767A80), Color(0xFFECEEF1))
    else -> {
        val accent = Color(preset.accentHex)
        listOf(Color(0xFF1B1E24), accent.copy(alpha = 0.78f), Color(0xFFEDE8DF))
    }
}
