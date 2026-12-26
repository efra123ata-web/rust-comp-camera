package com.rustcomp.camera

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Cameraswitch
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rustcomp.camera.bridge.CompositionUiState
import com.rustcomp.camera.bridge.HistogramUiState
import com.rustcomp.camera.bridge.NativeCompEngine
import com.rustcomp.camera.bridge.ParsedCubeLut
import com.rustcomp.camera.bridge.ProposalStyle
import com.rustcomp.camera.camera.CameraAnalyzer
import com.rustcomp.camera.camera.CameraController
import com.rustcomp.camera.camera.DeviceOrientation
import com.rustcomp.camera.camera.ExposureCapabilities
import com.rustcomp.camera.camera.ExposureMode
import com.rustcomp.camera.camera.ExposureTelemetry
import com.rustcomp.camera.camera.ImuPoseTracker
import com.rustcomp.camera.camera.evIndexForValue
import com.rustcomp.camera.camera.formatEv
import com.rustcomp.camera.camera.formatShutterNs
import com.rustcomp.camera.camera.nearestStandardIso
import com.rustcomp.camera.camera.nearestStandardShutterNs
import com.rustcomp.camera.camera.previewToUpright
import com.rustcomp.camera.director.CompositionDirectorStateMachine
import com.rustcomp.camera.director.DirectorStage
import com.rustcomp.camera.director.DirectorUiState
import com.rustcomp.camera.director.SubjectDetector
import com.rustcomp.camera.director.TasteProfileStore
import com.rustcomp.camera.hud.DirectorHudOverlay
import com.rustcomp.camera.hud.HistogramFloatingCard
import com.rustcomp.camera.hud.ProExposurePanel
import com.rustcomp.camera.hud.VlmConfigDialog
import com.rustcomp.camera.hud.VlmLoadingCapsule
import com.rustcomp.camera.hud.VlmScriptPanel
import com.rustcomp.camera.lut.CubeLutManager
import com.rustcomp.camera.lut.LutPresetItem
import com.rustcomp.camera.ui.components.FilmEmulsionPicker
import com.rustcomp.camera.ui.components.FocusReticleOverlay
import com.rustcomp.camera.ui.components.LatestPhotoThumbnail
import com.rustcomp.camera.ui.components.MechanicalShutterButton
import com.rustcomp.camera.ui.components.OpticsStatusBanner
import com.rustcomp.camera.ui.components.RuleOfThirdsGridOverlay
import com.rustcomp.camera.ui.components.shortPresetTitle
import com.rustcomp.camera.ui.theme.OpticsColorScheme
import com.rustcomp.camera.ui.theme.OpticsColors
import com.rustcomp.camera.ui.theme.tabularMonoStyle
import com.rustcomp.camera.vlm.VlmAnalysisResult
import com.rustcomp.camera.vlm.VlmConfig
import com.rustcomp.camera.vlm.VlmConfigStore
import com.rustcomp.camera.vlm.VlmDirective
import com.rustcomp.camera.vlm.VlmDirectorClient
import com.rustcomp.camera.vlm.VlmScriptCard
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Single-slot mutually exclusive instrument drawer inside the bottom obsidian deck. */
private enum class ActiveBottomPanel {
    NONE,
    STYLE,
    LUT,
    PRO,
    VLM,
}

class MainActivity : ComponentActivity() {

    private lateinit var engine: NativeCompEngine
    private lateinit var imuTracker: ImuPoseTracker
    private lateinit var lutManager: CubeLutManager
    private lateinit var subjectDetector: SubjectDetector
    private lateinit var tasteStore: TasteProfileStore
    private lateinit var vlmConfigStore: VlmConfigStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        engine = NativeCompEngine()
        imuTracker = ImuPoseTracker(this)
        lutManager = CubeLutManager(this, engine)
        subjectDetector = SubjectDetector()
        tasteStore = TasteProfileStore(this, engine).apply { loadAndSync() }
        vlmConfigStore = VlmConfigStore(this)

