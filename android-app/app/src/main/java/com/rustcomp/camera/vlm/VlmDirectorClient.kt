package com.rustcomp.camera.vlm

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.rustcomp.camera.bridge.CompositionUiState
import com.rustcomp.camera.bridge.DirectorPlanUi
import com.rustcomp.camera.bridge.HistogramUiState
import com.rustcomp.camera.lut.CubeLutManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lightweight zero-extra-dependency HTTPS client calling Gemini or OpenAI-compatible
 * multimodal endpoints on demand, plus an offline demo script generator driven by live
 * Rust luminance/histogram telemetry.
 */
object VlmDirectorClient {
    private const val TAG = "VlmDirectorClient"
    private const val MAX_IMAGE_EDGE_PX = 640
    private const val JPEG_QUALITY = 72
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 25_000

    suspend fun analyzeFrame(
        bitmap: Bitmap,
        config: VlmConfig,
        currentZoom: Float,
        minZoom: Float,
        maxZoom: Float,
        rollDeg: Float,
        currentLutName: String?,
    ): Result<VlmAnalysisResult> = withContext(Dispatchers.IO) {
        val t0 = SystemClock.elapsedRealtime()
        runCatching {
            val base64Jpeg = encodeResizedJpegBase64(bitmap)
            val prompt = buildPrompt(
                persona = config.persona,
                currentZoom = currentZoom,
                minZoom = minZoom,
                maxZoom = maxZoom,
                rollDeg = rollDeg,
                currentLutName = currentLutName,
            )

            val rawText = when (config.provider) {
                VlmProvider.GEMINI -> callGemini(config, prompt, base64Jpeg)
                VlmProvider.OPENAI_COMPAT -> callOpenAiCompatible(config, prompt, base64Jpeg)
            }
            val parsed = parseAnalysisJson(rawText, minZoom, maxZoom)
            val elapsed = SystemClock.elapsedRealtime() - t0
            val activeModel = config.model.trim().ifEmpty { config.provider.defaultModel }
            Log.i(
                TAG,
                "VLM[${config.provider.id}/$activeModel] returned ${parsed.scripts.size} scripts in ${elapsed}ms",
            )
            parsed.copy(
                elapsedMs = elapsed,
                isOfflineDemo = false,
                modelLabel = activeModel,
            )
        }.onFailure { err ->
            Log.e(TAG, "VLM analysis failed", err)
        }
    }

