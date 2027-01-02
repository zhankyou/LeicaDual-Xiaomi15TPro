package com.hyperdualcam.xiaomi15tpro

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.media.MediaActionSound
import android.media.MediaMetadataRetriever
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

class MainActivity : Activity(), SensorEventListener {

    companion object {
        private const val REQ_CAMERA_AND_AUDIO = 1001
        private const val REQ_MEDIA_PREVIEW = 2001
        private const val REQ_SYSTEM_DELETE_MEDIA = 2002
    }

    private enum class ProParamTab(val label: String) {
        EV("EV"),
        ISO("ISO"),
        SHUTTER("S"),
        WB("WB"),
        MF("MF"),
        LOCK("LOCK")
    }

    private lateinit var profiler: CameraHardwareProfiler
    private lateinit var compositor: DualGlCompositor
    private lateinit var cameraController: DualCamera2Controller
    private lateinit var videoRecorder: DualVideoRecorder
    private lateinit var sheetController: LiquidBottomSheetController

    private lateinit var rootContainer: FrameLayout
    private lateinit var previewTextureView: TextureView
    private lateinit var monitorOverlay: ProMonitorOverlayView

    // Layer 1: Top Liquid Glass Capsule (max 4 controls)
    private lateinit var topCapsule: LinearLayout
    private lateinit var btnTopMode: TextView
    private lateinit var btnTopLayoutContainer: LinearLayout
    private lateinit var iconTopLayout: LiquidVectorIconView
    private lateinit var labelTopLayout: TextView
    private lateinit var btnTopLeicaContainer: LinearLayout
    private lateinit var dotTopLeica: View
    private lateinit var labelTopLeica: TextView
    private lateinit var iconTopSettings: LiquidVectorIconView

    // Floating REC / Ephemeral Status / AE-AF Lock Pill
    private lateinit var floatingStatusPill: LinearLayout
    private lateinit var floatingStatusDot: View
    private lateinit var floatingStatusText: TextView

    // Contextual PiP Floating Bar (shown ONLY on single tap over PiP)
    private lateinit var pipContextPill: LinearLayout
    private lateinit var btnPipShapeLabel: TextView
    private lateinit var btnPipSizeLabel: TextView

    // Layer 2: Bottom Ergonomic One-Hand Dock
    private lateinit var bottomDockWrapper: LinearLayout
    private lateinit var microContextRow: LinearLayout
    private lateinit var btnSaveModePill: LinearLayout
    private lateinit var labelSaveMode: TextView
    private lateinit var dotSaveMode: View
    private lateinit var btnOpticsInfoPill: LinearLayout
    private lateinit var labelOpticsFocal: CountUpTextView
    private lateinit var badgeZoomTarget: TextView
    private var lastDisplayedFocalMm: Int = 23

    // Optical Zoom Pill / Expandable Logarithmic Ruler
    private lateinit var zoomRulerShell: FrameLayout
    private lateinit var zoomRulerView: OpticalZoomRulerView

    // Collapsible 120dp Liquid Glass Pro Panel (replaces Zoom + Micro-row when PRO open)
    private lateinit var proPanelShell: LinearLayout
    private lateinit var proAutoToggle: TextView
    private lateinit var proDialView: ProControlDialView
    private lateinit var proTargetBadge: TextView
    private val proTabViews = mutableMapOf<ProParamTab, Pair<LinearLayout, TextView>>()
    private var activeProTab: ProParamTab = ProParamTab.EV

    // Bottom Liquid Glass Shutter Bar
    private lateinit var shutterBarShell: FrameLayout
    private lateinit var galleryThumbContainer: FrameLayout
    private lateinit var galleryThumbImage: ImageView
    private lateinit var galleryPlaceholderIcon: LiquidVectorIconView
    private lateinit var galleryCountBadge: TextView
    private lateinit var btnSwapIcon: LiquidVectorIconView
    private lateinit var shutterButton: LeicaShutterView
    private lateinit var btnSnapPhotoIcon: LiquidVectorIconView
    private lateinit var btnProToggle: TextView

    // State
    private var saveMode: RecordSaveMode = RecordSaveMode.ALL_THREE_MP4
    private var outputFormat: VideoOutputFormat = VideoOutputFormat.MP4_STANDARD
    private var codecChoice: VideoCodecChoice = VideoCodecChoice.HEVC_H265
    private var audioNoiseMode: AudioNoiseReductionMode = AudioNoiseReductionMode.HYBRID_VOICE
    private var controlSecondaryZoom: Boolean = false
    private var proPanelVisible: Boolean = false
    private var glReady: Boolean = false
    private var surfaceAvailable: Boolean = false
    private var cameraPipelineStarted: Boolean = false
    private var requestedRuntimePermsOnce: Boolean = false

    private var topSafePx: Int = 0
    private var bottomSafePx: Int = 0

    private val recentSavedItems = mutableListOf<DualVideoRecorder.SavedMediaItem>()
    private var pendingDeleteItem: DualVideoRecorder.SavedMediaItem? = null
    private lateinit var parallaxController: HudParallaxController
    private var deviceOrientationDegrees: Int = 90
    private var recordingStartMs: Long = 0L
    private val uiHandler = Handler(Looper.getMainLooper())
    private var sensorManager: SensorManager? = null
    private var gravitySensor: Sensor? = null
    private var mediaActionSound: MediaActionSound? = null

    private val isoPresets = listOf(50, 100, 160, 200, 320, 400, 640, 800, 1250, 1600, 3200, 6400)
    private val shutterPresets = listOf(
        "1/4000" to 250_000L,
        "1/2000" to 500_000L,
        "1/1000" to 1_000_000L,
        "1/500" to 2_000_000L,
        "1/250" to 4_000_000L,
        "1/125" to 8_000_000L,
        "1/60" to 16_666_666L,
        "1/50" to 20_000_000L,
        "1/30" to 33_333_333L
    )

    private val hideEphemeralStatusRunnable = Runnable { refreshFloatingStatusPill() }
    private val hidePipToolbarRunnable = Runnable { hidePipContextPill() }
    private var ephemeralMessage: String? = null
    private var recDotPulseOn: Boolean = true

