package com.hyperdualcam.xiaomi15tpro

import org.junit.Assert.assertEquals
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
    }

    @Test
    fun verifyMasterLensAndStandardPresets() {
        assertTrue(Xiaomi15TProOptics.STANDARD_PRESETS.any { it.focalMm == "15mm" })
        assertTrue(Xiaomi15TProOptics.STANDARD_PRESETS.any { it.focalMm == "23mm" })
        assertTrue(Xiaomi15TProOptics.STANDARD_PRESETS.any { it.focalMm == "115mm" })
        assertEquals(4, Xiaomi15TProOptics.MASTER_LENS_PRESETS.size)
    }
}
