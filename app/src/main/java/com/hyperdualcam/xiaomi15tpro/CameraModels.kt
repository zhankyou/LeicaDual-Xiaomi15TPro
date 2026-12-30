package com.hyperdualcam.xiaomi15tpro

import android.hardware.camera2.CameraMetadata
import kotlin.math.roundToInt

enum class CameraSessionMode(val label: String, val shortLabel: String, val subtitle: String) {
    DUAL_BACK_FRONT("Dual: Trasera + Selfie", "B+F", "Trasera + Frontal simultáneas (Par HAL concurrente)"),
    DUAL_REAR_LENSES("Dual: 2 Lentes Traseros", "2×R", "Doble óptica trasera simultánea (si el HAL expone sub-lentes)"),
    SINGLE_PRO_BACK("Pro Única: Trasera Máx", "PRO", "Cámara lógica principal de máximo zoom · 4K60 HLG10"),
    SINGLE_PRO_FRONT("Pro Única: Frontal", "SELF", "Sensor frontal en máxima resolución · 4K HDR")
}

enum class DualLayoutMode(val label: String, val shortLabel: String, val code: Int) {
    PIP("PiP Flotante", "PiP", 0),
    SPLIT_VERTICAL("Split 50/50 Vertical", "50/50 ↕", 1),
    SPLIT_HORIZONTAL("Split 50/50 Lado", "50/50 ↔", 2),
    FULL_PRIMARY("Solo Principal", "1×", 3)
}

enum class PipShape(val label: String, val code: Int) {
    ROUNDED_RECT("Curvo", 0),
    CIRCLE("Círculo", 1),
    LEICA_FRAME("Marco", 2)
}

enum class RecordSaveMode(val label: String, val shortLabel: String, val detail: String) {
    ALL_THREE_MP4("3 MP4: Todo Junto", "3 MP4", "Guarda Combinado + Cám A + Cám B"),
    COMBINED_SINGLE_MP4("1 MP4: Combinado", "1 MP4", "Solo el video compuesto PiP / Split"),
    SEPARATE_DUAL_MP4("2 MP4: Individuales", "2 MP4", "Solo Cám A y Cám B por separado")
}

enum class LeicaColorProfile(
    val label: String,
    val shortBadge: String,
    val shaderCode: Int,
    val subtitle: String,
    val dotColor: Int
) {
    LEICA_VIBRANT("Leica Vibrant", "VIV", 1, "Microcontraste vivo y colores intensos", 0xFFE2001A.toInt()),
    LEICA_AUTHENTIC("Leica Authentic", "AUT", 2, "Tonos clásicos, viñeteo óptico y luces orgánicas", 0xFFF5C451.toInt()),
    LEICA_MONOCHROME("Leica Monochrome", "B&W", 3, "Blanco y negro alto contraste haluro de plata", 0xFFE2E8F0.toInt()),
    CINEMA_LOG("Cinema Flat Log", "LOG", 4, "Curva plana amplia para etalonaje", 0xFF94A3B8.toInt()),
    NATURAL("Estándar Neutro", "STD", 0, "Respuesta limpia nativa del sensor", 0xFF64748B.toInt())
}

enum class StabilizationMode(val label: String, val shortBadge: String) {
    PURE_OPTICAL_OIS("Óptico Puro (OIS)", "OIS"),
    ULTRA_STEADY_OIS_EIS("UltraSteady (EIS+OIS)", "EIS"),
    OFF("Desactivada (Trípode)", "OFF")
}

enum class VideoQualityPreset(
    val label: String,
    val shortBadge: String,
    val width: Int,
    val height: Int,
    val fps: Int
) {
    HD_720P_30("720p · 30fps (Máx. Fluidez Dual)", "720p", 720, 1280, 30),
    FHD_1080P_30("1080p · 30fps (Óptimo Dual)", "1080p", 1080, 1920, 30),
    QHD_1440P_30("1440p · 30fps (2.5K)", "1440p", 1440, 2560, 30),
    UHD_4K_30("4K · 30fps (Cine)", "4K30", 2160, 3840, 30),
    UHD_4K_60("4K · 60fps (Pro Única)", "4K60", 2160, 3840, 60)
}

enum class VideoCodecChoice(val label: String, val mimeType: String, val shortBadge: String) {
    HEVC_H265("HEVC H.265", "video/hevc", "H.265"),
    AVC_H264("AVC H.264", "video/avc", "H.264")
}

data class FocalPreset(
    val zoomRatio: Float,
    val displayZoom: String,
    val focalMm: String,
    val lensTitle: String,
    val isMasterLens: Boolean = false
)

object Xiaomi15TProOptics {
    val STANDARD_PRESETS = listOf(
        FocalPreset(0.6f, "0.6x", "15mm", "Leica Ultra-Wide f/2.2"),
        FocalPreset(1.0f, "1x", "23mm", "Summilux Main 50MP f/1.62"),
        FocalPreset(2.0f, "2x", "46mm", "Lossless Crop 50MP"),
        FocalPreset(5.0f, "5x", "115mm", "Leica Pro Telephoto 50MP f/3.0")
    )

    val MASTER_LENS_PRESETS = listOf(
        FocalPreset(1.52f, "35", "35mm", "Master Documentary", isMasterLens = true),
        FocalPreset(2.17f, "50", "50mm", "Master Standard", isMasterLens = true),
        FocalPreset(3.91f, "90", "90mm", "Master Portrait", isMasterLens = true),
        FocalPreset(5.0f, "115", "115mm", "Master Periscope", isMasterLens = true)
    )

