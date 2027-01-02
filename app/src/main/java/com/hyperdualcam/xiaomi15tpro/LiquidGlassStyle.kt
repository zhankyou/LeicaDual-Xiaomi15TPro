package com.hyperdualcam.xiaomi15tpro

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import kotlin.math.min

object GlassTokens {
    const val LEICA_RED = 0xFFE2001A.toInt()
    const val LEICA_RED_GLASS = 0x5CE2001A
    const val LEICA_RED_HALO = 0x52E2001A
    const val OPTICAL_GOLD = 0xFFF5C451.toInt()
    const val GOLD_GLASS_FILL = 0x38F5C451
    const val GOLD_RIM_STROKE = 0xC4F5C451.toInt()
    const val EMERALD_READY = 0xFF34D399.toInt()

    const val ACTIVE_PILL_LIGHT = 0xEBFFFFFF.toInt()
    const val ACTIVE_PILL_TEXT_DARK = 0xFF0B0D12.toInt()
    const val SUBTLE_PILL_FILL = 0x24FFFFFF
    const val SUBTLE_PILL_STROKE = 0x38FFFFFF
    const val DIVIDER_HAIRLINE = 0x29FFFFFF

    const val TEXT_PRIMARY = 0xF5FFFFFF.toInt()
    const val TEXT_SECONDARY = 0xA8FFFFFF.toInt()
    const val TEXT_MUTED = 0x59FFFFFF
    const val TEXT_SHADOW = 0x73000000
}

/**
 * Native Android Drawable replicating iOS 26 / HyperOS 3 Liquid Glass:
 * - Translucent crystal fill (ultra-light when OpenGL backdrop blur is active, deeper translucent fallback otherwise)
 * - Volumetric top specular sheen gradient (0% -> 42%)
 * - Dual-tone inset white specular rim (brightest at top edge, soft reflection on bottom edge)
 */
class LiquidGlassDrawable(
    private val cornerRadiusPx: Float,
    private val glBackdropBacked: () -> Boolean = { true },
    private val isSheetSurface: Boolean = false,
    private val customTintColor: Int? = null,
    private val customRimColor: Int? = null
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val innerBevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val rimRect = RectF()
    private val bevelRect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return

        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val r = min(cornerRadiusPx, min(w, h) * 0.5f)
        rect.set(b)

        val glActive = glBackdropBacked()

        // 1. Base crystal fill
        if (customTintColor != null) {
            fillPaint.shader = null
            fillPaint.color = customTintColor
        } else if (glActive) {
            val topCol = if (isSheetSurface) 0x7010141D else 0x26FFFFFF
            val midCol = if (isSheetSurface) 0x820D1018.toInt() else 0x1A11151E
            val botCol = if (isSheetSurface) 0x94090B10.toInt() else 0x360A0D14
            fillPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(topCol, midCol, botCol),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            val topCol = if (isSheetSurface) 0xD4141822.toInt() else 0xB8181D27.toInt()
            val botCol = if (isSheetSurface) 0xE80B0D14.toInt() else 0xCC0D1017.toInt()
            fillPaint.shader = LinearGradient(0f, 0f, 0f, h, topCol, botCol, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(rect, r, r, fillPaint)

        // 2. Volumetric top liquid sheen
        sheenPaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.46f,
            intArrayOf(0x36FFFFFF, 0x0CFFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, sheenPaint)

        // 3. Outer specular white inset rim (bright top edge, subtle sides, soft bottom bounce)
        val strokeW = (if (isSheetSurface) 2.2f else 1.8f)
        rimPaint.strokeWidth = strokeW
        if (customRimColor != null) {
            rimPaint.shader = null
            rimPaint.color = customRimColor
        } else {
            rimPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(0xA6FFFFFF.toInt(), 0x26FFFFFF, 0x1AFFFFFF, 0x4DFFFFFF),
                floatArrayOf(0f, 0.24f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val inset = strokeW * 0.5f
        rimRect.set(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset)
        canvas.drawRoundRect(rimRect, (r - inset).coerceAtLeast(0f), (r - inset).coerceAtLeast(0f), rimPaint)

        // 4. Inner micro-bevel highlight on upper edge
        innerBevelPaint.strokeWidth = 1.2f
        innerBevelPaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.35f,
            intArrayOf(0x36FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        val bInset = strokeW + 1.2f
        bevelRect.set(rect.left + bInset, rect.top + bInset, rect.right - bInset, rect.bottom - bInset)
        canvas.drawRoundRect(bevelRect, (r - bInset).coerceAtLeast(0f), (r - bInset).coerceAtLeast(0f), innerBevelPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        sheenPaint.alpha = alpha
        rimPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

object GlassUiHelpers {
    fun applyRoundedGlassShadow(view: View, cornerRadiusPx: Float, elevationPx: Float) {
        view.elevation = elevationPx
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                if (v.width > 0 && v.height > 0) {
                    val r = min(cornerRadiusPx, min(v.width, v.height) * 0.5f)
                    outline.setRoundRect(0, 0, v.width, v.height, r)
                }
            }
        }
        view.clipToOutline = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            view.outlineSpotShadowColor = 0x59000000
            view.outlineAmbientShadowColor = 0x33000000
        }
    }

    fun attachPressSpring(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(90)
                        .setInterpolator(DecelerateInterpolator()).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140)
                        .setInterpolator(DecelerateInterpolator()).start()
                }
            }
            false
        }
    }
}

