package com.hyperdualcam.xiaomi15tpro

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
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

    data class SavedMediaItem(
        val uri: Uri,
        val displayName: String,
        val isVideo: Boolean,
        val roleLabel: String = "",
        val dateAddedSec: Long = System.currentTimeMillis() / 1000L
    )

    private class StreamEncoderPipe(
        val tag: String,
        val roleLabel: String,
        val tempFile: File,
        val finalDisplayName: String,
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrateBps: Int,
        val preferredMime: String,
        val orientationHint: Int
    ) {
        var videoCodec: MediaCodec? = null
        var audioCodec: MediaCodec? = null
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var actualWidth: Int = width
        var actualHeight: Int = height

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
            val vCodecAndFormat = createVideoEncoderWithFallback(width, height, fps, bitrateBps, preferredMime)
            videoCodec = vCodecAndFormat.first
            inputSurface = videoCodec!!.createInputSurface()
            videoCodec!!.start()

            val aFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48000, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val aCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            aCodec.configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            aCodec.start()
            audioCodec = aCodec

            val m = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            m.setOrientationHint(orientationHint)
            muxer = m
        }

        private fun createVideoEncoderWithFallback(
            w: Int,
            h: Int,
            fps: Int,
            bitrate: Int,
            mime: String
        ): Pair<MediaCodec, MediaFormat> {
            data class EncCandidate(val mime: String, val w: Int, val h: Int, val bitrate: Int, val fps: Int)
            val candidates = listOf(
                EncCandidate(mime, w, h, bitrate, fps),
                EncCandidate(MediaFormat.MIMETYPE_VIDEO_AVC, w, h, bitrate.coerceAtMost(30_000_000), 30),
                EncCandidate(MediaFormat.MIMETYPE_VIDEO_AVC, 1080, 1920, 20_000_000, 30),
                EncCandidate(MediaFormat.MIMETYPE_VIDEO_AVC, 720, 1280, 10_000_000, 30)
            )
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
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                        // CRITICAL for MediaTek MT6991 / HEVC: disable B-frame reordering so PTS stays strictly 1.0x real-time
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                        }
                    }
                    codec = MediaCodec.createEncoderByType(cand.mime)
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    actualWidth = cand.w
                    actualHeight = cand.h
                    return codec to format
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
            val minStepUs = (1_000_000L / fps.coerceAtLeast(30)).coerceAtLeast(16_667L)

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
                                    // Wait for first clean IDR keyframe after muxer starts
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
                                        // Guard monotonicity without crushing timestamps to 1ms bursts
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
                                    normalizedPts = lastAudioPtsUs + 21_333L // exact 1024-sample AAC frame @ 48kHz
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
                // Request immediate IDR sync frame right as muxer opens so clip starts instantly at t=0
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
    private var monitorThread: Thread? = null
    private var recordWorkerThread: Thread? = null

    val isRecording: Boolean
        get() = isRecordingFlag.get()

    @SuppressLint("MissingPermission")
    fun startAudioMeterMonitor() {
        if (isAudioMonitoring.getAndSet(true)) return
        monitorThread = thread(name = "AudioVuMonitor", isDaemon = true) {
            val sampleRate = 48000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            var audioRecord: AudioRecord? = null
            try {
                audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.CAMCORDER,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (audioRecord.state == AudioRecord.STATE_INITIALIZED) {
                    audioRecord.startRecording()
                    val shortBuf = ShortArray(1024)
                    while (isAudioMonitoring.get()) {
                        if (isRecordingFlag.get()) {
                            Thread.sleep(120)
                            continue
                        }
                        val read = audioRecord.read(shortBuf, 0, shortBuf.size)
                        if (read > 0) {
                            onAudioLevelDb(computeDbfs(shortBuf, read))
                        } else {
                            Thread.sleep(50)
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

    fun stopAudioMeterMonitor() {
        isAudioMonitoring.set(false)
        monitorThread = null
    }

    @SuppressLint("MissingPermission")
    fun startRecording(
        saveMode: RecordSaveMode,
        dualActive: Boolean,
        quality: VideoQualityPreset,
        codecChoice: VideoCodecChoice,
        bitrateMbps: Int,
        orientationHintDegrees: Int,
        filePrefix: String = "15TPro"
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
        val combW = if (multiInstance) minOf(quality.width, 1080) else quality.width
        val combH = if (multiInstance) minOf(quality.height, 1920) else quality.height
        val sepW = minOf(quality.width, 1080)
        val sepH = minOf(quality.height, 1920)
        val fps = if (multiInstance) 30 else quality.fps
        val combBitrate = (if (multiInstance) bitrateMbps.coerceAtMost(28) else bitrateMbps) * 1_000_000
        val sepBitrate = bitrateMbps.coerceAtMost(24) * 1_000_000

        recordWorkerThread = thread(name = "DualMuxerWorker") {
            val pipes = mutableListOf<StreamEncoderPipe>()
            var combinedPipe: StreamEncoderPipe? = null
            var pipeA: StreamEncoderPipe? = null
            var pipeB: StreamEncoderPipe? = null
            var audioRecord: AudioRecord? = null
            var videoDrainThread: Thread? = null
            val keepVideoDraining = AtomicBoolean(true)

            try {
                if (wantCombined) {
                    val fileName = if (dualActive) {
                        "HDC_${filePrefix}_Combinado_$stamp.mp4"
                    } else {
                        "HDC_${filePrefix}_Pro_$stamp.mp4"
                    }
                    combinedPipe = StreamEncoderPipe(
                        tag = "COMB",
                        roleLabel = if (dualActive) "Combinado" else "Pro",
                        tempFile = File(cacheDir, "temp_COMB_$stamp.mp4"),
                        finalDisplayName = fileName,
                        width = combW,
                        height = combH,
                        fps = fps,
                        bitrateBps = combBitrate,
                        preferredMime = codecChoice.mimeType,
                        orientationHint = orientationHintDegrees
                    ).apply { prepare() }
                    pipes.add(combinedPipe)
                }

                if (wantSeparate) {
                    pipeA = StreamEncoderPipe(
                        tag = "CAMA",
                        roleLabel = "Trasera A",
                        tempFile = File(cacheDir, "temp_A_$stamp.mp4"),
                        finalDisplayName = "HDC_${filePrefix}_TraseraA_$stamp.mp4",
                        width = sepW,
                        height = sepH,
                        fps = 30,
                        bitrateBps = sepBitrate,
                        preferredMime = codecChoice.mimeType,
                        orientationHint = orientationHintDegrees
                    ).apply { prepare() }
                    pipes.add(pipeA)

                    try {
                        pipeB = StreamEncoderPipe(
                            tag = "CAMB",
                            roleLabel = "Frontal B",
                            tempFile = File(cacheDir, "temp_B_$stamp.mp4"),
                            finalDisplayName = "HDC_${filePrefix}_FrontalB_$stamp.mp4",
                            width = sepW,
                            height = sepH,
                            fps = 30,
                            bitrateBps = sepBitrate,
                            preferredMime = codecChoice.mimeType,
                            orientationHint = orientationHintDegrees
                        ).apply { prepare() }
                        pipes.add(pipeB)
                    } catch (_: Throwable) {
                        pipeB = null
                    }
                }

                // Shared 0-based epoch for rock-solid 1.00x A/V synchronization across all MP4 pipes
                val recordEpochNs = System.nanoTime()

                // Dedicated non-blocking video drain thread (decoupled from AudioRecord.read() 43ms blocks!)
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
                    recordingEpochNs = recordEpochNs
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

                audioRecord = try {
                    AudioRecord(
                        MediaRecorder.AudioSource.CAMCORDER,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2
                    )
                } catch (_: Throwable) {
                    null
                }

                val audioReady = audioRecord?.state == AudioRecord.STATE_INITIALIZED
                if (audioReady) {
                    audioRecord?.startRecording()
                }

                val byteBuf = ByteArray(2048) // ~21.3ms chunks for snappy A/V sync
                val shortSample = ShortArray(1024)
                var totalAudioSamples = 0L

                while (isRecordingFlag.get()) {
                    val samplePtsUs = (totalAudioSamples * 1_000_000L) / sampleRate
                    if (audioReady && audioRecord != null) {
                        val bytesRead = audioRecord.read(byteBuf, 0, byteBuf.size)
                        if (bytesRead > 0) {
                            val samples = bytesRead / 2
                            for (i in 0 until samples) {
                                val lo = byteBuf[i * 2].toInt() and 0xFF
                                val hi = byteBuf[i * 2 + 1].toInt()
                                shortSample[i] = ((hi shl 8) or lo).toShort()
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

                try { audioRecord?.stop() } catch (_: Throwable) {}
                try { audioRecord?.release() } catch (_: Throwable) {}

                val savedList = mutableListOf<SavedMediaItem>()
                for (p in pipes) {
                    p.stopAndRelease()
                    if (p.tempFile.exists() && p.tempFile.length() > 1024L && p.writtenVideoFrames > 0) {
                        publishVideoToMediaStore(p.tempFile, p.finalDisplayName)?.let { uri ->
                            savedList.add(SavedMediaItem(uri, p.finalDisplayName, isVideo = true, roleLabel = p.roleLabel))
                        }
                    }
                    try { p.tempFile.delete() } catch (_: Throwable) {}
                }
                if (savedList.isNotEmpty()) {
                    onRecordingSaved(savedList)
                }
            }
        }
    }

    fun stopRecording() {
        isRecordingFlag.set(false)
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
            SavedMediaItem(uri, fileName, isVideo = false, roleLabel = "Foto", dateAddedSec = nowSec)
        } catch (_: Throwable) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Queries MediaStore for this app's own saved recordings and photos inside HyperDualCam folders
     * so Quick Gallery always opens the exact saved files even across restarts.
     */
    fun queryRecentAppMedia(limit: Int = 20): List<SavedMediaItem> {
        val results = mutableListOf<SavedMediaItem>()
        val resolver = context.contentResolver

        // 1. Videos in Movies/HyperDualCam
        try {
            val vProj = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DATE_ADDED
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
                var count = 0
                while (c.moveToNext() && count < limit) {
                    val id = c.getLong(idCol)
                    val name = c.getString(nameCol) ?: continue
                    val added = c.getLong(dateCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    val role = when {
                        name.contains("Combinado", ignoreCase = true) -> "Combinado"
                        name.contains("TraseraA", ignoreCase = true) || name.contains("CamA", ignoreCase = true) -> "Trasera A"
                        name.contains("FrontalB", ignoreCase = true) || name.contains("CamB", ignoreCase = true) -> "Frontal B"
                        else -> "Video Pro"
                    }
                    results.add(SavedMediaItem(uri, name, isVideo = true, roleLabel = role, dateAddedSec = added))
                    count++
                }
            }
        } catch (_: Throwable) {
        }

        // 2. Photos in DCIM/HyperDualCam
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
                    results.add(SavedMediaItem(uri, name, isVideo = false, roleLabel = "Foto", dateAddedSec = added))
                    count++
                }
            }
        } catch (_: Throwable) {
        }

        return results.sortedByDescending { it.dateAddedSec }.take(limit)
    }

    private fun publishVideoToMediaStore(tempFile: File, displayName: String): Uri? {
        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L
        return try {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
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
                MediaScannerConnection.scanFile(context, arrayOf(uri.path), arrayOf("video/mp4"), null)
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
