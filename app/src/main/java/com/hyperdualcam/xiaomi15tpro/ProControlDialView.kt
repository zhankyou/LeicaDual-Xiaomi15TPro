package com.hyperdualcam.xiaomi15tpro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Precision horizontal graduated dial used inside the 120dp Liquid Glass Pro Panel
 * to scrub EV, ISO, Shutter Speed, White Balance, or Manual Focus smoothly with one thumb.
 */
class ProControlDialView(
    context: Context,
    private val onProgressChanged: (Float) -> Unit
) : View(context) {

    var progress: Float = 0.5f // 0f..1f
        private set
    var stepCount: Int = 24
    var readoutText: String = "AUTO"
    var isManualActive: Boolean = false

    private val density = resources.displayMetrics.density
    private var lastTouchX: Float = 0f
    private var lastStepIndex: Int = -1

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GlassTokens.OPTICAL_GOLD
        strokeWidth = 2.2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val readoutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11.5f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    fun configure(value: Float, steps: Int, label: String, manualActive: Boolean) {
        progress = value.coerceIn(0f, 1f)
        stepCount = steps.coerceAtLeast(4)
        readoutText = label
        isManualActive = manualActive
        lastStepIndex = (progress * stepCount).roundToInt()
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat().coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = event.x
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastTouchX
                lastTouchX = event.x
                val delta = -dx / (w * 0.85f)
                val next = (progress + delta).coerceIn(0f, 1f)
                if (abs(next - progress) > 0.001f) {
                    progress = next
                    val stepIdx = (progress * stepCount).roundToInt()
                    if (stepIdx != lastStepIndex) {
                        lastStepIndex = stepIdx
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    onProgressChanged(progress)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w * 0.5f
        val spanPx = w * 0.78f
        val bottomY = h - 7f * density

        // Current value readout centered above needle
        readoutPaint.color = if (isManualActive) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY
        canvas.drawText(readoutText, cx, 14f * density, readoutPaint)

        // Graduated scale ticks scrolling past the fixed central golden needle
        for (i in 0..stepCount) {
            val frac = i.toFloat() / stepCount.toFloat()
            val x = cx + (frac - progress) * spanPx
            if (x < 8f * density || x > w - 8f * density) continue

            val fade = (1f - (abs(x - cx) / (w * 0.48f)).coerceIn(0f, 1f))
            val isMajor = i % 4 == 0
            tickPaint.color = Color.argb(((if (isMajor) 210 else 100) * fade).toInt(), 255, 255, 255)
            tickPaint.strokeWidth = (if (isMajor) 1.5f else 1.0f) * density
            val th = (if (isMajor) 13f else 7.5f) * density
            canvas.drawLine(x, bottomY - th, x, bottomY, tickPaint)
        }

        // Golden central indicator needle
        needlePaint.color = if (isManualActive) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY
        canvas.drawLine(cx, 19f * density, cx, bottomY + 1f * density, needlePaint)
    }
}
