package com.hyperdualcam.xiaomi15tpro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Compact Leica 4-focal Liquid Glass pill (0.6x · 1x · 2x · 5x | M) that dynamically
 * expands into a smooth logarithmic continuous zoom ruler on horizontal drag, long-press, or pinch.
 * Auto-collapses cleanly after 950ms so no ugly fixed SeekBar clutters the viewfinder.
 */
class OpticalZoomRulerView(
    context: Context,
    private val onZoomChanged: (Float) -> Unit,
    private val onMasterLensToggled: (Boolean) -> Unit,
    private val onExpansionChanged: (Boolean) -> Unit
) : View(context) {

    var minZoom: Float = 0.6f
    var maxZoom: Float = 10.0f
    var currentZoom: Float = 1.0f
        private set
    var isMasterLens: Boolean = false
        private set
    var isExpandedRuler: Boolean = false
        private set

    private val density = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val collapseRunnable = Runnable { setExpanded(false) }

    private var downX: Float = 0f
    private var downY: Float = 0f
    private var dragStartZoom: Float = 1f
    private var isDraggingRuler: Boolean = false
    private var lastDetentZoom: Float = -1f

    private val activeCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val activeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.3f * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GlassTokens.DIVIDER_HAIRLINE
        strokeWidth = 1.0f * density
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GlassTokens.LEICA_RED
        strokeWidth = 2.2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val tmpRect = RectF()

    private var activeStandardPresets: List<FocalPreset> = Xiaomi15TProOptics.STANDARD_PRESETS
    private var activeMasterPresets: List<FocalPreset> = Xiaomi15TProOptics.MASTER_LENS_PRESETS
    private val detents = floatArrayOf(0.5f, 0.6f, 1.0f, 2.0f, 3.0f, 5.0f, 10.0f, 20.0f, 50.0f, 100.0f)

    fun setStandardPresets(presets: List<FocalPreset>) {
        if (presets.size == 4) {
            activeStandardPresets = presets
            invalidate()
        }
    }

    fun setMasterPresets(presets: List<FocalPreset>) {
        if (presets.size == 4) {
            activeMasterPresets = presets
            invalidate()
        }
    }

    fun setZoomExternal(ratio: Float, expandTemporarily: Boolean = false) {
        currentZoom = ratio.coerceIn(minZoom, maxZoom)
        if (expandTemporarily) {
            setExpanded(true)
            scheduleAutoCollapse()
        }
        invalidate()
    }

    fun setZoomBounds(minZ: Float, maxZ: Float) {
        minZoom = minZ.coerceAtLeast(0.5f)
        maxZoom = maxZ.coerceAtLeast(minZoom + 0.5f)
        currentZoom = currentZoom.coerceIn(minZoom, maxZoom)
        invalidate()
    }

    fun setExpanded(expanded: Boolean) {
        if (isExpandedRuler == expanded) return
        isExpandedRuler = expanded
        onExpansionChanged(expanded)
        invalidate()
    }

    private fun scheduleAutoCollapse() {
        handler.removeCallbacks(collapseRunnable)
        handler.postDelayed(collapseRunnable, 950L)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat().coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                handler.removeCallbacks(collapseRunnable)
                downX = event.x
                downY = event.y
                dragStartZoom = currentZoom
                isDraggingRuler = isExpandedRuler
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                if (!isDraggingRuler && abs(dx) > 8f * density) {
                    isDraggingRuler = true
                    setExpanded(true)
                    dragStartZoom = currentZoom
                    downX = event.x
                }
                if (isDraggingRuler) {
                    val normDelta = -(event.x - downX) / (w * 0.65f)
                    val logMin = ln(minZoom.toDouble())
                    val logMax = ln(maxZoom.toDouble())
                    val startLog = ln(dragStartZoom.coerceIn(minZoom, maxZoom).toDouble())
                    val nextLog = (startLog + normDelta * (logMax - logMin)).coerceIn(logMin, logMax)
                    val nextZoom = exp(nextLog).toFloat().coerceIn(minZoom, maxZoom)

                    // Haptic detent tick when crossing Xiaomi 15T Pro optical stops
                    for (d in detents) {
                        if (d in minZoom..maxZoom && abs(nextZoom - d) < d * 0.035f && lastDetentZoom != d) {
                            lastDetentZoom = d
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            break
                        }
                    }

                    currentZoom = nextZoom
                    onZoomChanged(nextZoom)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!isDraggingRuler && event.actionMasked == MotionEvent.ACTION_UP) {
                    handleCompactTap(event.x, w)
                } else if (isExpandedRuler) {
                    scheduleAutoCollapse()
                }
                isDraggingRuler = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleCompactTap(tapX: Float, w: Float) {
        val presets = if (isMasterLens) activeMasterPresets else activeStandardPresets
        // Layout: 4 preset slots + divider + 1 'M' slot = 5 slots
        val slotW = w / 5f
        val idx = (tapX / slotW).toInt().coerceIn(0, 4)
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

        if (idx == 4) {
            isMasterLens = !isMasterLens
            onMasterLensToggled(isMasterLens)
            invalidate()
            return
        }
        val chosen = presets.getOrNull(idx) ?: return
        val target = chosen.zoomRatio.coerceIn(minZoom, maxZoom)
        currentZoom = target
        onZoomChanged(target)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (isExpandedRuler) {
            drawContinuousLogRuler(canvas, w, h)
        } else {
            drawCompactFocalPill(canvas, w, h)
        }
    }

    private fun drawCompactFocalPill(canvas: Canvas, w: Float, h: Float) {
        val presets = if (isMasterLens) activeMasterPresets else activeStandardPresets
        val slotW = w / 5f
        val cy = h * 0.5f
        val pillR = (h * 0.5f - 4.5f * density).coerceAtLeast(12f * density)

        for (i in presets.indices) {
            val p = presets[i]
            val cx = slotW * (i + 0.5f)
            val isSelected = abs(currentZoom - p.zoomRatio) < (if (p.zoomRatio >= 3f) 0.45f else 0.16f)

            if (isSelected) {
                if (isMasterLens) {
                    activeCirclePaint.color = GlassTokens.GOLD_GLASS_FILL
                    activeStrokePaint.color = GlassTokens.OPTICAL_GOLD
                    canvas.drawCircle(cx, cy, pillR, activeCirclePaint)
                    canvas.drawCircle(cx, cy, pillR, activeStrokePaint)
                    textPaint.color = GlassTokens.OPTICAL_GOLD
                } else {
                    activeCirclePaint.color = GlassTokens.ACTIVE_PILL_LIGHT
                    canvas.drawCircle(cx, cy, pillR, activeCirclePaint)
                    textPaint.color = GlassTokens.ACTIVE_PILL_TEXT_DARK
                }
            } else {
                textPaint.color = GlassTokens.TEXT_PRIMARY
            }

            textPaint.textSize = (if (isSelected) 11.2f else 10.6f) * density
            val label = if (!isMasterLens && isSelected) {
                val formatted = if (currentZoom < 10f && abs(currentZoom - currentZoom.roundToInt()) > 0.05f) {
                    "%.1fx".format(currentZoom)
                } else {
                    "${currentZoom.roundToInt()}x"
                }
                formatted
            } else {
                p.displayZoom
            }
            val textY = cy - (textPaint.descent() + textPaint.ascent()) * 0.5f
            canvas.drawText(label, cx, textY, textPaint)
        }

        // Hairline vertical divider before 'M' toggle
        val divX = slotW * 4.0f
        canvas.drawLine(divX, cy - 8f * density, divX, cy + 8f * density, dividerPaint)

        // 'M' Master Lens button
        val mCx = slotW * 4.5f
        if (isMasterLens) {
            activeCirclePaint.color = GlassTokens.GOLD_GLASS_FILL
            activeStrokePaint.color = GlassTokens.GOLD_RIM_STROKE
            canvas.drawCircle(mCx, cy, pillR * 0.92f, activeCirclePaint)
            canvas.drawCircle(mCx, cy, pillR * 0.92f, activeStrokePaint)
            textPaint.color = GlassTokens.OPTICAL_GOLD
        } else {
            textPaint.color = GlassTokens.TEXT_SECONDARY
        }
        textPaint.textSize = 11f * density
        val mY = cy - (textPaint.descent() + textPaint.ascent()) * 0.5f
        canvas.drawText("M", mCx, mY, textPaint)
    }

    private fun drawContinuousLogRuler(canvas: Canvas, w: Float, h: Float) {
        val cx = w * 0.5f
        val logMin = ln(minZoom.toDouble())
        val logMax = ln(maxZoom.toDouble())
        val logCur = ln(currentZoom.coerceIn(minZoom, maxZoom).toDouble())
        val spanPx = w * 0.72f

        // Tick marks spaced logarithmically across full range
        val numTicks = 44
        val bottomY = h - 9f * density
        for (i in 0..numTicks) {
            val frac = i.toFloat() / numTicks.toFloat()
            val tickLog = logMin + frac * (logMax - logMin)
            val x = cx + ((tickLog - logCur) / (logMax - logMin)).toFloat() * spanPx
            if (x < 14f * density || x > w - 14f * density) continue

            val edgeFade = (1f - (abs(x - cx) / (w * 0.48f)).coerceIn(0f, 1f))
            val isMajor = i % 4 == 0
            tickPaint.color = Color.argb(((if (isMajor) 210 else 105) * edgeFade).toInt(), 255, 255, 255)
            tickPaint.strokeWidth = (if (isMajor) 1.5f else 1.0f) * density
            val tickH = (if (isMajor) 13f else 7f) * density
            canvas.drawLine(x, bottomY - tickH, x, bottomY, tickPaint)
        }

        // Major optical labels at exact stops
        textPaint.textSize = 9.5f * density
        for (d in detents) {
            if (d < minZoom - 0.01f || d > maxZoom + 0.01f) continue
            val dLog = ln(d.toDouble())
            val x = cx + ((dLog - logCur) / (logMax - logMin)).toFloat() * spanPx
            if (x < 22f * density || x > w - 22f * density) continue
            val edgeFade = (1f - (abs(x - cx) / (w * 0.46f)).coerceIn(0f, 1f))
            val isNear = abs(currentZoom - d) < d * 0.08f
            textPaint.color = if (isNear) {
                GlassTokens.OPTICAL_GOLD
            } else {
                Color.argb((190 * edgeFade).toInt(), 255, 255, 255)
            }
            val label = if (d < 1f) "%.1fx".format(d) else "${d.toInt()}x"
            canvas.drawText(label, x, 16f * density, textPaint)
        }

        // Central Leica red precision needle
        canvas.drawLine(cx, 21f * density, cx, h - 7f * density, needlePaint)
        // Current readout pill top-center
        val readout = if (currentZoom < 10f) "%.1fx".format(currentZoom) else "${currentZoom.roundToInt()}x"
        tmpRect.set(cx - 24f * density, 2f * density, cx + 24f * density, 18f * density)
        activeCirclePaint.color = 0xCC11141B.toInt()
        canvas.drawRoundRect(tmpRect, 8f * density, 8f * density, activeCirclePaint)
        textPaint.color = GlassTokens.OPTICAL_GOLD
        textPaint.textSize = 10.5f * density
        canvas.drawText(readout, cx, 13.5f * density, textPaint)
    }
}
