package com.hyperdualcam.xiaomi15tpro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class ProMonitorOverlayView(context: Context) : View(context) {

    var showGrid: Boolean = true
    var showHorizon: Boolean = true
    var showHistogram: Boolean = true
    var showAudioMeter: Boolean = true

    var horizonRollDeg: Float = 0f
    var audioLevelDb: Float = -60f
    private var histogramBins: IntArray = IntArray(32)

    private var focusTouchX: Float = -1f
    private var focusTouchY: Float = -1f
    private var focusRingTimestamp: Long = 0L

    var statusPillText: String = "INICIANDO CÁMARAS..."
    var isDualLive: Boolean = false
    var isRecording: Boolean = false
    var recordingElapsedSec: Int = 0
    var activeMetaText: String = "23mm f/1.62 · H.265 50Mbps"

    private val density = resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(68, 255, 255, 255)
        strokeWidth = 1.1f * density
        style = Paint.Style.STROKE
    }

    private val panelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(145, 12, 13, 16)
        style = Paint.Style.FILL
    }

    private val panelStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(65, 255, 255, 255)
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }

    private val histBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 238, 241, 246)
        style = Paint.Style.FILL
    }

    private val levelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2.0f * density
        style = Paint.Style.STROKE
    }

    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5C451")
        strokeWidth = 1.8f * density
        style = Paint.Style.STROKE
    }

    private val textMonoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 10.5f * density
        typeface = Typeface.create("monospace", Typeface.BOLD)
    }

    private val recDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2001A")
        style = Paint.Style.FILL
    }

    private val meterSegPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val tmpRect = RectF()

    fun updateHistogram(bins: IntArray) {
        histogramBins = bins
        postInvalidateOnAnimation()
    }

    fun showFocusReticle(x: Float, y: Float) {
        focusTouchX = x
        focusTouchY = y
        focusRingTimestamp = System.currentTimeMillis()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Rule of thirds grid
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

        // 2. Gyroscopic electronic horizon level
        if (showHorizon) {
            val cx = w * 0.5f
            val cy = h * 0.5f
            val radius = 46f * density
            val isLevel = abs(horizonRollDeg) <= 1.3f
            levelPaint.color = if (isLevel) {
                Color.parseColor("#34D399")
            } else {
                Color.argb(150, 255, 255, 255)
            }
            val rad = Math.toRadians((-horizonRollDeg).toDouble())
            val dx = (cos(rad) * radius).toFloat()
            val dy = (sin(rad) * radius).toFloat()
            // Outer reference ticks
            canvas.drawLine(cx - radius * 1.35f, cy, cx - radius * 1.12f, cy, gridPaint)
            canvas.drawLine(cx + radius * 1.12f, cy, cx + radius * 1.35f, cy, gridPaint)
            // Tilted horizon bar with center gap
            canvas.drawLine(cx - dx, cy - dy, cx - dx * 0.22f, cy - dy * 0.22f, levelPaint)
            canvas.drawLine(cx + dx * 0.22f, cy + dy * 0.22f, cx + dx, cy + dy, levelPaint)
            canvas.drawCircle(cx, cy, 2.5f * density, levelPaint)
        }

        // 3. Top-left HUD status badge + REC timer
        val topMargin = 104f * density
        val leftPad = 14f * density
        val badgeText = if (isRecording) {
            val mins = recordingElapsedSec / 60
            val secs = recordingElapsedSec % 60
            "REC %02d:%02d  ·  %s".format(mins, secs, activeMetaText)
        } else {
            "$statusPillText  ·  $activeMetaText"
        }
        val textW = textMonoPaint.measureText(badgeText)
        val pillW = (textW + 30f * density).coerceAtMost(w - 28f * density)
        val pillH = 26f * density
        tmpRect.set(leftPad, topMargin, leftPad + pillW, topMargin + pillH)
        canvas.drawRoundRect(tmpRect, 13f * density, 13f * density, panelBgPaint)
        canvas.drawRoundRect(tmpRect, 13f * density, 13f * density, panelStrokePaint)

        val dotX = leftPad + 11f * density
        val dotY = topMargin + pillH * 0.5f
        if (isRecording) {
            if ((System.currentTimeMillis() / 450L) % 2L == 0L) {
                recDotPaint.color = Color.parseColor("#E2001A")
                canvas.drawCircle(dotX, dotY, 4.4f * density, recDotPaint)
            }
        } else {
            recDotPaint.color = if (isDualLive) Color.parseColor("#34D399") else Color.parseColor("#F5C451")
            canvas.drawCircle(dotX, dotY, 4.0f * density, recDotPaint)
        }
        canvas.drawText(badgeText, leftPad + 21f * density, topMargin + pillH * 0.67f, textMonoPaint)

        // 4. Live Luma Histogram widget
        var nextY = topMargin + pillH + 8f * density
        if (showHistogram) {
            val hw = 108f * density
            val hh = 44f * density
            tmpRect.set(leftPad, nextY, leftPad + hw, nextY + hh)
            canvas.drawRoundRect(tmpRect, 8f * density, 8f * density, panelBgPaint)
            canvas.drawRoundRect(tmpRect, 8f * density, 8f * density, panelStrokePaint)

            val bins = histogramBins
            val maxVal = (bins.maxOrNull() ?: 1).coerceAtLeast(1)
            val innerW = hw - 12f * density
            val innerH = hh - 14f * density
            val barW = innerW / bins.size.toFloat()
            val baseLine = nextY + hh - 5f * density

            for (i in bins.indices) {
                val norm = (bins[i].toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                val bh = (norm * innerH).coerceAtLeast(1.2f * density)
                val bx = leftPad + 6f * density + i * barW
                histBarPaint.color = if (i >= 29) {
                    Color.parseColor("#E2001A")
                } else {
                    Color.argb(210, 235, 238, 245)
                }
                canvas.drawRect(bx, baseLine - bh, bx + barW * 0.82f, baseLine, histBarPaint)
            }
            nextY += hh + 8f * density
        }

        // 5. Live Audio dBFS VU Meter
        if (showAudioMeter) {
            val mw = 108f * density
            val mh = 20f * density
            tmpRect.set(leftPad, nextY, leftPad + mw, nextY + mh)
            canvas.drawRoundRect(tmpRect, 6f * density, 6f * density, panelBgPaint)
            canvas.drawRoundRect(tmpRect, 6f * density, 6f * density, panelStrokePaint)

            val segments = 16
            val normDb = ((audioLevelDb + 60f) / 60f).coerceIn(0f, 1f)
            val litCount = (normDb * segments).toInt()
            val segAreaW = mw - 28f * density
            val segW = segAreaW / segments
            textMonoPaint.textSize = 8.5f * density
            canvas.drawText("MIC", leftPad + 5f * density, nextY + mh * 0.68f, textMonoPaint)
            textMonoPaint.textSize = 10.5f * density

            for (s in 0 until segments) {
                val active = s < litCount
                meterSegPaint.color = when {
                    !active -> Color.argb(55, 255, 255, 255)
                    s >= 14 -> Color.parseColor("#E2001A")
                    s >= 11 -> Color.parseColor("#F5C451")
                    else -> Color.parseColor("#34D399")
                }
                val sx = leftPad + 24f * density + s * segW
                canvas.drawRect(
                    sx,
                    nextY + 5f * density,
                    sx + segW * 0.72f,
                    nextY + mh - 5f * density,
                    meterSegPaint
                )
            }
        }

        // 6. Tap-to-Focus animated reticle
        val elapsedFocus = System.currentTimeMillis() - focusRingTimestamp
        if (focusTouchX >= 0f && elapsedFocus < 1400L) {
            val alpha = if (elapsedFocus < 900L) 255 else ((1400L - elapsedFocus) * 255 / 500L).toInt()
            focusPaint.alpha = alpha.coerceIn(0, 255)
            val boxHalf = (32f - (elapsedFocus.coerceAtMost(220L) / 220f) * 6f) * density
            tmpRect.set(
                focusTouchX - boxHalf,
                focusTouchY - boxHalf,
                focusTouchX + boxHalf,
                focusTouchY + boxHalf
            )
            canvas.drawRoundRect(tmpRect, 4f * density, 4f * density, focusPaint)
            // Center Leica crosshair ticks
            canvas.drawLine(focusTouchX - boxHalf, focusTouchY, focusTouchX - boxHalf + 7f * density, focusTouchY, focusPaint)
            canvas.drawLine(focusTouchX + boxHalf - 7f * density, focusTouchY, focusTouchX + boxHalf, focusTouchY, focusPaint)
            canvas.drawLine(focusTouchX, focusTouchY - boxHalf, focusTouchX, focusTouchY - boxHalf + 7f * density, focusPaint)
            canvas.drawLine(focusTouchX, focusTouchY + boxHalf - 7f * density, focusTouchX, focusTouchY + boxHalf, focusPaint)
            postInvalidateDelayed(32)
        } else if (isRecording) {
            postInvalidateDelayed(450)
        }
    }
}
