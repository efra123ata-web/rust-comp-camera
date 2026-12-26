package com.rustcomp.camera.hud

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rustcomp.camera.camera.formatEv
import com.rustcomp.camera.ui.theme.OpticsColors
import com.rustcomp.camera.ui.theme.tabularMonoStyle
import com.rustcomp.camera.vlm.CHINA_VLM_PRESETS
import com.rustcomp.camera.vlm.GEMINI_MODEL_PRESETS
import com.rustcomp.camera.vlm.VlmAnalysisResult
import com.rustcomp.camera.vlm.VlmConfig
import com.rustcomp.camera.vlm.VlmPersona
import com.rustcomp.camera.vlm.VlmProvider
import com.rustcomp.camera.vlm.VlmScriptCard
import com.rustcomp.camera.vlm.VlmThinkingLevel

@Composable
fun VlmLoadingCapsule(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(OpticsColors.CardSurface)
            .border(0.5.dp, OpticsColors.TitaniumGold.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(13.dp),
            strokeWidth = 1.6.dp,
            color = OpticsColors.TitaniumGold,
        )
        Text(
            text = "正在解析现场光影与构图…",
            color = OpticsColors.PorcelainWhite,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun VlmScriptPanel(
    result: VlmAnalysisResult,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onAdopt: (VlmScriptCard) -> Unit,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeIdx = selectedIndex.coerceIn(0, (result.scripts.size - 1).coerceAtLeast(0))
    val activeScript = result.scripts.getOrNull(safeIdx) ?: return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(OpticsColors.DeckSurface)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.weight(1f),
            ) {
                val badge = if (result.isOfflineDemo) "LOCAL AI" else "CLOUD VLM"
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(OpticsColors.CardSurface)
                        .border(0.5.dp, OpticsColors.TitaniumGold.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = badge,
                        style = tabularMonoStyle(
                            fontSize = 7.5.sp,
                            color = OpticsColors.TitaniumGold,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                        ),
                    )
                }
                Text(
                    text = result.sceneReading,
                    color = OpticsColors.PorcelainWhite,
                    fontSize = 11.sp,
                    maxLines = 2,
                )
            }
            Text(
                text = "收起",
                color = OpticsColors.GraphiteText,
                fontSize = 10.5.sp,
                modifier = Modifier
                    .clickable(onClick = onDismiss)
                    .padding(start = 10.dp, top = 2.dp, bottom = 2.dp),
            )
        }

        // Script switcher tabs
        if (result.scripts.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                result.scripts.forEachIndexed { idx, card ->
                    val selected = idx == safeIdx
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (selected) OpticsColors.ElevatedSurface else OpticsColors.CardSurface)
                            .border(
                                width = if (selected) 1.dp else 0.5.dp,
                                color = if (selected) OpticsColors.TitaniumGold else OpticsColors.HairlineSubtle,
                                shape = RoundedCornerShape(6.dp),
                            )
                            .clickable { onSelectIndex(idx) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = "0${idx + 1} · ${card.title}",
                            color = if (selected) OpticsColors.TitaniumGold else OpticsColors.GraphiteText,
                            fontSize = 10.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                }
            }
        }

        Text(
            text = activeScript.creativeIdea,
            color = OpticsColors.GraphiteText,
            fontSize = 10.5.sp,
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            activeScript.steps.forEachIndexed { i, step ->
                Text(
                    text = "${i + 1}. $step",
                    color = OpticsColors.PorcelainWhite.copy(alpha = 0.92f),
                    fontSize = 10.5.sp,
                )
            }
        }

        // Parameter pills + actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                OpticsMetaBadge("${"%.1f".format(activeScript.recommendedZoom)}x")
                OpticsMetaBadge(formatEv(activeScript.recommendedEv))
                OpticsMetaBadge(activeScript.recommendedLutName, highlight = true)
            }
        }

        HorizontalDivider(color = OpticsColors.HairlineSubtle, thickness = 0.5.dp)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    text = "重测",
                    color = OpticsColors.PorcelainWhite.copy(alpha = 0.85f),
                    fontSize = 11.sp,
                    modifier = Modifier.clickable(onClick = onRetry).padding(vertical = 4.dp),
                )
                Text(
                    text = "配置模型",
                    color = OpticsColors.GraphiteText,
                    fontSize = 11.sp,
                    modifier = Modifier.clickable(onClick = onOpenSettings).padding(vertical = 4.dp),
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(OpticsColors.TitaniumGold)
                    .clickable { onAdopt(activeScript) }
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            ) {
                Text(
                    text = "采纳执行",
                    color = Color.Black,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp,
                )
            }
        }
    }
}

