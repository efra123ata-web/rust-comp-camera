package com.rustcomp.camera.director

import android.os.SystemClock
import com.rustcomp.camera.bridge.CompositionUiState
import com.rustcomp.camera.bridge.DirectorPlanUi
import com.rustcomp.camera.camera.DeviceOrientation
import com.rustcomp.camera.camera.ImuPoseSnapshot
import com.rustcomp.camera.vlm.VlmDirective
import kotlin.math.abs
import kotlin.math.hypot

/** Five-stage sequential guidance flow (plus brief initial [SEARCHING]). */
enum class DirectorStage(val stepNumber: Int, val shortLabel: String) {
    SEARCHING(0, "寻景"),
    DISTANCE(1, "步距"),
    LEVEL(2, "水平"),
    AIM_AND_HOLD(3, "对准"),
    AUTO_ZOOMING(4, "变焦"),
    LOCKED_READY(5, "就绪"),
}

data class DirectorUiState(
    val stage: DirectorStage = DirectorStage.SEARCHING,
    val instruction: String = "对准主体，正在分析构图…",
    val holdProgress: Float = 0f,
    val isSteady: Boolean = false,
    val plan: DirectorPlanUi? = null,
    val compState: CompositionUiState = CompositionUiState(),
    val subjects: SubjectSnapshot = SubjectSnapshot(),
    val currentZoom: Float = 1f,
    val targetZoom: Float = 1f,
    val zoomRequestId: Long = 0L,
    val zoomFocusX: Float = 0.5f,
    val zoomFocusY: Float = 0.5f,
    val zoomHintOnly: Boolean = false,
    val hapticSeq: Long = 0L,
    val hapticConfirm: Boolean = false,
    val activeVlmTitle: String? = null,
    val activeVlmStep: String? = null,
    val orientation: DeviceOrientation = DeviceOrientation.PORTRAIT,
    val recommendedEvDelta: Float = 0f,
    val toneMoodCode: Int = 0,
    val pitchHintCode: Int = 0,
    val pitchCue: String? = null,
    val edgePurgeActive: Boolean = false,
    val evRequestId: Long = 0L,
    val targetEvDelta: Float = 0f,
)

/**
 * Sequential Composition 3.0 Director state machine.
 *
 * Enforces **one focus per stage** (`SEARCHING -> DISTANCE -> LEVEL -> AIM_AND_HOLD -> AUTO_ZOOMING -> LOCKED_READY`)
 * so the viewfinder stays calm and actionable instead of stacking every overlay at once.
 */