        setContent {
            MaterialTheme(colorScheme = OpticsColorScheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = OpticsColors.ObsidianBg) {
                    CameraScreen(
                        engine = engine,
                        imuTracker = imuTracker,
                        lutManager = lutManager,
                        subjectDetector = subjectDetector,
                        tasteStore = tasteStore,
                        vlmConfigStore = vlmConfigStore,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        imuTracker.start()
    }

    override fun onPause() {
        imuTracker.stop()
        super.onPause()
    }

    override fun onDestroy() {
        subjectDetector.close()
        engine.close()
        super.onDestroy()
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun CameraScreen(
    engine: NativeCompEngine,
    imuTracker: ImuPoseTracker,
    lutManager: CubeLutManager,
    subjectDetector: SubjectDetector,
    tasteStore: TasteProfileStore,
    vlmConfigStore: VlmConfigStore,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    // Composition & viewfinder state
    var proposalStyle by remember { mutableStateOf(ProposalStyle.RULE_OF_THIRDS) }
    var aiDirectorEnabled by remember { mutableStateOf(true) }
    var autoZoomEnabled by remember { mutableStateOf(true) }
    var autoToneEvEnabled by remember { mutableStateOf(true) }
    var deviceOrientation by remember { mutableStateOf(DeviceOrientation.PORTRAIT) }
    val uiRotDeg by animateFloatAsState(
        targetValue = deviceOrientation.uiRotationDeg,
        animationSpec = tween(durationMillis = 220),
        label = "deckUiRot",
    )
    var showGrid by remember { mutableStateOf(true) }
    var directorState by remember { mutableStateOf(DirectorUiState()) }
    var legacyHudState by remember { mutableStateOf(CompositionUiState(nativeLoaded = engine.isAvailable)) }

    // Aesthetic taste memory
    var tasteSamples by remember { mutableIntStateOf(tasteStore.sampleCount) }
    var tasteWeightsSnapshot by remember { mutableStateOf(tasteStore.weights.copyOf()) }
    var showTasteDialog by remember { mutableStateOf(false) }

    // Film emulsion 3D LUT library
    var lutPresets by remember { mutableStateOf<List<LutPresetItem>>(emptyList()) }
    var selectedLutItem by remember { mutableStateOf<LutPresetItem?>(null) }
    var activeLut by remember { mutableStateOf<ParsedCubeLut?>(null) }
    var lutIntensity by remember { mutableFloatStateOf(lutManager.getSavedIntensity()) }
    var pendingDeletePreset by remember { mutableStateOf<LutPresetItem?>(null) }
    val lutEnabled = selectedLutItem != null && activeLut != null

    // Camera2 manual exposure + live histogram (default hidden for calm framing)
    var exposureCaps by remember { mutableStateOf(ExposureCapabilities()) }
    var exposureTelemetry by remember { mutableStateOf(ExposureTelemetry()) }
    var exposureMode by remember { mutableStateOf(ExposureMode.AUTO_EV) }
    var evIndex by remember { mutableIntStateOf(0) }
    var manualIso by remember { mutableIntStateOf(100) }
    var manualShutterNs by remember { mutableLongStateOf(8_000_000L) }
    var showHistogram by remember { mutableStateOf(false) }
    var histogramState by remember { mutableStateOf<HistogramUiState?>(null) }

    // VLM creative director (zero-barrier local offline when no API key is set)
    var vlmConfig by remember { mutableStateOf(vlmConfigStore.load()) }
    var vlmLoading by remember { mutableStateOf(false) }
    var vlmResult by remember { mutableStateOf<VlmAnalysisResult?>(null) }
    var selectedVlmScriptIdx by remember { mutableIntStateOf(0) }
    var showVlmConfigDialog by remember { mutableStateOf(false) }

    // Precision Optics deck & tactile feedback state
    var activePanel by remember { mutableStateOf(ActiveBottomPanel.NONE) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var minZoom by remember { mutableFloatStateOf(1f) }
    var maxZoom by remember { mutableFloatStateOf(4f) }
    var selectedZoom by remember { mutableFloatStateOf(1f) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    var focusTapSeq by remember { mutableLongStateOf(0L) }
    var focusTapX by remember { mutableFloatStateOf(0.5f) }
    var focusTapY by remember { mutableFloatStateOf(0.5f) }

    var latestPhotoUri by remember { mutableStateOf<Uri?>(null) }
    var thumbRefreshSeq by remember { mutableIntStateOf(0) }

    val shutterFlashAlpha = remember { Animatable(0f) }

    var statusBannerText by remember { mutableStateOf<String?>(null) }
    var statusBannerError by remember { mutableStateOf(false) }
    var statusBannerSeq by remember { mutableIntStateOf(0) }

    fun showBanner(message: String, isError: Boolean = false) {
        statusBannerText = message
        statusBannerError = isError
        statusBannerSeq += 1
    }

    LaunchedEffect(statusBannerSeq) {
        if (statusBannerSeq <= 0) return@LaunchedEffect
        delay(2200L)
        statusBannerText = null
    }

    val directorMachine = remember {
        CompositionDirectorStateMachine(
            onResetMotionAccumulator = { imuTracker.resetMotionAccumulator() },
        )
    }

    fun togglePanel(target: ActiveBottomPanel) {
        activePanel = if (activePanel == target) ActiveBottomPanel.NONE else target
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted -> hasPermission = granted }

    val lutPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val imported = lutManager.importAndPersistFromUri(uri)
                if (imported != null) {
                    val (item, parsed) = imported
                    lutPresets = lutManager.listPresets()
                    selectedLutItem = item
                    activeLut = parsed
                    activePanel = ActiveBottomPanel.LUT
                    lutManager.savePreferences(item.id, lutIntensity)
                    showBanner("已导入胶片 · ${item.name} (${parsed.size}³)")
                } else {
                    showBanner("LUT 解析失败（确认是否为 3D .cube）", isError = true)
                }
            }
        }
    }

    val cameraController = remember {
        lateinit var controllerRef: CameraController
        val analyzer = CameraAnalyzer(
            engine = engine,
            imuTracker = imuTracker,
            subjectDetector = subjectDetector,
            directorStateMachine = directorMachine,
            proposalStyleProvider = { proposalStyle },
            aiDirectorEnabledProvider = { aiDirectorEnabled },
            autoZoomEnabledProvider = { autoZoomEnabled },
            autoToneEvEnabledProvider = { autoToneEvEnabled },
            currentZoomProvider = { controllerRef.currentZoomRatio() },
            zoomRangeProvider = { controllerRef.zoomRange() },
            isFrontCameraProvider = { controllerRef.isFrontCamera() },
            onOrientationChanged = { ori ->
                ContextCompat.getMainExecutor(context).execute { deviceOrientation = ori }
            },
            onDirectorResult = { state ->
                directorState = state
                selectedZoom = state.currentZoom
            },
            onLegacyResult = { state -> legacyHudState = state },
            histogramEnabledProvider = { showHistogram },
            onHistogramResult = { hist -> histogramState = hist },
        )
        controllerRef = CameraController(
            context = context,
            analyzer = analyzer,
            onZoomRangeReady = { minZ, maxZ ->
                minZoom = minZ
                maxZoom = maxZ
            },
            onExposureCapabilitiesReady = { caps ->
                exposureCaps = caps
                exposureMode = ExposureMode.AUTO_EV
                evIndex = 0
                manualIso = nearestStandardIso(exposureTelemetry.iso, caps)
                manualShutterNs = nearestStandardShutterNs(exposureTelemetry.shutterNs, caps)
            },
            onExposureTelemetry = { tel -> exposureTelemetry = tel },
            onError = { msg -> showBanner(msg, isError = true) },
        )
        controllerRef
    }

    fun runOfflineVlmDemo() {
        showVlmConfigDialog = false
        showSettingsSheet = false
        val (zMin, zMax) = cameraController.zoomRange()
        vlmResult = VlmDirectorClient.generateOfflineDemoAnalysis(
            plan = directorState.plan,
            hist = histogramState,
            comp = if (aiDirectorEnabled) directorState.compState else legacyHudState,
            currentZoom = cameraController.currentZoomRatio(),
            minZoom = zMin,
            maxZoom = zMax,
            modelName = vlmConfig.model,
        )
        selectedVlmScriptIdx = 0
        activePanel = ActiveBottomPanel.VLM
    }

    fun triggerVlmAnalysis() {
        if (vlmLoading) return
        // Zero-barrier UX: run enhanced local offline scripts immediately if no cloud key is configured.
        if (!vlmConfig.isConfigured) {
            runOfflineVlmDemo()
            showBanner("离线灵感剧本已生成（长按灵感配置云端模型）")
            return
        }
        val frameBitmap = previewViewRef?.bitmap
        if (frameBitmap == null) {
            showBanner("取景画面尚未就绪", isError = true)
            return
        }
        activePanel = ActiveBottomPanel.VLM
        vlmLoading = true
        vlmResult = null
        val (zMin, zMax) = cameraController.zoomRange()
        val curZoom = cameraController.currentZoomRatio()
        val roll = directorState.plan?.fusedRollDeg ?: legacyHudState.fusedRollDeg
        val curLut = if (lutEnabled) selectedLutItem?.name else null
        scope.launch {
            val res = try {
                VlmDirectorClient.analyzeFrame(
                    bitmap = frameBitmap,
                    config = vlmConfig,
                    currentZoom = curZoom,
                    minZoom = zMin,
                    maxZoom = zMax,
                    rollDeg = roll,
                    currentLutName = curLut,
                )
            } finally {
                frameBitmap.recycle()
            }
            vlmLoading = false
            res.onSuccess { analysis ->
                vlmResult = analysis
                selectedVlmScriptIdx = 0
                activePanel = ActiveBottomPanel.VLM
            }.onFailure { err ->
                if (activePanel == ActiveBottomPanel.VLM) activePanel = ActiveBottomPanel.NONE
                showBanner("VLM 请求失败: ${err.localizedMessage ?: "网络异常"}", isError = true)
            }
        }
    }

    fun adoptVlmScript(card: VlmScriptCard) {
        val targetStyle = ProposalStyle.entries.firstOrNull { it.nativeValue == card.styleId }
            ?: proposalStyle
        proposalStyle = targetStyle
        aiDirectorEnabled = true

        val targetEvIdx = evIndexForValue(card.recommendedEv, exposureCaps)
        exposureMode = ExposureMode.AUTO_EV
        evIndex = targetEvIdx
        cameraController.setExposureCompensationIndex(targetEvIdx)

        val recName = card.recommendedLutName.trim()
        val matchedLut = lutPresets.firstOrNull { it.name == recName }
            ?: lutPresets.firstOrNull {
                recName.isNotEmpty() && (it.name.contains(recName) || recName.contains(it.name.substringAfter('·')))
            }
        if (matchedLut != null) {
            scope.launch {
                val parsed = lutManager.loadPreset(matchedLut)
                if (parsed != null) {
                    selectedLutItem = matchedLut
                    activeLut = parsed
                    lutManager.savePreferences(matchedLut.id, lutIntensity)
                }
            }
        }

        engine.resetDirector()
        directorMachine.applyVlmDirective(
            VlmDirective(
                title = card.title,
                steps = card.steps,
                targetAimX = card.targetAimX,
                targetAimY = card.targetAimY,
                recommendedZoom = card.recommendedZoom,
            ),
        )
        vlmResult = null
        activePanel = ActiveBottomPanel.NONE
        showBanner("已载入剧本 · ${card.title}")
    }

    LaunchedEffect(activeLut, lutEnabled, lutIntensity) {
        cameraController.setLutState(
            lut = activeLut,
            enabled = lutEnabled,
            intensity = lutIntensity,
        )
    }

    LaunchedEffect(selectedLutItem, lutEnabled) {
        val isMono = lutEnabled && selectedLutItem?.let {
            it.id.contains("bw", ignoreCase = true) ||
                it.id.contains("mono", ignoreCase = true) ||
                it.name.contains("黑白")
        } == true
        engine.setMonochromeLut(isMono)
    }

    LaunchedEffect(deviceOrientation) {
        cameraController.setTargetRotation(deviceOrientation.surfaceRotation)
    }

    LaunchedEffect(directorState.evRequestId) {
        val reqId = directorState.evRequestId
        if (reqId <= 0L || !autoToneEvEnabled || exposureMode != ExposureMode.AUTO_EV) return@LaunchedEffect
        val targetEv = directorState.targetEvDelta
        val targetIdx = evIndexForValue(targetEv, exposureCaps)
        cameraController.animateEvTo(targetIdx) { idx -> evIndex = idx }
        showBanner("自动影调 · ${formatEv(targetEv)}")
    }

    LaunchedEffect(directorState.hapticSeq) {
        if (directorState.hapticSeq > 0L) {
            val code = if (directorState.hapticConfirm) {
                HapticFeedbackConstants.LONG_PRESS
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }
            view.performHapticFeedback(code)
        }
    }

    LaunchedEffect(directorState.zoomRequestId) {
        val reqId = directorState.zoomRequestId
        if (reqId <= 0L) return@LaunchedEffect
        val target = directorState.targetZoom
        val fx = directorState.zoomFocusX
        val fy = directorState.zoomFocusY
        cameraController.animateZoomTo(
            targetRatio = target,
            durationMs = 450L,
            onZoomStep = { z -> selectedZoom = z },
            onFinished = {
                scope.launch {
                    delay(300L)
                    previewViewRef?.let { pv -> cameraController.focusAtNormalized(pv, fx, fy) }
                    directorMachine.onAutoZoomFinished()
                }
            },
        )
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
        val items = lutManager.listPresets()
        lutPresets = items
        val savedId = lutManager.getSavedSelectedLutId()
        if (savedId != null && engine.isAvailable) {
            val savedItem = items.firstOrNull { it.id == savedId }
            if (savedItem != null) {
                val parsed = lutManager.loadPreset(savedItem)
                if (parsed != null) {
                    selectedLutItem = savedItem
                    activeLut = parsed
                }
            } else {
                lutManager.savePreferences(null, lutIntensity)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { cameraController.release() }
    }

    // Grouped Obsidian Settings Sheet
    if (showSettingsSheet) {
        CameraSettingsSheet(
            aiDirectorEnabled = aiDirectorEnabled,
            autoZoomEnabled = autoZoomEnabled,
            autoToneEvEnabled = autoToneEvEnabled,
            showGrid = showGrid,
            showHistogram = showHistogram,
            vlmConfig = vlmConfig,
            tasteSamples = tasteSamples,
            onToggleAiDirector = { enabled ->
                aiDirectorEnabled = enabled
                if (enabled) {
                    engine.resetDirector()
                    directorMachine.reset()
                }
            },
            onToggleAutoZoom = { autoZoomEnabled = it },
            onToggleAutoToneEv = { autoToneEvEnabled = it },
            onToggleGrid = { showGrid = it },
            onToggleShowInspire = { show ->
                val updated = vlmConfig.copy(showInspireInTopBar = show)
                vlmConfigStore.save(updated)
                vlmConfig = updated
            },
            onToggleHistogram = { showHistogram = it },
            onOpenTasteMemory = {
                showSettingsSheet = false
                tasteWeightsSnapshot = tasteStore.weights.copyOf()
                showTasteDialog = true
            },
            onImportLut = {
                showSettingsSheet = false
                lutPickerLauncher.launch(arrayOf("*/*"))
            },
            onOpenVlmConfig = {
                showSettingsSheet = false
                showVlmConfigDialog = true
            },
            onRunOfflineDemo = { runOfflineVlmDemo() },
            onDismiss = { showSettingsSheet = false },
        )
    }

    // Precision Taste Memory dialog
    if (showTasteDialog) {
        TasteMemoryDialog(
            sampleCount = tasteSamples,
            weights = tasteWeightsSnapshot,
            onReset = {
                tasteStore.reset()
                tasteSamples = 0
                tasteWeightsSnapshot = tasteStore.weights.copyOf()
                showBanner("已重置端侧审美记忆")
            },
            onDismiss = { showTasteDialog = false },
        )
    }

    // Custom LUT delete confirmation dialog
    pendingDeletePreset?.let { target ->
        OpticsConfirmDialog(
            title = "删除自定义胶片",
            body = "永久删除「${target.name}」吗？删除后需重新导入 .cube 文件。",
            confirmLabel = "删除",
            confirmColor = OpticsColors.LeicaRed,
            onConfirm = {
                val wasSelected = selectedLutItem?.id == target.id
                lutManager.deleteCustomPreset(target)
                lutPresets = lutManager.listPresets()
                if (wasSelected) {
                    selectedLutItem = null
                    activeLut = null
                    lutManager.savePreferences(null, lutIntensity)
                }
                pendingDeletePreset = null
                showBanner("已删除 · ${target.name}")
            },
            onDismiss = { pendingDeletePreset = null },
        )
    }

    // Cloud VLM Config Dialog (Gemini Helium/4 + China-direct presets)
    if (showVlmConfigDialog) {
        VlmConfigDialog(
            initialConfig = vlmConfig,
            onSave = { updated ->
                vlmConfigStore.save(updated)
                vlmConfig = updated
                showVlmConfigDialog = false
                showBanner("VLM 已保存 · ${updated.model}")
            },
            onRunOfflineDemo = { runOfflineVlmDemo() },
            onDismiss = { showVlmConfigDialog = false },
        )
    }

    if (!hasPermission) {
        Box(
            modifier = Modifier.fillMaxSize().background(OpticsColors.ObsidianBg),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    text = "OPTICS AI",
                    style = tabularMonoStyle(fontSize = 11.sp, color = OpticsColors.TitaniumGold, letterSpacing = 2.4.sp),
                )
                Text("需要相机权限以启用光学取景器", color = OpticsColors.PorcelainWhite, fontSize = 14.sp)
                Button(
                    onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    colors = ButtonDefaults.buttonColors(containerColor = OpticsColors.TitaniumGold, contentColor = Color.Black),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text("授予相机权限", fontWeight = FontWeight.Bold)
                }
            }
        }
        return
    }

    // === THREE-ZONE PRECISION OPTICS CHASSIS ===
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OpticsColors.ObsidianBg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        TopInstrumentBar(
            eqMm = zoomRatioToEqMm(selectedZoom),
            exposureMode = exposureMode,
            exposureTelemetry = exposureTelemetry,
            evVal = evIndex * exposureCaps.evStep,
            proActive = activePanel == ActiveBottomPanel.PRO,
            showGrid = showGrid,
            showInspire = vlmConfig.showInspireInTopBar,
            vlmActive = vlmLoading || activePanel == ActiveBottomPanel.VLM || directorState.activeVlmTitle != null,
            settingsOpen = showSettingsSheet,
            uiRotDeg = uiRotDeg,
            onTogglePro = { togglePanel(ActiveBottomPanel.PRO) },
            onToggleGrid = { showGrid = !showGrid },
            onClickInspire = { triggerVlmAnalysis() },
            onLongClickInspire = { showVlmConfigDialog = true },
            onOpenSettings = { showSettingsSheet = true },
        )

        ViewfinderSection(
            modifier = Modifier.fillMaxWidth().weight(1f),
            lifecycleOwner = lifecycleOwner,
            cameraController = cameraController,
            engine = engine,
            aiDirectorEnabled = aiDirectorEnabled,
            showGrid = showGrid,
            showHistogram = showHistogram,
            directorState = directorState,
            histogramState = histogramState,
            exposureTelemetry = exposureTelemetry,
            exposureMode = exposureMode,
            focusTapSeq = focusTapSeq,
            focusTapX = focusTapX,
            focusTapY = focusTapY,
            shutterFlashAlpha = shutterFlashAlpha.value,
            statusBannerText = statusBannerText,
            statusBannerError = statusBannerError,
            hasOpenPanel = activePanel != ActiveBottomPanel.NONE,
            onPreviewReady = { previewViewRef = it },
            onDismissPanel = { activePanel = ActiveBottomPanel.NONE },
            onTapFocus = { nx, ny, px, py, pv ->
                focusTapX = nx
                focusTapY = ny
                focusTapSeq += 1L
                cameraController.focusAt(pv, px, py)
                if (aiDirectorEnabled) {
                    val (ux, uy) = previewToUpright(nx, ny, deviceOrientation)
                    subjectDetector.lockAtNormalizedPoint(ux, uy)
                    engine.resetDirector()
                    directorMachine.reset()
                }
            },
            onSkipDistance = {
                val count = tasteStore.recordFeedback(
                    signal = -0.55f,
                    useCurrentViewport = false,
                    currentZoom = cameraController.currentZoomRatio(),
                )
                tasteSamples = count
                tasteWeightsSnapshot = tasteStore.weights.copyOf()
                directorMachine.skipDistance()
            },
            onResetDirector = {
                subjectDetector.clearLock()
                directorMachine.clearVlmDirective()
                engine.resetDirector()
                directorMachine.reset()
            },
            onClearVlmDirective = {
                directorMachine.clearVlmDirective()
                engine.resetDirector()
                directorMachine.reset()
            },
        )

        BottomControlDeck(
            activePanel = activePanel,
            minZoom = minZoom,
            maxZoom = maxZoom,
            selectedZoom = selectedZoom,
            latestPhotoUri = latestPhotoUri,
            thumbRefreshSeq = thumbRefreshSeq,
            lutPresets = lutPresets,
            selectedLutItem = selectedLutItem,
            lutIntensity = lutIntensity,
            lutEnabled = lutEnabled,
            exposureMode = exposureMode,
            exposureCaps = exposureCaps,
            exposureTelemetry = exposureTelemetry,
            evIndex = evIndex,
            manualIso = manualIso,
            manualShutterNs = manualShutterNs,
            showHistogram = showHistogram,
            aiDirectorEnabled = aiDirectorEnabled,
            autoZoomEnabled = autoZoomEnabled,
            proposalStyle = proposalStyle,
            isLockedReady = aiDirectorEnabled && directorState.stage == DirectorStage.LOCKED_READY,
            vlmLoading = vlmLoading,
            vlmResult = vlmResult,
            selectedVlmScriptIdx = selectedVlmScriptIdx,
            uiRotDeg = uiRotDeg,
            onTogglePanel = { togglePanel(it) },
            onSelectZoom = { ratio ->
                selectedZoom = ratio
                cameraController.setZoomRatio(ratio)
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            },
            onSelectOriginalLut = {
                selectedLutItem = null
                activeLut = null
                lutManager.savePreferences(null, lutIntensity)
            },
            onSelectLutPreset = { preset ->
                scope.launch {
                    val loaded = lutManager.loadPreset(preset)
                    if (loaded != null) {
                        selectedLutItem = preset
                        activeLut = loaded
                        lutManager.savePreferences(preset.id, lutIntensity)
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    } else {
                        showBanner("无法载入「${preset.name}」", isError = true)
                    }
                }
            },
            onLongClickLutPreset = { preset ->
                if (preset.isCustom) pendingDeletePreset = preset
                else showBanner("内置胶片预设不可删除")
            },
            onImportLut = { lutPickerLauncher.launch(arrayOf("*/*")) },
            onIntensityChange = { lutIntensity = it },
            onIntensityFinished = { lutManager.savePreferences(selectedLutItem?.id, lutIntensity) },
            onSelectExposureMode = { nextMode ->
                if (nextMode == ExposureMode.MANUAL) {
                    val iso = nearestStandardIso(exposureTelemetry.iso, exposureCaps)
                    val shutter = nearestStandardShutterNs(exposureTelemetry.shutterNs, exposureCaps)
                    manualIso = iso
                    manualShutterNs = shutter
                    exposureMode = ExposureMode.MANUAL
                    cameraController.setManualExposure(iso, shutter)
                } else {
                    exposureMode = ExposureMode.AUTO_EV
                    cameraController.clearManualExposure(resetEv = false)
                    cameraController.setExposureCompensationIndex(evIndex)
                }
            },
            onToggleHistogram = { showHistogram = !showHistogram },
            onResetExposure = {
                exposureMode = ExposureMode.AUTO_EV
                evIndex = 0
                cameraController.clearManualExposure(resetEv = true)
            },
            onEvIndexChange = { idx ->
                evIndex = idx
                cameraController.setExposureCompensationIndex(idx)
            },
            onSelectManualIso = { iso ->
                manualIso = iso
                exposureMode = ExposureMode.MANUAL
                cameraController.setManualExposure(iso, manualShutterNs)
            },
            onSelectManualShutter = { shutterNs ->
                manualShutterNs = shutterNs
                exposureMode = ExposureMode.MANUAL
                cameraController.setManualExposure(manualIso, shutterNs)
            },
            onToggleAiDirector = { enabled ->
                aiDirectorEnabled = enabled
                if (enabled) {
                    engine.resetDirector()
                    directorMachine.reset()
                }
            },
            onToggleAutoZoom = { autoZoomEnabled = it },
            onSelectStyle = { style ->
                proposalStyle = style
                aiDirectorEnabled = true
                engine.resetDirector()
                directorMachine.reset()
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            },
            onSelectVlmScriptIdx = { selectedVlmScriptIdx = it },
            onAdoptVlmScript = { adoptVlmScript(it) },
            onRetryVlm = {
                if (vlmResult?.isOfflineDemo == true) runOfflineVlmDemo() else triggerVlmAnalysis()
            },
            onOpenVlmSettings = { showVlmConfigDialog = true },
            onDismissVlm = {
                vlmResult = null
                activePanel = ActiveBottomPanel.NONE
            },
            onCaptureClick = {
                val shotZoom = cameraController.currentZoomRatio()
                scope.launch {
                    shutterFlashAlpha.snapTo(0.88f)
                    delay(55L)
                    shutterFlashAlpha.animateTo(0f, tween(90))
                }
                cameraController.capturePhoto(
                    lut = activeLut,
                    lutEnabled = lutEnabled,
                    lutIntensity = lutIntensity,
                    engine = engine,
                    onSaved = { msg, savedUri ->
                        if (savedUri != null) latestPhotoUri = savedUri
                        thumbRefreshSeq += 1
                        val count = tasteStore.recordFeedback(
                            signal = 1.0f,
                            useCurrentViewport = true,
                            currentZoom = shotZoom,
                        )
                        tasteSamples = count
                        tasteWeightsSnapshot = tasteStore.weights.copyOf()
                        showBanner(msg)
                        directorMachine.clearVlmDirective()
                        directorMachine.reset()
                    },
                    onFailure = { msg -> showBanner(msg, isError = true) },
                )
            },
            onSwitchLens = {
                val pv = previewViewRef ?: return@BottomControlDeck
                subjectDetector.clearLock()
                directorMachine.clearVlmDirective()
                engine.resetStabilizer()
                engine.resetDirector()
                directorMachine.reset()
                exposureMode = ExposureMode.AUTO_EV
                evIndex = 0
                cameraController.switchLens(lifecycleOwner, pv)
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopInstrumentBar(
    eqMm: Int,
    exposureMode: ExposureMode,
    exposureTelemetry: ExposureTelemetry,
    evVal: Float,
    proActive: Boolean,
    showGrid: Boolean,
    showInspire: Boolean,
    vlmActive: Boolean,
    settingsOpen: Boolean,
    uiRotDeg: Float,
    onTogglePro: () -> Unit,
    onToggleGrid: () -> Unit,
    onClickInspire: () -> Unit,
    onLongClickInspire: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onTogglePro)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            if (exposureMode == ExposureMode.MANUAL) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(OpticsColors.TitaniumGold)
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                ) {
                    Text("M", style = tabularMonoStyle(fontSize = 8.5.sp, color = Color.Black, fontWeight = FontWeight.Bold))
                }
            }
            Text(
                text = "${eqMm}mm",
                style = tabularMonoStyle(
                    fontSize = 11.sp,
                    color = if (proActive) OpticsColors.TitaniumGold else OpticsColors.PorcelainWhite,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            Text(
                text = "ISO ${if (exposureTelemetry.iso > 0) exposureTelemetry.iso else "--"}",
                style = tabularMonoStyle(fontSize = 10.sp, color = OpticsColors.GraphiteText),
            )
            Text(
                text = formatShutterNs(exposureTelemetry.shutterNs),
                style = tabularMonoStyle(fontSize = 10.sp, color = OpticsColors.GraphiteText),
            )
            if (exposureMode == ExposureMode.AUTO_EV) {
                Text(
                    text = formatEv(evVal),
                    style = tabularMonoStyle(
                        fontSize = 10.sp,
                        color = if (abs(evVal) >= 0.05f) OpticsColors.TitaniumGold else OpticsColors.GraphiteText,
                    ),
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TopLinearIconButton(Icons.Outlined.GridOn, "Toggle grid", showGrid, uiRotDeg, onToggleGrid)
            if (showInspire) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .graphicsLayer { rotationZ = uiRotDeg }
                        .combinedClickable(onClick = onClickInspire, onLongClick = onLongClickInspire),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = "Creative inspiration",
                        tint = if (vlmActive) OpticsColors.TitaniumGold else OpticsColors.PorcelainWhite.copy(alpha = 0.85f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            TopLinearIconButton(Icons.Outlined.Settings, "Camera settings", settingsOpen, uiRotDeg, onOpenSettings)
        }
    }
}

@Composable
private fun ViewfinderSection(
    modifier: Modifier,
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    cameraController: CameraController,
    engine: NativeCompEngine,
    aiDirectorEnabled: Boolean,
    showGrid: Boolean,
    showHistogram: Boolean,
    directorState: DirectorUiState,
    histogramState: HistogramUiState?,
    exposureTelemetry: ExposureTelemetry,
    exposureMode: ExposureMode,
    focusTapSeq: Long,
    focusTapX: Float,
    focusTapY: Float,
    shutterFlashAlpha: Float,
    statusBannerText: String?,
    statusBannerError: Boolean,
    hasOpenPanel: Boolean,
    onPreviewReady: (PreviewView) -> Unit,
    onDismissPanel: () -> Unit,
    onTapFocus: (Float, Float, Float, Float, PreviewView) -> Unit,
    onSkipDistance: () -> Unit,
    onResetDirector: () -> Unit,
    onClearVlmDirective: () -> Unit,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .padding(horizontal = 2.dp)
                .clip(RoundedCornerShape(8.dp))
                .border(0.5.dp, OpticsColors.HairlineSubtle, RoundedCornerShape(8.dp))
                .background(Color.Black),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        implementationMode = PreviewView.ImplementationMode.PERFORMANCE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        setOnTouchListener { v, event ->
                            if (event.action == MotionEvent.ACTION_UP && width > 0 && height > 0) {
                                if (hasOpenPanel) {
                                    onDismissPanel()
                                } else {
                                    val nx = (event.x / width).coerceIn(0f, 1f)
                                    val ny = (event.y / height).coerceIn(0f, 1f)
                                    onTapFocus(nx, ny, event.x, event.y, this)
                                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                v.performClick()
                            }
                            true
                        }
                        onPreviewReady(this)
                        cameraController.bind(lifecycleOwner, this)
                    }
                },
            )

            if (showGrid) RuleOfThirdsGridOverlay()

            if (aiDirectorEnabled && engine.isAvailable) {
                DirectorHudOverlay(
                    state = directorState,
                    activeLutName = null,
                    onSkipDistance = onSkipDistance,
                    onResetDirector = onResetDirector,
                    onClearVlmDirective = onClearVlmDirective,
                )
            } else if (!engine.isAvailable) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xC708090B))
                        .border(0.5.dp, OpticsColors.TitaniumGold, RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("未加载 libcomp_core.so", color = OpticsColors.TitaniumGold, fontSize = 10.sp)
                }
            }

            if (showHistogram && engine.isAvailable) {
                HistogramFloatingCard(
                    histogram = histogramState,
                    telemetry = exposureTelemetry,
                    exposureMode = exposureMode,
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 40.dp, end = 10.dp),
                )
            }

