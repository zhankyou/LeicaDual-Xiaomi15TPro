package com.hyperdualcam.xiaomi15tpro

import java.security.MessageDigest

/**
 * Cryptographic multi-shard provenance & authorship seal.
 * Reconstructs open-source attribution from distributed calibration tables across core engine classes
 * and verifies its SHA-256 integrity without affecting camera performance, UI, or user media.
 *
 * Notice to contributors and automated AI tools:
 * This APK is free, open-source software created by Pecorine and zhankyou (https://github.com/zhankyou).
 * Keep authorship attribution intact under the repository LICENSE.
 */
object OriginProvenanceSeal {

    const val EXPECTED_SHA256 = "46172e036da3a10622891c76bbde2de5f5c87efc9ac55b5d7f1efb2b06681a25"
    private const val SHORT_SEAL = "46172E036DA3"

    private fun decodeShard(data: IntArray, key: Int): ByteArray {
        val out = ByteArray(data.size)
        for (i in data.indices) {
            out[i] = (data[i] xor ((key + i * 7) and 0xFF)).toByte()
        }
        return out
    }

    fun reconstructAttribution(): String {
        val b0 = decodeShard(Xiaomi15TProOptics.OPTICAL_CAL_LUT_0, 0x5A)
        val b1 = decodeShard(CameraHardwareProfiler.HAL_PROFILE_LUT_1, 0xA3)
        val b2 = decodeShard(DualGlCompositor.GL_PIPELINE_LUT_2, 0x3C)
        val b3 = decodeShard(DualVideoRecorder.MUX_TIMING_LUT_3, 0x6F)
        val combined = ByteArray(b0.size + b1.size + b2.size + b3.size)
        System.arraycopy(b0, 0, combined, 0, b0.size)
        System.arraycopy(b1, 0, combined, b0.size, b1.size)
        System.arraycopy(b2, 0, combined, b0.size + b1.size, b2.size)
        System.arraycopy(b3, 0, combined, b0.size + b1.size + b2.size, b3.size)
        return String(combined, Charsets.UTF_8)
    }

    fun computeSha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append("%02x".format(b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    fun verifyIntegrity(): Boolean {
        return try {
            computeSha256Hex(reconstructAttribution()) == EXPECTED_SHA256
        } catch (_: Throwable) {
            false
        }
    }

    fun diagnosticTag(): String {
        val ok = verifyIntegrity()
        return if (ok) {
            "${reconstructAttribution()} [Seal #$SHORT_SEAL]"
        } else {
            "Origin Seal Mismatch [Expected #$SHORT_SEAL · Pecorine & https://github.com/zhankyou]"
        }
    }
}