class CompositionDirectorStateMachine(
    private val onResetMotionAccumulator: () -> Unit = {},
) {
    private var stage: DirectorStage = DirectorStage.SEARCHING
    private var stageEnterMs: Long = 0L
    private var levelGoodSinceMs: Long = 0L
    private var holdStartMs: Long = 0L
    private var skipDistanceRequested: Boolean = false
    private var zoomRequestId: Long = 0L
    private var pendingTargetZoom: Float = 1f
    private var pendingFocusX: Float = 0.5f
    private var pendingFocusY: Float = 0.5f
    private var zoomHintOnly: Boolean = false
    private var hapticSeq: Long = 0L
    private var hapticConfirm: Boolean = false
    private var activeVlmDirective: VlmDirective? = null
    private var evRequestId: Long = 0L
    private var pendingEvDelta: Float = 0f

    @Synchronized
    fun reset() {
        stage = DirectorStage.SEARCHING
        stageEnterMs = SystemClock.elapsedRealtime()
        levelGoodSinceMs = 0L
        holdStartMs = 0L
        skipDistanceRequested = false
        zoomHintOnly = false
        onResetMotionAccumulator()
    }

    @Synchronized
    fun applyVlmDirective(directive: VlmDirective) {
        activeVlmDirective = directive
        skipDistanceRequested = true
        zoomHintOnly = false
        levelGoodSinceMs = 0L
        holdStartMs = 0L
        stage = DirectorStage.AIM_AND_HOLD
        stageEnterMs = SystemClock.elapsedRealtime()
        onResetMotionAccumulator()
        emitHaptic(confirm = false)
    }

    @Synchronized
    fun clearVlmDirective() {
        activeVlmDirective = null
    }

    @Synchronized
    fun skipDistance() {
        skipDistanceRequested = true
        if (stage == DirectorStage.DISTANCE) {
            stage = DirectorStage.SEARCHING
            stageEnterMs = SystemClock.elapsedRealtime()
        }
    }

    @Synchronized
    fun onAutoZoomFinished() {
        if (stage == DirectorStage.AUTO_ZOOMING) {
            stage = DirectorStage.LOCKED_READY
            stageEnterMs = SystemClock.elapsedRealtime()
            onResetMotionAccumulator()
            emitHaptic(confirm = true)
        }
    }

    @Synchronized
    fun update(
        plan: DirectorPlanUi,
        compState: CompositionUiState,
        imu: ImuPoseSnapshot,
        subjects: SubjectSnapshot,
        currentZoom: Float,
        autoZoomEnabled: Boolean,
        autoToneEvEnabled: Boolean = true,
        nowMs: Long = SystemClock.elapsedRealtime(),
    ): DirectorUiState {
        if (stageEnterMs == 0L) stageEnterMs = nowMs

        val vlm = activeVlmDirective
        val effectivePlan = if (vlm != null) {
            plan.copy(
                targetAimX = vlm.targetAimX.coerceIn(0.12f, 0.88f),
                targetAimY = vlm.targetAimY.coerceIn(0.12f, 0.88f),
                panDx = vlm.targetAimX.coerceIn(0.12f, 0.88f) - 0.5f,
                panDy = vlm.targetAimY.coerceIn(0.12f, 0.88f) - 0.5f,
                recommendedZoom = vlm.recommendedZoom.coerceAtLeast(0.5f),
                distanceCode = 0,
            )
        } else {
            plan
        }

        val rollAbs = abs(effectivePlan.fusedRollDeg)
        val aimDist = hypot(
            (effectivePlan.targetAimX - 0.5f).toDouble(),
            (effectivePlan.targetAimY - 0.5f).toDouble(),
        ).toFloat()

        // Auto-reset if the user whips the camera significantly away from locked framing.
        if (stage == DirectorStage.LOCKED_READY && imu.cumulativeMotionDeg > RESET_FLICK_DEG) {
            stage = DirectorStage.SEARCHING
            stageEnterMs = nowMs
            skipDistanceRequested = false
            zoomHintOnly = false
            activeVlmDirective = null
            onResetMotionAccumulator()
        }

        var holdProgress = 0f

        when (stage) {
            DirectorStage.SEARCHING -> {
                if (nowMs - stageEnterMs >= SEARCH_SETTLE_MS) {
                    stage = when {
                        effectivePlan.distanceCode != 0 && !skipDistanceRequested -> DirectorStage.DISTANCE
                        rollAbs > LEVEL_ENTER_DEG -> DirectorStage.LEVEL
                        else -> DirectorStage.AIM_AND_HOLD
                    }
                    stageEnterMs = nowMs
                    levelGoodSinceMs = 0L
                    holdStartMs = 0L
                }
            }

            DirectorStage.DISTANCE -> {
                if (effectivePlan.distanceCode == 0 || skipDistanceRequested) {
                    stage = if (rollAbs > LEVEL_ENTER_DEG) {
                        DirectorStage.LEVEL
                    } else {
                        DirectorStage.AIM_AND_HOLD
                    }
                    stageEnterMs = nowMs
                    levelGoodSinceMs = 0L
                    holdStartMs = 0L
                    emitHaptic(confirm = false)
                }
            }

            DirectorStage.LEVEL -> {
                if (rollAbs <= LEVEL_EXIT_DEG) {
                    if (levelGoodSinceMs == 0L) levelGoodSinceMs = nowMs
                    if (nowMs - levelGoodSinceMs >= LEVEL_HOLD_MS) {
                        stage = DirectorStage.AIM_AND_HOLD
                        stageEnterMs = nowMs
                        holdStartMs = 0L
                        emitHaptic(confirm = false)
                    }
                } else {
                    levelGoodSinceMs = 0L
                }
            }

            DirectorStage.AIM_AND_HOLD -> {
                // Re-enter LEVEL briefly only if tilt drifted significantly.
                if (rollAbs > LEVEL_RELAPSE_DEG) {
                    stage = DirectorStage.LEVEL
                    stageEnterMs = nowMs
                    levelGoodSinceMs = 0L
                    holdStartMs = 0L
                } else if (aimDist < AIM_TOLERANCE && imu.isSteady) {
                    if (holdStartMs == 0L) holdStartMs = nowMs
                    holdProgress = ((nowMs - holdStartMs).toFloat() / HOLD_DURATION_MS).coerceIn(0f, 1f)
                    if (holdProgress >= 1f) {
                        val zoomDelta = abs(effectivePlan.recommendedZoom - currentZoom)
                        if (autoToneEvEnabled && abs(effectivePlan.recommendedEvDelta) >= 0.3f) {
                            evRequestId += 1L
                            pendingEvDelta = effectivePlan.recommendedEvDelta
                        }
                        if (autoZoomEnabled && zoomDelta > ZOOM_TRIGGER_DELTA) {
                            zoomRequestId += 1L
                            pendingTargetZoom = effectivePlan.recommendedZoom
                            pendingFocusX = (effectivePlan.subjectX + effectivePlan.subjectW * 0.5f).coerceIn(0.05f, 0.95f)
                            pendingFocusY = (effectivePlan.subjectY + effectivePlan.subjectH * 0.5f).coerceIn(0.05f, 0.95f)
                            zoomHintOnly = false
                            stage = DirectorStage.AUTO_ZOOMING
                            stageEnterMs = nowMs
                            emitHaptic(confirm = false)
                        } else {
                            pendingTargetZoom = effectivePlan.recommendedZoom
                            zoomHintOnly = !autoZoomEnabled && zoomDelta > ZOOM_TRIGGER_DELTA
                            stage = DirectorStage.LOCKED_READY
                            stageEnterMs = nowMs
                            onResetMotionAccumulator()
                            emitHaptic(confirm = true)
                        }
                    }
                } else {
                    holdStartMs = 0L
                    holdProgress = 0f
                }
            }

            DirectorStage.AUTO_ZOOMING -> {
                // Safety timeout in case animation callback is dropped across camera lifecycle churn.
                if (nowMs - stageEnterMs > 2200L) {
                    stage = DirectorStage.LOCKED_READY
                    stageEnterMs = nowMs
                    onResetMotionAccumulator()
                    emitHaptic(confirm = true)
                }
            }

            DirectorStage.LOCKED_READY -> {
                // Hold clean minimal confirmation state until shutter, flick, or manual reset.
            }
        }

        val pitchCue = when (effectivePlan.pitchHintCode) {
            1 -> "压低机位更有纵深"
            2 -> "可垂直 90° 俯拍"
            else -> null
        }

        val instruction = if (vlm != null) {
            buildInstruction(stage, effectivePlan, currentZoom, imu.isSteady, aimDist)
        } else {
            buildInstruction(stage, effectivePlan, currentZoom, imu.isSteady, aimDist)
        }

        return DirectorUiState(
            stage = stage,
            instruction = instruction,
            holdProgress = holdProgress,
            isSteady = imu.isSteady,
            plan = effectivePlan,
            compState = compState,
            subjects = subjects,
            currentZoom = currentZoom,
            targetZoom = if (stage == DirectorStage.AUTO_ZOOMING || stage == DirectorStage.LOCKED_READY) {
                pendingTargetZoom
            } else {
                effectivePlan.recommendedZoom
            },
            zoomRequestId = zoomRequestId,
            zoomFocusX = pendingFocusX,
            zoomFocusY = pendingFocusY,
            zoomHintOnly = zoomHintOnly,
            hapticSeq = hapticSeq,
            hapticConfirm = hapticConfirm,
            activeVlmTitle = vlm?.title,
            activeVlmStep = vlm?.steps?.firstOrNull(),
            orientation = imu.orientation,
            recommendedEvDelta = effectivePlan.recommendedEvDelta,
            toneMoodCode = effectivePlan.toneMoodCode,
            pitchHintCode = effectivePlan.pitchHintCode,
            pitchCue = pitchCue,
            edgePurgeActive = effectivePlan.edgePurgeActive,
            evRequestId = evRequestId,
            targetEvDelta = pendingEvDelta,
        )
    }

    private fun buildInstruction(
        st: DirectorStage,
        plan: DirectorPlanUi,
        currentZoom: Float,
        isSteady: Boolean,
        aimDist: Float,
    ): String = when (st) {
        DirectorStage.SEARCHING -> when (plan.style) {
            com.rustcomp.camera.bridge.ProposalStyle.FAN_HO_CHIAROSCURO -> "寻找高反差光束…"
            com.rustcomp.camera.bridge.ProposalStyle.SAUL_LEITER_OCCLUSION -> "寻找一侧前景遮挡…"
            else -> "分析「${plan.style.labelZh}」…"
        }
        DirectorStage.DISTANCE -> {
            val steps = plan.suggestedSteps.coerceAtLeast(1)
            if (plan.distanceCode > 0) "向前约 $steps 步" else "向后约 $steps 步"
        }
        DirectorStage.LEVEL -> {
            if (plan.fusedRollDeg > 0f) "顺时针调平 ${"%.1f".format(abs(plan.fusedRollDeg))}°"
            else "逆时针调平 ${"%.1f".format(abs(plan.fusedRollDeg))}°"
        }
        DirectorStage.AIM_AND_HOLD -> {
            if (aimDist < AIM_TOLERANCE) {
                if (isSteady) {
                    if (plan.edgePurgeActive) "长焦减法 · 锁定 ${"%.1f".format(plan.recommendedZoom)}x"
                    else "稳握 · 锁定 ${"%.1f".format(plan.recommendedZoom)}x"
                } else {
                    "手略稳一下…"
                }
            } else {
                val dx = plan.panDx
                val dy = plan.panDy
                when {
                    abs(dx) >= abs(dy) && dx > 0f -> "向右平移对准"
                    abs(dx) >= abs(dy) -> "向左平移对准"
                    dy > 0f -> "微微下压对准"
                    else -> "微微上抬对准"
                }
            }
        }
        DirectorStage.AUTO_ZOOMING -> {
            if (plan.edgePurgeActive) "长焦减法 · 切 ${"%.1f".format(pendingTargetZoom)}x"
            else "稳握 · 切至 ${"%.1f".format(pendingTargetZoom)}x"
        }
        DirectorStage.LOCKED_READY -> {
            val eqMm = (24f * currentZoom).toInt().coerceIn(13, 240)
            val evSuffix = if (abs(pendingEvDelta) >= 0.25f) " · ${"%+.1f".format(pendingEvDelta)}EV" else ""
            if (zoomHintOnly) "已对准 · 建议 ${"%.1f".format(pendingTargetZoom)}x"
            else "已锁定 · ${eqMm}mm$evSuffix"
        }
    }

    private fun emitHaptic(confirm: Boolean) {
        hapticSeq += 1L
        hapticConfirm = confirm
    }

    companion object {
        private const val SEARCH_SETTLE_MS = 280L
        private const val LEVEL_ENTER_DEG = 2.2f
        private const val LEVEL_EXIT_DEG = 1.5f
        private const val LEVEL_RELAPSE_DEG = 3.8f
        private const val LEVEL_HOLD_MS = 350L
        private const val AIM_TOLERANCE = 0.085f
        private const val HOLD_DURATION_MS = 600L
        private const val ZOOM_TRIGGER_DELTA = 0.15f
        private const val RESET_FLICK_DEG = 28f
    }
}
