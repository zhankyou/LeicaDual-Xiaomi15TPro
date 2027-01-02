package com.hyperdualcam.xiaomi15tpro

import android.annotation.SuppressLint
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.ExifInterface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.media.MicrophoneDirection
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.sqrt

class DualVideoRecorder(
    private val context: Context,
    private val compositor: DualGlCompositor,
    private val onAudioLevelDb: (Float) -> Unit,
    private val onRecordingSaved: (List<SavedMediaItem>) -> Unit,
    private val onRecorderError: (String) -> Unit
) {

    companion object {
        internal val MUX_TIMING_LUT_3 = intArrayOf(
            36, 86, 85, 181, 187, 162, 188, 128, 224, 220, 212, 200, 170, 185, 241,
            247, 255, 168, 130, 128, 219, 68, 102, 98, 55, 77, 68, 64, 86, 19
        )
    }

    data class SavedMediaItem(
        val uri: Uri,
        val displayName: String,
        val isVideo: Boolean,
        val roleLabel: String = "",
        val formatBadge: String = if (isVideo) "MP4" else "JPG",
        val durationMs: Long = 0L,
        val dateAddedSec: Long = System.currentTimeMillis() / 1000L
    )

    sealed class DeleteResult {
        object Deleted : DeleteResult()
        data class NeedsUserApproval(val intentSender: IntentSender) : DeleteResult()
        data class Failed(val reason: String) : DeleteResult()
    }

    /**
     * Deletes a photo or video cleanly from MediaStore with Android 10–16 Scoped Storage compliance.
     * Returns [DeleteResult.NeedsUserApproval] when the system requires user confirmation dialog (API 29/30+).
     */
    fun deleteMediaItem(uri: Uri): DeleteResult {
        return try {
            val rows = context.contentResolver.delete(uri, null, null)
            if (rows > 0) {
                DeleteResult.Deleted
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pending = MediaStore.createDeleteRequest(context.contentResolver, listOf(uri))
                DeleteResult.NeedsUserApproval(pending.intentSender)
            } else {
                DeleteResult.Failed("No se pudo eliminar el archivo")
            }
        } catch (sec: SecurityException) {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                    try {
                        val pending = MediaStore.createDeleteRequest(context.contentResolver, listOf(uri))
                        DeleteResult.NeedsUserApproval(pending.intentSender)
                    } catch (t: Throwable) {
                        DeleteResult.Failed(t.localizedMessage ?: "Permiso denegado al borrar")
                    }
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sec is RecoverableSecurityException -> {
                    DeleteResult.NeedsUserApproval(sec.userAction.actionIntent.intentSender)
                }
                else -> DeleteResult.Failed("Sin permisos para eliminar este archivo")
            }
        } catch (t: Throwable) {
            DeleteResult.Failed(t.localizedMessage ?: "Error eliminando archivo")
        }
    }

    private class StreamEncoderPipe(
        val tag: String,
        val roleLabel: String,
        val tempFile: File,
        val baseDisplayName: String,
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrateBps: Int,
        val preferredCodecMime: String,
        val outputFormat: VideoOutputFormat,
        val orientationHint: Int
    ) {
        var videoCodec: MediaCodec? = null
        var audioCodec: MediaCodec? = null
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var actualWidth: Int = width
        var actualHeight: Int = height
        var actualFps: Int = fps
        var actualMuxerFormat: Int = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        var finalExtension: String = "mp4"
        var finalMimeType: String = "video/mp4"
        var finalFormatBadge: String = "MP4"

        val finalDisplayName: String
            get() = "$baseDisplayName.$finalExtension"
        val rotatedForLandscapeBuffer: Boolean
            get() = actualWidth > actualHeight && height > width
        val bufferRotationDeg: Int
            get() = if (rotatedForLandscapeBuffer) 90 else 0

        @Volatile var videoTrackIndex: Int = -1
        @Volatile var audioTrackIndex: Int = -1
        @Volatile var muxerStarted: Boolean = false
        @Volatile var writtenVideoFrames: Int = 0
        @Volatile private var waitingForFirstKeyframe: Boolean = true
        private var videoBasePtsUs: Long = -1L
        private var audioBasePtsUs: Long = -1L
        private var lastVideoPtsUs: Long = -1L
        private var lastAudioPtsUs: Long = -1L
        val muxerLock = Any()

        fun prepare() {
            var useWebM = outputFormat == VideoOutputFormat.WEBM_VP9_OPUS
            val isMaster = outputFormat == VideoOutputFormat.MP4_CINEMA_MASTER

            // 1. Configure Video + Audio encoders with clean hardware negotiation & automatic fallback
            if (useWebM) {
                try {
                    val vCodec = createWebmVp9Encoder(width, height, fps, bitrateBps)
                    val aCodec = createOpusAudioEncoder()
                    videoCodec = vCodec
                    audioCodec = aCodec
                    inputSurface = vCodec.createInputSurface()
                    vCodec.start()
                    aCodec.start()
                    actualMuxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                    finalExtension = "webm"
                    finalMimeType = "video/webm"
                    finalFormatBadge = "WEBM"
                } catch (_: Throwable) {
                    try { videoCodec?.release() } catch (_: Throwable) {}
                    try { audioCodec?.release() } catch (_: Throwable) {}
                    videoCodec = null
                    audioCodec = null
                    useWebM = false
                }
            }

            if (!useWebM) {
                val targetMime = if (isMaster || width >= 4000 || height >= 4000) {
                    MediaFormat.MIMETYPE_VIDEO_HEVC
                } else {
                    preferredCodecMime
                }
                val vCodec = createMp4VideoEncoderWithFallback(
                    w = width,
                    h = height,
                    fps = fps,
                    bitrate = bitrateBps,
                    mime = targetMime,
                    isMaster = isMaster
                )
                videoCodec = vCodec
                inputSurface = vCodec.createInputSurface()
                vCodec.start()

                val aCodec = createAacAudioEncoder(if (isMaster) 320_000 else 160_000)
                audioCodec = aCodec
                aCodec.start()

                actualMuxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                finalExtension = "mp4"
                finalMimeType = "video/mp4"
                finalFormatBadge = if (isMaster) "MASTER" else "MP4"
            }

            val m = MediaMuxer(tempFile.absolutePath, actualMuxerFormat)
            val effectiveOrient = if (rotatedForLandscapeBuffer) {
                // Landscape fallback buffer (e.g., 8K 7680x4320) -> paired with 90° GL buffer rotation so playback is upright
                (orientationHint + 90) % 360
            } else {
                orientationHint
            }
            m.setOrientationHint(effectiveOrient)
            muxer = m
        }

        private fun createWebmVp9Encoder(w: Int, h: Int, fps: Int, bitrate: Int): MediaCodec {
            data class Vp9Cand(val w: Int, val h: Int, val fps: Int, val bitrate: Int)
            val candidates = mutableListOf<Vp9Cand>()
            candidates.add(Vp9Cand(w, h, fps, bitrate))
            if (w == 4320 && h == 7680) {
                candidates.add(Vp9Cand(7680, 4320, 30, bitrate.coerceAtLeast(90_000_000)))
                candidates.add(Vp9Cand(2160, 3840, 60, bitrate.coerceAtMost(80_000_000)))
            }
            if (fps > 60) {
                candidates.add(Vp9Cand(w, h, 60, bitrate.coerceAtMost(80_000_000)))
            }
            candidates.add(Vp9Cand(w.coerceAtMost(2160), h.coerceAtMost(3840), fps.coerceAtMost(60), bitrate.coerceAtMost(60_000_000)))
            candidates.add(Vp9Cand(1080, 1920, fps.coerceAtMost(60), bitrate.coerceAtMost(30_000_000)))
            candidates.add(Vp9Cand(1080, 1920, 30, 18_000_000))

            var lastErr: Throwable? = null
            for (cand in candidates) {
                var codec: MediaCodec? = null
                try {
                    val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_VP9, cand.w, cand.h).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, cand.bitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, cand.fps)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                        if (cand.fps > 60) {
                            setInteger(MediaFormat.KEY_OPERATING_RATE, cand.fps)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                        }
                    }
                    codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_VP9)
                    codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    actualWidth = cand.w
                    actualHeight = cand.h
                    actualFps = cand.fps
                    return codec
                } catch (t: Throwable) {
                    try { codec?.release() } catch (_: Throwable) {}
                    lastErr = t
                }
            }
            throw RuntimeException("VP9 no disponible: ${lastErr?.message}")
        }

        private fun createOpusAudioEncoder(): MediaCodec {
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48000, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 256_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            return codec
        }

        private fun createAacAudioEncoder(bitrateBps: Int): MediaCodec {
            val aFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48000, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val aCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            aCodec.configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            return aCodec
        }

        private fun createMp4VideoEncoderWithFallback(
            w: Int,
            h: Int,
            fps: Int,
            bitrate: Int,
            mime: String,
            isMaster: Boolean
        ): MediaCodec {
            data class EncCandidate(
                val mime: String,
                val w: Int,
                val h: Int,
                val bitrate: Int,
                val fps: Int,
                val iInterval: Int
            )

            val candidates = mutableListOf<EncCandidate>()
            // 1. Exact requested resolution & FPS (try short-GOP / Intra-rich first in Cinema Master!)
            if (isMaster) {
                candidates.add(EncCandidate(MediaFormat.MIMETYPE_VIDEO_HEVC, w, h, bitrate, fps, 0))
            }
            candidates.add(EncCandidate(mime, w, h, bitrate, fps, 1))

            // 2. If 8K portrait (4320x7680) was requested, try landscape 8K (7680x4320) which hardware HEVC encoders prefer
            if (w == 4320 && h == 7680) {
                candidates.add(EncCandidate(MediaFormat.MIMETYPE_VIDEO_HEVC, 7680, 4320, bitrate.coerceAtLeast(100_000_000), 30, 1))
                candidates.add(EncCandidate(MediaFormat.MIMETYPE_VIDEO_HEVC, 2160, 3840, bitrate.coerceAtMost(120_000_000), 60, 1))
            }
            // 3. If 4K120 rejected at 120fps, gracefully fall back to 4K60 -> 4K30
            if (fps > 60) {
                candidates.add(EncCandidate(MediaFormat.MIMETYPE_VIDEO_HEVC, w, h, bitrate.coerceAtMost(120_000_000), 60, 1))
                candidates.add(EncCandidate(MediaFormat.MIMETYPE_VIDEO_AVC, w, h, bitrate.coerceAtMost(80_000_000), 60, 1))
            }
            // 4. Universal safe fallbacks
            candidates.add(EncCandidate(MediaFormat.MIMETYPE_VIDEO_AVC, w.coerceAtMost(2160), h.coerceAtMost(3840), bitrate.coerceAtMost(40_000_000), fps.coerceAtMost(60), 1))
            candidates.add(EncCandidate(MediaFormat.MIMETYPE_VIDEO_AVC, 1080, 1920, 20_000_000, 30, 1))
            candidates.add(EncCandidate(MediaFormat.MIMETYPE_VIDEO_AVC, 720, 1280, 10_000_000, 30, 1))

            var lastErr: Throwable? = null
            for (cand in candidates) {
                var codec: MediaCodec? = null
                try {
                    val format = MediaFormat.createVideoFormat(cand.mime, cand.w, cand.h).apply {
                        setInteger(
                            MediaFormat.KEY_COLOR_FORMAT,
                            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                        )
                        setInteger(MediaFormat.KEY_BIT_RATE, cand.bitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, cand.fps)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, cand.iInterval)
                        if (cand.fps > 60) {
                            setInteger(MediaFormat.KEY_OPERATING_RATE, cand.fps)
                        }
                        // Strict zero B-frame reordering so playback is always exact 1.00x real-time
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                        }
                    }
                    codec = MediaCodec.createEncoderByType(cand.mime)
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    actualWidth = cand.w
                    actualHeight = cand.h
                    actualFps = cand.fps
                    return codec
                } catch (t: Throwable) {
                    try { codec?.release() } catch (_: Throwable) {}
                    lastErr = t
                }
            }
            throw RuntimeException("No se pudo iniciar codificador ($tag): ${lastErr?.message}")
        }

        fun feedAudioPcm(pcmBytes: ByteArray, length: Int, ptsUs: Long, endOfStream: Boolean) {
            val aCodec = audioCodec ?: return
            try {
                val inIdx = aCodec.dequeueInputBuffer(4_000)
                if (inIdx >= 0) {
                    val buf = aCodec.getInputBuffer(inIdx)
                    buf?.clear()
                    val copyLen = if (buf != null) minOf(length, buf.remaining()) else 0
                    if (copyLen > 0) {
                        buf?.put(pcmBytes, 0, copyLen)
                    }
                    val flags = if (endOfStream) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                    aCodec.queueInputBuffer(inIdx, 0, copyLen, ptsUs, flags)
                }
            } catch (_: Throwable) {
            }
            drainAudio(false)
        }

        fun drainVideo(sendEos: Boolean) {
            val vCodec = videoCodec ?: return
            if (sendEos) {
                try { vCodec.signalEndOfInputStream() } catch (_: Throwable) {}
            }
            val info = MediaCodec.BufferInfo()
            var eosSpin = 0
            val minStepUs = (1_000_000L / actualFps.coerceAtLeast(30)).coerceAtLeast(8_333L)

            while (true) {
                val outIdx = try {
                    vCodec.dequeueOutputBuffer(info, if (sendEos) 8_000L else 0L)
                } catch (_: Throwable) {
                    break
                }
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!sendEos || ++eosSpin > 16) break
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized(muxerLock) {
                        if (!muxerStarted && videoTrackIndex < 0) {
                            videoTrackIndex = muxer!!.addTrack(vCodec.outputFormat)
                            maybeStartMuxerLocked()
                        }
                    }
                } else if (outIdx >= 0) {
                    val encoded = vCodec.getOutputBuffer(outIdx)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        info.size = 0
                    }
                    if (info.size > 0 && encoded != null) {
                        synchronized(muxerLock) {
                            if (muxerStarted && videoTrackIndex >= 0) {
                                val isSync = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                                if (waitingForFirstKeyframe && !isSync) {
                                    try {
                                        val req = Bundle().apply {
                                            putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                                        }
                                        vCodec.setParameters(req)
                                    } catch (_: Throwable) {
                                    }
                                } else {
                                    waitingForFirstKeyframe = false
                                    if (videoBasePtsUs < 0L) {
                                        videoBasePtsUs = info.presentationTimeUs
                                    }
                                    var normalizedPts = (info.presentationTimeUs - videoBasePtsUs).coerceAtLeast(0L)
                                    if (lastVideoPtsUs >= 0L && normalizedPts <= lastVideoPtsUs) {
                                        normalizedPts = lastVideoPtsUs + minStepUs
                                    }
                                    info.presentationTimeUs = normalizedPts
                                    lastVideoPtsUs = normalizedPts
                                    encoded.position(info.offset)
                                    encoded.limit(info.offset + info.size)
                                    try {
                                        muxer?.writeSampleData(videoTrackIndex, encoded, info)
                                        writtenVideoFrames++
                                    } catch (_: Throwable) {
                                    }
                                }
                            }
                        }
                    }
                    try { vCodec.releaseOutputBuffer(outIdx, false) } catch (_: Throwable) {}
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }

        fun drainAudio(waitEos: Boolean) {
            val aCodec = audioCodec ?: return
            val info = MediaCodec.BufferInfo()
            var spin = 0
            while (true) {
                val outIdx = try {
                    aCodec.dequeueOutputBuffer(info, if (waitEos) 5_000L else 0L)
                } catch (_: Throwable) {
                    break
                }
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!waitEos || ++spin > 8) break
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized(muxerLock) {
                        if (!muxerStarted && audioTrackIndex < 0) {
                            audioTrackIndex = muxer!!.addTrack(aCodec.outputFormat)
                            maybeStartMuxerLocked()
                        }
                    }
                } else if (outIdx >= 0) {
                    val encoded = aCodec.getOutputBuffer(outIdx)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        info.size = 0
                    }
                    if (info.size > 0 && encoded != null) {
                        synchronized(muxerLock) {
                            if (muxerStarted && audioTrackIndex >= 0) {
                                if (audioBasePtsUs < 0L) {
                                    audioBasePtsUs = info.presentationTimeUs
                                }
                                var normalizedPts = (info.presentationTimeUs - audioBasePtsUs).coerceAtLeast(0L)
                                if (lastAudioPtsUs >= 0L && normalizedPts <= lastAudioPtsUs) {
                                    normalizedPts = lastAudioPtsUs + 21_333L
                                }
                                info.presentationTimeUs = normalizedPts
                                lastAudioPtsUs = normalizedPts
                                encoded.position(info.offset)
                                encoded.limit(info.offset + info.size)
                                try {
                                    muxer?.writeSampleData(audioTrackIndex, encoded, info)
                                } catch (_: Throwable) {
                                }
                            }
                        }
                    }
                    try { aCodec.releaseOutputBuffer(outIdx, false) } catch (_: Throwable) {}
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }

        private fun maybeStartMuxerLocked() {
            if (!muxerStarted && videoTrackIndex >= 0 && audioTrackIndex >= 0) {
                muxer?.start()
                muxerStarted = true
                try {
                    val req = Bundle().apply {
                        putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                    }
                    videoCodec?.setParameters(req)
                } catch (_: Throwable) {
                }
            }
        }

        fun stopAndRelease() {
            try { drainVideo(sendEos = true) } catch (_: Throwable) {}
            try { drainAudio(waitEos = true) } catch (_: Throwable) {}
            try { videoCodec?.stop() } catch (_: Throwable) {}
            try { videoCodec?.release() } catch (_: Throwable) {}
            try { audioCodec?.stop() } catch (_: Throwable) {}
            try { audioCodec?.release() } catch (_: Throwable) {}
            synchronized(muxerLock) {
                if (muxerStarted) {
                    try { muxer?.stop() } catch (_: Throwable) {}
                }
                try { muxer?.release() } catch (_: Throwable) {}
                muxerStarted = false
            }
            try { inputSurface?.release() } catch (_: Throwable) {}
        }
    }

    private val isRecordingFlag = AtomicBoolean(false)
    private val isAudioMonitoring = AtomicBoolean(false)
    private val audioMonitorLock = Any()
    private var monitorThread: Thread? = null
    private var recordWorkerThread: Thread? = null

    val isRecording: Boolean
        get() = isRecordingFlag.get()

    @SuppressLint("MissingPermission")
    fun startAudioMeterMonitor() {
        synchronized(audioMonitorLock) {
            if (isRecordingFlag.get() || isAudioMonitoring.getAndSet(true)) return
            monitorThread = thread(name = "AudioVuMonitor", isDaemon = true) {
                val sampleRate = 48000
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)
                var audioRecord: AudioRecord? = null
                try {
                    audioRecord = createBestAudioRecord(sampleRate, minBuf * 2)
                    if (audioRecord != null && audioRecord.state == AudioRecord.STATE_INITIALIZED) {
                        audioRecord.startRecording()
                        val shortBuf = ShortArray(1024)
                        while (isAudioMonitoring.get() && !isRecordingFlag.get()) {
                            val read = audioRecord.read(shortBuf, 0, shortBuf.size)
                            if (read > 0) {
                                onAudioLevelDb(computeDbfs(shortBuf, read))
                            } else {
                                try { Thread.sleep(40) } catch (_: InterruptedException) { break }
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    try { audioRecord?.stop() } catch (_: Throwable) {}
                    try { audioRecord?.release() } catch (_: Throwable) {}
                }
            }
        }
    }

    fun stopAudioMeterMonitor() {
        val t: Thread?
        synchronized(audioMonitorLock) {
            isAudioMonitoring.set(false)
            t = monitorThread
            monitorThread = null
        }
        t?.interrupt()
    }

    private fun stopAudioMeterMonitorAndWait(): Boolean {
        val wasActive: Boolean
        val t: Thread?
        synchronized(audioMonitorLock) {
            wasActive = isAudioMonitoring.getAndSet(false)
            t = monitorThread
            monitorThread = null
        }
        if (t != null) {
            t.interrupt()
            try { t.join(500) } catch (_: InterruptedException) {}
        }
        return wasActive
    }

    private class NativeAudioEffectBundle(
        val noiseSuppressor: NoiseSuppressor?,
        val agc: AutomaticGainControl?,
        val aec: AcousticEchoCanceler?
    ) {
        fun release() {
            try { noiseSuppressor?.release() } catch (_: Throwable) {}
            try { agc?.release() } catch (_: Throwable) {}
            try { aec?.release() } catch (_: Throwable) {}
        }
    }

    private fun attachNativeAudioEnhancers(
        audioRecord: AudioRecord,
        mode: AudioNoiseReductionMode,
        preferFrontMic: Boolean
    ): NativeAudioEffectBundle? {
        if (mode == AudioNoiseReductionMode.OFF) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val dir = if (preferFrontMic) {
                    MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER
                } else {
                    MicrophoneDirection.MIC_DIRECTION_AWAY_FROM_USER
                }
                audioRecord.setPreferredMicrophoneDirection(dir)
                val zoomDim = if (mode == AudioNoiseReductionMode.MAX_VOICE_ISOLATION) 0.85f else 0.60f
                audioRecord.setPreferredMicrophoneFieldDimension(zoomDim)
            } catch (_: Throwable) {
            }
        }
        val sessionId = audioRecord.audioSessionId
        val ns = try {
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            } else null
        } catch (_: Throwable) { null }

        val agc = try {
            if (AutomaticGainControl.isAvailable()) {
                AutomaticGainControl.create(sessionId)?.apply { enabled = true }
            } else null
        } catch (_: Throwable) { null }

        val aec = try {
            if (mode == AudioNoiseReductionMode.MAX_VOICE_ISOLATION && AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            } else null
        } catch (_: Throwable) { null }

        return NativeAudioEffectBundle(ns, agc, aec)
    }

    @SuppressLint("MissingPermission")
    private fun createBestAudioRecord(
        sampleRate: Int,
        bufferSize: Int,
        mode: AudioNoiseReductionMode = AudioNoiseReductionMode.OFF
    ): AudioRecord? {
        val sources = when (mode) {
            AudioNoiseReductionMode.MAX_VOICE_ISOLATION -> intArrayOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.CAMCORDER,
                MediaRecorder.AudioSource.MIC
            )
            AudioNoiseReductionMode.HYBRID_VOICE -> intArrayOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.CAMCORDER,
                MediaRecorder.AudioSource.MIC
            )
            AudioNoiseReductionMode.OFF -> intArrayOf(
                MediaRecorder.AudioSource.CAMCORDER,
                MediaRecorder.AudioSource.MIC
            )
        }
        for (src in sources) {
            var rec: AudioRecord? = null
            try {
                rec = AudioRecord(
                    src,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    return rec
                }
                rec.release()
            } catch (_: Throwable) {
                try { rec?.release() } catch (_: Throwable) {}
            }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    fun startRecording(
        saveMode: RecordSaveMode,
        dualActive: Boolean,
        quality: VideoQualityPreset,
        codecChoice: VideoCodecChoice,
        outputFormat: VideoOutputFormat,
        bitrateMbps: Int,
        orientationHintDegrees: Int,
        filePrefix: String = "15TPro",
        isCamAFront: Boolean = false,
        isCamBFront: Boolean = false,
        audioNoiseMode: AudioNoiseReductionMode = AudioNoiseReductionMode.HYBRID_VOICE
    ) {
        if (isRecordingFlag.getAndSet(true)) return

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val cacheDir = File(context.cacheDir, "recordings").apply { mkdirs() }

        val wantCombined = !dualActive ||
            saveMode == RecordSaveMode.COMBINED_SINGLE_MP4 ||
            saveMode == RecordSaveMode.ALL_THREE_MP4
        val wantSeparate = dualActive &&
            (saveMode == RecordSaveMode.SEPARATE_DUAL_MP4 || saveMode == RecordSaveMode.ALL_THREE_MP4)

        val multiInstance = wantSeparate
        val isMaster = outputFormat == VideoOutputFormat.MP4_CINEMA_MASTER

        // Front camera standalone streams ALWAYS lock to upright vertical (9:16, orientationHint = 0)
        // even when the phone is held horizontally left or right (GL counter-rotates the front image).
        val combinedOrientHint = if (!dualActive && isCamAFront) 0 else orientationHintDegrees
        val pipeAOrientHint = if (isCamAFront) 0 else orientationHintDegrees
        val pipeBOrientHint = if (isCamBFront) 0 else orientationHintDegrees

        // Respect selected resolution across ALL video formats (MP4 Standard, MP4 Master, WebM VP9):
        // - Single / 1-file Combined: full exact selected resolution & FPS (720p30 up to 4K120 & 8K30)
        // - Multi-file (2 or 3 simultaneous encoders): try up to 4K30 (or 1080p60) with safe per-codec fallback
        val combW = if (multiInstance) minOf(quality.width, 2160) else quality.width
        val combH = if (multiInstance) minOf(quality.height, 3840) else quality.height
        val sepW = minOf(quality.width, 2160)
        val sepH = minOf(quality.height, 3840)
        val targetFps = if (multiInstance) minOf(quality.fps, 60) else quality.fps

        val combBitrateMbps = when {
            isMaster && !multiInstance -> maxOf(bitrateMbps, if (quality == VideoQualityPreset.UHD_8K_30) 180 else 150)
            isMaster && multiInstance -> maxOf(bitrateMbps.coerceAtMost(70), 48)
            multiInstance -> bitrateMbps.coerceAtMost(45)
            quality == VideoQualityPreset.UHD_8K_30 -> maxOf(bitrateMbps, 120)
            quality == VideoQualityPreset.UHD_4K_120 -> maxOf(bitrateMbps, 100)
            else -> bitrateMbps
        }
        val sepBitrateMbps = if (isMaster) 48 else bitrateMbps.coerceAtMost(35)

        recordWorkerThread = thread(name = "DualMuxerWorker") {
            // Release VU meter's AudioRecord cleanly before opening the recording AudioRecord!
            // Fixes silent recordings on Samsung, Motorola & Android 10-12 HALs that disallow 2 concurrent AudioRecords.
            val resumeAudioMonitorAfter = stopAudioMeterMonitorAndWait()

            val pipes = mutableListOf<StreamEncoderPipe>()
            var combinedPipe: StreamEncoderPipe? = null
            var pipeA: StreamEncoderPipe? = null
            var pipeB: StreamEncoderPipe? = null
            var audioRecord: AudioRecord? = null
            var nativeAudioEffects: NativeAudioEffectBundle? = null
            var videoDrainThread: Thread? = null
            val keepVideoDraining = AtomicBoolean(true)
            val recStartWallMs = System.currentTimeMillis()

            try {
                if (wantCombined) {
                    val baseName = if (dualActive) {
                        "HDC_${filePrefix}_Combinado_${quality.shortBadge}_$stamp"
                    } else {
                        "HDC_${filePrefix}_${quality.shortBadge}_$stamp"
                    }
                    combinedPipe = StreamEncoderPipe(
                        tag = "COMB",
                        roleLabel = if (dualActive) "Combinado ${quality.shortBadge}" else quality.shortBadge,
                        tempFile = File(cacheDir, "temp_COMB_$stamp.tmp"),
                        baseDisplayName = baseName,
                        width = combW,
                        height = combH,
                        fps = targetFps,
                        bitrateBps = combBitrateMbps * 1_000_000,
                        preferredCodecMime = codecChoice.mimeType,
                        outputFormat = outputFormat,
                        orientationHint = combinedOrientHint
                    ).apply { prepare() }
                    pipes.add(combinedPipe)
                }

                if (wantSeparate) {
                    pipeA = StreamEncoderPipe(
                        tag = "CAMA",
                        roleLabel = "Trasera A",
                        tempFile = File(cacheDir, "temp_A_$stamp.tmp"),
                        baseDisplayName = "HDC_${filePrefix}_TraseraA_${quality.shortBadge}_$stamp",
                        width = sepW,
                        height = sepH,
                        fps = targetFps.coerceAtMost(60),
                        bitrateBps = sepBitrateMbps * 1_000_000,
                        preferredCodecMime = codecChoice.mimeType,
                        outputFormat = outputFormat,
                        orientationHint = pipeAOrientHint
                    ).apply { prepare() }
                    pipes.add(pipeA)

                    try {
                        pipeB = StreamEncoderPipe(
                            tag = "CAMB",
                            roleLabel = if (isCamBFront) "Frontal B (9:16)" else "Óptica B",
                            tempFile = File(cacheDir, "temp_B_$stamp.tmp"),
                            baseDisplayName = "HDC_${filePrefix}_FrontalB_${quality.shortBadge}_$stamp",
                            width = sepW,
                            height = sepH,
                            fps = targetFps.coerceAtMost(60),
                            bitrateBps = sepBitrateMbps * 1_000_000,
                            preferredCodecMime = codecChoice.mimeType,
                            outputFormat = outputFormat,
                            orientationHint = pipeBOrientHint
                        ).apply { prepare() }
                        pipes.add(pipeB)
                    } catch (_: Throwable) {
                        pipeB = null
                    }
                }

                val recordEpochNs = System.nanoTime()

                videoDrainThread = thread(name = "DualVideoDrain") {
                    while (keepVideoDraining.get()) {
                        for (p in pipes) {
                            p.drainVideo(sendEos = false)
                        }
                        try {
                            Thread.sleep(4)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }

                val attachLatch = Object()
                var attached = false
                compositor.attachRecorderSurfaces(
                    combinedSurface = combinedPipe?.inputSurface,
                    combinedW = combinedPipe?.actualWidth ?: combW,
                    combinedH = combinedPipe?.actualHeight ?: combH,
                    surfaceA = pipeA?.inputSurface,
                    surfaceB = pipeB?.inputSurface,
                    separateW = pipeA?.actualWidth ?: sepW,
                    separateH = pipeA?.actualHeight ?: sepH,
                    recordingEpochNs = recordEpochNs,
                    combinedBufferRotDeg = combinedPipe?.bufferRotationDeg ?: 0,
                    sepABufferRotDeg = pipeA?.bufferRotationDeg ?: 0,
                    sepBBufferRotDeg = pipeB?.bufferRotationDeg ?: 0
                ) {
                    synchronized(attachLatch) {
                        attached = true
                        attachLatch.notifyAll()
                    }
                }
                synchronized(attachLatch) {
                    if (!attached) {
                        try { attachLatch.wait(500) } catch (_: Throwable) {}
                    }
                }

                val sampleRate = 48000
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                audioRecord = createBestAudioRecord(sampleRate, minBuf * 2, audioNoiseMode)

                val audioReady = audioRecord?.state == AudioRecord.STATE_INITIALIZED
                val preferFrontMic = isCamAFront || (dualActive && isCamBFront)
                val dspProcessor = if (audioNoiseMode != AudioNoiseReductionMode.OFF) {
                    VoiceIsolationAudioProcessor(sampleRate = sampleRate, mode = audioNoiseMode)
                } else {
                    null
                }
                if (audioReady && audioRecord != null) {
                    nativeAudioEffects = attachNativeAudioEnhancers(audioRecord, audioNoiseMode, preferFrontMic)
                    audioRecord.startRecording()
                }

                val byteBuf = ByteArray(2048)
                val shortSample = ShortArray(1024)
                var totalAudioSamples = 0L

                while (isRecordingFlag.get()) {
                    val samplePtsUs = (totalAudioSamples * 1_000_000L) / sampleRate
                    if (audioReady && audioRecord != null) {
                        val bytesRead = audioRecord.read(byteBuf, 0, byteBuf.size)
                        if (bytesRead > 0) {
                            val samples = if (dspProcessor != null) {
                                dspProcessor.processPcm16BytesInPlace(byteBuf, bytesRead, shortSample)
                            } else {
                                val count = bytesRead / 2
                                for (i in 0 until count) {
                                    val lo = byteBuf[i * 2].toInt() and 0xFF
                                    val hi = byteBuf[i * 2 + 1].toInt()
                                    shortSample[i] = ((hi shl 8) or lo).toShort()
                                }
                                count
                            }
                            onAudioLevelDb(computeDbfs(shortSample, samples))
                            for (p in pipes) {
                                p.feedAudioPcm(byteBuf, bytesRead, samplePtsUs, endOfStream = false)
                            }
                            totalAudioSamples += samples
                        }
                    } else {
                        byteBuf.fill(0)
                        for (p in pipes) {
                            p.feedAudioPcm(byteBuf, byteBuf.size, samplePtsUs, endOfStream = false)
                        }
                        totalAudioSamples += (byteBuf.size / 2)
                        Thread.sleep(21)
                    }
                }

                val endAudioPtsUs = (totalAudioSamples * 1_000_000L) / sampleRate
                val empty = ByteArray(256)
                for (p in pipes) {
                    p.feedAudioPcm(empty, 0, endAudioPtsUs, endOfStream = true)
                }
            } catch (t: Throwable) {
                isRecordingFlag.set(false)
                onRecorderError("Error de grabación: ${t.localizedMessage ?: "Codificador ocupado"}")
            } finally {
                val detachLatch = Object()
                var detached = false
                compositor.detachRecorderSurfaces {
                    synchronized(detachLatch) {
                        detached = true
                        detachLatch.notifyAll()
                    }
                }
                synchronized(detachLatch) {
                    if (!detached) {
                        try { detachLatch.wait(600) } catch (_: Throwable) {}
                    }
                }

                keepVideoDraining.set(false)
                try { videoDrainThread?.join(500) } catch (_: Throwable) {}

                try { nativeAudioEffects?.release() } catch (_: Throwable) {}
                try { audioRecord?.stop() } catch (_: Throwable) {}
                try { audioRecord?.release() } catch (_: Throwable) {}

                val durMs = (System.currentTimeMillis() - recStartWallMs).coerceAtLeast(0L)
                val savedList = mutableListOf<SavedMediaItem>()
                for (p in pipes) {
                    p.stopAndRelease()
                    if (p.tempFile.exists() && p.tempFile.length() > 1024L && p.writtenVideoFrames > 0) {
                        publishVideoToMediaStore(p.tempFile, p.finalDisplayName, p.finalMimeType)?.let { uri ->
                            savedList.add(
                                SavedMediaItem(
                                    uri = uri,
                                    displayName = p.finalDisplayName,
                                    isVideo = true,
                                    roleLabel = p.roleLabel,
                                    formatBadge = p.finalFormatBadge,
                                    durationMs = durMs
                                )
                            )
                        }
                    }
                    try { p.tempFile.delete() } catch (_: Throwable) {}
                }
                if (savedList.isNotEmpty()) {
                    onRecordingSaved(savedList)
                }
                if (resumeAudioMonitorAfter && !isRecordingFlag.get()) {
                    startAudioMeterMonitor()
                }
            }
        }
    }

    fun stopRecording() {
        isRecordingFlag.set(false)
    }

    /**
     * Saves a native high-resolution hardware JPEG captured directly by Camera2 ImageReader.
     * - When no EXIF frame or vertical-portrait front crop is needed, writes lossless hardware JPEG bytes directly.
     * - When watermark frame or horizontal-phone vertical-front portrait crop is needed, applies EXIF orientation,
     *   optional vertical crop, and optional Leica/EXIF frame cleanly.
     */
    fun saveJpegBytes(
        jpegBytes: ByteArray,
        frameMeta: DualGlCompositor.SnapshotMetadata?,
        forceVerticalPortrait: Boolean,
        filePrefix: String = "15TPro"
    ): SavedMediaItem? {
        val wantFrame = frameMeta != null && frameMeta.applyLeicaFrame
        if (!wantFrame && !forceVerticalPortrait) {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "HDC_${filePrefix}_Photo_$stamp.jpg"
            val nowMs = System.currentTimeMillis()
            val nowSec = nowMs / 1000L
            return try {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.DATE_ADDED, nowSec)
                    put(MediaStore.Images.Media.DATE_MODIFIED, nowSec)
                    put(MediaStore.Images.Media.DATE_TAKEN, nowMs)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/HyperDualCam")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { out -> out.write(jpegBytes) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    values.put(MediaStore.Images.Media.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                    resolver.update(uri, values, null, null)
                }
                SavedMediaItem(uri, fileName, isVideo = false, roleLabel = "Foto HD", formatBadge = "JPG", dateAddedSec = nowSec)
            } catch (_: Throwable) {
                null
            }
        }

        return try {
            val orient = try {
                ExifInterface(ByteArrayInputStream(jpegBytes)).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } catch (_: Throwable) {
                ExifInterface.ORIENTATION_NORMAL
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (maxDim / sample > 4096) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(
                jpegBytes,
                0,
                jpegBytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: return null

            val m = Matrix()
            when (orient) {
                ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            }
            var working = if (!m.isIdentity) {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            // If front camera captured while phone was horizontal, center-crop cleanly to upright vertical portrait!
            if (forceVerticalPortrait && working.width > working.height) {
                val targetW = ((working.height.toLong() * working.height.toLong()) / working.width.toLong())
                    .toInt()
                    .coerceIn(2, working.width)
                val xOff = ((working.width - targetW) / 2).coerceAtLeast(0)
                val cropped = Bitmap.createBitmap(working, xOff, 0, targetW, working.height)
                if (cropped !== working) working.recycle()
                working = cropped
            }

            val finalBmp = if (wantFrame && frameMeta != null) {
                compositor.decoratePhotoBitmap(working, frameMeta)
            } else {
                working
            }
            saveSnapshotBitmap(finalBmp, filePrefix)
        } catch (_: Throwable) {
            null
        }
    }

    fun saveSnapshotBitmap(bitmap: Bitmap, filePrefix: String = "15TPro"): SavedMediaItem? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "HDC_${filePrefix}_Photo_$stamp.jpg"
        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L
        return try {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.DATE_ADDED, nowSec)
                put(MediaStore.Images.Media.DATE_MODIFIED, nowSec)
                put(MediaStore.Images.Media.DATE_TAKEN, nowMs)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/HyperDualCam")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                values.put(MediaStore.Images.Media.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                resolver.update(uri, values, null, null)
            }
            SavedMediaItem(uri, fileName, isVideo = false, roleLabel = "Foto", formatBadge = "JPG", dateAddedSec = nowSec)
        } catch (_: Throwable) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Writes a genuine 12/14-bit Adobe DNG RAW photo to DCIM/HyperDualCam using Camera2 DngCreator.
     */
    fun saveRawDngImage(
        characteristics: CameraCharacteristics,
        captureResult: TotalCaptureResult,
        rawImage: Image,
        deviceOrientationDegrees: Int,
        filePrefix: String = "15TPro"
    ): SavedMediaItem? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "HDC_${filePrefix}_RAW_$stamp.dng"
        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L
        var creator: DngCreator? = null
        return try {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
                put(MediaStore.Images.Media.DATE_ADDED, nowSec)
                put(MediaStore.Images.Media.DATE_MODIFIED, nowSec)
                put(MediaStore.Images.Media.DATE_TAKEN, nowMs)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/HyperDualCam")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            creator = DngCreator(characteristics, captureResult)
            val sensorOrient = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val totalRot = (sensorOrient + deviceOrientationDegrees) % 360
            val exifOrient = when (totalRot) {
                90 -> ExifInterface.ORIENTATION_ROTATE_90
                180 -> ExifInterface.ORIENTATION_ROTATE_180
                270 -> ExifInterface.ORIENTATION_ROTATE_270
                else -> ExifInterface.ORIENTATION_NORMAL
            }
            creator.setOrientation(exifOrient)
            resolver.openOutputStream(uri)?.use { out ->
                creator.writeImage(out, rawImage)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                values.put(MediaStore.Images.Media.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                resolver.update(uri, values, null, null)
            }
            SavedMediaItem(uri, fileName, isVideo = false, roleLabel = "RAW DNG", formatBadge = "RAW", dateAddedSec = nowSec)
        } catch (_: Throwable) {
            null
        } finally {
            try { creator?.close() } catch (_: Throwable) {}
            try { rawImage.close() } catch (_: Throwable) {}
        }
    }

    fun queryRecentAppMedia(limit: Int = 24): List<SavedMediaItem> {
        val results = mutableListOf<SavedMediaItem>()
        val resolver = context.contentResolver

        // 1. Videos (MP4 & WebM) in Movies/HyperDualCam
        try {
            val vProj = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DURATION
            )
            val vSel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Video.Media.IS_PENDING} = 0"
            } else {
                "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?"
            }
            val vArgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) arrayOf("%HyperDualCam%") else arrayOf("HDC_%")
            resolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                vProj,
                vSel,
                vArgs,
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val dateCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val durCol = c.getColumnIndex(MediaStore.Video.Media.DURATION)
                var count = 0
                while (c.moveToNext() && count < limit) {
                    val id = c.getLong(idCol)
                    val name = c.getString(nameCol) ?: continue
                    val added = c.getLong(dateCol)
                    val dur = if (durCol >= 0) c.getLong(durCol) else 0L
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    val role = when {
                        name.contains("Combinado", ignoreCase = true) -> "Combinado"
                        name.contains("TraseraA", ignoreCase = true) -> "Trasera A"
                        name.contains("FrontalB", ignoreCase = true) -> "Frontal B"
                        name.contains("8K", ignoreCase = true) -> "Video 8K"
                        name.contains("4K120", ignoreCase = true) -> "Video 4K120"
                        else -> "Video Pro"
                    }
                    val badge = if (name.endsWith(".webm", ignoreCase = true)) "WEBM" else "MP4"
                    results.add(SavedMediaItem(uri, name, isVideo = true, roleLabel = role, formatBadge = badge, durationMs = dur, dateAddedSec = added))
                    count++
                }
            }
        } catch (_: Throwable) {
        }

        // 2. Photos (JPEG & RAW DNG) in DCIM/HyperDualCam
        try {
            val iProj = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.DATE_ADDED
            )
            val iSel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Images.Media.IS_PENDING} = 0"
            } else {
                "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?"
            }
            val iArgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) arrayOf("%HyperDualCam%") else arrayOf("HDC_%")
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                iProj,
                iSel,
                iArgs,
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val dateCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                var count = 0
                while (c.moveToNext() && count < limit) {
                    val id = c.getLong(idCol)
                    val name = c.getString(nameCol) ?: continue
                    val added = c.getLong(dateCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    val isRaw = name.endsWith(".dng", ignoreCase = true)
                    results.add(
                        SavedMediaItem(
                            uri = uri,
                            displayName = name,
                            isVideo = false,
                            roleLabel = if (isRaw) "RAW DNG" else "Foto",
                            formatBadge = if (isRaw) "RAW" else "JPG",
                            dateAddedSec = added
                        )
                    )
                    count++
                }
            }
        } catch (_: Throwable) {
        }

        return results.sortedByDescending { it.dateAddedSec }.take(limit)
    }

    private fun publishVideoToMediaStore(tempFile: File, displayName: String, mimeType: String): Uri? {
        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L
        return try {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                put(MediaStore.Video.Media.DATE_ADDED, nowSec)
                put(MediaStore.Video.Media.DATE_MODIFIED, nowSec)
                put(MediaStore.Video.Media.DATE_TAKEN, nowMs)
                put(MediaStore.Video.Media.SIZE, tempFile.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/HyperDualCam")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(tempFile).use { input ->
                    input.copyTo(out, bufferSize = 65536)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                values.put(MediaStore.Video.Media.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                resolver.update(uri, values, null, null)
            } else {
                MediaScannerConnection.scanFile(context, arrayOf(uri.path), arrayOf(mimeType), null)
            }
            uri
        } catch (_: Throwable) {
            null
        }
    }

    private fun computeDbfs(samples: ShortArray, count: Int): Float {
        if (count <= 0) return -60f
        var sumSq = 0.0
        for (i in 0 until count) {
            val v = samples[i].toDouble() / 32768.0
            sumSq += v * v
        }
        val rms = sqrt(sumSq / count).coerceAtLeast(1e-5)
        return (20.0 * log10(rms)).toFloat().coerceIn(-60f, 0f)
    }
}
