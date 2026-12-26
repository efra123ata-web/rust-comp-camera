package com.rustcomp.camera.bridge

import android.graphics.Bitmap
import android.util.Log
import java.nio.ByteBuffer

/** Must match `comp_core::director::ProposalStyle`. */
enum class ProposalStyle(val nativeValue: Int, val labelZh: String) {
    TELE_COMPRESS(0, "长焦压缩"),
    NEGATIVE_SPACE(1, "极致留白"),
    RULE_OF_THIRDS(2, "三分叙事"),
    CENTER_SYMMETRY(3, "中心对称"),
    FAN_HO_CHIAROSCURO(4, "何藩·光影"),
    SAUL_LEITER_OCCLUSION(5, "索尔·遮挡");

    fun toLegacyStyleMode(): StyleMode = when (this) {
        TELE_COMPRESS -> StyleMode.DOCUMENTARY
        NEGATIVE_SPACE -> StyleMode.MINIMAL
        RULE_OF_THIRDS -> StyleMode.DOCUMENTARY
        CENTER_SYMMETRY -> StyleMode.ARCHITECTURE
        FAN_HO_CHIAROSCURO -> StyleMode.DOCUMENTARY
        SAUL_LEITER_OCCLUSION -> StyleMode.DOCUMENTARY
    }
}

data class DirectorPlanUi(
    val style: ProposalStyle = ProposalStyle.RULE_OF_THIRDS,
    val score: Float = 0f,
    val cropX: Float = 0f,
    val cropY: Float = 0f,
    val cropW: Float = 1f,
    val cropH: Float = 1f,
    val targetAimX: Float = 0.5f,
    val targetAimY: Float = 0.5f,
    val panDx: Float = 0f,
    val panDy: Float = 0f,
    val recommendedZoom: Float = 1f,
    /** `0` = zoom handles framing, `1` = walk closer, `-1` = step back. */
    val distanceCode: Int = 0,
    val suggestedSteps: Int = 0,
    val targetBoxScale: Float = 1f,
    val subjectX: Float = 0.38f,
    val subjectY: Float = 0.37f,
    val subjectW: Float = 0.24f,
    val subjectH: Float = 0.26f,
    val isVirtualSubject: Boolean = true,
    val borderCleanliness: Float = 1f,
    val symmetryScore: Float = 0.5f,
    val negativeSpaceInCrop: Float = 0.5f,
    val fusedRollDeg: Float = 0f,
    val recommendedEvDelta: Float = 0f,
    val toneMoodCode: Int = 0,
    val pitchHintCode: Int = 0,
    val edgePurgeActive: Boolean = false,
)

/** Must match `comp_core::types::StyleMode`. */
enum class StyleMode(val nativeValue: Int, val labelZh: String) {
    MINIMAL(0, "极简"),
    DOCUMENTARY(1, "纪实"),
    ARCHITECTURE(2, "建筑"),
    SUBTRACTIVE(3, "减法");
}

/** Must match `comp_core::types::HudState`. */
enum class HudState(val nativeValue: Int) {
    IDLE(0),
    GUIDING(1),
    BALANCED(2);

    companion object {
        fun fromNative(v: Int): HudState = entries.firstOrNull { it.nativeValue == v } ?: IDLE
    }
}

/** Must match `comp_core::types::EdgeSide`. */
enum class EdgeSide(val nativeValue: Int) {
    TOP(0),
    BOTTOM(1),
    LEFT(2),
    RIGHT(3);

    companion object {
        fun fromNative(v: Int): EdgeSide = entries.firstOrNull { it.nativeValue == v } ?: TOP
    }
}

