package com.hyperdualcam.xiaomi15tpro

import android.hardware.camera2.CameraMetadata
import kotlin.math.roundToInt

enum class CameraSessionMode(val label: String, val shortLabel: String, val subtitle: String) {
    DUAL_BACK_FRONT("Dual: Trasera + Selfie", "B+F", "Trasera + Frontal simultáneas (Par HAL concurrente)"),
    DUAL_REAR_LENSES("Dual: 2 Lentes Traseros", "2×R", "Doble óptica trasera simultánea (23mm + 114mm 5x)"),
    SINGLE_PRO_BACK("Pro Única: Trasera Máx", "PRO", "Multi-lente máx. zoom · 8K30 / 4K120 / RAW DNG"),
    SINGLE_PRO_FRONT("Pro Única: Frontal", "SELF", "Sensor frontal máxima resolución · 4K HDR / RAW"),
    SUPER_MOON("Súper Luna (10x–100x)", "LUNA", "Exposición lunar Looney-11 · Enfoque ∞ · OIS + 100x")
}

enum class DualLayoutMode(val label: String, val shortLabel: String, val code: Int) {
    PIP("PiP Libre", "PiP", 0),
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
    ALL_THREE_MP4("3 Archivos: Todo", "3 VID", "Guarda Combinado + Cám A + Cám B"),
    COMBINED_SINGLE_MP4("1 Archivo: Junto", "1 VID", "Solo el video compuesto PiP / Split"),
    SEPARATE_DUAL_MP4("2 Archivos: A+B", "2 VID", "Solo Cám A y Cám B por separado")
}

enum class VideoOutputFormat(
    val label: String,
    val shortBadge: String,
    val extension: String,
    val mimeType: String,
    val detail: String
) {
    MP4_STANDARD(
        "MP4 Estándar",
        "MP4",
        "mp4",
        "video/mp4",
        "Compatibilidad universal (H.265 / H.264 · AAC 160k)"
    ),
    MP4_CINEMA_MASTER(
        "MP4 Master Pro",
        "MASTER",
        "mp4",
        "video/mp4",
        "Máxima calidad: HEVC 10-bit · Intra-rich hasta 200M · AAC 320k"
    ),
    WEBM_VP9_OPUS(
        "WebM VP9 + Opus",
        "WEBM",
        "webm",
        "video/webm",
        "Contenedor libre WebM · Códec VP9 + Audio Opus 256k"
    )
}

enum class BeautyTarget(val label: String, val shortLabel: String) {
    FRONT_ONLY("Solo Frontal", "Selfie"),
    ALL_CAMERAS("Ambas Cámaras", "Todas")
}

enum class LeicaColorProfile(
    val label: String,
    val shortBadge: String,
    val shaderCode: Int,
    val subtitle: String,
    val dotColor: Int,
    val isLeicaBank: Boolean
) {
    // Leica Color Science Bank
    LEICA_VIBRANT("Leica Vibrant", "VIV", 1, "Microcontraste vivo y colores intensos", 0xFFE2001A.toInt(), true),
    LEICA_AUTHENTIC("Leica Authentic", "AUT", 2, "Tonos clásicos, sombras orgánicas y viñeteo óptico", 0xFFF5C451.toInt(), true),
    LEICA_MONOCHROME("Leica Monochrome", "B&W", 3, "Blanco y negro alto contraste haluro de plata", 0xFFE2E8F0.toInt(), true),
    LEICA_SEPIA("Leica Sepia", "SEP", 5, "Película clásica cálida tono sepia", 0xFFD99B52.toInt(), true),
    LEICA_BLUE("Leica Blue", "BLU", 6, "Sombras frías cian con carácter nocturno", 0xFF38BDF8.toInt(), true),

    // Normal & Standard Cinema Filters Bank
    NATURAL("Normal Neutro", "STD", 0, "Respuesta limpia nativa del sensor", 0xFF94A3B8.toInt(), false),
    NORMAL_VIVID("Vívido Natural", "NAT+", 7, "Color vibrante equilibrado para paisajes", 0xFF22C55E.toInt(), false),
    NORMAL_WARM_GOLD("Dorado Cálido", "GOLD", 8, "Tonos dorados de atardecer y piel cálida", 0xFFF59E0B.toInt(), false),
    NORMAL_COOL_NORDIC("Frío Cristal", "COOL", 9, "Blancos puros y azules frescos", 0xFF60A5FA.toInt(), false),
    NORMAL_TEAL_ORANGE("Cine Teal & Orange", "T&O", 10, "Estética cinematográfica sombras cian + piel cálida", 0xFFFB7185.toInt(), false),
    CINEMA_LOG("Cinema Flat Log", "LOG", 4, "Curva plana de amplio rango para etalonaje", 0xFF64748B.toInt(), false)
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
    val fps: Int,
    val singleCameraOnly: Boolean = false
) {
    HD_720P_30("720p · 30fps (Máx. Fluidez Dual)", "720p30", 720, 1280, 30),
    FHD_1080P_30("1080p · 30fps (Óptimo Dual)", "1080p30", 1080, 1920, 30),
    FHD_1080P_60("1080p · 60fps (Fluido)", "1080p60", 1080, 1920, 60),
    UHD_4K_30("4K · 30fps (Cine)", "4K30", 2160, 3840, 30),
    UHD_4K_60("4K · 60fps (Pro)", "4K60", 2160, 3840, 60, singleCameraOnly = true),
    UHD_4K_120("4K · 120fps (Acción / Slow-Mo)", "4K120", 2160, 3840, 120, singleCameraOnly = true),
    UHD_8K_30("8K · 30fps (Ultra Pro)", "8K30", 4320, 7680, 30, singleCameraOnly = true)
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

    val SUPER_MOON_PRESETS = listOf(
        FocalPreset(10.0f, "10x", "230mm", "Lunar Wide Framing"),
        FocalPreset(30.0f, "30x", "690mm", "Lunar Disc Telephoto"),
        FocalPreset(60.0f, "60x", "1380mm", "Lunar Crater Detail"),
        FocalPreset(100.0f, "100x", "2300mm", "Super Moon Ultra")
    )

    fun buildSuperMoonPresets(maxZoom: Float): List<FocalPreset> {
        if (maxZoom >= 90f) return SUPER_MOON_PRESETS
        val top = maxZoom.coerceAtLeast(5f)
        val stops = listOf(
            (top * 0.25f).coerceAtLeast(2f),
            (top * 0.50f).coerceAtLeast(3f),
            (top * 0.75f).coerceAtLeast(4f),
            top
        )
        return stops.map { z ->
            val r = z.roundToInt().coerceAtLeast(2)
            FocalPreset(r.toFloat(), "${r}x", "${r * 23}mm", "Lunar ${r}x")
        }
    }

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
    val rawDngEnabled: Boolean = false,
    val beautyStrength: Float = 0f,
    val beautyTarget: BeautyTarget = BeautyTarget.FRONT_ONLY,
    val superMoonMode: Boolean = false,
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
    val supportsRaw: Boolean = false,
    val maxRawWidth: Int = 0,
    val maxRawHeight: Int = 0,
    val supports8kVideo: Boolean = false,
    val supports4k120: Boolean = false,
    val maxFps: Int = 60,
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
