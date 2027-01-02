package com.hyperdualcam.xiaomi15tpro

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewAnimationUtils
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * DualLens Pro v4.0 Visual Design & Motion Engine:
 * - Visual Systems: Bento Grid, Glassmorphism, Dark-Cinema Neumorphism, Organic Gradient Mesh, Gyro Parallax.
 * - 8 Motion Mechanics:
 *   1. Zoom out   · 2. Blur in      · 3. Snap       · 4. Stacking
 *   5. Shrink hdr · 6. Tilt in      · 7. Count up   · 8. Mask reveal
 */
object DesignPalette {
    const val SURFACE_OBSIDIAN = 0xFF0A0D14.toInt()
    const val SURFACE_NEUMO_BASE = 0xFF151924.toInt()
    const val SURFACE_NEUMO_PRESSED = 0xFF10131C.toInt()
    const val NEUMO_HIGHLIGHT_TOP = 0x30FFFFFF
    const val NEUMO_SHADOW_BOT = 0xB8030508.toInt()

    const val BENTO_CARD_GLASS_TOP = 0x2CFFFFFF
    const val BENTO_CARD_GLASS_BOT = 0x620D111A
    const val BENTO_CARD_STROKE = 0x45FFFFFF

    const val ACCENT_CRIMSON = 0xFFE2001A.toInt()
    const val ACCENT_GOLD = 0xFFF5C451.toInt()
    const val ACCENT_INDIGO = 0xFF6366F1.toInt()
    const val ACCENT_CYAN = 0xFF38BDF8.toInt()
    const val ACCENT_DANGER_FILL = 0x4AE2001A
    const val ACCENT_DANGER_STROKE = 0xA8F87171.toInt()
}

/**
 * Organic multi-radial dark cinema Gradient Mesh Drawable.
 * Renders soft overlapping warm-amber, crimson, and indigo radial orbs on an obsidian base
 * behind Glassmorphic Bento sheets and Media Preview (never obstructing the live camera viewfinder).
 */