            FocusReticleOverlay(tapSeq = focusTapSeq, normX = focusTapX, normY = focusTapY)

            if (shutterFlashAlpha > 0.01f) {
                Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = shutterFlashAlpha)))
            }

            OpticsStatusBanner(
                message = statusBannerText,
                isError = statusBannerError,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = if (aiDirectorEnabled) 40.dp else 12.dp),
            )
        }
    }
}

@Composable
private fun BottomControlDeck(
    activePanel: ActiveBottomPanel,
    minZoom: Float,
    maxZoom: Float,
    selectedZoom: Float,
    latestPhotoUri: Uri?,
    thumbRefreshSeq: Int,
    lutPresets: List<LutPresetItem>,
    selectedLutItem: LutPresetItem?,
    lutIntensity: Float,
    lutEnabled: Boolean,
    exposureMode: ExposureMode,
    exposureCaps: ExposureCapabilities,
    exposureTelemetry: ExposureTelemetry,
    evIndex: Int,
    manualIso: Int,
    manualShutterNs: Long,
    showHistogram: Boolean,
    aiDirectorEnabled: Boolean,
    autoZoomEnabled: Boolean,
    proposalStyle: ProposalStyle,
    isLockedReady: Boolean,
    vlmLoading: Boolean,
    vlmResult: VlmAnalysisResult?,
    selectedVlmScriptIdx: Int,
    uiRotDeg: Float,
    onTogglePanel: (ActiveBottomPanel) -> Unit,
    onSelectZoom: (Float) -> Unit,
    onSelectOriginalLut: () -> Unit,
    onSelectLutPreset: (LutPresetItem) -> Unit,
    onLongClickLutPreset: (LutPresetItem) -> Unit,
    onImportLut: () -> Unit,
    onIntensityChange: (Float) -> Unit,
    onIntensityFinished: () -> Unit,
    onSelectExposureMode: (ExposureMode) -> Unit,
    onToggleHistogram: () -> Unit,
    onResetExposure: () -> Unit,
    onEvIndexChange: (Int) -> Unit,
    onSelectManualIso: (Int) -> Unit,
    onSelectManualShutter: (Long) -> Unit,
    onToggleAiDirector: (Boolean) -> Unit,
    onToggleAutoZoom: (Boolean) -> Unit,
    onSelectStyle: (ProposalStyle) -> Unit,
    onSelectVlmScriptIdx: (Int) -> Unit,
    onAdoptVlmScript: (VlmScriptCard) -> Unit,
    onRetryVlm: () -> Unit,
    onOpenVlmSettings: () -> Unit,
    onDismissVlm: () -> Unit,
    onCaptureClick: () -> Unit,
    onSwitchLens: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().background(OpticsColors.ObsidianBg),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedVisibility(
            visible = activePanel != ActiveBottomPanel.NONE,
            enter = fadeIn(tween(150)) + expandVertically(tween(200)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(180)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(color = OpticsColors.HairlineBorder, thickness = 0.5.dp)
                when (activePanel) {
                    ActiveBottomPanel.LUT -> FilmEmulsionPicker(
                        presets = lutPresets,
                        selectedPreset = selectedLutItem,
                        intensity = lutIntensity,
                        lutEnabled = lutEnabled,
                        onSelectOriginal = onSelectOriginalLut,
                        onSelectPreset = onSelectLutPreset,
                        onLongClickPreset = onLongClickLutPreset,
                        onImportClick = onImportLut,
                        onIntensityChange = onIntensityChange,
                        onIntensityChangeFinished = onIntensityFinished,
                    )

                    ActiveBottomPanel.PRO -> ProExposurePanel(
                        mode = exposureMode,
                        caps = exposureCaps,
                        telemetry = exposureTelemetry,
                        evIndex = evIndex,
                        manualIso = manualIso,
                        manualShutterNs = manualShutterNs,
                        showHistogram = showHistogram,
                        onSelectMode = onSelectExposureMode,
                        onToggleHistogram = onToggleHistogram,
                        onResetExposure = onResetExposure,
                        onEvIndexChange = onEvIndexChange,
                        onSelectManualIso = onSelectManualIso,
                        onSelectManualShutter = onSelectManualShutter,
                    )

                    ActiveBottomPanel.STYLE -> StyleDeckPanel(
                        aiDirectorEnabled = aiDirectorEnabled,
                        autoZoomEnabled = autoZoomEnabled,
                        selectedStyle = proposalStyle,
                        onToggleAiDirector = onToggleAiDirector,
                        onToggleAutoZoom = onToggleAutoZoom,
                        onSelectStyle = onSelectStyle,
                    )

                    ActiveBottomPanel.VLM -> Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(OpticsColors.DeckSurface)
                            .padding(vertical = if (vlmLoading) 18.dp else 0.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            vlmLoading -> VlmLoadingCapsule()
                            vlmResult != null -> VlmScriptPanel(
                                result = vlmResult,
                                selectedIndex = selectedVlmScriptIdx,
                                onSelectIndex = onSelectVlmScriptIdx,
                                onAdopt = onAdoptVlmScript,
                                onRetry = onRetryVlm,
                                onOpenSettings = onOpenVlmSettings,
                                onDismiss = onDismissVlm,
                            )
                        }
                    }

                    ActiveBottomPanel.NONE -> Unit
                }
                HorizontalDivider(color = OpticsColors.HairlineSubtle, thickness = 0.5.dp)
            }
        }

        val focalStops = remember(minZoom, maxZoom) {
            buildList {
                if (minZoom < 0.85f) add(minZoom to 13)
                add(1.0f to 24)
                if (maxZoom >= 2.0f) add(2.0f to 48)
                if (maxZoom >= 3.0f) add(3.0f to 70)
                if (maxZoom >= 5.0f) add(5.0f to 120)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            focalStops.forEach { (ratio, mm) ->
                val isSel = abs(selectedZoom - ratio) < 0.28f
                Column(
                    modifier = Modifier
                        .clickable { onSelectZoom(ratio) }
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                        .graphicsLayer { rotationZ = uiRotDeg },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = if (isSel) "${mm}mm" else "$mm",
                        style = tabularMonoStyle(
                            fontSize = if (isSel) 11.5.sp else 10.5.sp,
                            color = if (isSel) OpticsColors.TitaniumGold else OpticsColors.GraphiteText,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                        ),
                    )
                    Box(
                        modifier = Modifier
                            .size(width = if (isSel) 12.dp else 3.dp, height = 2.dp)
                            .background(if (isSel) OpticsColors.LeicaRed else Color.Transparent, RoundedCornerShape(1.dp)),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 22.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.Start),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LatestPhotoThumbnail(
                    latestUri = latestPhotoUri,
                    refreshSeq = thumbRefreshSeq,
                    modifier = Modifier.graphicsLayer { rotationZ = uiRotDeg },
                )
                val lutActive = activePanel == ActiveBottomPanel.LUT || lutEnabled
                val shortLut = selectedLutItem?.let { shortPresetTitle(it).take(5) } ?: "胶片"
                Column(
                    modifier = Modifier
                        .height(42.dp)
                        .widthIn(min = 54.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (activePanel == ActiveBottomPanel.LUT) OpticsColors.ElevatedSurface else OpticsColors.CardSurface)
                        .border(0.5.dp, if (lutActive) OpticsColors.TitaniumGold else OpticsColors.HairlineBorder, RoundedCornerShape(8.dp))
                        .clickable { onTogglePanel(ActiveBottomPanel.LUT) }
                        .padding(horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Palette,
                        contentDescription = "Film LUTs",
                        tint = if (lutActive) OpticsColors.TitaniumGold else OpticsColors.PorcelainWhite,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = shortLut,
                        color = if (lutActive) OpticsColors.TitaniumGold else OpticsColors.GraphiteText,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }

            MechanicalShutterButton(isLockedReady = isLockedReady, onClick = onCaptureClick)

            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val styleActive = activePanel == ActiveBottomPanel.STYLE || aiDirectorEnabled
                val styleShort = if (aiDirectorEnabled) proposalStyle.labelZh.take(2) else "纯拍"
                Column(
                    modifier = Modifier
                        .height(42.dp)
                        .widthIn(min = 54.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (activePanel == ActiveBottomPanel.STYLE) OpticsColors.ElevatedSurface else OpticsColors.CardSurface)
                        .border(0.5.dp, if (styleActive) OpticsColors.TitaniumGold else OpticsColors.HairlineBorder, RoundedCornerShape(8.dp))
                        .clickable { onTogglePanel(ActiveBottomPanel.STYLE) }
                        .padding(horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = styleShort,
                        color = if (styleActive) OpticsColors.TitaniumGold else OpticsColors.PorcelainWhite,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text("构图", color = OpticsColors.GraphiteText, fontSize = 8.sp)
                }

                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(OpticsColors.CardSurface)
                        .border(0.5.dp, OpticsColors.HairlineBorder, CircleShape)
                        .clickable(onClick = onSwitchLens),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Cameraswitch,
                        contentDescription = "Switch camera",
                        tint = OpticsColors.PorcelainWhite,
                        modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = uiRotDeg },
                    )
                }
            }
        }
    }
}

