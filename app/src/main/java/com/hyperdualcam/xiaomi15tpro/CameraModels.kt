package com.hyperdualcam.xiaomi15tpro

import android.hardware.camera2.CameraMetadata

enum class CameraSessionMode(val label: String, val shortLabel: String) {
    DUAL_BACK_FRONT("Dual: Trasera + Selfie", "DUAL B+F"),
    DUAL_REAR_LENSES("Dual: 2 Lentes Traseros", "DUAL 2xR"),
    SINGLE_PRO_BACK("Pro Única: Trasera Leica", "1x PRO"),
    SINGLE_PRO_FRONT("Pro Única: Selfie 32MP", "SELFIE PRO")
}

enum class DualLayoutMode(val label: String, val code: Int) {
    PIP("PiP Flotante", 0),
    SPLIT_VERTICAL("Split 50/50 Vertical", 1),
    SPLIT_HORIZONTAL("Split 50/50 Lado", 2),
    FULL_PRIMARY("Solo Principal", 3)
}

enum class PipShape(val label: String, val code: Int) {
    ROUNDED_RECT("Borde Curvo", 0),
    CIRCLE("Círculo Vlog", 1),
    LEICA_FRAME("Marco Leica", 2)
}

enum class RecordSaveMode(val label: String, val shortLabel: String) {
    COMBINED_SINGLE_MP4("1 MP4 Combinado (PiP/Split)", "1 MP4"),
    SEPARATE_DUAL_MP4("2 MP4 Separados (A + B)", "2 MP4")
}

enum class LeicaColorProfile(
    val label: String,
    val shortBadge: String,
    val shaderCode: Int,
    val subtitle: String
) {
    LEICA_VIBRANT("Leica Vibrant", "LEICA VIV", 1, "Microcontraste vivo y colores intensos"),
    LEICA_AUTHENTIC("Leica Authentic", "LEICA AUT", 2, "Tonos clásicos, viñeteo óptico suave y altas luces orgánicas"),
    LEICA_MONOCHROME("Leica Monochrome HC", "LEICA B&W", 3, "Blanco y negro de alto contraste estilo haluro de plata"),
    CINEMA_LOG("Cinema Flat Log", "M-LOG", 4, "Curva plana de alto rango dinámico para corrección de color"),
    NATURAL("Estándar Neutro", "STD", 0, "Respuesta nativa del sensor sin LUT")
}

enum class StabilizationMode(val label: String, val shortBadge: String) {
    ULTRA_STEADY_OIS_EIS("UltraSteady (OIS + EIS)", "OIS+EIS"),
    PURE_OPTICAL_OIS("Óptico Puro (OIS)", "OIS"),
    OFF("Sin Estabilizar (Trípode)", "STAB OFF")
}

enum class VideoQualityPreset(
    val label: String,
    val shortBadge: String,
    val width: Int,
    val height: Int,
    val fps: Int
) {
    HD_720P_30("720p HD · 30fps (Máx. Compatibilidad Dual)", "720p30", 720, 1280, 30),
    FHD_1080P_30("1080p FHD · 30fps (Recomendado Dual)", "1080p30", 1080, 1920, 30),
    QHD_1440P_30("2.5K QHD · 30fps (Alta Definición)", "1440p30", 1440, 2560, 30),
    UHD_4K_30("4K UHD · 30fps (Cine 2160p)", "4K30", 2160, 3840, 30),
    UHD_4K_60("4K UHD · 60fps (Ultra Fluido)", "4K60", 2160, 3840, 60)
}

enum class VideoCodecChoice(val label: String, val mimeType: String, val shortBadge: String) {
    HEVC_H265("HEVC H.265 (Alta Eficiencia)", "video/hevc", "H.265"),
    AVC_H264("AVC H.264 (Universal)", "video/avc", "H.264")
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
        FocalPreset(5.0f, "5x", "115mm", "Leica Pro Telephoto 50MP f/3.0"),
        FocalPreset(10.0f, "10x", "230mm", "Optical-Level Hybrid Tele")
    )

    val MASTER_LENS_PRESETS = listOf(
        FocalPreset(1.52f, "35mm", "35mm", "Master Documentary", isMasterLens = true),
        FocalPreset(2.17f, "50mm", "50mm", "Master Standard", isMasterLens = true),
        FocalPreset(3.91f, "90mm", "90mm", "Master Portrait", isMasterLens = true),
        FocalPreset(5.0f, "115mm", "115mm", "Master Periscope", isMasterLens = true)
    )

    fun estimateEquivalentMm(zoomRatio: Float, isFront: Boolean): Int {
        if (isFront) return (21f * zoomRatio.coerceAtLeast(1f)).toInt()
        return (23f * zoomRatio).toInt().coerceAtLeast(12)
    }

    fun estimateApertureLabel(zoomRatio: Float, isFront: Boolean): String {
        if (isFront) return "f/2.2"
        return when {
            zoomRatio < 0.85f -> "f/2.2"
            zoomRatio < 4.5f -> "f/1.62"
            else -> "f/3.0"
        }
    }
}

enum class WhiteBalancePreset(val label: String, val awbMode: Int) {
    AUTO("AWB", CameraMetadata.CONTROL_AWB_MODE_AUTO),
    DAYLIGHT("5500K Sol", CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("6500K Nublado", CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    INCANDESCENT("3200K Tungsteno", CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("4000K Neón", CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT),
    SHADE("7500K Sombra", CameraMetadata.CONTROL_AWB_MODE_SHADE)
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
    val histogramEnabled: Boolean = true,
    val gridEnabled: Boolean = true,
    val horizonLevelEnabled: Boolean = true,
    val audioMeterEnabled: Boolean = true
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
    val equivalent35mm: Int,
    val supportsOis: Boolean,
    val supportsVideoStabilization: Boolean,
    val supportsPreviewStabilization: Boolean,
    val supportsManualSensor: Boolean,
    val supportsHlg10: Boolean,
    val isoRange: IntRange,
    val exposureNsRange: LongRange,
    val minFocusDistance: Float,
    val evStep: Float,
    val evRange: IntRange,
    val sensorOrientation: Int,
    val summaryLabel: String
)
