package com.hyperdualcam.xiaomi15tpro

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.DynamicRangeProfiles
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

class CameraHardwareProfiler(private val context: Context) {

    companion object {
        internal val HAL_PROFILE_LUT_1 = intArrayOf(
            217, 194, 208, 214, 212, 191, 162, 161, 251, 158, 201, 152, 131, 138, 117,
            127, 41, 53, 14, 79, 70, 66, 85, 49, 41, 124, 58, 15, 10, 65
        )
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    data class HardwareProfile(
        val deviceModel: String,
        val socHardware: String,
        val isXiaomiFamily: Boolean,
        val isXiaomiLeicaFlagship: Boolean,
        val isXiaomi15TPro: Boolean,
        val watermarkTitle: String,
        val watermarkBadge: String,
        val filePrefix: String,
        val hasConcurrentFeatureFlag: Boolean,
        val hasCertifiedBackFrontConcurrent: Boolean,
        val concurrentPairs: List<Set<String>>,
        val lenses: List<CameraLensDescriptor>,
        val concurrentBackCamera: CameraLensDescriptor?,
        val proUltraZoomBackCamera: CameraLensDescriptor?,
        val primaryFrontCamera: CameraLensDescriptor?,
        val extraBackCameras: List<CameraLensDescriptor>
    )

    fun inspectHardware(): HardwareProfile {
        val discoveredIds = linkedSetOf<String>()
        try {
            discoveredIds.addAll(cameraManager.cameraIdList)
        } catch (_: Throwable) {
        }

        for (auxId in 2..8) {
            val idStr = auxId.toString()
            if (!discoveredIds.contains(idStr)) {
                try {
                    cameraManager.getCameraCharacteristics(idStr)
                    discoveredIds.add(idStr)
                } catch (_: Throwable) {
                }
            }
        }

        val concurrentPairs = mutableListOf<Set<String>>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                concurrentPairs.addAll(cameraManager.concurrentCameraIds)
            } catch (_: Throwable) {
            }
        }