class GradientMeshDrawable(
    private val cornerRadiusPx: Float = 0f,
    private val meshAlpha: Int = 235
) : Drawable() {

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val orbPaint1 = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val orbPaint2 = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val orbPaint3 = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f
    }
    private val rect = RectF()
    private val rimRect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val r = min(cornerRadiusPx, min(w, h) * 0.5f)
        rect.set(b)

        // Base deep obsidian vertical gradient
        basePaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            Color.argb(meshAlpha, 14, 18, 28),
            Color.argb((meshAlpha + 16).coerceAtMost(255), 7, 9, 14),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, basePaint)

        // Mesh Orb 1: Subtle warm optical amber (top-left)
        orbPaint1.shader = RadialGradient(
            w * 0.16f, h * 0.12f, maxOf(w, h) * 0.58f,
            intArrayOf(0x36F5C451, 0x10F5C451, 0x00000000),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, orbPaint1)

        // Mesh Orb 2: Cinema crimson glow (top-right)
        orbPaint2.shader = RadialGradient(
            w * 0.88f, h * 0.22f, maxOf(w, h) * 0.52f,
            intArrayOf(0x30E2001A, 0x0EE2001A, 0x00000000),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, orbPaint2)

        // Mesh Orb 3: Deep sapphire / indigo depth (bottom-center)
        orbPaint3.shader = RadialGradient(
            w * 0.45f, h * 0.88f, maxOf(w, h) * 0.62f,
            intArrayOf(0x306366F1, 0x1038BDF8, 0x00000000),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, orbPaint3)

        // Glassmorphic specular outer rim
        if (cornerRadiusPx > 0f) {
            rimPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(0x88FFFFFF.toInt(), 0x22FFFFFF, 0x18FFFFFF, 0x42FFFFFF),
                floatArrayOf(0f, 0.28f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
            rimRect.set(rect.left + 1f, rect.top + 1f, rect.right - 1f, rect.bottom - 1f)
            canvas.drawRoundRect(rimRect, (r - 1f).coerceAtLeast(0f), (r - 1f).coerceAtLeast(0f), rimPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        basePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        basePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Tactile Dark-Cinema Neumorphism + Glassmorphism Surface Drawable:
 * Combines extruded soft top-left specular bevel, deep bottom-right inset depth,
 * and translucent frosted fill for Bento Grid cards and physical-feeling hardware pills.
 */
class NeumorphicGlassDrawable(
    private val cornerRadiusPx: Float,
    private val isActive: Boolean = false,
    private val isDanger: Boolean = false,
    private val isCardContainer: Boolean = false
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val topBevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val botShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val innerRect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val r = min(cornerRadiusPx, min(w, h) * 0.5f)
        rect.set(b)

        val topCol: Int
        val botCol: Int
        when {
            isDanger -> {
                topCol = 0x56E2001A
                botCol = 0x3A7F1D1D
            }
            isActive -> {
                topCol = 0x4AF5C451
                botCol = 0x26B45309
            }
            isCardContainer -> {
                topCol = 0x26FFFFFF
                botCol = 0x6A0D1019
            }
            else -> {
                topCol = 0x28FFFFFF
                botCol = 0x52121622
            }
        }
        fillPaint.shader = LinearGradient(0f, 0f, w * 0.25f, h, topCol, botCol, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, r, r, fillPaint)

        // Neumorphic upper-left illuminated edge + lower-right grounded shadow rim
        val strokeW = if (isCardContainer) 1.6f else 1.4f
        topBevelPaint.strokeWidth = strokeW
        topBevelPaint.shader = LinearGradient(
            0f, 0f, w, h,
            when {
                isDanger -> intArrayOf(DesignPalette.ACCENT_DANGER_STROKE, 0x30E2001A, 0x1A000000)
                isActive -> intArrayOf(GlassTokens.GOLD_RIM_STROKE, 0x44F5C451, 0x22000000)
                else -> intArrayOf(0x6EFFFFFF, 0x1EFFFFFF, 0x7A030509)
            },
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        val inset = strokeW * 0.5f
        innerRect.set(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset)
        canvas.drawRoundRect(innerRect, (r - inset).coerceAtLeast(0f), (r - inset).coerceAtLeast(0f), topBevelPaint)

        // Subtle inner soft shadow along bottom edge for tactile extruded feel
        botShadowPaint.strokeWidth = 1.2f
        botShadowPaint.shader = LinearGradient(
            0f, h * 0.65f, 0f, h,
            intArrayOf(0x00000000, 0x58000000),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        val bIn = inset + 1.1f
        innerRect.set(rect.left + bIn, rect.top + bIn, rect.right - bIn, rect.bottom - bIn)
        canvas.drawRoundRect(innerRect, (r - bIn).coerceAtLeast(0f), (r - bIn).coerceAtLeast(0f), botShadowPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Animated numeric Count-Up TextView (inspired by "36 Ways to Change a Number"):
 * Smoothly rolls integers or floats with tabular figures (`tnum`) and a subtle micro-pop
 * whenever values like focal length (mm), bitrate (Mbps), or Gallery capture count update.
 */
class CountUpTextView(context: Context) : TextView(context) {
    private var currentValue: Float = 0f
    private var animator: ValueAnimator? = null

    init {
        fontFeatureSettings = "tnum"
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    fun animateToInt(
        target: Int,
        prefix: String = "",
        suffix: String = "",
        durationMs: Long = 320L
    ) {
        val start = currentValue
        animator?.cancel()
        if (abs(start - target.toFloat()) < 0.5f) {
            currentValue = target.toFloat()
            text = "$prefix$target$suffix"
            return
        }
        animator = ValueAnimator.ofFloat(start, target.toFloat()).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                val v = va.animatedValue as Float
                currentValue = v
                text = "$prefix${v.roundToInt()}$suffix"
            }
            start()
        }
        // Subtle push-up/pop emphasis (Design Principle: Emphasis + Movement)
        animate().scaleX(1.06f).scaleY(1.06f).setDuration(90L)
            .withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(110L).start() }
            .start()
    }

    fun setImmediateInt(value: Int, prefix: String = "", suffix: String = "") {
        animator?.cancel()
        currentValue = value.toFloat()
        text = "$prefix$value$suffix"
    }
}

/**
 * Modular 8-Motion Choreography Kit implementing:
 * 1. Zoom out · 2. Blur in · 3. Snap · 4. Stacking · 5. Shrink header · 6. Tilt in · 7. Count up · 8. Mask reveal
 */
object MotionKit {

    /** 1. Zoom Out + 2. Blur In: Crisp hero entrance for sheets & preview cards */
    fun animateZoomOutAndBlurIn(
        card: View,
        backdropTarget: View? = null,
        onFrame: (() -> Unit)? = null
    ) {
        card.alpha = 0f
        card.scaleX = 1.06f
        card.scaleY = 1.06f
        card.translationY = 24f

        // Native RenderEffect progressive blur-in on Android 12+ (API 31+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                ValueAnimator.ofFloat(14f, 0.01f).apply {
                    duration = 230L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { va ->
                        val r = va.animatedValue as Float
                        if (r > 0.4f) {
                            card.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
                        } else {
                            card.setRenderEffect(null)
                        }
                    }
                    start()
                }
            } catch (_: Throwable) {
                card.setRenderEffect(null)
            }
        }

        if (backdropTarget != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                backdropTarget.setRenderEffect(RenderEffect.createBlurEffect(18f, 18f, Shader.TileMode.CLAMP))
            } catch (_: Throwable) {
            }
        }

        card.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(240L)
            .setInterpolator(DecelerateInterpolator())
            .setUpdateListener { onFrame?.invoke() }
            .withEndAction { onFrame?.invoke() }
            .start()
    }

    fun clearBackdropBlur(backdropTarget: View?) {
        if (backdropTarget != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                backdropTarget.setRenderEffect(null)
            } catch (_: Throwable) {
            }
        }
    }

    /** 3. Snap: Tactile elastic detent feedback on active buttons, zoom stops, and Bento tiles */
    fun triggerSnapFeedback(view: View, withHaptic: Boolean = true) {
        if (withHaptic) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        view.animate().cancel()
        view.scaleX = 0.94f
        view.scaleY = 0.94f
        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .setInterpolator(OvershootInterpolator(2.1f))
            .start()
    }

    /** 4. Stacking + 6. Tilt In: Staggered 3D-tilted Bento card cascade */
    fun animateBentoStackAndTiltIn(cards: List<View>, density: Float) {
        val camDist = 4200f * density
        cards.forEachIndexed { idx, card ->
            card.cameraDistance = camDist
            card.alpha = 0f
            card.rotationX = 11f
            card.translationY = (26f + idx * 6f) * density
            card.scaleX = 0.96f
            card.scaleY = 0.96f
            card.animate()
                .alpha(1f)
                .rotationX(0f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay((idx * 38L).coerceAtMost(240L))
                .setDuration(290L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }
    }

    /** 5. Shrink Header: Collapses hero sheet header smoothly as the user scrolls Bento cards */
    fun attachShrinkHeader(
        scrollView: ScrollView,
        headerBox: LinearLayout,
        titleView: TextView,
        subtitleView: TextView,
        density: Float
    ) {
        val maxScroll = (84f * density).coerceAtLeast(1f)
        val expandedPadV = (8f * density).roundToInt()
        val compactPadV = (2f * density).roundToInt()
        scrollView.viewTreeObserver.addOnScrollChangedListener {
            val frac = (scrollView.scrollY.toFloat() / maxScroll).coerceIn(0f, 1f)
            val titleScale = 1f - 0.16f * frac
            titleView.pivotX = 0f
            titleView.pivotY = titleView.height * 0.5f
            titleView.scaleX = titleScale
            titleView.scaleY = titleScale

            subtitleView.alpha = (1f - frac * 1.45f).coerceIn(0f, 1f)
            subtitleView.visibility = if (frac > 0.85f) View.GONE else View.VISIBLE

            val curPad = (expandedPadV + (compactPadV - expandedPadV) * frac).roundToInt()
            if (headerBox.paddingBottom != curPad) {
                headerBox.setPadding(headerBox.paddingLeft, headerBox.paddingTop, headerBox.paddingRight, curPad)
            }
        }
    }

    /** 8. Mask Reveal: Circular reveal for drawers, mode transitions & preview cards */
    fun animateMaskReveal(view: View, originFromRight: Boolean = true, durationMs: Long = 260L) {
        view.visibility = View.VISIBLE
        view.post {
            if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) {
                view.alpha = 1f
                return@post
            }
            try {
                val cx = if (originFromRight) (view.width * 0.88f).toInt() else (view.width * 0.5f).toInt()
                val cy = (view.height * 0.85f).toInt()
                val maxR = hypot(view.width.toDouble(), view.height.toDouble()).toFloat()
                ViewAnimationUtils.createCircularReveal(view, cx, cy, 0f, maxR).apply {
                    duration = durationMs
                    interpolator = DecelerateInterpolator()
                    start()
                }
            } catch (_: Throwable) {
                view.alpha = 0f
                view.animate().alpha(1f).setDuration(180L).start()
            }
        }
    }

    /** Helper to build a modular Bento Card with Glassmorphism + Neumorphism + consistent spacing */
    fun createBentoCard(
        context: Context,
        title: String,
        badge: String? = null,
        density: Float
    ): LinearLayout {
        fun dp(v: Int): Int = (v * density).roundToInt()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), dp(10), dp(11), dp(10))
            background = NeumorphicGlassDrawable(
                cornerRadiusPx = dp(18).toFloat(),
                isCardContainer = true
            )
        }
        val hdr = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(7))
        }
        hdr.addView(TextView(context).apply {
            text = title.uppercase()
            textSize = 9.5f
            letterSpacing = 0.09f
            setTextColor(GlassTokens.TEXT_SECONDARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (!badge.isNullOrEmpty()) {
            hdr.addView(TextView(context).apply {
                text = badge
                textSize = 9f
                setTextColor(GlassTokens.OPTICAL_GOLD)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
        }
        card.addView(hdr)
        return card
    }
}

/**
 * Smooth hardware-sensor Parallax Controller:
 * Translates floating Glassmorphism HUD capsules subtly (±4–6 dp) opposite to phone tilt
 * so UI layers feel physically suspended in depth above the live dual-camera viewfinder.
 */
class HudParallaxController(private val density: Float) {
    private var smoothX: Float = 0f
    private var smoothY: Float = 0f
    private var enabled: Boolean = true

    fun updateFromGravity(gx: Float, gy: Float, targets: List<Pair<View?, Float>>) {
        if (!enabled) return
        val targetX = (-gx * 0.48f * density).coerceIn(-5.5f * density, 5.5f * density)
        val targetY = ((gy - 7.5f) * 0.35f * density).coerceIn(-4.0f * density, 4.0f * density)
        smoothX += (targetX - smoothX) * 0.14f
        smoothY += (targetY - smoothY) * 0.14f

        for ((v, depthFactor) in targets) {
            if (v != null && v.visibility == View.VISIBLE) {
                v.translationX = smoothX * depthFactor
                v.translationY = smoothY * depthFactor
            }
        }
    }
}
