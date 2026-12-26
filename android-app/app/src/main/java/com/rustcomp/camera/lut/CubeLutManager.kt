package com.rustcomp.camera.lut

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.rustcomp.camera.bridge.NativeCompEngine
import com.rustcomp.camera.bridge.ParsedCubeLut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Metadata for a built-in brand preset or user-imported persistent `.cube` 3D LUT. */
data class LutPresetItem(
    val id: String,
    val brand: String,
    val name: String,
    val isCustom: Boolean,
    val accentHex: Long,
    val assetPath: String? = null,
    val filePath: String? = null,
)

/**
 * Manages the 12 flagship brand `.cube` presets (Fujifilm / Kodak / Nikon / LUMIX / Hasselblad),
 * persistent custom imports under `filesDir/custom_luts`, an in-memory parse cache, and
 * SharedPreferences state with safe fallback when legacy preset IDs are removed.
 */
class CubeLutManager(
    private val context: Context,
    private val engine: NativeCompEngine,
) {
    private val customDir = File(context.filesDir, "custom_luts").apply { mkdirs() }
    private val cache = ConcurrentHashMap<String, ParsedCubeLut>()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun listPresets(): List<LutPresetItem> {
        val customFiles = customDir.listFiles { f ->
            f.isFile && f.extension.equals("cube", ignoreCase = true)
        }?.sortedBy { it.lastModified() } ?: emptyList()

        val customs = customFiles.map { file ->
            LutPresetItem(
                id = "custom:${file.name}",
                brand = "自定义",
                name = cleanDisplayName(file.nameWithoutExtension),
                isCustom = true,
                accentHex = CUSTOM_ACCENT_HEX,
                filePath = file.absolutePath,
            )
        }

        val all = BUILTIN_PRESETS + customs
        Log.i(TAG, "Indexed LUT presets: ${BUILTIN_PRESETS.size} built-in, ${customs.size} custom (total=${all.size})")
        return all
    }

    suspend fun loadPreset(item: LutPresetItem): ParsedCubeLut? = withContext(Dispatchers.IO) {
        cache[item.id]?.let { return@withContext it }

        val text = runCatching {
            when {
                item.assetPath != null -> {
                    context.assets.open(item.assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
                }
                item.filePath != null -> {
                    File(item.filePath).readText(Charsets.UTF_8)
                }
                else -> null
            }
        }.onFailure { err ->
            Log.e(TAG, "Failed to read LUT '${item.name}'", err)
        }.getOrNull() ?: return@withContext null

        val parsed = engine.parseCubeLut(item.name, text) ?: run {
            Log.w(TAG, "Rust failed to parse LUT '${item.name}'")
            return@withContext null
        }
        cache[item.id] = parsed
        parsed
    }

    suspend fun importAndPersistFromUri(uri: Uri): Pair<LutPresetItem, ParsedCubeLut>? =
        withContext(Dispatchers.IO) {
            val rawText = runCatching {
                context.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
            }.getOrNull() ?: return@withContext null

            val rawName = (resolveDisplayName(uri) ?: "CustomLUT")
                .removeSuffix(".cube")
                .removeSuffix(".CUBE")
            val sanitized = sanitizeFileName(rawName)
            val displayName = rawName.trim().ifEmpty { sanitized }.take(12)
            val parsed = engine.parseCubeLut(displayName, rawText) ?: return@withContext null

            customDir.mkdirs()
            val fileName = "${System.currentTimeMillis()}_${sanitized}.cube"
            val dest = File(customDir, fileName)
            runCatching {
                dest.writeText(rawText, Charsets.UTF_8)
            }.onFailure { err ->
                Log.e(TAG, "Failed to persist imported LUT to ${dest.absolutePath}", err)
                return@withContext null
            }

            val item = LutPresetItem(
                id = "custom:$fileName",
                brand = "自定义",
                name = displayName,
                isCustom = true,
                accentHex = CUSTOM_ACCENT_HEX,
                filePath = dest.absolutePath,
            )
            cache[item.id] = parsed
            Log.i(TAG, "Imported & persisted custom LUT '${item.name}' (${parsed.size}^3) -> ${dest.name}")
            item to parsed
        }

    fun deleteCustomPreset(item: LutPresetItem): Boolean {
        if (!item.isCustom) return false
        val path = item.filePath ?: return false
        cache.remove(item.id)
        val ok = runCatching { File(path).delete() }.getOrDefault(false)
        if (ok && getSavedSelectedLutId() == item.id) {
            savePreferences(selectedLutId = null, intensity = getSavedIntensity())
        }
        Log.i(TAG, "Deleted custom LUT '${item.name}' (ok=$ok)")
        return ok
    }

    fun getSavedSelectedLutId(): String? = prefs.getString(KEY_SELECTED_ID, null)

    fun getSavedIntensity(): Float = prefs.getFloat(KEY_INTENSITY, 1.0f).coerceIn(0f, 1f)

    fun savePreferences(selectedLutId: String?, intensity: Float) {
        prefs.edit()
            .putString(KEY_SELECTED_ID, selectedLutId)
            .putFloat(KEY_INTENSITY, intensity.coerceIn(0f, 1f))
            .apply()
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9_\\-\\u4E00-\\u9FFF]+"), "_").trim('_')
        return cleaned.ifEmpty { "custom_lut" }.take(32)
    }

    private fun cleanDisplayName(stem: String): String {
        val stripped = stem.replaceFirst(Regex("^\\d{10,}_"), "")
        return stripped.replace('_', ' ').trim().ifEmpty { "自定义LUT" }.take(12)
    }

    companion object {
        private const val TAG = "CubeLutManager"
        private const val PREFS_NAME = "lut_prefs"
        private const val KEY_SELECTED_ID = "selected_lut_id"
        private const val KEY_INTENSITY = "lut_intensity"
        private const val CUSTOM_ACCENT_HEX = 0xFFE09F3EL

        /** 12 flagship brand LUTs ordered by brand: Fujifilm(3), Kodak(3), Nikon(2), LUMIX(2), Hasselblad(2). */
        val BUILTIN_PRESETS: List<LutPresetItem> = listOf(
            // Fujifilm
            LutPresetItem(
                id = "builtin:fuji_nc_neg",
                brand = "富士",
                name = "富士·NC负片",
                isCustom = false,
                accentHex = 0xFF3FA685L,
                assetPath = "luts/fuji_nc_neg.cube",
            ),
            LutPresetItem(
                id = "builtin:fuji_cc_chrome",
                brand = "富士",
                name = "富士·CC正片",
                isCustom = false,
                accentHex = 0xFF7B90A0L,
                assetPath = "luts/fuji_cc_chrome.cube",
            ),
            LutPresetItem(
                id = "builtin:fuji_reala_ace",
                brand = "富士",
                name = "富士·Reala Ace",
                isCustom = false,
                accentHex = 0xFF56B08CL,
                assetPath = "luts/fuji_reala_ace.cube",
            ),
            // Kodak
            LutPresetItem(
                id = "builtin:kodak_portra_400",
                brand = "柯达",
                name = "柯达·Portra 400",
                isCustom = false,
                accentHex = 0xFFE8B496L,
                assetPath = "luts/kodak_portra_400.cube",
            ),
            LutPresetItem(
                id = "builtin:kodak_gold_200",
                brand = "柯达",
                name = "柯达·Gold 200",
                isCustom = false,
                accentHex = 0xFFF4B648L,
                assetPath = "luts/kodak_gold_200.cube",
            ),
            LutPresetItem(
                id = "builtin:kodak_vision3_500t",
                brand = "柯达",
                name = "柯达·500T映画",
                isCustom = false,
                accentHex = 0xFF4F9BE8L,
                assetPath = "luts/kodak_vision3_500t.cube",
            ),
            // Nikon Imaging Cloud
            LutPresetItem(
                id = "builtin:nikon_cinebias_teal",
                brand = "尼康",
                name = "尼康·青橙",
                isCustom = false,
                accentHex = 0xFFF0914AL,
                assetPath = "luts/nikon_cinebias_teal.cube",
            ),
            LutPresetItem(
                id = "builtin:nikon_vintage_mellow",
                brand = "尼康",
                name = "尼康·复古柔光",
                isCustom = false,
                accentHex = 0xFFB8C4D4L,
                assetPath = "luts/nikon_vintage_mellow.cube",
            ),
            // LUMIX Lab
            LutPresetItem(
                id = "builtin:lumix_cinelike_a2",
                brand = "松下",
                name = "松下·CineLike",
                isCustom = false,
                accentHex = 0xFFC7A876L,
                assetPath = "luts/lumix_cinelike_a2.cube",
            ),
            LutPresetItem(
                id = "builtin:lumix_teal_flat",
                brand = "松下",
                name = "松下·TealFlat",
                isCustom = false,
                accentHex = 0xFF5A9BA0L,
                assetPath = "luts/lumix_teal_flat.cube",
            ),
            // Hasselblad
            LutPresetItem(
                id = "builtin:hasselblad_hncs",
                brand = "哈苏",
                name = "哈苏·HNCS",
                isCustom = false,
                accentHex = 0xFFFF8833L,
                assetPath = "luts/hasselblad_hncs.cube",
            ),
            LutPresetItem(
                id = "builtin:hasselblad_xpan_bw",
                brand = "哈苏",
                name = "哈苏·XPan黑白",
                isCustom = false,
                accentHex = 0xFFDADDE2L,
                assetPath = "luts/hasselblad_xpan_bw.cube",
            ),
        )
    }
}
