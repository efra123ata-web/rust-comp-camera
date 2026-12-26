package com.rustcomp.camera.camera

import android.content.Context
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Physical device orientation independent of locked portrait Activity.
 *
 * - `uiRotationDeg`: clockwise Compose rotation so text/icons remain upright to the viewer.
 * - `surfaceRotation`: passed to `ImageCapture.targetRotation` for correct EXIF orientation.
 * - `analysisDeltaDeg`: added to `imageProxy.imageInfo.rotationDegrees` so Rust & ML Kit
 *   always see an upright frame matching how the photographer holds the phone.
 */
enum class DeviceOrientation(
    val uiRotationDeg: Float,
    val surfaceRotation: Int,
    val analysisDeltaDeg: Int,
) {
    PORTRAIT(0f, Surface.ROTATION_0, 0),
    LANDSCAPE_LEFT(90f, Surface.ROTATION_90, 270),
    LANDSCAPE_RIGHT(-90f, Surface.ROTATION_270, 90),
}

/** Converts normalized portrait preview coords `(px, py)` into upright analysis coords. */
fun previewToUpright(px: Float, py: Float, orientation: DeviceOrientation): Pair<Float, Float> =
    when (orientation) {
        DeviceOrientation.PORTRAIT -> px to py
        DeviceOrientation.LANDSCAPE_LEFT -> py to (1f - px)
        DeviceOrientation.LANDSCAPE_RIGHT -> (1f - py) to px
    }

/** Converts normalized upright analysis coords `(ux, uy)` back into portrait preview coords. */
fun uprightToPreview(ux: Float, uy: Float, orientation: DeviceOrientation): Pair<Float, Float> =
    when (orientation) {
        DeviceOrientation.PORTRAIT -> ux to uy
        DeviceOrientation.LANDSCAPE_LEFT -> (1f - uy) to ux
        DeviceOrientation.LANDSCAPE_RIGHT -> uy to (1f - ux)
    }

/** Converts a normalized upright rectangle `(left, top, width, height)` to portrait preview coords. */
fun uprightRectToPreview(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    orientation: DeviceOrientation,
): RectF {
    val c1 = uprightToPreview(left, top, orientation)
    val c2 = uprightToPreview(left + width, top, orientation)
    val c3 = uprightToPreview(left, top + height, orientation)
    val c4 = uprightToPreview(left + width, top + height, orientation)
    val minX = minOf(c1.first, c2.first, c3.first, c4.first).coerceIn(0f, 1f)
    val maxX = maxOf(c1.first, c2.first, c3.first, c4.first).coerceIn(0f, 1f)
    val minY = minOf(c1.second, c2.second, c3.second, c4.second).coerceIn(0f, 1f)
    val maxY = maxOf(c1.second, c2.second, c3.second, c4.second).coerceIn(0f, 1f)
    return RectF(minX, minY, maxX, maxY)
}

data class ImuPoseSnapshot(
    val pitchDeg: Float = Float.NaN,
    val rollDeg: Float = Float.NaN,
    val orientation: DeviceOrientation = DeviceOrientation.PORTRAIT,
    val angularVelocityDegPerSec: Float = 0f,
    val isSteady: Boolean = true,
    /** Cumulative orientation change since [ImuPoseTracker.resetMotionAccumulator] (degrees). */
    val cumulativeMotionDeg: Float = 0f,
)

/**
 * Gimbal-lock-free IMU orientation & steadiness tracker computing world UP vector
 * `(ux, uy, uz)` directly from `TYPE_ROTATION_VECTOR` row 3 (or normalized gravity fallback).
 *
 * - `pitchDeg = asin(-uz)`: identical across portrait & landscape (`0°` horizon, `-35°` desk, `-90°` flatlay).
 * - `orientation`: hysteresis-latched (`±60°` enter landscape, `±35°` return portrait; frozen near flatlay).
 * - `rollDeg`: horizon roll *relative* to the active orientation so landscape level reads `0°`.
 */
class ImuPoseTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gravitySensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private val rotationMatrix = FloatArray(9)

    private var smoothedPitch = 0f
    private var smoothedRoll = 0f
    private var smoothedGyroDeg = 0f
    private var currentOrientation = DeviceOrientation.PORTRAIT
    private var lastUpVec: FloatArray? = null
    private var lastTimestampNs = 0L
    private var hasGyroSample = false
    private var cumulativeMotionDeg = 0f
    private var initialized = false

    @Volatile
    private var snapshot = ImuPoseSnapshot()

    fun start() {
        val active = rotationSensor ?: gravitySensor
        if (active != null) {
            sensorManager.registerListener(this, active, SensorManager.SENSOR_DELAY_GAME)
        }
        if (gyroSensor != null) {
            sensorManager.registerListener(this, gyroSensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    fun resetMotionAccumulator() {
        cumulativeMotionDeg = 0f
        snapshot = snapshot.copy(cumulativeMotionDeg = 0f)
    }

    fun currentPose(): ImuPoseSnapshot = snapshot

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                val wx = event.values[0]
                val wy = event.values[1]
                val wz = event.values[2]
                val magDegPerSec = Math.toDegrees(sqrt((wx * wx + wy * wy + wz * wz).toDouble())).toFloat()
                smoothedGyroDeg = if (!hasGyroSample) {
                    hasGyroSample = true
                    magDegPerSec
                } else {
                    smoothedGyroDeg + GYRO_ALPHA * (magDegPerSec - smoothedGyroDeg)
                }
                if (lastTimestampNs > 0L) {
                    val dt = ((event.timestamp - lastTimestampNs) * 1e-9).toFloat().coerceIn(0f, 0.2f)
                    if (magDegPerSec > 8f) {
                        cumulativeMotionDeg += magDegPerSec * dt
                    }
                }
                lastTimestampNs = event.timestamp
                publishSnapshot()
            }

            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                // Row 3 of R gives world UP vector expressed in device coordinates.
                updateFromUpVector(rotationMatrix[6], rotationMatrix[7], rotationMatrix[8])
            }

            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                updateFromUpVector(event.values[0], event.values[1], event.values[2])
            }
        }
    }

    private fun updateFromUpVector(rawX: Float, rawY: Float, rawZ: Float) {
        val norm = sqrt((rawX * rawX + rawY * rawY + rawZ * rawZ).toDouble()).toFloat()
        if (norm < 1e-4f || !norm.isFinite()) return
        val ux = rawX / norm
        val uy = rawY / norm
        val uz = rawZ / norm

        // Orientation-invariant pitch: 0° eye-level, negative looking down, -90° overhead flatlay.
        val rawPitch = Math.toDegrees(asin((-uz).coerceIn(-1f, 1f).toDouble())).toFloat()

        // Hysteresis orientation detection only when device isn't nearly flat horizontally.
        val planeMag = hypot(ux.toDouble(), uy.toDouble()).toFloat()
        val prevOrientation = currentOrientation
        if (planeMag >= ORIENTATION_PLANE_GATE) {
            val gravityAngle = Math.toDegrees(atan2(ux.toDouble(), uy.toDouble())).toFloat()
            currentOrientation = when (currentOrientation) {
                DeviceOrientation.PORTRAIT -> when {
                    gravityAngle > 60f && gravityAngle < 135f -> DeviceOrientation.LANDSCAPE_LEFT
                    gravityAngle < -60f && gravityAngle > -135f -> DeviceOrientation.LANDSCAPE_RIGHT
                    else -> DeviceOrientation.PORTRAIT
                }
                DeviceOrientation.LANDSCAPE_LEFT ->
                    if (gravityAngle < 35f || gravityAngle > 155f) DeviceOrientation.PORTRAIT else DeviceOrientation.LANDSCAPE_LEFT
                DeviceOrientation.LANDSCAPE_RIGHT ->
                    if (gravityAngle > -35f || gravityAngle < -155f) DeviceOrientation.PORTRAIT else DeviceOrientation.LANDSCAPE_RIGHT
            }
        }

        val absRollCw = Math.toDegrees(atan2((-ux).toDouble(), uy.toDouble())).toFloat()
        val baseRoll = when (currentOrientation) {
            DeviceOrientation.PORTRAIT -> 0f
            DeviceOrientation.LANDSCAPE_LEFT -> -90f
            DeviceOrientation.LANDSCAPE_RIGHT -> 90f
        }
        val rawRoll = wrapDeg(absRollCw - baseRoll)

        if (!initialized) {
            smoothedPitch = rawPitch
            smoothedRoll = rawRoll
            initialized = true
        } else {
            smoothedPitch += LOW_PASS_ALPHA * (rawPitch - smoothedPitch)
            if (currentOrientation != prevOrientation) {
                // Snap immediately on orientation latch so roll never sweeps through 90°.
                smoothedRoll = rawRoll
            } else {
                smoothedRoll = wrapDeg(smoothedRoll + LOW_PASS_ALPHA * wrapDeg(rawRoll - smoothedRoll))
            }
            if (!hasGyroSample) {
                lastUpVec?.let { prev ->
                    val dot = (ux * prev[0] + uy * prev[1] + uz * prev[2]).coerceIn(-1f, 1f)
                    val deltaDeg = Math.toDegrees(kotlin.math.acos(dot.toDouble())).toFloat()
                    val estRate = deltaDeg * 45f
                    smoothedGyroDeg += GYRO_ALPHA * (estRate - smoothedGyroDeg)
                    if (deltaDeg > 0.6f) cumulativeMotionDeg += deltaDeg
                }
            }
        }
        lastUpVec = floatArrayOf(ux, uy, uz)
        publishSnapshot()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun publishSnapshot() {
        snapshot = ImuPoseSnapshot(
            pitchDeg = smoothedPitch,
            rollDeg = smoothedRoll,
            orientation = currentOrientation,
            angularVelocityDegPerSec = smoothedGyroDeg,
            isSteady = smoothedGyroDeg < STEADY_THRESHOLD_DEG_PER_SEC,
            cumulativeMotionDeg = cumulativeMotionDeg,
        )
    }

    private fun wrapDeg(d: Float): Float {
        var v = d
        while (v > 180f) v -= 360f
        while (v < -180f) v += 360f
        return v
    }

    companion object {
        private const val LOW_PASS_ALPHA = 0.18f
        private const val GYRO_ALPHA = 0.25f
        private const val STEADY_THRESHOLD_DEG_PER_SEC = 4.5f
        private const val ORIENTATION_PLANE_GATE = 0.45f
    }
}