    /**
     * Synthesizes 2 scene-aware demo shooting scripts from live Rust telemetry when the
     * user has not configured an API key yet, so the full adoption + auto-zoom + EV + LUT
     * closed loop can be tried immediately offline.
     */
    fun generateOfflineDemoAnalysis(
        plan: DirectorPlanUi?,
        hist: HistogramUiState?,
        comp: CompositionUiState?,
        currentZoom: Float,
        minZoom: Float,
        maxZoom: Float,
        modelName: String = VlmProvider.GEMINI.defaultModel,
    ): VlmAnalysisResult {
        val highlightClip = hist?.highlightClip ?: 0f
        val shadowClip = hist?.shadowClip ?: 0f
        val negSpace = comp?.negativeSpaceRatio ?: plan?.negativeSpaceInCrop ?: 0.5f

        val reading = when {
            highlightClip > 0.06f -> "高光溢出偏高（${(highlightClip * 100).toInt()}%），适合压暗曝光保留高光并塑造戏剧剪影。"
            shadowClip > 0.14f -> "暗部占比浓郁（${(shadowClip * 100).toInt()}%），非常适合明暗切割与电影冷调氛围。"
            negSpace > 0.52f -> "画面留白充沛（${(negSpace * 100).toInt()}%），适合极简构成或长焦局部提纯。"
            else -> "现场光影层次均衡，可尝试通过压低曝光与长焦压缩制造高级电影感。"
        }

        val aimX1 = (plan?.targetAimX ?: 0.42f).coerceIn(0.22f, 0.78f)
        val aimY1 = (plan?.targetAimY ?: 0.46f).coerceIn(0.24f, 0.74f)
        val teleTarget = maxOf(currentZoom * 1.9f, 2.0f).coerceIn(minZoom, maxZoom)
        val wideTarget = maxOf(currentZoom * 1.05f, 1.0f).coerceIn(minZoom, maxZoom)

        val script1 = if (highlightClip > 0.05f || shadowClip > 0.10f) {
            VlmScriptCard(
                title = "光影压暗剪影",
                creativeIdea = "主动降低曝光守住亮部层次，用 XPan 银盐黑白把平淡环境提纯成几何光影。",
                steps = listOf(
                    "将机身稳住，向高光/亮面方向微移把主体卡在明暗交界。",
                    "保持 0.6s 稳握让 AI 锁定并压暗 0.7EV。",
                ),
                styleId = 4, // FAN_HO_CHIAROSCURO
                targetAimX = aimX1,
                targetAimY = aimY1,
                recommendedZoom = maxOf(1.5f, currentZoom * 1.25f).coerceIn(minZoom, maxZoom),
                recommendedEv = -0.7f,
                recommendedLutName = "哈苏·XPan黑白",
            )
        } else {
            VlmScriptCard(
                title = "极简留白叙事",
                creativeIdea = "拉大负空间比例并微提 0.3EV，配复古柔光营造干净通透的杂志感。",
                steps = listOf(
                    "轻移取景框让大片干净背景位于画面一侧。",
                    "稳握对准目标环，自动匹配温和焦段。",
                ),
                styleId = 1, // NEGATIVE_SPACE
                targetAimX = (1f - aimX1).coerceIn(0.26f, 0.74f),
                targetAimY = 0.48f,
                recommendedZoom = wideTarget,
                recommendedEv = 0.3f,
                recommendedLutName = "尼康·复古柔光",
            )
        }

        val script2 = VlmScriptCard(
            title = "长焦前景压缩",
            creativeIdea = "借中长焦切掉边缘杂物并压缩前后景纵深，搭配青橙电影色立竿见影。",
            steps = listOf(
                "略微靠近一侧桌角或门框形成柔和虚化前景。",
                "对准中心圆环持稳，自动切换至 ${"%.1f".format(teleTarget)}x。",
            ),
            styleId = 5, // SAUL_LEITER_OCCLUSION
            targetAimX = (0.5f + (0.5f - aimX1) * 0.6f).coerceIn(0.28f, 0.72f),
            targetAimY = 0.50f,
            recommendedZoom = teleTarget,
            recommendedEv = -0.3f,
            recommendedLutName = "尼康·青橙",
        )

        Log.i(TAG, "Generated offline demo scripts targeting model='$modelName'")
        return VlmAnalysisResult(
            sceneReading = reading,
            scripts = listOf(script1, script2),
            isOfflineDemo = true,
            elapsedMs = 12L,
            modelLabel = modelName,
        )
    }

    private fun buildPrompt(
        persona: VlmPersona,
        currentZoom: Float,
        minZoom: Float,
        maxZoom: Float,
        rollDeg: Float,
        currentLutName: String?,
    ): String {
        val lutList = CubeLutManager.BUILTIN_PRESETS.joinToString("、") { it.name }
        return """
你是一名资深摄影与构图导演。请观察这张相机实时取景画面，并按流派「${persona.labelZh}」（${persona.promptHint}）输出 2 套差异化、可立即执行的拍摄剧本。

当前相机参数：
- 当前焦段: ${"%.2f".format(currentZoom)}x（可用范围 ${"%.2f".format(minZoom)}x .. ${"%.2f".format(maxZoom)}x）
- 当前机身倾角: ${"%+.1f".format(rollDeg)}°
- 当前 LUT: ${currentLutName ?: "原色"}

可选内置 LUT 名称（recommended_lut_name 必须尽量从中原样挑选一个）：
$lutList

可选构图风格 style_id：
0=长焦压缩, 1=极致留白, 2=三分叙事, 3=中心对称, 4=何藩·光影, 5=索尔·遮挡

请严格只返回如下 JSON（不要附加 Markdown 或解释文字）：
{
  "scene_reading": "一句话现场光影/构图亮点分析（<=28字）",
  "scripts": [
    {
      "title": "4-8字方案标题",
      "creative_idea": "一句话创意理由（<=36字）",
      "steps": ["具体机位/脚步动作1", "具体动作2"],
      "style_id": 4,
      "target_aim_x": 0.42,
      "target_aim_y": 0.48,
      "recommended_zoom": 2.0,
      "recommended_ev": -0.7,
      "recommended_lut_name": "哈苏·XPan黑白"
    },
    { ... }
  ]
}
        """.trimIndent()
    }

