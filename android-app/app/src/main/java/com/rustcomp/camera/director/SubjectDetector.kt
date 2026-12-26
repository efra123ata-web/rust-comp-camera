package com.rustcomp.camera.director

import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.ObjectDetector
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot

data class DetectedSubject(
    val trackingId: Int?,
    val rect: RectF,
    val area: Float,
    val centerX: Float,
    val centerY: Float,
)

data class SubjectSnapshot(
    val locked: DetectedSubject? = null,
    val candidates: List<DetectedSubject> = emptyList(),
)

/**
 * Throttled, non-blocking on-device ML Kit object detector supporting tap-to-lock tracking.
 *
 * Maps ML Kit upright bounding boxes into normalized `[0, 1] x [0, 1]` coordinates matching
 * the portrait preview frame. Never stalls the 30fps Rust analysis loop: frames arriving while
 * busy or inside the 140 ms throttle window are skipped immediately.
 */
class SubjectDetector : AutoCloseable {

    private val detector: ObjectDetector = ObjectDetection.getClient(
        ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableMultipleObjects()
            .build(),
    )

    private val isBusy = AtomicBoolean(false)

    @Volatile
    private var lastRunMs: Long = 0L

    @Volatile
    private var lockedTrackingId: Int? = null

    @Volatile
    private var manualAnchorRect: RectF? = null

    @Volatile
    private var latestSnapshot: SubjectSnapshot = SubjectSnapshot()

    @Volatile
    private var isClosed = false

    private var initLogged = false

    fun currentSnapshot(): SubjectSnapshot = latestSnapshot

    /**
     * Locks onto the detected box containing `(normX, normY)` (or creates a local anchor box
     * that automatically snaps to the nearest detected object as frames arrive).
     */
    fun lockAtNormalizedPoint(normX: Float, normY: Float) {
        val snap = latestSnapshot
        val hit = snap.candidates.firstOrNull {
            it.rect.contains(normX, normY)
        } ?: snap.candidates.minByOrNull {
            hypot((it.centerX - normX).toDouble(), (it.centerY - normY).toDouble())
        }?.takeIf {
            hypot((it.centerX - normX).toDouble(), (it.centerY - normY).toDouble()) < 0.22
        }

        if (hit != null && hit.trackingId != null) {
            lockedTrackingId = hit.trackingId
            manualAnchorRect = null
            latestSnapshot = snap.copy(locked = hit)
            Log.i(TAG, "Locked subject trackingId=${hit.trackingId} at (${"%.2f".format(hit.centerX)}, ${"%.2f".format(hit.centerY)})")
        } else {
            val w = 0.22f
            val h = 0.24f
            val x0 = (normX - w * 0.5f).coerceIn(0f, 1f - w)
            val y0 = (normY - h * 0.5f).coerceIn(0f, 1f - h)
            val rect = RectF(x0, y0, x0 + w, y0 + h)
            lockedTrackingId = null
            manualAnchorRect = rect
            val manual = DetectedSubject(
                trackingId = null,
                rect = rect,
                area = w * h,
                centerX = rect.centerX(),
                centerY = rect.centerY(),
            )
            latestSnapshot = snap.copy(locked = manual)
            Log.i(TAG, "Created manual subject anchor at (${"%.2f".format(manual.centerX)}, ${"%.2f".format(manual.centerY)})")
        }
    }

    fun clearLock() {
        lockedTrackingId = null
        manualAnchorRect = null
        latestSnapshot = latestSnapshot.copy(locked = null)
    }

