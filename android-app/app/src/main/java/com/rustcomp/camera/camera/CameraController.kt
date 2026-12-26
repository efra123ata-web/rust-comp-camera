package com.rustcomp.camera.camera

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.animation.DecelerateInterpolator
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.rustcomp.camera.bridge.NativeCompEngine
import com.rustcomp.camera.bridge.ParsedCubeLut
import com.rustcomp.camera.lut.LutPreviewEffect
import com.rustcomp.camera.lut.LutSurfaceProcessor
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Manages CameraX lifecycle binding (`Preview` + GLES 3.0 `LutPreviewEffect`,
 * ungraded `ImageAnalysis`, and `ImageCapture`), lens switching, tap-to-focus metering,
 * zoom ratios, Camera2 manual exposure control (EV / ISO / shutter), real-time exposure
 * telemetry readback, and optional tetrahedral `.cube` LUT baking on capture.
 */
@OptIn(ExperimentalCamera2Interop::class)
class CameraController(
    private val context: Context,
    private val analyzer: CameraAnalyzer,
    private val onZoomRangeReady: (minZoom: Float, maxZoom: Float) -> Unit = { _, _ -> },
    private val onExposureCapabilitiesReady: (ExposureCapabilities) -> Unit = {},
    private val onExposureTelemetry: (ExposureTelemetry) -> Unit = {},
    private val onError: (String) -> Unit = {},
) {
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val captureWorkExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val lutProcessor = LutSurfaceProcessor()
    private val lutEffect = LutPreviewEffect(lutProcessor.glExecutor, lutProcessor) { err ->
        Log.e(TAG, "LutPreviewEffect error", err)
        onError("LUT 预览异常: ${err.localizedMessage ?: "unknown"}")
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing: Int = CameraSelector.LENS_FACING_BACK
    private var lastAppliedLut: ParsedCubeLut? = null
    private var zoomAnimator: ValueAnimator? = null
    private var evAnimator: ValueAnimator? = null
    private var targetRotation: Int = android.view.Surface.ROTATION_0

    @Volatile
    private var cachedMinZoom: Float = 1f

    @Volatile
    private var cachedMaxZoom: Float = 4f

    @Volatile
    private var cachedCurrentZoom: Float = 1f

    @Volatile
    private var exposureMode: ExposureMode = ExposureMode.AUTO_EV

    @Volatile
    private var exposureCaps: ExposureCapabilities = ExposureCapabilities()

    @Volatile
    private var currentEvIndex: Int = 0

    @Volatile
    private var lastTelemetryMs: Long = 0L

    @Volatile
    private var lastTelemetryIso: Int = 0

    @Volatile
    private var lastTelemetryShutterNs: Long = 0L

    private var telemetryLoggedOnce: Boolean = false

    fun isFrontCamera(): Boolean = lensFacing == CameraSelector.LENS_FACING_FRONT

    fun currentZoomRatio(): Float = cachedCurrentZoom

    fun zoomRange(): Pair<Float, Float> = cachedMinZoom to cachedMaxZoom

    fun currentExposureCapabilities(): ExposureCapabilities = exposureCaps

    fun currentExposureMode(): ExposureMode = exposureMode

    fun currentEvValue(): Float = currentEvIndex * exposureCaps.evStep

    fun setTargetRotation(surfaceRotation: Int) {
        targetRotation = surfaceRotation
        imageCapture?.targetRotation = surfaceRotation
    }

    fun setExposureCompensationIndex(index: Int) {
        cancelEvAnimation()
        applyEvIndexInternal(index)
    }

    private fun applyEvIndexInternal(index: Int) {
        val camera = boundCamera ?: return
        val caps = exposureCaps
        val clamped = index.coerceIn(caps.evMinIdx, caps.evMaxIdx)
        currentEvIndex = clamped
        if (exposureMode == ExposureMode.MANUAL) {
            exposureMode = ExposureMode.AUTO_EV
            Camera2CameraControl.from(camera.cameraControl).clearCaptureRequestOptions()
        }
        camera.cameraControl.setExposureCompensationIndex(clamped)
        onExposureTelemetry(
            ExposureTelemetry(
                iso = lastTelemetryIso,
                shutterNs = lastTelemetryShutterNs,
                evIndex = clamped,
                evValue = clamped * caps.evStep,
            ),
        )
    }

    /**
     * Smoothly steps Camera2 EV index when in `AUTO_EV` mode (cancelled immediately if
     * the user manually drags the EV ruler or switches into `MANUAL` exposure).
     */
    fun animateEvTo(
        targetIndex: Int,
        durationMs: Long = 320L,
        onStep: (Int) -> Unit = {},
    ) {
        if (exposureMode != ExposureMode.AUTO_EV) return
        val caps = exposureCaps
        val clampedTarget = targetIndex.coerceIn(caps.evMinIdx, caps.evMaxIdx)
        val startIdx = currentEvIndex
        cancelEvAnimation()
        if (clampedTarget == startIdx) {
            onStep(clampedTarget)
            return
        }
        val animator = ValueAnimator.ofInt(startIdx, clampedTarget).apply {
            duration = durationMs.coerceAtLeast(120L)
            interpolator = DecelerateInterpolator(1.8f)
            var lastApplied = startIdx
            addUpdateListener { va ->
                if (exposureMode != ExposureMode.AUTO_EV) {
                    cancel()
                    return@addUpdateListener
                }
                val idx = (va.animatedValue as Int).coerceIn(caps.evMinIdx, caps.evMaxIdx)
                if (idx != lastApplied) {
                    lastApplied = idx
                    applyEvIndexInternal(idx)
                    onStep(idx)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (evAnimator === animation) evAnimator = null
                }
            })
        }
        evAnimator = animator
        animator.start()
    }

    fun cancelEvAnimation() {
        evAnimator?.cancel()
        evAnimator = null
    }

    fun setExposureCompensationEv(evValue: Float) {
        setExposureCompensationIndex(evIndexForValue(evValue, exposureCaps))
    }

    fun setManualExposure(iso: Int, shutterNs: Long) {
        cancelEvAnimation()
        val camera = boundCamera ?: return
        val caps = exposureCaps
        val clampedIso = iso.coerceIn(caps.isoMin, caps.isoMax)
        val clampedShutter = shutterNs.coerceIn(caps.shutterMinNs, caps.shutterMaxNs)
        exposureMode = ExposureMode.MANUAL
        val options = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, clampedIso)
            .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, clampedShutter)
            .build()
        Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(options)
        lastTelemetryIso = clampedIso
        lastTelemetryShutterNs = clampedShutter
        onExposureTelemetry(
            ExposureTelemetry(
                iso = clampedIso,
                shutterNs = clampedShutter,
                evIndex = 0,
                evValue = 0f,
            ),
        )
    }

    fun clearManualExposure(resetEv: Boolean = true) {
        exposureMode = ExposureMode.AUTO_EV
        val camera = boundCamera ?: return
        Camera2CameraControl.from(camera.cameraControl).clearCaptureRequestOptions()
        if (resetEv) {
            currentEvIndex = 0
            camera.cameraControl.setExposureCompensationIndex(0)
        }
        onExposureTelemetry(
            ExposureTelemetry(
                iso = lastTelemetryIso,
                shutterNs = lastTelemetryShutterNs,
                evIndex = currentEvIndex,
                evValue = currentEvIndex * exposureCaps.evStep,
            ),
        )
    }

    fun setLutState(lut: ParsedCubeLut?, enabled: Boolean, intensity: Float) {
        if (lut !== lastAppliedLut) {
            lastAppliedLut = lut
            lutProcessor.updateLut(lut)
        }
        lutProcessor.setLutEnabled(enabled && lut != null)
        lutProcessor.setLutIntensity(intensity)
    }

    fun bind(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                runCatching {
                    val provider = future.get()
                    cameraProvider = provider
                    bindUseCases(lifecycleOwner, previewView, provider)
                }.onFailure { err ->
                    Log.e(TAG, "Failed to bind CameraX use cases", err)
                    onError("相机初始化失败: ${err.localizedMessage ?: "unknown"}")
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    fun switchLens(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        val provider = cameraProvider ?: return
        bindUseCases(lifecycleOwner, previewView, provider)
    }

    fun setZoomRatio(ratio: Float) {
        cancelZoomAnimation()
        val camera = boundCamera ?: return
        val clamped = ratio.coerceIn(cachedMinZoom, cachedMaxZoom)
        cachedCurrentZoom = clamped
        camera.cameraControl.setZoomRatio(clamped)
    }

    /**
     * Smoothly transitions camera zoom using a cubic ease-in-out curve on the main thread.
     * Any manual zoom call, lens switch, or new animation cancels the previous animator cleanly.
     */
    fun animateZoomTo(
        targetRatio: Float,
        durationMs: Long = 450L,
        onZoomStep: (Float) -> Unit = {},
        onFinished: () -> Unit = {},
    ) {
        val camera = boundCamera ?: run {
            onFinished()
            return
        }
        cancelZoomAnimation()
        val startZoom = camera.cameraInfo.zoomState.value?.zoomRatio ?: cachedCurrentZoom
        val endZoom = targetRatio.coerceIn(cachedMinZoom, cachedMaxZoom)
        if (kotlin.math.abs(endZoom - startZoom) < 0.05f) {
            cachedCurrentZoom = endZoom
            onZoomStep(endZoom)
            onFinished()
            return
        }

        val animator = ValueAnimator.ofFloat(startZoom, endZoom).apply {
            duration = durationMs.coerceAtLeast(150L)
            interpolator = DecelerateInterpolator(2.2f)
            addUpdateListener { va ->
                val z = (va.animatedValue as Float).coerceIn(cachedMinZoom, cachedMaxZoom)
                cachedCurrentZoom = z
                camera.cameraControl.setZoomRatio(z)
                onZoomStep(z)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (zoomAnimator === animation) zoomAnimator = null
                    if (!cancelled) onFinished()
                }
            })
        }
        zoomAnimator = animator
        animator.start()
    }

    fun cancelZoomAnimation() {
        zoomAnimator?.cancel()
        zoomAnimator = null
    }

    fun focusAt(previewView: PreviewView, x: Float, y: Float) {
        val camera = boundCamera ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        // In MANUAL exposure mode trigger AF only so tap-to-focus never overrides ISO/shutter.
        val flags = if (exposureMode == ExposureMode.MANUAL) {
            FocusMeteringAction.FLAG_AF
        } else {
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        }
        val action = FocusMeteringAction.Builder(point, flags)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        camera.cameraControl.startFocusAndMetering(action)
    }

    fun focusAtNormalized(previewView: PreviewView, normX: Float, normY: Float) {
        if (previewView.width <= 0 || previewView.height <= 0) return
        val px = normX.coerceIn(0.05f, 0.95f) * previewView.width
        val py = normY.coerceIn(0.05f, 0.95f) * previewView.height
        focusAt(previewView, px, py)
    }

    /**
     * Captures a photo directly to MediaStore when LUT is off, or captures to a temp JPEG,
     * bakes the active `.cube` LUT via Rust tetrahedral interpolation, preserves key EXIF
     * tags, and saves the graded JPEG with `_LUT` suffix.
     */
    fun capturePhoto(
        lut: ParsedCubeLut?,
        lutEnabled: Boolean,
        lutIntensity: Float,
        engine: NativeCompEngine,
        onSaved: (String, Uri?) -> Unit,
        onFailure: (String) -> Unit,
    ) {
        val capture = imageCapture ?: run {
            onFailure("快门尚未就绪")
            return
        }
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
            .format(System.currentTimeMillis())

        val shouldBakeLut = lutEnabled && lut != null && lutIntensity > 0.001f && engine.isAvailable
        if (!shouldBakeLut) {
            val contentValues = buildMediaStoreValues("RC_$timestamp", isPending = false)
            val outputOptions = ImageCapture.OutputFileOptions.Builder(
                context.contentResolver,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                contentValues,
            ).build()
            capture.takePicture(
                outputOptions,
                mainExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        onSaved("原片已保存", output.savedUri)
                    }

                    override fun onError(exception: ImageCaptureException) {
                        Log.e(TAG, "Photo capture failed", exception)
                        onFailure("拍摄失败: ${exception.localizedMessage ?: "unknown"}")
                    }
                },
            )
            return
        }

        val activeLut = lut!!
        val tempFile = File(context.cacheDir, "rc_raw_$timestamp.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()
        capture.takePicture(
            outputOptions,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    captureWorkExecutor.execute {
                        bakeAndSaveLutPhoto(
                            tempFile = tempFile,
                            displayName = "RC_${timestamp}_LUT",
                            lut = activeLut,
                            intensity = lutIntensity,
                            engine = engine,
                            onDone = { msg, savedUri -> mainExecutor.execute { onSaved(msg, savedUri) } },
                            onFail = { msg -> mainExecutor.execute { onFailure(msg) } },
                        )
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    tempFile.delete()
                    Log.e(TAG, "Photo capture (temp LUT path) failed", exception)
                    onFailure("拍摄失败: ${exception.localizedMessage ?: "unknown"}")
                }
            },
        )
    }

    private fun bakeAndSaveLutPhoto(
        tempFile: File,
        displayName: String,
        lut: ParsedCubeLut,
        intensity: Float,
        engine: NativeCompEngine,
        onDone: (String, Uri?) -> Unit,
        onFail: (String) -> Unit,
    ) {
        val t0 = SystemClock.elapsedRealtime()
        var workingBitmap: Bitmap? = null
        var insertedUri: Uri? = null
        val outTemp = File(context.cacheDir, "${displayName}.jpg")
        try {
            val exifMeta = readExifTags(tempFile)
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = true
            }
            val decoded = BitmapFactory.decodeFile(tempFile.absolutePath, opts)
                ?: error("解码临时 JPEG 失败")
            workingBitmap = if (decoded.isMutable && decoded.config == Bitmap.Config.ARGB_8888) {
                decoded
            } else {
                decoded.copy(Bitmap.Config.ARGB_8888, true).also { decoded.recycle() }
            }

            val bakedOk = engine.applyCubeLutRgba(workingBitmap, lut, intensity)
            if (!bakedOk) error("Rust LUT 烘焙返回失败")

            outTemp.outputStream().use { fos ->
                check(workingBitmap.compress(Bitmap.CompressFormat.JPEG, 95, fos)) {
                    "JPEG 编码失败"
                }
            }
            writeExifTags(outTemp, exifMeta)

            val values = buildMediaStoreValues(displayName, isPending = true)
            val uri = context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values,
            ) ?: error("创建相册文件失败")
            insertedUri = uri

            context.contentResolver.openOutputStream(uri)?.use { dst ->
                outTemp.inputStream().use { src -> src.copyTo(dst) }
                dst.flush()
            } ?: error("写入相册输出流失败")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val publishValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                context.contentResolver.update(uri, publishValues, null, null)
            }

            val elapsed = SystemClock.elapsedRealtime() - t0
            Log.i(TAG, "Baked LUT photo published to DCIM/Camera: $displayName.jpg (${workingBitmap.width}x${workingBitmap.height}, ${elapsed}ms)")
            onDone("LUT 成片已保存 · ${elapsed}ms", uri)
        } catch (t: Throwable) {
            insertedUri?.let { orphan ->
                runCatching { context.contentResolver.delete(orphan, null, null) }
            }
            Log.e(TAG, "Failed to bake LUT photo", t)
            onFail("LUT 烘焙失败: ${t.localizedMessage ?: "unknown"}")
        } finally {
            workingBitmap?.recycle()
            tempFile.delete()
            outTemp.delete()
        }
    }

    private fun buildMediaStoreValues(displayName: String, isPending: Boolean): ContentValues {
        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L
        val fileName = if (
            displayName.endsWith(".jpg", ignoreCase = true) ||
            displayName.endsWith(".jpeg", ignoreCase = true)
        ) {
            displayName
        } else {
            "$displayName.jpg"
        }
        return ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATE_TAKEN, nowMs)
            put(MediaStore.MediaColumns.DATE_ADDED, nowSec)
            put(MediaStore.MediaColumns.DATE_MODIFIED, nowSec)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Camera")
                if (isPending) {
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            }
        }
    }

    private fun readExifTags(file: File): Map<String, String> = runCatching {
        val exif = ExifInterface(file.absolutePath)
        buildMap {
            for (tag in PRESERVED_EXIF_TAGS) {
                exif.getAttribute(tag)?.let { put(tag, it) }
            }
        }
    }.getOrDefault(emptyMap())

    private fun writeExifTags(file: File, tags: Map<String, String>) {
        if (tags.isEmpty()) return
        runCatching {
            val exif = ExifInterface(file.absolutePath)
            tags.forEach { (k, v) -> exif.setAttribute(k, v) }
            exif.saveAttributes()
        }.onFailure { Log.w(TAG, "Failed to restore EXIF tags", it) }
    }

    fun release() {
        cancelZoomAnimation()
        cancelEvAnimation()
        cameraProvider?.unbindAll()
        lutProcessor.release()
        analysisExecutor.shutdown()
        captureWorkExecutor.shutdown()
    }

    private fun bindUseCases(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        provider: ProcessCameraProvider,
    ) {
        val selector = CameraSelector.Builder()
            .requireLensFacing(lensFacing)
            .build()

        // Reset manual exposure when binding or switching lenses and re-probe capabilities.
        exposureMode = ExposureMode.AUTO_EV
        currentEvIndex = 0
        lastTelemetryMs = 0L
        telemetryLoggedOnce = false

        val mainExecutor = ContextCompat.getMainExecutor(context)
        val previewBuilder = Preview.Builder()
        Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(
            object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult,
                ) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastTelemetryMs < TELEMETRY_INTERVAL_MS) return
                    lastTelemetryMs = now
                    val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
                    val shutterNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
                    lastTelemetryIso = iso
                    lastTelemetryShutterNs = shutterNs
                    val evIdx = currentEvIndex
                    val evVal = evIdx * exposureCaps.evStep
                    if (!telemetryLoggedOnce) {
                        telemetryLoggedOnce = true
                        Log.i(
                            TAG,
                            "ExposureTelemetry active: ISO=$iso shutter=${formatShutterNs(shutterNs)} (${shutterNs}ns) ev=${formatEv(evVal)}",
                        )
                    }
                    mainExecutor.execute {
                        onExposureTelemetry(
                            ExposureTelemetry(
                                iso = iso,
                                shutterNs = shutterNs,
                                evIndex = evIdx,
                                evValue = evVal,
                            ),
                        )
                    }
                }
            },
        )
        val preview = previewBuilder
            .build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }

        val analysisResolution = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(320, 240),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                )
            )
            .build()

        // ImageAnalysis intentionally stays outside the PREVIEW CameraEffect so Rust
        // analyzes raw ungraded Y-plane luminance.
        val imageAnalysis = ImageAnalysis.Builder()
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(analysisResolution)
            .build()
            .also { it.setAnalyzer(analysisExecutor, analyzer) }

        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setTargetRotation(targetRotation)
            .build()
        imageCapture = capture

        val useCaseGroup = UseCaseGroup.Builder()
            .addUseCase(preview)
            .addUseCase(imageAnalysis)
            .addUseCase(capture)
            .addEffect(lutEffect)
            .build()

        provider.unbindAll()
        val camera = provider.bindToLifecycle(
            lifecycleOwner,
            selector,
            useCaseGroup,
        )
        boundCamera = camera
        camera.cameraInfo.zoomState.observe(lifecycleOwner) { z ->
            cachedMinZoom = z.minZoomRatio
            cachedMaxZoom = z.maxZoomRatio
            cachedCurrentZoom = z.zoomRatio
            onZoomRangeReady(z.minZoomRatio, z.maxZoomRatio)
        }
        val probedCaps = probeExposureCapabilities(camera)
        exposureCaps = probedCaps
        onExposureCapabilitiesReady(probedCaps)
        onExposureTelemetry(
            ExposureTelemetry(
                iso = lastTelemetryIso,
                shutterNs = lastTelemetryShutterNs,
                evIndex = 0,
                evValue = 0f,
            ),
        )
        Log.i(
            TAG,
            "ExposureCapabilities[lens=$lensFacing]: " +
                "EV=[${probedCaps.evMinIdx}..${probedCaps.evMaxIdx}] step=${"%.3f".format(probedCaps.evStep)} " +
                "(${"%.2f".format(probedCaps.evMinValue)}..${"%+.2f".format(probedCaps.evMaxValue)}EV) " +
                "ISO=[${probedCaps.isoMin}..${probedCaps.isoMax}] " +
                "Shutter=[${formatShutterNs(probedCaps.shutterMinNs)}..${formatShutterNs(probedCaps.shutterMaxNs)}] " +
                "(${probedCaps.shutterMinNs}ns..${probedCaps.shutterMaxNs}ns) " +
                "manualSensor=${probedCaps.supportsManualSensor}",
        )
        Log.i(TAG, "CameraX bound with GLES 3.0 LutPreviewEffect (lensFacing=$lensFacing)")
    }

    private fun probeExposureCapabilities(camera: Camera): ExposureCapabilities {
        val expState = camera.cameraInfo.exposureState
        val evRange = expState.exposureCompensationRange
        val rawStep = expState.exposureCompensationStep.toFloat()
        val evStep = if (rawStep > 0.0001f && rawStep.isFinite()) rawStep else 0.5f

        val c2Info = Camera2CameraInfo.from(camera.cameraInfo)
        val isoRange = c2Info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val shutterRange = c2Info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val availCaps = c2Info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        val supportsManual = availCaps?.contains(
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR,
        ) == true

        return ExposureCapabilities(
            evMinIdx = if (expState.isExposureCompensationSupported) evRange.lower else 0,
            evMaxIdx = if (expState.isExposureCompensationSupported) evRange.upper else 0,
            evStep = evStep,
            isoMin = isoRange?.lower ?: 100,
            isoMax = isoRange?.upper ?: 3200,
            shutterMinNs = shutterRange?.lower ?: 250_000L,
            shutterMaxNs = shutterRange?.upper ?: 1_000_000_000L,
            supportsManualSensor = supportsManual,
        )
    }

    companion object {
        private const val TAG = "CameraController"
        private const val TELEMETRY_INTERVAL_MS = 180L
        private val PRESERVED_EXIF_TAGS = listOf(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_DATETIME,
            "DateTimeOriginal",
            "FNumber",
            "ExposureTime",
            "ISOSpeedRatings",
            "FocalLength",
        )
    }
}
