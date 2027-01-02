package com.hyperdualcam.xiaomi15tpro

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread
import kotlin.math.roundToInt

enum class ActiveOverlaySheet {
    NONE,
    MODE_POPOVER,
    LEICA_LUT_STRIP,
    SETTINGS_SHEET,
    GALLERY_SHEET,
    PRIVACY_SHEET
}

/**
 * DualLens Pro v4.0 Bento Grid + Glassmorphism + Neumorphism + Gradient Mesh Sheet Manager.
 * Incorporates all 8 motion mechanics:
 *  1. Zoom out · 2. Blur in · 3. Snap · 4. Stacking · 5. Shrink header · 6. Tilt in · 7. Count up · 8. Mask reveal
 * Supports full Visual Bento Gallery with Preview, Send/Share, and Delete actions + in-app Privacy & Security sheet.
 */
class LiquidBottomSheetController(
    private val context: Context,
    private val hostRoot: FrameLayout,
    private val compositor: DualGlCompositor,
    private val onSheetVisibilityChanged: (ActiveOverlaySheet) -> Unit
) {

    var activeSheet: ActiveOverlaySheet = ActiveOverlaySheet.NONE
        private set

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).roundToInt()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val thumbCache = object : LruCache<String, Bitmap>(32) {}

    private val scrimView: FrameLayout = FrameLayout(context).apply {
        visibility = View.GONE
        setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { dismiss() }
    }

    private var activeContentCard: View? = null
    private var activeCornerRadiusPx: Float = dp(24).toFloat()

    init {
        hostRoot.addView(
            scrimView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    fun dismiss() {
        if (activeSheet == ActiveOverlaySheet.NONE) return
        val card = activeContentCard
        activeSheet = ActiveOverlaySheet.NONE
        onSheetVisibilityChanged(ActiveOverlaySheet.NONE)
        compositor.clearGlassRegion(3)

        if (card != null) {
            card.animate()
                .alpha(0f)
                .scaleX(0.96f)
                .scaleY(0.96f)
                .translationY(dp(22).toFloat())
                .setDuration(150L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    scrimView.removeAllViews()
                    scrimView.visibility = View.GONE
                    activeContentCard = null
                }
                .start()
        } else {
            scrimView.removeAllViews()
            scrimView.visibility = View.GONE
        }
    }

    private fun presentCard(
        sheet: ActiveOverlaySheet,
        card: View,
        layoutParams: FrameLayout.LayoutParams,
        cornerRadiusDp: Int,
        dimBackdrop: Boolean,
        useGradientMesh: Boolean = false,
        useMaskReveal: Boolean = false
    ) {
        scrimView.removeAllViews()
        scrimView.visibility = View.VISIBLE
        scrimView.setBackgroundColor(if (dimBackdrop) 0x3604060A else Color.TRANSPARENT)

        activeSheet = sheet
        activeContentCard = card
        activeCornerRadiusPx = dp(cornerRadiusDp).toFloat()

        card.background = if (useGradientMesh) {
            GradientMeshDrawable(cornerRadiusPx = activeCornerRadiusPx, meshAlpha = 236)
        } else {
            LiquidGlassDrawable(
                cornerRadiusPx = activeCornerRadiusPx,
                glBackdropBacked = { compositor.isGlassBackdropActive },
                isSheetSurface = sheet == ActiveOverlaySheet.SETTINGS_SHEET || sheet == ActiveOverlaySheet.GALLERY_SHEET
            )
        }
        GlassUiHelpers.applyRoundedGlassShadow(card, activeCornerRadiusPx, dp(14).toFloat())
        card.isClickable = true
        scrimView.addView(card, layoutParams)

        if (useMaskReveal) {
            MotionKit.animateMaskReveal(card, originFromRight = false, durationMs = 240L)
            card.post { syncSlot3WithCard() }
        } else {
            MotionKit.animateZoomOutAndBlurIn(card) { syncSlot3WithCard() }
        }

        card.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncSlot3WithCard() }
        onSheetVisibilityChanged(sheet)
    }

    fun syncSlot3WithCard() {
        val card = activeContentCard
        if (card == null || activeSheet == ActiveOverlaySheet.NONE || card.width <= 0 || card.height <= 0) {
            compositor.clearGlassRegion(3)
            return
        }
        val cx = card.x + card.width * 0.5f
        val cy = card.y + card.height * 0.5f
        compositor.setGlassRegion(
            slot = 3,
            cxPx = cx,
            cyFromTopPx = cy,
            halfWPx = card.width * 0.5f,
            halfHPx = card.height * 0.5f,
            radiusPx = activeCornerRadiusPx,
            alpha = card.alpha
        )
    }

    // -------------------------------------------------------------------------
    // 1. Camera Mode Bento Popover (Stacking + Tilt-In + Snap)
    // -------------------------------------------------------------------------
    fun showModePopover(
        topOffsetPx: Int,
        currentMode: CameraSessionMode,
        onSelectMode: (CameraSessionMode) -> Unit
    ) {
        if (activeSheet == ActiveOverlaySheet.MODE_POPOVER) {
            dismiss()
            return
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val rows = mutableListOf<View>()

        CameraSessionMode.values().forEach { mode ->
            val selected = mode == currentMode
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = NeumorphicGlassDrawable(
                    cornerRadiusPx = dp(15).toFloat(),
                    isActive = selected
                )
                setOnClickListener {
                    MotionKit.triggerSnapFeedback(it)
                    dismiss()
                    onSelectMode(mode)
                }
            }

            val badge = TextView(context).apply {
                text = mode.shortLabel
                gravity = Gravity.CENTER
                textSize = 10f
                setTextColor(if (selected) GlassTokens.ACTIVE_PILL_TEXT_DARK else GlassTokens.TEXT_PRIMARY)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(7), dp(4), dp(7), dp(4))
                background = GradientDrawable().apply {
                    cornerRadius = dp(9).toFloat()
                    setColor(if (selected) GlassTokens.OPTICAL_GOLD else 0x26FFFFFF)
                }
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, dp(6), 0)
            }
            textCol.addView(TextView(context).apply {
                text = mode.label
                textSize = 12.2f
                setTextColor(if (selected) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            textCol.addView(TextView(context).apply {
                text = mode.subtitle
                textSize = 9.8f
                setTextColor(GlassTokens.TEXT_SECONDARY)
            })

            row.addView(badge, LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (selected) {
                row.addView(
                    LiquidVectorIconView(context, VectorIconType.CHECK_MARK, GlassTokens.OPTICAL_GOLD),
                    LinearLayout.LayoutParams(dp(17), dp(17))
                )
            }
            rows.add(row)
            col.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(5) })
        }

        val lp = FrameLayout.LayoutParams(dp(304), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = topOffsetPx
        }
        presentCard(ActiveOverlaySheet.MODE_POPOVER, col, lp, cornerRadiusDp = 22, dimBackdrop = false, useGradientMesh = true)
        MotionKit.animateBentoStackAndTiltIn(rows, density)
    }

    // -------------------------------------------------------------------------
    // 2. Live Translucent 3-Tab Filter & Beauty Strip (Mask Reveal + Count Up)
    // -------------------------------------------------------------------------
    fun showFilterAndBeautyStrip(
        topOffsetPx: Int,
        currentProfile: LeicaColorProfile,
        currentStrength: Float,
        currentBeautyStrength: Float,
        currentBeautyTarget: BeautyTarget,
        onProfileSelected: (LeicaColorProfile) -> Unit,
        onStrengthChanged: (Float) -> Unit,
        onBeautyChanged: (Float, BeautyTarget) -> Unit
    ) {
        if (activeSheet == ActiveOverlaySheet.LEICA_LUT_STRIP) {
            dismiss()
            return
        }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        var activeTab = if (currentProfile.isLeicaBank) 0 else 1
        var selProfile = currentProfile
        var curStr = currentStrength
        var curBeauty = currentBeautyStrength
        var curTarget = currentBeautyTarget

        val tabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = NeumorphicGlassDrawable(cornerRadiusPx = dp(14).toFloat())
        }
        val tabLabels = listOf("Cine Looks", "Estándar", "Belleza GPU")
        val tabButtons = mutableListOf<TextView>()
        val contentArea = FrameLayout(context)

        fun renderTabContent() {
            contentArea.removeAllViews()
            tabButtons.forEachIndexed { idx, tv ->
                val isSel = idx == activeTab
                tv.setTextColor(if (isSel) GlassTokens.ACTIVE_PILL_TEXT_DARK else GlassTokens.TEXT_PRIMARY)
                tv.background = GradientDrawable().apply {
                    cornerRadius = dp(11).toFloat()
                    setColor(if (isSel) GlassTokens.ACTIVE_PILL_LIGHT else Color.TRANSPARENT)
                }
            }

            if (activeTab == 2) {
                val beautyCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(8), 0, 0)
                }

                val presetRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val presets = listOf(0f to "OFF", 0.35f to "Suave", 0.65f to "Natural", 0.90f to "Studio")
                val presetViews = mutableListOf<Pair<Float, TextView>>()
                val sliderLabel = CountUpTextView(context).apply {
                    textSize = 11f
                    setTextColor(GlassTokens.OPTICAL_GOLD)
                    setImmediateInt((curBeauty * 100f).roundToInt(), prefix = "PIEL ", suffix = "%")
                }
                val beautySeek = SeekBar(context).apply {
                    max = 100
                    progress = (curBeauty * 100f).roundToInt().coerceIn(0, 100)
                }

                fun refreshBeautyPills(animateCount: Boolean) {
                    for ((v, tv) in presetViews) {
                        val match = kotlin.math.abs(curBeauty - v) < 0.08f
                        tv.setTextColor(if (match) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY)
                        tv.background = NeumorphicGlassDrawable(cornerRadiusPx = dp(12).toFloat(), isActive = match)
                    }
                    if (animateCount) {
                        sliderLabel.animateToInt((curBeauty * 100f).roundToInt(), prefix = "PIEL ", suffix = "%", durationMs = 200L)
                    } else {
                        sliderLabel.setImmediateInt((curBeauty * 100f).roundToInt(), prefix = "PIEL ", suffix = "%")
                    }
                }

                presets.forEach { (valF, name) ->
                    val tv = TextView(context).apply {
                        text = name
                        gravity = Gravity.CENTER
                        textSize = 11f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setPadding(dp(8), dp(7), dp(8), dp(7))
                        setOnClickListener {
                            MotionKit.triggerSnapFeedback(it)
                            curBeauty = valF
                            beautySeek.progress = (valF * 100f).roundToInt()
                            onBeautyChanged(curBeauty, curTarget)
                            refreshBeautyPills(animateCount = true)
                        }
                    }
                    presetViews.add(valF to tv)
                    presetRow.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
                }
                refreshBeautyPills(animateCount = false)
                beautyCol.addView(presetRow)

                beautySeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        curBeauty = p / 100f
                        onBeautyChanged(curBeauty, curTarget)
                        refreshBeautyPills(animateCount = false)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })

                val seekRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8), 0, dp(6))
                }
                seekRow.addView(sliderLabel, LinearLayout.LayoutParams(dp(74), ViewGroup.LayoutParams.WRAP_CONTENT))
                seekRow.addView(beautySeek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                beautyCol.addView(seekRow)

                val targetRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val targetBtns = mutableListOf<Pair<BeautyTarget, TextView>>()
                fun refreshTargets() {
                    for ((t, tv) in targetBtns) {
                        val sel = t == curTarget
                        tv.setTextColor(if (sel) GlassTokens.ACTIVE_PILL_TEXT_DARK else GlassTokens.TEXT_PRIMARY)
                        tv.background = GradientDrawable().apply {
                            cornerRadius = dp(10).toFloat()
                            setColor(if (sel) GlassTokens.ACTIVE_PILL_LIGHT else GlassTokens.SUBTLE_PILL_FILL)
                        }
                    }
                }
                BeautyTarget.values().forEach { tgt ->
                    val tv = TextView(context).apply {
                        text = tgt.label
                        gravity = Gravity.CENTER
                        textSize = 10.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setPadding(dp(10), dp(6), dp(10), dp(6))
                        setOnClickListener {
                            MotionKit.triggerSnapFeedback(it)
                            curTarget = tgt
                            onBeautyChanged(curBeauty, curTarget)
                            refreshTargets()
                        }
                    }
                    targetBtns.add(tgt to tv)
                    targetRow.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
                }
                refreshTargets()
                beautyCol.addView(targetRow)
                contentArea.addView(beautyCol)
            } else {
                val filterCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(8), 0, 0)
                }
                val bankList = LeicaColorProfile.values().filter { it.isLeicaBank == (activeTab == 0) }
                val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
                val chipRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val subtitleView = TextView(context).apply {
                    text = selProfile.subtitle
                    textSize = 10.5f
                    setTextColor(GlassTokens.TEXT_SECONDARY)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, dp(4))
                }
                val chipViews = mutableListOf<Pair<LeicaColorProfile, TextView>>()
                fun refreshChips() {
                    for ((p, tv) in chipViews) {
                        val sel = p == selProfile
                        tv.setTextColor(if (sel) GlassTokens.ACTIVE_PILL_TEXT_DARK else GlassTokens.TEXT_PRIMARY)
                        tv.background = if (sel) {
                            GradientDrawable().apply {
                                cornerRadius = dp(16).toFloat()
                                setColor(GlassTokens.ACTIVE_PILL_LIGHT)
                            }
                        } else {
                            NeumorphicGlassDrawable(cornerRadiusPx = dp(16).toFloat())
                        }
                    }
                    subtitleView.text = "${selProfile.label} · ${selProfile.subtitle}"
                }

                bankList.forEach { profile ->
                    val tv = TextView(context).apply {
                        text = profile.shortBadge
                        textSize = 11.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setPadding(dp(13), dp(7), dp(13), dp(7))
                        setOnClickListener {
                            MotionKit.triggerSnapFeedback(it)
                            selProfile = profile
                            onProfileSelected(profile)
                            refreshChips()
                        }
                    }
                    chipViews.add(profile to tv)
                    chipRow.addView(tv, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(6) })
                }
                refreshChips()
                scroll.addView(chipRow)
                filterCol.addView(scroll)
                filterCol.addView(subtitleView)

                val strengthRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val strLabel = CountUpTextView(context).apply {
                    textSize = 10.5f
                    setTextColor(GlassTokens.OPTICAL_GOLD)
                    setImmediateInt((curStr * 100f).roundToInt(), prefix = "INT ", suffix = "%")
                }
                val seek = SeekBar(context).apply {
                    max = 100
                    progress = (curStr * 100f).roundToInt().coerceIn(0, 100)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                            if (!fromUser) return
                            curStr = p / 100f
                            strLabel.setImmediateInt(p, prefix = "INT ", suffix = "%")
                            onStrengthChanged(curStr)
                        }
                        override fun onStartTrackingTouch(sb: SeekBar?) {}
                        override fun onStopTrackingTouch(sb: SeekBar?) {}
                    })
                }
                strengthRow.addView(strLabel, LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT))
                strengthRow.addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                filterCol.addView(strengthRow)
                contentArea.addView(filterCol)
            }
            box.post { syncSlot3WithCard() }
        }

        tabLabels.forEachIndexed { idx, title ->
            val tv = TextView(context).apply {
                text = title
                gravity = Gravity.CENTER
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(4), dp(7), dp(4), dp(7))
                setOnClickListener {
                    MotionKit.triggerSnapFeedback(it)
                    activeTab = idx
                    renderTabContent()
                }
            }
            tabButtons.add(tv)
            tabBar.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        box.addView(tabBar)
        box.addView(contentArea)
        renderTabContent()

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ).apply {
            topMargin = topOffsetPx
            leftMargin = dp(14)
            rightMargin = dp(14)
        }
        presentCard(ActiveOverlaySheet.LEICA_LUT_STRIP, box, lp, cornerRadiusDp = 22, dimBackdrop = false, useMaskReveal = true)
    }

    // -------------------------------------------------------------------------
    // 3. Bento Grid Studio Settings Sheet (Gradient Mesh + Shrink Header + Tilt-In + Stacking + Count-Up)
    // -------------------------------------------------------------------------
    data class SettingsCallbacks(
        val getSaveMode: () -> RecordSaveMode,
        val setSaveMode: (RecordSaveMode) -> Unit,
        val getOutputFormat: () -> VideoOutputFormat,
        val setOutputFormat: (VideoOutputFormat) -> Unit,
        val getQuality: () -> VideoQualityPreset,
        val setQuality: (VideoQualityPreset) -> Unit,
        val getCodec: () -> VideoCodecChoice,
        val setCodec: (VideoCodecChoice) -> Unit,
        val getBitrate: () -> Int,
        val setBitrate: (Int) -> Unit,
        val getStabilization: () -> StabilizationMode,
        val setStabilization: (StabilizationMode) -> Unit,
        val getAudioNoiseMode: () -> AudioNoiseReductionMode,
        val setAudioNoiseMode: (AudioNoiseReductionMode) -> Unit,
        val getManual: () -> ManualProSettings,
        val updateManual: (ManualProSettings, Boolean) -> Unit,
        val getMonitors: () -> MonitorToggleState,
        val updateMonitors: (MonitorToggleState) -> Unit,
        val getCapabilities: () -> HardwareCapabilities,
        val getHwReport: () -> String,
        val onOpenPrivacyPolicy: () -> Unit
    )

    data class HardwareCapabilities(
        val supportsRaw: Boolean = true,
        val supportsHlg10: Boolean = true,
        val supports8k: Boolean = true,
        val supports4k120: Boolean = true,
        val supportsHighSpeed120: Boolean = false,
        val supportsTorch: Boolean = true,
        val supportsNativeNoiseSuppressor: Boolean = false
    )

    data class MonitorToggleState(
        val grid: Boolean,
        val horizon: Boolean,
        val histogram: Boolean,
        val audioVu: Boolean,
        val zebras: Boolean,
        val peaking: Boolean
    )

    fun showSettingsBottomSheet(topClearancePx: Int, bottomDockClearancePx: Int, cb: SettingsCallbacks) {
        if (activeSheet == ActiveOverlaySheet.SETTINGS_SHEET) {
            dismiss()
            return
        }

        val rootCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(12))
        }

        val handleWrap = FrameLayout(context).apply { setPadding(0, dp(2), 0, dp(6)) }
        val handleBar = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor(0x70FFFFFF)
            }
        }
        handleWrap.addView(handleBar, FrameLayout.LayoutParams(dp(40), dp(4), Gravity.CENTER))
        attachDragToDismiss(handleWrap, rootCard)
        rootCard.addView(handleWrap)

        // 5. Shrink Header (Hero title + live Count-Up Bitrate badge collapses smoothly on scroll)
        val headerBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(8))
        }
        val titleStack = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val headerTitle = TextView(context).apply {
            text = "DualLens Studio"
            textSize = 17f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        val headerSub = TextView(context).apply {
            text = "Bento Pro Controls · Video, Audio Voz y Sensores"
            textSize = 10.5f
            setTextColor(GlassTokens.TEXT_SECONDARY)
        }
        titleStack.addView(headerTitle)
        titleStack.addView(headerSub)

        val bitrateHeroCounter = CountUpTextView(context).apply {
            textSize = 12f
            setTextColor(GlassTokens.OPTICAL_GOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = NeumorphicGlassDrawable(cornerRadiusPx = dp(12).toFloat(), isActive = true)
            setImmediateInt(cb.getBitrate(), suffix = " Mbps")
        }
        headerBox.addView(titleStack, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerBox.addView(bitrateHeroCounter)
        rootCard.addView(headerBox)

        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        MotionKit.attachShrinkHeader(scroll, headerBox, headerTitle, headerSub, density)

        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val bentoCards = mutableListOf<View>()
        val caps = cb.getCapabilities()

        fun <T> buildSegmentedInto(
            parent: LinearLayout,
            items: List<Pair<T, String>>,
            selected: () -> T,
            onPick: (T) -> Unit,
            goldActive: Boolean = false,
            externalRefreshers: MutableList<() -> Unit>? = null,
            bottomGapDp: Int = 4
        ) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(3), dp(3), dp(3), dp(3))
                background = GradientDrawable().apply {
                    cornerRadius = dp(13).toFloat()
                    setColor(0x2805070C)
                }
            }
            val buttons = mutableListOf<Pair<T, TextView>>()
            val refresh = {
                val cur = selected()
                for ((item, tv) in buttons) {
                    val isSel = item == cur
                    tv.setTextColor(
                        when {
                            isSel && goldActive -> GlassTokens.OPTICAL_GOLD
                            isSel -> GlassTokens.ACTIVE_PILL_TEXT_DARK
                            else -> GlassTokens.TEXT_PRIMARY
                        }
                    )
                    tv.background = when {
                        isSel && goldActive -> NeumorphicGlassDrawable(cornerRadiusPx = dp(10).toFloat(), isActive = true)
                        isSel -> GradientDrawable().apply {
                            cornerRadius = dp(10).toFloat()
                            setColor(GlassTokens.ACTIVE_PILL_LIGHT)
                        }
                        else -> null
                    }
                }
            }
            externalRefreshers?.add(refresh)
            for ((item, title) in items) {
                val tv = TextView(context).apply {
                    text = title
                    gravity = Gravity.CENTER
                    textSize = 10.3f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(dp(3), dp(7), dp(3), dp(7))
                    setOnClickListener {
                        MotionKit.triggerSnapFeedback(it)
                        onPick(item)
                        if (externalRefreshers != null) {
                            externalRefreshers.forEach { r -> r() }
                        } else {
                            refresh()
                        }
                    }
                }
                buttons.add(item to tv)
                row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            refresh()
            parent.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(bottomGapDp) })
        }

        // BENTO ROW 1 (2 Columns): Video Container Format + Dual Save Files
        val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }

        val cardFormat = MotionKit.createBentoCard(context, "Formato", cb.getOutputFormat().shortBadge, density)
        buildSegmentedInto(
            cardFormat,
            listOf(
                VideoOutputFormat.MP4_STANDARD to "MP4",
                VideoOutputFormat.MP4_CINEMA_MASTER to "Master",
                VideoOutputFormat.WEBM_VP9_OPUS to "WebM"
            ),
            selected = cb.getOutputFormat,
            onPick = { cb.setOutputFormat(it) },
            goldActive = true,
            bottomGapDp = 0
        )

        val cardSave = MotionKit.createBentoCard(context, "Archivos Dual", cb.getSaveMode().shortLabel, density)
        buildSegmentedInto(
            cardSave,
            listOf(
                RecordSaveMode.ALL_THREE_MP4 to "3 Todo",
                RecordSaveMode.COMBINED_SINGLE_MP4 to "1",
                RecordSaveMode.SEPARATE_DUAL_MP4 to "2 A+B"
            ),
            selected = cb.getSaveMode,
            onPick = { cb.setSaveMode(it) },
            bottomGapDp = 0
        )

        row1.addView(cardFormat, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.05f).apply { rightMargin = dp(7) })
        row1.addView(cardSave, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.95f))
        bentoCards.add(cardFormat)
        bentoCards.add(cardSave)
        col.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) })

        // BENTO ROW 2 (Full-Span Hero Card): Resolution, FPS, Codec & Bitrate
        val cardRes = MotionKit.createBentoCard(context, "Resolución, FPS y Bitrate", "720p → 8K", density)
        val qualityRefreshers = mutableListOf<() -> Unit>()
        buildSegmentedInto(
            cardRes,
            listOf(
                VideoQualityPreset.HD_720P_30 to "720p30",
                VideoQualityPreset.FHD_1080P_30 to "1080p30",
                VideoQualityPreset.FHD_1080P_60 to "1080p60",
                VideoQualityPreset.UHD_4K_30 to "4K30"
            ),
            selected = cb.getQuality,
            onPick = cb.setQuality,
            externalRefreshers = qualityRefreshers
        )
        val label4k120 = when {
            caps.supports4k120 -> "4K120 Pro"
            caps.supportsHighSpeed120 -> "120fps HS"
            else -> "4K120 (Auto)"
        }
        val label8k = if (caps.supports8k) "8K30 Pro" else "8K (Auto)"
        buildSegmentedInto(
            cardRes,
            listOf(
                VideoQualityPreset.UHD_4K_60 to "4K60 Pro",
                VideoQualityPreset.UHD_4K_120 to label4k120,
                VideoQualityPreset.UHD_8K_30 to label8k
            ),
            selected = cb.getQuality,
            onPick = cb.setQuality,
            goldActive = true,
            externalRefreshers = qualityRefreshers
        )
        buildSegmentedInto(
            cardRes,
            listOf(20, 50, 80, 120, 160, 200).map { it to "${it}M" },
            selected = cb.getBitrate,
            onPick = { br ->
                cb.setBitrate(br)
                bitrateHeroCounter.animateToInt(br, suffix = " Mbps")
            },
            bottomGapDp = 4
        )
        buildSegmentedInto(
            cardRes,
            listOf(
                VideoCodecChoice.HEVC_H265 to "HEVC H.265",
                VideoCodecChoice.AVC_H264 to "AVC H.264"
            ),
            selected = cb.getCodec,
            onPick = cb.setCodec,
            bottomGapDp = 0
        )
        bentoCards.add(cardRes)
        col.addView(cardRes, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) })

        // BENTO ROW 3 (2 Asymmetric Columns): Audio Voice Isolation + Optical Stabilization
        val row3 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }

        val hwAudioTag = if (caps.supportsNativeNoiseSuppressor) "HW+DSP" else "STFT"
        val cardAudio = MotionKit.createBentoCard(context, "Audio & Voz", hwAudioTag, density)
        buildSegmentedInto(
            cardAudio,
            listOf(
                AudioNoiseReductionMode.OFF to "OFF",
                AudioNoiseReductionMode.HYBRID_VOICE to "NR+",
                AudioNoiseReductionMode.MAX_VOICE_ISOLATION to "Voz"
            ),
            selected = cb.getAudioNoiseMode,
            onPick = cb.setAudioNoiseMode,
            goldActive = true,
            bottomGapDp = 0
        )

        val cardStab = MotionKit.createBentoCard(context, "Estabilización", cb.getStabilization().shortBadge, density)
        buildSegmentedInto(
            cardStab,
            listOf(
                StabilizationMode.PURE_OPTICAL_OIS to "OIS",
                StabilizationMode.ULTRA_STEADY_OIS_EIS to "EIS",
                StabilizationMode.OFF to "OFF"
            ),
            selected = cb.getStabilization,
            onPick = cb.setStabilization,
            bottomGapDp = 0
        )

        row3.addView(cardAudio, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.05f).apply { rightMargin = dp(7) })
        row3.addView(cardStab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.95f))
        bentoCards.add(cardAudio)
        bentoCards.add(cardStab)
        col.addView(row3, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) })

        // BENTO ROW 4 (Full-Span Card): Quick Hardware Toggles + Cinema Monitors
        val cardHw = MotionKit.createBentoCard(context, "Foto RAW, Óptica y Monitores", "HUD", density)
        val hwRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun addQuickToggle(
            label: String,
            supported: Boolean = true,
            unsupportedReason: String = "",
            isOn: () -> Boolean,
            onToggle: () -> Unit
        ) {
            val tv = TextView(context).apply {
                text = if (supported) label else "$label (N/A)"
                gravity = Gravity.CENTER
                textSize = 9.8f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(3), dp(8), dp(3), dp(8))
                alpha = if (supported) 1f else 0.42f
            }
            fun style() {
                val active = supported && isOn()
                tv.setTextColor(if (active) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY)
                tv.background = NeumorphicGlassDrawable(cornerRadiusPx = dp(11).toFloat(), isActive = active)
            }
            tv.setOnClickListener {
                MotionKit.triggerSnapFeedback(it)
                if (!supported) {
                    Toast.makeText(context, unsupportedReason.ifEmpty { "$label no soportado por este sensor" }, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                onToggle()
                style()
            }
            style()
            hwRow.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
        }
        addQuickToggle("RAW DNG", caps.supportsRaw, "Sensor sin RAW_SENSOR (.dng)", { cb.getManual().rawDngEnabled }) {
            val m = cb.getManual()
            cb.updateManual(m.copy(rawDngEnabled = !m.rawDngEnabled), true)
        }
        addQuickToggle("Flash", caps.supportsTorch, "Solo cámara trasera", { cb.getManual().torchEnabled }) {
            val m = cb.getManual()
            cb.updateManual(m.copy(torchEnabled = !m.torchEnabled), false)
        }
        addQuickToggle("HLG 10b", caps.supportsHlg10, "Sensor sin HLG 10-bit", { cb.getManual().hdrHlg10Enabled }) {
            val m = cb.getManual()
            cb.updateManual(m.copy(hdrHlg10Enabled = !m.hdrHlg10Enabled), true)
        }
        addQuickToggle("Marco", true, "", { cb.getManual().leicaWatermarkEnabled }) {
            val m = cb.getManual()
            cb.updateManual(m.copy(leicaWatermarkEnabled = !m.leicaWatermarkEnabled), false)
        }
        cardHw.addView(hwRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })

        val monitorUpdaters = mutableListOf<() -> Unit>()
        fun buildMonitorRow(items: List<Triple<String, (MonitorToggleState) -> Boolean, (MonitorToggleState) -> MonitorToggleState>>) {
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for ((title, getter, toggler) in items) {
                val tv = TextView(context).apply {
                    text = title
                    gravity = Gravity.CENTER
                    textSize = 10f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(dp(4), dp(7), dp(4), dp(7))
                }
                val refreshBtn = {
                    val on = getter(cb.getMonitors())
                    tv.setTextColor(if (on) GlassTokens.OPTICAL_GOLD else GlassTokens.TEXT_PRIMARY)
                    tv.background = NeumorphicGlassDrawable(cornerRadiusPx = dp(11).toFloat(), isActive = on)
                }
                monitorUpdaters.add(refreshBtn)
                tv.setOnClickListener {
                    MotionKit.triggerSnapFeedback(it)
                    cb.updateMonitors(toggler(cb.getMonitors()))
                    refreshBtn()
                }
                refreshBtn()
                r.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
            }
            cardHw.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(5) })
        }
        buildMonitorRow(listOf(
            Triple("Tercios 3×3", { it.grid }, { it.copy(grid = !it.grid) }),
            Triple("Horizonte", { it.horizon }, { it.copy(horizon = !it.horizon) }),
            Triple("Histograma", { it.histogram }, { it.copy(histogram = !it.histogram) })
        ))
        buildMonitorRow(listOf(
            Triple("Vúmetro", { it.audioVu }, { it.copy(audioVu = !it.audioVu) }),
            Triple("Cebras", { it.zebras }, { it.copy(zebras = !it.zebras) }),
            Triple("Peaking", { it.peaking }, { it.copy(peaking = !it.peaking) })
        ))
        bentoCards.add(cardHw)
        col.addView(cardHw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) })

        // BENTO ROW 5 (2 Columns): Hardware Diagnostics + Privacy & Security Policy
        val row5 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val hwReportBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(0x52000000)
            }
        }
        val hwReportText = TextView(context).apply {
            text = cb.getHwReport()
            textSize = 9.8f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        val btnCopyHw = TextView(context).apply {
            text = "Copiar Informe"
            gravity = Gravity.CENTER
            textSize = 10.5f
            setTextColor(GlassTokens.ACTIVE_PILL_TEXT_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(GlassTokens.ACTIVE_PILL_LIGHT)
            }
            setOnClickListener {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("DualLensPro_HW", cb.getHwReport()))
                Toast.makeText(context, "Informe copiado", Toast.LENGTH_SHORT).show()
            }
        }
        hwReportBox.addView(hwReportText)
        hwReportBox.addView(btnCopyHw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        val btnDiagCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(10), dp(11), dp(10))
            background = NeumorphicGlassDrawable(cornerRadiusPx = dp(16).toFloat(), isCardContainer = true)
            setOnClickListener {
                MotionKit.triggerSnapFeedback(it)
                val open = hwReportBox.visibility != View.VISIBLE
                hwReportText.text = cb.getHwReport()
                hwReportBox.visibility = if (open) View.VISIBLE else View.GONE
            }
        }
        btnDiagCard.addView(TextView(context).apply {
            text = "Diagnóstico HW ▸"
            textSize = 10.8f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })

        val btnPrivacyCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(10), dp(11), dp(10))
            background = NeumorphicGlassDrawable(cornerRadiusPx = dp(16).toFloat(), isCardContainer = true)
            setOnClickListener {
                MotionKit.triggerSnapFeedback(it)
                cb.onOpenPrivacyPolicy()
            }
        }
        btnPrivacyCard.addView(
            LiquidVectorIconView(context, VectorIconType.SHIELD_PRIVACY, GlassTokens.EMERALD_READY),
            LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(6) }
        )
        btnPrivacyCard.addView(TextView(context).apply {
            text = "Privacidad"
            textSize = 10.8f
            setTextColor(GlassTokens.EMERALD_READY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })

        row5.addView(btnDiagCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.05f).apply { rightMargin = dp(7) })
        row5.addView(btnPrivacyCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f))
        bentoCards.add(btnDiagCard)
        bentoCards.add(btnPrivacyCard)
        col.addView(row5, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
        col.addView(hwReportBox)

        scroll.addView(col)
        val screenH = context.resources.displayMetrics.heightPixels
        val availableH = (screenH - topClearancePx - bottomDockClearancePx - dp(10)).coerceAtLeast(dp(250))
        val maxSheetH = minOf(availableH, (screenH * 0.58f).toInt())
        rootCard.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxSheetH, Gravity.BOTTOM).apply {
            leftMargin = dp(10)
            rightMargin = dp(10)
            bottomMargin = bottomDockClearancePx
        }
        presentCard(ActiveOverlaySheet.SETTINGS_SHEET, rootCard, lp, cornerRadiusDp = 26, dimBackdrop = true, useGradientMesh = true)
        MotionKit.animateBentoStackAndTiltIn(bentoCards, density)
    }

    // -------------------------------------------------------------------------
    // 4. Visual Bento Gallery Sheet (Preview · Send · Delete + Shrink Header + Count Up + Stacking)
    // -------------------------------------------------------------------------
    fun showGallerySheet(
        topClearancePx: Int,
        bottomDockClearancePx: Int,
        items: List<DualVideoRecorder.SavedMediaItem>,
        onOpenPreview: (DualVideoRecorder.SavedMediaItem) -> Unit,
        onDeleteRequested: (DualVideoRecorder.SavedMediaItem) -> Unit
    ) {
        if (activeSheet == ActiveOverlaySheet.GALLERY_SHEET) {
            dismiss()
            return
        }
        val rootCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(12))
        }

        val handleWrap = FrameLayout(context).apply { setPadding(0, dp(2), 0, dp(6)) }
        val handleBar = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor(0x70FFFFFF)
            }
        }
        handleWrap.addView(handleBar, FrameLayout.LayoutParams(dp(40), dp(4), Gravity.CENTER))
        attachDragToDismiss(handleWrap, rootCard)
        rootCard.addView(handleWrap)

        // Shrink Header with animated Count-Up capture counter
        val headerBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(8))
        }
        val titleStack = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val headerTitle = TextView(context).apply {
            text = "Galería DualLens"
            textSize = 16.5f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        val headerSub = TextView(context).apply {
            text = "Previsualizar · Enviar · Borrar archivos locales"
            textSize = 10f
            setTextColor(GlassTokens.TEXT_SECONDARY)
        }
        titleStack.addView(headerTitle)
        titleStack.addView(headerSub)

        val countBadge = CountUpTextView(context).apply {
            textSize = 11.5f
            setTextColor(GlassTokens.OPTICAL_GOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = NeumorphicGlassDrawable(cornerRadiusPx = dp(12).toFloat(), isActive = true)
            setImmediateInt(0, suffix = " archivos")
        }
        headerBox.addView(titleStack, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerBox.addView(countBadge)
        rootCard.addView(headerBox)
        countBadge.post { countBadge.animateToInt(items.size, suffix = if (items.size == 1) " archivo" else " archivos", durationMs = 420L) }

        val bentoItems = mutableListOf<View>()

        if (items.isEmpty()) {
            rootCard.addView(TextView(context).apply {
                text = "Aún no hay videos ni fotos guardados.\nSe guardan localmente en Movies/HyperDualCam y DCIM/HyperDualCam."
                textSize = 12f
                setTextColor(GlassTokens.TEXT_SECONDARY)
                setPadding(dp(6), dp(16), dp(6), dp(18))
            })
        } else {
            val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
            MotionKit.attachShrinkHeader(scroll, headerBox, headerTitle, headerSub, density)
            val gridCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

            // 2-Column Visual Bento Cards with Preview, Send, and Delete confirmation
            val visibleItems = items.take(24)
            var idx = 0
            while (idx < visibleItems.size) {
                val pairRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                for (slot in 0..1) {
                    val item = visibleItems.getOrNull(idx + slot)
                    if (item == null) {
                        pairRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                        continue
                    }

                    val card = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(7), dp(7), dp(7), dp(8))
                        background = NeumorphicGlassDrawable(cornerRadiusPx = dp(18).toFloat(), isCardContainer = true)
                    }

                    // Visual Thumbnail Frame (tapping opens Preview directly)
                    val thumbFrame = FrameLayout(context).apply {
                        background = GradientDrawable().apply {
                            cornerRadius = dp(13).toFloat()
                            setColor(0xFF131722.toInt())
                        }
                        clipToOutline = true
                        setOnClickListener {
                            MotionKit.triggerSnapFeedback(it)
                            dismiss()
                            onOpenPreview(item)
                        }
                    }
                    GlassUiHelpers.applyRoundedGlassShadow(thumbFrame, dp(13).toFloat(), 0f)

                    val thumbImg = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                    val badgePill = TextView(context).apply {
                        text = item.formatBadge
                        textSize = 8.5f
                        setTextColor(if (item.formatBadge == "RAW") Color.BLACK else Color.WHITE)
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setPadding(dp(6), dp(2), dp(6), dp(2))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(7).toFloat()
                            setColor(
                                when (item.formatBadge) {
                                    "RAW" -> 0xE6F5C451.toInt()
                                    "WEBM" -> 0xE610B981.toInt()
                                    "MASTER" -> 0xE6E2001A.toInt()
                                    else -> 0xCC0D1018.toInt()
                                }
                            )
                        }
                    }
                    thumbFrame.addView(thumbImg, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    thumbFrame.addView(badgePill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                        topMargin = dp(5)
                        rightMargin = dp(5)
                    })

                    if (item.isVideo && item.durationMs > 0L) {
                        val s = item.durationMs / 1000L
                        val durPill = TextView(context).apply {
                            text = "%02d:%02d".format(s / 60, s % 60)
                            textSize = 8.5f
                            setTextColor(Color.WHITE)
                            fontFeatureSettings = "tnum"
                            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                            setPadding(dp(5), dp(2), dp(5), dp(2))
                            background = GradientDrawable().apply {
                                cornerRadius = dp(6).toFloat()
                                setColor(0xB8090B10.toInt())
                            }
                        }
                        thumbFrame.addView(durPill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                            leftMargin = dp(5)
                            bottomMargin = dp(5)
                        })
                    }

                    loadThumbnailInto(item.uri, item.isVideo, thumbImg)
                    card.addView(thumbFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(104)))

                    // Title & metadata
                    card.addView(TextView(context).apply {
                        text = item.roleLabel.ifEmpty { item.formatBadge }
                        textSize = 11f
                        maxLines = 1
                        setTextColor(GlassTokens.TEXT_PRIMARY)
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setPadding(dp(2), dp(6), dp(2), dp(1))
                    })
                    card.addView(TextView(context).apply {
                        text = item.displayName
                        textSize = 8.8f
                        maxLines = 1
                        setTextColor(GlassTokens.TEXT_SECONDARY)
                        setPadding(dp(2), 0, dp(2), dp(6))
                    })

                    // 3 Tactile Neumorphic Action Buttons: Preview · Send · Delete (with 2-tap inline safety confirm!)
                    val actRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                    }
                    val mime = when {
                        item.isVideo && item.displayName.endsWith(".webm", ignoreCase = true) -> "video/webm"
                        item.isVideo -> "video/mp4"
                        item.displayName.endsWith(".dng", ignoreCase = true) -> "image/x-adobe-dng"
                        else -> "image/jpeg"
                    }

                    fun buildIconPill(icon: VectorIconType, tint: Int, danger: Boolean = false, onTap: (View) -> Unit): FrameLayout {
                        return FrameLayout(context).apply {
                            background = NeumorphicGlassDrawable(cornerRadiusPx = dp(10).toFloat(), isDanger = danger)
                            setPadding(dp(6), dp(6), dp(6), dp(6))
                            addView(
                                LiquidVectorIconView(context, icon, tint),
                                FrameLayout.LayoutParams(dp(15), dp(15), Gravity.CENTER)
                            )
                            setOnClickListener { v ->
                                MotionKit.triggerSnapFeedback(v)
                                onTap(v)
                            }
                        }
                    }

                    val btnPreview = buildIconPill(VectorIconType.PREVIEW_EYE, GlassTokens.TEXT_PRIMARY) {
                        dismiss()
                        onOpenPreview(item)
                    }
                    val btnSend = buildIconPill(VectorIconType.SHARE_SEND, GlassTokens.OPTICAL_GOLD) {
                        try {
                            val i = Intent(Intent.ACTION_SEND).apply {
                                type = mime
                                putExtra(Intent.EXTRA_STREAM, item.uri)
                                clipData = ClipData.newRawUri(item.displayName, item.uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(i, "Enviar ${item.displayName}"))
                        } catch (_: Throwable) {
                            Toast.makeText(context, "No hay app disponible para compartir", Toast.LENGTH_SHORT).show()
                        }
                    }

                    // Inline confirmation bar for safe permanent Delete
                    val confirmDeleteBtn = TextView(context).apply {
                        text = "¿Borrar? Tocar"
                        gravity = Gravity.CENTER
                        textSize = 9.5f
                        setTextColor(Color.WHITE)
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        visibility = View.GONE
                        setPadding(dp(6), dp(6), dp(6), dp(6))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(10).toFloat()
                            setColor(DesignPalette.ACCENT_CRIMSON)
                        }
                        setOnClickListener {
                            MotionKit.triggerSnapFeedback(it)
                            onDeleteRequested(item)
                        }
                    }
                    val btnDelete = buildIconPill(VectorIconType.TRASH_DELETE, 0xFFFCA5A5.toInt(), danger = true) {
                        actRow.visibility = View.GONE
                        confirmDeleteBtn.visibility = View.VISIBLE
                        mainHandler.postDelayed({
                            if (confirmDeleteBtn.isAttachedToWindow) {
                                confirmDeleteBtn.visibility = View.GONE
                                actRow.visibility = View.VISIBLE
                            }
                        }, 3200L)
                    }

                    actRow.addView(btnPreview, LinearLayout.LayoutParams(0, dp(29), 1f).apply { rightMargin = dp(4) })
                    actRow.addView(btnSend, LinearLayout.LayoutParams(0, dp(29), 1f).apply { rightMargin = dp(4) })
                    actRow.addView(btnDelete, LinearLayout.LayoutParams(0, dp(29), 1f))
                    card.addView(actRow)
                    card.addView(confirmDeleteBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(29)))

                    bentoItems.add(card)
                    pairRow.addView(
                        card,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (slot == 0) rightMargin = dp(7)
                        }
                    )
                }
                gridCol.addView(pairRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) })
                idx += 2
            }

            scroll.addView(gridCol)
            rootCard.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val screenH = context.resources.displayMetrics.heightPixels
        val availableH = (screenH - topClearancePx - bottomDockClearancePx - dp(10)).coerceAtLeast(dp(240))
        val maxH = minOf(availableH, (screenH * 0.58f).toInt())
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            if (items.size > 2) maxH else ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply {
            leftMargin = dp(10)
            rightMargin = dp(10)
            bottomMargin = bottomDockClearancePx
        }
        presentCard(ActiveOverlaySheet.GALLERY_SHEET, rootCard, lp, cornerRadiusDp = 26, dimBackdrop = true, useGradientMesh = true)
        MotionKit.animateBentoStackAndTiltIn(bentoItems, density)
    }

    // -------------------------------------------------------------------------
    // 5. In-App Privacy & Security Policy Sheet
    // -------------------------------------------------------------------------
    fun showPrivacySecuritySheet(topClearancePx: Int, bottomDockClearancePx: Int) {
        val rootCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(14))
        }

        val handleWrap = FrameLayout(context).apply { setPadding(0, dp(2), 0, dp(8)) }
        val handleBar = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor(0x70FFFFFF)
            }
        }
        handleWrap.addView(handleBar, FrameLayout.LayoutParams(dp(40), dp(4), Gravity.CENTER))
        attachDragToDismiss(handleWrap, rootCard)
        rootCard.addView(handleWrap)

        val hdr = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        hdr.addView(
            LiquidVectorIconView(context, VectorIconType.SHIELD_PRIVACY, GlassTokens.EMERALD_READY),
            LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) }
        )
        hdr.addView(TextView(context).apply {
            text = "Privacidad y Seguridad · DualLens Pro"
            textSize = 14.5f
            setTextColor(GlassTokens.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        rootCard.addView(hdr)

        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        val cards = listOf(
            "100% Procesamiento Local" to "Todo el video dual, filtros GPU, belleza, aislamiento de voz STFT y fotos JPG/RAW se procesan exclusivamente en tu dispositivo. Sin servidores ni nube.",
            "Cero Rastreo y Sin Permiso de Internet" to "Esta app libre oficial no contiene analítica, telemetría ni SDKs de terceros. No recopila datos personales, ubicación GPS ni identificadores publicitarios.",
            "Permisos Estrictos" to "• CAMERA: vista previa dual y captura.\n• RECORD_AUDIO: audio del video, vúmetro y reducción de ruido local (nunca graba en segundo plano).\n• VIBRATE: respuesta háptica táctil.",
            "Control Total de tus Archivos" to "Tus capturas se guardan en DCIM/HyperDualCam y Movies/HyperDualCam mediante Scoped Storage. Puedes previsualizar, compartir o eliminar permanentemente cualquier archivo desde la Galería interna.",
            "Software Libre y Verificable" to "${OriginProvenanceSeal.diagnosticTag()}\nRepositorio oficial: https://github.com/zhankyou/LeicaDual-Xiaomi15TPro"
        )

        val views = mutableListOf<View>()
        cards.forEach { (title, body) ->
            val card = MotionKit.createBentoCard(context, title, null, density)
            card.addView(TextView(context).apply {
                text = body
                textSize = 11f
                setTextColor(GlassTokens.TEXT_PRIMARY)
                setLineSpacing(dp(2).toFloat(), 1.0f)
            })
            views.add(card)
            col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) })
        }

        scroll.addView(col)
        val screenH = context.resources.displayMetrics.heightPixels
        val maxH = minOf((screenH - topClearancePx - bottomDockClearancePx - dp(10)).coerceAtLeast(dp(240)), (screenH * 0.56f).toInt())
        rootCard.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH, Gravity.BOTTOM).apply {
            leftMargin = dp(10)
            rightMargin = dp(10)
            bottomMargin = bottomDockClearancePx
        }
        presentCard(ActiveOverlaySheet.PRIVACY_SHEET, rootCard, lp, cornerRadiusDp = 26, dimBackdrop = true, useGradientMesh = true)
        MotionKit.animateBentoStackAndTiltIn(views, density)
    }

    private fun loadThumbnailInto(uri: Uri, isVideo: Boolean, target: ImageView) {
        val key = uri.toString()
        val cached = thumbCache.get(key)
        if (cached != null && !cached.isRecycled) {
            target.setImageBitmap(cached)
            return
        }
        target.tag = key
        thread(isDaemon = true) {
            val bmp = decodeMediaThumbnail(uri, isVideo)
            if (bmp != null) {
                thumbCache.put(key, bmp)
                mainHandler.post {
                    if (target.tag == key) {
                        target.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private fun decodeMediaThumbnail(uri: Uri, isVideo: Boolean): Bitmap? {
        return try {
            if (isVideo) {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(context, uri)
                    val frame = mmr.getFrameAtTime(250_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: mmr.getFrameAtTime(0L)
                    frame?.let {
                        val scaled = Bitmap.createScaledBitmap(it, 240, 240, true)
                        if (scaled !== it) it.recycle()
                        scaled
                    }
                } finally {
                    try { mmr.release() } catch (_: Throwable) {}
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                val minSide = minOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                var sample = 1
                while (minSide / sample > 300) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun attachDragToDismiss(handle: View, card: View) {
        var startRawY = 0f
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - startRawY).coerceAtLeast(0f)
                    card.translationY = dy
                    syncSlot3WithCard()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (card.translationY > card.height * 0.24f) {
                        dismiss()
                    } else {
                        card.animate().translationY(0f).setDuration(180L)
                            .setInterpolator(DecelerateInterpolator())
                            .setUpdateListener { syncSlot3WithCard() }
                            .start()
                    }
                    true
                }
                else -> false
            }
        }
    }
}