/** Must match `comp_core::types::HintCode`. */
enum class HintCode(val nativeValue: Int, val labelZh: String) {
    NONE(0, "构图观察中"),
    LEVEL_LEFT(1, "逆时针微调水平"),
    LEVEL_RIGHT(2, "顺时针微调水平"),
    PAN_LEFT(3, "镜头略向左移"),
    PAN_RIGHT(4, "镜头略向右移"),
    PAN_UP(5, "镜头略向上抬"),
    PAN_DOWN(6, "镜头略向下压"),
    CLEAR_EDGE_TOP(7, "避开上边缘干扰"),
    CLEAR_EDGE_BOTTOM(8, "避开下边缘干扰"),
    CLEAR_EDGE_LEFT(9, "避开左边缘干扰"),
    CLEAR_EDGE_RIGHT(10, "避开右边缘干扰"),
    MOVE_TO_LIGHT_POCKET(11, "引导主体进入光影口袋"),
    MORE_NEGATIVE_SPACE(12, "稍后退增加留白"),
    STEADY_BALANCED(13, "构图平衡 · 稳拍");

    companion object {
        fun fromNative(v: Int): HintCode = entries.firstOrNull { it.nativeValue == v } ?: NONE
    }
}

data class EdgeAlertUi(
    val side: EdgeSide,
    val spanStart: Float,
    val spanEnd: Float,
    val severity: Float,
    val reasonCode: Int,
)

data class LightPocketUi(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val contrastRatio: Float,
    val score: Float,
)

data class CompositionUiState(
    val nativeLoaded: Boolean = false,
    val score: Float = 0f,
    val hudState: HudState = HudState.IDLE,
    val hudAlpha: Float = 0f,
    val primaryHint: HintCode = HintCode.NONE,
    val fusedRollDeg: Float = 0f,
    val isLevel: Boolean = true,
    val centroidX: Float = 0.5f,
    val centroidY: Float = 0.5f,
    val targetX: Float = 0.5f,
    val targetY: Float = 0.5f,
    val nudgeX: Float = 0f,
    val nudgeY: Float = 0f,
    val negativeSpaceRatio: Float = 0f,
    val processingUs: Float = 0f,
    val edgeAlerts: List<EdgeAlertUi> = emptyList(),
    val lightPockets: List<LightPocketUi> = emptyList(),
)

data class HistogramUiState(
    val bins: FloatArray,
    val shadowClip: Float,
    val highlightClip: Float,
)

/** Parsed `.cube` 3D LUT packed as `[r0, g0, b0, ...]` ready for GL ES 3.0 `GL_TEXTURE_3D`. */
data class ParsedCubeLut(
    val name: String,
    val size: Int,
    val rgbData: FloatArray,
)

/**
 * Zero-copy JNI wrapper around `libcomp_core.so`.
 *
 * Reuses a single 48-float output array to avoid per-frame JVM heap churn on the
 * CameraX analyzer thread. Always close via [close] when the camera screen is destroyed.
 */
class NativeCompEngine : AutoCloseable {

    private var handle: Long = 0L
    private val outBuffer = FloatArray(JNI_OUTPUT_LEN)
    private val outDirectorBuffer = FloatArray(DIRECTOR_OUTPUT_LEN)
    private val outHistogramBuffer = FloatArray(HISTOGRAM_OUTPUT_LEN)

    val isAvailable: Boolean
        get() = isLibraryLoaded && handle != 0L

    init {
        if (isLibraryLoaded) {
            handle = runCatching { nativeCreateEngine() }
                .onFailure { Log.e(TAG, "nativeCreateEngine failed", it) }
                .getOrDefault(0L)
        }
    }

    /**
     * Analyzes a CameraX `YUV_420_888` Y-plane `DirectByteBuffer` with zero frame copy.
     *
     * @param rotationDegrees Clockwise rotation from `imageProxy.imageInfo.rotationDegrees`
     * @param pitchDeg Optional IMU pitch angle in degrees (`Float.NaN` to disable fusion)
     * @param rollDeg Optional IMU roll angle in degrees (`Float.NaN` to disable fusion)
     */
    fun analyzeYPlane(
        yBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        rotationDegrees: Int,
        style: StyleMode,
        pitchDeg: Float = Float.NaN,
        rollDeg: Float = Float.NaN,
    ): CompositionUiState? {
        if (!isAvailable || !yBuffer.isDirect) return null
        val rc = nativeAnalyzeYPlane(
            handle = handle,
            yBuffer = yBuffer,
            width = width,
            height = height,
            rowStride = rowStride,
            pixelStride = pixelStride,
            rotationDegrees = rotationDegrees,
            styleMode = style.nativeValue,
            pitchDeg = pitchDeg,
            rollDeg = rollDeg,
            outFloats = outBuffer,
        )
        if (rc != 0) {
            Log.w(TAG, "nativeAnalyzeYPlane returned error code $rc")
            return null
        }
        return decodeBuffer(outBuffer, style)
    }

