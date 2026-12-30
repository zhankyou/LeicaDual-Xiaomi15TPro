package com.hyperdualcam.xiaomi15tpro

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.roundToInt

class DualCamera2Controller(
    private val context: Context,
    private val profiler: CameraHardwareProfiler,
    private val compositor: DualGlCompositor,
    private val onStatusMessage: (String) -> Unit,
    private val onActiveStateChanged: (isDualStreaming: Boolean, activeLabel: String) -> Unit
) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var camExecutor: Executor? = null

    var hardwareProfile: CameraHardwareProfiler.HardwareProfile? = null
        private set

    private var cameraDeviceA: CameraDevice? = null
    private var cameraDeviceB: CameraDevice? = null
    private var sessionA: CameraCaptureSession? = null
    private var sessionB: CameraCaptureSession? = null
    private var builderA: CaptureRequest.Builder? = null
    private var builderB: CaptureRequest.Builder? = null
    private var descriptorA: CameraLensDescriptor? = null
    private var descriptorB: CameraLensDescriptor? = null

    // Current configuration state
    var sessionMode: CameraSessionMode = CameraSessionMode.DUAL_BACK_FRONT
        private set
    var qualityPreset: VideoQualityPreset = VideoQualityPreset.FHD_1080P_30
        private set
    var stabilizationMode: StabilizationMode = StabilizationMode.ULTRA_STEADY_OIS_EIS
        private set
    var manualSettings: ManualProSettings = ManualProSettings()
        private set

    var zoomRatioA: Float = 1.0f
        private set
    var zoomRatioB: Float = 1.0f
        private set

    // Selected pair indices when cycling physical/extra rear lenses
    private var rearLensPairIndex: Int = 0
    private var fallbackTried720p: Boolean = false

    fun start() {
        if (camThread != null) return
        val thread = HandlerThread("HyperDualCam2Thread")
        thread.start()
        val handler = Handler(thread.looper)
        camThread = thread
        camHandler = handler
        camExecutor = Executor { cmd -> handler.post(cmd) }
        hardwareProfile = profiler.inspectHardware()
    }

    fun stop() {
        val handler = camHandler ?: return
        handler.post {
            closeAllCamerasInternal()
            camThread?.quitSafely()
        }
        camThread = null
        camHandler = null
        camExecutor = null
    }

    fun configureSession(
        mode: CameraSessionMode = sessionMode,
        quality: VideoQualityPreset = qualityPreset,
        force720pFallback: Boolean = false
    ) {
        sessionMode = mode
        qualityPreset = quality
        if (!force720pFallback) {
            fallbackTried720p = false
        }
        camHandler?.post {
            openRequestedModeInternal(force720pFallback)
        }
    }

    fun cycleRearLensPair() {
        rearLensPairIndex++
        configureSession(mode = CameraSessionMode.DUAL_REAR_LENSES, quality = qualityPreset)
    }

    fun setZoomA(ratio: Float) {
        val desc = descriptorA
        val clamped = if (desc != null) {
            ratio.coerceIn(desc.minZoom, desc.maxZoom.coerceAtLeast(10f))
        } else {
            ratio.coerceIn(0.6f, 20f)
        }
        zoomRatioA = clamped
        camHandler?.post { applyRepeatingParametersA() }
    }

    fun setZoomB(ratio: Float) {
        val desc = descriptorB
        val clamped = if (desc != null) {
            ratio.coerceIn(desc.minZoom, desc.maxZoom.coerceAtLeast(4f))
        } else {
            ratio.coerceIn(1.0f, 4f)
        }
        zoomRatioB = clamped
        camHandler?.post { applyRepeatingParametersB() }
    }

    fun setStabilization(mode: StabilizationMode) {
        stabilizationMode = mode
        camHandler?.post {
            applyRepeatingParametersA()
            applyRepeatingParametersB()
        }
    }

    fun updateManualSettings(newSettings: ManualProSettings, requiresReopen: Boolean = false) {
        manualSettings = newSettings
        if (requiresReopen) {
            configureSession(sessionMode, qualityPreset)
        } else {
            camHandler?.post {
                applyRepeatingParametersA()
                applyRepeatingParametersB()
            }
        }
    }

    fun triggerTapToFocus(normX: Float, normY: Float) {
        camHandler?.post {
            val desc = descriptorA ?: return@post
            val b = builderA ?: return@post
            val s = sessionA ?: return@post
            try {
                val chars = cameraManager.getCameraCharacteristics(desc.cameraId)
                val activeRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return@post
                val cx = (activeRect.left + normY.coerceIn(0.05f, 0.95f) * activeRect.width()).toInt()
                val cy = (activeRect.top + (1f - normX.coerceIn(0.05f, 0.95f)) * activeRect.height()).toInt()
                val halfBox = (activeRect.width() * 0.07f).toInt().coerceAtLeast(60)
                val focusRect = Rect(
                    (cx - halfBox).coerceAtLeast(activeRect.left),
                    (cy - halfBox).coerceAtLeast(activeRect.top),
                    (cx + halfBox).coerceAtMost(activeRect.right),
                    (cy + halfBox).coerceAtMost(activeRect.bottom)
                )
                val metering = arrayOf(MeteringRectangle(focusRect, MeteringRectangle.METERING_WEIGHT_MAX - 1))
                val maxAf = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
                val maxAe = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
                if (maxAf > 0 && !manualSettings.isManualFocus) {
                    b.set(CaptureRequest.CONTROL_AF_REGIONS, metering)
                    b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                    b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                    s.capture(b.build(), null, camHandler)
                    b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                }
                if (maxAe > 0 && !manualSettings.isManualExposure) {
                    b.set(CaptureRequest.CONTROL_AE_REGIONS, metering)
                }
                s.setRepeatingRequest(b.build(), null, camHandler)
            } catch (_: Throwable) {
            }
        }
    }

    fun getPrimaryLensDescriptor(): CameraLensDescriptor? = descriptorA
    fun getSecondaryLensDescriptor(): CameraLensDescriptor? = descriptorB

    private fun closeAllCamerasInternal() {
        try { sessionA?.close() } catch (_: Throwable) {}
        try { sessionB?.close() } catch (_: Throwable) {}
        try { cameraDeviceA?.close() } catch (_: Throwable) {}
        try { cameraDeviceB?.close() } catch (_: Throwable) {}
        sessionA = null
        sessionB = null
        cameraDeviceA = null
        cameraDeviceB = null
        builderA = null
        builderB = null
    }

    @SuppressLint("MissingPermission")
    private fun openRequestedModeInternal(use720pSafeStream: Boolean) {
        closeAllCamerasInternal()
        val profile = hardwareProfile ?: profiler.inspectHardware().also { hardwareProfile = it }

        val backCam = profile.primaryBackCamera
        val frontCam = profile.primaryFrontCamera

        when (sessionMode) {
            CameraSessionMode.SINGLE_PRO_BACK -> {
                if (backCam == null) {
                    onStatusMessage("No se encontró cámara trasera")
                    return
                }
                descriptorA = backCam
                descriptorB = null
                compositor.dualActive = false
                compositor.resetFrameFlags(resetA = true, resetB = true)
                val sizeA = chooseOptimalStreamSize(backCam.cameraId, qualityPreset, isConcurrent = false)
                compositor.updateStreamBufferSizes(sizeA.width, sizeA.height, sizeA.width, sizeA.height)
                openSingleCamera(
                    cameraId = backCam.cameraId,
                    targetSurface = compositor.camASurface ?: return,
                    fps = qualityPreset.fps,
                    isPrimary = true,
                    onReady = {
                        onActiveStateChanged(false, "MODO PRO 1x · ${sizeA.width}x${sizeA.height} @${qualityPreset.fps}fps")
                    }
                )
            }

            CameraSessionMode.SINGLE_PRO_FRONT -> {
                val target = frontCam ?: backCam ?: return
                descriptorA = target
                descriptorB = null
                compositor.dualActive = false
                compositor.resetFrameFlags(resetA = true, resetB = true)
                val sizeA = chooseOptimalStreamSize(target.cameraId, qualityPreset, isConcurrent = false)
                compositor.updateStreamBufferSizes(sizeA.width, sizeA.height, sizeA.width, sizeA.height)
                openSingleCamera(
                    cameraId = target.cameraId,
                    targetSurface = compositor.camASurface ?: return,
                    fps = qualityPreset.fps.coerceAtMost(60),
                    isPrimary = true,
                    onReady = {
                        onActiveStateChanged(false, "SELFIE 32MP PRO · ${sizeA.width}x${sizeA.height}")
                    }
                )
            }

            CameraSessionMode.DUAL_BACK_FRONT -> {
                if (backCam == null) return
                descriptorA = backCam
                descriptorB = frontCam
                compositor.dualActive = frontCam != null
                compositor.resetFrameFlags(resetA = true, resetB = true)

                val effectivePreset = if (use720pSafeStream) {
                    VideoQualityPreset.HD_720P_30
                } else if (qualityPreset.width > 1440) {
                    // Concurrent ISP streams cap reliably at 1080p/1440p 30fps
                    VideoQualityPreset.FHD_1080P_30
                } else {
                    qualityPreset
                }

                val sizeA = chooseOptimalStreamSize(backCam.cameraId, effectivePreset, isConcurrent = true)
                val sizeB = if (frontCam != null) {
                    chooseOptimalStreamSize(frontCam.cameraId, effectivePreset, isConcurrent = true)
                } else {
                    sizeA
                }
                compositor.updateStreamBufferSizes(sizeA.width, sizeA.height, sizeB.width, sizeB.height)

                openSingleCamera(
                    cameraId = backCam.cameraId,
                    targetSurface = compositor.camASurface ?: return,
                    fps = 30,
                    isPrimary = true,
                    onReady = {
                        if (frontCam != null) {
                            openSecondaryFrontOrAuxCamera(frontCam.cameraId, sizeA, sizeB, use720pSafeStream)
                        } else {
                            onActiveStateChanged(false, "Cámara única activa")
                        }
                    }
                )
            }

            CameraSessionMode.DUAL_REAR_LENSES -> {
                if (backCam == null) return
                compositor.resetFrameFlags(resetA = true, resetB = true)
                openDualRearLensesInternal(profile, backCam, use720pSafeStream)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openSecondaryFrontOrAuxCamera(
        secondId: String,
        sizeA: Size,
        sizeB: Size,
        already720p: Boolean
    ) {
        val surfaceB = compositor.camBSurface ?: return
        try {
            cameraManager.openCamera(secondId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDeviceB = camera
                    createStandardSession(
                        camera = camera,
                        surface = surfaceB,
                        fps = 30,
                        isPrimary = false,
                        onConfigured = {
                            compositor.dualActive = true
                            onActiveStateChanged(
                                true,
                                "DUAL ACTIVO (${sizeA.height}p + ${sizeB.height}p)"
                            )
                            onStatusMessage("Grabación Dual simultánea lista (Trasera + Frontal)")
                        },
                        onFailed = {
                            if (!already720p && !fallbackTried720p) {
                                fallbackTried720p = true
                                onStatusMessage("Ajustando flujo dual a 720p para compatibilidad ISP...")
                                configureSession(sessionMode, qualityPreset, force720pFallback = true)
                            } else {
                                compositor.dualActive = false
                                onActiveStateChanged(false, "ISP Único · Cambio Rápido A/B")
                                onStatusMessage("El firmware limita 2 ISPs a esta resolución; usa Swap A↔B en vivo")
                            }
                        }
                    )
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (cameraDeviceB === camera) cameraDeviceB = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (cameraDeviceB === camera) cameraDeviceB = null
                    if (!already720p && !fallbackTried720p) {
                        fallbackTried720p = true
                        configureSession(sessionMode, qualityPreset, force720pFallback = true)
                    } else {
                        compositor.dualActive = false
                        onActiveStateChanged(false, "ISP Único · Cambio en vivo activo")
                        onStatusMessage("HyperOS bloqueó el 2º sensor simultáneo (código $error). Puedes alternar cámaras sin cortar el video.")
                    }
                }
            }, camHandler)
        } catch (t: Throwable) {
            compositor.dualActive = false
            onActiveStateChanged(false, "ISP Único · Cambio en vivo")
            onStatusMessage("Aviso Camera2: ${t.localizedMessage ?: "2º sensor restringido"}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun openDualRearLensesInternal(
        profile: CameraHardwareProfiler.HardwareProfile,
        logicalBack: CameraLensDescriptor,
        use720pSafeStream: Boolean
    ) {
        val surfaceA = compositor.camASurface ?: return
        val surfaceB = compositor.camBSurface ?: return
        val physIds = logicalBack.physicalSubIds

        // Case 1: Logical Multi-Camera with >= 2 physical sub-camera IDs (e.g. 23mm + 115mm 5x or 15mm + 23mm)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && physIds.size >= 2) {
            val pairIdx = rearLensPairIndex % physIds.size
            val physA = physIds[pairIdx]
            val physB = physIds[(pairIdx + 1) % physIds.size]
            descriptorA = logicalBack
            descriptorB = profile.lenses.find { it.cameraId == physB } ?: logicalBack

            val preset = if (use720pSafeStream) VideoQualityPreset.HD_720P_30 else VideoQualityPreset.FHD_1080P_30
            val streamSize = chooseOptimalStreamSize(logicalBack.cameraId, preset, isConcurrent = true)
            compositor.updateStreamBufferSizes(streamSize.width, streamSize.height, streamSize.width, streamSize.height)

            try {
                cameraManager.openCamera(logicalBack.cameraId, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraDeviceA = camera
                        try {
                            val outA = OutputConfiguration(surfaceA).apply { setPhysicalCameraId(physA) }
                            val outB = OutputConfiguration(surfaceB).apply { setPhysicalCameraId(physB) }
                            val exec = camExecutor ?: return
                            val sessionCfg = SessionConfiguration(
                                SessionConfiguration.SESSION_REGULAR,
                                listOf(outA, outB),
                                exec,
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(session: CameraCaptureSession) {
                                        sessionA = session
                                        val reqBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                                        reqBuilder.addTarget(surfaceA)
                                        reqBuilder.addTarget(surfaceB)
                                        builderA = reqBuilder
                                        compositor.dualActive = true
                                        applyRepeatingParametersA()
                                        onActiveStateChanged(
                                            true,
                                            "DUAL ÓPTICA TRASERA (Física $physA + $physB)"
                                        )
                                        onStatusMessage("Doble lente trasero simultáneo activo ($physA + $physB)")
                                    }

                                    override fun onConfigureFailed(session: CameraCaptureSession) {
                                        if (!use720pSafeStream && !fallbackTried720p) {
                                            fallbackTried720p = true
                                            openDualRearLensesInternal(profile, logicalBack, true)
                                        } else {
                                            tryAuxRearCamerasOrFallback(profile, logicalBack)
                                        }
                                    }
                                }
                            )
                            camera.createCaptureSession(sessionCfg)
                        } catch (_: Throwable) {
                            tryAuxRearCamerasOrFallback(profile, logicalBack)
                        }
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        tryAuxRearCamerasOrFallback(profile, logicalBack)
                    }
                }, camHandler)
                return
            } catch (_: Throwable) {
            }
        }

        tryAuxRearCamerasOrFallback(profile, logicalBack)
    }

    private fun tryAuxRearCamerasOrFallback(
        profile: CameraHardwareProfiler.HardwareProfile,
        logicalBack: CameraLensDescriptor
    ) {
        val extras = profile.extraBackCameras.filter { !logicalBack.physicalSubIds.contains(it.cameraId) }
        val surfaceA = compositor.camASurface ?: return
        if (extras.isNotEmpty()) {
            val aux = extras[rearLensPairIndex % extras.size]
            descriptorA = logicalBack
            descriptorB = aux
            val sizeA = chooseOptimalStreamSize(logicalBack.cameraId, VideoQualityPreset.HD_720P_30, true)
            val sizeB = chooseOptimalStreamSize(aux.cameraId, VideoQualityPreset.HD_720P_30, true)
            compositor.updateStreamBufferSizes(sizeA.width, sizeA.height, sizeB.width, sizeB.height)
            openSingleCamera(logicalBack.cameraId, surfaceA, 30, true) {
                openSecondaryFrontOrAuxCamera(aux.cameraId, sizeA, sizeB, already720p = true)
            }
        } else {
            // HyperOS encapsulates 0.6x/1x/5x inside logical ID 0 -> fall back cleanly to Dual Back+Front or Logical Multi-Zoom
            onStatusMessage("HyperOS agrupa 0.6x/1x/5x en la cámara lógica 0. Usa 0.6x/1x/2x/5x en vivo + Selfie Dual.")
            sessionMode = CameraSessionMode.DUAL_BACK_FRONT
            openRequestedModeInternal(false)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openSingleCamera(
        cameraId: String,
        targetSurface: Surface,
        fps: Int,
        isPrimary: Boolean,
        onReady: () -> Unit
    ) {
        try {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (isPrimary) cameraDeviceA = camera else cameraDeviceB = camera
                    createStandardSession(
                        camera = camera,
                        surface = targetSurface,
                        fps = fps,
                        isPrimary = isPrimary,
                        onConfigured = onReady,
                        onFailed = {
                            onStatusMessage("Error al configurar sesión de cámara $cameraId")
                        }
                    )
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    onStatusMessage("Error abriendo cámara $cameraId (código $error)")
                }
            }, camHandler)
        } catch (t: Throwable) {
            onStatusMessage("No se pudo abrir cámara $cameraId: ${t.localizedMessage}")
        }
    }

    private fun createStandardSession(
        camera: CameraDevice,
        surface: Surface,
        fps: Int,
        isPrimary: Boolean,
        onConfigured: () -> Unit,
        onFailed: () -> Unit
    ) {
        try {
            val desc = if (isPrimary) descriptorA else descriptorB
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && camExecutor != null) {
                val outConfig = OutputConfiguration(surface)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    isPrimary &&
                    !compositor.dualActive &&
                    manualSettings.hdrHlg10Enabled &&
                    desc?.supportsHlg10 == true
                ) {
                    try {
                        outConfig.dynamicRangeProfile = DynamicRangeProfiles.HLG10
                    } catch (_: Throwable) {
                    }
                }

                val sessionCfg = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    listOf(outConfig),
                    camExecutor!!,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            onSessionReady(camera, session, surface, fps, isPrimary)
                            onConfigured()
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            onFailed()
                        }
                    }
                )
                camera.createCaptureSession(sessionCfg)
            } else {
                @Suppress("DEPRECATION")
                camera.createCaptureSession(
                    listOf(surface),
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            onSessionReady(camera, session, surface, fps, isPrimary)
                            onConfigured()
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            onFailed()
                        }
                    },
                    camHandler
                )
            }
        } catch (_: Throwable) {
            onFailed()
        }
    }

    private fun onSessionReady(
        camera: CameraDevice,
        session: CameraCaptureSession,
        surface: Surface,
        fps: Int,
        isPrimary: Boolean
    ) {
        val template = try {
            camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        } catch (_: Throwable) {
            camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        }
        template.addTarget(surface)
        template.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, chooseBestFpsRange(camera.id, fps))

        if (isPrimary) {
            sessionA = session
            builderA = template
            applyRepeatingParametersA()
        } else {
            sessionB = session
            builderB = template
            applyRepeatingParametersB()
        }
    }

    private fun applyRepeatingParametersA() {
        val b = builderA ?: return
        val s = sessionA ?: return
        val desc = descriptorA
        try {
            applyCommonParameters(b, desc, zoomRatioA, isPrimary = true)
            s.setRepeatingRequest(b.build(), null, camHandler)
        } catch (_: Throwable) {
        }
    }

    private fun applyRepeatingParametersB() {
        val b = builderB ?: return
        val s = sessionB ?: return
        val desc = descriptorB
        try {
            applyCommonParameters(b, desc, zoomRatioB, isPrimary = false)
            s.setRepeatingRequest(b.build(), null, camHandler)
        } catch (_: Throwable) {
        }
    }

    private fun applyCommonParameters(
        builder: CaptureRequest.Builder,
        desc: CameraLensDescriptor?,
        zoomRatio: Float,
        isPrimary: Boolean
    ) {
        // 1. Zoom Ratio (0.6x Ultra-Wide -> 1x Main -> 2x Crop -> 5x Leica Telephoto -> 10x+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && desc != null) {
            val z = zoomRatio.coerceIn(desc.minZoom, desc.maxZoom)
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, z)
        }

        // 2. Stabilization (OIS + EIS UltraSteady / Pure OIS / Off)
        when (stabilizationMode) {
            StabilizationMode.ULTRA_STEADY_OIS_EIS -> {
                if (desc?.supportsOis == true) {
                    builder.set(
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                    )
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !compositor.dualActive &&
                    desc?.supportsPreviewStabilization == true
                ) {
                    builder.set(
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                    )
                } else if (desc?.supportsVideoStabilization == true) {
                    builder.set(
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
                    )
                }
            }

            StabilizationMode.PURE_OPTICAL_OIS -> {
                if (desc?.supportsOis == true) {
                    builder.set(
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                    )
                }
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                )
            }

            StabilizationMode.OFF -> {
                if (desc?.supportsOis == true) {
                    builder.set(
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
                    )
                }
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                )
            }
        }

        if (!isPrimary) {
            // Keep secondary selfie/aux camera on reliable continuous auto-exposure & AF
            builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            )
            return
        }

        // 3. White Balance
        builder.set(CaptureRequest.CONTROL_AWB_MODE, manualSettings.wbPreset.awbMode)

        // 4. Torch (rear flash LED)
        if (desc?.lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (manualSettings.torchEnabled) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF
            )
        }

        // 5. Exposure: Manual ISO + Shutter vs Auto + EV Compensation + AE Lock
        if (manualSettings.isManualExposure && desc?.supportsManualSensor == true) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            val clampedIso = manualSettings.iso.coerceIn(desc.isoRange.first, desc.isoRange.last)
            val clampedExp = manualSettings.shutterNs.coerceIn(desc.exposureNsRange.first, desc.exposureNsRange.last)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, clampedIso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, clampedExp)
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, manualSettings.aeAfLocked)
            if (desc != null && desc.evStep > 0f) {
                val steps = (manualSettings.evCompensationSteps / desc.evStep).roundToInt()
                    .coerceIn(desc.evRange.first, desc.evRange.last)
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, steps)
            }
        }

        // 6. Focus: Manual Diopters vs Continuous Video AF
        if (manualSettings.isManualFocus && (desc?.minFocusDistance ?: 0f) > 0f) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            val diopters = manualSettings.focusDiopters.coerceIn(0f, desc!!.minFocusDistance)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, diopters)
        } else if (!manualSettings.aeAfLocked) {
            builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            )
        }
    }

    private fun chooseOptimalStreamSize(
        cameraId: String,
        preset: VideoQualityPreset,
        isConcurrent: Boolean
    ): Size {
        return try {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val available = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
            if (available.isEmpty()) return Size(1920, 1080)

            // Sensor stream sizes are landscape (e.g., 1920x1080 for 1080x1920 portrait)
            val desiredW = maxOf(preset.width, preset.height).let { if (isConcurrent) it.coerceAtMost(1920) else it }
            val desiredH = minOf(preset.width, preset.height).let { if (isConcurrent) it.coerceAtMost(1080) else it }

            // Prefer 16:9 sizes closest to desiredW x desiredH without exceeding ISP budget
            val sixteenNine = available.filter { s ->
                val ratio = s.width.toFloat() / s.height.coerceAtLeast(1).toFloat()
                abs(ratio - (16f / 9f)) < 0.08f && s.width <= desiredW + 64
            }
            val pool = if (sixteenNine.isNotEmpty()) sixteenNine else available.filter { it.width <= desiredW + 128 }
            pool.minByOrNull { abs(it.width - desiredW) + abs(it.height - desiredH) }
                ?: Size(1280, 720)
        } catch (_: Throwable) {
            Size(1920, 1080)
        }
    }

    private fun chooseBestFpsRange(cameraId: String, targetFps: Int): Range<Int> {
        return try {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
            ranges.filter { it.upper == targetFps }
                .maxByOrNull { it.lower }
                ?: ranges.filter { it.upper >= targetFps }
                    .minByOrNull { it.upper }
                ?: ranges.maxByOrNull { it.upper }
                ?: Range(30, 30)
        } catch (_: Throwable) {
            Range(30, 30)
        }
    }
}
