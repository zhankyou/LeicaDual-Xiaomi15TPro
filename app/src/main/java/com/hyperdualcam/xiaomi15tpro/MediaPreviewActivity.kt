package com.hyperdualcam.xiaomi15tpro

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Built-in pure Android SDK Liquid Glass Media Viewer.
 * Opens the EXACT recorded MP4 video or captured Leica JPEG directly by its MediaStore URI,
 * bypassing HyperOS/OEM Gallery ACTION_VIEW routing bugs where the wrong screen or last photo opens.
 */
class MediaPreviewActivity : Activity() {

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_IS_VIDEO = "extra_is_video"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_ROLE = "extra_role"
    }

    private var videoView: VideoView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val uriStr = intent?.getStringExtra(EXTRA_URI)
        if (uriStr.isNullOrEmpty()) {
            finish()
            return
        }
        val mediaUri = Uri.parse(uriStr)
        val isVideo = intent.getBooleanExtra(EXTRA_IS_VIDEO, true)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Captura"
        val role = intent.getStringExtra(EXTRA_ROLE) ?: ""
        val isWebm = title.endsWith(".webm", ignoreCase = true)
        val isRawDng = title.endsWith(".dng", ignoreCase = true)
        val mime = when {
            isVideo && isWebm -> "video/webm"
            isVideo -> "video/mp4"
            isRawDng -> "image/x-adobe-dng"
            else -> "image/jpeg"
        }
        val fmtTag = when {
            isVideo && isWebm -> "WEBM VP9"
            isVideo -> "MP4"
            isRawDng -> "RAW DNG"
            else -> "JPEG"
        }

        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val root = FrameLayout(this).apply {
            setBackgroundColor(0xFF07090E.toInt())
        }

        val metaBadge = TextView(this).apply {
            text = if (isVideo) "Cargando video ($fmtTag)..." else "Foto $fmtTag"
            textSize = 10.5f
            setTextColor(GlassTokens.TEXT_SECONDARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

        // 1. Exact Media Content (VideoView or ImageView)
        if (isVideo) {
            val vv = VideoView(this).apply {
                setVideoURI(mediaUri)
                val mc = MediaController(this@MediaPreviewActivity)
                mc.setAnchorView(this)
                setMediaController(mc)
                setOnPreparedListener { mp ->
                    mp.isLooping = true
                    start()
                }
                setOnErrorListener { _, _, _ ->
                    Toast.makeText(this@MediaPreviewActivity, "No se pudo reproducir internamente, abriendo en reproductor externo...", Toast.LENGTH_SHORT).show()
                    openInExternalApp(mediaUri, mime, title)
                    true
                }
            }
            videoView = vv
            root.addView(
                vv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                ).apply {
                    topMargin = dp(96)
                    bottomMargin = dp(96)
                }
            )

            // Inspect real duration & resolution asynchronously
            thread(isDaemon = true) {
                var info = "Video $fmtTag · Películas/HyperDualCam"
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(this, mediaUri)
                    val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val fpsMeta = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                    val secs = durMs / 1000L
                    val durTxt = "%02d:%02d".format(secs / 60, secs % 60)
                    val fpsTxt = fpsMeta?.toFloatOrNull()?.let { " · ${it.roundToInt()}fps" } ?: ""
                    info = if (w > 0 && h > 0) "${w}×${h}$fpsTxt  ·  $durTxt  ·  $fmtTag" else "Duración $durTxt  ·  $fmtTag"
                } catch (_: Throwable) {
                } finally {
                    try { mmr.release() } catch (_: Throwable) {}
                }
                runOnUiThread { metaBadge.text = info }
            }
        } else {
            val imgView = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            root.addView(
                imgView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                ).apply {
                    topMargin = dp(92)
                    bottomMargin = dp(92)
                }
            )
            thread(isDaemon = true) {
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(mediaUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                    var sample = 1
                    while (maxDim / sample > 2400) sample *= 2
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val bmp = contentResolver.openInputStream(mediaUri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                    runOnUiThread {
                        if (bmp != null) {
                            imgView.setImageBitmap(bmp)
                            metaBadge.text = "${bounds.outWidth}×${bounds.outHeight}  ·  $fmtTag"
                        } else {
                            metaBadge.text = if (isRawDng) "Archivo RAW DNG listo para Lightroom / Snapseed" else "No se pudo decodificar la imagen"
                        }
                    }
                } catch (_: Throwable) {
                    runOnUiThread { metaBadge.text = if (isRawDng) "Archivo RAW DNG guardado en DCIM/HyperDualCam" else "Error cargando imagen" }
                }
            }
        }

        // 2. Top Floating Liquid Glass Header
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(14), dp(8))
            background = LiquidGlassDrawable(
                cornerRadiusPx = dp(22).toFloat(),
                glBackdropBacked = { false },
                isSheetSurface = true
            )
        }
        val btnBack = TextView(this).apply {
            text = "Volver"
            textSize = 12f
            setTextColor(GlassTokens.ACTIVE_PILL_TEXT_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(GlassTokens.ACTIVE_PILL_LIGHT)
            }
            setOnClickListener { finish() }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        titleCol.addView(TextView(this).apply {
            text = if (role.isNotEmpty()) "$role · $title" else title
            textSize = 12f
            maxLines = 1
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        titleCol.addView(metaBadge)

        topBar.addView(btnBack)
        topBar.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            ).apply {
                topMargin = dp(42)
                leftMargin = dp(12)
                rightMargin = dp(12)
            }
        )

        // 3. Bottom Action Capsule (Share + Open in External Player/Gallery)
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = LiquidGlassDrawable(
                cornerRadiusPx = dp(24).toFloat(),
                glBackdropBacked = { false },
                isSheetSurface = true
            )
        }
        val btnShare = TextView(this).apply {
            text = "Compartir"
            gravity = Gravity.CENTER
            textSize = 12f
            setTextColor(GlassTokens.ACTIVE_PILL_TEXT_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(GlassTokens.ACTIVE_PILL_LIGHT)
            }
            setOnClickListener {
                try {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        putExtra(Intent.EXTRA_STREAM, mediaUri)
                        clipData = ClipData.newRawUri(title, mediaUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Compartir $title"))
                } catch (_: Throwable) {
                    Toast.makeText(this@MediaPreviewActivity, "No se encontró app para compartir", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val btnExternal = TextView(this).apply {
            text = "Reproductor Externo"
            gravity = Gravity.CENTER
            textSize = 12f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(GlassTokens.SUBTLE_PILL_FILL)
                setStroke(dp(1), GlassTokens.SUBTLE_PILL_STROKE)
            }
            setOnClickListener { openInExternalApp(mediaUri, mime, title) }
        }
        bottomBar.addView(btnShare, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        bottomBar.addView(btnExternal, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(
            bottomBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                bottomMargin = dp(24)
                leftMargin = dp(16)
                rightMargin = dp(16)
            }
        )

        setContentView(root)
        window.decorView.post {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    window.insetsController?.let { c ->
                        c.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                        c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun openInExternalApp(uri: Uri, mime: String, title: String) {
        try {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndTypeAndNormalize(uri, mime)
                clipData = ClipData.newRawUri(title, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(Intent.createChooser(viewIntent, title))
        } catch (_: Throwable) {
            Toast.makeText(this, "Archivo guardado en HyperDualCam", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPause() {
        try { videoView?.pause() } catch (_: Throwable) {}
        super.onPause()
    }
}