enum class VectorIconType {
    SETTINGS_SLIDERS,
    SWAP_ARROWS,
    GALLERY_FRAME,
    CAMERA_APERTURE,
    PIP_LAYOUT,
    SPLIT_VERTICAL,
    SPLIT_HORIZONTAL,
    SINGLE_FRAME,
    FILM_MULTI,
    FLASH_BOLT,
    LOCK_CLOSED,
    CHECK_MARK,
    PIP_SHAPE_CYCLE,
    PIP_SIZE_SCALE,
    TRASH_DELETE,
    SHARE_SEND,
    PREVIEW_EYE,
    SHIELD_PRIVACY
}

/**
 * Pure Canvas/Path vector icons (zero emojis, razor-sharp at 447ppi on Xiaomi 15T Pro)
 */
class LiquidVectorIconView(
    context: Context,
    var iconType: VectorIconType,
    var iconTint: Int = GlassTokens.TEXT_PRIMARY
) : View(context) {

    var showAccentDot: Boolean = false
    var accentDotColor: Int = GlassTokens.OPTICAL_GOLD

    private val density = resources.displayMetrics.density
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val path = Path()
    private val tmpRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val s = min(w, h) * 0.50f
        val cx = w * 0.5f
        val cy = h * 0.5f

        strokePaint.color = iconTint
        strokePaint.strokeWidth = 1.75f * density
        fillPaint.color = iconTint

        when (iconType) {
            VectorIconType.SETTINGS_SLIDERS -> {
                val lx = cx - s * 0.85f
                val rx = cx + s * 0.85f
                val ys = floatArrayOf(cy - s * 0.56f, cy, cy + s * 0.56f)
                val knobs = floatArrayOf(cx - s * 0.25f, cx + s * 0.30f, cx - s * 0.10f)
                for (i in 0..2) {
                    canvas.drawLine(lx, ys[i], rx, ys[i], strokePaint)
                    canvas.drawCircle(knobs[i], ys[i], 2.5f * density, fillPaint)
                }
            }

            VectorIconType.SWAP_ARROWS -> {
                val r = s * 0.72f
                tmpRect.set(cx - r, cy - r, cx + r, cy + r)
                canvas.drawArc(tmpRect, -150f, 130f, false, strokePaint)
                canvas.drawArc(tmpRect, 30f, 130f, false, strokePaint)
                // Arrowheads
                path.reset()
                path.moveTo(cx + r * 0.65f, cy - r * 0.52f)
                path.lineTo(cx + r * 0.96f, cy - r * 0.24f)
                path.lineTo(cx + r * 0.55f, cy - r * 0.12f)
                canvas.drawPath(path, strokePaint)

                path.reset()
                path.moveTo(cx - r * 0.65f, cy + r * 0.52f)
                path.lineTo(cx - r * 0.96f, cy + r * 0.24f)
                path.lineTo(cx - r * 0.55f, cy + r * 0.12f)
                canvas.drawPath(path, strokePaint)
            }

            VectorIconType.GALLERY_FRAME -> {
                val hw = s * 0.82f
                val hh = s * 0.68f
                tmpRect.set(cx - hw, cy - hh, cx + hw, cy + hh)
                canvas.drawRoundRect(tmpRect, 3.5f * density, 3.5f * density, strokePaint)
                canvas.drawCircle(cx - hw * 0.38f, cy - hh * 0.25f, 1.8f * density, fillPaint)
                path.reset()
                path.moveTo(cx - hw * 0.75f, cy + hh * 0.65f)
                path.lineTo(cx - hw * 0.15f, cy + hh * 0.05f)
                path.lineTo(cx + hw * 0.22f, cy + hh * 0.40f)
                path.lineTo(cx + hw * 0.48f, cy + hh * 0.12f)
                path.lineTo(cx + hw * 0.78f, cy + hh * 0.65f)
                canvas.drawPath(path, strokePaint)
            }

            VectorIconType.CAMERA_APERTURE -> {
                val hw = s * 0.86f
                val hh = s * 0.64f
                tmpRect.set(cx - hw, cy - hh * 0.75f, cx + hw, cy + hh)
                canvas.drawRoundRect(tmpRect, 3.5f * density, 3.5f * density, strokePaint)
                path.reset()
                path.moveTo(cx - hw * 0.38f, cy - hh * 0.75f)
                path.lineTo(cx - hw * 0.24f, cy - hh * 1.12f)
                path.lineTo(cx + hw * 0.24f, cy - hh * 1.12f)
                path.lineTo(cx + hw * 0.38f, cy - hh * 0.75f)
                canvas.drawPath(path, strokePaint)
                canvas.drawCircle(cx, cy + hh * 0.12f, s * 0.34f, strokePaint)
            }

            VectorIconType.PIP_LAYOUT -> {
                val hw = s * 0.86f
                val hh = s * 0.72f
                tmpRect.set(cx - hw, cy - hh, cx + hw, cy + hh)
                canvas.drawRoundRect(tmpRect, 3f * density, 3f * density, strokePaint)
                tmpRect.set(cx + hw * 0.10f, cy - hh * 0.62f, cx + hw * 0.70f, cy + hh * 0.12f)
                canvas.drawRoundRect(tmpRect, 2f * density, 2f * density, fillPaint)
            }

            VectorIconType.SPLIT_VERTICAL -> {
                val hw = s * 0.84f
                val hh = s * 0.74f
                tmpRect.set(cx - hw, cy - hh, cx + hw, cy + hh)
                canvas.drawRoundRect(tmpRect, 3f * density, 3f * density, strokePaint)
                canvas.drawLine(cx - hw, cy, cx + hw, cy, strokePaint)
            }

            VectorIconType.SPLIT_HORIZONTAL -> {
                val hw = s * 0.84f
                val hh = s * 0.74f
                tmpRect.set(cx - hw, cy - hh, cx + hw, cy + hh)
                canvas.drawRoundRect(tmpRect, 3f * density, 3f * density, strokePaint)
                canvas.drawLine(cx, cy - hh, cx, cy + hh, strokePaint)
            }

            VectorIconType.SINGLE_FRAME -> {
                val hw = s * 0.84f
                val hh = s * 0.72f
                tmpRect.set(cx - hw, cy - hh, cx + hw, cy + hh)
                canvas.drawRoundRect(tmpRect, 3f * density, 3f * density, strokePaint)
            }

            VectorIconType.FILM_MULTI -> {
                val hw = s * 0.72f
                val hh = s * 0.56f
                tmpRect.set(cx - hw - 1.5f * density, cy - hh + 1.5f * density, cx + hw - 1.5f * density, cy + hh + 1.5f * density)
                canvas.drawRoundRect(tmpRect, 2.5f * density, 2.5f * density, strokePaint)
                tmpRect.set(cx - hw + 2.5f * density, cy - hh - 2.5f * density, cx + hw + 2.5f * density, cy + hh - 2.5f * density)
                canvas.drawRoundRect(tmpRect, 2.5f * density, 2.5f * density, strokePaint)
            }

            VectorIconType.FLASH_BOLT -> {
                path.reset()
                path.moveTo(cx + s * 0.14f, cy - s * 0.85f)
                path.lineTo(cx - s * 0.45f, cy + s * 0.08f)
                path.lineTo(cx + s * 0.05f, cy + s * 0.08f)
                path.lineTo(cx - s * 0.16f, cy + s * 0.85f)
                path.lineTo(cx + s * 0.48f, cy - s * 0.10f)
                path.lineTo(cx - s * 0.02f, cy - s * 0.10f)
                path.close()
                canvas.drawPath(path, strokePaint)
            }

            VectorIconType.LOCK_CLOSED -> {
                val bw = s * 0.65f
                val bh = s * 0.50f
                tmpRect.set(cx - bw, cy - bh * 0.15f, cx + bw, cy + bh * 1.15f)
                canvas.drawRoundRect(tmpRect, 2.5f * density, 2.5f * density, strokePaint)
                tmpRect.set(cx - bw * 0.58f, cy - bh * 1.05f, cx + bw * 0.58f, cy + bh * 0.10f)
                canvas.drawArc(tmpRect, 180f, 180f, false, strokePaint)
            }

            VectorIconType.CHECK_MARK -> {
                path.reset()
                path.moveTo(cx - s * 0.60f, cy + s * 0.05f)
                path.lineTo(cx - s * 0.14f, cy + s * 0.52f)
                path.lineTo(cx + s * 0.65f, cy - s * 0.48f)
                canvas.drawPath(path, strokePaint)
            }

            VectorIconType.PIP_SHAPE_CYCLE -> {
                canvas.drawCircle(cx, cy, s * 0.66f, strokePaint)
                tmpRect.set(cx - s * 0.30f, cy - s * 0.30f, cx + s * 0.30f, cy + s * 0.30f)
                canvas.drawRoundRect(tmpRect, 2f * density, 2f * density, strokePaint)
            }

            VectorIconType.PIP_SIZE_SCALE -> {
                val r = s * 0.72f
                canvas.drawLine(cx - r, cy + r, cx + r, cy - r, strokePaint)
                path.reset()
                path.moveTo(cx + r * 0.25f, cy - r)
                path.lineTo(cx + r, cy - r)
                path.lineTo(cx + r, cy - r * 0.25f)
                canvas.drawPath(path, strokePaint)

                path.reset()
                path.moveTo(cx - r * 0.25f, cy + r)
                path.lineTo(cx - r, cy + r)
                path.lineTo(cx - r, cy + r * 0.25f)
                canvas.drawPath(path, strokePaint)
            }

            VectorIconType.TRASH_DELETE -> {
                val hw = s * 0.62f
                val topY = cy - s * 0.45f
                val botY = cy + s * 0.78f
                canvas.drawLine(cx - hw * 1.18f, topY, cx + hw * 1.18f, topY, strokePaint)
                canvas.drawLine(cx - hw * 0.42f, topY - s * 0.30f, cx + hw * 0.42f, topY - s * 0.30f, strokePaint)
                path.reset()
                path.moveTo(cx - hw * 0.85f, topY)
                path.lineTo(cx - hw * 0.70f, botY)
                path.lineTo(cx + hw * 0.70f, botY)
                path.lineTo(cx + hw * 0.85f, topY)
                canvas.drawPath(path, strokePaint)
                canvas.drawLine(cx - hw * 0.28f, topY + s * 0.25f, cx - hw * 0.22f, botY - s * 0.20f, strokePaint)
                canvas.drawLine(cx + hw * 0.28f, topY + s * 0.25f, cx + hw * 0.22f, botY - s * 0.20f, strokePaint)
            }

            VectorIconType.SHARE_SEND -> {
                val r = s * 0.20f
                val lx = cx - s * 0.56f
                val rx = cx + s * 0.56f
                val ty = cy - s * 0.52f
                val by = cy + s * 0.52f
                canvas.drawLine(lx + r, cy - r * 0.5f, rx - r, ty + r * 0.5f, strokePaint)
                canvas.drawLine(lx + r, cy + r * 0.5f, rx - r, by - r * 0.5f, strokePaint)
                canvas.drawCircle(lx, cy, r, fillPaint)
                canvas.drawCircle(rx, ty, r, fillPaint)
                canvas.drawCircle(rx, by, r, fillPaint)
            }

            VectorIconType.PREVIEW_EYE -> {
                val hw = s * 0.88f
                val hh = s * 0.54f
                path.reset()
                path.moveTo(cx - hw, cy)
                path.quadTo(cx, cy - hh * 1.45f, cx + hw, cy)
                path.quadTo(cx, cy + hh * 1.45f, cx - hw, cy)
                canvas.drawPath(path, strokePaint)
                canvas.drawCircle(cx, cy, s * 0.26f, fillPaint)
            }

            VectorIconType.SHIELD_PRIVACY -> {
                val hw = s * 0.72f
                path.reset()
                path.moveTo(cx, cy - s * 0.84f)
                path.lineTo(cx + hw, cy - s * 0.45f)
                path.lineTo(cx + hw * 0.88f, cy + s * 0.18f)
                path.quadTo(cx + hw * 0.55f, cy + s * 0.68f, cx, cy + s * 0.88f)
                path.quadTo(cx - hw * 0.55f, cy + s * 0.68f, cx - hw * 0.88f, cy + s * 0.18f)
                path.lineTo(cx - hw, cy - s * 0.45f)
                path.close()
                canvas.drawPath(path, strokePaint)
            }
        }

        if (showAccentDot) {
            fillPaint.color = accentDotColor
            canvas.drawCircle(w * 0.76f, h * 0.24f, 3.0f * density, fillPaint)
        }
    }
}