    fun resetStabilizer() {
        if (isAvailable) {
            nativeResetStabilizer(handle)
        }
    }

    fun resetDirector() {
        if (isAvailable) {
            nativeResetDirector(handle)
        }
    }

    fun setMonochromeLut(enabled: Boolean) {
        if (isAvailable) {
            nativeSetMonochromeLut(handle, enabled)
        }
    }

    fun setTasteProfile(weights: FloatArray, sampleCount: Int): Boolean {
        if (!isAvailable || weights.size < TASTE_DIM) return false
        return nativeSetTasteProfile(handle, weights, sampleCount) == 0
    }

    fun recordTasteFeedback(
        signal: Float,
        useCurrentViewport: Boolean,
        currentZoom: Float,
        outWeights: FloatArray,
    ): Int {
        if (!isAvailable || outWeights.size < TASTE_DIM) return -1
        return nativeRecordTasteFeedback(
            handle = handle,
            signal = signal,
            useCurrentViewport = if (useCurrentViewport) 1 else 0,
            currentZoom = currentZoom,
            outWeights = outWeights,
        )
    }

    fun resetTasteProfile(): Boolean {
        if (!isAvailable) return false
        return nativeResetTasteProfile(handle) == 0
    }

    /**
     * Reads the smoothed 32-bin luminance histogram and shadow/highlight clipping ratios
     * from the latest analyzed Y-plane frame with zero additional pixel traversal.
     */
    fun getLuminanceHistogram(): HistogramUiState? {
        if (!isAvailable) return null
        val written = nativeGetLuminanceHistogram(handle, outHistogramBuffer)
        if (written < HISTOGRAM_OUTPUT_LEN) return null
        return HistogramUiState(
            bins = outHistogramBuffer.copyOfRange(0, HISTOGRAM_BINS),
            shadowClip = outHistogramBuffer[HISTOGRAM_BINS].coerceIn(0f, 1f),
            highlightClip = outHistogramBuffer[HISTOGRAM_BINS + 1].coerceIn(0f, 1f),
        )
    }

    /**
     * Runs the Composition 3.0 multi-style crop & camera motion planner against the latest
     * frame cached inside the Rust engine from [analyzeYPlane].
     */
    fun planComposition(
        hasSubject: Boolean,
        subjX: Float,
        subjY: Float,
        subjW: Float,
        subjH: Float,
        currentZoom: Float,
        minZoom: Float,
        maxZoom: Float,
        style: ProposalStyle,
    ): DirectorPlanUi? {
        if (!isAvailable) return null
        val rc = nativePlanComposition(
            handle = handle,
            hasSubject = if (hasSubject) 1 else 0,
            subjX = subjX,
            subjY = subjY,
            subjW = subjW,
            subjH = subjH,
            currentZoom = currentZoom,
            minZoom = minZoom,
            maxZoom = maxZoom,
            proposalStyle = style.nativeValue,
            outFloats = outDirectorBuffer,
        )
        if (rc != 0) {
            Log.w(TAG, "nativePlanComposition returned error code $rc")
            return null
        }
        val b = outDirectorBuffer
        return DirectorPlanUi(
            style = style,
            score = b[2],
            cropX = b[3],
            cropY = b[4],
            cropW = b[5],
            cropH = b[6],
            targetAimX = b[7],
            targetAimY = b[8],
            panDx = b[9],
            panDy = b[10],
            recommendedZoom = b[11],
            distanceCode = b[12].toInt(),
            suggestedSteps = b[13].toInt(),
            targetBoxScale = b[14],
            subjectX = b[15],
            subjectY = b[16],
            subjectW = b[17],
            subjectH = b[18],
            isVirtualSubject = b[19] >= 0.5f,
            borderCleanliness = b[20],
            symmetryScore = b[21],
            negativeSpaceInCrop = b[22],
            fusedRollDeg = b[23],
            recommendedEvDelta = b[24],
            toneMoodCode = b[25].toInt(),
            pitchHintCode = b[26].toInt(),
            edgePurgeActive = b[27] >= 0.5f,
        )
    }

