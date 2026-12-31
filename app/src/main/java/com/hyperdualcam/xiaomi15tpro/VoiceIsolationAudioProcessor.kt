package com.hyperdualcam.xiaomi15tpro

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-Kotlin real-time Voice Isolation & External Noise Reduction DSP Engine (48 kHz PCM16).
 *
 * Works universally on EVERY Android 10+ phone (independently of or layered cleanly on top of
 * native hardware NoiseSuppressor / AGC / MicrophoneDirection beamforming):
 *  1. 2nd-order Butterworth High-Pass Filter (85 Hz / 115 Hz) removing wind, traffic & handling rumble.
 *  2. 512-point 50%-overlap STFT (sqrt-Hann exact COLA window, zero per-frame allocations) with:
 *     - Adaptive vocal-protected noise floor estimation per frequency bin
 *     - Decision-directed Wiener spectral gain with frequency smoothing (no musical noise)
 *     - Out-of-band attenuation for sub-vocal rumble and high-frequency hiss
 *  3. Main-voice priority soft-knee expander (fast 6 ms attack, smooth 180 ms release) that keeps
 *     the closest main speaker crisp while gently ducking distant voices & room reverb between words.
 *  4. Gentle vocal presence makeup gain + smooth tanh soft-clipping ceiling.
 */