/**
 * Precision Leica Anodized Shutter Button with animated red circle <-> rounded square morph
 */
class LeicaShutterView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private var recordFraction: Float = 0f // 0f = idle circle, 1f = recording square
    private var morphAnim: ValueAnimator? = null

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = GlassTokens.LEICA_RED
    }
    private val coreSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tmpRect = RectF()

    fun setRecordingState(recording: Boolean, animate: Boolean = true) {
        val target = if (recording) 1f else 0f
        morphAnim?.cancel()
        if (!animate) {
            recordFraction = target
            invalidate()
            return
        }
        morphAnim = ValueAnimator.ofFloat(recordFraction, target).apply {
            duration = 230L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                recordFraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w * 0.5f
        val cy = h * 0.5f
        val maxR = min(w, h) * 0.5f

        // Subtle red outer pulse halo while recording
        if (recordFraction > 0.05f) {
            haloPaint.color = GlassTokens.LEICA_RED_HALO
            haloPaint.alpha = (recordFraction * 120f).toInt()
            haloPaint.strokeWidth = 5f * density
            canvas.drawCircle(cx, cy, maxR - 3.0f * density, haloPaint)
        }

        // Precision metallic brushed-aluminum Leica outer ring
        val ringStroke = 3.2f * density
        ringPaint.strokeWidth = ringStroke
        ringPaint.shader = LinearGradient(
            cx - maxR, cy - maxR, cx + maxR, cy + maxR,
            intArrayOf(0xFFFFFFFF.toInt(), 0xFFB8C0CC.toInt(), 0xFFF2F5FA.toInt()),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, maxR - ringStroke * 0.5f - 2.0f * density, ringPaint)

        // Morphing Leica red inner core: circle (r = 28dp) -> rounded square (half = 14dp, r = 7dp)
        val idleHalf = maxR - ringStroke - 6.5f * density
        val recHalf = 13.5f * density
        val half = idleHalf + (recHalf - idleHalf) * recordFraction
        val corner = idleHalf + (7.5f * density - idleHalf) * recordFraction

        tmpRect.set(cx - half, cy - half, cx + half, cy + half)
        canvas.drawRoundRect(tmpRect, corner, corner, corePaint)

        // Top glass specular crescent on red core
        coreSheenPaint.shader = LinearGradient(
            cx, cy - half, cx, cy + half * 0.1f,
            intArrayOf(0x45FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(tmpRect, corner, corner, coreSheenPaint)
    }
}