    /** Parses an Adobe/IRIDAS `.cube` 3D LUT using the Rust `comp-core` parser. */
    fun parseCubeLut(name: String, lutText: String): ParsedCubeLut? {
        if (!isLibraryLoaded) return null
        val flat = nativeParseCubeLut(lutText) ?: return null
        if (flat.isEmpty()) return null
        val size = flat[0].toInt()
        val expectedRgb = size * size * size * 3
        if (size < 2 || flat.size != 1 + expectedRgb) {
            Log.w(TAG, "Unexpected parsed LUT payload size=${flat.size}, grid=$size")
            return null
        }
        val rgb = flat.copyOfRange(1, flat.size)
        return ParsedCubeLut(name = name, size = size, rgbData = rgb)
    }

    /**
     * Applies a parsed `.cube` 3D LUT in place to an [Bitmap.Config.ARGB_8888] mutable bitmap
     * using Rust tetrahedral interpolation. Preserves alpha and returns `true` on success.
     */
    fun applyCubeLutRgba(
        bitmap: Bitmap,
        lut: ParsedCubeLut,
        intensity: Float,
    ): Boolean {
        if (!isLibraryLoaded || !bitmap.isMutable || bitmap.config != Bitmap.Config.ARGB_8888) {
            return false
        }
        val mix = intensity.coerceIn(0f, 1f)
        if (mix <= 0.001f) return true

        val byteCount = bitmap.byteCount
        if (byteCount <= 0) return false
        return try {
            val directBuf = ByteBuffer.allocateDirect(byteCount)
            bitmap.copyPixelsToBuffer(directBuf)
            directBuf.rewind()
            val rc = nativeApplyCubeLutRgba(
                rgbaBuffer = directBuf,
                width = bitmap.width,
                height = bitmap.height,
                lutRgb = lut.rgbData,
                lutSize = lut.size,
                intensity = mix,
            )
            if (rc != 0) {
                Log.w(TAG, "nativeApplyCubeLutRgba returned error code $rc")
                return false
            }
            directBuf.rewind()
            bitmap.copyPixelsFromBuffer(directBuf)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "applyCubeLutRgba failed", t)
            false
        }
    }

    override fun close() {
        val h = handle
        handle = 0L
        if (isLibraryLoaded && h != 0L) {
            nativeDestroyEngine(h)
        }
    }

    private fun decodeBuffer(buf: FloatArray, style: StyleMode): CompositionUiState {
        val version = buf[0].toInt()
        if (version != PROTOCOL_VERSION) {
            Log.w(TAG, "JNI protocol version mismatch: got $version, expected $PROTOCOL_VERSION")
        }
        val roll = buf[5]
        val levelTol = if (style == StyleMode.ARCHITECTURE) 1.5f else 2.5f

        val edgeCount = buf[14].toInt().coerceIn(0, MAX_EDGES)
        val edges = if (edgeCount == 0) {
            emptyList()
        } else {
            ArrayList<EdgeAlertUi>(edgeCount).apply {
                for (i in 0 until edgeCount) {
                    val base = 15 + i * 5
                    add(
                        EdgeAlertUi(
                            side = EdgeSide.fromNative(buf[base].toInt()),
                            spanStart = buf[base + 1],
                            spanEnd = buf[base + 2],
                            severity = buf[base + 3],
                            reasonCode = buf[base + 4].toInt(),
                        )
                    )
                }
            }
        }

        val pocketCount = buf[35].toInt().coerceIn(0, MAX_POCKETS)
        val pockets = if (pocketCount == 0) {
            emptyList()
        } else {
            ArrayList<LightPocketUi>(pocketCount).apply {
                for (i in 0 until pocketCount) {
                    val base = 36 + i * 6
                    add(
                        LightPocketUi(
                            x = buf[base],
                            y = buf[base + 1],
                            w = buf[base + 2],
                            h = buf[base + 3],
                            contrastRatio = buf[base + 4],
                            score = buf[base + 5],
                        )
                    )
                }
            }
        }

        return CompositionUiState(
            nativeLoaded = true,
            score = buf[1],
            hudState = HudState.fromNative(buf[2].toInt()),
            hudAlpha = buf[3].coerceIn(0f, 1f),
            primaryHint = HintCode.fromNative(buf[4].toInt()),
            fusedRollDeg = roll,
            isLevel = kotlin.math.abs(roll) <= levelTol,
            centroidX = buf[6],
            centroidY = buf[7],
            targetX = buf[8],
            targetY = buf[9],
            nudgeX = buf[10],
            nudgeY = buf[11],
            negativeSpaceRatio = buf[12],
            processingUs = buf[13],
            edgeAlerts = edges,
            lightPockets = pockets,
        )
    }

    private external fun nativeCreateEngine(): Long

    private external fun nativeDestroyEngine(handle: Long)

    private external fun nativeResetStabilizer(handle: Long)

    private external fun nativeResetDirector(handle: Long)

    private external fun nativeSetMonochromeLut(handle: Long, enabled: Boolean)

    private external fun nativeSetTasteProfile(
        handle: Long,
        weights: FloatArray,
        sampleCount: Int,
    ): Int

    private external fun nativeRecordTasteFeedback(
        handle: Long,
        signal: Float,
        useCurrentViewport: Int,
        currentZoom: Float,
        outWeights: FloatArray,
    ): Int

    private external fun nativeResetTasteProfile(handle: Long): Int

    private external fun nativeGetLuminanceHistogram(
        handle: Long,
        outFloats: FloatArray,
    ): Int

    private external fun nativePlanComposition(
        handle: Long,
        hasSubject: Int,
        subjX: Float,
        subjY: Float,
        subjW: Float,
        subjH: Float,
        currentZoom: Float,
        minZoom: Float,
        maxZoom: Float,
        proposalStyle: Int,
        outFloats: FloatArray,
    ): Int

    private external fun nativeAnalyzeYPlane(
        handle: Long,
        yBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        rotationDegrees: Int,
        styleMode: Int,
        pitchDeg: Float,
        rollDeg: Float,
        outFloats: FloatArray,
    ): Int

    private external fun nativeParseCubeLut(lutText: String): FloatArray?

    private external fun nativeApplyCubeLutRgba(
        rgbaBuffer: ByteBuffer,
        width: Int,
        height: Int,
        lutRgb: FloatArray,
        lutSize: Int,
        intensity: Float,
    ): Int

    companion object {
        private const val TAG = "NativeCompEngine"
        const val PROTOCOL_VERSION = 1
        const val JNI_OUTPUT_LEN = 48
        const val DIRECTOR_PROTOCOL_VERSION = 1
        const val DIRECTOR_OUTPUT_LEN = 28
        const val TASTE_DIM = 8
        const val HISTOGRAM_BINS = 32
        const val HISTOGRAM_OUTPUT_LEN = 34
        const val MAX_EDGES = 4
        const val MAX_POCKETS = 2

        val isLibraryLoaded: Boolean = try {
            System.loadLibrary("comp_core")
            true
        } catch (t: UnsatisfiedLinkError) {
            Log.w(TAG, "libcomp_core.so not bundled yet; run scripts/build_android_so.ps1", t)
            false
        }
    }
}
