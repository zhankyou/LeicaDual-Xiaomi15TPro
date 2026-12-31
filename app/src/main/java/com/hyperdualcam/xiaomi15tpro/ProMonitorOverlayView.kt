package com.hyperdualcam.xiaomi15tpro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Minimalist Cinema HUD Overlay:
 * - Clean uncluttered viewfinder by default (Grid, Horizon, Histogram, Audio VU are OFF until enabled).
 * - Consolidated 96x52dp Liquid Glass micro-island in top-left when Histogram or Audio VU is enabled.
 * - Precision Leica Tap-to-Focus reticle + interactive vertical EV exposure sun slider.
 * - Subtle 4-corner magnetic anchor guides shown ONLY while dragging PiP.
 * - Fast 90ms Leica photo shutter flash animation.
 */
class ProMonitorOverlayView(context: Context) : View(context) {

    var showGrid: Boolean = false
    var showHorizon: Boolean = false
    var showHistogram: Boolean = false
    var showAudioMeter: Boolean = false
    var showPipSnapGuides: Boolean = false
    var showSuperMoonReticle: Boolean = false
    var showFrontVerticalGuide: Boolean = false

    var topSafeInsetPx: Float = 120f
    var deviceOrientationDegrees: Int = 90
    var horizonRollDeg: Float = 0f
    var audioLevelDb: Float = -60f
    private var histogramBins: IntArray = IntArray(32)

    // Focus reticle + EV sun slider state
    var focusTouchX: Float = -1f
        private set
    var focusTouchY: Float = -1f
        private set
    var isFocusLocked: Boolean = false
    var focusEvNormalized: Float = 0.5f // 0..1 maps to -2.0..+2.0 EV
    private var focusRingTimestamp: Long = 0L

    // Photo capture visual flash
    private var shutterFlashTimestamp: Long = 0L