    /**
     * Submits [imageProxy] to ML Kit if the throttle interval elapsed and detector is idle.
     *
     * [rotationDeltaDeg] rotates the frame into the photographer's active upright orientation
     * (`0` portrait, `270` landscape-left, `90` landscape-right) so boxes match Rust coordinates.
     *
     * Returns `true` if this detector took ownership of closing [imageProxy]; returns `false`
     * if skipped (caller must close [imageProxy] immediately).
     */
    @OptIn(ExperimentalGetImage::class)
    fun maybeProcessAndOwn(
        imageProxy: ImageProxy,
        mirrorHorizontal: Boolean,
        rotationDeltaDeg: Int = 0,
    ): Boolean {
        if (isClosed) return false
        val now = SystemClock.elapsedRealtime()
        if (now - lastRunMs < THROTTLE_MS) return false
        val mediaImage = imageProxy.image ?: return false
        if (!isBusy.compareAndSet(false, true)) return false

        lastRunMs = now
        val rotation = ((imageProxy.imageInfo.rotationDegrees + rotationDeltaDeg) % 360 + 360) % 360
        val uprightW = if (rotation == 90 || rotation == 270) {
            imageProxy.height.toFloat()
        } else {
            imageProxy.width.toFloat()
        }
        val uprightH = if (rotation == 90 || rotation == 270) {
            imageProxy.width.toFloat()
        } else {
            imageProxy.height.toFloat()
        }

        val inputImage = try {
            InputImage.fromMediaImage(mediaImage, rotation)
        } catch (t: Throwable) {
            isBusy.set(false)
            Log.w(TAG, "InputImage creation failed", t)
            return false
        }

        detector.process(inputImage)
            .addOnSuccessListener { objects ->
                if (!initLogged) {
                    initLogged = true
                    Log.i(TAG, "ML Kit SubjectDetector active (first pass found ${objects.size} objects)")
                }
                val candidates = objects.mapNotNull { obj ->
                    val b = obj.boundingBox
                    var x0 = (b.left / uprightW).coerceIn(0f, 1f)
                    val y0 = (b.top / uprightH).coerceIn(0f, 1f)
                    var x1 = (b.right / uprightW).coerceIn(0f, 1f)
                    val y1 = (b.bottom / uprightH).coerceIn(0f, 1f)
                    if (mirrorHorizontal) {
                        val nx0 = 1f - x1
                        val nx1 = 1f - x0
                        x0 = nx0
                        x1 = nx1
                    }
                    val rw = x1 - x0
                    val rh = y1 - y0
                    if (rw < 0.04f || rh < 0.04f) return@mapNotNull null
                    val rect = RectF(x0, y0, x1, y1)
                    DetectedSubject(
                        trackingId = obj.trackingId,
                        rect = rect,
                        area = rw * rh,
                        centerX = rect.centerX(),
                        centerY = rect.centerY(),
                    )
                }.sortedByDescending { it.area }

                val locked = resolveLockedSubject(candidates)
                latestSnapshot = SubjectSnapshot(locked = locked, candidates = candidates)
            }
            .addOnFailureListener { err ->
                Log.w(TAG, "ML Kit detection failed", err)
            }
            .addOnCompleteListener {
                imageProxy.close()
                isBusy.set(false)
            }
        return true
    }

    private fun resolveLockedSubject(candidates: List<DetectedSubject>): DetectedSubject? {
        val targetId = lockedTrackingId
        if (targetId != null) {
            candidates.firstOrNull { it.trackingId == targetId }?.let { return it }
            // Target disappeared temporarily; fall back to most prominent object cleanly.
            lockedTrackingId = null
        }
        val anchor = manualAnchorRect
        if (anchor != null) {
            val snapped = candidates.minByOrNull {
                hypot((it.centerX - anchor.centerX()).toDouble(), (it.centerY - anchor.centerY()).toDouble())
            }?.takeIf {
                hypot((it.centerX - anchor.centerX()).toDouble(), (it.centerY - anchor.centerY()).toDouble()) < 0.18
            }
            if (snapped != null) {
                lockedTrackingId = snapped.trackingId
                manualAnchorRect = null
                return snapped
            }
            return DetectedSubject(
                trackingId = null,
                rect = anchor,
                area = anchor.width() * anchor.height(),
                centerX = anchor.centerX(),
                centerY = anchor.centerY(),
            )
        }
        // Default auto-selection: pick largest detected object if present.
        return candidates.firstOrNull()
    }

    override fun close() {
        isClosed = true
        runCatching { detector.close() }
    }

    companion object {
        private const val TAG = "SubjectDetector"
        private const val THROTTLE_MS = 140L
    }
}
