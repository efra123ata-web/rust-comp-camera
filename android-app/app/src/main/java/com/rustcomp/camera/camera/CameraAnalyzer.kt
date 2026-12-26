package com.rustcomp.camera.camera

import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.rustcomp.camera.bridge.CompositionUiState
import com.rustcomp.camera.bridge.HistogramUiState
import com.rustcomp.camera.bridge.NativeCompEngine
import com.rustcomp.camera.bridge.ProposalStyle
import com.rustcomp.camera.director.CompositionDirectorStateMachine
import com.rustcomp.camera.director.DirectorUiState
import com.rustcomp.camera.director.SubjectDetector

/**
 * Dual-pipeline analyzer running:
 * 1) Zero-copy Rust Y-plane analysis + Composition 3.0 multi-style crop planner every frame (~1 ms).
 * 2) Throttled (~140 ms) non-blocking ML Kit object detection for subject locking.
 */
class CameraAnalyzer(
    private val engine: NativeCompEngine,
    private val imuTracker: ImuPoseTracker,
    private val subjectDetector: SubjectDetector,
    private val directorStateMachine: CompositionDirectorStateMachine,
    private val proposalStyleProvider: () -> ProposalStyle,
    private val aiDirectorEnabledProvider: () -> Boolean,
    private val autoZoomEnabledProvider: () -> Boolean,
    private val autoToneEvEnabledProvider: () -> Boolean = { true },
    private val currentZoomProvider: () -> Float,
    private val zoomRangeProvider: () -> Pair<Float, Float>,
    private val isFrontCameraProvider: () -> Boolean,
    private val onOrientationChanged: (DeviceOrientation) -> Unit = {},
    private val onDirectorResult: (DirectorUiState) -> Unit,
    private val onLegacyResult: (CompositionUiState) -> Unit,
    private val histogramEnabledProvider: () -> Boolean = { true },
    private val onHistogramResult: (HistogramUiState) -> Unit = {},
) : ImageAnalysis.Analyzer {

    private var lastLogMs: Long = 0L
    private var lastHistMs: Long = 0L
    private var histLoggedOnce: Boolean = false
    private var lastOrientation: DeviceOrientation = DeviceOrientation.PORTRAIT

    override fun analyze(imageProxy: ImageProxy) {
        var delegatedClose = false
        try {
            if (!engine.isAvailable) return
            val yPlane = imageProxy.planes.firstOrNull() ?: return
            val buffer = yPlane.buffer
            if (!buffer.isDirect) return

            val style = proposalStyleProvider()
            val pose = imuTracker.currentPose()
            if (pose.orientation != lastOrientation) {
                lastOrientation = pose.orientation
                subjectDetector.clearLock()
                engine.resetDirector()
                directorStateMachine.reset()
                onOrientationChanged(pose.orientation)
            }
            val effectiveRotation = ((imageProxy.imageInfo.rotationDegrees + pose.orientation.analysisDeltaDeg) % 360 + 360) % 360

            val compState = engine.analyzeYPlane(
                yBuffer = buffer,
                width = imageProxy.width,
                height = imageProxy.height,
                rowStride = yPlane.rowStride,
                pixelStride = yPlane.pixelStride,
                rotationDegrees = effectiveRotation,
                style = style.toLegacyStyleMode(),
                pitchDeg = pose.pitchDeg,
                rollDeg = pose.rollDeg,
            ) ?: return

            val nowMs = SystemClock.elapsedRealtime()
            if (histogramEnabledProvider() && nowMs - lastHistMs >= HISTOGRAM_INTERVAL_MS) {
                lastHistMs = nowMs
                engine.getLuminanceHistogram()?.let { hist ->
                    if (!histLoggedOnce) {
                        histLoggedOnce = true
                        Log.i(
                            TAG,
                            "Histogram active: bins=${hist.bins.size} shadowClip=${"%.3f".format(hist.shadowClip)} highlightClip=${"%.3f".format(hist.highlightClip)}",
                        )
                    }
                    onHistogramResult(hist)
                }
            }

            if (!aiDirectorEnabledProvider()) {
                onLegacyResult(compState)
                return
            }

            val subjects = subjectDetector.currentSnapshot()
            val locked = subjects.locked
            val (minZoom, maxZoom) = zoomRangeProvider()
            val curZoom = currentZoomProvider().coerceIn(minZoom, maxZoom)

            val plan = engine.planComposition(
                hasSubject = locked != null,
                subjX = locked?.rect?.left ?: 0f,
                subjY = locked?.rect?.top ?: 0f,
                subjW = locked?.rect?.width() ?: 0f,
                subjH = locked?.rect?.height() ?: 0f,
                currentZoom = curZoom,
                minZoom = minZoom,
                maxZoom = maxZoom,
                style = style,
            )
            if (plan != null) {
                val uiState = directorStateMachine.update(
                    plan = plan,
                    compState = compState,
                    imu = pose,
                    subjects = subjects,
                    currentZoom = curZoom,
                    autoZoomEnabled = autoZoomEnabledProvider(),
                    autoToneEvEnabled = autoToneEvEnabledProvider(),
                )
                onDirectorResult(uiState)

                val now = SystemClock.elapsedRealtime()
                if (now - lastLogMs >= 2000L) {
                    lastLogMs = now
                    Log.i(
                        TAG,
                        "Director[${style.name}] ori=${pose.orientation.name} stage=${uiState.stage.name} " +
                            "zoom=${"%.2f".format(curZoom)}->${"%.2f".format(plan.recommendedZoom)} " +
                            "crop=(${"%.2f".format(plan.cropX)},${"%.2f".format(plan.cropY)},${"%.2f".format(plan.cropW)}) " +
                            "dist=${plan.distanceCode} roll=${"%+.1f".format(plan.fusedRollDeg)}° " +
                            "pitch=${"%+.1f".format(pose.pitchDeg)}° recEv=${"%+.1f".format(plan.recommendedEvDelta)} " +
                            "edgePurge=${plan.edgePurgeActive} steady=${pose.isSteady} (${"%.1f".format(pose.angularVelocityDegPerSec)}d/s) " +
                            "virt=${plan.isVirtualSubject} rust=${"%.2f".format(compState.processingUs / 1000f)}ms",
                    )
                }
            }

            // Throttled ML Kit pass takes ownership of closing imageProxy when accepted.
            delegatedClose = subjectDetector.maybeProcessAndOwn(
                imageProxy = imageProxy,
                mirrorHorizontal = isFrontCameraProvider(),
                rotationDeltaDeg = pose.orientation.analysisDeltaDeg,
            )
        } finally {
            if (!delegatedClose) {
                imageProxy.close()
            }
        }
    }

    companion object {
        private const val TAG = "CameraAnalyzer"
        private const val HISTOGRAM_INTERVAL_MS = 80L
    }
}