    private fun encodeResizedJpegBase64(bitmap: Bitmap): String {
        val srcW = bitmap.width.coerceAtLeast(1)
        val srcH = bitmap.height.coerceAtLeast(1)
        val maxEdge = maxOf(srcW, srcH)
        val scaled = if (maxEdge > MAX_IMAGE_EDGE_PX) {
            val ratio = MAX_IMAGE_EDGE_PX.toFloat() / maxEdge.toFloat()
            val nw = (srcW * ratio).toInt().coerceAtLeast(1)
            val nh = (srcH * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        } else {
            bitmap
        }
        return try {
            val out = ByteArrayOutputStream(48 * 1024)
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun callGemini(config: VlmConfig, prompt: String, base64Jpeg: String): String {
        val base = config.baseUrl.trim().trimEnd('/').ifEmpty { VlmProvider.GEMINI.defaultBaseUrl }
        val model = config.model.trim().ifEmpty { VlmProvider.GEMINI.defaultModel }
        val encodedKey = URLEncoder.encode(config.apiKey.trim(), "UTF-8")
        val endpoint = "$base/v1beta/models/$model:generateContent?key=$encodedKey"
        val modern = isGemini4OrHelium(model)

        val genConfig = JSONObject().apply {
            put("responseMimeType", "application/json")
            if (modern) {
                val level = effectiveThinkingLevel(model, config.thinkingLevel)
                put("thinkingConfig", JSONObject().put("thinkingLevel", level))
                Log.i(TAG, "Gemini 4/Helium request: model=$model, thinkingLevel=$level (no temperature)")
            } else {
                put("temperature", 0.5)
            }
        }

        val body = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray()
                            .put(JSONObject().put("text", prompt))
                            .put(
                                JSONObject().put(
                                    "inline_data",
                                    JSONObject()
                                        .put("mime_type", "image/jpeg")
                                        .put("data", base64Jpeg),
                                ),
                            ),
                    ),
                ),
            )
            put("generationConfig", genConfig)
        }