    private val timerRunnable = object : Runnable {
        override fun run() {
            if (videoRecorder.isRecording) {
                recDotPulseOn = !recDotPulseOn
                refreshFloatingStatusPill()
                uiHandler.postDelayed(this, 500L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        topSafePx = dp(44)
        bottomSafePx = dp(32)
        parallaxController = HudParallaxController(resources.displayMetrics.density)

        profiler = CameraHardwareProfiler(this)
        compositor = DualGlCompositor { bins ->
            if (::monitorOverlay.isInitialized && !isFinishing && !isDestroyed) {
                monitorOverlay.updateHistogram(bins)
            }
        }
        cameraController = DualCamera2Controller(
            context = this,
            profiler = profiler,
            compositor = compositor,
            onStatusMessage = { msg ->
                uiHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        showEphemeralBanner(msg)
                    }
                }
            },
            onActiveStateChanged = { isDualStreaming, statusText ->
                uiHandler.post {
                    if (::monitorOverlay.isInitialized && !isFinishing && !isDestroyed) {
                        if (!isDualStreaming) {
                            controlSecondaryZoom = false
                        }
                        val isMoon = cameraController.sessionMode == CameraSessionMode.SUPER_MOON
                        val isSingleFront = cameraController.sessionMode == CameraSessionMode.SINGLE_PRO_FRONT
                        monitorOverlay.showSuperMoonReticle = isMoon
                        monitorOverlay.showFrontVerticalGuide = isSingleFront &&
                            (deviceOrientationDegrees == 0 || deviceOrientationDegrees == 180)
                        monitorOverlay.invalidate()
                        refreshTopAndBottomUi()
                        val minZ = cameraController.getMinZoomA()
                        val maxZ = cameraController.getMaxZoomA()
                        val descA = cameraController.getPrimaryLensDescriptor()
                        val isLeica = cameraController.hardwareProfile?.isXiaomiLeicaFlagship ?: false
                        val baseEq = descA?.equivalent35mm ?: 23
                        zoomRulerView.setZoomBounds(minZ, maxZ)
                        zoomRulerView.setMasterPresets(
                            Xiaomi15TProOptics.buildMasterLensPresets(
                                baseEq35mm = baseEq,
                                maxZoom = maxZ,
                                isXiaomiLeica = isLeica
                            )
                        )
                        if (isMoon) {
                            zoomRulerView.setStandardPresets(Xiaomi15TProOptics.buildSuperMoonPresets(maxZ))
                            zoomRulerView.setZoomExternal(cameraController.zoomRatioA)
                        } else {
                            zoomRulerView.setStandardPresets(
                                Xiaomi15TProOptics.buildAdaptiveStandardPresets(
                                    minZoom = minZ,
                                    maxZoom = maxZ,
                                    baseEq35mm = baseEq,
                                    isXiaomiLeica = isLeica
                                )
                            )
                        }
                        showEphemeralBanner(statusText)
                    }
                }
            }
        )
        videoRecorder = DualVideoRecorder(
            context = this,
            compositor = compositor,
            onAudioLevelDb = { db ->
                if (::monitorOverlay.isInitialized && !isFinishing && !isDestroyed) {
                    monitorOverlay.audioLevelDb = db
                    if (monitorOverlay.showAudioMeter) {
                        monitorOverlay.postInvalidateOnAnimation()
                    }
                }
            },
            onRecordingSaved = { saved ->
                uiHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        recentSavedItems.addAll(0, saved)
                        shutterButton.setRecordingState(false)
                        refreshFloatingStatusPill()
                        refreshGalleryThumbnail()
                        val fmt = saved.first().formatBadge
                        val msg = when (saved.size) {
                            3 -> "Guardados 3 videos ($fmt): Combinado + Trasera A + Frontal B"
                            2 -> "Guardados 2 videos ($fmt): Trasera A + Frontal B"
                            else -> "Guardado ($fmt): ${saved.first().displayName}"
                        }
                        showEphemeralBanner(msg, durationMs = 2800L)
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onRecorderError = { err ->
                uiHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        shutterButton.setRecordingState(false)
                        refreshFloatingStatusPill()
                        Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                    }
                }
            }
        )

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        gravitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        try {
            mediaActionSound = MediaActionSound().apply {
                load(MediaActionSound.SHUTTER_CLICK)
                load(MediaActionSound.START_VIDEO_RECORDING)
                load(MediaActionSound.STOP_VIDEO_RECORDING)
            }
        } catch (_: Throwable) {
            mediaActionSound = null
        }

        buildLiquidGlassCinemaUi()
        setupViewfinderGestures()
        window.decorView.post {
            configureFullscreenAndSafeInsets()
            syncAllGlassSlotsToGl()
        }

        compositor.start {
            uiHandler.post {
                if (isFinishing || isDestroyed) return@post
                glReady = true
                if (surfaceAvailable) {
                    val st = previewTextureView.surfaceTexture
                    if (st != null) {
                        compositor.attachPreviewSurface(
                            st,
                            previewTextureView.width,
                            previewTextureView.height
                        )
                    }
                }
                syncAllGlassSlotsToGl()
                ensurePermissionsAndStart()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        window.decorView.post {
            configureFullscreenAndSafeInsets()
            syncAllGlassSlotsToGl()
        }
        try {
            gravitySensor?.let {
                sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
            }
        } catch (_: Throwable) {
        }
        if (glReady && hasCameraPermission()) {
            tryStartCameraPipeline()
            if (hasAudioPermission()) {
                videoRecorder.startAudioMeterMonitor()
            }
        }
        loadPersistedGalleryAsync()
    }

    override fun onPause() {
        try { sensorManager?.unregisterListener(this) } catch (_: Throwable) {}
        if (videoRecorder.isRecording) {
            videoRecorder.stopRecording()
            shutterButton.setRecordingState(false, animate = false)
        }
        videoRecorder.stopAudioMeterMonitor()
        cameraPipelineStarted = false
        cameraController.stop()
        super.onPause()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        videoRecorder.stopAudioMeterMonitor()
        cameraPipelineStarted = false
        cameraController.stop()
        compositor.release()
        try { mediaActionSound?.release() } catch (_: Throwable) {}
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA_AND_AUDIO) {
            if (hasCameraPermission()) {
                tryStartCameraPipeline()
                if (hasAudioPermission()) {
                    videoRecorder.startAudioMeterMonitor()
                }
            } else {
                Toast.makeText(
                    this,
                    "Concede permiso de Cámara para activar la grabación dual y controles Pro",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun configureFullscreenAndSafeInsets() {
        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.let { ctrl ->
                    ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    ctrl.systemBarsBehavior =
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
                val insets = window.decorView.rootWindowInsets
                if (insets != null) {
                    val top = insets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.displayCutout() or WindowInsets.Type.statusBars()
                    ).top
                    val bot = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
                    topSafePx = maxOf(top, dp(42))
                    bottomSafePx = maxOf(bot, dp(22)) + dp(10)
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        or View.SYSTEM_UI_FLAG_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    )
                val cutoutTop = window.decorView.rootWindowInsets?.displayCutout?.safeInsetTop ?: 0
                topSafePx = maxOf(cutoutTop, dp(42))
                bottomSafePx = dp(32)
            }

            // Apply exact dynamic cutout & HyperOS gesture safe margins
            (topCapsule.layoutParams as FrameLayout.LayoutParams).topMargin = topSafePx + dp(8)
            topCapsule.requestLayout()

            (floatingStatusPill.layoutParams as FrameLayout.LayoutParams).topMargin = topSafePx + dp(60)
            floatingStatusPill.requestLayout()

            monitorOverlay.topSafeInsetPx = topSafePx.toFloat()

            bottomDockWrapper.setPadding(dp(16), 0, dp(16), bottomSafePx)
            bottomDockWrapper.requestLayout()
            rootContainer.post { syncAllGlassSlotsToGl() }
        } catch (_: Throwable) {
        }
    }

    private fun ensurePermissionsAndStart() {
        if (hasCameraPermission()) {
            tryStartCameraPipeline()
            if (hasAudioPermission()) {
                videoRecorder.startAudioMeterMonitor()
            } else if (!requestedRuntimePermsOnce) {
                requestedRuntimePermsOnce = true
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_CAMERA_AND_AUDIO)
            }
        } else if (!requestedRuntimePermsOnce) {
            requestedRuntimePermsOnce = true
            requestPermissions(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
                REQ_CAMERA_AND_AUDIO
            )
        }
    }

    private fun hasCameraPermission(): Boolean =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hasAudioPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun tryStartCameraPipeline() {
        if (!glReady || !hasCameraPermission() || cameraPipelineStarted) return
        cameraPipelineStarted = true
        cameraController.start()
        cameraController.configureSession(
            mode = cameraController.sessionMode,
            quality = cameraController.qualityPreset
        )
        refreshTopAndBottomUi()
    }

    // -------------------------------------------------------------------------
    // Liquid Glass Cinema v2.0 UI Hierarchy (Zero Clutter, Zero Emojis)
    // -------------------------------------------------------------------------
    private fun buildLiquidGlassCinemaUi() {
        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(0xFF07080B.toInt())
        }

        // 0. Edge-to-Edge OpenGL Live Camera TextureView
        previewTextureView = TextureView(this).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    surfaceAvailable = true
                    if (glReady) {
                        compositor.attachPreviewSurface(st, w, h)
                        syncAllGlassSlotsToGl()
                    }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                    compositor.updatePreviewSize(w, h)
                    syncAllGlassSlotsToGl()
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    surfaceAvailable = false
                    compositor.detachPreviewSurface()
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
        rootContainer.addView(
            previewTextureView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // 1. Clean Pro Monitor / Focus / Guide Overlay (all monitors OFF by default)
        monitorOverlay = ProMonitorOverlayView(this)
        rootContainer.addView(
            monitorOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // 2. Top Centered Liquid Glass Capsule (Max 4 clean controls)
        topCapsule = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(4), dp(5), dp(4))
            background = LiquidGlassDrawable(
                cornerRadiusPx = dp(22).toFloat(),
                glBackdropBacked = { compositor.isGlassBackdropActive }
            )
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncAllGlassSlotsToGl() }
        }
        GlassUiHelpers.applyRoundedGlassShadow(topCapsule, dp(22).toFloat(), dp(8).toFloat())

        // 2a. Mode Selector Pill (B+F / 2xR / 100x / 32MP)
        btnTopMode = TextView(this).apply {
            text = "B+F"
            gravity = Gravity.CENTER
            textSize = 11.5f
            letterSpacing = 0.04f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(GlassTokens.SUBTLE_PILL_FILL)
                setStroke(dp(1), GlassTokens.SUBTLE_PILL_STROKE)
            }
            setOnClickListener {
                hapticTick()
                closeProPanelIfOpen()
                sheetController.showModePopover(
                    topOffsetPx = topSafePx + dp(58),
                    currentMode = cameraController.sessionMode
                ) { chosen ->
                    val targetQuality = if (chosen == CameraSessionMode.DUAL_BACK_FRONT || chosen == CameraSessionMode.DUAL_REAR_LENSES) {
                        if (cameraController.qualityPreset.singleCameraOnly) VideoQualityPreset.UHD_4K_30 else cameraController.qualityPreset
                    } else {
                        cameraController.qualityPreset
                    }
                    cameraController.configureSession(chosen, targetQuality)
                    refreshTopAndBottomUi()
                }
            }
        }
        GlassUiHelpers.attachPressSpring(btnTopMode)
        topCapsule.addView(btnTopMode, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))

        // 2b. Dual Layout Toggle (PiP / Split ↕ / Split ↔) — hidden automatically in Single modes
        btnTopLayoutContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener {
                hapticTick()
                val modes = listOf(DualLayoutMode.PIP, DualLayoutMode.SPLIT_VERTICAL, DualLayoutMode.SPLIT_HORIZONTAL)
                val idx = modes.indexOf(compositor.layoutMode)
                compositor.layoutMode = modes[(idx + 1) % modes.size]
                hidePipContextPill()
                refreshTopAndBottomUi()
                showEphemeralBanner(compositor.layoutMode.label)
            }
        }
        GlassUiHelpers.attachPressSpring(btnTopLayoutContainer)
        iconTopLayout = LiquidVectorIconView(this, VectorIconType.PIP_LAYOUT, GlassTokens.TEXT_PRIMARY)
        labelTopLayout = TextView(this).apply {
            text = "PiP"
            textSize = 11.5f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(5), 0, 0, 0)
        }
        btnTopLayoutContainer.addView(iconTopLayout, LinearLayout.LayoutParams(dp(18), dp(18)))
        btnTopLayoutContainer.addView(labelTopLayout)
        topCapsule.addView(btnTopLayoutContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))

        topCapsule.addView(createCapsuleHairlineDivider())

        // 2c. Filter Bank (Leica + Normal) & Beauty Mode Trigger
        btnTopLeicaContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener {
                hapticTick()
                closeProPanelIfOpen()
                val ms = cameraController.manualSettings
                sheetController.showFilterAndBeautyStrip(
                    topOffsetPx = topSafePx + dp(58),
                    currentProfile = compositor.colorProfile,
                    currentStrength = compositor.profileStrength,
                    currentBeautyStrength = ms.beautyStrength,
                    currentBeautyTarget = ms.beautyTarget,
                    onProfileSelected = { prof ->
                        compositor.colorProfile = prof
                        refreshTopAndBottomUi()
                    },
                    onStrengthChanged = { s ->
                        compositor.profileStrength = s
                    },
                    onBeautyChanged = { bStr, bTarget ->
                        cameraController.updateManualSettings(
                            cameraController.manualSettings.copy(
                                beautyStrength = bStr,
                                beautyTarget = bTarget
                            )
                        )
                        refreshTopAndBottomUi()
                    }
                )
            }
        }
        GlassUiHelpers.attachPressSpring(btnTopLeicaContainer)
        dotTopLeica = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(GlassTokens.LEICA_RED)
            }
        }
        labelTopLeica = TextView(this).apply {
            text = "VIV"
            textSize = 11.5f
            letterSpacing = 0.04f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(6), 0, 0, 0)
        }
        btnTopLeicaContainer.addView(dotTopLeica, LinearLayout.LayoutParams(dp(7), dp(7)))
        btnTopLeicaContainer.addView(labelTopLeica)
        topCapsule.addView(btnTopLeicaContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))

        topCapsule.addView(createCapsuleHairlineDivider())

        // 2d. Settings Sliders Vector Button (opens Liquid Glass Bottom Sheet)
        iconTopSettings = LiquidVectorIconView(this, VectorIconType.SETTINGS_SLIDERS, GlassTokens.TEXT_PRIMARY).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener {
                hapticTick()
                closeProPanelIfOpen()
                openSettingsSheet()
            }
        }
        GlassUiHelpers.attachPressSpring(iconTopSettings)
        topCapsule.addView(iconTopSettings, LinearLayout.LayoutParams(dp(36), dp(36)))

        rootContainer.addView(
            topCapsule,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(44),
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = topSafePx + dp(8) }
        )

        // 3. Minimalist Floating Status / REC / AE-AF Lock Pill (hidden in clean idle state!)
        floatingStatusPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(11), dp(4), dp(12), dp(4))
            background = LiquidGlassDrawable(
                cornerRadiusPx = dp(12).toFloat(),
                glBackdropBacked = { false },
                customTintColor = 0xAA10131A.toInt()
            )
            setOnClickListener {
                if (cameraController.manualSettings.aeAfLocked && !videoRecorder.isRecording) {
                    hapticTick()
                    cameraController.unlockAeAfAndResumeContinuous()
                    monitorOverlay.isFocusLocked = false
                    refreshFloatingStatusPill()
                    showEphemeralBanner("Enfoque continuo PDAF activo")
                }
            }
        }
        floatingStatusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(GlassTokens.LEICA_RED)
            }
        }
        floatingStatusText = TextView(this).apply {
            textSize = 11f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            setPadding(dp(6), 0, 0, 0)
        }
        floatingStatusPill.addView(floatingStatusDot, LinearLayout.LayoutParams(dp(7), dp(7)))
        floatingStatusPill.addView(floatingStatusText)
        rootContainer.addView(
            floatingStatusPill,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(24),
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = topSafePx + dp(60) }
        )

        // 4. Contextual Floating PiP Toolbar (ONLY appears for 2.6s when user taps the PiP window)
        pipContextPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = LiquidGlassDrawable(
                cornerRadiusPx = dp(17).toFloat(),
                glBackdropBacked = { false },
                customTintColor = 0xC411151E.toInt()
            )
        }
        GlassUiHelpers.applyRoundedGlassShadow(pipContextPill, dp(17).toFloat(), dp(6).toFloat())

        btnPipShapeLabel = TextView(this).apply {
            text = "Curvo"
            textSize = 10.5f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(7), dp(4), dp(7), dp(4))
            setOnClickListener {
                hapticTick()
                val all = PipShape.values()
                compositor.pipShape = all[(compositor.pipShape.ordinal + 1) % all.size]
                btnPipShapeLabel.text = compositor.pipShape.label
                schedulePipToolbarAutoHide()
            }
        }
        btnPipSizeLabel = TextView(this).apply {
            text = "M"
            textSize = 10.5f
            setTextColor(GlassTokens.OPTICAL_GOLD)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(7), dp(4), dp(7), dp(4))
            setOnClickListener {
                hapticTick()
                when {
                    compositor.pipScale < 0.27f -> { compositor.pipScale = 0.30f; text = "M" }
                    compositor.pipScale < 0.36f -> { compositor.pipScale = 0.40f; text = "L" }
                    else -> { compositor.pipScale = 0.23f; text = "S" }
                }
                schedulePipToolbarAutoHide()
            }
        }
        val btnPipMiniSwap = LiquidVectorIconView(this, VectorIconType.SWAP_ARROWS, GlassTokens.TEXT_PRIMARY).apply {
            setOnClickListener {
                hapticTick()
                compositor.swapCameras = !compositor.swapCameras
                schedulePipToolbarAutoHide()
            }
        }
        pipContextPill.addView(btnPipShapeLabel)
        pipContextPill.addView(createCapsuleHairlineDivider())
        pipContextPill.addView(btnPipSizeLabel)
        pipContextPill.addView(createCapsuleHairlineDivider())
        pipContextPill.addView(btnPipMiniSwap, LinearLayout.LayoutParams(dp(24), dp(24)).apply { leftMargin = dp(4) })
        rootContainer.addView(
            pipContextPill,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34))
        )

        // 5. Bottom One-Hand Ergonomic Liquid Glass Dock
        bottomDockWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), 0, dp(16), bottomSafePx)
        }

        // 5a. Micro Contextual Row (Left: 3 MP4/1 MP4/2 MP4 1-tap toggle · Right: 23mm f/1.62 + A/B)
        microContextRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        btnSaveModePill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = LiquidGlassDrawable(
                cornerRadiusPx = dp(14).toFloat(),
                glBackdropBacked = { false },
                customTintColor = 0x8A10141C.toInt()
            )
            setOnClickListener {
                hapticTick()
                if (compositor.dualActive) {
                    val all = RecordSaveMode.values()
                    saveMode = all[(saveMode.ordinal + 1) % all.size]
                    refreshTopAndBottomUi()
                    showEphemeralBanner("${saveMode.detail} (${outputFormat.shortBadge})")
                } else {
                    val all = VideoOutputFormat.values()
                    outputFormat = all[(outputFormat.ordinal + 1) % all.size]
                    refreshTopAndBottomUi()
                    showEphemeralBanner("${outputFormat.label} · ${cameraController.qualityPreset.shortBadge}")
                }
            }
        }
        GlassUiHelpers.attachPressSpring(btnSaveModePill)
        dotSaveMode = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(GlassTokens.OPTICAL_GOLD)
            }
        }
        labelSaveMode = TextView(this).apply {
            text = "3 MP4 · J+A+B"
            textSize = 10.5f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(6), 0, 0, 0)
        }
        btnSaveModePill.addView(dotSaveMode, LinearLayout.LayoutParams(dp(6), dp(6)))
        btnSaveModePill.addView(labelSaveMode)

        btnOpticsInfoPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(8), dp(4))
            background = LiquidGlassDrawable(
                cornerRadiusPx = dp(14).toFloat(),
                glBackdropBacked = { false },
                customTintColor = 0x8A10141C.toInt()
            )
            setOnClickListener {
                if (compositor.dualActive) {
                    hapticTick()
                    controlSecondaryZoom = !controlSecondaryZoom
                    refreshTopAndBottomUi()
                    syncZoomRulerFromController()
                }
            }
        }
        labelOpticsFocal = CountUpTextView(this).apply {
            textSize = 10.5f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            setImmediateInt(23, suffix = "mm f/1.62")
        }
        badgeZoomTarget = TextView(this).apply {
            text = "A"
            gravity = Gravity.CENTER
            textSize = 9.5f
            setTextColor(GlassTokens.ACTIVE_PILL_TEXT_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(5), dp(1), dp(5), dp(1))
            background = GradientDrawable().apply {
                cornerRadius = dp(7).toFloat()
                setColor(GlassTokens.ACTIVE_PILL_LIGHT)
            }
        }
        btnOpticsInfoPill.addView(labelOpticsFocal)
        btnOpticsInfoPill.addView(badgeZoomTarget, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(6) })

        microContextRow.addView(btnSaveModePill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)))
        microContextRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        microContextRow.addView(btnOpticsInfoPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)))

        bottomDockWrapper.addView(
            microContextRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)).apply { bottomMargin = dp(8) }
        )

        // 5b. Leica 4-Focal Optical Pill / Dynamic Continuous Logarithmic Zoom Ruler
        zoomRulerShell = FrameLayout(this).apply {
            background = LiquidGlassDrawable(
                cornerRadiusPx = dp(20).toFloat(),
                glBackdropBacked = { compositor.isGlassBackdropActive }
            )
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncAllGlassSlotsToGl() }
        }
        GlassUiHelpers.applyRoundedGlassShadow(zoomRulerShell, dp(20).toFloat(), dp(8).toFloat())

        zoomRulerView = OpticalZoomRulerView(
            context = this,
            onZoomChanged = { ratio ->
                applySelectedZoom(ratio)
            },
            onMasterLensToggled = { isMaster ->
                showEphemeralBanner(
                    if (isMaster) "Master Lens: 35 / 50 / 90 / 115mm"
                    else "Ópticas adaptadas al sensor"
                )
            },
            onExpansionChanged = { expanded ->
                val lp = zoomRulerShell.layoutParams as LinearLayout.LayoutParams
                lp.width = if (expanded) ViewGroup.LayoutParams.MATCH_PARENT else dp(248)
                lp.height = if (expanded) dp(56) else dp(40)
                val rad = if (expanded) dp(24).toFloat() else dp(20).toFloat()
                zoomRulerShell.background = LiquidGlassDrawable(
                    cornerRadiusPx = rad,
                    glBackdropBacked = { compositor.isGlassBackdropActive }
                )
                GlassUiHelpers.applyRoundedGlassShadow(zoomRulerShell, rad, dp(8).toFloat())
                zoomRulerShell.layoutParams = lp
                zoomRulerShell.post { syncAllGlassSlotsToGl() }
            }
        )
        zoomRulerShell.addView(
            zoomRulerView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        bottomDockWrapper.addView(
            zoomRulerShell,
            LinearLayout.LayoutParams(dp(248), dp(40)).apply { bottomMargin = dp(10) }
        )

        // 5c. Compact 120dp Liquid Glass Pro Panel (Hidden by default; replaces Micro-Row + Zoom Pill when PRO toggled)
        proPanelShell = buildCompactProPanel()
        proPanelShell.visibility = View.GONE
        bottomDockWrapper.addView(
            proPanelShell,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(116)).apply { bottomMargin = dp(10) }
        )

        // 5d. Bottom Floating Liquid Glass Shutter Bar (64dp capsule + 76dp Leica shutter centered)
        val shutterWrapper = FrameLayout(this)
        shutterBarShell = FrameLayout(this).apply {
            background = LiquidGlassDrawable(
                cornerRadiusPx = dp(32).toFloat(),
                glBackdropBacked = { compositor.isGlassBackdropActive }
            )
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncAllGlassSlotsToGl() }
        }
        GlassUiHelpers.applyRoundedGlassShadow(shutterBarShell, dp(32).toFloat(), dp(10).toFloat())

        val shutterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
        }

        // Gallery circular thumbnail button
        galleryThumbContainer = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x30FFFFFF)
                setStroke(dp(1), 0x88FFFFFF.toInt())
            }
            setOnClickListener {
                hapticTick()
                closeProPanelIfOpen()
                openGallerySheetElevated()
            }
        }
        GlassUiHelpers.applyRoundedGlassShadow(galleryThumbContainer, dp(22).toFloat(), 0f)
        GlassUiHelpers.attachPressSpring(galleryThumbContainer)
        galleryThumbImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        galleryPlaceholderIcon = LiquidVectorIconView(this, VectorIconType.GALLERY_FRAME, GlassTokens.TEXT_PRIMARY)
        galleryCountBadge = TextView(this).apply {
            text = ""
            gravity = Gravity.CENTER
            textSize = 9f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(GlassTokens.LEICA_RED)
            }
            visibility = View.GONE
        }
        galleryThumbContainer.addView(galleryThumbImage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        galleryThumbContainer.addView(galleryPlaceholderIcon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        galleryThumbContainer.addView(galleryCountBadge, FrameLayout.LayoutParams(dp(16), dp(16), Gravity.TOP or Gravity.END))

        // Swap A/B circular vector button
        btnSwapIcon = LiquidVectorIconView(this, VectorIconType.SWAP_ARROWS, GlassTokens.TEXT_PRIMARY).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(GlassTokens.SUBTLE_PILL_FILL)
            }
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { v ->
                hapticTick()
                v.animate().rotationBy(180f).setDuration(240L).setInterpolator(OvershootInterpolator()).start()
                when (cameraController.sessionMode) {
                    CameraSessionMode.DUAL_REAR_LENSES -> cameraController.cycleRearLensPair()
                    CameraSessionMode.SINGLE_PRO_BACK, CameraSessionMode.SUPER_MOON -> {
                        cameraController.configureSession(CameraSessionMode.SINGLE_PRO_FRONT, cameraController.qualityPreset)
                    }
                    CameraSessionMode.SINGLE_PRO_FRONT -> {
                        cameraController.configureSession(CameraSessionMode.SINGLE_PRO_BACK, cameraController.qualityPreset)
                    }
                    CameraSessionMode.DUAL_BACK_FRONT -> {
                        compositor.swapCameras = !compositor.swapCameras
                        showEphemeralBanner(if (compositor.swapCameras) "Selfie en pantalla principal" else "Cámara trasera en pantalla principal")
                    }
                }
            }
        }
        GlassUiHelpers.attachPressSpring(btnSwapIcon)

        // Photo snapshot circular vector button
        btnSnapPhotoIcon = LiquidVectorIconView(this, VectorIconType.CAMERA_APERTURE, GlassTokens.TEXT_PRIMARY).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(GlassTokens.SUBTLE_PILL_FILL)
            }
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { captureStillPhoto() }
        }
        GlassUiHelpers.attachPressSpring(btnSnapPhotoIcon)

        // PRO Drawer toggle pill
        btnProToggle = TextView(this).apply {
            text = "PRO"
            gravity = Gravity.CENTER
            textSize = 11.5f
            letterSpacing = 0.08f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(GlassTokens.SUBTLE_PILL_FILL)
                setStroke(dp(1), GlassTokens.SUBTLE_PILL_STROKE)
            }
            setOnClickListener {
                hapticTick()
                sheetController.dismiss()
                toggleProPanel()
            }
        }
        GlassUiHelpers.attachPressSpring(btnProToggle)

        // Assemble left pair, central spacer for 76dp shutter, right pair
        shutterRow.addView(galleryThumbContainer, LinearLayout.LayoutParams(dp(44), dp(44)))
        shutterRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        shutterRow.addView(btnSwapIcon, LinearLayout.LayoutParams(dp(42), dp(42)))
        shutterRow.addView(View(this), LinearLayout.LayoutParams(dp(88), 1))
        shutterRow.addView(btnSnapPhotoIcon, LinearLayout.LayoutParams(dp(42), dp(42)))
        shutterRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        shutterRow.addView(btnProToggle, LinearLayout.LayoutParams(dp(48), dp(40)))

        shutterBarShell.addView(
            shutterRow,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        shutterWrapper.addView(
            shutterBarShell,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64), Gravity.CENTER)
        )

        // Elevated Leica Anodized Shutter Button centered cleanly across the capsule
        shutterButton = LeicaShutterView(this).apply {
            elevation = dp(14).toFloat()
            setOnClickListener { toggleVideoRecording() }
        }
        GlassUiHelpers.attachPressSpring(shutterButton)
        shutterWrapper.addView(
            shutterButton,
            FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER)
        )

        bottomDockWrapper.addView(
            shutterWrapper,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(76))
        )

        rootContainer.addView(
            bottomDockWrapper,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        // 6. Liquid Glass Popovers & Bottom Sheet Manager (topmost layer)
        sheetController = LiquidBottomSheetController(this, rootContainer, compositor) {
            syncAllGlassSlotsToGl()
        }

        setContentView(rootContainer)
        refreshTopAndBottomUi()
    }

    private fun buildCompactProPanel(): LinearLayout {
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = LiquidGlassDrawable(
                cornerRadiusPx = dp(24).toFloat(),
                glBackdropBacked = { compositor.isGlassBackdropActive },
                isSheetSurface = true
            )
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncAllGlassSlotsToGl() }
        }
        GlassUiHelpers.applyRoundedGlassShadow(shell, dp(24).toFloat(), dp(10).toFloat())

        // Top band: AUTO pill + precision horizontal ProControlDialView + Cám A/B badge
        val topBand = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        proAutoToggle = TextView(this).apply {
            text = "AUTO"
            gravity = Gravity.CENTER
            textSize = 10f
            letterSpacing = 0.05f
            setTextColor(GlassTokens.ACTIVE_PILL_TEXT_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(GlassTokens.ACTIVE_PILL_LIGHT)
            }
            setOnClickListener {
                hapticTick()
                resetActiveProParamToAuto()
            }
        }

        proDialView = ProControlDialView(this) { norm ->
            applyProDialProgress(norm)
        }

        proTargetBadge = TextView(this).apply {
            text = "CÁM A"
            gravity = Gravity.CENTER
            textSize = 9.5f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(7), dp(5), dp(7), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(GlassTokens.SUBTLE_PILL_FILL)
            }
        }

        topBand.addView(proAutoToggle, LinearLayout.LayoutParams(dp(48), dp(28)))
        topBand.addView(proDialView, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            leftMargin = dp(6)
            rightMargin = dp(6)
        })
        topBand.addView(proTargetBadge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(26)))
        shell.addView(topBand, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))

        // Bottom band: 6 equal selector cells (EV · ISO · S · WB · MF · LOCK)
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        ProParamTab.values().forEach { tab ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(2), dp(5), dp(2), dp(5))
                setOnClickListener {
                    hapticTick()
                    if (tab == ProParamTab.LOCK) {
                        val cur = cameraController.manualSettings
                        val nextLock = !cur.aeAfLocked
                        if (nextLock) {
                            cameraController.updateManualSettings(cur.copy(aeAfLocked = true))
                        } else {
                            cameraController.unlockAeAfAndResumeContinuous()
                        }
                        monitorOverlay.isFocusLocked = nextLock
                        refreshProPanelUi()
                        refreshFloatingStatusPill()
                    } else {
                        activeProTab = tab
                        refreshProPanelUi()
                    }
                }
            }
            val titleTv = TextView(this).apply {
                text = tab.label
                textSize = 9f
                letterSpacing = 0.08f
                setTextColor(GlassTokens.TEXT_SECONDARY)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            }
            val valTv = TextView(this).apply {
                text = "AUTO"
                textSize = 10.5f
                setTextColor(GlassTokens.TEXT_PRIMARY)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                fontFeatureSettings = "tnum"
            }
            cell.addView(titleTv)
            cell.addView(valTv)
            proTabViews[tab] = cell to valTv
            tabRow.addView(cell, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        shell.addView(tabRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply {
            topMargin = dp(2)
        })
        return shell
    }

    private fun toggleProPanel() {
        proPanelVisible = !proPanelVisible
        if (proPanelVisible) {
            microContextRow.visibility = View.GONE
            zoomRulerShell.visibility = View.GONE
            proPanelShell.alpha = 1f
            proPanelShell.translationY = 0f
            MotionKit.animateMaskReveal(proPanelShell, originFromRight = true, durationMs = 240L)
            refreshProPanelUi()
        } else {
            proPanelShell.visibility = View.GONE
            microContextRow.visibility = View.VISIBLE
            zoomRulerShell.visibility = View.VISIBLE
            MotionKit.triggerSnapFeedback(zoomRulerShell, withHaptic = false)
        }
        refreshTopAndBottomUi()
        rootContainer.post { syncAllGlassSlotsToGl() }
    }

    private fun closeProPanelIfOpen() {
        if (proPanelVisible) toggleProPanel()
    }

    private fun applyProDialProgress(norm: Float) {
        val ms = cameraController.manualSettings
        val descA = cameraController.getPrimaryLensDescriptor()
        val supportsManual = descA?.supportsManualSensor ?: true
        val supportsMf = (descA?.minFocusDistance ?: 0f) > 0f
        when (activeProTab) {
            ProParamTab.EV -> {
                val ev = (((norm * 24f).roundToInt() - 12) * 0.25f).coerceIn(-3.0f, 3.0f)
                cameraController.updateManualSettings(ms.copy(isManualExposure = false, evCompensationSteps = ev))
            }
            ProParamTab.ISO -> {
                if (!supportsManual) {
                    showEphemeralBanner("ISO manual no soportado por este sensor")
                    return
                }
                val idx = (norm * (isoPresets.size - 1)).roundToInt().coerceIn(0, isoPresets.lastIndex)
                cameraController.updateManualSettings(ms.copy(isManualExposure = true, iso = isoPresets[idx]))
            }
            ProParamTab.SHUTTER -> {
                if (!supportsManual) {
                    showEphemeralBanner("Obturador manual no soportado por este sensor")
                    return
                }
                val idx = (norm * (shutterPresets.size - 1)).roundToInt().coerceIn(0, shutterPresets.lastIndex)
                cameraController.updateManualSettings(ms.copy(isManualExposure = true, shutterNs = shutterPresets[idx].second))
            }
            ProParamTab.WB -> {
                val all = WhiteBalancePreset.values()
                val idx = (norm * (all.size - 1)).roundToInt().coerceIn(0, all.lastIndex)
                cameraController.updateManualSettings(ms.copy(wbPreset = all[idx]))
            }
            ProParamTab.MF -> {
                if (!supportsMf) {
                    showEphemeralBanner("Enfoque manual no disponible (lente de foco fijo)")
                    return
                }
                val maxD = descA?.minFocusDistance?.coerceAtLeast(1f) ?: 10f
                val diopters = norm * maxD
                compositor.focusPeakingEnabled = true
                cameraController.updateManualSettings(ms.copy(isManualFocus = true, focusDiopters = diopters))
            }
            ProParamTab.LOCK -> Unit
        }
        refreshProPanelUi()
    }

    private fun resetActiveProParamToAuto() {
        val ms = cameraController.manualSettings
        when (activeProTab) {
            ProParamTab.EV -> cameraController.updateManualSettings(ms.copy(evCompensationSteps = 0f))
            ProParamTab.ISO, ProParamTab.SHUTTER -> cameraController.updateManualSettings(ms.copy(isManualExposure = false))
            ProParamTab.WB -> cameraController.updateManualSettings(ms.copy(wbPreset = WhiteBalancePreset.AUTO))
            ProParamTab.MF -> {
                compositor.focusPeakingEnabled = ms.focusPeakingEnabled
                cameraController.updateManualSettings(ms.copy(isManualFocus = false, focusDiopters = 0f))
            }
            ProParamTab.LOCK -> cameraController.unlockAeAfAndResumeContinuous()
        }
        refreshProPanelUi()
    }

    private fun refreshProPanelUi() {
        val ms = cameraController.manualSettings
        val descA = cameraController.getPrimaryLensDescriptor()
        val supportsManual = descA?.supportsManualSensor ?: true
        val supportsMf = (descA?.minFocusDistance ?: 0f) > 0f

        proTabViews[ProParamTab.EV]?.second?.text = if (abs(ms.evCompensationSteps) < 0.05f) "0.0" else "%+.1f".format(ms.evCompensationSteps)
        proTabViews[ProParamTab.ISO]?.second?.text = when {
            !supportsManual -> "N/A"
            ms.isManualExposure -> "${ms.iso}"
            else -> "AUTO"
        }
        val shLabel = shutterPresets.firstOrNull { it.second == ms.shutterNs }?.first ?: "1/60"
        proTabViews[ProParamTab.SHUTTER]?.second?.text = when {
            !supportsManual -> "N/A"
            ms.isManualExposure -> shLabel
            else -> "AUTO"
        }
        proTabViews[ProParamTab.WB]?.second?.text = ms.wbPreset.shortLabel
        proTabViews[ProParamTab.MF]?.second?.text = when {
            !supportsMf -> "FIJO"
            ms.isManualFocus -> "${"%.1f".format(ms.focusDiopters)}D"
            else -> "AF-C"
        }
        proTabViews[ProParamTab.LOCK]?.second?.text = if (ms.aeAfLocked) "ON" else "OFF"

        for ((tab, pair) in proTabViews) {
            val (cell, valTv) = pair
            val isSelected = tab == activeProTab
            val isSupported = when (tab) {
                ProParamTab.ISO, ProParamTab.SHUTTER -> supportsManual
                ProParamTab.MF -> supportsMf
                else -> true
            }
            cell.alpha = if (isSupported) 1f else 0.45f
            val isModified = isSupported && when (tab) {
                ProParamTab.EV -> abs(ms.evCompensationSteps) >= 0.05f
                ProParamTab.ISO, ProParamTab.SHUTTER -> ms.isManualExposure
                ProParamTab.WB -> ms.wbPreset != WhiteBalancePreset.AUTO
                ProParamTab.MF -> ms.isManualFocus
                ProParamTab.LOCK -> ms.aeAfLocked
            }
            valTv.setTextColor(
                when {
                    tab == ProParamTab.LOCK && ms.aeAfLocked -> GlassTokens.LEICA_RED
                    isModified -> GlassTokens.OPTICAL_GOLD
                    else -> GlassTokens.TEXT_PRIMARY
                }
            )
            cell.background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                if (isSelected) {
                    setColor(0x26FFFFFF)
                    setStroke(dp(1), GlassTokens.GOLD_RIM_STROKE)
                } else {
                    setColor(Color.TRANSPARENT)
                }
            }
        }

        // Update dial readout & position for activeProTab
        when (activeProTab) {
            ProParamTab.EV -> {
                val p = ((ms.evCompensationSteps + 3.0f) / 6.0f).coerceIn(0f, 1f)
                proDialView.configure(p, 24, "EV ${"%+.2f".format(ms.evCompensationSteps)}", abs(ms.evCompensationSteps) >= 0.05f)
            }
            ProParamTab.ISO -> {
                val idx = isoPresets.indexOf(ms.iso).coerceAtLeast(0)
                val p = idx.toFloat() / isoPresets.lastIndex.toFloat()
                val lbl = when {
                    !supportsManual -> "ISO NO SOPORTADO POR SENSOR"
                    ms.isManualExposure -> "ISO ${ms.iso}"
                    else -> "ISO AUTO"
                }
                proDialView.configure(p, isoPresets.lastIndex, lbl, supportsManual && ms.isManualExposure)
            }
            ProParamTab.SHUTTER -> {
                val idx = shutterPresets.indexOfFirst { it.second == ms.shutterNs }.let { if (it < 0) 6 else it }
                val p = idx.toFloat() / shutterPresets.lastIndex.toFloat()
                val lbl = when {
                    !supportsManual -> "OBTURADOR NO SOPORTADO"
                    ms.isManualExposure -> "S ${shutterPresets[idx].first}s"
                    else -> "S AUTO"
                }
                proDialView.configure(p, shutterPresets.lastIndex, lbl, supportsManual && ms.isManualExposure)
            }
            ProParamTab.WB -> {
                val all = WhiteBalancePreset.values()
                val p = ms.wbPreset.ordinal.toFloat() / all.lastIndex.toFloat()
                proDialView.configure(p, all.lastIndex, ms.wbPreset.label, ms.wbPreset != WhiteBalancePreset.AUTO)
            }
            ProParamTab.MF -> {
                val maxD = descA?.minFocusDistance?.coerceAtLeast(1f) ?: 10f
                val p = if (supportsMf) (ms.focusDiopters / maxD).coerceIn(0f, 1f) else 0f
                val lbl = when {
                    !supportsMf -> "LENTE DE FOCO FIJO"
                    ms.isManualFocus -> "MF ${"%.1f".format(ms.focusDiopters)}D (∞ ↔ Macro)"
                    else -> "PDAF CONTINUO"
                }
                proDialView.configure(p, 32, lbl, supportsMf && ms.isManualFocus)
            }
            ProParamTab.LOCK -> Unit
        }
    }

    // -------------------------------------------------------------------------
    // Synchronize the 3 persistent Liquid Glass UI capsules with GLSL Slots 0, 1, 2
    // -------------------------------------------------------------------------
    private fun syncAllGlassSlotsToGl() {
        if (!glReady) return
        fun pushSlot(slot: Int, view: View, radiusDp: Int) {
            if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
                compositor.clearGlassRegion(slot)
                return
            }
            val locView = IntArray(2)
            val locPreview = IntArray(2)
            view.getLocationInWindow(locView)
            previewTextureView.getLocationInWindow(locPreview)
            val cx = (locView[0] - locPreview[0]) + view.width * 0.5f
            val cy = (locView[1] - locPreview[1]) + view.height * 0.5f
            compositor.setGlassRegion(
                slot = slot,
                cxPx = cx,
                cyFromTopPx = cy,
                halfWPx = view.width * 0.5f,
                halfHPx = view.height * 0.5f,
                radiusPx = dp(radiusDp).toFloat(),
                alpha = view.alpha
            )
        }

        pushSlot(0, topCapsule, 22)
        if (proPanelVisible) {
            pushSlot(1, proPanelShell, 24)
        } else {
            pushSlot(1, zoomRulerShell, if (zoomRulerView.isExpandedRuler) 24 else 20)
        }
        pushSlot(2, shutterBarShell, 32)
        sheetController.syncSlot3WithCard()
    }

    // -------------------------------------------------------------------------
    // Viewfinder Gestures: Magnetic 4-Corner PiP, Contextual PiP Bar, Pinch, Tap-to-Focus + EV Sun Drag, Long-Press AE/AF Lock
    // -------------------------------------------------------------------------
    @SuppressLint("ClickableViewAccessibility")
    private fun setupViewfinderGestures() {
        var draggingPip = false
        var draggingEvSun = false
        var longPressTriggered = false
        var downX = 0f
        var downY = 0f
        var startEv = 0f
        var lastPipTapTime = 0L

        val longPressRunnable = Runnable {
            if (!draggingPip && !draggingEvSun && sheetController.activeSheet == ActiveOverlaySheet.NONE) {
                longPressTriggered = true
                window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val vw = previewTextureView.width.coerceAtLeast(1).toFloat()
                val vh = previewTextureView.height.coerceAtLeast(1).toFloat()
                val nx = (downX / vw).coerceIn(0f, 1f)
                val ny = (downY / vh).coerceIn(0f, 1f)
                cameraController.triggerTapToFocus(nx, ny, lockAfterFocus = true)
                monitorOverlay.showFocusReticle(downX, downY, locked = true, currentEv = cameraController.manualSettings.evCompensationSteps)
                refreshFloatingStatusPill()
            }
        }

        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    uiHandler.removeCallbacks(longPressRunnable)
                    val factor = detector.scaleFactor
                    if (draggingPip && compositor.dualActive && compositor.layoutMode == DualLayoutMode.PIP) {
                        compositor.pipScale = (compositor.pipScale * factor).coerceIn(0.20f, 0.46f)
                    } else {
                        val base = if (controlSecondaryZoom) cameraController.zoomRatioB else cameraController.zoomRatioA
                        val maxZ = if (controlSecondaryZoom) cameraController.getMaxZoomB() else cameraController.getMaxZoomA()
                        val minZ = if (controlSecondaryZoom) cameraController.getMinZoomB() else cameraController.getMinZoomA()
                        val next = (base * factor).coerceIn(minZ, maxZ)
                        applySelectedZoom(next)
                        if (!proPanelVisible) {
                            zoomRulerView.setZoomExternal(next, expandTemporarily = true)
                        }
                    }
                    return true
                }
            }
        )

        previewTextureView.setOnTouchListener { v, event ->
            scaleDetector.onTouchEvent(event)
            val vw = v.width.coerceAtLeast(1).toFloat()
            val vh = v.height.coerceAtLeast(1).toFloat()
            val nx = (event.x / vw).coerceIn(0f, 1f)
            val ny = (event.y / vh).coerceIn(0f, 1f)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (sheetController.activeSheet != ActiveOverlaySheet.NONE) {
                        sheetController.dismiss()
                        return@setOnTouchListener true
                    }
                    downX = event.x
                    downY = event.y
                    longPressTriggered = false
                    draggingEvSun = false
                    startEv = cameraController.manualSettings.evCompensationSteps

                    val (exactHalfW, exactHalfH) = compositor.computePipNormalizedHalfSize(vw, vh)
                    val halfW = exactHalfW * 1.12f
                    val halfH = exactHalfH * 1.12f
                    draggingPip = compositor.dualActive &&
                        compositor.layoutMode == DualLayoutMode.PIP &&
                        abs(nx - compositor.pipNormX) <= halfW &&
                        abs(ny - compositor.pipNormY) <= halfH

                    if (draggingPip) {
                        compositor.pipHighlightBoost = 1f
                        monitorOverlay.showPipSnapGuides = true
                        monitorOverlay.invalidate()
                    } else {
                        hidePipContextPill()
                        uiHandler.postDelayed(longPressRunnable, 500L)
                    }
                }

                MotionEvent.ACTION_MOVE -> {
                    val movedX = abs(event.x - downX)
                    val movedY = abs(event.y - downY)
                    if (movedX > dp(10) || movedY > dp(10)) {
                        uiHandler.removeCallbacks(longPressRunnable)
                    }

                    if (draggingPip && event.pointerCount == 1) {
                        // 100% free placement anywhere inside the screen (UI controls live above TextureView and stay unaffected!)
                        compositor.pipNormX = nx.coerceIn(0.08f, 0.92f)
                        compositor.pipNormY = ny.coerceIn(0.06f, 0.94f)
                        hidePipContextPill()
                    } else if (!draggingPip && event.pointerCount == 1 && !scaleDetector.isInProgress) {
                        // Immediate vertical drag after focusing adjusts EV exposure smoothly!
                        if (!draggingEvSun && monitorOverlay.isFocusReticleVisible() && movedY > dp(14) && movedY > movedX * 1.4f) {
                            draggingEvSun = true
                        }
                        if (draggingEvSun) {
                            val deltaEv = ((downY - event.y) / dp(80).toFloat()) * 2.0f
                            val nextEv = (startEv + deltaEv).coerceIn(-2.0f, 2.0f)
                            val ms = cameraController.manualSettings
                            cameraController.updateManualSettings(ms.copy(isManualExposure = false, evCompensationSteps = nextEv))
                            monitorOverlay.updateFocusEv(nextEv)
                        }
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    uiHandler.removeCallbacks(longPressRunnable)
                    val totalMove = abs(event.x - downX) + abs(event.y - downY)

                    if (draggingPip) {
                        compositor.pipHighlightBoost = 0f
                        monitorOverlay.showPipSnapGuides = false
                        monitorOverlay.invalidate()
                        if (totalMove < dp(12) && !scaleDetector.isInProgress) {
                            val now = System.currentTimeMillis()
                            if (now - lastPipTapTime < 320L) {
                                hapticTick()
                                hidePipContextPill()
                                compositor.swapCameras = !compositor.swapCameras
                            } else {
                                hapticTick()
                                showPipContextPillNearPip()
                            }
                            lastPipTapTime = now
                        }
                        // Leave PiP exactly where user placed it anywhere on screen (no forced corner snap-back!)
                    } else if (!draggingEvSun && !longPressTriggered && totalMove < dp(12) && !scaleDetector.isInProgress) {
                        hapticTick()
                        monitorOverlay.showFocusReticle(
                            event.x,
                            event.y,
                            locked = false,
                            currentEv = cameraController.manualSettings.evCompensationSteps
                        )
                        cameraController.triggerTapToFocus(nx, ny, lockAfterFocus = false)
                        refreshFloatingStatusPill()
                    }

                    draggingPip = false
                    draggingEvSun = false
                }
            }
            true
        }
    }

    private fun showPipContextPillNearPip() {
        if (!compositor.dualActive || compositor.layoutMode != DualLayoutMode.PIP) return
        btnPipShapeLabel.text = compositor.pipShape.label
        btnPipSizeLabel.text = when {
            compositor.pipScale < 0.27f -> "S"
            compositor.pipScale < 0.36f -> "M"
            else -> "L"
        }

        val vw = previewTextureView.width.coerceAtLeast(1)
        val vh = previewTextureView.height.coerceAtLeast(1)
        val pipCenterX = (compositor.pipNormX * vw).toInt()
        val pipCenterY = (compositor.pipNormY * vh).toInt()
        val (_, pipHalfHNorm) = compositor.computePipNormalizedHalfSize(vw.toFloat(), vh.toFloat())
        val pipHalfH = (pipHalfHNorm * vh).toInt()

        pipContextPill.visibility = View.VISIBLE
        pipContextPill.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val pillW = pipContextPill.measuredWidth.coerceAtLeast(dp(120))
        val lp = pipContextPill.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = (pipCenterX - pillW / 2).coerceIn(dp(12), (vw - pillW - dp(12)).coerceAtLeast(dp(12)))
        lp.topMargin = if (compositor.pipNormY < 0.45f) {
            pipCenterY + pipHalfH + dp(8)
        } else {
            (pipCenterY - pipHalfH - dp(42)).coerceAtLeast(topSafePx + dp(60))
        }
        pipContextPill.layoutParams = lp
        pipContextPill.alpha = 0f
        pipContextPill.animate().alpha(1f).setDuration(140L).start()
        schedulePipToolbarAutoHide()
    }

    private fun schedulePipToolbarAutoHide() {
        uiHandler.removeCallbacks(hidePipToolbarRunnable)
        uiHandler.postDelayed(hidePipToolbarRunnable, 2600L)
    }

    private fun hidePipContextPill() {
        uiHandler.removeCallbacks(hidePipToolbarRunnable)
        if (pipContextPill.visibility == View.VISIBLE) {
            pipContextPill.visibility = View.GONE
        }
    }

    // -------------------------------------------------------------------------
    // Recording, Snapshot, Settings Sheet & State Refresh
    // -------------------------------------------------------------------------
    private fun toggleVideoRecording() {
        hapticTick()
        sheetController.dismiss()
        if (videoRecorder.isRecording) {
            try { mediaActionSound?.play(MediaActionSound.STOP_VIDEO_RECORDING) } catch (_: Throwable) {}
            videoRecorder.stopRecording()
            shutterButton.setRecordingState(false)
            refreshFloatingStatusPill()
        } else {
            try { mediaActionSound?.play(MediaActionSound.START_VIDEO_RECORDING) } catch (_: Throwable) {}
            recordingStartMs = System.currentTimeMillis()
            shutterButton.setRecordingState(true)
            refreshFloatingStatusPill()
            videoRecorder.startRecording(
                saveMode = saveMode,
                dualActive = compositor.dualActive,
                quality = cameraController.qualityPreset,
                codecChoice = codecChoice,
                outputFormat = outputFormat,
                bitrateMbps = cameraController.manualSettings.bitrateMbps,
                orientationHintDegrees = (deviceOrientationDegrees - 90 + 360) % 360,
                filePrefix = cameraController.hardwareProfile?.filePrefix ?: "15TPro",
                isCamAFront = compositor.camAIsFront,
                isCamBFront = compositor.camBIsFront,
                audioNoiseMode = audioNoiseMode
            )
            uiHandler.post(timerRunnable)
        }
    }

    private fun captureStillPhoto() {
        hapticTick()
        monitorOverlay.triggerShutterFlash()
        try { mediaActionSound?.play(MediaActionSound.SHUTTER_CLICK) } catch (_: Throwable) {}
        val z = cameraController.zoomRatioA
        val isFront = cameraController.sessionMode == CameraSessionMode.SINGLE_PRO_FRONT
        val profile = cameraController.hardwareProfile
        val descA = cameraController.getPrimaryLensDescriptor()
        val mm = Xiaomi15TProOptics.estimateEquivalentMm(z, isFront, descA?.equivalent35mm)
        val ap = Xiaomi15TProOptics.estimateApertureLabel(
            zoomRatio = z,
            isFront = isFront,
            realAperture = descA?.apertures?.firstOrNull(),
            isXiaomi15TPro = profile?.isXiaomi15TPro ?: true
        )
        val ms = cameraController.manualSettings
        val expStr = if (ms.isManualExposure) {
            val shLabel = shutterPresets.firstOrNull { it.second == ms.shutterNs }?.first ?: "1/60"
            "ISO ${ms.iso}  ·  ${shLabel}s"
        } else {
            "AUTO AE  ·  EV ${"%+.1f".format(ms.evCompensationSteps)}"
        }
        val modeTag = when {
            cameraController.sessionMode == CameraSessionMode.SUPER_MOON -> "MOON"
            compositor.dualActive -> "DUAL"
            else -> "PRO"
        }
        val meta = DualGlCompositor.SnapshotMetadata(
            applyLeicaFrame = ms.leicaWatermarkEnabled,
            lensLabel = "${mm}mm  $ap  $modeTag",
            exposureLabel = expStr,
            brandTitle = profile?.watermarkTitle ?: "DUALLENS PRO",
            badgeText = profile?.watermarkBadge ?: "DUAL"
        )
        val filePrefix = profile?.filePrefix ?: "DualLens"
        val captureGlSnapshot = {
            compositor.requestSnapshot(meta) { bmp ->
                if (bmp != null) {
                    val item = videoRecorder.saveSnapshotBitmap(bmp, filePrefix)
                    uiHandler.post {
                        if (item != null) {
                            recentSavedItems.add(0, item)
                            refreshGalleryThumbnail()
                            if (!ms.rawDngEnabled) {
                                showEphemeralBanner("Foto JPG guardada")
                            }
                        }
                    }
                }
            }
        }

        // In single-camera mode with clean Neutral profile (no live GPU filter/beauty/Super Moon),
        // capture native full sensor resolution JPEG via Camera2 ImageReader; fall back to GL snapshot otherwise.
        val useNativeJpeg = !compositor.dualActive &&
            !cameraController.activeIsHighSpeed &&
            compositor.colorProfile == LeicaColorProfile.NATURAL &&
            ms.beautyStrength <= 0.01f &&
            !ms.superMoonMode

        if (useNativeJpeg) {
            val forceVerticalFrontPhoto = isFront && (deviceOrientationDegrees == 0 || deviceOrientationDegrees == 180)
            cameraController.captureHighResJpeg(
                deviceOrientationDegrees = deviceOrientationDegrees,
                onCaptured = { jpegBytes ->
                    thread(isDaemon = true) {
                        val item = videoRecorder.saveJpegBytes(
                            jpegBytes = jpegBytes,
                            frameMeta = meta,
                            forceVerticalPortrait = forceVerticalFrontPhoto,
                            filePrefix = filePrefix
                        )
                        uiHandler.post {
                            if (!isFinishing && !isDestroyed) {
                                if (item != null) {
                                    recentSavedItems.add(0, item)
                                    refreshGalleryThumbnail()
                                    if (!ms.rawDngEnabled) {
                                        showEphemeralBanner("Foto HD nativa guardada")
                                    }
                                } else {
                                    captureGlSnapshot()
                                }
                            }
                        }
                    }
                },
                onFallback = { captureGlSnapshot() }
            )
        } else {
            captureGlSnapshot()
        }

        // Parallel real hardware 12/14-bit RAW DNG capture when enabled!
        if (ms.rawDngEnabled) {
            cameraController.captureRawDng(
                onCaptured = { chars, result, rawImg ->
                    thread(isDaemon = true) {
                        val rawItem = videoRecorder.saveRawDngImage(
                            characteristics = chars,
                            captureResult = result,
                            rawImage = rawImg,
                            deviceOrientationDegrees = deviceOrientationDegrees,
                            filePrefix = filePrefix
                        )
                        uiHandler.post {
                            if (!isFinishing && !isDestroyed) {
                                if (rawItem != null) {
                                    recentSavedItems.add(0, rawItem)
                                    refreshGalleryThumbnail()
                                    showEphemeralBanner("Foto JPG + RAW (.dng) guardadas", 2400L)
                                } else {
                                    showEphemeralBanner("Foto JPG guardada (error al escribir DNG)")
                                }
                            }
                        }
                    }
                },
                onUnavailable = { reason ->
                    uiHandler.post {
                        if (!isFinishing && !isDestroyed) {
                            showEphemeralBanner(reason, 2600L)
                        }
                    }
                }
            )
        }
    }

    private fun computeDockClearancePx(): Int {
        val measuredDock = if (::bottomDockWrapper.isInitialized) bottomDockWrapper.height else 0
        return maxOf(measuredDock, bottomSafePx + dp(164)) + dp(10)
    }

    private fun openGallerySheetElevated() {
        val topClear = topSafePx + dp(58)
        val dockClear = computeDockClearancePx()
        thread(isDaemon = true) {
            val fresh = videoRecorder.queryRecentAppMedia(24)
            uiHandler.post {
                if (isFinishing || isDestroyed) return@post
                recentSavedItems.clear()
                recentSavedItems.addAll(fresh)
                refreshGalleryThumbnail()
                sheetController.showGallerySheet(
                    topClearancePx = topClear,
                    bottomDockClearancePx = dockClear,
                    items = recentSavedItems,
                    onOpenPreview = { item -> launchMediaPreview(item) },
                    onDeleteRequested = { item -> handleGalleryDeleteRequest(item) }
                )
            }
        }
    }

    private fun launchMediaPreview(item: DualVideoRecorder.SavedMediaItem) {
        try {
            val previewIntent = Intent(this, MediaPreviewActivity::class.java).apply {
                putExtra(MediaPreviewActivity.EXTRA_URI, item.uri.toString())
                putExtra(MediaPreviewActivity.EXTRA_IS_VIDEO, item.isVideo)
                putExtra(MediaPreviewActivity.EXTRA_TITLE, item.displayName)
                putExtra(MediaPreviewActivity.EXTRA_ROLE, item.roleLabel)
            }
            @Suppress("DEPRECATION")
            startActivityForResult(previewIntent, REQ_MEDIA_PREVIEW)
        } catch (_: Throwable) {
            Toast.makeText(this, "No se pudo abrir ${item.displayName}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleGalleryDeleteRequest(item: DualVideoRecorder.SavedMediaItem) {
        thread(isDaemon = true) {
            when (val res = videoRecorder.deleteMediaItem(item.uri)) {
                is DualVideoRecorder.DeleteResult.Deleted -> {
                    uiHandler.post {
                        if (!isFinishing && !isDestroyed) {
                            onMediaItemDeletedLocally(item.uri.toString(), reopenGallery = true)
                        }
                    }
                }
                is DualVideoRecorder.DeleteResult.NeedsUserApproval -> {
                    uiHandler.post {
                        if (!isFinishing && !isDestroyed) {
                            pendingDeleteItem = item
                            try {
                                @Suppress("DEPRECATION")
                                startIntentSenderForResult(
                                    res.intentSender,
                                    REQ_SYSTEM_DELETE_MEDIA,
                                    null,
                                    0,
                                    0,
                                    0
                                )
                            } catch (_: Throwable) {
                                pendingDeleteItem = null
                                Toast.makeText(this, "No se pudo confirmar la eliminación", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                is DualVideoRecorder.DeleteResult.Failed -> {
                    uiHandler.post {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this, res.reason, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    private fun onMediaItemDeletedLocally(deletedUriStr: String, reopenGallery: Boolean) {
        recentSavedItems.removeAll { it.uri.toString() == deletedUriStr }
        refreshGalleryThumbnail()
        showEphemeralBanner("Archivo eliminado")
        if (reopenGallery && sheetController.activeSheet == ActiveOverlaySheet.GALLERY_SHEET) {
            sheetController.dismiss()
            uiHandler.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    sheetController.showGallerySheet(
                        topClearancePx = topSafePx + dp(58),
                        bottomDockClearancePx = computeDockClearancePx(),
                        items = recentSavedItems,
                        onOpenPreview = { item -> launchMediaPreview(item) },
                        onDeleteRequested = { item -> handleGalleryDeleteRequest(item) }
                    )
                }
            }, 170L)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MEDIA_PREVIEW && resultCode == MediaPreviewActivity.RESULT_DELETED) {
            val uriStr = data?.getStringExtra(MediaPreviewActivity.EXTRA_DELETED_URI)
            if (!uriStr.isNullOrEmpty()) {
                onMediaItemDeletedLocally(uriStr, reopenGallery = false)
            }
        } else if (requestCode == REQ_SYSTEM_DELETE_MEDIA) {
            val item = pendingDeleteItem
            pendingDeleteItem = null
            if (resultCode == RESULT_OK && item != null) {
                onMediaItemDeletedLocally(item.uri.toString(), reopenGallery = true)
            }
        }
    }

    private fun loadPersistedGalleryAsync() {
        thread(isDaemon = true) {
            val fresh = videoRecorder.queryRecentAppMedia(24)
            if (fresh.isNotEmpty()) {
                uiHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        mergeSavedMedia(fresh)
                        refreshGalleryThumbnail()
                    }
                }
            }
        }
    }

    private fun mergeSavedMedia(queried: List<DualVideoRecorder.SavedMediaItem>) {
        val byUri = linkedMapOf<String, DualVideoRecorder.SavedMediaItem>()
        for (item in recentSavedItems) byUri[item.uri.toString()] = item
        for (item in queried) {
            if (!byUri.containsKey(item.uri.toString())) {
                byUri[item.uri.toString()] = item
            }
        }
        recentSavedItems.clear()
        recentSavedItems.addAll(byUri.values.sortedByDescending { it.dateAddedSec }.take(28))
    }

    private fun openSettingsSheet() {
        sheetController.showSettingsBottomSheet(
            topClearancePx = topSafePx + dp(58),
            bottomDockClearancePx = computeDockClearancePx(),
            cb = LiquidBottomSheetController.SettingsCallbacks(
                getSaveMode = { saveMode },
                setSaveMode = {
                    saveMode = it
                    refreshTopAndBottomUi()
                },
                getOutputFormat = { outputFormat },
                setOutputFormat = { fmt ->
                    outputFormat = fmt
                    refreshTopAndBottomUi()
                    showEphemeralBanner("${fmt.label} · ${cameraController.qualityPreset.shortBadge}")
                },
                getQuality = { cameraController.qualityPreset },
                setQuality = { q ->
                    val mode = cameraController.sessionMode
                    val isDual = mode == CameraSessionMode.DUAL_BACK_FRONT || mode == CameraSessionMode.DUAL_REAR_LENSES
                    cameraController.configureSession(mode, q)
                    refreshTopAndBottomUi()
                    if (isDual && q.singleCameraOnly) {
                        showEphemeralBanner("${q.shortBadge} en ${outputFormat.shortBadge} (cambia a Pro Única para máximo FPS/8K)", 2600L)
                    } else {
                        showEphemeralBanner("${q.shortBadge} · ${outputFormat.shortBadge}")
                    }
                },
                getCodec = { codecChoice },
                setCodec = {
                    codecChoice = it
                    refreshTopAndBottomUi()
                },
                getBitrate = { cameraController.manualSettings.bitrateMbps },
                setBitrate = { br ->
                    cameraController.updateManualSettings(cameraController.manualSettings.copy(bitrateMbps = br))
                },
                getStabilization = { cameraController.stabilizationMode },
                setStabilization = { stab ->
                    cameraController.setStabilization(stab)
                    showEphemeralBanner("Estabilización: ${stab.label}")
                },
                getAudioNoiseMode = { audioNoiseMode },
                setAudioNoiseMode = { mode ->
                    audioNoiseMode = mode
                    refreshTopAndBottomUi()
                    showEphemeralBanner("Audio: ${mode.label}")
                },
                getManual = { cameraController.manualSettings },
                updateManual = { next, reopen ->
                    cameraController.updateManualSettings(next, requiresReopen = reopen)
                    refreshTopAndBottomUi()
                },
                getMonitors = {
                    LiquidBottomSheetController.MonitorToggleState(
                        grid = monitorOverlay.showGrid,
                        horizon = monitorOverlay.showHorizon,
                        histogram = monitorOverlay.showHistogram,
                        audioVu = monitorOverlay.showAudioMeter,
                        zebras = compositor.zebrasEnabled,
                        peaking = compositor.focusPeakingEnabled
                    )
                },
                updateMonitors = { st ->
                    monitorOverlay.showGrid = st.grid
                    monitorOverlay.showHorizon = st.horizon
                    monitorOverlay.showHistogram = st.histogram
                    monitorOverlay.showAudioMeter = st.audioVu
                    compositor.histogramEnabled = st.histogram
                    compositor.zebrasEnabled = st.zebras
                    compositor.focusPeakingEnabled = st.peaking
                    monitorOverlay.invalidate()
                    refreshTopAndBottomUi()
                },
                getCapabilities = {
                    val desc = cameraController.getPrimaryLensDescriptor()
                    LiquidBottomSheetController.HardwareCapabilities(
                        supportsRaw = desc?.supportsRaw ?: false,
                        supportsHlg10 = desc?.supportsHlg10 ?: false,
                        supports8k = desc?.supports8kVideo ?: false,
                        supports4k120 = desc?.supports4k120 ?: false,
                        supportsHighSpeed120 = desc?.supportsHighSpeed120 ?: false,
                        supportsTorch = (desc?.lensFacing ?: CameraCharacteristics.LENS_FACING_BACK) == CameraCharacteristics.LENS_FACING_BACK,
                        supportsNativeNoiseSuppressor = try { NoiseSuppressor.isAvailable() } catch (_: Throwable) { false }
                    )
                },
                getHwReport = {
                    val profile = cameraController.hardwareProfile ?: profiler.inspectHardware()
                    val base = profiler.formatDiagnosticReport(profile)
                    val hsState = if (cameraController.activeIsHighSpeed) "High-Speed (${cameraController.activeAchievedFps}fps)" else "Regular (${cameraController.activeAchievedFps}fps)"
                    val dualState = if (cameraController.isDualHardwareSupported) "Disponible" else "No soportado (Modo Único)"
                    "$base\n\nFlujos Activos GL:\n• Cám A (Trasera): ${compositor.camAFrameCount} frames\n• Cám B (Frontal/2ª): ${compositor.camBFrameCount} frames\n• Sesión activa: $hsState · Dual: $dualState\n• Audio activo: ${audioNoiseMode.label} (${audioNoiseMode.shortBadge})\n• Formato activo: ${outputFormat.label} · ${cameraController.qualityPreset.shortBadge}\n• Liquid Glass GPU: ${if (compositor.isGlassBackdropActive) "Activo 60fps" else "Fallback Drawable"}"
                },
                onOpenPrivacyPolicy = {
                    sheetController.showPrivacySecuritySheet(
                        topClearancePx = topSafePx + dp(58),
                        bottomDockClearancePx = computeDockClearancePx()
                    )
                }
            )
        )
    }

    private fun applySelectedZoom(ratio: Float) {
        if (controlSecondaryZoom) {
            cameraController.setZoomB(ratio)
        } else {
            cameraController.setZoomA(ratio)
        }
        refreshTopAndBottomUi()
    }

    private fun syncZoomRulerFromController() {
        val z = if (controlSecondaryZoom) cameraController.zoomRatioB else cameraController.zoomRatioA
        val minZ = if (controlSecondaryZoom) cameraController.getMinZoomB() else cameraController.getMinZoomA()
        val maxZ = if (controlSecondaryZoom) cameraController.getMaxZoomB() else cameraController.getMaxZoomA()
        zoomRulerView.setZoomBounds(minZ, maxZ)
        zoomRulerView.setZoomExternal(z)
    }

    private fun refreshTopAndBottomUi() {
        val mode = cameraController.sessionMode
        val isDualMode = mode == CameraSessionMode.DUAL_BACK_FRONT || mode == CameraSessionMode.DUAL_REAR_LENSES
        val ms = cameraController.manualSettings

        btnTopMode.text = mode.shortLabel
        btnTopLayoutContainer.visibility = if (isDualMode) View.VISIBLE else View.GONE
        labelTopLayout.text = compositor.layoutMode.shortLabel
        iconTopLayout.iconType = when (compositor.layoutMode) {
            DualLayoutMode.PIP -> VectorIconType.PIP_LAYOUT
            DualLayoutMode.SPLIT_VERTICAL -> VectorIconType.SPLIT_VERTICAL
            DualLayoutMode.SPLIT_HORIZONTAL -> VectorIconType.SPLIT_HORIZONTAL
            DualLayoutMode.FULL_PRIMARY -> VectorIconType.SINGLE_FRAME
        }
        iconTopLayout.invalidate()

        val beautySuffix = if (ms.beautyStrength > 0.01f) "·B" else ""
        labelTopLeica.text = "${compositor.colorProfile.shortBadge}$beautySuffix"
        (dotTopLeica.background as? GradientDrawable)?.setColor(compositor.colorProfile.dotColor)

        val anyMonitorOrTorch = ms.torchEnabled || ms.rawDngEnabled || compositor.zebrasEnabled ||
            compositor.focusPeakingEnabled || monitorOverlay.showHistogram || monitorOverlay.showHorizon
        iconTopSettings.showAccentDot = anyMonitorOrTorch
        iconTopSettings.invalidate()

        btnSnapPhotoIcon.showAccentDot = ms.rawDngEnabled
        btnSnapPhotoIcon.invalidate()

        // Micro-context row: always visible showing Save Mode + Format + Resolution + Audio Voice NR cleanly
        btnSaveModePill.visibility = View.VISIBLE
        val audioTag = if (audioNoiseMode != AudioNoiseReductionMode.OFF) " · ${audioNoiseMode.shortBadge}" else ""
        labelSaveMode.text = if (isDualMode) {
            "${saveMode.shortLabel} · ${outputFormat.shortBadge} · ${cameraController.qualityPreset.shortBadge}$audioTag"
        } else {
            val rawTxt = if (ms.rawDngEnabled) " · RAW" else ""
            "${cameraController.qualityPreset.shortBadge} · ${outputFormat.shortBadge}$rawTxt$audioTag"
        }
        (dotSaveMode.background as? GradientDrawable)?.setColor(
            when (outputFormat) {
                VideoOutputFormat.MP4_CINEMA_MASTER -> GlassTokens.LEICA_RED
                VideoOutputFormat.WEBM_VP9_OPUS -> GlassTokens.EMERALD_READY
                VideoOutputFormat.MP4_STANDARD -> GlassTokens.OPTICAL_GOLD
            }
        )

        val activeZoom = if (controlSecondaryZoom) cameraController.zoomRatioB else cameraController.zoomRatioA
        val isFrontTarget = (controlSecondaryZoom && mode == CameraSessionMode.DUAL_BACK_FRONT) ||
            (!controlSecondaryZoom && mode == CameraSessionMode.SINGLE_PRO_FRONT)
        val activeDesc = if (controlSecondaryZoom) cameraController.getSecondaryLensDescriptor() else cameraController.getPrimaryLensDescriptor()
        val is15TPro = cameraController.hardwareProfile?.isXiaomi15TPro ?: true
        val mm = Xiaomi15TProOptics.estimateEquivalentMm(activeZoom, isFrontTarget, activeDesc?.equivalent35mm)
        val ap = Xiaomi15TProOptics.estimateApertureLabel(
            zoomRatio = activeZoom,
            isFront = isFrontTarget,
            realAperture = activeDesc?.apertures?.firstOrNull(),
            isXiaomi15TPro = is15TPro
        )
        if (mm != lastDisplayedFocalMm) {
            lastDisplayedFocalMm = mm
            labelOpticsFocal.animateToInt(mm, suffix = "mm $ap", durationMs = 200L)
        } else {
            labelOpticsFocal.setImmediateInt(mm, suffix = "mm $ap")
        }

        badgeZoomTarget.visibility = if (isDualMode) View.VISIBLE else View.GONE
        badgeZoomTarget.text = if (controlSecondaryZoom) "B" else "A"
        (badgeZoomTarget.background as? GradientDrawable)?.setColor(
            if (controlSecondaryZoom) GlassTokens.OPTICAL_GOLD else GlassTokens.ACTIVE_PILL_LIGHT
        )

        val hasManualPro = ms.isManualExposure || ms.isManualFocus || ms.wbPreset != WhiteBalancePreset.AUTO || abs(ms.evCompensationSteps) >= 0.05f
        btnProToggle.setTextColor(if (proPanelVisible || hasManualPro) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY)
        btnProToggle.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            if (proPanelVisible) {
                setColor(GlassTokens.GOLD_GLASS_FILL)
                setStroke(dp(1), GlassTokens.GOLD_RIM_STROKE)
            } else {
                setColor(GlassTokens.SUBTLE_PILL_FILL)
                setStroke(dp(1), if (hasManualPro) GlassTokens.GOLD_RIM_STROKE else GlassTokens.SUBTLE_PILL_STROKE)
            }
        }

        if (proPanelVisible) {
            refreshProPanelUi()
        }
        rootContainer.post { syncAllGlassSlotsToGl() }
    }

    private fun showEphemeralBanner(msg: String, durationMs: Long = 1800L) {
        if (videoRecorder.isRecording) return
        ephemeralMessage = msg
        refreshFloatingStatusPill()
        uiHandler.removeCallbacks(hideEphemeralStatusRunnable)
        uiHandler.postDelayed({
            ephemeralMessage = null
            refreshFloatingStatusPill()
        }, durationMs)
    }

    private fun refreshFloatingStatusPill() {
        when {
            videoRecorder.isRecording -> {
                val sec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt()
                val m = sec / 60
                val s = sec % 60
                val outTag = if (compositor.dualActive) {
                    "${saveMode.shortLabel} · ${cameraController.qualityPreset.shortBadge} · ${outputFormat.shortBadge}"
                } else {
                    "${cameraController.qualityPreset.shortBadge} · ${outputFormat.shortBadge}"
                }
                floatingStatusPill.visibility = View.VISIBLE
                floatingStatusPill.background = LiquidGlassDrawable(
                    cornerRadiusPx = dp(12).toFloat(),
                    glBackdropBacked = { false },
                    customTintColor = 0xAA3A060E.toInt(),
                    customRimColor = 0xB8E2001A.toInt()
                )
                floatingStatusDot.visibility = View.VISIBLE
                floatingStatusDot.alpha = if (recDotPulseOn) 1f else 0.25f
                (floatingStatusDot.background as? GradientDrawable)?.setColor(GlassTokens.LEICA_RED)
                floatingStatusText.text = "%02d:%02d  ·  %s".format(m, s, outTag)
                floatingStatusText.setTextColor(GlassTokens.TEXT_PRIMARY)
            }

            cameraController.manualSettings.aeAfLocked -> {
                floatingStatusPill.visibility = View.VISIBLE
                floatingStatusPill.background = LiquidGlassDrawable(
                    cornerRadiusPx = dp(12).toFloat(),
                    glBackdropBacked = { false },
                    customTintColor = 0xB018150A.toInt(),
                    customRimColor = GlassTokens.GOLD_RIM_STROKE
                )
                floatingStatusDot.visibility = View.VISIBLE
                floatingStatusDot.alpha = 1f
                (floatingStatusDot.background as? GradientDrawable)?.setColor(GlassTokens.OPTICAL_GOLD)
                floatingStatusText.text = "AE/AF LOCK · Tocar para liberar"
                floatingStatusText.setTextColor(GlassTokens.OPTICAL_GOLD)
            }

            !ephemeralMessage.isNullOrEmpty() -> {
                floatingStatusPill.visibility = View.VISIBLE
                floatingStatusPill.background = LiquidGlassDrawable(
                    cornerRadiusPx = dp(12).toFloat(),
                    glBackdropBacked = { false },
                    customTintColor = 0xA811141C.toInt()
                )
                floatingStatusDot.visibility = View.VISIBLE
                floatingStatusDot.alpha = 1f
                (floatingStatusDot.background as? GradientDrawable)?.setColor(
                    if (compositor.dualActive) GlassTokens.EMERALD_READY else GlassTokens.OPTICAL_GOLD
                )
                floatingStatusText.text = ephemeralMessage
                floatingStatusText.setTextColor(GlassTokens.TEXT_PRIMARY)
            }

            else -> {
                floatingStatusPill.visibility = View.GONE
            }
        }
    }

    private fun refreshGalleryThumbnail() {
        val count = recentSavedItems.size
        if (count == 0) {
            galleryCountBadge.visibility = View.GONE
            galleryThumbImage.visibility = View.GONE
            galleryPlaceholderIcon.visibility = View.VISIBLE
            return
        }
        galleryCountBadge.visibility = View.VISIBLE
        galleryCountBadge.text = if (count > 9) "9+" else count.toString()

        val latest = recentSavedItems.first()
        thread(isDaemon = true) {
            val bmp = loadTinyThumbnail(latest.uri, latest.isVideo)
            if (bmp != null) {
                uiHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        galleryThumbImage.setImageBitmap(bmp)
                        galleryThumbImage.visibility = View.VISIBLE
                        galleryPlaceholderIcon.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun loadTinyThumbnail(uri: Uri, isVideo: Boolean): Bitmap? {
        return try {
            if (isVideo) {
                val mmr = MediaMetadataRetriever()
                mmr.setDataSource(this, uri)
                val frame = mmr.getFrameAtTime(200_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                mmr.release()
                frame?.let { Bitmap.createScaledBitmap(it, 128, 128, true) }
            } else {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun createCapsuleHairlineDivider(): View =
        View(this).apply {
            setBackgroundColor(GlassTokens.DIVIDER_HAIRLINE)
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(16))
        }

    private fun hapticTick() {
        window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        val gx = event.values[0]
        val gy = event.values[1]
        val roll = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
        monitorOverlay.horizonRollDeg = roll
        if (monitorOverlay.showHorizon) {
            monitorOverlay.postInvalidateOnAnimation()
        }

        // Subtle gyroscopic micro-parallax depth on floating Glassmorphism HUD capsules
        if (::parallaxController.isInitialized && ::topCapsule.isInitialized &&
            sheetController.activeSheet == ActiveOverlaySheet.NONE
        ) {
            parallaxController.updateFromGravity(
                gx,
                gy,
                listOf(
                    topCapsule to 0.65f,
                    microContextRow to 0.40f,
                    zoomRulerShell to 0.35f
                )
            )
        }

        // Hysteresis prevents jitter near 45° or when phone lies flat on a table
        val nextOrient = when {
            abs(gx) > abs(gy) * 1.25f && gx > 4.2f -> 0    // Landscape-Left
            abs(gx) > abs(gy) * 1.25f && gx < -4.2f -> 180 // Landscape-Right
            abs(gy) > abs(gx) * 1.25f && gy < -4.2f -> 270 // Upside-down portrait
            abs(gy) > abs(gx) * 1.25f && gy > 4.2f -> 90   // Normal upright portrait
            else -> deviceOrientationDegrees
        }
        if (nextOrient != deviceOrientationDegrees) {
            deviceOrientationDegrees = nextOrient
            if (::compositor.isInitialized) {
                compositor.deviceOrientationDegrees = nextOrient
            }
            if (::monitorOverlay.isInitialized) {
                monitorOverlay.deviceOrientationDegrees = nextOrient
                monitorOverlay.showFrontVerticalGuide =
                    (cameraController.sessionMode == CameraSessionMode.SINGLE_PRO_FRONT) &&
                    (nextOrient == 0 || nextOrient == 180)
                monitorOverlay.postInvalidateOnAnimation()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
