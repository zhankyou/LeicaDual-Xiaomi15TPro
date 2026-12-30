package com.hyperdualcam.xiaomi15tpro

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaActionSound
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
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.app.Activity
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

class MainActivity : Activity(), SensorEventListener {

    companion object {
        private const val REQ_CAMERA_AND_AUDIO = 1001
    }

    private lateinit var profiler: CameraHardwareProfiler
    private lateinit var compositor: DualGlCompositor
    private lateinit var cameraController: DualCamera2Controller
    private lateinit var videoRecorder: DualVideoRecorder

    private lateinit var rootContainer: FrameLayout
    private lateinit var previewTextureView: TextureView
    private lateinit var monitorOverlay: ProMonitorOverlayView

    // Top bar pills
    private lateinit var btnSessionMode: TextView
    private lateinit var btnLayoutMode: TextView
    private lateinit var btnPipShape: TextView
    private lateinit var btnColorProfile: TextView
    private lateinit var btnStabilization: TextView
    private lateinit var btnTorch: TextView
    private lateinit var btnSettingsGear: TextView

    // Bottom optical & Pro panels
    private lateinit var proDrawerContainer: LinearLayout
    private lateinit var focalRowContainer: LinearLayout
    private lateinit var btnMasterLensToggle: TextView
    private lateinit var btnZoomTargetToggle: TextView
    private lateinit var zoomValueLabel: TextView
    private lateinit var zoomSeekBar: SeekBar

    // Bottom shutter dock
    private lateinit var btnGalleryQuick: TextView
    private lateinit var btnSwapCams: TextView
    private lateinit var shutterOuterFrame: FrameLayout
    private lateinit var shutterInnerCore: View
    private lateinit var btnSnapshotPhoto: TextView
    private lateinit var btnToggleProDrawer: TextView

    // Manual Pro labels
    private lateinit var btnExpAutoManual: TextView
    private lateinit var btnIsoCycle: TextView
    private lateinit var btnShutterCycle: TextView
    private lateinit var btnWbCycle: TextView
    private lateinit var btnAeAfLock: TextView
    private lateinit var btnFocusMode: TextView
    private lateinit var evLabel: TextView
    private lateinit var focusSliderRow: LinearLayout

    // App state
    private var saveMode: RecordSaveMode = RecordSaveMode.COMBINED_SINGLE_MP4
    private var codecChoice: VideoCodecChoice = VideoCodecChoice.HEVC_H265
    private var showMasterLenses: Boolean = false
    private var controlSecondaryZoom: Boolean = false
    private var proDrawerVisible: Boolean = false
    private var glReady: Boolean = false
    private var surfaceAvailable: Boolean = false

    private val recentSavedItems = mutableListOf<DualVideoRecorder.SavedMediaItem>()
    private var deviceOrientationDegrees: Int = 90
    private var recordingStartMs: Long = 0L
    private val uiHandler = Handler(Looper.getMainLooper())
    private var sensorManager: SensorManager? = null
    private var gravitySensor: Sensor? = null
    private var mediaActionSound: MediaActionSound? = null

    private val isoPresets = listOf(50, 100, 200, 400, 800, 1600, 3200, 6400)
    private val shutterPresets = listOf(
        "1/4000s" to 250_000L,
        "1/2000s" to 500_000L,
        "1/1000s" to 1_000_000L,
        "1/500s" to 2_000_000L,
        "1/250s" to 4_000_000L,
        "1/125s" to 8_000_000L,
        "1/60s" to 16_666_666L,
        "1/50s" to 20_000_000L,
        "1/30s" to 33_333_333L
    )