@Composable
private fun OpticsMetaBadge(text: String, highlight: Boolean = false) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(OpticsColors.CardSurface)
            .border(0.5.dp, OpticsColors.HairlineSubtle, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = tabularMonoStyle(
                fontSize = 9.5.sp,
                color = if (highlight) OpticsColors.TitaniumGold else OpticsColors.PorcelainWhite.copy(alpha = 0.82f),
            ),
        )
    }
}

/**
 * Machined obsidian VLM configuration dialog supporting Gemini Helium / Gemini 4
 * (Hydrogen / Neon / Carbon) AND one-tap domestic China direct OpenAI-compatible presets
 * (GLM-4V-Flash, Qwen-VL-Plus, SiliconFlow Qwen2.5-VL-72B).
 */
@Composable
fun VlmConfigDialog(
    initialConfig: VlmConfig,
    onSave: (VlmConfig) -> Unit,
    onRunOfflineDemo: () -> Unit,
    onDismiss: () -> Unit,
) {
    var provider by remember { mutableStateOf(initialConfig.provider) }
    var baseUrl by remember { mutableStateOf(initialConfig.baseUrl) }
    var model by remember { mutableStateOf(initialConfig.model) }
    var apiKey by remember { mutableStateOf(initialConfig.apiKey) }
    var persona by remember { mutableStateOf(initialConfig.persona) }
    var thinkingLevel by remember { mutableStateOf(initialConfig.thinkingLevel) }
    var minimalNotice by remember { mutableStateOf(false) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = OpticsColors.PorcelainWhite,
        unfocusedTextColor = OpticsColors.PorcelainWhite.copy(alpha = 0.9f),
        focusedBorderColor = OpticsColors.TitaniumGold,
        unfocusedBorderColor = OpticsColors.HairlineBorder,
        focusedLabelColor = OpticsColors.TitaniumGold,
        unfocusedLabelColor = OpticsColors.GraphiteText,
        cursorColor = OpticsColors.TitaniumGold,
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(OpticsColors.DeckSurface)
                .border(0.6.dp, OpticsColors.HairlineBorder, RoundedCornerShape(12.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "CLOUD VLM ENGINE",
                        style = tabularMonoStyle(
                            fontSize = 8.5.sp,
                            color = OpticsColors.TitaniumGold,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                        ),
                    )
                    Text(
                        text = "视觉大模型配置",
                        color = OpticsColors.PorcelainWhite,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = "关闭",
                    color = OpticsColors.GraphiteText,
                    fontSize = 11.sp,
                    modifier = Modifier.clickable(onClick = onDismiss).padding(4.dp),
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Provider switch
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(OpticsColors.CardSurface)
                        .border(0.5.dp, OpticsColors.HairlineSubtle, RoundedCornerShape(8.dp))
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    VlmProvider.entries.forEach { p ->
                        val selected = provider == p
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (selected) OpticsColors.TitaniumGold else Color.Transparent)
                                .clickable {
                                    provider = p
                                    baseUrl = p.defaultBaseUrl
                                    model = p.defaultModel
                                    minimalNotice = false
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = p.labelZh,
                                color = if (selected) Color.Black else OpticsColors.PorcelainWhite.copy(alpha = 0.8f),
                                fontSize = 10.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }

                if (provider == VlmProvider.GEMINI) {
                    Text(
                        text = "GEMINI 预设",
                        style = tabularMonoStyle(fontSize = 8.5.sp, color = OpticsColors.GraphiteText, letterSpacing = 1.sp),
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(items = GEMINI_MODEL_PRESETS, key = { it.modelId }) { preset ->
                            val selected = model.trim().equals(preset.modelId, ignoreCase = true)
                            DialogChip(
                                text = "${preset.shortLabel} · ${preset.descLabel}",
                                selected = selected,
                                onClick = {
                                    model = preset.modelId
                                    if (!preset.modelId.startsWith("gemini-helium", ignoreCase = true) &&
                                        thinkingLevel == VlmThinkingLevel.MINIMAL
                                    ) {
                                        thinkingLevel = VlmThinkingLevel.LOW
                                        minimalNotice = true
                                    } else {
                                        minimalNotice = false
                                    }
                                },
                            )
                        }
                    }
                } else {
                    Text(
                        text = "国内直连预设（一键填入 Base URL 与模型）",
                        style = tabularMonoStyle(fontSize = 8.5.sp, color = OpticsColors.GraphiteText, letterSpacing = 0.6.sp),
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(items = CHINA_VLM_PRESETS, key = { it.modelId }) { preset ->
                            val selected = model.trim().equals(preset.modelId, ignoreCase = true)
                            DialogChip(
                                text = preset.shortLabel,
                                selected = selected,
                                onClick = {
                                    baseUrl = preset.baseUrl
                                    model = preset.modelId
                                },
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL", fontSize = 11.sp) },
                    singleLine = true,
                    colors = fieldColors,
                    textStyle = tabularMonoStyle(fontSize = 11.sp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("Model ID", fontSize = 11.sp) },
                    singleLine = true,
                    colors = fieldColors,
                    textStyle = tabularMonoStyle(fontSize = 11.sp),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (provider == VlmProvider.GEMINI) {
                    val isHelium = model.trim().startsWith("gemini-helium", ignoreCase = true)
                    Text(
                        text = "思考深度 · THINKING LEVEL",
                        style = tabularMonoStyle(fontSize = 8.5.sp, color = OpticsColors.GraphiteText, letterSpacing = 1.sp),
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(items = VlmThinkingLevel.entries, key = { it.apiValue }) { lvl ->
                            val selected = thinkingLevel == lvl
                            val restricted = lvl == VlmThinkingLevel.MINIMAL && !isHelium
                            DialogChip(
                                text = lvl.labelZh,
                                selected = selected,
                                dimmed = restricted,
                                activeColor = OpticsColors.OpticsMint,
                                onClick = {
                                    if (restricted) {
                                        minimalNotice = true
                                        thinkingLevel = VlmThinkingLevel.LOW
                                    } else {
                                        minimalNotice = false
                                        thinkingLevel = lvl
                                    }
                                },
                            )
                        }
                    }
                    if (minimalNotice) {
                        Text(
                            text = "仅 gemini-helium 支持极速 (MINIMAL)，已自动调整为轻量 (LOW)",
                            color = OpticsColors.TitaniumGold,
                            fontSize = 9.5.sp,
                        )
                    }
                }

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key（仅存本机）", fontSize = 11.sp) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    colors = fieldColors,
                    textStyle = tabularMonoStyle(fontSize = 11.sp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = "导演流派偏好",
                    style = tabularMonoStyle(fontSize = 8.5.sp, color = OpticsColors.GraphiteText, letterSpacing = 1.sp),
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(items = VlmPersona.entries, key = { it.id }) { p ->
                        DialogChip(
                            text = p.labelZh,
                            selected = persona == p,
                            activeColor = OpticsColors.PorcelainWhite,
                            onClick = { persona = p },
                        )
                    }
                }
            }

            HorizontalDivider(color = OpticsColors.HairlineSubtle, thickness = 0.5.dp)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(OpticsColors.CardSurface)
                        .border(0.5.dp, OpticsColors.HairlineBorder, RoundedCornerShape(8.dp))
                        .clickable(onClick = onRunOfflineDemo)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "离线端侧演示",
                        color = OpticsColors.PorcelainWhite,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(OpticsColors.TitaniumGold)
                        .clickable {
                            onSave(
                                VlmConfig(
                                    provider = provider,
                                    baseUrl = baseUrl.trim(),
                                    model = model.trim(),
                                    apiKey = apiKey.trim(),
                                    persona = persona,
                                    thinkingLevel = thinkingLevel,
                                    showInspireInTopBar = initialConfig.showInspireInTopBar,
                                ),
                            )
                        }
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "保存配置",
                        color = Color.Black,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun DialogChip(
    text: String,
    selected: Boolean,
    dimmed: Boolean = false,
    activeColor: Color = OpticsColors.TitaniumGold,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) activeColor else OpticsColors.CardSurface)
            .border(
                width = 0.5.dp,
                color = if (selected) activeColor else OpticsColors.HairlineSubtle,
                shape = RoundedCornerShape(6.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            color = when {
                selected -> Color.Black
                dimmed -> OpticsColors.DimText
                else -> OpticsColors.PorcelainWhite.copy(alpha = 0.85f)
            },
            fontSize = 10.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
    }
}