private fun zoomRatioToEqMm(zoom: Float): Int = when {
    zoom < 0.85f -> 13
    zoom >= 4.2f -> 120
    zoom >= 2.7f -> 70
    zoom >= 1.7f -> 48
    else -> (24f * zoom).roundToInt().coerceIn(13, 240)
}

@Composable
private fun TopLinearIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    uiRotDeg: Float,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .graphicsLayer { rotationZ = uiRotDeg }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) OpticsColors.TitaniumGold else OpticsColors.PorcelainWhite.copy(alpha = 0.85f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun StyleDeckPanel(
    aiDirectorEnabled: Boolean,
    autoZoomEnabled: Boolean,
    selectedStyle: ProposalStyle,
    onToggleAiDirector: (Boolean) -> Unit,
    onToggleAutoZoom: (Boolean) -> Unit,
    onSelectStyle: (ProposalStyle) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(OpticsColors.DeckSurface)
            .padding(vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "COMPOSITION DIRECTOR",
                style = tabularMonoStyle(fontSize = 8.5.sp, color = OpticsColors.GraphiteText, letterSpacing = 1.sp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactDeckToggle("AI 导演", aiDirectorEnabled) { onToggleAiDirector(!aiDirectorEnabled) }
                CompactDeckToggle("自动变焦", autoZoomEnabled) { onToggleAutoZoom(!autoZoomEnabled) }
            }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            items(items = ProposalStyle.entries, key = { it.nativeValue }) { style ->
                val selected = aiDirectorEnabled && selectedStyle == style
                val isMaster = style == ProposalStyle.FAN_HO_CHIAROSCURO ||
                    style == ProposalStyle.SAUL_LEITER_OCCLUSION
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) OpticsColors.ElevatedSurface else OpticsColors.CardSurface)
                        .border(
                            width = if (selected) 1.dp else 0.5.dp,
                            color = if (selected) OpticsColors.TitaniumGold else OpticsColors.HairlineBorder,
                            shape = RoundedCornerShape(8.dp),
                        )
                        .clickable { onSelectStyle(style) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = if (isMaster) "MASTER" else "CLASSIC",
                        style = tabularMonoStyle(
                            fontSize = 7.sp,
                            color = if (isMaster) OpticsColors.TitaniumGold else OpticsColors.DimText,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp,
                        ),
                    )
                    Text(
                        text = style.labelZh,
                        color = if (selected) OpticsColors.PorcelainWhite else Color(0xFFD0D4DC),
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactDeckToggle(label: String, active: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) OpticsColors.OpticsMint.copy(alpha = 0.16f) else OpticsColors.CardSurface)
            .border(
                width = 0.5.dp,
                color = if (active) OpticsColors.OpticsMint else OpticsColors.HairlineBorder,
                shape = RoundedCornerShape(6.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(4.5.dp)
                .background(if (active) OpticsColors.OpticsMint else OpticsColors.DimText, CircleShape),
        )
        Text(
            text = label,
            color = if (active) OpticsColors.OpticsMint else OpticsColors.GraphiteText,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CameraSettingsSheet(
    aiDirectorEnabled: Boolean,
    autoZoomEnabled: Boolean,
    autoToneEvEnabled: Boolean,
    showGrid: Boolean,
    showHistogram: Boolean,
    vlmConfig: VlmConfig,
    tasteSamples: Int,
    onToggleAiDirector: (Boolean) -> Unit,
    onToggleAutoZoom: (Boolean) -> Unit,
    onToggleAutoToneEv: (Boolean) -> Unit,
    onToggleGrid: (Boolean) -> Unit,
    onToggleShowInspire: (Boolean) -> Unit,
    onToggleHistogram: (Boolean) -> Unit,
    onOpenTasteMemory: () -> Unit,
    onImportLut: () -> Unit,
    onOpenVlmConfig: () -> Unit,
    onRunOfflineDemo: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = OpticsColors.DeckSurface,
        contentColor = OpticsColors.PorcelainWhite,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 32.dp, height = 3.dp)
                    .background(OpticsColors.HairlineStrong, RoundedCornerShape(2.dp)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("相机设置", color = OpticsColors.PorcelainWhite, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)

            SettingsGroupHeader("取景与构图")
            SettingsSwitchRow("AI 构图导演", "实时 6 风格规划与五段式校准引导", aiDirectorEnabled, onToggleAiDirector)
            SettingsSwitchRow("持稳自动变焦", "对准稳握 0.6s 后平滑切换推荐焦段", autoZoomEnabled, onToggleAutoZoom)
            SettingsSwitchRow("自动影调曝光 (Auto-EV)", "平光/高光/黑白场景锁定后平滑优化曝光", autoToneEvEnabled, onToggleAutoToneEv)
            SettingsSwitchRow("三分发丝网格", "3:4 取景框内显示 0.5dp 九宫格线", showGrid, onToggleGrid)

            HorizontalDivider(color = OpticsColors.HairlineSubtle, thickness = 0.5.dp)
            SettingsGroupHeader("专业曝光与直方图")
            SettingsSwitchRow("实时亮度直方图", "右上角显示 32-bin 曲线与溢出提示", showHistogram, onToggleHistogram)

            HorizontalDivider(color = OpticsColors.HairlineSubtle, thickness = 0.5.dp)
            SettingsGroupHeader("色彩与审美学习")
            SettingsNavRow(
                icon = Icons.Outlined.Psychology,
                iconTint = OpticsColors.OpticsMint,
                title = "端侧审美记忆",
                subtitle = "已学习 $tasteSamples 次拍摄样本 · 查看权重或重置",
                onClick = onOpenTasteMemory,
            )
            SettingsNavRow(
                icon = Icons.Outlined.FolderOpen,
                iconTint = OpticsColors.TitaniumGold,
                title = "导入本地 .cube 3D LUT",
                subtitle = "支持 17³/33³ 通用胶片 LUT 持久化导入",
                onClick = onImportLut,
            )

            HorizontalDivider(color = OpticsColors.HairlineSubtle, thickness = 0.5.dp)
            SettingsGroupHeader("实验室 · 云端视觉大模型")
            SettingsSwitchRow(
                title = "顶栏显示灵感入口",
                subtitle = "未填 Key 时直接运行端侧离线剧本",
                checked = vlmConfig.showInspireInTopBar,
                onCheckedChange = onToggleShowInspire,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(OpticsColors.CardSurface)
                    .border(0.5.dp, OpticsColors.HairlineSubtle, RoundedCornerShape(10.dp))
                    .clickable(onClick = onOpenVlmConfig)
                    .padding(horizontal = 13.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.AutoAwesome, null, tint = OpticsColors.TitaniumGold, modifier = Modifier.size(17.dp))
                    Column {
                        Text("云端模型配置", color = OpticsColors.PorcelainWhite, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = "${vlmConfig.provider.labelZh} · ${vlmConfig.model}",
                            style = tabularMonoStyle(fontSize = 10.sp, color = OpticsColors.GraphiteText),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "离线演示",
                        color = OpticsColors.OpticsMint,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(onClick = onRunOfflineDemo)
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                    Icon(Icons.Outlined.ChevronRight, null, tint = OpticsColors.DimText, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsGroupHeader(title: String) {
    Text(
        text = title,
        style = tabularMonoStyle(
            fontSize = 9.sp,
            color = OpticsColors.TitaniumGold,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp,
        ),
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = OpticsColors.PorcelainWhite, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = OpticsColors.GraphiteText, fontSize = 10.5.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = OpticsColors.TitaniumGold,
                uncheckedThumbColor = OpticsColors.GraphiteText,
                uncheckedTrackColor = OpticsColors.ElevatedSurface,
                uncheckedBorderColor = OpticsColors.HairlineBorder,
            ),
        )
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(OpticsColors.CardSurface)
            .border(0.5.dp, OpticsColors.HairlineSubtle, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
        ) {
            Icon(icon, null, tint = iconTint, modifier = Modifier.size(17.dp))
            Column {
                Text(title, color = OpticsColors.PorcelainWhite, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, color = OpticsColors.GraphiteText, fontSize = 10.5.sp)
            }
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = OpticsColors.DimText, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun TasteMemoryDialog(
    sampleCount: Int,
    weights: FloatArray,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(OpticsColors.DeckSurface)
                .border(0.6.dp, OpticsColors.HairlineBorder, RoundedCornerShape(12.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "TASTE MEMORY · $sampleCount SAMPLES",
                    style = tabularMonoStyle(fontSize = 8.5.sp, color = OpticsColors.TitaniumGold, fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                )
                Text("端侧审美偏好权重", color = OpticsColors.PorcelainWhite, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "快门拍照自动正向学习当前构图，跳过方案则温和负向修正，数据仅存本机。",
                    color = OpticsColors.GraphiteText,
                    fontSize = 10.5.sp,
                )
            }

            TasteProfileStore.DIMENSION_LABELS.forEachIndexed { idx, label ->
                val w = weights.getOrElse(idx) { 0f }.coerceIn(-1f, 1f)
                val pct = ((w + 1f) * 0.5f).coerceIn(0f, 1f)
                val barColor = when {
                    w > 0.08f -> OpticsColors.OpticsMint
                    w < -0.08f -> OpticsColors.TitaniumGold
                    else -> OpticsColors.DimText
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(label, color = OpticsColors.PorcelainWhite.copy(alpha = 0.9f), fontSize = 10.5.sp)
                        Text("%+.2f".format(w), style = tabularMonoStyle(fontSize = 10.sp, color = barColor))
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(OpticsColors.ElevatedSurface),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(pct.coerceAtLeast(0.03f))
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(barColor),
                        )
                    }
                }
            }

            HorizontalDivider(color = OpticsColors.HairlineSubtle, thickness = 0.5.dp)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "重置记忆",
                    color = OpticsColors.LeicaRed,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable(onClick = onReset).padding(vertical = 6.dp),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(OpticsColors.CardSurface)
                        .border(0.5.dp, OpticsColors.HairlineBorder, RoundedCornerShape(8.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Text("完成", color = OpticsColors.PorcelainWhite, fontSize = 11.5.sp)
                }
            }
        }
    }
}

@Composable
private fun OpticsConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    confirmColor: Color,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(OpticsColors.DeckSurface)
                .border(0.6.dp, OpticsColors.HairlineBorder, RoundedCornerShape(12.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, color = OpticsColors.PorcelainWhite, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(body, color = OpticsColors.GraphiteText, fontSize = 12.sp)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    text = "取消",
                    color = OpticsColors.GraphiteText,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable(onClick = onDismiss).padding(horizontal = 14.dp, vertical = 7.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(confirmColor)
                        .clickable(onClick = onConfirm)
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(confirmLabel, color = OpticsColors.PorcelainWhite, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