    private val timerRunnable = object : Runnable {
        override fun run() {
            if (videoRecorder.isRecording) {
                val sec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).toInt()
                monitorOverlay.recordingElapsedSec = sec
                monitorOverlay.invalidate()
                uiHandler.postDelayed(this, 500L)
            }
        }
    }

    private var cameraPipelineStarted: Boolean = false
    private var requestedRuntimePermsOnce: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onActiveStateChanged = { dualLive, statusText ->
                uiHandler.post {
                    if (::monitorOverlay.isInitialized && !isFinishing && !isDestroyed) {
                        monitorOverlay.isDualLive = dualLive
                        monitorOverlay.statusPillText = statusText
                        refreshMetadataHud()
                        refreshAllPills()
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
                    monitorOverlay.postInvalidateOnAnimation()
                }
            },
            onRecordingSaved = { saved ->
                uiHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        recentSavedItems.addAll(0, saved)
                        updateShutterVisualState(false)
                        btnGalleryQuick.text = "▶ ${recentSavedItems.size}"
                        val summary = if (saved.size > 1) {
                            "Guardados 2 MP4 separados en Películas/HyperDualCam"
                        } else {
                            "Guardado: ${saved.first().displayName}"
                        }
                        Toast.makeText(this, summary, Toast.LENGTH_LONG).show()
                    }
                }
            },
            onRecorderError = { err ->
                uiHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        updateShutterVisualState(false)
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

        // Build and attach view hierarchy FIRST before touching WindowInsetsController on HyperOS
        buildCinemaUi()
        setupPreviewTouchGestures()
        window.decorView.post { configureFullscreenWindow() }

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
                ensurePermissionsAndStart()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        window.decorView.post { configureFullscreenWindow() }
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
    }

    override fun onPause() {
        try {
            sensorManager?.unregisterListener(this)
        } catch (_: Throwable) {
        }
        if (videoRecorder.isRecording) {
            videoRecorder.stopRecording()
            updateShutterVisualState(false)
        }
        videoRecorder.stopAudioMeterMonitor()
        cameraPipelineStarted = false
        cameraController.stop()
        super.onPause()
    }

    override fun onDestroy() {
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
                    "Concede permiso de Cámara para activar las ópticas del Xiaomi 15T Pro",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun configureFullscreenWindow() {
        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.let { ctrl ->
                    ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    ctrl.systemBarsBehavior =
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        or View.SYSTEM_UI_FLAG_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    )
            }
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
        refreshAllPills()
        rebuildFocalPresetButtons()
    }

    // -------------------------------------------------------------------------
    // Cinema Leica Pro UI Construction
    // -------------------------------------------------------------------------
    private fun buildCinemaUi() {
        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#08090B"))
        }

        // 1. Live OpenGL Preview TextureView
        previewTextureView = TextureView(this).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    surfaceAvailable = true
                    if (glReady) {
                        compositor.attachPreviewSurface(st, w, h)
                    }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                    compositor.updatePreviewSize(w, h)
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
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // 2. Pro Monitor Overlay (Grid, Horizon, Histogram, Audio VU, REC timer)
        monitorOverlay = ProMonitorOverlayView(this)
        rootContainer.addView(
            monitorOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // 3. Top Control Bar (Scrollable horizontal pill strip for 1-hand access)
        val topBarWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(38), dp(10), dp(10))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(205, 8, 9, 12), Color.TRANSPARENT)
            )
        }
        val topScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        btnSessionMode = createTopChip("DUAL B+F", isAccentRed = true) { showSessionModeDialog() }
        btnLayoutMode = createTopChip("PiP") { cycleLayoutMode() }
        btnPipShape = createTopChip("Borde Curvo") { cyclePipShape() }
        btnColorProfile = createTopChip("LEICA VIV", isGold = true) { showLeicaProfileDialog() }
        btnStabilization = createTopChip("OIS+EIS") { cycleStabilizationMode() }
        btnTorch = createTopChip("⚡ OFF") { toggleTorch() }
        btnSettingsGear = createTopChip("⚙ AJUSTES / HW") { showMasterSettingsDialog() }

        listOf(
            btnSessionMode,
            btnLayoutMode,
            btnPipShape,
            btnColorProfile,
            btnStabilization,
            btnTorch,
            btnSettingsGear
        ).forEach { chip ->
            topRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(7) })
        }
        topScroll.addView(topRow)
        topBarWrapper.addView(topScroll)
        rootContainer.addView(
            topBarWrapper,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        // 4. Bottom Dock (Pro Manual Drawer + Leica Optical Bar + Shutter Controls)
        val bottomWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(28))
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(
                    Color.argb(235, 8, 9, 12),
                    Color.argb(185, 8, 9, 12),
                    Color.TRANSPARENT
                )
            )
        }

        // 4a. Collapsible Manual Pro Controls Drawer
        proDrawerContainer = buildManualProDrawer()
        proDrawerContainer.visibility = View.GONE
        bottomWrapper.addView(proDrawerContainer)

        // 4b. Optical Zoom & Leica Master-Lens Bar
        val opticsHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(6))
        }
        btnMasterLensToggle = createMiniBadge("ÓPTICAS 15T") {
            hapticTick()
            showMasterLenses = !showMasterLenses
            btnMasterLensToggle.text = if (showMasterLenses) "MASTER LENS" else "ÓPTICAS 15T"
            styleChip(btnMasterLensToggle, activeGold = showMasterLenses)
            rebuildFocalPresetButtons()
        }
        btnZoomTargetToggle = createMiniBadge("CÁM A") {
            hapticTick()
            controlSecondaryZoom = !controlSecondaryZoom
            btnZoomTargetToggle.text = if (controlSecondaryZoom) "CÁM B" else "CÁM A"
            styleChip(btnZoomTargetToggle, activeRed = controlSecondaryZoom)
            syncZoomUiFromController()
        }
        zoomValueLabel = TextView(this).apply {
            text = "1.0x · 23mm f/1.62"
            setTextColor(Color.parseColor("#F5C451"))
            textSize = 12f
            typeface = Typeface.create("monospace", Typeface.BOLD)
            gravity = Gravity.END
        }
        opticsHeaderRow.addView(btnMasterLensToggle)
        opticsHeaderRow.addView(
            btnZoomTargetToggle,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(6) }
        )
        opticsHeaderRow.addView(
            zoomValueLabel,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        bottomWrapper.addView(opticsHeaderRow)

        val focalScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        focalRowContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        focalScroll.addView(focalRowContainer)
        bottomWrapper.addView(
            focalScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        )
        rebuildFocalPresetButtons()

        // Smooth Zoom Slider
        zoomSeekBar = SeekBar(this).apply {
            max = 1000
            progress = 120
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    // Non-linear mapping: 0..1000 -> 0.6x .. 15.0x for ultra-smooth 0.6x-5x precision
                    val t = progress / 1000f
                    val ratio = if (t <= 0.5f) {
                        0.6f + (t / 0.5f) * 4.4f // 0.6x .. 5.0x in first half!
                    } else {
                        5.0f + ((t - 0.5f) / 0.5f) * 10.0f // 5.0x .. 15.0x in second half
                    }
                    applySelectedZoom(ratio)
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        bottomWrapper.addView(
            zoomSeekBar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        )

        // 4c. Main Shutter & Action Dock
        val dockRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        btnGalleryQuick = createDockActionButton("▶ 0") { openQuickGalleryDialog() }
        btnSwapCams = createDockActionButton("⇄ A/B") {
            hapticTick()
            if (cameraController.sessionMode == CameraSessionMode.DUAL_REAR_LENSES) {
                cameraController.cycleRearLensPair()
            } else {
                compositor.swapCameras = !compositor.swapCameras
                Toast.makeText(
                    this,
                    if (compositor.swapCameras) "Vista invertida: Secundaria en grande" else "Vista estándar: Principal en grande",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        // Iconic Leica Red Record Button
        shutterOuterFrame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(3), Color.WHITE)
            }
            setOnClickListener { toggleVideoRecording() }
        }
        shutterInnerCore = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E2001A"))
            }
        }
        shutterOuterFrame.addView(
            shutterInnerCore,
            FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER)
        )

        btnSnapshotPhoto = createDockActionButton("📸 FOTO") { captureStillPhoto() }
        btnToggleProDrawer = createDockActionButton("PRO") {
            hapticTick()
            proDrawerVisible = !proDrawerVisible
            proDrawerContainer.visibility = if (proDrawerVisible) View.VISIBLE else View.GONE
            styleChip(btnToggleProDrawer, activeGold = proDrawerVisible)
        }

        dockRow.addView(btnGalleryQuick, LinearLayout.LayoutParams(0, dp(46), 1f).apply { rightMargin = dp(6) })
        dockRow.addView(btnSwapCams, LinearLayout.LayoutParams(0, dp(46), 1f).apply { rightMargin = dp(10) })
        dockRow.addView(shutterOuterFrame, LinearLayout.LayoutParams(dp(74), dp(74)))
        dockRow.addView(btnSnapshotPhoto, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(10) })
        dockRow.addView(btnToggleProDrawer, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(6) })

        bottomWrapper.addView(dockRow)

        rootContainer.addView(
            bottomWrapper,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        setContentView(rootContainer)
        refreshAllPills()
    }

    private fun buildManualProDrawer(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.argb(215, 18, 20, 26))
                setStroke(dp(1), Color.argb(70, 245, 196, 81))
            }
        }

        val row1 = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row1Inner = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        btnExpAutoManual = createTopChip("EXP: AUTO") {
            hapticTick()
            val cur = cameraController.manualSettings
            val next = cur.copy(isManualExposure = !cur.isManualExposure)
            cameraController.updateManualSettings(next)
            refreshProDrawerLabels()
        }

        btnIsoCycle = createTopChip("ISO 200") {
            hapticTick()
            val cur = cameraController.manualSettings
            val nextIdx = (isoPresets.indexOf(cur.iso) + 1) % isoPresets.size
            val next = cur.copy(isManualExposure = true, iso = isoPresets[nextIdx])
            cameraController.updateManualSettings(next)
            refreshProDrawerLabels()
        }

        btnShutterCycle = createTopChip("S 1/60s") {
            hapticTick()
            val cur = cameraController.manualSettings
            val curIdx = shutterPresets.indexOfFirst { it.second == cur.shutterNs }.let { if (it < 0) 6 else it }
            val (_, nextNs) = shutterPresets[(curIdx + 1) % shutterPresets.size]
            val next = cur.copy(isManualExposure = true, shutterNs = nextNs)
            cameraController.updateManualSettings(next)
            refreshProDrawerLabels()
        }

        btnWbCycle = createTopChip("WB: AWB") {
            hapticTick()
            val cur = cameraController.manualSettings
            val values = WhiteBalancePreset.values()
            val nextWb = values[(cur.wbPreset.ordinal + 1) % values.size]
            cameraController.updateManualSettings(cur.copy(wbPreset = nextWb))
            refreshProDrawerLabels()
        }

        btnAeAfLock = createTopChip("🔓 AE/AF") {
            hapticTick()
            val cur = cameraController.manualSettings
            val locked = !cur.aeAfLocked
            cameraController.updateManualSettings(cur.copy(aeAfLocked = locked))
            refreshProDrawerLabels()
        }

        btnFocusMode = createTopChip("AF-C") {
            hapticTick()
            val cur = cameraController.manualSettings
            val mf = !cur.isManualFocus
            compositor.focusPeakingEnabled = mf || cur.focusPeakingEnabled
            cameraController.updateManualSettings(cur.copy(isManualFocus = mf))
            focusSliderRow.visibility = if (mf) View.VISIBLE else View.GONE
            refreshProDrawerLabels()
        }

        listOf(btnExpAutoManual, btnIsoCycle, btnShutterCycle, btnWbCycle, btnAeAfLock, btnFocusMode).forEach {
            row1Inner.addView(it, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6) })
        }
        row1.addView(row1Inner)
        box.addView(row1)

        // EV Compensation slider row
        val evRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        evLabel = TextView(this).apply {
            text = "EV +0.0"
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = Typeface.MONOSPACE
        }
        val evSeek = SeekBar(this).apply {
            max = 24
            progress = 12
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val ev = (p - 12) * 0.25f
                    val cur = cameraController.manualSettings
                    cameraController.updateManualSettings(cur.copy(isManualExposure = false, evCompensationSteps = ev))
                    refreshProDrawerLabels()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        evRow.addView(evLabel, LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT))
        evRow.addView(evSeek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(evRow)

        // Manual Focus Diopters slider row (shown when MF active)
        focusSliderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
            visibility = View.GONE
        }
        val mfTitle = TextView(this).apply {
            text = "MF ∞→🌷"
            setTextColor(Color.parseColor("#F5C451"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
        }
        val mfSeek = SeekBar(this).apply {
            max = 100
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val maxDiopter = cameraController.getPrimaryLensDescriptor()?.minFocusDistance?.coerceAtLeast(8f) ?: 10f
                    val diopter = (p / 100f) * maxDiopter
                    val cur = cameraController.manualSettings
                    cameraController.updateManualSettings(cur.copy(isManualFocus = true, focusDiopters = diopter))
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    compositor.focusPeakingEnabled = true
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    compositor.focusPeakingEnabled = cameraController.manualSettings.focusPeakingEnabled || cameraController.manualSettings.isManualFocus
                }
            })
        }
        focusSliderRow.addView(mfTitle, LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT))
        focusSliderRow.addView(mfSeek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(focusSliderRow)

        refreshProDrawerLabels()
        return box
    }

    private fun rebuildFocalPresetButtons() {
        focalRowContainer.removeAllViews()
        val presets = if (showMasterLenses) {
            Xiaomi15TProOptics.MASTER_LENS_PRESETS
        } else {
            Xiaomi15TProOptics.STANDARD_PRESETS
        }
        val currentZoom = if (controlSecondaryZoom) cameraController.zoomRatioB else cameraController.zoomRatioA

        for (preset in presets) {
            val isSelected = abs(currentZoom - preset.zoomRatio) < 0.14f
            val pill = TextView(this).apply {
                text = "${preset.displayZoom} · ${preset.focalMm}"
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(11), dp(6), dp(11), dp(6))
                setTextColor(if (isSelected) Color.BLACK else Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    if (isSelected) {
                        setColor(Color.parseColor("#F5C451"))
                    } else {
                        setColor(Color.argb(150, 28, 30, 38))
                        setStroke(dp(1), Color.argb(75, 255, 255, 255))
                    }
                }
                setOnClickListener {
                    hapticTick()
                    applySelectedZoom(preset.zoomRatio)
                    syncZoomUiFromController()
                }
            }
            focalRowContainer.addView(
                pill,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(7) }
            )
        }
    }

    private fun applySelectedZoom(ratio: Float) {
        if (controlSecondaryZoom) {
            cameraController.setZoomB(ratio)
        } else {
            cameraController.setZoomA(ratio)
        }
        refreshMetadataHud()
        updateZoomLabelText()
        rebuildFocalPresetButtons()
    }

    private fun syncZoomUiFromController() {
        val z = if (controlSecondaryZoom) cameraController.zoomRatioB else cameraController.zoomRatioA
        val progress = if (z <= 5.0f) {
            (((z - 0.6f) / 4.4f) * 500f).roundToInt()
        } else {
            (500f + ((z - 5.0f) / 10.0f) * 500f).roundToInt()
        }.coerceIn(0, 1000)
        zoomSeekBar.progress = progress
        updateZoomLabelText()
        rebuildFocalPresetButtons()
    }

    private fun updateZoomLabelText() {
        val z = if (controlSecondaryZoom) cameraController.zoomRatioB else cameraController.zoomRatioA
        val isFront = if (controlSecondaryZoom) {
            cameraController.sessionMode == CameraSessionMode.DUAL_BACK_FRONT
        } else {
            cameraController.sessionMode == CameraSessionMode.SINGLE_PRO_FRONT
        }
        val mm = Xiaomi15TProOptics.estimateEquivalentMm(z, isFront)
        val ap = Xiaomi15TProOptics.estimateApertureLabel(z, isFront)
        zoomValueLabel.text = "${"%.1f".format(z)}x · ${mm}mm $ap"
    }

    // -------------------------------------------------------------------------
    // Preview Touch: Drag PiP, Double-Tap Swap, Pinch-to-Zoom, Tap-to-Focus
    // -------------------------------------------------------------------------
    @SuppressLint("ClickableViewAccessibility")
    private fun setupPreviewTouchGestures() {
        var draggingPip = false
        var downX = 0f
        var downY = 0f
        var lastTapTime = 0L

        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val factor = detector.scaleFactor
                    if (draggingPip && compositor.dualActive && compositor.layoutMode == DualLayoutMode.PIP) {
                        compositor.pipScale = (compositor.pipScale * factor).coerceIn(0.20f, 0.48f)
                    } else {
                        val base = if (controlSecondaryZoom) cameraController.zoomRatioB else cameraController.zoomRatioA
                        applySelectedZoom((base * factor).coerceIn(0.6f, 20f))
                        syncZoomUiFromController()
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
                    downX = event.x
                    downY = event.y
                    val halfW = compositor.pipScale * 0.55f
                    val halfH = compositor.pipScale * 0.72f
                    draggingPip = compositor.dualActive &&
                        compositor.layoutMode == DualLayoutMode.PIP &&
                        abs(nx - compositor.pipNormX) <= halfW &&
                        abs(ny - compositor.pipNormY) <= halfH
                }

                MotionEvent.ACTION_MOVE -> {
                    if (draggingPip && event.pointerCount == 1) {
                        compositor.pipNormX = nx.coerceIn(0.16f, 0.84f)
                        compositor.pipNormY = ny.coerceIn(0.16f, 0.82f)
                    }
                }

                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.x - downX) + abs(event.y - downY)
                    if (moved < dp(12) && !scaleDetector.isInProgress) {
                        val now = System.currentTimeMillis()
                        if (draggingPip && now - lastTapTime < 320L) {
                            hapticTick()
                            compositor.swapCameras = !compositor.swapCameras
                        } else if (!draggingPip) {
                            hapticTick()
                            monitorOverlay.showFocusReticle(event.x, event.y)
                            cameraController.triggerTapToFocus(nx, ny)
                        }
                        lastTapTime = now
                    }
                    draggingPip = false
                }
            }
            true
        }
    }

    // -------------------------------------------------------------------------
    // Actions, Recording, Snapshot & Dialogs
    // -------------------------------------------------------------------------
    private fun toggleVideoRecording() {
        hapticTick()
        if (videoRecorder.isRecording) {
            try { mediaActionSound?.play(MediaActionSound.STOP_VIDEO_RECORDING) } catch (_: Throwable) {}
            videoRecorder.stopRecording()
            updateShutterVisualState(false)
        } else {
            try { mediaActionSound?.play(MediaActionSound.START_VIDEO_RECORDING) } catch (_: Throwable) {}
            recordingStartMs = System.currentTimeMillis()
            monitorOverlay.recordingElapsedSec = 0
            updateShutterVisualState(true)
            videoRecorder.startRecording(
                saveMode = saveMode,
                quality = cameraController.qualityPreset,
                codecChoice = codecChoice,
                bitrateMbps = cameraController.manualSettings.bitrateMbps,
                orientationHintDegrees = (deviceOrientationDegrees - 90 + 360) % 360
            )
            uiHandler.post(timerRunnable)
        }
    }

    private fun updateShutterVisualState(recording: Boolean) {
        monitorOverlay.isRecording = recording
        monitorOverlay.invalidate()
        val lp = shutterInnerCore.layoutParams as FrameLayout.LayoutParams
        if (recording) {
            lp.width = dp(30)
            lp.height = dp(30)
            shutterInnerCore.background = GradientDrawable().apply {
                cornerRadius = dp(7).toFloat()
                setColor(Color.parseColor("#E2001A"))
            }
        } else {
            lp.width = dp(56)
            lp.height = dp(56)
            shutterInnerCore.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E2001A"))
            }
        }
        shutterInnerCore.layoutParams = lp
    }

    private fun captureStillPhoto() {
        hapticTick()
        try { mediaActionSound?.play(MediaActionSound.SHUTTER_CLICK) } catch (_: Throwable) {}
        val z = cameraController.zoomRatioA
        val isFront = cameraController.sessionMode == CameraSessionMode.SINGLE_PRO_FRONT
        val mm = Xiaomi15TProOptics.estimateEquivalentMm(z, isFront)
        val ap = Xiaomi15TProOptics.estimateApertureLabel(z, isFront)
        val ms = cameraController.manualSettings
        val expStr = if (ms.isManualExposure) {
            val shLabel = shutterPresets.firstOrNull { it.second == ms.shutterNs }?.first ?: "1/60s"
            "ISO ${ms.iso}  ·  $shLabel"
        } else {
            "AUTO AE  ·  EV ${"%+.1f".format(ms.evCompensationSteps)}"
        }
        val meta = DualGlCompositor.SnapshotMetadata(
            applyLeicaFrame = ms.leicaWatermarkEnabled,
            lensLabel = "${mm}mm  $ap  ${if (compositor.dualActive) "DUAL" else "PRO"}",
            exposureLabel = expStr
        )
        compositor.requestSnapshot(meta) { bmp ->
            if (bmp != null) {
                val item = videoRecorder.saveSnapshotBitmap(bmp)
                uiHandler.post {
                    if (item != null) {
                        recentSavedItems.add(0, item)
                        btnGalleryQuick.text = "▶ ${recentSavedItems.size}"
                        Toast.makeText(this, "Foto Leica guardada: ${item.displayName}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun showSessionModeDialog() {
        val modes = CameraSessionMode.values()
        val labels = modes.map { it.label }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Combinación de Cámaras (Xiaomi 15T Pro)")
            .setSingleChoiceItems(labels, cameraController.sessionMode.ordinal) { dlg, which ->
                dlg.dismiss()
                hapticTick()
                val chosen = modes[which]
                val targetQuality = if (chosen == CameraSessionMode.DUAL_BACK_FRONT || chosen == CameraSessionMode.DUAL_REAR_LENSES) {
                    if (cameraController.qualityPreset.width > 1440) VideoQualityPreset.FHD_1080P_30 else cameraController.qualityPreset
                } else {
                    cameraController.qualityPreset
                }
                cameraController.configureSession(chosen, targetQuality)
                refreshAllPills()
                syncZoomUiFromController()
            }
            .show()
    }

    private fun showLeicaProfileDialog() {
        val profiles = LeicaColorProfile.values()
        val labels = profiles.map { "${it.label} — ${it.subtitle}" }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Ciencia de Color Estilo Leica / Cine")
            .setSingleChoiceItems(labels, compositor.colorProfile.ordinal) { dlg, which ->
                dlg.dismiss()
                hapticTick()
                compositor.colorProfile = profiles[which]
                refreshAllPills()
                refreshMetadataHud()
            }
            .show()
    }

    private fun cycleLayoutMode() {
        hapticTick()
        val all = DualLayoutMode.values()
        compositor.layoutMode = all[(compositor.layoutMode.ordinal + 1) % all.size]
        refreshAllPills()
    }

    private fun cyclePipShape() {
        hapticTick()
        val all = PipShape.values()
        compositor.pipShape = all[(compositor.pipShape.ordinal + 1) % all.size]
        refreshAllPills()
    }

    private fun cycleStabilizationMode() {
        hapticTick()
        val all = StabilizationMode.values()
        val next = all[(cameraController.stabilizationMode.ordinal + 1) % all.size]
        cameraController.setStabilization(next)
        refreshAllPills()
        Toast.makeText(this, "Estabilización: ${next.label}", Toast.LENGTH_SHORT).show()
    }

    private fun toggleTorch() {
        hapticTick()
        val cur = cameraController.manualSettings
        cameraController.updateManualSettings(cur.copy(torchEnabled = !cur.torchEnabled))
        refreshAllPills()
    }

    private fun showMasterSettingsDialog() {
        val container = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(14))
        }

        fun addSectionHeader(title: String) {
            col.addView(TextView(this).apply {
                text = title
                setTextColor(Color.parseColor("#F5C451"))
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(10), 0, dp(4))
            })
        }

        fun addOptionButton(text: String, onClick: (TextView) -> Unit) {
            val tv = TextView(this).apply {
                this.text = text
                setTextColor(Color.WHITE)
                textSize = 13f
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.parseColor("#22252E"))
                }
            }
            tv.setOnClickListener { onClick(tv) }
            col.addView(tv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })
        }

        addSectionHeader("1. Modo de Guardado Dual")
        addOptionButton("Archivo de salida: ${saveMode.label}") { tv ->
            saveMode = if (saveMode == RecordSaveMode.COMBINED_SINGLE_MP4) {
                RecordSaveMode.SEPARATE_DUAL_MP4
            } else {
                RecordSaveMode.COMBINED_SINGLE_MP4
            }
            tv.text = "Archivo de salida: ${saveMode.label}"
            refreshMetadataHud()
        }

        addSectionHeader("2. Resolución, FPS, Códec y Bitrate")
        addOptionButton("Calidad: ${cameraController.qualityPreset.label}") { tv ->
            val all = VideoQualityPreset.values()
            val next = all[(cameraController.qualityPreset.ordinal + 1) % all.size]
            cameraController.configureSession(cameraController.sessionMode, next)
            tv.text = "Calidad: ${next.label}"
            refreshMetadataHud()
        }

        addOptionButton("Códec: ${codecChoice.label}") { tv ->
            codecChoice = if (codecChoice == VideoCodecChoice.HEVC_H265) {
                VideoCodecChoice.AVC_H264
            } else {
                VideoCodecChoice.HEVC_H265
            }
            tv.text = "Códec: ${codecChoice.label}"
            refreshMetadataHud()
        }

        val bitrates = listOf(20, 35, 50, 80, 100)
        addOptionButton("Bitrate de Video: ${cameraController.manualSettings.bitrateMbps} Mbps") { tv ->
            val cur = cameraController.manualSettings
            val nextBr = bitrates[(bitrates.indexOf(cur.bitrateMbps) + 1) % bitrates.size]
            cameraController.updateManualSettings(cur.copy(bitrateMbps = nextBr))
            tv.text = "Bitrate de Video: $nextBr Mbps"
            refreshMetadataHud()
        }

        addOptionButton("HDR 10-bit HLG (Cámara única): ${if (cameraController.manualSettings.hdrHlg10Enabled) "ACTIVO" else "OFF"}") { tv ->
            val cur = cameraController.manualSettings
            val next = !cur.hdrHlg10Enabled
            cameraController.updateManualSettings(cur.copy(hdrHlg10Enabled = next), requiresReopen = true)
            tv.text = "HDR 10-bit HLG (Cámara única): ${if (next) "ACTIVO" else "OFF"}"
        }

        addSectionHeader("3. Monitores de Cine y Funciones Leica")
        addOptionButton("Marco Óptico Leica en Fotos: ${if (cameraController.manualSettings.leicaWatermarkEnabled) "SÍ" else "NO"}") { tv ->
            val cur = cameraController.manualSettings
            val next = !cur.leicaWatermarkEnabled
            cameraController.updateManualSettings(cur.copy(leicaWatermarkEnabled = next))
            tv.text = "Marco Óptico Leica en Fotos: ${if (next) "SÍ" else "NO"}"
        }

        addOptionButton("Cebras de Sobreexposición (95%): ${if (compositor.zebrasEnabled) "ACTIVAS" else "OFF"}") { tv ->
            compositor.zebrasEnabled = !compositor.zebrasEnabled
            tv.text = "Cebras de Sobreexposición (95%): ${if (compositor.zebrasEnabled) "ACTIVAS" else "OFF"}"
        }

        addOptionButton("Focus Peaking (Bordes Rojos Leica): ${if (compositor.focusPeakingEnabled) "ACTIVO" else "OFF"}") { tv ->
            compositor.focusPeakingEnabled = !compositor.focusPeakingEnabled
            val cur = cameraController.manualSettings
            cameraController.updateManualSettings(cur.copy(focusPeakingEnabled = compositor.focusPeakingEnabled))
            tv.text = "Focus Peaking (Bordes Rojos Leica): ${if (compositor.focusPeakingEnabled) "ACTIVO" else "OFF"}"
        }

        addOptionButton("Histograma + Nivel + Vúmetro: ${if (monitorOverlay.showHistogram) "VISIBLES" else "OCULTOS"}") { tv ->
            val next = !monitorOverlay.showHistogram
            compositor.histogramEnabled = next
            monitorOverlay.showHistogram = next
            monitorOverlay.showHorizon = next
            monitorOverlay.showAudioMeter = next
            monitorOverlay.invalidate()
            tv.text = "Histograma + Nivel + Vúmetro: ${if (next) "VISIBLES" else "OCULTOS"}"
        }

        addOptionButton("Cuadrícula de Tercios: ${if (monitorOverlay.showGrid) "VISIBLE" else "OCULTA"}") { tv ->
            monitorOverlay.showGrid = !monitorOverlay.showGrid
            monitorOverlay.invalidate()
            tv.text = "Cuadrícula de Tercios: ${if (monitorOverlay.showGrid) "VISIBLE" else "OCULTA"}"
        }

        addSectionHeader("4. Diagnóstico Camera2 / ISP Dimensity 9400+")
        addOptionButton("🔍 Ver Informe Completo de Sensores y Lentes") {
            showHardwareReportDialog()
        }

        container.addView(col)
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Ajustes Pro · Xiaomi 15T Pro")
            .setView(container)
            .setPositiveButton("Cerrar", null)
            .show()
    }

    private fun showHardwareReportDialog() {
        val profile = cameraController.hardwareProfile ?: profiler.inspectHardware()
        val report = profiler.formatDiagnosticReport(profile)
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Diagnóstico Camera2 Hardware")
            .setMessage(report)
            .setNeutralButton("Copiar Informe") { _, _ ->
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("Xiaomi15TPro_Camera2", report))
                Toast.makeText(this, "Informe copiado al portapapeles", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("OK", null)
            .show()
    }

    private fun openQuickGalleryDialog() {
        if (recentSavedItems.isEmpty()) {
            Toast.makeText(
                this,
                "Aún no hay capturas en esta sesión. Se guardan en Películas/HyperDualCam y DCIM/HyperDualCam.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val names = recentSavedItems.take(10).map {
            "${if (it.isVideo) "🎬" else "🖼"} ${it.displayName}"
        }.toTypedArray()

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Capturas Recientes (${recentSavedItems.size})")
            .setItems(names) { _, idx ->
                val item = recentSavedItems[idx]
                val mime = if (item.isVideo) "video/mp4" else "image/jpeg"
                try {
                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(item.uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(viewIntent, item.displayName))
                } catch (_: Throwable) {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        putExtra(Intent.EXTRA_STREAM, item.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Compartir ${item.displayName}"))
                }
            }
            .setPositiveButton("Cerrar", null)
            .show()
    }

    // -------------------------------------------------------------------------
    // UI State Refresh & Sensor Helpers
    // -------------------------------------------------------------------------
    private fun refreshAllPills() {
        btnSessionMode.text = cameraController.sessionMode.shortLabel
        btnLayoutMode.text = compositor.layoutMode.label
        btnPipShape.text = compositor.pipShape.label
        btnPipShape.visibility = if (compositor.dualActive && compositor.layoutMode == DualLayoutMode.PIP) {
            View.VISIBLE
        } else {
            View.GONE
        }
        btnColorProfile.text = compositor.colorProfile.shortBadge
        btnStabilization.text = cameraController.stabilizationMode.shortBadge
        val torchOn = cameraController.manualSettings.torchEnabled
        btnTorch.text = if (torchOn) "⚡ ON" else "⚡ OFF"
        styleChip(btnTorch, activeGold = torchOn)
        refreshMetadataHud()
        updateZoomLabelText()
    }

    private fun refreshProDrawerLabels() {
        val ms = cameraController.manualSettings
        btnExpAutoManual.text = if (ms.isManualExposure) "EXP: MANUAL" else "EXP: AUTO"
        styleChip(btnExpAutoManual, activeGold = ms.isManualExposure)

        btnIsoCycle.text = "ISO ${ms.iso}"
        styleChip(btnIsoCycle, activeGold = ms.isManualExposure)

        val shName = shutterPresets.firstOrNull { it.second == ms.shutterNs }?.first ?: "1/60s"
        btnShutterCycle.text = "S $shName"
        styleChip(btnShutterCycle, activeGold = ms.isManualExposure)

        btnWbCycle.text = "WB: ${ms.wbPreset.label}"
        styleChip(btnWbCycle, activeGold = ms.wbPreset != WhiteBalancePreset.AUTO)

        btnAeAfLock.text = if (ms.aeAfLocked) "🔒 AE/AF FIJO" else "🔓 AE/AF"
        styleChip(btnAeAfLock, activeRed = ms.aeAfLocked)

        btnFocusMode.text = if (ms.isManualFocus) "MF ACTIVO" else "AF-C"
        styleChip(btnFocusMode, activeGold = ms.isManualFocus)

        evLabel.text = "EV ${"%+.1f".format(ms.evCompensationSteps)}"
    }

    private fun refreshMetadataHud() {
        val q = cameraController.qualityPreset.shortBadge
        val c = codecChoice.shortBadge
        val br = "${cameraController.manualSettings.bitrateMbps}M"
        val save = saveMode.shortLabel
        monitorOverlay.activeMetaText = "$q · $c $br · $save"
        monitorOverlay.invalidate()
    }

    private fun createTopChip(
        label: String,
        isAccentRed: Boolean = false,
        isGold: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(11), dp(7), dp(11), dp(7))
            styleChip(this, activeRed = isAccentRed, activeGold = isGold)
            setOnClickListener { onClick() }
        }
    }

    private fun createMiniBadge(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            styleChip(this)
            setOnClickListener { onClick() }
        }
    }

    private fun createDockActionButton(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            styleChip(this)
            setOnClickListener { onClick() }
        }
    }

    private fun styleChip(tv: TextView, activeRed: Boolean = false, activeGold: Boolean = false) {
        tv.setTextColor(if (activeGold) Color.BLACK else Color.WHITE)
        tv.background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            when {
                activeRed -> setColor(Color.parseColor("#E2001A"))
                activeGold -> setColor(Color.parseColor("#F5C451"))
                else -> {
                    setColor(Color.argb(175, 24, 26, 33))
                    setStroke(dp(1), Color.argb(70, 255, 255, 255))
                }
            }
        }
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
        monitorOverlay.postInvalidateOnAnimation()

        deviceOrientationDegrees = when {
            abs(gx) > abs(gy) && gx > 3f -> 0
            abs(gx) > abs(gy) && gx < -3f -> 180
            gy < -3f -> 270
            else -> 90
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
