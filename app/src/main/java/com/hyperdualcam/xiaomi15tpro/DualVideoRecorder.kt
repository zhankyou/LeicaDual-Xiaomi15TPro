package com.hyperdualcam.xiaomi15tpro

import android.annotation.SuppressLint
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
        val roleLabel: String = ""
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
            while (true) {
                val outIdx = try {
                    vCodec.dequeueOutputBuffer(info, if (sendEos) 8_000L else 0L)
                } catch (_: Throwable) {
                    break
                }
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!sendEos || ++eosSpin > 14) break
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
                                if (info.presentationTimeUs <= lastVideoPtsUs) {
                                    info.presentationTimeUs = lastVideoPtsUs + 1_000L
                                }
                                lastVideoPtsUs = info.presentationTimeUs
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
                                if (info.presentationTimeUs <= lastAudioPtsUs) {
                                    info.presentationTimeUs = lastAudioPtsUs + 1_000L
                                }
                                lastAudioPtsUs = info.presentationTimeUs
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
        orientationHintDegrees: Int
    ) {
        if (isRecordingFlag.getAndSet(true)) return

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val cacheDir = File(context.cacheDir, "recordings").apply { mkdirs() }

        // Effective recording modes:
        // In single-camera mode, always record 1 full-quality MP4.
        // In dual-camera mode, support: ALL_THREE_MP4 (Combined + CamA + CamB), COMBINED_SINGLE_MP4, or SEPARATE_DUAL_MP4.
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

            try {
                if (wantCombined) {
                    val fileName = if (dualActive) {
                        "HDC_15TPro_Combinado_$stamp.mp4"
                    } else {
                        "HDC_15TPro_Pro_$stamp.mp4"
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
                        finalDisplayName = "HDC_15TPro_TraseraA_$stamp.mp4",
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
                            finalDisplayName = "HDC_15TPro_FrontalB_$stamp.mp4",
                            width = sepW,
                            height = sepH,
                            fps = 30,
                            bitrateBps = sepBitrate,
                            preferredMime = codecChoice.mimeType,
                            orientationHint = orientationHintDegrees
                        ).apply { prepare() }
                        pipes.add(pipeB)
                    } catch (_: Throwable) {
                        // Graceful degradation if hardware encoder runs out of instances
                        pipeB = null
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
                    separateH = pipeA?.actualHeight ?: sepH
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

                val byteBuf = ByteArray(4096)
                val shortSample = ShortArray(2048)

                while (isRecordingFlag.get()) {
                    val ptsUs = System.nanoTime() / 1000L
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
                                p.feedAudioPcm(byteBuf, bytesRead, ptsUs, endOfStream = false)
                            }
                        }
                    } else {
                        byteBuf.fill(0)
                        for (p in pipes) {
                            p.feedAudioPcm(byteBuf, 2048, ptsUs, endOfStream = false)
                        }
                        Thread.sleep(20)
                    }

                    for (p in pipes) {
                        p.drainVideo(sendEos = false)
                    }
                }

                val endPtsUs = System.nanoTime() / 1000L
                val empty = ByteArray(256)
                for (p in pipes) {
                    p.feedAudioPcm(empty, 0, endPtsUs, endOfStream = true)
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

    fun saveSnapshotBitmap(bitmap: Bitmap): SavedMediaItem? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "HDC_15TPro_Leica_$stamp.jpg"
        return try {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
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
                resolver.update(uri, values, null, null)
            }
            SavedMediaItem(uri, fileName, isVideo = false, roleLabel = "Foto Leica")
        } catch (_: Throwable) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    private fun publishVideoToMediaStore(tempFile: File, displayName: String): Uri? {
        return try {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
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