class VoiceIsolationAudioProcessor(
    private val sampleRate: Int = 48000,
    private val mode: AudioNoiseReductionMode = AudioNoiseReductionMode.HYBRID_VOICE
) {

    companion object {
        private const val FFT_SIZE = 512
        private const val HOP_SIZE = FFT_SIZE / 2 // 256 samples (~5.33 ms @ 48 kHz)
        private const val HALF_BINS = FFT_SIZE / 2 + 1 // 257 bins (0..256)
    }

    private val isMaxIsolation = mode == AudioNoiseReductionMode.MAX_VOICE_ISOLATION

    // Precomputed FFT tables (zero heap allocations in hot loop)
    private val bitRev = IntArray(FFT_SIZE)
    private val cosTab = FloatArray(FFT_SIZE / 2)
    private val sinTab = FloatArray(FFT_SIZE / 2)
    private val sqrtHann = FloatArray(FFT_SIZE)

    // Overlap-add streaming ring buffers
    private val inWindow = FloatArray(FFT_SIZE)
    private val outAccum = FloatArray(FFT_SIZE)
    private val hopInBuf = FloatArray(HOP_SIZE)
    private val hopOutBuf = FloatArray(HOP_SIZE)
    private var hopFill: Int = 0

    // Working FFT buffers
    private val fftRe = FloatArray(FFT_SIZE)
    private val fftIm = FloatArray(FFT_SIZE)

    // Spectral Wiener state (bins 0..256)
    private val noisePsd = FloatArray(HALF_BINS) { 1e-5f }
    private val prevPostSnr = FloatArray(HALF_BINS) { 1f }
    private val prevGain = FloatArray(HALF_BINS) { 1f }
    private val rawGain = FloatArray(HALF_BINS) { 1f }
    private val smoothGain = FloatArray(HALF_BINS) { 1f }
    private var frameIndex: Int = 0
    private var speechProb: Float = 0f

    // Vocal core bin range (~280 Hz .. 3,750 Hz)
    private val vocalBinLow: Int = ((280f * FFT_SIZE) / sampleRate).toInt().coerceIn(2, HALF_BINS - 2)
    private val vocalBinHigh: Int = ((3750f * FFT_SIZE) / sampleRate).toInt().coerceIn(vocalBinLow + 1, HALF_BINS - 1)
    private val highHissBin: Int = ((7600f * FFT_SIZE) / sampleRate).toInt().coerceIn(vocalBinHigh + 1, HALF_BINS - 1)

    // 2nd-order Butterworth High-Pass Filter coefficients & state
    private val hpfB0: Float
    private val hpfB1: Float
    private val hpfB2: Float
    private val hpfA1: Float
    private val hpfA2: Float
    private var hpfX1: Float = 0f
    private var hpfX2: Float = 0f
    private var hpfY1: Float = 0f
    private var hpfY2: Float = 0f

    // Soft-knee main-voice priority expander state
    private var gateGain: Float = 1f
    private var envRms: Float = 0f

    // Tuning constants per mode
    private val spectralFloor: Float = if (isMaxIsolation) 0.055f else 0.17f
    private val ddAlpha: Float = if (isMaxIsolation) 0.92f else 0.88f
    private val overSubtraction: Float = if (isMaxIsolation) 1.45f else 1.05f
    private val gateMinGain: Float = if (isMaxIsolation) 0.16f else 0.52f
    private val makeupGain: Float = if (isMaxIsolation) 1.22f else 1.08f
    private val gateAttackCoeff: Float = 0.25f   // ~6 ms fast attack (preserves plosives)
    private val gateReleaseCoeff: Float = 0.030f // ~175 ms natural decay

    init {
        // 1. Precompute bit-reversal & twiddle tables for 512-pt Radix-2 FFT
        val bits = Integer.numberOfTrailingZeros(FFT_SIZE)
        for (i in 0 until FFT_SIZE) {
            bitRev[i] = Integer.reverse(i) ushr (32 - bits)
        }
        for (k in 0 until FFT_SIZE / 2) {
            val angle = -2.0 * PI * k / FFT_SIZE
            cosTab[k] = cos(angle).toFloat()
            sinTab[k] = sin(angle).toFloat()
        }
        // Exact COLA sqrt-Hann window: w[n]^2 + w[n + N/2]^2 == 1.0
        for (n in 0 until FFT_SIZE) {
            sqrtHann[n] = sin(PI * (n + 0.5) / FFT_SIZE).toFloat()
        }

        // 2. Precompute 2nd-order Butterworth High-Pass Filter
        val cutoffHz = if (isMaxIsolation) 115.0 else 85.0
        val w0 = 2.0 * PI * cutoffHz / sampleRate.toDouble()
        val c = cos(w0)
        val s = sin(w0)
        val q = 0.7071067811865476
        val alpha = s / (2.0 * q)
        val a0 = 1.0 + alpha
        hpfB0 = (((1.0 + c) * 0.5) / a0).toFloat()
        hpfB1 = (-(1.0 + c) / a0).toFloat()
        hpfB2 = hpfB0
        hpfA1 = ((-2.0 * c) / a0).toFloat()
        hpfA2 = ((1.0 - alpha) / a0).toFloat()
    }

    fun reset() {
        inWindow.fill(0f)
        outAccum.fill(0f)
        hopInBuf.fill(0f)
        hopOutBuf.fill(0f)
        noisePsd.fill(1e-5f)
        prevPostSnr.fill(1f)
        prevGain.fill(1f)
        hopFill = 0
        frameIndex = 0
        speechProb = 0f
        hpfX1 = 0f; hpfX2 = 0f; hpfY1 = 0f; hpfY2 = 0f
        gateGain = 1f
        envRms = 0f
    }

    /**
     * Processes 16-bit little-endian mono PCM bytes in place (zero allocations).
     * Returns the processed sample count.
     */
    fun processPcm16BytesInPlace(pcmBytes: ByteArray, lengthBytes: Int, outShorts: ShortArray? = null): Int {
        if (mode == AudioNoiseReductionMode.OFF || lengthBytes < 2) {
            val count = lengthBytes / 2
            if (outShorts != null) {
                val maxCopy = min(count, outShorts.size)
                for (i in 0 until maxCopy) {
                    val lo = pcmBytes[i * 2].toInt() and 0xFF
                    val hi = pcmBytes[i * 2 + 1].toInt()
                    outShorts[i] = ((hi shl 8) or lo).toShort()
                }
            }
            return count
        }

        val sampleCount = lengthBytes / 2
        for (i in 0 until sampleCount) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            val sampleInt = (hi shl 8) or lo
            val x = sampleInt.toShort().toFloat() / 32768f

            // Stage 1: Butterworth High-Pass (cuts wind, traffic & handling rumble)
            val hp = hpfB0 * x + hpfB1 * hpfX1 + hpfB2 * hpfX2 - hpfA1 * hpfY1 - hpfA2 * hpfY2
            hpfX2 = hpfX1
            hpfX1 = x
            hpfY2 = hpfY1
            hpfY1 = hp

            hopInBuf[hopFill] = hp
            val outSample = hopOutBuf[hopFill]
            hopFill++

            if (hopFill == HOP_SIZE) {
                processStftHop()
                hopFill = 0
            }

            // Stage 4: Gentle makeup gain + soft-clip limiter ceiling
            val limited = tanh((outSample * makeupGain).toDouble()).toFloat()
            val clampedShort = (limited * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            pcmBytes[i * 2] = (clampedShort.toInt() and 0xFF).toByte()
            pcmBytes[i * 2 + 1] = ((clampedShort.toInt() ushr 8) and 0xFF).toByte()
            if (outShorts != null && i < outShorts.size) {
                outShorts[i] = clampedShort
            }
        }
        return sampleCount
    }

    /**
     * Convenience wrapper for direct ShortArray processing and DSP unit testing.
     */
    fun processShortArrayInPlace(samples: ShortArray, count: Int = samples.size) {
        val bytes = ByteArray(count * 2)
        for (i in 0 until count) {
            val s = samples[i].toInt()
            bytes[i * 2] = (s and 0xFF).toByte()
            bytes[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
        }
        processPcm16BytesInPlace(bytes, bytes.size, samples)
    }

    private fun processStftHop() {
        // Shift 512-sample analysis window by 256 samples
        System.arraycopy(inWindow, HOP_SIZE, inWindow, 0, HOP_SIZE)
        System.arraycopy(hopInBuf, 0, inWindow, HOP_SIZE, HOP_SIZE)

        // Apply analysis sqrt-Hann window into FFT buffers
        for (n in 0 until FFT_SIZE) {
            fftRe[n] = inWindow[n] * sqrtHann[n]
            fftIm[n] = 0f
        }

        fftInPlace(fftRe, fftIm, inverse = false)

        // 1. Estimate vocal-band vs background noise energy
        var vocalSignalEnergy = 0f
        var vocalNoiseEnergy = 0f
        for (k in vocalBinLow..vocalBinHigh) {
            val p = fftRe[k] * fftRe[k] + fftIm[k] * fftIm[k]
            vocalSignalEnergy += p
            vocalNoiseEnergy += noisePsd[k]
        }
        val vocalSnr = vocalSignalEnergy / (vocalNoiseEnergy + 1e-9f)
        val instantSpeech = ((vocalSnr - 1.5f) / 3.0f).coerceIn(0f, 1f)
        speechProb = if (instantSpeech > speechProb) {
            speechProb * 0.55f + instantSpeech * 0.45f
        } else {
            speechProb * 0.90f + instantSpeech * 0.10f
        }

        // 2. Adaptive per-bin noise PSD & Decision-Directed Wiener Gain
        for (k in 0 until HALF_BINS) {
            val mag2 = fftRe[k] * fftRe[k] + fftIm[k] * fftIm[k]
            if (frameIndex < 4) {
                // Fast initial ambient noise calibration on first ~20 ms
                noisePsd[k] = if (frameIndex == 0) max(mag2, 1e-7f) else (noisePsd[k] * 0.65f + mag2 * 0.35f)
            } else {
                val curNoise = noisePsd[k]
                if (mag2 < curNoise) {
                    // Always track quiet valleys quickly downward
                    noisePsd[k] = curNoise * 0.88f + mag2 * 0.12f
                } else if (speechProb < 0.32f) {
                    // Non-speech frame: adapt moderately to changing street/fan/wind noise
                    noisePsd[k] = curNoise * 0.955f + mag2 * 0.045f
                } else {
                    // Active speech: keep noise floor virtually frozen so main voice is never suppressed
                    noisePsd[k] = curNoise * 0.9985f + mag2 * 0.0015f
                }
            }

            val effNoise = noisePsd[k] * overSubtraction + 1e-9f
            val postSnr = (mag2 / effNoise).coerceAtMost(1000f)
            val priorSnr = ddAlpha * (prevGain[k] * prevGain[k] * prevPostSnr[k]) +
                (1f - ddAlpha) * max(postSnr - 1f, 0f)
            var g = priorSnr / (1f + priorSnr)

            // Extra out-of-band shaping in Max Voice Isolation mode
            if (isMaxIsolation) {
                if (k <= 1) {
                    g *= 0.12f // Sub-vocal wind / rumble suppression
                } else if (k > highHissBin) {
                    val hissScale = 0.30f + 0.45f * speechProb
                    g *= hissScale
                }
            } else if (k == 0) {
                g *= 0.20f
            }

            rawGain[k] = g.coerceIn(spectralFloor, 1f)
            prevPostSnr[k] = postSnr
        }

        // 3. 3-tap spectral smoothing (eliminates tonal "musical noise" artifacts)
        smoothGain[0] = rawGain[0]
        smoothGain[HALF_BINS - 1] = rawGain[HALF_BINS - 1]
        for (k in 1 until HALF_BINS - 1) {
            val sg = rawGain[k - 1] * 0.20f + rawGain[k] * 0.60f + rawGain[k + 1] * 0.20f
            smoothGain[k] = sg
            prevGain[k] = sg
        }
        prevGain[0] = smoothGain[0]
        prevGain[HALF_BINS - 1] = smoothGain[HALF_BINS - 1]

        // 4. Apply conjugate-symmetric spectral gain
        fftRe[0] *= smoothGain[0]
        fftIm[0] = 0f
        fftRe[FFT_SIZE / 2] *= smoothGain[HALF_BINS - 1]
        fftIm[FFT_SIZE / 2] = 0f
        for (k in 1 until FFT_SIZE / 2) {
            val g = smoothGain[k]
            fftRe[k] *= g
            fftIm[k] *= g
            val mirror = FFT_SIZE - k
            fftRe[mirror] *= g
            fftIm[mirror] *= g
        }

        // 5. Inverse FFT + Synthesis sqrt-Hann Overlap-Add
        fftInPlace(fftRe, fftIm, inverse = true)
        for (n in 0 until FFT_SIZE) {
            outAccum[n] += fftRe[n] * sqrtHann[n]
        }

        // 6. Main-Voice Priority Soft-Knee Expander (suppresses distant background chatter between words)
        var hopSumSq = 0f
        for (n in 0 until HOP_SIZE) {
            val v = outAccum[n]
            hopSumSq += v * v
        }
        val hopRms = sqrt(hopSumSq / HOP_SIZE)
        envRms = envRms * 0.80f + hopRms * 0.20f

        val voiceActivityThreshold = if (isMaxIsolation) 0.008f else 0.004f
        val targetGate = if (speechProb > 0.35f && envRms > voiceActivityThreshold) {
            1.0f
        } else {
            val soft = (speechProb / 0.35f).coerceIn(0f, 1f)
            gateMinGain + (1f - gateMinGain) * soft * soft
        }
        val coeff = if (targetGate > gateGain) gateAttackCoeff else gateReleaseCoeff
        gateGain += (targetGate - gateGain) * coeff

        for (n in 0 until HOP_SIZE) {
            hopOutBuf[n] = outAccum[n] * gateGain
        }

        // Shift overlap-add accumulator forward by 256 samples
        System.arraycopy(outAccum, HOP_SIZE, outAccum, 0, HOP_SIZE)
        for (n in HOP_SIZE until FFT_SIZE) {
            outAccum[n] = 0f
        }
        frameIndex++
    }

    private fun fftInPlace(re: FloatArray, im: FloatArray, inverse: Boolean) {
        // Bit-reversal permutation
        for (i in 0 until FFT_SIZE) {
            val j = bitRev[i]
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        if (inverse) {
            for (i in 0 until FFT_SIZE) im[i] = -im[i]
        }

        var len = 2
        while (len <= FFT_SIZE) {
            val half = len ushr 1
            val step = FFT_SIZE / len
            var i = 0
            while (i < FFT_SIZE) {
                var twIdx = 0
                for (j in 0 until half) {
                    val wr = cosTab[twIdx]
                    val wi = sinTab[twIdx]
                    val uIdx = i + j
                    val vIdx = uIdx + half
                    val vr = re[vIdx] * wr - im[vIdx] * wi
                    val vi = re[vIdx] * wi + im[vIdx] * wr
                    re[vIdx] = re[uIdx] - vr
                    im[vIdx] = im[uIdx] - vi
                    re[uIdx] += vr
                    im[uIdx] += vi
                    twIdx += step
                }
                i += len
            }
            len = len shl 1
        }

        if (inverse) {
            val invN = 1f / FFT_SIZE.toFloat()
            for (i in 0 until FFT_SIZE) {
                re[i] *= invN
                im[i] = -im[i] * invN
            }
        }
    }
}
