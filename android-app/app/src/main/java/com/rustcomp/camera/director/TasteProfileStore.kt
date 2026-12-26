package com.rustcomp.camera.director

import android.content.Context
import android.util.Log
import com.rustcomp.camera.bridge.NativeCompEngine

/**
 * Persistent on-device 8D aesthetic taste profile synchronized with Rust `comp-core`.
 *
 * Updates automatically on shutter capture (`+1.0` on current viewport framing) and
 * when the user skips an AI suggestion (`-0.55` on the rejected recommended crop).
 */
class TasteProfileStore(
    context: Context,
    private val engine: NativeCompEngine,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    var weights: FloatArray = FloatArray(NativeCompEngine.TASTE_DIM)
        private set

    @Volatile
    var sampleCount: Int = 0
        private set

    fun loadAndSync() {
        val loaded = FloatArray(NativeCompEngine.TASTE_DIM)
        val raw = prefs.getString(KEY_WEIGHTS, null)
        if (!raw.isNullOrBlank()) {
            val parts = raw.split(',')
            for (i in 0 until minOf(parts.size, loaded.size)) {
                loaded[i] = parts[i].toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f
            }
        }
        val count = prefs.getInt(KEY_SAMPLES, 0).coerceAtLeast(0)
        weights = loaded
        sampleCount = count
        if (engine.isAvailable) {
            engine.setTasteProfile(loaded, count)
        }
        Log.i(TAG, "TasteProfileStore initialized: samples=$count, synced=${engine.isAvailable}")
    }

    fun recordFeedback(signal: Float, useCurrentViewport: Boolean, currentZoom: Float): Int {
        if (!engine.isAvailable) return sampleCount
        val updated = FloatArray(NativeCompEngine.TASTE_DIM)
        val newCount = engine.recordTasteFeedback(signal, useCurrentViewport, currentZoom, updated)
        if (newCount >= 0) {
            weights = updated
            sampleCount = newCount
            persist(updated, newCount)
            Log.i(
                TAG,
                "Taste feedback recorded (sig=$signal, viewport=$useCurrentViewport, zoom=${"%.2f".format(currentZoom)}) -> samples=$newCount",
            )
        }
        return sampleCount
    }

    fun reset() {
        val zeros = FloatArray(NativeCompEngine.TASTE_DIM)
        weights = zeros
        sampleCount = 0
        persist(zeros, 0)
        if (engine.isAvailable) {
            engine.resetTasteProfile()
        }
        Log.i(TAG, "TasteProfileStore reset to neutral cold start")
    }

    private fun persist(w: FloatArray, count: Int) {
        val csv = w.joinToString(",") { "%.4f".format(it) }
        prefs.edit()
            .putString(KEY_WEIGHTS, csv)
            .putInt(KEY_SAMPLES, count)
            .apply()
    }

    companion object {
        private const val TAG = "TasteProfileStore"
        private const val PREFS_NAME = "taste_prefs"
        private const val KEY_WEIGHTS = "weights_8d"
        private const val KEY_SAMPLES = "sample_count"

        val DIMENSION_LABELS: List<String> = listOf(
            "大主体占比",
            "极简留白感",
            "边缘纯净度",
            "暗调戏剧感",
            "偏心张力",
            "左右对称感",
            "长焦压缩感",
            "前景遮挡感",
        )
    }
}
