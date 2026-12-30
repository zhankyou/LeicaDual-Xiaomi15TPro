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

        assertEquals("f/1.8", Xiaomi15TProOptics.estimateApertureLabel(1.0f, isFront = false, realAperture = 1.8f, isXiaomi15TPro = false))
        assertEquals("f/1.68", Xiaomi15TProOptics.estimateApertureLabel(1.0f, isFront = false, realAperture = 1.68f, isXiaomi15TPro = false))
    }

    @Test
    fun verifyMasterLensSuperMoonAndAdaptivePresets() {
        assertEquals(4, Xiaomi15TProOptics.STANDARD_PRESETS.size)
        assertEquals(4, Xiaomi15TProOptics.MASTER_LENS_PRESETS.size)
        assertEquals(4, Xiaomi15TProOptics.SUPER_MOON_PRESETS.size)
        assertEquals("100x", Xiaomi15TProOptics.SUPER_MOON_PRESETS.last().displayZoom)

        val xiaomiPresets = Xiaomi15TProOptics.buildAdaptiveStandardPresets(0.6f, 100f, 23, isXiaomiLeica = true)
        assertEquals(Xiaomi15TProOptics.STANDARD_PRESETS, xiaomiPresets)

        val genericPresets = Xiaomi15TProOptics.buildAdaptiveStandardPresets(1.0f, 5.0f, 24, isXiaomiLeica = false)
        assertEquals(4, genericPresets.size)
        assertTrue(genericPresets.all { it.zoomRatio in 1.0f..5.0f })

        val moon10x = Xiaomi15TProOptics.buildSuperMoonPresets(10f)
        assertEquals(4, moon10x.size)
        assertEquals(10f, moon10x.last().zoomRatio, 0.01f)
    }

    @Test
    fun verifyV3FormatsResolutionsFiltersAndDefaults() {
        val pro = ManualProSettings()
        assertFalse(pro.histogramEnabled)
        assertFalse(pro.gridEnabled)
        assertFalse(pro.rawDngEnabled)
        assertEquals(0f, pro.beautyStrength, 0.001f)

        // All 7 requested resolutions/FPS
        assertEquals(7, VideoQualityPreset.values().size)
        assertEquals(30, VideoQualityPreset.HD_720P_30.fps)
        assertEquals(60, VideoQualityPreset.FHD_1080P_60.fps)
        assertEquals(120, VideoQualityPreset.UHD_4K_120.fps)
        assertEquals(7680, VideoQualityPreset.UHD_8K_30.height)

        // All 3 video output formats
        assertEquals(3, VideoOutputFormat.values().size)
        assertEquals("webm", VideoOutputFormat.WEBM_VP9_OPUS.extension)

        // Both Leica (5) and Normal (6) filter banks
        assertEquals(5, LeicaColorProfile.values().count { it.isLeicaBank })
        assertEquals(6, LeicaColorProfile.values().count { !it.isLeicaBank })
    }
}
