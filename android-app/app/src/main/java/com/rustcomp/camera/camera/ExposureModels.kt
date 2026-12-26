package com.rustcomp.camera.camera

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

enum class ExposureMode {
    AUTO_EV,
    MANUAL,
}

data class ExposureCapabilities(
    val evMinIdx: Int = -4,
    val evMaxIdx: Int = 4,
    val evStep: Float = 0.5f,
    val isoMin: Int = 100,
    val isoMax: Int = 3200,
    val shutterMinNs: Long = 250_000L,
    val shutterMaxNs: Long = 1_000_000_000L,
    val supportsManualSensor: Boolean = false,
) {
    val evMinValue: Float get() = evMinIdx * evStep
    val evMaxValue: Float get() = evMaxIdx * evStep

    fun standardIsoStops(): List<Int> {
        val filtered = STANDARD_ISO_STOPS.filter { it in isoMin..isoMax }
        return if (filtered.isNotEmpty()) filtered else listOf(isoMin, isoMax).distinct().sorted()
    }

    fun standardShutterStopsNs(): List<Long> {
        val filtered = STANDARD_SHUTTER_NS.filter { it in shutterMinNs..shutterMaxNs }
        return if (filtered.isNotEmpty()) {
            filtered
        } else {
            listOf(shutterMinNs, shutterMaxNs).distinct().sorted()
        }
    }

    companion object {
        val STANDARD_ISO_STOPS: List<Int> = listOf(
            50, 64, 80, 100, 125, 160, 200, 250, 320, 400,
            500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 6400,
        )

        val STANDARD_SHUTTER_NS: List<Long> = listOf(
            250_000L,       // 1/4000s
            500_000L,       // 1/2000s
            1_000_000L,     // 1/1000s
            2_000_000L,     // 1/500s
            4_000_000L,     // 1/250s
            8_000_000L,     // 1/125s
            16_666_667L,    // 1/60s
            33_333_333L,    // 1/30s
            66_666_667L,    // 1/15s
            125_000_000L,   // 1/8s
            250_000_000L,   // 1/4s
            500_000_000L,   // 1/2s
            1_000_000_000L, // 1s
        )
    }
}

data class ExposureTelemetry(
    val iso: Int = 0,
    val shutterNs: Long = 0L,
    val evIndex: Int = 0,
    val evValue: Float = 0f,
)

fun formatShutterNs(shutterNs: Long): String {
    if (shutterNs <= 0L) return "--"
    val sec = shutterNs.toDouble() / 1_000_000_000.0
    return when {
        sec >= 0.95 -> "${sec.roundToInt()}\""
        sec >= 0.3 -> "${"%.1f".format(sec)}\""
        else -> {
            val denom = (1.0 / sec).roundToInt().coerceAtLeast(1)
            "1/$denom"
        }
    }
}

fun formatEv(ev: Float): String {
    return if (abs(ev) < 0.05f) "0.0EV" else "${"%+.1f".format(ev)}EV"
}

fun evIndexForValue(evValue: Float, caps: ExposureCapabilities): Int {
    val step = caps.evStep.takeIf { it > 0.0001f && it.isFinite() } ?: 0.5f
    return (evValue / step).roundToInt().coerceIn(caps.evMinIdx, caps.evMaxIdx)
}

fun nearestStandardIso(measuredIso: Int, caps: ExposureCapabilities): Int {
    val stops = caps.standardIsoStops()
    if (measuredIso <= 0) return stops.firstOrNull { it >= 100 } ?: stops.first()
    val targetLog = ln(measuredIso.toDouble())
    return stops.minBy { abs(ln(it.toDouble()) - targetLog) }
}

fun nearestStandardShutterNs(measuredNs: Long, caps: ExposureCapabilities): Long {
    val stops = caps.standardShutterStopsNs()
    if (measuredNs <= 0L) return stops.minBy { abs(it - 8_000_000L) }
    val targetLog = ln(measuredNs.toDouble())
    return stops.minBy { abs(ln(it.toDouble()) - targetLog) }
}