    fun buildAdaptiveStandardPresets(
        minZoom: Float,
        maxZoom: Float,
        baseEq35mm: Int = 23,
        isXiaomiLeica: Boolean = true
    ): List<FocalPreset> {
        if (isXiaomiLeica && minZoom <= 0.68f && maxZoom >= 4.8f) {
            return STANDARD_PRESETS
        }
        val baseMm = baseEq35mm.coerceIn(18, 30)
        val hasUw = minZoom <= 0.72f
        val stops: List<Float> = when {
            hasUw && maxZoom >= 4.8f -> listOf(minZoom.coerceAtLeast(0.5f), 1.0f, 2.0f, 5.0f)
            hasUw && maxZoom >= 2.8f -> listOf(minZoom.coerceAtLeast(0.5f), 1.0f, 2.0f, 3.0f)
            hasUw -> listOf(minZoom.coerceAtLeast(0.5f), 1.0f, 1.5f, maxZoom.coerceAtMost(2.5f))
            maxZoom >= 4.8f -> listOf(1.0f, 2.0f, 3.0f, 5.0f)
            maxZoom >= 2.8f -> listOf(1.0f, 1.5f, 2.0f, maxZoom.coerceAtMost(4.0f))
            else -> listOf(1.0f, 1.2f, 1.5f, maxZoom.coerceAtLeast(1.8f))
        }
        return stops.map { z ->
            val clamped = z.coerceIn(minZoom, maxZoom)
            val label = if (clamped < 1f || (clamped < 10f && kotlin.math.abs(clamped - clamped.roundToInt()) > 0.08f)) {
                "%.1fx".format(clamped)
            } else {
                "${clamped.roundToInt()}x"
            }
            val mm = (baseMm * clamped).roundToInt().coerceAtLeast(12)
            FocalPreset(clamped, label, "${mm}mm", "Optical ${mm}mm")
        }
    }

    fun estimateEquivalentMm(zoomRatio: Float, isFront: Boolean, baseEq35mm: Int? = null): Int {
        val base = baseEq35mm ?: if (isFront) 21 else 23
        if (isFront) return (base * zoomRatio.coerceAtLeast(1f)).toInt()
        return (base * zoomRatio).toInt().coerceAtLeast(12)
    }

    fun estimateApertureLabel(
        zoomRatio: Float,
        isFront: Boolean,
        realAperture: Float? = null,
        isXiaomi15TPro: Boolean = true
    ): String {
        if (!isXiaomi15TPro && realAperture != null && realAperture > 0.8f) {
            return if (kotlin.math.abs(realAperture * 10f - (realAperture * 10f).roundToInt()) < 0.08f) {
                "f/%.1f".format(realAperture)
            } else {
                "f/%.2f".format(realAperture)
            }
        }
        if (isFront) return "f/2.2"
        return when {
            zoomRatio < 0.85f -> "f/2.2"
            zoomRatio < 4.5f -> "f/1.62"
            else -> "f/3.0"
        }
    }
}

enum class WhiteBalancePreset(val label: String, val shortLabel: String, val awbMode: Int) {
    AUTO("Automático (AWB)", "AWB", CameraMetadata.CONTROL_AWB_MODE_AUTO),
    INCANDESCENT("3200K Tungsteno", "3200K", CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("4000K Neón", "4000K", CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT),
    DAYLIGHT("5500K Sol", "5500K", CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("6500K Nublado", "6500K", CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    SHADE("7500K Sombra", "7500K", CameraMetadata.CONTROL_AWB_MODE_SHADE)
}

data class ManualProSettings(
    val isManualExposure: Boolean = false,
    val iso: Int = 200,
    val shutterNs: Long = 16_666_666L, // 1/60s
    val evCompensationSteps: Float = 0f,
    val wbPreset: WhiteBalancePreset = WhiteBalancePreset.AUTO,
    val isManualFocus: Boolean = false,
    val focusDiopters: Float = 0f,
    val aeAfLocked: Boolean = false,
    val torchEnabled: Boolean = false,
    val hdrHlg10Enabled: Boolean = false,
    val bitrateMbps: Int = 50,
    val profileIntensity: Float = 1.0f,
    val leicaWatermarkEnabled: Boolean = true,
    val zebrasEnabled: Boolean = false,
    val focusPeakingEnabled: Boolean = false,
    // Clean uncluttered viewfinder by default — toggleable in Liquid Glass Settings sheet
    val histogramEnabled: Boolean = false,
    val gridEnabled: Boolean = false,
    val horizonLevelEnabled: Boolean = false,
    val audioMeterEnabled: Boolean = false
)

data class CameraLensDescriptor(
    val cameraId: String,
    val lensFacing: Int,
    val hardwareLevel: Int,
    val isLogicalMultiCamera: Boolean,
    val physicalSubIds: List<String>,
    val minZoom: Float,
    val maxZoom: Float,
    val focalLengthsMm: List<Float>,
    val apertures: List<Float> = emptyList(),
    val equivalent35mm: Int,
    val supportsOis: Boolean,
    val supportsVideoStabilization: Boolean,
    val supportsPreviewStabilization: Boolean,
    val supportsManualSensor: Boolean,
    val supportsHlg10: Boolean,
    val afAvailableModes: List<Int>,
    val isoRange: IntRange,
    val exposureNsRange: LongRange,
    val minFocusDistance: Float,
    val evStep: Float,
    val evRange: IntRange,
    val sensorOrientation: Int,
    val summaryLabel: String
)