    private val density = resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(56, 255, 255, 255)
        strokeWidth = 0.9f * density
        style = Paint.Style.STROKE
    }

    private val islandFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(135, 14, 17, 24)
        style = Paint.Style.FILL
    }

    private val islandRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.0f * density
        style = Paint.Style.STROKE
    }

    private val histBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val levelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }

    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GlassTokens.OPTICAL_GOLD
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
    }

    private val focusFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GlassTokens.OPTICAL_GOLD
        style = Paint.Style.FILL
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GlassTokens.OPTICAL_GOLD
        textSize = 9.5f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(85, 255, 255, 255)
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
    }

    private val flashPaint = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val verticalMaskPaint = Paint().apply {
        color = Color.argb(95, 6, 8, 12)
        style = Paint.Style.FILL
    }

    private val tmpRect = RectF()

    fun updateHistogram(bins: IntArray) {
        histogramBins = bins
        if (showHistogram) postInvalidateOnAnimation()
    }

    fun showFocusReticle(x: Float, y: Float, locked: Boolean, currentEv: Float) {
        focusTouchX = x
        focusTouchY = y
        isFocusLocked = locked
        focusEvNormalized = ((currentEv + 2.0f) / 4.0f).coerceIn(0f, 1f)
        focusRingTimestamp = System.currentTimeMillis()
        postInvalidateOnAnimation()
    }

    fun updateFocusEv(currentEv: Float) {
        focusEvNormalized = ((currentEv + 2.0f) / 4.0f).coerceIn(0f, 1f)
        focusRingTimestamp = System.currentTimeMillis()
        postInvalidateOnAnimation()
    }

    fun isFocusReticleVisible(): Boolean {
        if (focusTouchX < 0f) return false
        return isFocusLocked || (System.currentTimeMillis() - focusRingTimestamp) < 2200L
    }

    fun triggerShutterFlash() {
        shutterFlashTimestamp = System.currentTimeMillis()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Optional Rule of Thirds Grid
        if (showGrid) {
            val x1 = w / 3f
            val x2 = 2f * w / 3f
            val y1 = h / 3f
            val y2 = 2f * h / 3f
            canvas.drawLine(x1, 0f, x1, h, gridPaint)
            canvas.drawLine(x2, 0f, x2, h, gridPaint)
            canvas.drawLine(0f, y1, w, y1, gridPaint)
            canvas.drawLine(0f, y2, w, y2, gridPaint)
        }

        // 2. Optional Gyroscopic Horizon Level
        if (showHorizon) {
            val cx = w * 0.5f
            val cy = h * 0.5f
            val radius = 42f * density
            val isLevel = abs(horizonRollDeg) <= 1.3f
            levelPaint.color = if (isLevel) GlassTokens.EMERALD_READY else Color.argb(150, 255, 255, 255)
            val rad = Math.toRadians((-horizonRollDeg).toDouble())
            val dx = (cos(rad) * radius).toFloat()
            val dy = (sin(rad) * radius).toFloat()
            canvas.drawLine(cx - radius * 1.32f, cy, cx - radius * 1.10f, cy, gridPaint)
            canvas.drawLine(cx + radius * 1.10f, cy, cx + radius * 1.32f, cy, gridPaint)
            canvas.drawLine(cx - dx, cy - dy, cx - dx * 0.22f, cy - dy * 0.22f, levelPaint)
            canvas.drawLine(cx + dx * 0.22f, cy + dy * 0.22f, cx + dx, cy + dy, levelPaint)
        }

        // 3. Consolidated Liquid Glass Monitor Micro-Island (96x52dp, top-left, ONLY when user enables it)
        if (showHistogram || showAudioMeter) {
            val left = 14f * density
            val top = topSafeInsetPx + 62f * density
            val iw = 96f * density
            val ih = if (showHistogram && showAudioMeter) 52f * density else if (showHistogram) 40f * density else 20f * density
            tmpRect.set(left, top, left + iw, top + ih)
            canvas.drawRoundRect(tmpRect, 12f * density, 12f * density, islandFillPaint)
            islandRimPaint.shader = LinearGradient(
                left, top, left, top + ih,
                intArrayOf(0x88FFFFFF.toInt(), 0x22FFFFFF, 0x44FFFFFF),
                floatArrayOf(0f, 0.4f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(tmpRect, 12f * density, 12f * density, islandRimPaint)

            if (showHistogram) {
                val bins = histogramBins
                val maxVal = (bins.maxOrNull() ?: 1).coerceAtLeast(1)
                val innerW = iw - 12f * density
                val innerH = 26f * density
                val barW = innerW / bins.size.toFloat()
                val baseY = top + 34f * density
                for (i in bins.indices) {
                    val norm = (bins[i].toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                    val bh = (norm * innerH).coerceAtLeast(1.2f * density)
                    val bx = left + 6f * density + i * barW
                    histBarPaint.color = if (i >= 29) GlassTokens.LEICA_RED else Color.argb(215, 238, 241, 248)
                    canvas.drawRect(bx, baseY - bh, bx + barW * 0.80f, baseY, histBarPaint)
                }
            }

            if (showAudioMeter) {
                val vuTop = if (showHistogram) top + 40f * density else top + 7f * density
                val vuH = 5.5f * density
                val segments = 14
                val normDb = ((audioLevelDb + 60f) / 60f).coerceIn(0f, 1f)
                val lit = (normDb * segments).toInt()
                val segAreaW = iw - 12f * density
                val segW = segAreaW / segments
                for (s in 0 until segments) {
                    histBarPaint.color = when {
                        s >= lit -> Color.argb(48, 255, 255, 255)
                        s >= 12 -> GlassTokens.LEICA_RED
                        s >= 9 -> GlassTokens.OPTICAL_GOLD
                        else -> GlassTokens.EMERALD_READY
                    }
                    val sx = left + 6f * density + s * segW
                    canvas.drawRoundRect(
                        RectF(sx, vuTop, sx + segW * 0.74f, vuTop + vuH),
                        1.5f * density, 1.5f * density, histBarPaint
                    )
                }
            }
        }

        // 4. Super Moon precision optical targeting reticle (only in Super Moon mode)
        if (showSuperMoonReticle) {
            val cx = w * 0.5f
            val cy = h * 0.44f
            val moonR = 54f * density
            guidePaint.color = Color.argb(140, 245, 196, 81)
            canvas.drawCircle(cx, cy, moonR, guidePaint)
            val tick = 10f * density
            canvas.drawLine(cx - moonR - tick, cy, cx - moonR + tick * 0.5f, cy, guidePaint)
            canvas.drawLine(cx + moonR - tick * 0.5f, cy, cx + moonR + tick, cy, guidePaint)
            canvas.drawLine(cx, cy - moonR - tick, cx, cy - moonR + tick * 0.5f, guidePaint)
            canvas.drawLine(cx, cy + moonR - tick * 0.5f, cx, cy + moonR + tick, guidePaint)
            labelPaint.color = GlassTokens.OPTICAL_GOLD
            canvas.drawText("SÚPER LUNA · ∞ · OIS", cx, cy + moonR + 18f * density, labelPaint)
            guidePaint.color = Color.argb(85, 255, 255, 255)
        }

        // 4b. Vertical 9:16 crop guide when holding the phone horizontally in Single Front mode
        // (reminds user that front camera always records upright vertical 9:16 regardless of left/right tilt)
        if (showFrontVerticalGuide && (deviceOrientationDegrees == 0 || deviceOrientationDegrees == 180)) {
            // On a portrait canvas held horizontally, physical vertical is X (w) and physical horizontal is Y (h).
            // A 9:16 vertical crop takes full physical height (w) and width = w * (9/16) centered along Y!
            val cropSpanY = (w * (9f / 16f)).coerceAtMost(h * 0.86f)
            val topY = (h - cropSpanY) * 0.5f
            val botY = topY + cropSpanY
            canvas.drawRect(0f, 0f, w, topY, verticalMaskPaint)
            canvas.drawRect(0f, botY, w, h, verticalMaskPaint)
            guidePaint.color = Color.argb(175, 245, 196, 81)
            canvas.drawLine(0f, topY, w, topY, guidePaint)
            canvas.drawLine(0f, botY, w, botY, guidePaint)
            guidePaint.color = Color.argb(85, 255, 255, 255)
        }

        // 5. Subtle free-placement center crosshair ONLY while dragging PiP freely anywhere on screen
        if (showPipSnapGuides) {
            canvas.drawLine(w * 0.5f, topSafeInsetPx + 60f * density, w * 0.5f, h - 180f * density, guidePaint)
            canvas.drawLine(24f * density, h * 0.5f, w - 24f * density, h * 0.5f, guidePaint)
        }

        // 5. Precision Leica Tap-to-Focus Reticle + Vertical EV Sun Bar
        val elapsedFocus = System.currentTimeMillis() - focusRingTimestamp
        if (focusTouchX >= 0f && (isFocusLocked || elapsedFocus < 2200L)) {
            val alpha = when {
                isFocusLocked -> 240
                elapsedFocus < 1650L -> 245
                else -> ((2200L - elapsedFocus) * 245 / 550L).toInt().coerceIn(0, 245)
            }
            val scaleIn = (elapsedFocus.coerceAtMost(180L) / 180f)
            val boxHalf = (29f - scaleIn * 6f) * density

            focusPaint.alpha = alpha
            focusFillPaint.alpha = alpha
            labelPaint.alpha = alpha

            tmpRect.set(
                focusTouchX - boxHalf,
                focusTouchY - boxHalf,
                focusTouchX + boxHalf,
                focusTouchY + boxHalf
            )
            canvas.drawRoundRect(tmpRect, 5f * density, 5f * density, focusPaint)

            // 4 cardinal Leica reticle ticks
            val tickLen = 5.5f * density
            canvas.drawLine(focusTouchX - boxHalf, focusTouchY, focusTouchX - boxHalf + tickLen, focusTouchY, focusPaint)
            canvas.drawLine(focusTouchX + boxHalf - tickLen, focusTouchY, focusTouchX + boxHalf, focusTouchY, focusPaint)
            canvas.drawLine(focusTouchX, focusTouchY - boxHalf, focusTouchX, focusTouchY - boxHalf + tickLen, focusPaint)
            canvas.drawLine(focusTouchX, focusTouchY + boxHalf - tickLen, focusTouchX, focusTouchY + boxHalf, focusPaint)

            canvas.drawText(
                if (isFocusLocked) "AE/AF LOCK" else "AF",
                focusTouchX,
                focusTouchY - boxHalf - 5f * density,
                labelPaint
            )

            // Vertical EV Exposure Sun Slider beside reticle
            val evX = if (focusTouchX > w * 0.78f) focusTouchX - boxHalf - 20f * density else focusTouchX + boxHalf + 20f * density
            val evHalfH = 36f * density
            val sunY = focusTouchY + (0.5f - focusEvNormalized) * (evHalfH * 2f)
            val lineTop = focusTouchY - evHalfH
            val lineBot = focusTouchY + evHalfH

            focusPaint.strokeWidth = 1.1f * density
            if (sunY - 8f * density > lineTop) {
                canvas.drawLine(evX, lineTop, evX, sunY - 8f * density, focusPaint)
            }
            if (sunY + 8f * density < lineBot) {
                canvas.drawLine(evX, sunY + 8f * density, evX, lineBot, focusPaint)
            }
            focusPaint.strokeWidth = 1.5f * density
            canvas.drawCircle(evX, sunY, 4.2f * density, focusFillPaint)

            if (!isFocusLocked) {
                postInvalidateDelayed(28)
            }
        }

        // 6. Fast 90ms Leica photo shutter flash
        val flashAge = System.currentTimeMillis() - shutterFlashTimestamp
        if (shutterFlashTimestamp > 0L && flashAge < 95L) {
            val fAlpha = ((95L - flashAge) * 160 / 95L).toInt().coerceIn(0, 160)
            flashPaint.alpha = fAlpha
            canvas.drawRect(0f, 0f, w, h, flashPaint)
            postInvalidateOnAnimation()
        }
    }
}
