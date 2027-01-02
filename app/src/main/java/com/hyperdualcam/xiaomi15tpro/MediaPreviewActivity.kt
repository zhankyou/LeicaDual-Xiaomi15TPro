package com.hyperdualcam.xiaomi15tpro

import android.app.Activity
import android.app.RecoverableSecurityException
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
import android.provider.MediaStore
import android.view.Gravity
import android.view.HapticFeedbackConstants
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
 * DualLens Pro v4.0 Built-in Media Previewer:
 * - Organic Gradient Mesh dark cinema backdrop + Glassmorphism / Neumorphism controls
 * - Preview exact MP4 / MASTER / WebM / JPG / RAW DNG captures
 * - Share/Send, Open Externally, and Delete permanently (with confirmation + Android 10–16 Scoped Storage support)
 */
class MediaPreviewActivity : Activity() {

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_IS_VIDEO = "extra_is_video"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_ROLE = "extra_role"
        const val EXTRA_DELETED_URI = "extra_deleted_uri"
        const val RESULT_DELETED = 4041
        private const val REQ_CONFIRM_SYSTEM_DELETE = 4099
    }

    private var videoView: VideoView? = null
    private var currentMediaUri: Uri? = null
    private var deleteConfirmBanner: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val uriStr = intent?.getStringExtra(EXTRA_URI)
        if (uriStr.isNullOrEmpty()) {
            finish()
            return
        }
        val mediaUri = Uri.parse(uriStr)
        currentMediaUri = mediaUri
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
            background = GradientMeshDrawable(cornerRadiusPx = 0f, meshAlpha = 255)
        }

        val metaBadge = TextView(this).apply {
            text = if (isVideo) "Cargando video ($fmtTag)..." else "Foto $fmtTag"
            textSize = 10.5f
            setTextColor(GlassTokens.TEXT_SECONDARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

        // 1. Exact Media Content (VideoView or ImageView) framed cleanly with subtle rounded cinema container
        val contentHolder = FrameLayout(this)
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
                    Toast.makeText(this@MediaPreviewActivity, "Abriendo en reproductor externo...", Toast.LENGTH_SHORT).show()
                    openInExternalApp(mediaUri, mime, title)
                    true
                }
            }
            videoView = vv
            contentHolder.addView(
                vv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
            )

            thread(isDaemon = true) {
                var info = "Video $fmtTag · Movies/HyperDualCam"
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
            contentHolder.addView(
                imgView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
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

        root.addView(
            contentHolder,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                topMargin = dp(104)
                bottomMargin = dp(108)
                leftMargin = dp(8)
                rightMargin = dp(8)
            }
        )
        MotionKit.animateZoomOutAndBlurIn(contentHolder)

        // 2. Top Floating Glassmorphism Header
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(14), dp(8))
            background = NeumorphicGlassDrawable(cornerRadiusPx = dp(22).toFloat(), isCardContainer = true)
        }
        GlassUiHelpers.applyRoundedGlassShadow(topBar, dp(22).toFloat(), dp(8).toFloat())

        val btnBack = TextView(this).apply {
            text = "Volver"
            textSize = 11.5f
            setTextColor(GlassTokens.ACTIVE_PILL_TEXT_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(13), dp(7), dp(13), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(GlassTokens.ACTIVE_PILL_LIGHT)
            }
            setOnClickListener {
                MotionKit.triggerSnapFeedback(it)
                finish()
            }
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

        // 3. Inline Glassmorphism Delete Confirmation Bar (hidden until Delete is tapped)
        val confirmBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(10), dp(10), dp(10))
            background = NeumorphicGlassDrawable(cornerRadiusPx = dp(20).toFloat(), isDanger = true)
        }
        GlassUiHelpers.applyRoundedGlassShadow(confirmBar, dp(20).toFloat(), dp(10).toFloat())
        confirmBar.addView(TextView(this).apply {
            text = "¿Borrar archivo permanentemente?"
            textSize = 11.5f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val btnCancelDel = TextView(this).apply {
            text = "Cancelar"
            textSize = 11f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(11), dp(7), dp(11), dp(7))
            background = NeumorphicGlassDrawable(cornerRadiusPx = dp(12).toFloat())
            setOnClickListener { confirmBar.visibility = View.GONE }
        }
        val btnConfirmDel = TextView(this).apply {
            text = "Sí, Borrar"
            textSize = 11f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(DesignPalette.ACCENT_CRIMSON)
            }
            setOnClickListener {
                MotionKit.triggerSnapFeedback(it)
                confirmBar.visibility = View.GONE
                performDelete(mediaUri)
            }
        }
        confirmBar.addView(btnCancelDel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) })
        confirmBar.addView(btnConfirmDel)
        deleteConfirmBanner = confirmBar
        root.addView(
            confirmBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                bottomMargin = dp(92)
                leftMargin = dp(14)
                rightMargin = dp(14)
            }
        )

        // 4. Bottom Neumorphic + Glassmorphic 3-Action Bar (Enviar · Abrir · Borrar)
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = NeumorphicGlassDrawable(cornerRadiusPx = dp(24).toFloat(), isCardContainer = true)
        }
        GlassUiHelpers.applyRoundedGlassShadow(bottomBar, dp(24).toFloat(), dp(10).toFloat())

        fun makeActionPill(
            label: String,
            iconType: VectorIconType,
            tint: Int,
            primaryLight: Boolean = false,
            danger: Boolean = false,
            onClick: () -> Unit
        ): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = when {
                    primaryLight -> GradientDrawable().apply {
                        cornerRadius = dp(16).toFloat()
                        setColor(GlassTokens.ACTIVE_PILL_LIGHT)
                    }
                    danger -> NeumorphicGlassDrawable(cornerRadiusPx = dp(16).toFloat(), isDanger = true)
                    else -> NeumorphicGlassDrawable(cornerRadiusPx = dp(16).toFloat())
                }
                addView(
                    LiquidVectorIconView(this@MediaPreviewActivity, iconType, tint),
                    LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(6) }
                )
                addView(TextView(this@MediaPreviewActivity).apply {
                    text = label
                    textSize = 11.5f
                    setTextColor(tint)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                })
                setOnClickListener {
                    MotionKit.triggerSnapFeedback(it)
                    onClick()
                }
            }
        }

        val btnShare = makeActionPill("Enviar", VectorIconType.SHARE_SEND, GlassTokens.ACTIVE_PILL_TEXT_DARK, primaryLight = true) {
            try {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, mediaUri)
                    clipData = ClipData.newRawUri(title, mediaUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, "Enviar $title"))
            } catch (_: Throwable) {
                Toast.makeText(this@MediaPreviewActivity, "No se encontró app para compartir", Toast.LENGTH_SHORT).show()
            }
        }

        val btnExternal = makeActionPill("Abrir", VectorIconType.PREVIEW_EYE, GlassTokens.TEXT_PRIMARY) {
            openInExternalApp(mediaUri, mime, title)
        }

        val btnDelete = makeActionPill("Borrar", VectorIconType.TRASH_DELETE, 0xFFFCA5A5.toInt(), danger = true) {
            performHaptic()
            MotionKit.animateMaskReveal(confirmBar, originFromRight = true, durationMs = 200L)
        }

        bottomBar.addView(btnShare, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply { rightMargin = dp(6) })
        bottomBar.addView(btnExternal, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f).apply { rightMargin = dp(6) })
        bottomBar.addView(btnDelete, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f))

        root.addView(
            bottomBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                bottomMargin = dp(24)
                leftMargin = dp(14)
                rightMargin = dp(14)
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

    private fun performDelete(uri: Uri) {
        try { videoView?.stopPlayback() } catch (_: Throwable) {}
        try {
            val rows = contentResolver.delete(uri, null, null)
            if (rows > 0) {
                finishAsDeleted(uri)
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pending = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
                startIntentSenderForResult(pending.intentSender, REQ_CONFIRM_SYSTEM_DELETE, null, 0, 0, 0)
            } else {
                Toast.makeText(this, "No se pudo borrar el archivo", Toast.LENGTH_SHORT).show()
            }
        } catch (sec: SecurityException) {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                    try {
                        val pending = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
                        startIntentSenderForResult(pending.intentSender, REQ_CONFIRM_SYSTEM_DELETE, null, 0, 0, 0)
                    } catch (_: Throwable) {
                        Toast.makeText(this, "Sin permisos para eliminar este archivo", Toast.LENGTH_SHORT).show()
                    }
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sec is RecoverableSecurityException -> {
                    try {
                        startIntentSenderForResult(sec.userAction.actionIntent.intentSender, REQ_CONFIRM_SYSTEM_DELETE, null, 0, 0, 0)
                    } catch (_: Throwable) {
                        Toast.makeText(this, "Sin permisos para eliminar este archivo", Toast.LENGTH_SHORT).show()
                    }
                }
                else -> Toast.makeText(this, "Sin permisos para eliminar este archivo", Toast.LENGTH_SHORT).show()
            }
        } catch (_: Throwable) {
            Toast.makeText(this, "Error al intentar borrar", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CONFIRM_SYSTEM_DELETE && resultCode == RESULT_OK) {
            currentMediaUri?.let { finishAsDeleted(it) }
        }
    }

    private fun finishAsDeleted(uri: Uri) {
        Toast.makeText(this, "Archivo eliminado", Toast.LENGTH_SHORT).show()
        setResult(RESULT_DELETED, Intent().putExtra(EXTRA_DELETED_URI, uri.toString()))
        finish()
    }

    private fun performHaptic() {
        window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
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
