package com.hyperdualcam.xiaomi15tpro

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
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
import android.media.Image
import android.media.ImageReader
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

    // Hardware RAW_SENSOR DNG capture pipeline (for LEVEL_3 single-camera modes)
    private var rawImageReader: ImageReader? = null
    private var rawCharsA: CameraCharacteristics? = null
    private val rawCaptureLock = Any()
    private var pendingRawImage: Image? = null
    private var pendingRawResult: TotalCaptureResult? = null
    private var pendingRawCallback: ((CameraCharacteristics, TotalCaptureResult, Image) -> Unit)? = null

    // Hardware native-resolution JPEG capture pipeline (for single-camera modes)
    private var jpegImageReader: ImageReader? = null
    private val jpegCaptureLock = Any()
    private var pendingJpegCallback: ((ByteArray) -> Unit)? = null
    private var pendingJpegFallback: (() -> Unit)? = null
    private var jpegTimeoutRunnable: Runnable? = null

    var sessionMode: CameraSessionMode = CameraSessionMode.DUAL_BACK_FRONT
        private set
    var qualityPreset: VideoQualityPreset = VideoQualityPreset.FHD_1080P_30
        private set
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
    @Volatile var activeAchievedFps: Int = 30
        private set
    @Volatile var activeIsHighSpeed: Boolean = false
        private set
    @Volatile var isDualHardwareSupported: Boolean = true
        private set

    private var rearLensPairIndex: Int = 0
    private var fallbackTried720p: Boolean = false
    private var openingSecondaryCamera: Boolean = false

    private val resumeContinuousAfRunnable = Runnable {
        if (!manualSettings.isManualFocus && !manualSettings.aeAfLocked && sessionMode != CameraSessionMode.SUPER_MOON) {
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
        val leavingSuperMoon = sessionMode == CameraSessionMode.SUPER_MOON && mode != CameraSessionMode.SUPER_MOON
        val enteringSuperMoon = mode == CameraSessionMode.SUPER_MOON

        sessionMode = mode
        qualityPreset = quality
        if (!force720pFallback) {
            fallbackTried720p = false
        }

        if (enteringSuperMoon) {
            // Apply Looney-11 lunar exposure baseline + optical infinity focus + Pure OIS
            stabilizationMode = StabilizationMode.PURE_OPTICAL_OIS
            manualSettings = manualSettings.copy(
                superMoonMode = true,
                isManualExposure = true,
                iso = 100,
                shutterNs = 4_000_000L, // 1/250s crisp craters
                isManualFocus = true,
                focusDiopters = 0.0f, // Optical infinity
                aeAfLocked = false
            )
            compositor.superMoonMode = true
        } else if (leavingSuperMoon) {
            manualSettings = manualSettings.copy(
                superMoonMode = false,
                isManualExposure = false,
                isManualFocus = false,
                focusDiopters = 0.0f,
                aeAfLocked = false
            )
            compositor.superMoonMode = false
            zoomRatioA = 1.0f
        }

        camHandler?.post {
            openRequestedModeInternal(force720pFallback)
        }
    }

    fun cycleRearLensPair() {
        rearLensPairIndex++
        configureSession(mode = CameraSessionMode.DUAL_REAR_LENSES, quality = qualityPreset)
    }

    private var lastPhysicalSubLensKeyA: String = "main"

    private fun computeSubLensKey(desc: CameraLensDescriptor?, zoomRatio: Float): String {
        val activeSub = resolveActivePhysicalSubLens(desc, zoomRatio)
        if (activeSub != null) return "phys_${activeSub.cameraId}"
        return when {
            zoomRatio < 0.95f -> "uw"
            zoomRatio >= 4.6f -> "tele"
            else -> "main"
        }
    }

    fun setZoomA(ratio: Float) {
        val desc = descriptorA
        val clamped = if (desc != null) {
            ratio.coerceIn(desc.minZoom, desc.maxZoom)
        } else {
            ratio.coerceIn(0.6f, 10f)
        }
        val prevKey = lastPhysicalSubLensKeyA
        val nextKey = computeSubLensKey(desc, clamped)
        zoomRatioA = clamped
        lastPhysicalSubLensKeyA = nextKey

        camHandler?.post {
            if (prevKey != nextKey && !manualSettings.isManualFocus) {
                // Crossing dynamic physical sub-lens boundary (0.5x/0.6x UW, 1x Main, 2x/3x/5x/10x Tele):
                // Clear stale AF/AE metering regions from previous lens and re-converge cleanly on new sub-lens!
                onPhysicalLensBoundaryCrossedInternal()
            } else {
                applyRepeatingParametersA()
            }
        }
    }

    private fun onPhysicalLensBoundaryCrossedInternal() {
        val desc = descriptorA ?: return
        val b = builderA ?: return
        val s = sessionA ?: return
        camHandler?.removeCallbacks(resumeContinuousAfRunnable)
        try {
            b.set(CaptureRequest.CONTROL_AF_REGIONS, null)
            b.set(CaptureRequest.CONTROL_AE_REGIONS, null)
            b.set(CaptureRequest.CONTROL_AE_LOCK, false)
            applyCommonParameters(b, desc, zoomRatioA, isPrimary = true)
            if (s !is CameraConstrainedHighSpeedCaptureSession) {
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                s.capture(b.build(), captureCallbackA, camHandler)
            }

            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            submitRepeatingA(s, b)

            // Schedule a clean focus verification check 240ms after physical sub-lens switch (fixes 0.6x UW blur!)
            if (s !is CameraConstrainedHighSpeedCaptureSession) {
                camHandler?.postDelayed({
                    if (!manualSettings.isManualFocus && !manualSettings.aeAfLocked && sessionMode != CameraSessionMode.SUPER_MOON) {
                        val supportsAutoAf = desc.afAvailableModes.contains(CameraMetadata.CONTROL_AF_MODE_AUTO)
                        if (supportsAutoAf && (
                                lastAfStateA == CaptureResult.CONTROL_AF_STATE_INACTIVE ||
                                    lastAfStateA == CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED ||
                                    lastAfStateA == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                                )
                        ) {
                            triggerTapToFocus(0.5f, 0.5f, lockAfterFocus = false)
                        }
                    }
                }, 240L)
            }
        } catch (_: Throwable) {
            applyRepeatingParametersA()
        }
    }

    private fun resolveActivePhysicalSubLens(
        logicalDesc: CameraLensDescriptor?,
        zoomRatio: Float
    ): CameraLensDescriptor? {
        if (logicalDesc == null || logicalDesc.physicalSubIds.isEmpty()) return null
        val lenses = hardwareProfile?.lenses ?: return null
        val subDescs = logicalDesc.physicalSubIds.mapNotNull { id -> lenses.find { it.cameraId == id } }
        if (subDescs.isEmpty()) return null
        val idx = Xiaomi15TProOptics.resolvePhysicalSubLensIndex(
            zoomRatio = zoomRatio,
            mainEq35mm = logicalDesc.equivalent35mm,
            subLensEq35mmList = subDescs.map { it.equivalent35mm }
        )
        return subDescs.getOrNull(idx)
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
        val rawChanged = newSettings.rawDngEnabled != manualSettings.rawDngEnabled
        manualSettings = newSettings
        compositor.beautyStrength = newSettings.beautyStrength
        compositor.beautyTarget = newSettings.beautyTarget
        compositor.superMoonMode = newSettings.superMoonMode || sessionMode == CameraSessionMode.SUPER_MOON

        if (requiresReopen || (rawChanged && !compositor.dualActive)) {
            configureSession(sessionMode, qualityPreset)
        } else {
            camHandler?.post {
                applyRepeatingParametersA()
                applyRepeatingParametersB()
            }
        }
    }

    /**
     * Captures a true hardware 12/14-bit RAW_SENSOR DNG frame paired with TotalCaptureResult
     * on LEVEL_3 sensors (Single Pro Back / Front / Super Moon modes).
     */
    fun captureRawDng(
        onCaptured: (CameraCharacteristics, TotalCaptureResult, Image) -> Unit,
        onUnavailable: (String) -> Unit
    ) {
        camHandler?.post {
            val reader = rawImageReader
            val session = sessionA
            val device = cameraDeviceA
            val chars = rawCharsA
            val desc = descriptorA

            if (compositor.dualActive) {
                onUnavailable("RAW DNG funciona en modo Pro Única o Súper Luna (en Dual se guarda foto JPEG)")
                return@post
            }
            if (reader == null || session == null || device == null || chars == null || desc == null || !desc.supportsRaw) {
                onUnavailable("Sensor activo sin captura RAW disponible — guardada foto JPEG")
                return@post
            }

            synchronized(rawCaptureLock) {
                try { pendingRawImage?.close() } catch (_: Throwable) {}
                pendingRawImage = null
                pendingRawResult = null
                pendingRawCallback = onCaptured
            }

            try {
                val still = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                still.addTarget(reader.surface)
                applyCommonParameters(still, desc, zoomRatioA, isPrimary = true)
                still.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)

                session.capture(
                    still.build(),
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            s: CameraCaptureSession,
                            req: CaptureRequest,
                            res: TotalCaptureResult
                        ) {
                            synchronized(rawCaptureLock) {
                                pendingRawResult = res
                                tryDispatchRawPairLocked()
                            }
                        }
                    },
                    camHandler
                )
            } catch (t: Throwable) {
                synchronized(rawCaptureLock) { pendingRawCallback = null }
                onUnavailable("No se pudo disparar RAW DNG: ${t.localizedMessage ?: "HAL ocupado"}")
            }
        }
    }

    /**
     * Captures a genuine native-resolution hardware JPEG frame via Camera2 ImageReader (single-camera modes).
     * Falls back cleanly via [onFallback] if the active session cannot capture hardware JPEG (e.g., Dual or High-Speed).
     */
    fun captureHighResJpeg(
        deviceOrientationDegrees: Int,
        onCaptured: (ByteArray) -> Unit,
        onFallback: () -> Unit
    ) {
        camHandler?.post {
            val reader = jpegImageReader
            val session = sessionA
            val device = cameraDeviceA
            val desc = descriptorA

            if (compositor.dualActive ||
                activeIsHighSpeed ||
                reader == null ||
                session == null ||
                session is CameraConstrainedHighSpeedCaptureSession ||
                device == null ||
                desc == null
            ) {
                onFallback()
                return@post
            }

            synchronized(jpegCaptureLock) {
                jpegTimeoutRunnable?.let { camHandler?.removeCallbacks(it) }
                pendingJpegCallback = onCaptured
                pendingJpegFallback = onFallback
                val timeout = Runnable {
                    val fb = synchronized(jpegCaptureLock) {
                        val f = pendingJpegFallback
                        pendingJpegCallback = null
                        pendingJpegFallback = null
                        jpegTimeoutRunnable = null
                        f
                    }
                    fb?.invoke()
                }
                jpegTimeoutRunnable = timeout
                camHandler?.postDelayed(timeout, 2500L)
            }

            try {
                val still = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                still.addTarget(reader.surface)
                applyCommonParameters(still, desc, zoomRatioA, isPrimary = true)
                still.set(CaptureRequest.JPEG_QUALITY, 96.toByte())
                still.set(CaptureRequest.JPEG_ORIENTATION, computeJpegOrientation(desc, deviceOrientationDegrees))
                session.capture(still.build(), null, camHandler)
            } catch (_: Throwable) {
                val fb = synchronized(jpegCaptureLock) {
                    jpegTimeoutRunnable?.let { camHandler?.removeCallbacks(it) }
                    val f = pendingJpegFallback
                    pendingJpegCallback = null
                    pendingJpegFallback = null
                    jpegTimeoutRunnable = null
                    f
                }
                fb?.invoke()
            }
        }
    }

    private fun computeJpegOrientation(desc: CameraLensDescriptor, deviceOrientationDegrees: Int): Int {
        // Convert our sensor convention (90=portrait, 0=land-left, 180=land-right, 270=upside-down)
        // to AOSP clockwise device rotation (0=portrait, 270=land-left, 90=land-right, 180=upside-down)
        val cwDeviceRot = when (deviceOrientationDegrees) {
            0 -> 270
            180 -> 90
            270 -> 180
            else -> 0
        }
        return if (desc.lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            (desc.sensorOrientation - cwDeviceRot + 360) % 360
        } else {
            (desc.sensorOrientation + cwDeviceRot + 360) % 360
        }
    }

    private fun tryDispatchRawPairLocked() {
        val img = pendingRawImage ?: return
        val res = pendingRawResult ?: return
        val cb = pendingRawCallback ?: return
        val chars = rawCharsA ?: return
        pendingRawImage = null
        pendingRawResult = null
        pendingRawCallback = null
        cb(chars, res, img)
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

                b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                if (s is CameraConstrainedHighSpeedCaptureSession) {
                    if (maxAf > 0 && !manualSettings.isManualFocus) {
                        b.set(CaptureRequest.CONTROL_AF_REGIONS, metering)
                    }
                    if (maxAe > 0 && !manualSettings.isManualExposure) {
                        b.set(CaptureRequest.CONTROL_AE_REGIONS, metering)
                        b.set(CaptureRequest.CONTROL_AE_LOCK, lockAfterFocus)
                    }
                    submitRepeatingA(s, b)
                } else {
                    b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                    s.capture(b.build(), captureCallbackA, camHandler)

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
                }

                if (lockAfterFocus) {
                    manualSettings = manualSettings.copy(aeAfLocked = true)
                } else if (sessionMode != CameraSessionMode.SUPER_MOON) {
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
            if (s !is CameraConstrainedHighSpeedCaptureSession) {
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                s.capture(b.build(), captureCallbackA, camHandler)
            }
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            applyCommonParameters(b, desc, zoomRatioA, isPrimary = true)
            submitRepeatingA(s, b)
        } catch (_: Throwable) {
        }
    }

    fun getPrimaryLensDescriptor(): CameraLensDescriptor? = descriptorA
    fun getSecondaryLensDescriptor(): CameraLensDescriptor? = descriptorB
    fun getMaxZoomA(): Float = descriptorA?.maxZoom ?: 10f
    fun getMinZoomA(): Float = descriptorA?.minZoom ?: 0.6f
    fun getMaxZoomB(): Float = descriptorB?.maxZoom ?: 10f
    fun getMinZoomB(): Float = descriptorB?.minZoom ?: 1.0f

    private fun closeAllCamerasInternal() {
        camHandler?.removeCallbacks(resumeContinuousAfRunnable)
        openingSecondaryCamera = false
        activeIsHighSpeed = false
        synchronized(rawCaptureLock) {
            try { pendingRawImage?.close() } catch (_: Throwable) {}
            pendingRawImage = null
            pendingRawResult = null
            pendingRawCallback = null
        }
        synchronized(jpegCaptureLock) {
            jpegTimeoutRunnable?.let { camHandler?.removeCallbacks(it) }
            jpegTimeoutRunnable = null
            pendingJpegCallback = null
            pendingJpegFallback = null
        }
        try { sessionA?.close() } catch (_: Throwable) {}
        try { sessionB?.close() } catch (_: Throwable) {}
        try { cameraDeviceA?.close() } catch (_: Throwable) {}
        try { cameraDeviceB?.close() } catch (_: Throwable) {}
        try { rawImageReader?.close() } catch (_: Throwable) {}
        try { jpegImageReader?.close() } catch (_: Throwable) {}
        sessionA = null
        sessionB = null
        cameraDeviceA = null
        cameraDeviceB = null
        builderA = null
        builderB = null
        rawImageReader = null
        jpegImageReader = null
        rawCharsA = null
    }

    @SuppressLint("MissingPermission")
    private fun openRequestedModeInternal(use720pSafeStream: Boolean) {
        closeAllCamerasInternal()
        val profile = hardwareProfile ?: profiler.inspectHardware().also { hardwareProfile = it }

        val concBack = profile.concurrentBackCamera
        val ultraBack = profile.proUltraZoomBackCamera ?: concBack
        val frontCam = profile.primaryFrontCamera

        when (sessionMode) {
            CameraSessionMode.SINGLE_PRO_BACK, CameraSessionMode.SUPER_MOON -> {
                if (ultraBack == null) {
                    onStatusMessage("No se encontró cámara trasera")
                    return
                }
                descriptorA = ultraBack
                descriptorB = null
                val isMoon = sessionMode == CameraSessionMode.SUPER_MOON
                zoomRatioA = if (isMoon) {
                    zoomRatioA.coerceIn(minOf(10f, ultraBack.maxZoom), ultraBack.maxZoom)
                } else {
                    zoomRatioA.coerceIn(ultraBack.minZoom, ultraBack.maxZoom)
                }
                compositor.dualActive = false
                compositor.camAIsFront = false
                compositor.camBIsFront = false
                compositor.superMoonMode = isMoon
                compositor.resetFrameFlags(resetA = true, resetB = true)

                val wantsHighSpeed = !isMoon && qualityPreset.fps >= 120 && !hasRegularFpsRange(ultraBack.cameraId, qualityPreset.fps)
                val hsConfig = if (wantsHighSpeed) chooseHighSpeedConfig(ultraBack.cameraId, qualityPreset) else null
                val sizeA = hsConfig?.first ?: chooseOptimalStreamSize(ultraBack.cameraId, qualityPreset, isConcurrent = false)
                compositor.updateStreamBufferSizes(sizeA.width, sizeA.height, sizeA.width, sizeA.height)
                val attachRaw = hsConfig == null && manualSettings.rawDngEnabled && ultraBack.supportsRaw
                val attachJpeg = hsConfig == null && ultraBack.maxJpegWidth > 0 && ultraBack.maxJpegHeight > 0
                openSingleCamera(
                    cameraId = ultraBack.cameraId,
                    targetSurface = compositor.camASurface ?: return,
                    fps = qualityPreset.fps,
                    isPrimary = true,
                    attachRawReader = attachRaw,
                    attachJpegReader = attachJpeg,
                    rawDesc = ultraBack,
                    highSpeedRange = hsConfig?.second,
                    onReady = {
                        val tag = if (isMoon) "SÚPER LUNA ${"%.0f".format(zoomRatioA)}x" else "PRO ID ${ultraBack.cameraId}"
                        val hsTag = if (activeIsHighSpeed) " · HS" else ""
                        val rawTag = if (rawImageReader != null) " · RAW" else ""
                        onActiveStateChanged(false, "$tag · ${sizeA.height}p@${activeAchievedFps}$hsTag$rawTag")
                        if (!isMoon && !activeIsHighSpeed) scheduleInitialAfKick()
                    }
                )
            }

            CameraSessionMode.SINGLE_PRO_FRONT -> {
                val target = frontCam ?: concBack ?: return
                descriptorA = target
                descriptorB = null
                zoomRatioA = zoomRatioA.coerceIn(target.minZoom, target.maxZoom)
                compositor.dualActive = false
                compositor.camAIsFront = target.lensFacing == CameraCharacteristics.LENS_FACING_FRONT
                compositor.camBIsFront = false
                compositor.superMoonMode = false
                compositor.resetFrameFlags(resetA = true, resetB = true)

                val frontSafePreset = if (qualityPreset == VideoQualityPreset.UHD_8K_30 || qualityPreset == VideoQualityPreset.UHD_4K_120) {
                    VideoQualityPreset.UHD_4K_60
                } else {
                    qualityPreset
                }
                val sizeA = chooseOptimalStreamSize(target.cameraId, frontSafePreset, isConcurrent = false)
                compositor.updateStreamBufferSizes(sizeA.width, sizeA.height, sizeA.width, sizeA.height)
                val attachRaw = manualSettings.rawDngEnabled && target.supportsRaw
                val attachJpeg = target.maxJpegWidth > 0 && target.maxJpegHeight > 0
                openSingleCamera(
                    cameraId = target.cameraId,
                    targetSurface = compositor.camASurface ?: return,
                    fps = frontSafePreset.fps.coerceAtMost(60),
                    isPrimary = true,
                    attachRawReader = attachRaw,
                    attachJpegReader = attachJpeg,
                    rawDesc = target,
                    highSpeedRange = null,
                    onReady = {
                        val rawTag = if (rawImageReader != null) " · RAW" else ""
                        onActiveStateChanged(false, "FRONTAL PRO · ${sizeA.height}p@${activeAchievedFps}$rawTag")
                    }
                )
            }

            CameraSessionMode.DUAL_BACK_FRONT -> {
                if (concBack == null) return
                if (frontCam == null) {
                    fallbackToSingleRearBecauseUnsupported("No se encontró cámara frontal — modo Pro Única activo")
                    return
                }
                descriptorA = concBack
                descriptorB = frontCam
                zoomRatioA = zoomRatioA.coerceIn(concBack.minZoom, concBack.maxZoom)
                zoomRatioB = zoomRatioB.coerceIn(frontCam.minZoom, frontCam.maxZoom)
                compositor.dualActive = true
                compositor.camAIsFront = false
                compositor.camBIsFront = true
                compositor.superMoonMode = false
                compositor.resetFrameFlags(resetA = true, resetB = true)

                val effectivePreset = when {
                    use720pSafeStream -> VideoQualityPreset.HD_720P_30
                    qualityPreset.width > 1080 -> VideoQualityPreset.FHD_1080P_30
                    else -> qualityPreset
                }
                val dualFps = if (effectivePreset == VideoQualityPreset.FHD_1080P_60 && !use720pSafeStream) 60 else 30

                val (sizeA, sizeB) = negotiateConcurrentSizes(concBack.cameraId, frontCam.cameraId, effectivePreset)
                compositor.updateStreamBufferSizes(sizeA.width, sizeA.height, sizeB.width, sizeB.height)

                openSingleCamera(
                    cameraId = concBack.cameraId,
                    targetSurface = compositor.camASurface ?: return,
                    fps = dualFps,
                    isPrimary = true,
                    attachRawReader = false,
                    attachJpegReader = false,
                    rawDesc = null,
                    highSpeedRange = null,
                    onReady = {
                        scheduleInitialAfKick()
                        openSecondaryFrontOrAuxCamera(frontCam.cameraId, sizeA, sizeB, dualFps, use720pSafeStream)
                    }
                )
            }

            CameraSessionMode.DUAL_REAR_LENSES -> {
                val multiBack = concBack ?: ultraBack ?: return
                compositor.camAIsFront = false
                compositor.camBIsFront = false
                compositor.superMoonMode = false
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
                    if (supported) return sA to sB
                } catch (_: Throwable) {
                }
            }
        }
        return candidatePairs.first()
    }

    private fun scheduleInitialAfKick() {
        camHandler?.postDelayed({
            if (!manualSettings.isManualFocus && !manualSettings.aeAfLocked && sessionMode != CameraSessionMode.SUPER_MOON) {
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
        fps: Int,
        already720p: Boolean
    ) {
        val surfaceB = compositor.camBSurface ?: return
        openingSecondaryCamera = true
        try {
            cameraManager.openCamera(secondId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    openingSecondaryCamera = false
                    if (sessionMode != CameraSessionMode.DUAL_BACK_FRONT || cameraDeviceA == null) {
                        camera.close()
                        return
                    }
                    cameraDeviceB = camera
                    createStandardSession(
                        camera = camera,
                        surface = surfaceB,
                        fps = fps.coerceAtMost(60),
                        isPrimary = false,
                        attachRawReader = false,
                        attachJpegReader = false,
                        rawDesc = null,
                        highSpeedRange = null,
                        onConfigured = {
                            isDualHardwareSupported = true
                            compositor.dualActive = true
                            onActiveStateChanged(
                                true,
                                "DUAL {${descriptorA?.cameraId}+${secondId}} · ${sizeA.height}p+${sizeB.height}p"
                            )
                        },
                        onFailed = {
                            if (!already720p && !fallbackTried720p) {
                                fallbackTried720p = true
                                configureSession(sessionMode, VideoQualityPreset.HD_720P_30, force720pFallback = true)
                            } else {
                                fallbackToSingleRearBecauseUnsupported("Este dispositivo no soporta 2 cámaras simultáneas — modo Pro Única activo")
                            }
                        }
                    )
                }

                override fun onDisconnected(camera: CameraDevice) {
                    openingSecondaryCamera = false
                    camera.close()
                    if (cameraDeviceB === camera) cameraDeviceB = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    openingSecondaryCamera = false
                    camera.close()
                    if (cameraDeviceB === camera) cameraDeviceB = null
                    val skip720Retry = (error == ERROR_MAX_CAMERAS_IN_USE) &&
                        (hardwareProfile?.hasCertifiedBackFrontConcurrent == false)
                    if (!skip720Retry && !already720p && !fallbackTried720p) {
                        fallbackTried720p = true
                        configureSession(sessionMode, VideoQualityPreset.HD_720P_30, force720pFallback = true)
                    } else {
                        fallbackToSingleRearBecauseUnsupported("Hardware sin cámaras concurrentes (cód. $error) — modo Pro Única activo")
                    }
                }
            }, camHandler)
        } catch (t: Throwable) {
            openingSecondaryCamera = false
            fallbackToSingleRearBecauseUnsupported("2ª cámara no disponible simultáneamente — modo Pro Única activo")
        }
    }

    private fun fallbackToSingleRearBecauseUnsupported(reason: String) {
        isDualHardwareSupported = false
        openingSecondaryCamera = false
        sessionMode = CameraSessionMode.SINGLE_PRO_BACK
        descriptorB = null
        compositor.dualActive = false
        compositor.camBIsFront = false
        onStatusMessage(reason)
        if (cameraDeviceA == null || sessionA == null) {
            // Camera A was evicted by non-concurrent HAL — cleanly reopen rear Pro camera!
            openRequestedModeInternal(false)
        } else {
            onActiveStateChanged(false, "Pro Única · Dispositivo sin modo dual")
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
        onStatusMessage("El HAL restringió 2 sub-lentes traseros simultáneos. Volviendo a Dual Trasera + Selfie.")
        sessionMode = CameraSessionMode.DUAL_BACK_FRONT
        openRequestedModeInternal(false)
    }

    @SuppressLint("MissingPermission")
    private fun openSingleCamera(
        cameraId: String,
        targetSurface: Surface,
        fps: Int,
        isPrimary: Boolean,
        attachRawReader: Boolean,
        attachJpegReader: Boolean,
        rawDesc: CameraLensDescriptor?,
        highSpeedRange: Range<Int>?,
        onReady: () -> Unit
    ) {
        try {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (isPrimary) {
                        cameraDeviceA = camera
                        try { rawCharsA = cameraManager.getCameraCharacteristics(cameraId) } catch (_: Throwable) {}
                    } else {
                        cameraDeviceB = camera
                    }
                    fun attemptSession(useRaw: Boolean, useJpeg: Boolean, useHsRange: Range<Int>?) {
                        createStandardSession(
                            camera = camera,
                            surface = targetSurface,
                            fps = fps,
                            isPrimary = isPrimary,
                            attachRawReader = useRaw,
                            attachJpegReader = useJpeg,
                            rawDesc = rawDesc,
                            highSpeedRange = useHsRange,
                            onConfigured = onReady,
                            onFailed = {
                                when {
                                    useHsRange != null -> {
                                        // High-Speed session rejected by HAL -> fall back to regular session with native JPEG/RAW if enabled
                                        val regSize = chooseOptimalStreamSize(cameraId, qualityPreset, isConcurrent = false)
                                        compositor.updateStreamBufferSizes(regSize.width, regSize.height, regSize.width, regSize.height)
                                        val fallbackRaw = manualSettings.rawDngEnabled && rawDesc?.supportsRaw == true
                                        val fallbackJpeg = rawDesc != null && rawDesc.maxJpegWidth > 0 && rawDesc.maxJpegHeight > 0
                                        attemptSession(useRaw = fallbackRaw, useJpeg = fallbackJpeg, useHsRange = null)
                                    }
                                    useRaw -> {
                                        // Retry cleanly without RAW_SENSOR output if HAL rejected RAW+Preview
                                        try { rawImageReader?.close() } catch (_: Throwable) {}
                                        rawImageReader = null
                                        attemptSession(useRaw = false, useJpeg = useJpeg, useHsRange = null)
                                    }
                                    useJpeg -> {
                                        // Retry cleanly without native JPEG output on LIMITED/LEGACY HALs
                                        try { jpegImageReader?.close() } catch (_: Throwable) {}
                                        jpegImageReader = null
                                        attemptSession(useRaw = false, useJpeg = false, useHsRange = null)
                                    }
                                    else -> {
                                        onStatusMessage("Error al configurar sesión de cámara $cameraId")
                                    }
                                }
                            }
                        )
                    }
                    attemptSession(attachRawReader, attachJpegReader, highSpeedRange)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (isPrimary && cameraDeviceA === camera) {
                        cameraDeviceA = null
                        sessionA = null
                        if (sessionMode == CameraSessionMode.DUAL_BACK_FRONT) {
                            if (!fallbackTried720p && (hardwareProfile?.hasCertifiedBackFrontConcurrent != false)) {
                                fallbackTried720p = true
                                configureSession(sessionMode, VideoQualityPreset.HD_720P_30, force720pFallback = true)
                            } else {
                                fallbackToSingleRearBecauseUnsupported("El HAL cerró la cámara trasera al abrir la frontal — modo Pro Única activo")
                            }
                        }
                    }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (isPrimary && cameraDeviceA === camera) {
                        cameraDeviceA = null
                        sessionA = null
                    }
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
        attachRawReader: Boolean,
        attachJpegReader: Boolean,
        rawDesc: CameraLensDescriptor?,
        highSpeedRange: Range<Int>?,
        onConfigured: () -> Unit,
        onFailed: () -> Unit
    ) {
        try {
            val desc = if (isPrimary) descriptorA else descriptorB
            val isHs = isPrimary && highSpeedRange != null && !compositor.dualActive
            val outputs = mutableListOf<OutputConfiguration>()
            val previewOut = OutputConfiguration(surface)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                isPrimary &&
                !isHs &&
                !compositor.dualActive &&
                manualSettings.hdrHlg10Enabled &&
                desc?.supportsHlg10 == true
            ) {
                try {
                    previewOut.dynamicRangeProfile = DynamicRangeProfiles.HLG10
                } catch (_: Throwable) {
                }
            }
            outputs.add(previewOut)

            if (isPrimary && !isHs && attachJpegReader && desc != null && desc.maxJpegWidth > 0 && desc.maxJpegHeight > 0) {
                try {
                    jpegImageReader?.close()
                    val jReader = ImageReader.newInstance(
                        desc.maxJpegWidth,
                        desc.maxJpegHeight,
                        ImageFormat.JPEG,
                        2
                    )
                    jReader.setOnImageAvailableListener({ r ->
                        val img = try { r.acquireLatestImage() } catch (_: Throwable) { null } ?: return@setOnImageAvailableListener
                        val bytes = try {
                            val buf = img.planes[0].buffer
                            ByteArray(buf.remaining()).also { buf.get(it) }
                        } catch (_: Throwable) {
                            null
                        } finally {
                            try { img.close() } catch (_: Throwable) {}
                        }
                        val cbPair = synchronized(jpegCaptureLock) {
                            jpegTimeoutRunnable?.let { camHandler?.removeCallbacks(it) }
                            jpegTimeoutRunnable = null
                            val c = pendingJpegCallback
                            val f = pendingJpegFallback
                            pendingJpegCallback = null
                            pendingJpegFallback = null
                            c to f
                        }
                        if (bytes != null && bytes.isNotEmpty() && cbPair.first != null) {
                            cbPair.first?.invoke(bytes)
                        } else {
                            cbPair.second?.invoke()
                        }
                    }, camHandler)
                    jpegImageReader = jReader
                    outputs.add(OutputConfiguration(jReader.surface))
                } catch (_: Throwable) {
                    jpegImageReader = null
                }
            }

            if (isPrimary && !isHs && attachRawReader && rawDesc != null && rawDesc.supportsRaw && rawDesc.maxRawWidth > 0 && rawDesc.maxRawHeight > 0) {
                try {
                    rawImageReader?.close()
                    val reader = ImageReader.newInstance(
                        rawDesc.maxRawWidth,
                        rawDesc.maxRawHeight,
                        ImageFormat.RAW_SENSOR,
                        2
                    )
                    reader.setOnImageAvailableListener({ r ->
                        val img = try { r.acquireLatestImage() } catch (_: Throwable) { null } ?: return@setOnImageAvailableListener
                        synchronized(rawCaptureLock) {
                            if (pendingRawCallback == null) {
                                img.close()
                            } else {
                                try { pendingRawImage?.close() } catch (_: Throwable) {}
                                pendingRawImage = img
                                tryDispatchRawPairLocked()
                            }
                        }
                    }, camHandler)
                    rawImageReader = reader
                    outputs.add(OutputConfiguration(reader.surface))
                } catch (_: Throwable) {
                    rawImageReader = null
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && camExecutor != null) {
                val sessionType = if (isHs) {
                    SessionConfiguration.SESSION_HIGH_SPEED
                } else {
                    SessionConfiguration.SESSION_REGULAR
                }
                val sessionCfg = SessionConfiguration(
                    sessionType,
                    outputs,
                    camExecutor!!,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            onSessionReady(camera, session, surface, fps, isPrimary, highSpeedRange)
                            onConfigured()
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            onFailed()
                        }
                    }
                )
                camera.createCaptureSession(sessionCfg)
            } else {
                val surfaces = mutableListOf(surface)
                jpegImageReader?.surface?.let { surfaces.add(it) }
                rawImageReader?.surface?.let { surfaces.add(it) }
                @Suppress("DEPRECATION")
                camera.createCaptureSession(
                    surfaces,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            onSessionReady(camera, session, surface, fps, isPrimary, null)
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
        isPrimary: Boolean,
        highSpeedRange: Range<Int>?
    ) {
        val isHs = session is CameraConstrainedHighSpeedCaptureSession && highSpeedRange != null
        val template = camera.createCaptureRequest(
            if (isHs) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
        )
        template.addTarget(surface)
        val bestRange = if (isHs && highSpeedRange != null) highSpeedRange else chooseBestFpsRange(camera.id, fps)
        template.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, bestRange)
        if (isPrimary) {
            activeIsHighSpeed = isHs
            activeAchievedFps = bestRange.upper
            sessionA = session
            builderA = template
            applyRepeatingParametersA()
        } else {
            sessionB = session
            builderB = template
            applyRepeatingParametersB()
        }
    }

    private fun submitRepeatingA(session: CameraCaptureSession, builder: CaptureRequest.Builder) {
        if (session is CameraConstrainedHighSpeedCaptureSession) {
            val burst = session.createHighSpeedRequestList(builder.build())
            session.setRepeatingBurst(burst, captureCallbackA, camHandler)
        } else {
            session.setRepeatingRequest(builder.build(), captureCallbackA, camHandler)
        }
    }

    private fun applyRepeatingParametersA() {
        val b = builderA ?: return
        val s = sessionA ?: return
        val desc = descriptorA
        try {
            applyCommonParameters(b, desc, zoomRatioA, isPrimary = true)
            submitRepeatingA(s, b)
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
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_DISABLED)

        if (desc != null) {
            val z = zoomRatio.coerceIn(desc.minZoom, desc.maxZoom)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, z)
            } else if (desc.activeArrayWidth > 0 && desc.activeArrayHeight > 0) {
                // Android 10 (API 29) universal zoom fallback via SCALER_CROP_REGION
                val crop = Xiaomi15TProOptics.computeScalerCropRegion(
                    desc.activeArrayWidth,
                    desc.activeArrayHeight,
                    z.coerceAtLeast(1.0f)
                )
                builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(crop[0], crop[1], crop[2], crop[3]))
            }
        }

        // Resolve the real active physical sub-lens (e.g. ID 3 15mm UW at 0.6x has OIS=No!)
        val activeSub = if (isPrimary) resolveActivePhysicalSubLens(desc, zoomRatio) else null
        val effectiveOisCap = if (zoomRatio < 0.95f) {
            activeSub?.supportsOis ?: false
        } else {
            activeSub?.supportsOis ?: (desc?.supportsOis == true)
        }
        val effectiveAfDesc = activeSub ?: desc

        // Enable optical lens distortion correction & crisp edge sharpness (crucial for 0.6x 15mm Ultra-Wide!)
        if (isPrimary && desc != null) {
            try {
                val chars = rawCharsA ?: cameraManager.getCameraCharacteristics(desc.cameraId)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val distModes = chars.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES) ?: IntArray(0)
                    when {
                        distModes.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY) ->
                            builder.set(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY)
                        distModes.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_FAST) ->
                            builder.set(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraMetadata.DISTORTION_CORRECTION_MODE_FAST)
                    }
                }
                val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)
                if (edgeModes.contains(CameraMetadata.EDGE_MODE_FAST)) {
                    builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_FAST)
                }
                val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)
                if (nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_FAST)) {
                    builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_FAST)
                }
            } catch (_: Throwable) {
            }
        }

        // AOSP-compliant Stabilization respecting active physical sub-lens (OIS=OFF on 0.6x UW ID 3!)
        when (stabilizationMode) {
            StabilizationMode.PURE_OPTICAL_OIS -> {
                if (desc?.supportsOis == true) {
                    builder.set(
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        if (effectiveOisCap) {
                            CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                        } else {
                            CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
                        }
                    )
                }
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                )
            }

            StabilizationMode.ULTRA_STEADY_OIS_EIS -> {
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
                } else if (effectiveOisCap) {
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
            builder.set(CaptureRequest.CONTROL_AF_MODE, pickBestContinuousAfMode(desc))
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            return
        }

        builder.set(CaptureRequest.CONTROL_AWB_MODE, manualSettings.wbPreset.awbMode)

        if (desc?.lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (manualSettings.torchEnabled) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF
            )
        }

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

        // Focus: clear stale manual focus diopters when in Auto AF; always keep continuous PDAF active across 0.6x/1x/5x transitions
        val subMinFocus = effectiveAfDesc?.minFocusDistance ?: 0f
        if (manualSettings.isManualFocus && subMinFocus > 0f) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            val diopters = manualSettings.focusDiopters.coerceIn(0f, subMinFocus)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, diopters)
        } else if (!manualSettings.aeAfLocked) {
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, null)
            val subAf = pickBestContinuousAfMode(effectiveAfDesc)
            val bestAf = if (subAf != CameraMetadata.CONTROL_AF_MODE_OFF) subAf else pickBestContinuousAfMode(desc)
            builder.set(CaptureRequest.CONTROL_AF_MODE, bestAf)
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
            val available = mutableListOf<Size>()
            map?.getOutputSizes(SurfaceTexture::class.java)?.let { available.addAll(it) }
            if (!isConcurrent && preset == VideoQualityPreset.UHD_8K_30) {
                try {
                    map?.getHighResolutionOutputSizes(ImageFormat.PRIVATE)?.let { available.addAll(it) }
                } catch (_: Throwable) {
                }
            }
            if (available.isEmpty()) return Size(1920, 1080)

            val desiredW = maxOf(preset.width, preset.height).let { if (isConcurrent) it.coerceAtMost(1920) else it }
            val desiredH = minOf(preset.width, preset.height).let { if (isConcurrent) it.coerceAtMost(1080) else it }

            val sixteenNine = available.filter { s ->
                val ratio = s.width.toFloat() / s.height.coerceAtLeast(1).toFloat()
                abs(ratio - (16f / 9f)) < 0.09f && s.width <= desiredW + 128
            }
            val pool = if (sixteenNine.isNotEmpty()) sixteenNine else available.filter { it.width <= desiredW + 256 }
            pool.minByOrNull { abs(it.width - desiredW) + abs(it.height - desiredH) }
                ?: Size(1920, 1080)
        } catch (_: Throwable) {
            Size(1920, 1080)
        }
    }

    private fun hasRegularFpsRange(cameraId: String, targetFps: Int): Boolean {
        return try {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
            ranges.any { it.upper >= targetFps }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Negotiates a CameraConstrainedHighSpeedCaptureSession (Size, Range<Int>) pair for >=120fps
     * on Snapdragon / Exynos / Tensor / non-Xiaomi HALs that forbid >=120fps in SESSION_REGULAR.
     */
    private fun chooseHighSpeedConfig(cameraId: String, preset: VideoQualityPreset): Pair<Size, Range<Int>>? {
        return try {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
            val hsSizes = map.highSpeedVideoSizes.orEmpty()
            if (hsSizes.isEmpty()) return null

            val desiredW = maxOf(preset.width, preset.height)
            val candidates = mutableListOf<Pair<Size, Range<Int>>>()
            for (sz in hsSizes) {
                val ranges = try { map.getHighSpeedVideoFpsRangesFor(sz).orEmpty() } catch (_: Throwable) { emptyArray() }
                val matchingRange = ranges
                    .filter { it.upper >= preset.fps }
                    .sortedWith(compareByDescending<Range<Int>> { it.lower }.thenBy { it.upper })
                    .firstOrNull()
                if (matchingRange != null && sz.width <= desiredW + 64) {
                    candidates.add(sz to matchingRange)
                }
            }
            candidates.maxByOrNull { it.first.width.toLong() * it.first.height.toLong() }
        } catch (_: Throwable) {
            null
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