        val respText = httpPostJson(endpoint, body.toString(), headers = emptyMap())
        val root = JSONObject(respText)
        val candidates = root.optJSONArray("candidates")
            ?: error("Gemini 未返回 candidates")
        val first = candidates.optJSONObject(0) ?: error("Gemini candidates 为空")
        val parts = first.optJSONObject("content")?.optJSONArray("parts")
            ?: error("Gemini 响应缺少 parts")
        val text = buildString {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                // Skip internal reasoning parts emitted by Gemini 4 / Helium thinking models.
                if (part.optBoolean("thought", false)) continue
                append(part.optString("text", ""))
            }
        }
        if (text.isBlank()) error("Gemini 返回空文本")
        return text
    }

    private fun callOpenAiCompatible(config: VlmConfig, prompt: String, base64Jpeg: String): String {
        val rawBase = config.baseUrl.trim().trimEnd('/')
            .ifEmpty { VlmProvider.OPENAI_COMPAT.defaultBaseUrl }
        val endpoint = if (rawBase.endsWith("/chat/completions")) {
            rawBase
        } else {
            "$rawBase/chat/completions"
        }

        val contentArray = JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(
                JSONObject()
                    .put("type", "image_url")
                    .put(
                        "image_url",
                        JSONObject().put("url", "data:image/jpeg;base64,$base64Jpeg"),
                    ),
            )

        val body = JSONObject().apply {
            put("model", config.model.trim().ifEmpty { VlmProvider.OPENAI_COMPAT.defaultModel })
            put("temperature", 0.5)
            put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", contentArray),
                ),
            )
        }

        val respText = httpPostJson(
            endpoint = endpoint,
            payload = body.toString(),
            headers = mapOf("Authorization" to "Bearer ${config.apiKey.trim()}"),
        )
        val root = JSONObject(respText)
        val choices = root.optJSONArray("choices") ?: error("接口未返回 choices")
        val msg = choices.optJSONObject(0)?.optJSONObject("message") ?: error("接口 choices 为空")
        val content = msg.opt("content")
        val text = when (content) {
            is String -> content
            is JSONArray -> buildString {
                for (i in 0 until content.length()) {
                    val obj = content.optJSONObject(i)
                    if (obj != null && obj.has("text")) append(obj.optString("text"))
                }
            }
            else -> ""
        }
        if (text.isBlank()) error("接口返回空文本")
        return text
    }

    private fun httpPostJson(
        endpoint: String,
        payload: String,
        headers: Map<String, String>,
    ): String {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            conn.outputStream.use { os ->
                os.write(payload.toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                error("HTTP $code: ${body.take(180)}")
            }
            body
        } finally {
            conn.disconnect()
        }
    }

    private fun parseAnalysisJson(
        rawText: String,
        minZoom: Float,
        maxZoom: Float,
    ): VlmAnalysisResult {
        val cleaned = rawText
            .trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val jsonSlice = run {
            val s = cleaned.indexOf('{')
            val e = cleaned.lastIndexOf('}')
            if (s >= 0 && e > s) cleaned.substring(s, e + 1) else cleaned
        }

        val root = JSONObject(jsonSlice)
        val sceneReading = root.optString("scene_reading", "光影层次已识别，请参考以下构图剧本。")
            .trim()
            .ifEmpty { "光影层次已识别，请参考以下构图剧本。" }

        val scriptsJson = root.optJSONArray("scripts") ?: JSONArray()
        val cards = mutableListOf<VlmScriptCard>()
        val safeMin = minZoom.coerceAtLeast(0.5f)
        val safeMax = maxZoom.coerceAtLeast(safeMin)

        for (i in 0 until minOf(scriptsJson.length(), 2)) {
            val item = scriptsJson.optJSONObject(i) ?: continue
            val stepsArr = item.optJSONArray("steps")
            val steps = buildList {
                if (stepsArr != null) {
                    for (j in 0 until minOf(stepsArr.length(), 3)) {
                        val s = stepsArr.optString(j, "").trim()
                        if (s.isNotEmpty()) add(s)
                    }
                }
                if (isEmpty()) add("将中心准星对准目标圆环并保持稳握")
            }

            cards.add(
                VlmScriptCard(
                    title = item.optString("title", "创意方案 ${i + 1}").trim().take(12),
                    creativeIdea = item.optString("creative_idea", "优化机位与影调层次。").trim(),
                    steps = steps,
                    styleId = item.optInt("style_id", 2).coerceIn(0, 5),
                    targetAimX = item.optDouble("target_aim_x", 0.5).toFloat().coerceIn(0.12f, 0.88f),
                    targetAimY = item.optDouble("target_aim_y", 0.5).toFloat().coerceIn(0.12f, 0.88f),
                    recommendedZoom = item.optDouble("recommended_zoom", 1.0).toFloat()
                        .takeIf { it.isFinite() }?.coerceIn(safeMin, safeMax) ?: 1.0f,
                    recommendedEv = item.optDouble("recommended_ev", 0.0).toFloat()
                        .takeIf { it.isFinite() }?.coerceIn(-2.0f, 2.0f) ?: 0.0f,
                    recommendedLutName = item.optString("recommended_lut_name", "富士·CC正片").trim(),
                ),
            )
        }

        if (cards.isEmpty()) error("VLM 未生成有效拍摄剧本")
        return VlmAnalysisResult(
            sceneReading = sceneReading,
            scripts = cards,
        )
    }
}
