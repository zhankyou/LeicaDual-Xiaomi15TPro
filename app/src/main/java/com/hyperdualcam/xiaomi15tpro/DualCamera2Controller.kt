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
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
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

    var sessionMode: CameraSessionMode = CameraSessionMode.DUAL_BACK_FRONT
        private set
    var qualityPreset: VideoQualityPreset = VideoQualityPreset.FHD_1080P_30
        private set
    // Default PURE_OPTICAL_OIS: AOSP compliant, zero EIS crop, sharpest PDAF focus on Dimensity 9400+
    var stabilizationMode: StabilizationMode = StabilizationMode.PURE_OPTICAL_OIS
        private set
    var manualSettings: ManualProSettings = ManualProSettings()
        private set

    var zoomRatioA: Float = 1.0f
        private set
    var zoomRatioB: Float = 1.0f
        private set

    @Volatile var lastAfStateA: Int = CaptureResult.CONTROL_AF_STATE_INACTIVE
        private set

    private var rearLensPairIndex: Int = 0
    private var fallbackTried720p: Boolean = false

    private val resumeContinuousAfRunnable = Runnable {
        if (!manualSettings.isManualFocus && !manualSettings.aeAfLocked) {
            resumeContinuousAfInternal()
        }
    }

    private val captureCallbackA = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            result.get(CaptureResult.CONTROL_AF_STATE)?.let { lastAfStateA = it }
        }
    }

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
        handler.removeCallbacks(resumeContinuousAfRunnable)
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
            ratio.coerceIn(desc.minZoom, desc.maxZoom)
        } else {
            ratio.coerceIn(0.6f, 10f)
        }
        zoomRatioA = clamped
        camHandler?.post { applyRepeatingParametersA() }
    }

    fun setZoomB(ratio: Float) {
        val desc = descriptorB
        val clamped = if (desc != null) {
            ratio.coerceIn(desc.minZoom, desc.maxZoom)
        } else {
            ratio.coerceIn(1.0f, 10f)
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

    fun triggerTapToFocus(normX: Float, normY: Float, lockAfterFocus: Boolean = false) {
        camHandler?.post {
            val desc = descriptorA ?: return@post
            val b = builderA ?: return@post
            val s = sessionA ?: return@post
            camHandler?.removeCallbacks(resumeContinuousAfRunnable)

            try {
                val chars = cameraManager.getCameraCharacteristics(desc.cameraId)
                val activeRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return@post

                // Map portrait display coordinates [0..1] to sensor active array accounting for orientation & zoom
                val sxNorm: Float
                val syNorm: Float
                when (desc.sensorOrientation) {
                    270 -> {
                        sxNorm = (1f - normY).coerceIn(0.05f, 0.95f)
                        syNorm = (1f - normX).coerceIn(0.05f, 0.95f)
                    }
                    180 -> {
                        sxNorm = (1f - normX).coerceIn(0.05f, 0.95f)
                        syNorm = (1f - normY).coerceIn(0.05f, 0.95f)
                    }
                    0 -> {
                        sxNorm = normX.coerceIn(0.05f, 0.95f)
                        syNorm = normY.coerceIn(0.05f, 0.95f)
                    }
                    else -> {
                        // Standard 90-degree rear camera orientation
                        sxNorm = normY.coerceIn(0.05f, 0.95f)
                        syNorm = (1f - normX).coerceIn(0.05f, 0.95f)
                    }
                }

                val cx = (activeRect.left + sxNorm * activeRect.width()).toInt()
                val cy = (activeRect.top + syNorm * activeRect.height()).toInt()
                val halfBox = (minOf(activeRect.width(), activeRect.height()) * 0.08f).toInt().coerceAtLeast(80)
                val focusRect = Rect(
                    (cx - halfBox).coerceAtLeast(activeRect.left),
                    (cy - halfBox).coerceAtLeast(activeRect.top),
                    (cx + halfBox).coerceAtMost(activeRect.right),
                    (cy + halfBox).coerceAtMost(activeRect.bottom)
                )
                val metering = arrayOf(MeteringRectangle(focusRect, MeteringRectangle.METERING_WEIGHT_MAX - 1))
                val maxAf = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
                val maxAe = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0

                // 1. Cancel any stale AF trigger first
                b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                s.capture(b.build(), captureCallbackA, camHandler)

                // 2. Apply metering box + trigger active PDAF sweep
                if (maxAf > 0 && !manualSettings.isManualFocus && desc.afAvailableModes.contains(CameraMetadata.CONTROL_AF_MODE_AUTO)) {
                    b.set(CaptureRequest.CONTROL_AF_REGIONS, metering)
                    b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                    b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                    s.capture(b.build(), captureCallbackA, camHandler)
                    b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                }
                if (maxAe > 0 && !manualSettings.isManualExposure) {
                    b.set(CaptureRequest.CONTROL_AE_REGIONS, metering)
                    b.set(CaptureRequest.CONTROL_AE_LOCK, lockAfterFocus)
                }

                s.setRepeatingRequest(b.build(), captureCallbackA, camHandler)

                if (lockAfterFocus) {
                    manualSettings = manualSettings.copy(aeAfLocked = true)
                } else {
                    // Auto-return to snappy continuous PDAF after 3.5s so focus never gets permanently stuck
                    camHandler?.postDelayed(resumeContinuousAfRunnable, 3500L)
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun unlockAeAfAndResumeContinuous() {
        manualSettings = manualSettings.copy(aeAfLocked = false)
        camHandler?.post { resumeContinuousAfInternal() }
    }

    private fun resumeContinuousAfInternal() {
        val desc = descriptorA ?: return
        val b = builderA ?: return
        val s = sessionA ?: return
        try {
            b.set(CaptureRequest.CONTROL_AF_REGIONS, null)
            b.set(CaptureRequest.CONTROL_AE_REGIONS, null)
            b.set(CaptureRequest.CONTROL_AE_LOCK, false)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            s.capture(b.build(), captureCallbackA, camHandler)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            applyCommonParameters(b, desc, zoomRatioA, isPrimary = true)
            s.setRepeatingRequest(b.build(), captureCallbackA, camHandler)
        } catch (_: Throwable) {
        }
    }

    fun getPrimaryLensDescriptor(): CameraLensDescriptor? = descriptorA
    fun getSecondaryLensDescriptor(): CameraLensDescriptor? = descriptorB
    fun getMaxZoomA(): Float = descriptorA?.maxZoom ?: 10f
    fun getMinZoomA(): Float = descriptorA?.minZoom ?: 0.6f

    private fun closeAllCamerasInternal() {
        camHandler?.removeCallbacks(resumeContinuousAfRunnable)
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

        val concBack = profile.concurrentBackCamera
        val ultraBack = profile.proUltraZoomBackCamera ?: concBack
        val frontCam = profile.primaryFrontCamera

        when (sessionMode) {
            CameraSessionMode.SINGLE_PRO_BACK -> {
                if (ultraBack == null) {
                    onStatusMessage("No se encontró cámara trasera")
                    return
                }
                descriptorA = ultraBack
                descriptorB = null
                zoomRatioA = zoomRatioA.coerceIn(ultraBack.minZoom, ultraBack.maxZoom)
                compositor.dualActive = false
                compositor.resetFrameFlags(resetA = true, resetB = true)
                val sizeA = chooseOptimalStreamSize(ultraBack.cameraId, qualityPreset, isConcurrent = false)
                compositor.updateStreamBufferSizes(sizeA.width, sizeA.height, sizeA.width, sizeA.height)
                openSingleCamera(
                    cameraId = ultraBack.cameraId,
                    targetSurface = compositor.camASurface ?: return,
                    fps = qualityPreset.fps,
                    isPrimary = true,
                    onReady = {
                        onActiveStateChanged(false, "PRO ID ${ultraBack.cameraId} · ${sizeA.height}p@${qualityPreset.fps}")
                        scheduleInitialAfKick()
                    }
                )
            }

            CameraSessionMode.SINGLE_PRO_FRONT -> {
                val target = frontCam ?: concBack ?: return
                descriptorA = target
                descriptorB = null
                zoomRatioA = zoomRatioA.coerceIn(target.minZoom, target.maxZoom)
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
                        onActiveStateChanged(false, "SELFIE 32MP · ${sizeA.height}p")
                    }
                )
            }

            CameraSessionMode.DUAL_BACK_FRONT -> {
                if (concBack == null) return
                descriptorA = concBack
                descriptorB = frontCam
                zoomRatioA = zoomRatioA.coerceIn(concBack.minZoom, concBack.maxZoom)
                zoomRatioB = if (frontCam != null) zoomRatioB.coerceIn(frontCam.minZoom, frontCam.maxZoom) else 1.0f
                compositor.dualActive = frontCam != null
                compositor.resetFrameFlags(resetA = true, resetB = true)

                val effectivePreset = if (use720pSafeStream) {
                    VideoQualityPreset.HD_720P_30
                } else if (qualityPreset.width > 1440) {
                    VideoQualityPreset.FHD_1080P_30
                } else {
                    qualityPreset
                }

                // Negotiate HAL-verified concurrent stream sizes so Rear ID 0 is NEVER evicted when Front ID 1 opens
                val (sizeA, sizeB) = if (frontCam != null) {
                    negotiateConcurrentSizes(concBack.cameraId, frontCam.cameraId, effectivePreset)
                } else {
                    val s = chooseOptimalStreamSize(concBack.cameraId, effectivePreset, isConcurrent = true)
                    s to s
                }
                compositor.updateStreamBufferSizes(sizeA.width, sizeA.height, sizeB.width, sizeB.height)

                openSingleCamera(
                    cameraId = concBack.cameraId,
                    targetSurface = compositor.camASurface ?: return,
                    fps = 30,
                    isPrimary = true,
                    onReady = {
                        scheduleInitialAfKick()
                        if (frontCam != null) {
                            openSecondaryFrontOrAuxCamera(frontCam.cameraId, sizeA, sizeB, use720pSafeStream)
                        } else {
                            onActiveStateChanged(false, "Cámara trasera activa")
                        }
                    }
                )
            }

            CameraSessionMode.DUAL_REAR_LENSES -> {
                val multiBack = concBack ?: ultraBack ?: return
                compositor.resetFrameFlags(resetA = true, resetB = true)
                openDualRearLensesInternal(profile, multiBack, use720pSafeStream)
            }
        }
    }

    private fun negotiateConcurrentSizes(
        backId: String,
        frontId: String,
        desired: VideoQualityPreset
    ): Pair<Size, Size> {
        val candidatePairs = mutableListOf<Pair<Size, Size>>()
        val bFhd = chooseOptimalStreamSize(backId, VideoQualityPreset.FHD_1080P_30, isConcurrent = true)
        val fFhd = chooseOptimalStreamSize(frontId, VideoQualityPreset.FHD_1080P_30, isConcurrent = true)
        val bHd = chooseOptimalStreamSize(backId, VideoQualityPreset.HD_720P_30, isConcurrent = true)
        val fHd = chooseOptimalStreamSize(frontId, VideoQualityPreset.HD_720P_30, isConcurrent = true)

        if (desired.width >= 1080) {
            candidatePairs.add(bFhd to fFhd)
            candidatePairs.add(bFhd to fHd)
        }
        candidatePairs.add(bHd to fHd)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && camExecutor != null) {
            val dummyCallback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {}
                override fun onConfigureFailed(session: CameraCaptureSession) {}
            }
            for ((sA, sB) in candidatePairs) {
                try {
                    val outA = OutputConfiguration(sA, SurfaceTexture::class.java)
                    val outB = OutputConfiguration(sB, SurfaceTexture::class.java)
                    val cfgA = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(outA), camExecutor!!, dummyCallback)
                    val cfgB = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(outB), camExecutor!!, dummyCallback)
                    val supported = cameraManager.isConcurrentSessionConfigurationSupported(
                        mapOf(backId to cfgA, frontId to cfgB)
                    )
                    if (supported) {
                        return sA to sB
                    }
                } catch (_: Throwable) {
                }
            }
        }
        return candidatePairs.first()
    }

    private fun scheduleInitialAfKick() {
        camHandler?.postDelayed({
            if (!manualSettings.isManualFocus && !manualSettings.aeAfLocked) {
                val st = lastAfStateA
                if (st == CaptureResult.CONTROL_AF_STATE_INACTIVE ||
                    st == CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED ||
                    st == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                ) {
                    triggerTapToFocus(0.5f, 0.5f, lockAfterFocus = false)
                }
            }
        }, 380L)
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
                                "DUAL {${descriptorA?.cameraId}+${secondId}} · ${sizeA.height}p+${sizeB.height}p"
                            )
                        },
                        onFailed = {
                            if (!already720p && !fallbackTried720p) {
                                fallbackTried720p = true
                                configureSession(sessionMode, qualityPreset, force720pFallback = true)
                            } else {
                                compositor.dualActive = false
                                onActiveStateChanged(false, "ISP Único · Swap en vivo")
                                onStatusMessage("El ISP limitó el segundo flujo a esta calidad")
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
                        onActiveStateChanged(false, "ISP Único")
                        onStatusMessage("Error abriendo 2ª cámara ($error)")
                    }
                }
            }, camHandler)
        } catch (t: Throwable) {
            compositor.dualActive = false
            onActiveStateChanged(false, "ISP Único")
            onStatusMessage("Aviso Camera2: ${t.localizedMessage ?: "2º sensor ocupado"}")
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

        // Build preferred Xiaomi 15T Pro physical pairs: (Main 23mm + Tele 114mm 5x) first!
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && physIds.size >= 2) {
            val orderedPairs = mutableListOf<Pair<String, String>>()
            val mainPhys = physIds.firstOrNull { id ->
                profile.lenses.find { it.cameraId == id }?.equivalent35mm in 20..28
            } ?: physIds[0]
            val telePhys = physIds.firstOrNull { id ->
                (profile.lenses.find { it.cameraId == id }?.equivalent35mm ?: 0) >= 60
            }
            val uwPhys = physIds.firstOrNull { id ->
                (profile.lenses.find { it.cameraId == id }?.equivalent35mm ?: 30) <= 18
            }

            if (telePhys != null && telePhys != mainPhys) orderedPairs.add(mainPhys to telePhys)
            if (uwPhys != null && uwPhys != mainPhys) orderedPairs.add(mainPhys to uwPhys)
            if (uwPhys != null && telePhys != null && uwPhys != telePhys) orderedPairs.add(uwPhys to telePhys)
            if (orderedPairs.isEmpty()) orderedPairs.add(physIds[0] to physIds[1])

            val (physA, physB) = orderedPairs[rearLensPairIndex % orderedPairs.size]
            val descPhysA = profile.lenses.find { it.cameraId == physA }
            val descPhysB = profile.lenses.find { it.cameraId == physB }
            descriptorA = logicalBack
            descriptorB = descPhysB ?: logicalBack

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
                                        val reqBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                        reqBuilder.addTarget(surfaceA)
                                        reqBuilder.addTarget(surfaceB)
                                        reqBuilder.set(
                                            CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                                            chooseBestFpsRange(logicalBack.cameraId, 30)
                                        )
                                        builderA = reqBuilder
                                        compositor.dualActive = true
                                        applyRepeatingParametersA()
                                        scheduleInitialAfKick()
                                        val mmA = descPhysA?.equivalent35mm ?: 23
                                        val mmB = descPhysB?.equivalent35mm ?: 114
                                        onActiveStateChanged(true, "DUAL TRASERA ${mmA}mm + ${mmB}mm")
                                        onStatusMessage("Doble óptica trasera activa (${mmA}mm + ${mmB}mm)")
                                    }

                                    override fun onConfigureFailed(session: CameraCaptureSession) {
                                        if (!use720pSafeStream && !fallbackTried720p) {
                                            fallbackTried720p = true
                                            openDualRearLensesInternal(profile, logicalBack, true)
                                        } else {
                                            tryAuxRearCamerasOrFallback()
                                        }
                                    }
                                }
                            )
                            camera.createCaptureSession(sessionCfg)
                        } catch (_: Throwable) {
                            tryAuxRearCamerasOrFallback()
                        }
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        tryAuxRearCamerasOrFallback()
                    }
                }, camHandler)
                return
            } catch (_: Throwable) {
            }
        }

        tryAuxRearCamerasOrFallback()
    }

    private fun tryAuxRearCamerasOrFallback() {
        onStatusMessage("HyperOS restringió 2 sub-lentes traseros simultáneos en esta sesión. Volviendo a Dual Trasera + Selfie.")
        sessionMode = CameraSessionMode.DUAL_BACK_FRONT
        openRequestedModeInternal(false)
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
                    if (isPrimary && cameraDeviceA === camera) {
                        cameraDeviceA = null
                        if (sessionMode == CameraSessionMode.DUAL_BACK_FRONT && !fallbackTried720p) {
                            fallbackTried720p = true
                            configureSession(sessionMode, VideoQualityPreset.HD_720P_30, force720pFallback = true)
                        }
                    }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    onStatusMessage("Error cámara $cameraId (código $error)")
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
        // Use TEMPLATE_PREVIEW for responsive PDAF autofocus + 3A on MediaTek MT6991
        val template = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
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
            s.setRepeatingRequest(b.build(), captureCallbackA, camHandler)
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
        // Always explicitly set CONTROL_MODE_AUTO so 3A (PDAF + AE + AWB) is active on MediaTek HAL
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_DISABLED)

        // 1. Zoom Ratio (0.6x Ultra-Wide -> 1x Main -> 2x -> 5x Tele -> up to 100x on ID 5)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && desc != null) {
            val z = zoomRatio.coerceIn(desc.minZoom, desc.maxZoom)
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, z)
        }

        // 2. AOSP-compliant Stabilization (NEVER turn on BOTH OIS and EIS simultaneously — prevents VCM/AF conflict!)
        when (stabilizationMode) {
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

            StabilizationMode.ULTRA_STEADY_OIS_EIS -> {
                // Per Android Camera2 spec: set LENS_OIS=OFF when VIDEO_STABILIZATION is ON so HAL coordinates both internally
                if (desc?.supportsOis == true) {
                    builder.set(
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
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
                } else if (desc?.supportsOis == true) {
                    builder.set(
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                    )
                }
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
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
            val bestAfB = pickBestContinuousAfMode(desc)
            builder.set(CaptureRequest.CONTROL_AF_MODE, bestAfB)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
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

        // 6. Focus: Manual Diopters vs Continuous Multi-Directional PDAF
        if (manualSettings.isManualFocus && (desc?.minFocusDistance ?: 0f) > 0f) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            val diopters = manualSettings.focusDiopters.coerceIn(0f, desc!!.minFocusDistance)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, diopters)
        } else if (!manualSettings.aeAfLocked) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, pickBestContinuousAfMode(desc))
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
        }
    }

    private fun pickBestContinuousAfMode(desc: CameraLensDescriptor?): Int {
        val modes = desc?.afAvailableModes.orEmpty()
        return when {
            modes.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE) ->
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            modes.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO) ->
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            modes.contains(CameraMetadata.CONTROL_AF_MODE_AUTO) ->
                CameraMetadata.CONTROL_AF_MODE_AUTO
            else -> CameraMetadata.CONTROL_AF_MODE_OFF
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

            val desiredW = maxOf(preset.width, preset.height).let { if (isConcurrent) it.coerceAtMost(1920) else it }
            val desiredH = minOf(preset.width, preset.height).let { if (isConcurrent) it.coerceAtMost(1080) else it }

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
