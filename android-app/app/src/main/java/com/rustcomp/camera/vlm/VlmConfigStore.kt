package com.rustcomp.camera.vlm

import android.content.Context
import android.util.Log

/**
 * Persists VLM provider settings locally in `SharedPreferences` (never hardcodes API keys)
 * and automatically migrates legacy default Gemini 2.x model IDs to `gemini-helium`.
 */
class VlmConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): VlmConfig {
        val provider = VlmProvider.fromId(prefs.getString(KEY_PROVIDER, VlmProvider.GEMINI.id))
        val savedBaseUrl = prefs.getString(KEY_BASE_URL, null)
        val rawModel = prefs.getString(KEY_MODEL, null)?.trim()
        val apiKey = prefs.getString(KEY_API_KEY, "") ?: ""
        val persona = VlmPersona.fromId(prefs.getString(KEY_PERSONA, VlmPersona.CREATIVE.id))
        val thinkingLevel = VlmThinkingLevel.fromApiValue(prefs.getString(KEY_THINKING_LEVEL, VlmThinkingLevel.LOW.apiValue))
        val showInspire = prefs.getBoolean(KEY_SHOW_INSPIRE_TOP, true)

        var model = rawModel?.takeIf { it.isNotEmpty() } ?: provider.defaultModel
        var migrated = false
        if (provider == VlmProvider.GEMINI && LEGACY_GEMINI_DEFAULTS.any { it.equals(model, ignoreCase = true) }) {
            Log.i(TAG, "Migrating legacy Gemini model '$model' -> '${VlmProvider.GEMINI.defaultModel}'")
            model = VlmProvider.GEMINI.defaultModel
            migrated = true
        }

        val config = VlmConfig(
            provider = provider,
            baseUrl = savedBaseUrl?.takeIf { it.isNotBlank() } ?: provider.defaultBaseUrl,
            model = model,
            apiKey = apiKey,
            persona = persona,
            thinkingLevel = thinkingLevel,
            showInspireInTopBar = showInspire,
        )
        if (migrated || rawModel.isNullOrEmpty()) {
            save(config)
        }
        Log.i(
            TAG,
            "VlmConfig ready: provider=${config.provider.id}, model=${config.model}, " +
                "thinking=${effectiveThinkingLevel(config.model, config.thinkingLevel)}, configured=${config.isConfigured}",
        )
        return config
    }

    fun save(config: VlmConfig) {
        val normalizedModel = config.model.trim().ifEmpty { config.provider.defaultModel }
        prefs.edit()
            .putString(KEY_PROVIDER, config.provider.id)
            .putString(KEY_BASE_URL, config.baseUrl.trim().ifEmpty { config.provider.defaultBaseUrl })
            .putString(KEY_MODEL, normalizedModel)
            .putString(KEY_API_KEY, config.apiKey.trim())
            .putString(KEY_PERSONA, config.persona.id)
            .putString(KEY_THINKING_LEVEL, config.thinkingLevel.apiValue)
            .putBoolean(KEY_SHOW_INSPIRE_TOP, config.showInspireInTopBar)
            .apply()
    }

    companion object {
        private const val TAG = "VlmConfigStore"
        private const val PREFS_NAME = "vlm_prefs"
        private const val KEY_PROVIDER = "provider"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MODEL = "model"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_PERSONA = "persona"
        private const val KEY_THINKING_LEVEL = "thinking_level"
        private const val KEY_SHOW_INSPIRE_TOP = "show_inspire_top"
        private val LEGACY_GEMINI_DEFAULTS = setOf("gemini-2.5-flash", "gemini-2.0-flash")
    }
}
