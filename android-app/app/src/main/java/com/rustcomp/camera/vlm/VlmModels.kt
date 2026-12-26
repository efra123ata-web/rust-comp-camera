package com.rustcomp.camera.vlm

enum class VlmProvider(
    val id: String,
    val labelZh: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
) {
    GEMINI(
        id = "gemini",
        labelZh = "Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com",
        defaultModel = "gemini-helium",
    ),
    OPENAI_COMPAT(
        id = "openai_compat",
        labelZh = "OpenAI 兼容",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
    );

    companion object {
        fun fromId(id: String?): VlmProvider =
            entries.firstOrNull { it.id == id } ?: GEMINI
    }
}

enum class VlmThinkingLevel(
    val apiValue: String,
    val labelZh: String,
) {
    MINIMAL("MINIMAL", "极速"),
    LOW("LOW", "轻量"),
    MEDIUM("MEDIUM", "均衡"),
    HIGH("HIGH", "深度");

    companion object {
        fun fromApiValue(value: String?): VlmThinkingLevel =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: LOW
    }
}

data class GeminiModelPreset(
    val modelId: String,
    val shortLabel: String,
    val descLabel: String,
)

val GEMINI_MODEL_PRESETS: List<GeminiModelPreset> = listOf(
    GeminiModelPreset("gemini-helium", "Helium", "最新极速"),
    GeminiModelPreset("gemini-4-hydrogen", "Hydrogen", "均衡"),
    GeminiModelPreset("gemini-4-neon", "Neon", "旗舰审美"),
    GeminiModelPreset("gemini-4-carbon", "Carbon", "深度剖析"),
)

data class OpenAiVlmPreset(
    val shortLabel: String,
    val providerLabel: String,
    val baseUrl: String,
    val modelId: String,
)

/** One-tap domestic China direct OpenAI-compatible VLM presets. */
val CHINA_VLM_PRESETS: List<OpenAiVlmPreset> = listOf(
    OpenAiVlmPreset(
        shortLabel = "智谱 GLM-4V-Flash",
        providerLabel = "智谱开放平台",
        baseUrl = "https://open.bigmodel.cn/api/paas/v4",
        modelId = "glm-4v-flash",
    ),
    OpenAiVlmPreset(
        shortLabel = "通义 Qwen-VL-Plus",
        providerLabel = "阿里云百炼",
        baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        modelId = "qwen-vl-plus",
    ),
    OpenAiVlmPreset(
        shortLabel = "硅基 Qwen2.5-VL-72B",
        providerLabel = "SiliconFlow",
        baseUrl = "https://api.siliconflow.cn/v1",
        modelId = "Qwen/Qwen2.5-VL-72B-Instruct",
    ),
)

fun isGemini4OrHelium(model: String): Boolean {
    val m = model.trim()
    return m.startsWith("gemini-4", ignoreCase = true) ||
        m.startsWith("gemini-helium", ignoreCase = true)
}

/**
 * Only `gemini-helium` supports `MINIMAL` thinking. For `gemini-4-*` (Hydrogen/Neon/Carbon),
 * clamp `MINIMAL` safely to `LOW` so REST calls never trigger HTTP 400.
 */
fun effectiveThinkingLevel(model: String, requested: VlmThinkingLevel): String {
    val m = model.trim()
    return if (requested == VlmThinkingLevel.MINIMAL && !m.startsWith("gemini-helium", ignoreCase = true)) {
        VlmThinkingLevel.LOW.apiValue
    } else {
        requested.apiValue
    }
}

enum class VlmPersona(
    val id: String,
    val labelZh: String,
    val promptHint: String,
) {
    CREATIVE("creative", "通用创意", "平衡可读性与惊喜感，挖掘最出片的反差机位与构图。"),
    STREET("street", "街头纪实", "注重光影切割、前景遮挡、故事感与抓拍张力。"),
    MINIMAL("minimal", "极简几何", "强调大面积负空间、线条秩序与纯净留白。"),
    CINEMATIC("cinematic", "光影电影", "强化明暗层次、长焦压缩感、电影色温氛围。"),
    PORTRAIT("portrait", "人像情绪", "关注主体呼吸空间、柔和肤色与视线引导。");

    companion object {
        fun fromId(id: String?): VlmPersona =
            entries.firstOrNull { it.id == id } ?: CREATIVE
    }
}

data class VlmConfig(
    val provider: VlmProvider = VlmProvider.GEMINI,
    val baseUrl: String = VlmProvider.GEMINI.defaultBaseUrl,
    val model: String = VlmProvider.GEMINI.defaultModel,
    val apiKey: String = "",
    val persona: VlmPersona = VlmPersona.CREATIVE,
    val thinkingLevel: VlmThinkingLevel = VlmThinkingLevel.LOW,
    val showInspireInTopBar: Boolean = true,
) {
    val isConfigured: Boolean
        get() = apiKey.isNotBlank() &&
            model.isNotBlank() &&
            (provider == VlmProvider.GEMINI || baseUrl.isNotBlank())
}

data class VlmScriptCard(
    val title: String,
    val creativeIdea: String,
    val steps: List<String>,
    val styleId: Int,
    val targetAimX: Float,
    val targetAimY: Float,
    val recommendedZoom: Float,
    val recommendedEv: Float,
    val recommendedLutName: String,
)

data class VlmAnalysisResult(
    val sceneReading: String,
    val scripts: List<VlmScriptCard>,
    val isOfflineDemo: Boolean = false,
    val elapsedMs: Long = 0L,
    val modelLabel: String = "",
)

data class VlmDirective(
    val title: String,
    val steps: List<String>,
    val targetAimX: Float,
    val targetAimY: Float,
    val recommendedZoom: Float,
)
