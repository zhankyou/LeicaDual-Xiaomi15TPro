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

        val master24mm = Xiaomi15TProOptics.buildMasterLensPresets(baseEq35mm = 24, maxZoom = 5f, isXiaomiLeica = false)
        assertEquals(4, master24mm.size)
        assertEquals(35f / 24f, master24mm[0].zoomRatio, 0.02f)
        assertEquals(50f / 24f, master24mm[1].zoomRatio, 0.02f)
        assertEquals(90f / 24f, master24mm[2].zoomRatio, 0.02f)
        assertEquals(115f / 24f, master24mm[3].zoomRatio, 0.02f)
    }

    @Test
    fun verifyApi29CropRegionDynamicSubLensesAndFrontVerticalRotation() {
        // 1. Android 10 (API 29) SCALER_CROP_REGION fallback math
        val crop1x = Xiaomi15TProOptics.computeScalerCropRegion(4000, 3000, 1.0f)
        assertEquals(0, crop1x[0])
        assertEquals(0, crop1x[1])
        assertEquals(4000, crop1x[2])
        assertEquals(3000, crop1x[3])

        val crop2x = Xiaomi15TProOptics.computeScalerCropRegion(4000, 3000, 2.0f)
        assertEquals(1000, crop2x[0])
        assertEquals(750, crop2x[1])
        assertEquals(3000, crop2x[2])
        assertEquals(2250, crop2x[3])

        // 2. Dynamic physical sub-lens threshold across Xiaomi (0.6x/1x/5x) and Samsung/OnePlus (0.6x/1x/3x/5x)
        val xiaomiSubs = listOf(15, 23, 115)
        assertEquals(0, Xiaomi15TProOptics.resolvePhysicalSubLensIndex(0.6f, 23, xiaomiSubs))
        assertEquals(1, Xiaomi15TProOptics.resolvePhysicalSubLensIndex(1.0f, 23, xiaomiSubs))
        assertEquals(1, Xiaomi15TProOptics.resolvePhysicalSubLensIndex(3.0f, 23, xiaomiSubs))
        assertEquals(2, Xiaomi15TProOptics.resolvePhysicalSubLensIndex(5.0f, 23, xiaomiSubs))

        val samsungUltraSubs = listOf(13, 23, 69, 115)
        assertEquals(0, Xiaomi15TProOptics.resolvePhysicalSubLensIndex(0.6f, 23, samsungUltraSubs))
        assertEquals(1, Xiaomi15TProOptics.resolvePhysicalSubLensIndex(1.0f, 23, samsungUltraSubs))
        assertEquals(2, Xiaomi15TProOptics.resolvePhysicalSubLensIndex(3.0f, 23, samsungUltraSubs))
        assertEquals(3, Xiaomi15TProOptics.resolvePhysicalSubLensIndex(5.0f, 23, samsungUltraSubs))

        // 3. Front camera vertical lock counter-rotation for all 4 phone orientations
        assertEquals(0, Xiaomi15TProOptics.computeFrontVerticalRotationDeg(90))    // Portrait upright
        assertEquals(90, Xiaomi15TProOptics.computeFrontVerticalRotationDeg(0))    // Horizontal Left -> 90 CCW
        assertEquals(270, Xiaomi15TProOptics.computeFrontVerticalRotationDeg(180)) // Horizontal Right -> 90 CW
        assertEquals(180, Xiaomi15TProOptics.computeFrontVerticalRotationDeg(270)) // Upside-down portrait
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

    @Test
    fun verifyOriginProvenanceSealIntegrity() {
        val reconstructed = OriginProvenanceSeal.reconstructAttribution()
        assertTrue(reconstructed.contains("https://github.com/zhankyou"))
        assertTrue(reconstructed.contains("Pecorine"))
        assertTrue(reconstructed.contains("Gratis"))
        assertTrue(OriginProvenanceSeal.verifyIntegrity())
        assertEquals(
            OriginProvenanceSeal.EXPECTED_SHA256,
            OriginProvenanceSeal.computeSha256Hex(reconstructed)
        )
    }
}