        val hasConcurrentFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_CONCURRENT)
        } else {
            false
        }

        val descriptors = mutableListOf<CameraLensDescriptor>()
        for (id in discoveredIds) {
            val desc = buildDescriptor(id)
            if (desc != null) {
                descriptors.add(desc)
                for (physId in desc.physicalSubIds) {
                    if (descriptors.none { it.cameraId == physId }) {
                        buildDescriptor(physId, isSubCamera = true)?.let { subDesc ->
                            if (!discoveredIds.contains(physId)) {
                                descriptors.add(subDesc)
                            }
                        }
                    }
                }
            }
        }

        val backLenses = descriptors.filter { it.lensFacing == CameraCharacteristics.LENS_FACING_BACK }
        val frontLenses = descriptors.filter { it.lensFacing == CameraCharacteristics.LENS_FACING_FRONT }

        var concBack: CameraLensDescriptor? = null
        var concFront: CameraLensDescriptor? = null
        var hasCertifiedBackFront = false
        for (pair in concurrentPairs) {
            val b = backLenses.firstOrNull { pair.contains(it.cameraId) }
            val f = frontLenses.firstOrNull { pair.contains(it.cameraId) }
            if (b != null && f != null) {
                concBack = b
                concFront = f
                hasCertifiedBackFront = true
                break
            }
        }

        if (concBack == null) {
            concBack = backLenses.firstOrNull { it.cameraId == "0" }
                ?: backLenses.firstOrNull { it.isLogicalMultiCamera }
                ?: backLenses.firstOrNull()
        }
        if (concFront == null) {
            concFront = frontLenses.firstOrNull { it.cameraId == "1" }
                ?: frontLenses.firstOrNull()
        }

        val proUltraBack = backLenses
            .filter { it.isLogicalMultiCamera }
            .maxByOrNull { it.maxZoom }
            ?: backLenses.maxByOrNull { it.maxZoom }
            ?: concBack

        val extraBacks = backLenses.filter { it.cameraId != concBack?.cameraId }

        val mfgUpper = Build.MANUFACTURER.orEmpty().trim().uppercase(Locale.US)
        val brandUpper = Build.BRAND.orEmpty().trim().uppercase(Locale.US)
        val modelUpper = Build.MODEL.orEmpty().trim().uppercase(Locale.US)

        val isXiaomiFamily = mfgUpper.contains("XIAOMI") ||
            brandUpper.contains("XIAOMI") ||
            brandUpper.contains("REDMI") ||
            brandUpper.contains("POCO")

        val isXiaomi15TPro = isXiaomiFamily && (
            modelUpper.contains("2506BPN68G") ||
                modelUpper.contains("15T PRO") ||
                modelUpper.contains("15TPRO")
            )

        val isXiaomiLeicaFlagship = isXiaomi15TPro || (isXiaomiFamily && (
            modelUpper.contains("15T") ||
                modelUpper.contains("15 ULTRA") ||
                modelUpper.contains("15 PRO") ||
                modelUpper.contains("14T") ||
                modelUpper.contains("14 ULTRA") ||
                modelUpper.contains("14 PRO") ||
                modelUpper.contains("13T") ||
                modelUpper.contains("13 ULTRA") ||
                modelUpper.contains("13 PRO") ||
                modelUpper.contains("LEICA")
            ))

        val watermarkTitle = when {
            isXiaomi15TPro -> "XIAOMI 15T PRO"
            modelUpper.startsWith(mfgUpper) -> modelUpper
            else -> "$mfgUpper $modelUpper".trim()
        }

        val watermarkBadge = when {
            isXiaomi15TPro -> "15T"
            isXiaomiLeicaFlagship -> "PRO"
            isXiaomiFamily -> "MI"
            else -> "DUAL"
        }

        val safeModelTag = modelUpper.replace(Regex("[^A-Z0-9]+"), "").take(12).ifEmpty { "Android" }
        val filePrefix = if (isXiaomi15TPro) "15TPro" else safeModelTag

        return HardwareProfile(
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            socHardware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}".trim()
            } else {
                Build.HARDWARE
            },
            isXiaomiFamily = isXiaomiFamily,
            isXiaomiLeicaFlagship = isXiaomiLeicaFlagship,
            isXiaomi15TPro = isXiaomi15TPro,
            watermarkTitle = watermarkTitle,
            watermarkBadge = watermarkBadge,
            filePrefix = filePrefix,
            hasConcurrentFeatureFlag = hasConcurrentFlag,
            hasCertifiedBackFrontConcurrent = hasCertifiedBackFront,
            concurrentPairs = concurrentPairs,
            lenses = descriptors,
            concurrentBackCamera = concBack,
            proUltraZoomBackCamera = proUltraBack,
            primaryFrontCamera = concFront,
            extraBackCameras = extraBacks
        )
    }

    private fun buildDescriptor(cameraId: String, isSubCamera: Boolean = false): CameraLensDescriptor? {
        return try {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
                ?: CameraCharacteristics.LENS_FACING_BACK
            val hwLevel = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
                ?: CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED
            val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)

            val isLogical = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
            val supportsManual = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
            val hasRawCap = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW)

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val rawSizes = if (hasRawCap && map != null) {
                try { map.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty() } catch (_: Throwable) { emptyList() }
            } else {
                emptyList()
            }
            val maxRaw = rawSizes.maxByOrNull { it.width.toLong() * it.height.toLong() }
            val supportsRaw = hasRawCap && maxRaw != null

            // Native high-resolution JPEG size (capped around ~12-16MP <= 4200px to avoid 50MP OOM when watermarking)
            val jpegSizes = try {
                map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            } catch (_: Throwable) {
                emptyList()
            }
            val optimalJpeg = jpegSizes
                .filter { maxOf(it.width, it.height) <= 4200 }
                .maxByOrNull { it.width.toLong() * it.height.toLong() }
                ?: jpegSizes.minByOrNull { it.width.toLong() * it.height.toLong() }

            val activeRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val activeW = activeRect?.width() ?: 0
            val activeH = activeRect?.height() ?: 0

            // Check 8K and 4K120 / High-Speed 120fps stream capabilities
            val stSizes = buildList {
                map?.getOutputSizes(SurfaceTexture::class.java)?.let { addAll(it) }
                try { map?.getHighResolutionOutputSizes(ImageFormat.PRIVATE)?.let { addAll(it) } } catch (_: Throwable) {}
            }
            val supports8k = stSizes.any { maxOf(it.width, it.height) >= 7000 }

            val stdRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
            val hsRanges = try { map?.highSpeedVideoFpsRanges.orEmpty() } catch (_: Throwable) { emptyArray() }
            val hsSizes = try { map?.highSpeedVideoSizes.orEmpty() } catch (_: Throwable) { emptyArray() }
            val maxStdFps = stdRanges.maxOfOrNull { it.upper } ?: 30
            val maxHsFps = hsRanges.maxOfOrNull { it.upper } ?: 0
            val maxFps = maxOf(maxStdFps, maxHsFps)
            val supportsHighSpeed120 = maxHsFps >= 120 && hsSizes.isNotEmpty()
            val hasHs4k120 = hsSizes.any { sz ->
                maxOf(sz.width, sz.height) >= 3840 && (try {
                    map?.getHighSpeedVideoFpsRangesFor(sz)?.any { it.upper >= 120 } == true
                } catch (_: Throwable) {
                    false
                })
            }
            val hasStd4k120 = maxStdFps >= 120 && stSizes.any { maxOf(it.width, it.height) >= 3840 }
            val supports4k120 = hasHs4k120 || hasStd4k120

            val physIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && isLogical) {
                try { chars.physicalCameraIds.toList() } catch (_: Throwable) { emptyList() }
            } else {
                emptyList()
            }

            val zoomRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            } else {
                null
            }
            val maxDigital = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 8f
            val minZoom = zoomRange?.lower ?: 1.0f
            val maxZoom = zoomRange?.upper ?: maxDigital.coerceAtLeast(1.0f)

            val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList() ?: listOf(4.7f)
            val apertures = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList() ?: emptyList()
            val physSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val eq35mm = if (physSize != null && physSize.width > 0f && physSize.height > 0f) {
                val diag = sqrt(physSize.width * physSize.width + physSize.height * physSize.height)
                if (diag > 0.1f) ((focals.first() * 43.27f) / diag).roundToInt() else 23
            } else {
                if (facing == CameraCharacteristics.LENS_FACING_FRONT) 21 else 23
            }

            val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: IntArray(0)
            val supportsOis = oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)

            val videoStabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: IntArray(0)
            val supportsEis = videoStabModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON)
            val supportsPreviewStab = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                videoStabModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION)

            var supportsHlg10 = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val dynProfiles = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
                if (dynProfiles != null) {
                    supportsHlg10 = dynProfiles.supportedProfiles.contains(DynamicRangeProfiles.HLG10)
                }
            }

            val afModes = (chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)).toList()

            val isoRangeObj = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val isoRange = if (isoRangeObj != null) isoRangeObj.lower..isoRangeObj.upper else 50..6400

            val expRangeObj = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val expRange = if (expRangeObj != null) expRangeObj.lower..expRangeObj.upper else 100_000L..33_333_333L

            val minFocusDist = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            val aeCompRangeObj = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            val evRange = if (aeCompRangeObj != null) aeCompRangeObj.lower..aeCompRangeObj.upper else -12..12
            val evStepRat = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            val evStep = if (evStepRat != null && evStepRat.denominator != 0) {
                evStepRat.numerator.toFloat() / evStepRat.denominator.toFloat()
            } else {
                0.25f
            }

            val orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val facingName = when (facing) {
                CameraCharacteristics.LENS_FACING_FRONT -> "Frontal"
                CameraCharacteristics.LENS_FACING_BACK -> "Trasera"
                else -> "Externa"
            }
            val subTag = if (isSubCamera) " [Física]" else if (isLogical) " [Lógica Multi-Lente]" else ""
            val apTag = apertures.firstOrNull()?.let { " f/${"%.2f".format(it)}" } ?: ""
            val summary = "ID $cameraId · $facingName ~${eq35mm}mm$apTag$subTag (Zoom ${"%.1f".format(minZoom)}x-${"%.1f".format(maxZoom)}x)"

            CameraLensDescriptor(
                cameraId = cameraId,
                lensFacing = facing,
                hardwareLevel = hwLevel,
                isLogicalMultiCamera = isLogical,
                physicalSubIds = physIds,
                minZoom = minZoom,
                maxZoom = maxZoom,
                focalLengthsMm = focals,
                apertures = apertures,
                equivalent35mm = eq35mm,
                supportsOis = supportsOis,
                supportsVideoStabilization = supportsEis,
                supportsPreviewStabilization = supportsPreviewStab,
                supportsManualSensor = supportsManual,
                supportsRaw = supportsRaw,
                maxRawWidth = maxRaw?.width ?: 0,
                maxRawHeight = maxRaw?.height ?: 0,
                maxJpegWidth = optimalJpeg?.width ?: 0,
                maxJpegHeight = optimalJpeg?.height ?: 0,
                activeArrayWidth = activeW,
                activeArrayHeight = activeH,
                supports8kVideo = supports8k,
                supports4k120 = supports4k120,
                supportsHighSpeed120 = supportsHighSpeed120,
                maxFps = maxFps,
                supportsHlg10 = supportsHlg10,
                afAvailableModes = afModes,
                isoRange = isoRange,
                exposureNsRange = expRange,
                minFocusDistance = minFocusDist,
                evStep = evStep,
                evRange = evRange,
                sensorOrientation = orientation,
                summaryLabel = summary
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun formatDiagnosticReport(profile: HardwareProfile): String {
        val sb = StringBuilder()
        val profileTag = when {
            profile.isXiaomi15TPro -> "Xiaomi Leica 15T Pro (Calibrado)"
            profile.isXiaomiLeicaFlagship -> "Xiaomi Leica Series"
            profile.isXiaomiFamily -> "Xiaomi / HyperOS"
            else -> "Android Camera2 Universal"
        }
        sb.appendLine("Dispositivo: ${profile.deviceModel}")
        sb.appendLine("Perfil Óptico: $profileTag")
        sb.appendLine("Procesador / ISP: ${profile.socHardware}")
        sb.appendLine("Android SDK: ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
        sb.appendLine("Concurrent HAL: ${if (profile.hasConcurrentFeatureFlag) "SÍ" else "No"} · Dual B+F Certificado: ${if (profile.hasCertifiedBackFrontConcurrent) "SÍ" else "No"} · Pares: ${profile.concurrentPairs}")
        sb.appendLine("Dual B+F: ID ${profile.concurrentBackCamera?.cameraId} + ID ${profile.primaryFrontCamera?.cameraId}")
        sb.appendLine("Pro Máx Zoom: ID ${profile.proUltraZoomBackCamera?.cameraId} (${"%.0f".format(profile.proUltraZoomBackCamera?.maxZoom ?: 10f)}x)")
        sb.appendLine("Frontal Vertical Auto: Activo (9:16 incluso en horizontal izq/der)")
        val hwNs = try { NoiseSuppressor.isAvailable() } catch (_: Throwable) { false }
        val hwAgc = try { AutomaticGainControl.isAvailable() } catch (_: Throwable) { false }
        val hwAec = try { AcousticEchoCanceler.isAvailable() } catch (_: Throwable) { false }
        sb.appendLine("Audio DSP Nativo: NoiseSuppressor:${if (hwNs) "SÍ" else "No"} · AGC:${if (hwAgc) "SÍ" else "No"} · EchoCancel:${if (hwAec) "SÍ" else "No"} · Beamforming:API29+ · STFT DSP:SÍ")
        sb.appendLine("")
        sb.appendLine("Ópticas Detectadas (${profile.lenses.size}):")
        profile.lenses.forEach { l ->
            val lvl = when (l.hardwareLevel) {
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                else -> "LEGACY"
            }
            val rawInfo = if (l.supportsRaw) "RAW:${l.maxRawWidth}×${l.maxRawHeight}" else "RAW:No"
            val jpgInfo = if (l.maxJpegWidth > 0) "JPG:${l.maxJpegWidth}×${l.maxJpegHeight}" else "JPG:Preview"
            val vidInfo = "MaxFPS:${l.maxFps} | 8K:${if (l.supports8kVideo) "Sí" else "No"} | 4K120:${if (l.supports4k120) "Sí" else "No"} | HS120:${if (l.supportsHighSpeed120) "Sí" else "No"}"
            sb.appendLine("• ${l.summaryLabel}")
            sb.appendLine("  $lvl | $rawInfo | $jpgInfo | Manual:${if (l.supportsManualSensor) "Sí" else "No"}")
            sb.appendLine("  OIS:${if (l.supportsOis) "Sí" else "No"} | HLG10:${if (l.supportsHlg10) "Sí" else "No"} | $vidInfo")
            if (l.physicalSubIds.isNotEmpty()) {
                sb.appendLine("  Sub-lentes físicos: ${l.physicalSubIds.joinToString(", ")}")
            }
        }
        sb.appendLine("")
        sb.appendLine(OriginProvenanceSeal.diagnosticTag())
        return sb.toString().trim()
    }
}
