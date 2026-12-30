package com.hyperdualcam.xiaomi15tpro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Xiaomi15TProOpticsTest {

    @Test
    fun verifyFocalEquivalentsAndApertures() {
        assertEquals(23, Xiaomi15TProOptics.estimateEquivalentMm(1.0f, isFront = false))
        assertEquals(46, Xiaomi15TProOptics.estimateEquivalentMm(2.0f, isFront = false))
        assertEquals(115, Xiaomi15TProOptics.estimateEquivalentMm(5.0f, isFront = false))
        assertEquals(21, Xiaomi15TProOptics.estimateEquivalentMm(1.0f, isFront = true))

        assertEquals("f/2.2", Xiaomi15TProOptics.estimateApertureLabel(0.6f, isFront = false))
        assertEquals("f/1.62", Xiaomi15TProOptics.estimateApertureLabel(1.0f, isFront = false))
        assertEquals("f/3.0", Xiaomi15TProOptics.estimateApertureLabel(5.0f, isFront = false))
        assertEquals("f/2.2", Xiaomi15TProOptics.estimateApertureLabel(1.0f, isFront = true))

        // Universal non-Xiaomi real aperture formatting
        assertEquals("f/1.8", Xiaomi15TProOptics.estimateApertureLabel(1.0f, isFront = false, realAperture = 1.8f, isXiaomi15TPro = false))
        assertEquals("f/1.68", Xiaomi15TProOptics.estimateApertureLabel(1.0f, isFront = false, realAperture = 1.68f, isXiaomi15TPro = false))
    }

    @Test
    fun verifyMasterLensAndAdaptivePresets() {
        assertEquals(4, Xiaomi15TProOptics.STANDARD_PRESETS.size)
        assertTrue(Xiaomi15TProOptics.STANDARD_PRESETS.any { it.focalMm == "15mm" })
        assertTrue(Xiaomi15TProOptics.STANDARD_PRESETS.any { it.focalMm == "23mm" })
        assertTrue(Xiaomi15TProOptics.STANDARD_PRESETS.any { it.focalMm == "46mm" })
        assertTrue(Xiaomi15TProOptics.STANDARD_PRESETS.any { it.focalMm == "115mm" })
        assertEquals(4, Xiaomi15TProOptics.MASTER_LENS_PRESETS.size)

        // Xiaomi Leica 0.6x-100x returns native Leica presets
        val xiaomiPresets = Xiaomi15TProOptics.buildAdaptiveStandardPresets(0.6f, 100f, 23, isXiaomiLeica = true)
        assertEquals(Xiaomi15TProOptics.STANDARD_PRESETS, xiaomiPresets)

        // Generic Android phone without ultrawide adapts cleanly to 4 valid presets within [1.0, 5.0]
        val genericPresets = Xiaomi15TProOptics.buildAdaptiveStandardPresets(1.0f, 5.0f, 24, isXiaomiLeica = false)
        assertEquals(4, genericPresets.size)
        assertTrue(genericPresets.all { it.zoomRatio in 1.0f..5.0f })
        assertEquals("1x", genericPresets.first().displayZoom)
    }

    @Test
    fun verifyV2CleanViewfinderAndRecordingDefaults() {
        val pro = ManualProSettings()
        assertFalse(pro.histogramEnabled)
        assertFalse(pro.gridEnabled)
        assertFalse(pro.horizonLevelEnabled)
        assertFalse(pro.audioMeterEnabled)
        assertFalse(pro.zebrasEnabled)
        assertFalse(pro.focusPeakingEnabled)

        assertEquals("3 MP4", RecordSaveMode.ALL_THREE_MP4.shortLabel)
        assertEquals(3, RecordSaveMode.values().size)
        assertEquals("OIS", StabilizationMode.PURE_OPTICAL_OIS.shortBadge)
    }
}
